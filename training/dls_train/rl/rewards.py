"""Configurable reward from recorded facts. Keys mirror the dataset's reward_config where sensible."""
from __future__ import annotations
from dataclasses import dataclass, fields

import numpy as np


@dataclass
class RewardConfig:
    goal: float = 15.0
    concede: float = 10.0
    steal: float = 0.2          # possession -> us
    lose_ball: float = 0.2      # possession -> them (penalty)
    ball_progress: float = 1.0  # per unit of ball_y gain (toward opponent goal)
    ball_idle: float = 0.002    # penalty per step with no move and no button
    time_penalty: float = 0.0003
    possession_debounce_frames: int = 6

    @staticmethod
    def from_dict(d: dict | None) -> "RewardConfig":
        names = {f.name for f in fields(RewardConfig)}
        return RewardConfig(**{k: v for k, v in (d or {}).items() if k in names})


def _debounce(p: np.ndarray, n: int) -> np.ndarray:
    """Possession changes only once a new value persisted for n steps."""
    out, cur, cand, cnt = p.copy(), (p[0] if len(p) else 0), None, 0
    for i, v in enumerate(p):
        if v == cur:
            cand, cnt = None, 0
        else:
            cnt = cnt + 1 if v == cand else 1
            cand = v
            if cnt >= n:
                cur, cand, cnt = v, None, 0
        out[i] = cur
    return out


def compute_rewards(hud: np.ndarray, move: np.ndarray, button: np.ndarray, X: np.ndarray | None,
                    cfg: RewardConfig) -> np.ndarray:
    """Per-step rewards for ONE episode sequence.
    hud: (N,5) us,them,hold,lost,red (detector output, noisy). X: vector_v1 rows or None."""
    n = len(hud)
    r = np.full(n, -cfg.time_penalty, np.float32)
    if n < 2:
        return r
    r[1:] += cfg.goal * (np.diff(hud[:, 0]) > 0) - cfg.concede * (np.diff(hud[:, 1]) > 0)
    poss = _debounce(np.where(hud[:, 2] > 0, 1, np.where(hud[:, 3] > 0, -1, 0)), cfg.possession_debounce_frames)
    dp = np.diff(poss)
    r[1:] += cfg.steal * ((dp > 0) & (poss[1:] == 1)) - cfg.lose_ball * ((dp < 0) & (poss[1:] == -1))
    if X is not None:
        conf = X[:, 2] > 0.5
        dy = np.diff(X[:, 1]) * (conf[1:] & conf[:-1])
        r[1:] += cfg.ball_progress * np.clip(dy, -0.2, 0.2)
    r -= cfg.ball_idle * ((np.hypot(move[:, 0], move[:, 1]) < 0.05) & (button == 0))
    return r.astype(np.float32)
