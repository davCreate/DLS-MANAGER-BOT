"""Export a vector BC checkpoint to ONNX + metadata JSON.
usage: python scripts/export.py --ckpt runs/bc1/best.pt --out export --model-id dls_bc_vec --version 0.1.0"""
import argparse
import json
from pathlib import Path

import _common  # noqa: F401
from dls_train.bc_model import load_checkpoint
from dls_train.export_onnx import export_vector_mlp, verify_onnx


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--ckpt", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--model-id", default="dls_bc_vec")
    ap.add_argument("--version", default="0.1.0")
    a = ap.parse_args()
    model, tc, cfg = load_checkpoint(a.ckpt)
    if tc.mode != "vector":
        raise SystemExit("only vector-mode MLPs are exportable (atlas CNN is not Android-compatible)")
    vm = Path(a.ckpt).parent / "val_metrics.json"
    metrics = json.loads(vm.read_text()) if vm.exists() else {}
    o, m = export_vector_mlp(model, a.out, a.model_id, a.version, cfg, cfg.get("episodes", []), metrics)
    print("wrote", o, m, "| torch vs onnxruntime max diff:", verify_onnx(o, model))


if __name__ == "__main__":
    main()
