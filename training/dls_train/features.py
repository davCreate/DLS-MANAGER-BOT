"""Observation modes.

(a) `atlas_minimap`: the 135x197 minimap crop of the dataset atlas, downscaled. WARNING: these pixels
    are NOT automatically compatible with the Android pipeline (different capture, scaling, colour
    path). Models trained on them are for research/offline comparison only.
(b) `vector` (vector_v1): low-dimensional features the Android app can also compute. This is the
    BRIDGE between dataset and app. Layout (VECTOR_FIELDS):
      ball_x, ball_y in [-1,1] (+y toward opponent goal), ball_conf [0,1], ball_vx, ball_vy (per step,
      clipped [-1,1]), possession in {-1,0,1} (1 = us), nearest_opp_dist [0,1] (1 = unknown/far),
      n_opp, n_team (count / 11).
The atlas ball detector is a crude heuristic (white compact blob); expect noisy labels.
"""
from __future__ import annotations
import cv2
import numpy as np

from .dataset import crop_region

VECTOR_FIELDS = ["ball_x", "ball_y", "ball_conf", "ball_vx", "ball_vy",
                 "possession", "nearest_opp_dist", "n_opp", "n_team"]
VECTOR_DIM = len(VECTOR_FIELDS)
MINIMAP_OUT_HW = (64, 44)  # (h, w)


def atlas_minimap(frame: np.ndarray, out_hw=MINIMAP_OUT_HW) -> np.ndarray:
    """Minimap crop -> float32 CHW in [0,1], resized to out_hw."""
    m = crop_region(frame, "minimap")
    m = cv2.resize(m, (out_hw[1], out_hw[0]), interpolation=cv2.INTER_AREA)
    return (m.astype(np.float32) / 255.0).transpose(2, 0, 1)


def _blobs(mask: np.ndarray, min_area: int, max_area: int):
    n, _, st, cen = cv2.connectedComponentsWithStats(mask.astype(np.uint8), connectivity=8)
    out = []
    for i in range(1, n):
        x, y, w, h, a = st[i]
        if min_area <= a <= max_area:
            out.append((float(cen[i][0]), float(cen[i][1]), int(w), int(h), int(a)))
    return out


def detect_ball(minimap_bgr: np.ndarray):
    """White compact blob. Returns (x, y, conf) in [-1,1] (+y = up = toward opponent goal) or None.
    Score = compactness (fill ratio of bbox, aspect ~1). Heuristic: pitch lines/nets also white."""
    hsv = cv2.cvtColor(minimap_bgr, cv2.COLOR_BGR2HSV)
    mask = (hsv[..., 1] < 40) & (hsv[..., 2] > 225)
    best, best_s = None, 0.0
    for cx, cy, w, h, a in _blobs(mask, 3, 60):
        fill = a / float(w * h)
        aspect = min(w, h) / float(max(w, h))
        s = fill * aspect
        if s > best_s:
            best, best_s = (cx, cy), s
    if best is None or best_s < 0.4:
        return None
    H, W = minimap_bgr.shape[:2]
    return (best[0] / W * 2 - 1, 1 - best[1] / H * 2, float(min(1.0, best_s)))


def detect_players(minimap_bgr: np.ndarray):
    """Kit icons. ASSUMPTION (from sample frames): yellow = our team, dark = opponents.
    Returns (team_xy, opp_xy) lists in [-1,1] coords."""
    hsv = cv2.cvtColor(minimap_bgr, cv2.COLOR_BGR2HSV)
    H, W = minimap_bgr.shape[:2]
    yellow = (hsv[..., 0] > 18) & (hsv[..., 0] < 38) & (hsv[..., 1] > 130) & (hsv[..., 2] > 150)
    dark = hsv[..., 2] < 45
    conv = lambda bl: [(b[0] / W * 2 - 1, 1 - b[1] / H * 2) for b in bl]
    return conv(_blobs(yellow, 6, 200)), conv(_blobs(dark, 12, 300))


def vector_from_parts(ball, prev_ball, possession, opp_xy, n_team) -> np.ndarray:
    """Assemble one vector_v1 row. ball/prev_ball: (x,y,conf)|None."""
    v = np.zeros(VECTOR_DIM, np.float32)
    v[6] = 1.0
    if ball is not None:
        v[0:3] = ball
        if prev_ball is not None:
            v[3:5] = np.clip([ball[0] - prev_ball[0], ball[1] - prev_ball[1]], -1, 1)
        if opp_xy:
            d = min(np.hypot(ball[0] - x, ball[1] - y) for x, y in opp_xy)
            v[6] = min(1.0, d / 2.0)
    v[5] = possession
    v[7] = min(len(opp_xy), 11) / 11.0
    v[8] = min(n_team, 11) / 11.0
    return v


def atlas_vector_features(frames, hud) -> np.ndarray:
    """vector_v1 features for a frame list (None = missing -> zero row w/ unknown dist).
    Possession comes from the (noisy) detector HUD: hold=1 -> +1, lost=1 -> -1. Ball velocity is the
    position delta to the previous row where both detections exist."""
    X = np.zeros((len(frames), VECTOR_DIM), np.float32)
    prev = None
    for i, f in enumerate(frames):
        if f is None:
            X[i, 6] = 1.0
            prev = None
            continue
        mm = crop_region(f, "minimap")
        ball = detect_ball(mm)
        team, opp = detect_players(mm)
        h = hud[i]
        poss = 1 if h[2] > 0 else (-1 if h[3] > 0 else 0)
        X[i] = vector_from_parts(ball, prev, poss, opp, len(team))
        prev = ball
    return X
