"""AutoDLS dataset IO: JSONL, filtering, atlas regions, frame/step alignment, splits, action normalization."""
from __future__ import annotations
import json
import math
from dataclasses import dataclass, field
from pathlib import Path

import numpy as np

BUTTON_NAMES = ["none", "A", "B"]


def read_jsonl(path) -> list[dict]:
    """Read a JSONL file; empty (0-byte) or missing files give []. Bad lines are skipped."""
    p = Path(path)
    if not p.exists() or p.stat().st_size == 0:
        return []
    out = []
    for line in p.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line:
            continue
        try:
            out.append(json.loads(line))
        except json.JSONDecodeError:
            pass
    return out


def normalize_action(action) -> tuple[np.ndarray, int] | None:
    """Clamp move to unit circle; button one-hot (or int) -> index. None if action missing/bad."""
    if not action:
        return None
    try:
        mx, my = (float(v) for v in action["move"])
        b = action.get("button", 0)
    except (KeyError, TypeError, ValueError):
        return None
    if not (math.isfinite(mx) and math.isfinite(my)):
        return None
    if isinstance(b, (list, tuple)):
        b = int(np.argmax(b)) if len(b) else 0
    b = int(b)
    if b not in (0, 1, 2):
        return None
    n = math.hypot(mx, my)
    if n > 1.0:
        mx, my = mx / n, my / n
    return np.array([mx, my], np.float32), b


def atlas_regions(w: int, h: int) -> dict[str, tuple[int, int, int, int]]:
    """Return {name: (x, y, w, h)} atlas rects, dispatched on frame size.

    300x255 (decoders report 256 for the even-padded stream): minimap (0,0,135,197),
    possession/B (135,0,160,156), HUD (0,197,300,58).
    300x257 legacy (before 2026-07-27): minimap 137x199 at (0,0). ASSUMPTION: B at (137,0) and
    HUD at (0,199); sizes of those two regions are unchanged. Padded 258 is treated as 257.
    """
    if w == 300 and h in (255, 256):
        return {"minimap": (0, 0, 135, 197), "possession_b": (135, 0, 160, 156), "hud": (0, 197, 300, 58)}
    if w == 300 and h in (257, 258):
        return {"minimap": (0, 0, 137, 199), "possession_b": (137, 0, 160, 156), "hud": (0, 199, 300, 58)}
    raise ValueError(f"unknown atlas size {w}x{h}")


def crop_region(frame: np.ndarray, name: str) -> np.ndarray:
    h, w = frame.shape[:2]
    x, y, rw, rh = atlas_regions(w, h)[name]
    return frame[y:y + rh, x:x + rw]


def read_frames(mkv, max_frames: int | None = None) -> list[np.ndarray]:
    """Decode all frames (BGR). Frames are counted by decoding, never from metadata."""
    import cv2
    cap = cv2.VideoCapture(str(mkv))
    frames = []
    while max_frames is None or len(frames) < max_frames:
        ok, f = cap.read()
        if not ok:
            break
        frames.append(f)
    cap.release()
    return frames


def alignment_report(n_frames: int, step_ids, meta: dict | None = None) -> dict:
    """Frame i == step i. Report mismatch between decoded frames, jsonl steps and metadata."""
    n_steps = len(step_ids)
    max_step = int(max(step_ids)) if n_steps else -1
    mf = (meta or {}).get("frames", {})
    n_fed = mf.get("n_fed")
    return {
        "n_frames_decoded": n_frames, "n_steps": n_steps, "max_step": max_step,
        "steps_without_frame": int(sum(1 for s in step_ids if s >= n_frames)),
        "frames_without_step": max(0, n_frames - (max_step + 1)),
        "meta_n_fed": n_fed, "meta_incomplete": mf.get("incomplete"),
        "meta_n_fed_mismatch": n_fed is not None and n_fed != n_frames,
        "ok": max_step < n_frames,
    }


@dataclass
class Episode:
    ep_id: str
    step: np.ndarray            # (N,) step index == frame index
    move: np.ndarray            # (N,2) normalized
    button: np.ndarray          # (N,)
    hud: np.ndarray             # (N,5) us, them, hold, lost, red
    keep: np.ndarray            # (N,) bool, False = stalled segment
    meta: dict = field(default_factory=dict)
    mkv: Path | None = None
    stats: dict = field(default_factory=dict)

    def __len__(self):
        return int(self.keep.sum())


def stalled_mask(move, button, min_len=120, eps=0.05) -> np.ndarray:
    """True where move~0 and no button for >= min_len consecutive steps."""
    idle = (np.hypot(move[:, 0], move[:, 1]) < eps) & (button == 0)
    out = np.zeros(len(idle), bool)
    i = 0
    while i < len(idle):
        if idle[i]:
            j = i
            while j < len(idle) and idle[j]:
                j += 1
            if j - i >= min_len:
                out[i:j] = True
            i = j
        else:
            i += 1
    return out


def build_episode(records: list[dict], ep_id: str, meta: dict | None = None, mkv=None,
                  min_steps: int = 300, stall_len: int = 120) -> Episode | None:
    """Drop non-PLAYING, invalid, action-less steps and stalled segments. None if empty/too short."""
    if not records:
        return None
    rows = []
    n_state = n_invalid = n_noact = 0
    for r in records:
        if (r.get("info") or {}).get("state") != "PLAYING":
            n_state += 1
            continue
        if not r.get("valid", True):
            n_invalid += 1
            continue
        a = normalize_action(r.get("action"))
        if a is None:
            n_noact += 1
            continue
        h = r.get("hud") or {}
        rows.append((int(r["step"]), a[0], a[1], [h.get(k, 0) for k in ("us", "them", "hold", "lost", "red")]))
    if not rows:
        return None
    step = np.array([r[0] for r in rows])
    move = np.stack([r[1] for r in rows]).astype(np.float32)
    button = np.array([r[2] for r in rows])
    hud = np.array([r[3] for r in rows], np.float32)
    stall = stalled_mask(move, button, stall_len)
    keep = ~stall
    stats = {"raw": len(records), "non_playing": n_state, "invalid": n_invalid,
             "no_action": n_noact, "stalled": int(stall.sum()), "kept": int(keep.sum())}
    if keep.sum() < min_steps:
        return None
    return Episode(ep_id, step, move, button, hud, keep, meta or {}, Path(mkv) if mkv else None, stats)


def find_episodes(root) -> list[tuple[str, Path, Path | None, Path | None]]:
    """(id, jsonl, meta, mkv). Supports `ep_<id>/!ep_<id>.jsonl` layout and a flat dir holding ep.jsonl."""
    root = Path(root)
    flat = root / "ep.jsonl"
    if flat.exists():
        m, v = root / "meta.json", root / "frames.mkv"
        return [(root.name, flat, m if m.exists() else None, v if v.exists() else None)]
    out = []
    for d in sorted(root.glob("ep_*")):
        j = d / f"!{d.name}.jsonl"
        if not j.exists():
            continue
        m = d / f"!meta_{d.name.split('_', 1)[1]}.json"
        v = d / "frames.mkv"
        out.append((d.name, j, m if m.exists() else None, v if v.exists() else None))
    return out


def load_episodes(root, min_steps=300, stall_len=120, skip_eval=False) -> tuple[list[Episode], dict]:
    """Load + filter all episodes under root. Returns (episodes, report)."""
    eps, rep = [], {"found": 0, "empty": 0, "too_short": 0, "eval_skipped": 0, "loaded": 0}
    for eid, j, m, v in find_episodes(root):
        rep["found"] += 1
        recs = read_jsonl(j)
        if not recs:
            rep["empty"] += 1
            continue
        meta = json.loads(m.read_text(encoding="utf-8")) if m else {}
        if skip_eval and meta.get("eval"):
            rep["eval_skipped"] += 1
            continue
        ep = build_episode(recs, eid, meta, v, min_steps, stall_len)
        if ep is None:
            rep["too_short"] += 1
            continue
        eps.append(ep)
        rep["loaded"] += 1
    return eps, rep


def split_episodes(ids: list[str], val_frac=0.2, seed=0) -> tuple[list[str], list[str]]:
    """Seeded, reproducible split BY EPISODE (input order irrelevant)."""
    ids = sorted(set(ids))
    perm = np.random.RandomState(seed).permutation(len(ids))
    n_val = min(max(1, int(round(len(ids) * val_frac))), len(ids) - 1) if len(ids) > 1 else 0
    return sorted(ids[i] for i in perm[n_val:]), sorted(ids[i] for i in perm[:n_val])


@dataclass
class VectorData:
    """Vector-mode dataset. X: (N, VECTOR_DIM); ep: episode id per row; reward per row."""
    X: np.ndarray
    move: np.ndarray
    button: np.ndarray
    ep: np.ndarray
    reward: np.ndarray

    def __len__(self):
        return len(self.X)

    def select(self, ids) -> "VectorData":
        m = np.isin(self.ep, list(ids))
        return VectorData(self.X[m], self.move[m], self.button[m], self.ep[m], self.reward[m])

    @staticmethod
    def concat(parts: list["VectorData"]) -> "VectorData":
        return VectorData(*(np.concatenate([getattr(p, k) for p in parts])
                            for k in ("X", "move", "button", "ep", "reward")))

    def save(self, path):
        np.savez_compressed(path, X=self.X, move=self.move, button=self.button, ep=self.ep, reward=self.reward)

    @staticmethod
    def load(path) -> "VectorData":
        d = np.load(path, allow_pickle=False)
        return VectorData(d["X"], d["move"], d["button"], d["ep"], d["reward"])


def episode_to_vector(ep: Episode, frames: list[np.ndarray] | None = None) -> VectorData:
    """Decode frames, derive vector features for kept steps (steps lacking a frame are dropped).
    Reward column is filled by rl.rewards when needed; here zeros."""
    from .features import atlas_vector_features
    frames = frames if frames is not None else read_frames(ep.mkv)
    X_all = atlas_vector_features([frames[s] if s < len(frames) else None for s in ep.step], ep.hud)
    m = ep.keep & (ep.step < len(frames))
    n = int(m.sum())
    return VectorData(X_all[m], ep.move[m], ep.button[m], np.array([ep.ep_id] * n), np.zeros(n, np.float32))
