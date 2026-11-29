"""Reproducible offline-RL experiment runner: `python -m dls_train.rl.experiment config.(json|yaml)`.
Config keys: name, seed, data_root, out_root, reward{...}, awr{mode,beta,gamma}, train{epochs,hidden,...}.
Run dir = <out_root>/<name>_seed<seed> (no git involved): config copy, awr.pt, result.json."""
from __future__ import annotations
import json
import sys
from pathlib import Path

import numpy as np

from ..bc_model import TrainConfig
from ..dataset import episode_to_vector, load_episodes, read_frames
from .offline_rl import compute_weights, returns_to_go, train_awr
from .rewards import RewardConfig, compute_rewards


def load_config(path) -> dict:
    p = Path(path)
    txt = p.read_text(encoding="utf-8")
    if p.suffix in (".yml", ".yaml"):
        import yaml
        return yaml.safe_load(txt)
    return json.loads(txt)


def run_experiment(cfg: dict) -> dict:
    seed = int(cfg.get("seed", 0))
    run_dir = Path(cfg.get("out_root", "runs")) / f"{cfg.get('name', 'exp')}_seed{seed}"
    run_dir.mkdir(parents=True, exist_ok=True)
    (run_dir / "config.json").write_text(json.dumps(cfg, indent=2))
    eps, _ = load_episodes(cfg["data_root"], min_steps=cfg.get("min_steps", 300))
    rc = RewardConfig.from_dict(cfg.get("reward"))
    a = cfg.get("awr", {})
    Xs, Ms, Bs, Rs, ids = [], [], [], [], []
    for ep in eps:
        frames = read_frames(ep.mkv)
        v = episode_to_vector(ep, frames)
        m = ep.keep & (ep.step < len(frames))  # same mask as episode_to_vector
        r = compute_rewards(ep.hud[m], v.move, v.button, v.X, rc)
        Rs.append(returns_to_go(r, a.get("gamma", 0.99)))
        Xs.append(v.X); Ms.append(v.move); Bs.append(v.button); ids.append(ep.ep_id)
    X, M, B, ret = (np.concatenate(z) for z in (Xs, Ms, Bs, Rs))
    w = compute_weights(ret, a.get("mode", "awr"), a.get("beta", 1.0))
    tc = TrainConfig(**{**cfg.get("train", {}), "seed": seed})
    hist = train_awr(X, M, B, w, tc, run_dir, {"episodes": ids})
    out = {"run_dir": str(run_dir), "n": int(len(X)), "episodes": ids, "history": hist,
           "weight_stats": {"min": float(w.min()), "max": float(w.max()), "mean": float(w.mean())}}
    (run_dir / "result.json").write_text(json.dumps(out, indent=2))
    return out


if __name__ == "__main__":
    print(json.dumps(run_experiment(load_config(sys.argv[1])), indent=2)[:1500])
