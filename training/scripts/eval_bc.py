"""Evaluate a BC checkpoint (vector mode) with baselines and per-episode metrics.
usage: python scripts/eval_bc.py --ckpt runs/bc1/best.pt --data <dir> [--split runs/bc1/split.json]"""
import argparse
import json

import _common
from dls_train.bc_model import load_checkpoint, predict
from dls_train.evaluate import evaluate


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--ckpt", required=True)
    ap.add_argument("--data")
    ap.add_argument("--app-export")
    ap.add_argument("--split", help="split.json; evaluates its val episodes only")
    ap.add_argument("--out")
    a = ap.parse_args()
    d = _common.load_vector_data(a.data, a.app_export)
    if a.split:
        d = d.select(json.load(open(a.split))["val"])
    model, _, _ = load_checkpoint(a.ckpt)
    pm, pb = predict(model, d.X)
    res = evaluate(pm, pb, d.move, d.button, d.ep)
    txt = json.dumps(res, indent=2)
    if a.out:
        open(a.out, "w").write(txt)
    print(txt)


if __name__ == "__main__":
    main()
