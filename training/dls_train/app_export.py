"""Reader for the Android app's exported experience JSONL (one JSON per decision):
ts, matchId, tacticalMode, ballX, ballY, ballConf, possession, moveX, moveY, button, durationMs, reward.
Converted into the same vector_v1 dataset. Fields the app does not log (opponents, counts) get
neutral values (dist=1, counts=0); ball velocity = delta to previous decision of the same match."""
from __future__ import annotations
import numpy as np

from .dataset import VectorData, normalize_action, read_jsonl
from .features import vector_from_parts

_BTN = {"none": 0, "a": 1, "b": 2}


def _button(b):
    if isinstance(b, str):
        return _BTN.get(b.strip().lower())
    return b


def read_app_export(path) -> VectorData:
    """Bad/incomplete records are skipped. Episode id = matchId."""
    recs = sorted(read_jsonl(path), key=lambda r: (str(r.get("matchId")), r.get("ts", 0)))
    X, mv, bt, ep, rw = [], [], [], [], []
    prev, prev_match = None, None
    for r in recs:
        try:
            a = normalize_action({"move": [r["moveX"], r["moveY"]], "button": _button(r.get("button", 0))})
            bx, by = float(r["ballX"]), float(r["ballY"])
            conf = float(r.get("ballConf", 0.0))
            poss = int(np.sign(r.get("possession", 0)))
        except (KeyError, TypeError, ValueError):
            continue
        if a is None:
            continue
        mid = str(r.get("matchId"))
        if mid != prev_match:
            prev = None
        ball = (bx, by, conf) if conf > 0 else None
        X.append(vector_from_parts(ball, prev, poss, [], 0))
        prev, prev_match = ball, mid
        mv.append(a[0]); bt.append(a[1]); ep.append("app_" + mid); rw.append(float(r.get("reward", 0.0)))
    return VectorData(np.array(X, np.float32).reshape(-1, len(vector_from_parts(None, None, 0, [], 0))),
                      np.array(mv, np.float32).reshape(-1, 2), np.array(bt, np.int64),
                      np.array(ep, dtype=str), np.array(rw, np.float32))
