import json
import sys
from pathlib import Path

import numpy as np
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from dls_train import dataset as D  # noqa: E402
from dls_train import evaluate as E  # noqa: E402
from dls_train.app_export import read_app_export  # noqa: E402
from dls_train.features import VECTOR_DIM, atlas_minimap, detect_ball, vector_from_parts  # noqa: E402
from dls_train.rl.exploration import EpsilonRandom, GaussianNoise  # noqa: E402
from dls_train.rl.offline_rl import compute_weights, returns_to_go  # noqa: E402
from dls_train.rl.rewards import RewardConfig, compute_rewards  # noqa: E402

SAMPLE = Path("C:/Users/dabic/AppData/Local/Temp/claude/0e159238254d267d/6b7790b9-8179-4bf6-8efb-da353feac6a3/scratchpad/ref/ep")
needs_sample = pytest.mark.skipif(not (SAMPLE / "ep.jsonl").exists(), reason="sample episode missing")
try:
    import torch
except ImportError:
    torch = None
needs_torch = pytest.mark.skipif(torch is None, reason="torch missing")


def rec(step, move=(0.5, 0.5), button=1, state="PLAYING", valid=True, hud=None):
    return {"step": step, "action": {"move": list(move), "button": button} if move is not None else None,
            "info": {"state": state}, "valid": valid, "hud": hud or {"us": 0, "them": 0, "hold": 0, "lost": 0, "red": 0}}


def test_normalize_action():
    m, b = D.normalize_action({"move": [3.0, 4.0], "button": 2})
    assert np.allclose(np.hypot(*m), 1.0) and b == 2
    assert D.normalize_action({"move": [0, 0], "button": [0, 1, 0]})[1] == 1
    assert D.normalize_action(None) is None
    assert D.normalize_action({"move": [float("nan"), 0], "button": 0}) is None


def test_atlas_regions():
    assert D.atlas_regions(300, 255)["minimap"] == (0, 0, 135, 197)
    assert D.atlas_regions(300, 257)["minimap"] == (0, 0, 137, 199)
    with pytest.raises(ValueError):
        D.atlas_regions(100, 100)


def test_filtering(tmp_path):
    recs = [rec(i) for i in range(400)]
    recs[5] = rec(5, state="FULL_TIME")
    recs[6] = rec(6, valid=False)
    recs[0] = rec(0, move=None)
    ep = D.build_episode(recs, "e", min_steps=100)
    assert ep.stats["non_playing"] == 1 and ep.stats["invalid"] == 1 and ep.stats["no_action"] == 1
    assert D.build_episode(recs[:50], "e", min_steps=100) is None
    assert D.build_episode([], "e") is None


def test_stalled_removed():
    recs = [rec(i) for i in range(300)] + [rec(300 + i, (0, 0), 0) for i in range(200)] + [rec(500 + i) for i in range(300)]
    ep = D.build_episode(recs, "e", min_steps=100, stall_len=120)
    assert ep.stats["stalled"] == 200 and len(ep) == 600


def test_split_reproducible_by_episode():
    ids = [f"ep_{i}" for i in range(20)]
    a = D.split_episodes(ids, 0.25, 7)
    assert a == D.split_episodes(ids[::-1], 0.25, 7)
    assert not set(a[0]) & set(a[1]) and len(a[1]) == 5
    assert a != D.split_episodes(ids, 0.25, 8)


def test_empty_jsonl(tmp_path):
    d = tmp_path / "ep_1"
    d.mkdir()
    (d / "!ep_1.jsonl").write_text("")
    eps, rep = D.load_episodes(tmp_path)
    assert eps == [] and rep["empty"] == 1


def test_alignment_report():
    r = D.alignment_report(100, list(range(90)), {"frames": {"n_fed": 101}})
    assert r["ok"] and r["frames_without_step"] == 10 and r["meta_n_fed_mismatch"]
    assert not D.alignment_report(50, list(range(60)))["ok"]


def test_ball_detector_synthetic():
    img = np.full((197, 135, 3), (40, 140, 40), np.uint8)
    img[50:55, 100:105] = 255
    x, y, c = detect_ball(img)
    assert x > 0.5 and y > 0.4 and c > 0.9
    assert detect_ball(np.full((197, 135, 3), (40, 140, 40), np.uint8)) is None


def test_vector_row():
    v = vector_from_parts((0.5, 0.2, 1.0), (0.4, 0.2, 1.0), 1, [(0.5, 0.0)], 3)
    assert v.shape == (VECTOR_DIM,) and np.isclose(v[3], 0.1) and v[5] == 1 and v[6] < 1


def test_atlas_minimap_shape():
    assert atlas_minimap(np.zeros((256, 300, 3), np.uint8)).shape == (3, 64, 44)


def test_app_export(tmp_path):
    p = tmp_path / "x.jsonl"
    rows = [{"ts": i, "matchId": "m1", "tacticalMode": "ATTACK", "ballX": 0.1 * i, "ballY": 0.0, "ballConf": 0.9,
             "possession": 1, "moveX": 0.5, "moveY": 0.5, "button": "A", "durationMs": 80, "reward": 0.1} for i in range(5)]
    rows.append({"ts": 9, "matchId": "m1"})  # incomplete
    p.write_text("\n".join(json.dumps(r) for r in rows))
    d = read_app_export(p)
    assert len(d) == 5 and d.X.shape[1] == VECTOR_DIM and (d.button == 1).all()
    assert np.isclose(d.X[1, 3], 0.1) and d.ep[0] == "app_m1"


def test_evaluate_baseline():
    move = np.array([[1, 0], [0, 1], [0, 0], [1, 0]], np.float32)
    btn = np.array([0, 0, 1, 0])
    r = E.evaluate(move, btn, move, btn, np.array(["a", "a", "b", "b"]))
    assert r["overall"]["move_mse"] == 0 and r["overall"]["button_acc"] == 1
    assert r["baseline"]["majority_button"] == 0 and r["baseline"]["button_acc"] == 0.75
    assert set(r["per_episode"]) == {"a", "b"}


def test_rewards_and_rl_utils():
    hud = np.zeros((30, 5), np.float32)
    hud[10:, 0] = 1
    hud[20:, 1] = 1
    r = compute_rewards(hud, np.ones((30, 2), np.float32) * 0.5, np.zeros(30, int), None, RewardConfig())
    assert r[10] > 14 and r[20] < -9
    ret = returns_to_go(np.array([0, 0, 1.0], np.float32), 0.5)
    assert np.allclose(ret, [0.25, 0.5, 1.0])
    w = compute_weights(ret)
    assert np.isclose(w.mean(), 1.0) and w[2] > w[0]
    m, _ = GaussianNoise(0.5, 0)(np.array([1.0, 0.0]), 0)
    assert np.linalg.norm(m) <= 1.0 + 1e-6
    assert EpsilonRandom(1.0, 0)(np.zeros(2), 0)[1] in (0, 1, 2)


@needs_sample
def test_sample_episode():
    eps, rep = D.load_episodes(SAMPLE)
    assert rep["loaded"] == 1
    ep = eps[0]
    frames = D.read_frames(SAMPLE / "frames.mkv", 50)
    assert len(frames) == 50 and frames[0].shape[1] == 300
    v = D.episode_to_vector(ep, D.read_frames(SAMPLE / "frames.mkv", 400))
    assert v.X.shape[1] == VECTOR_DIM and len(v) > 300
    assert np.isfinite(v.X).all() and (np.hypot(*v.move.T) <= 1.0001).all()


@needs_torch
@needs_sample
def test_tiny_train_and_export(tmp_path):
    from dls_train.bc_model import TrainConfig, load_checkpoint, predict, train_bc
    from dls_train.export_onnx import export_vector_mlp, verify_onnx
    eps, _ = D.load_episodes(SAMPLE)
    d = D.episode_to_vector(eps[0], D.read_frames(SAMPLE / "frames.mkv", 800))
    k = int(len(d) * 0.8)
    cfg = TrainConfig(epochs=3, hidden=16, seed=1)
    hist = train_bc(d.X[:k], d.move[:k], d.button[:k], d.X[k:], d.move[k:], d.button[k:], cfg, tmp_path)
    assert len(hist["train_loss"]) == 3 and hist["train_loss"][-1] < hist["train_loss"][0]
    model, tc, _ = load_checkpoint(tmp_path / "best.pt")
    pm, pb = predict(model, d.X[k:])
    assert pm.shape == (len(d) - k, 2) and pb.shape[1] == 3
    onnx_p, meta_p = export_vector_mlp(model, tmp_path, "t", "0", {"x": 1}, ["ep"], {})
    assert json.loads(meta_p.read_text())["compatibility"] == {"obs": "vector_v1"}
    assert verify_onnx(onnx_p, model) < 1e-4
