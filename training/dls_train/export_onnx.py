"""Export the vector MLP to ONNX (opset 17) + metadata JSON."""
from __future__ import annotations
import json
from datetime import datetime, timezone
from pathlib import Path

import numpy as np

from .features import VECTOR_DIM, VECTOR_FIELDS


def export_vector_mlp(model, out_dir, model_id: str, version: str, train_config: dict,
                      episode_ids: list[str], eval_metrics: dict | None = None) -> tuple[Path, Path]:
    """Writes <model_id>.onnx and <model_id>.meta.json. Output `move` is tanh'd (2), `button` raw logits (3)."""
    import torch
    out = Path(out_dir)
    out.mkdir(parents=True, exist_ok=True)
    model.eval()
    onnx_path = out / f"{model_id}.onnx"
    torch.onnx.export(model, torch.zeros(1, VECTOR_DIM), str(onnx_path), opset_version=17,
                      input_names=["obs"], output_names=["move", "button"],
                      dynamic_axes={"obs": {0: "batch"}, "move": {0: "batch"}, "button": {0: "batch"}},
                      dynamo=False)
    meta = {
        "model_id": model_id, "version": version,
        "created_utc": datetime.now(timezone.utc).isoformat(),
        "training_config": train_config,
        "dataset_provenance": {"source": "tqk2811/AutoDLS-facts-fact1-raw", "episode_ids": sorted(episode_ids)},
        "eval_metrics": eval_metrics or {},
        "input_schema": {"name": "obs", "dtype": "float32", "shape": ["batch", VECTOR_DIM], "fields": VECTOR_FIELDS},
        "output_schema": {"move": {"shape": ["batch", 2], "range": [-1, 1], "note": "+y toward opponent goal"},
                          "button": {"shape": ["batch", 3], "note": "logits: none, A, B"}},
        "compatibility": {"obs": "vector_v1"},
    }
    meta_path = out / f"{model_id}.meta.json"
    meta_path.write_text(json.dumps(meta, indent=2))
    return onnx_path, meta_path


def verify_onnx(onnx_path, model, n=8) -> float:
    """Max abs diff between torch and onnxruntime outputs on random input."""
    import onnxruntime as ort
    import torch
    x = np.random.RandomState(0).randn(n, VECTOR_DIM).astype(np.float32)
    with torch.no_grad():
        m, b = model(torch.as_tensor(x))
    om, ob = ort.InferenceSession(str(onnx_path)).run(None, {"obs": x})
    return float(max(np.abs(om - m.numpy()).max(), np.abs(ob - b.numpy()).max()))
