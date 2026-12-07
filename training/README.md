# DLS Autopilot offline training (optional)

Offline Python pipeline: behaviour cloning (BC) on the public AutoDLS dataset
(`tqk2811/AutoDLS-facts-fact1-raw`) and on experience exported by the Android app. Not needed to build or
run the app. The RL scaffold (`dls_train/rl/`) is independent and NOT connected to the live app.

## Setup
```
pip install numpy opencv-python-headless pyyaml pytest
pip install torch --index-url https://download.pytorch.org/whl/cpu   # optional: data tools work without it
pip install onnx onnxruntime                                          # ONNX export / verification
```

## Commands (run from `training/`)
```
python scripts/download_sample.py --include ep_<id> --yes     # ONE episode only; full dataset is ~47 GB
python scripts/inspect_episode.py <dir>                       # dir holding ep_*/ or ep.jsonl+frames.mkv
python scripts/train_bc.py --data <dir> [--app-export exp.jsonl] --out runs/bc1 --epochs 10
python scripts/eval_bc.py  --ckpt runs/bc1/best.pt --data <dir> --split runs/bc1/split.json
python scripts/export.py   --ckpt runs/bc1/best.pt --out export --model-id dls_bc_vec --version 0.1.0
python -m dls_train.rl.experiment config.json                 # offline AWR; JSON or YAML config
python -m pytest tests
```
Experiment config keys: `name, seed, data_root, out_root, reward{...}, awr{mode,beta,gamma}, train{epochs,hidden,...}`.
Run dir is `<out_root>/<name>_seed<seed>` (config copy, checkpoint, result.json).

## Observation modes
- `vector` (`vector_v1`, 9 floats): ball x/y in [-1,1] (+y toward opponent goal), ball confidence, ball velocity,
  possession {-1,0,1}, nearest-opponent distance, opponent/team counts. This is the bridge to the Android app
  and the only exportable mode (ONNX opset 17, metadata JSON with `compatibility: {"obs": "vector_v1"}`).
- `atlas_minimap`: 135x197 minimap crop downscaled to 64x44. Atlas pixels are NOT automatically compatible
  with the Android pipeline. Research only.

App experience JSONL (`ts, matchId, tacticalMode, ballX, ballY, ballConf, possession, moveX, moveY, button,
durationMs, reward`) converts to the same vector dataset via `dls_train.app_export.read_app_export`.

## Limitations (honest)
- Labels are noisy: HUD/possession come from a detector; the minimap ball detector is a crude
  white-blob heuristic (finds the ball in only ~20% of sample frames) and the yellow=us / dark=opponent kit
  colours are an assumption.
- Recorded actions come from an RL agent in a forced-action regime, not human play; BC clones that agent,
  including its quirks. Majority-button baseline is hard to beat (button 0 dominates).
- Atlas vs Android domain gap: feature distributions from the atlas may differ from the app's detector.
- The dataset ships no pretrained weights (only YOLO training data); `agent_ckpt` in meta is a path on the
  author's machine, not a downloadable file.
- Legacy 300x257 atlas layout for the B/HUD regions is an assumption (see `dataset.atlas_regions`).
- Decoders report 256 rows for the 300x255 atlas (even padding); both are accepted.
- Alignment uses frame i == step i by decoding; the first step (reset, no action) is dropped.
- A single episode gives only a time-based val split (not episode-independent); use many episodes for real splits.
- The AWR scaffold uses return-to-go minus mean as advantage (no value network).
