"""BC evaluation: move MSE, cosine similarity, button accuracy/confusion, per-episode, baselines."""
from __future__ import annotations
import numpy as np


def _cos(a, b, eps=1e-6):
    na, nb = np.linalg.norm(a, axis=1), np.linalg.norm(b, axis=1)
    ok = (na > 0.05) & (nb > 0.05)  # undefined for ~zero vectors
    if not ok.any():
        return float("nan")
    return float(np.mean(np.sum(a[ok] * b[ok], 1) / (na[ok] * nb[ok] + eps)))


def confusion(pred, true, k=3) -> list[list[int]]:
    c = np.zeros((k, k), int)
    np.add.at(c, (true, pred), 1)
    return c.tolist()


def metrics(pred_move, pred_button, move, button) -> dict:
    return {
        "n": int(len(move)),
        "move_mse": float(np.mean((pred_move - move) ** 2)) if len(move) else float("nan"),
        "move_cos": _cos(pred_move, move) if len(move) else float("nan"),
        "button_acc": float(np.mean(pred_button == button)) if len(move) else float("nan"),
        "confusion_true_by_pred": confusion(pred_button, button),
    }


def baselines(move, button) -> dict:
    """zero-move + majority-button (majority computed on the evaluated set)."""
    maj = int(np.bincount(button, minlength=3).argmax()) if len(button) else 0
    return {"majority_button": maj,
            **metrics(np.zeros_like(move), np.full_like(button, maj), move, button)}


def evaluate(pred_move, pred_logits, move, button, ep=None) -> dict:
    pb = np.asarray(pred_logits).argmax(1) if np.ndim(pred_logits) == 2 else np.asarray(pred_logits)
    res = {"overall": metrics(pred_move, pb, move, button), "baseline": baselines(move, button)}
    if ep is not None:
        res["per_episode"] = {str(e): metrics(pred_move[ep == e], pb[ep == e], move[ep == e], button[ep == e])
                              for e in np.unique(ep)}
    return res
