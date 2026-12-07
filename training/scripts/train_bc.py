"""Train a vector-mode BC MLP; split by episode. Saves best.pt/last.pt, config, split.json, val metrics.
usage: python scripts/train_bc.py --data <dir> [--app-export f.jsonl] --out runs/bc1 --epochs 10"""
import argparse
import json
from pathlib import Path

import _common
import numpy as np
from dls_train.bc_model import TrainConfig, load_checkpoint, predict, train_bc
from dls_train.dataset import split_episodes
from dls_train.evaluate import evaluate


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data")
    ap.add_argument("--app-export")
    ap.add_argument("--out", required=True)
    ap.add_argument("--epochs", type=int, default=10)
    ap.add_argument("--hidden", type=int, default=64)
    ap.add_argument("--lr", type=float, default=1e-3)
    ap.add_argument("--seed", type=int, default=0)
    ap.add_argument("--val-frac", type=float, default=0.2)
    ap.add_argument("--min-steps", type=int, default=300)
    ap.add_argument("--val-split-by", choices=["episode", "time"], default="episode",
                    help="time: fallback when only ONE episode exists (last val-frac of steps)")
    a = ap.parse_args()
    d = _common.load_vector_data(a.data, a.app_export, a.min_steps)
    ids = sorted(set(d.ep.tolist()))
    if len(ids) >= 2:
        tr_ids, va_ids = split_episodes(ids, a.val_frac, a.seed)
        tr, va = d.select(tr_ids), d.select(va_ids)
    else:
        print("WARNING: single episode; using last %.0f%% of steps as val (not episode-independent)" % (a.val_frac * 100))
        k = int(len(d) * (1 - a.val_frac))
        tr_ids, va_ids = ids, ids
        tr = type(d)(d.X[:k], d.move[:k], d.button[:k], d.ep[:k], d.reward[:k])
        va = type(d)(d.X[k:], d.move[k:], d.button[k:], d.ep[k:], d.reward[k:])
    cfg = TrainConfig(mode="vector", hidden=a.hidden, epochs=a.epochs, lr=a.lr, seed=a.seed, val_frac=a.val_frac)
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    (out / "split.json").write_text(json.dumps({"train": tr_ids, "val": va_ids, "seed": a.seed}, indent=2))
    extra = {"episodes": ids, "n_train": len(tr), "n_val": len(va)}
    train_bc(tr.X, tr.move, tr.button, va.X, va.move, va.button, cfg, out, extra)
    model, _, _ = load_checkpoint(out / "best.pt")
    pm, pb = predict(model, va.X)
    res = evaluate(pm, pb, va.move, va.button, va.ep)
    res.pop("per_episode", None)
    (out / "val_metrics.json").write_text(json.dumps(res, indent=2))
    print(json.dumps(res, indent=2))


if __name__ == "__main__":
    main()
