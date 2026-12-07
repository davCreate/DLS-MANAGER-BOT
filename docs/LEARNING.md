# Learning

DLS Autopilot keeps three layers apart. The Learning tab shows them as three separate cards.

| Layer | What it is | Where it runs | Status in v0.1 |
|---|---|---|---|
| 1. Data collection | Every decision, plus its observed context and outcome, is stored in Room | Phone | Implemented |
| 2. Adaptive parameter updates | Bounded, rule-based changes to interpretable policy parameters, versioned | Phone | Implemented |
| 3. Neural-network training | Behaviour cloning or offline RL on exported or public data | PC (optional `training/`) | Pipeline only. **No network has been trained on a device, and no model is shipped or loaded by the app.** |

## 1. Experience collection
`decisions` table (Room, file `dls_autopilot.db`). For each decision it stores:
- the timestamp and session;
- the tactical mode, movement vector, button, hold time, action duration and policy confidence;
- the ball position, confidence and validity, the teammate and opponent positions, and the possession estimate and its confidence;
- the score when it was read;
- the subsequent observation summary, and the outcome label (SUCCESS, FAILURE, NEUTRAL, UNOBSERVED) with its reward.

Outcomes are assigned by `OutcomeEvaluator` after a short look-ahead window. For example:
- A pass is a success if possession is kept, and a failure if it is lost.
- A dribble that loses the ball is a failure.
- A press or tackle followed by regaining possession is a recovery.
- A goal is detected only from a change in the OCR score.

When the evidence that follows is missing or uncertain, the label is **UNOBSERVED** and does not count in any metric.
Writes are batched every 2 s. Full-resolution screenshots are never stored. Optional debug screenshots (640 px JPEG,
1 Hz, maximum 300 files) can be enabled in Settings.

## 2. Performance metrics (per session)
`PerformanceMetrics` is computed from observed data only. A value that could not be observed is `null` and appears as a gap
in the trend charts. The metrics are:
- possession retention, and passes attempted and successful;
- shots;
- goals scored and conceded (only when the score was read);
- ball recoveries;
- unproductive movement and repeated ineffective actions;
- detection reliability (the share of frames with a valid ball and minimap) and mean reward.

## 3. Adaptive updates (`AdaptiveLearner`)
The learner runs at session end over recent observed decisions. Each rule needs at least **12** observed samples of its
kind. Each rule moves one parameter by a small, bounded step, and records the evidence as text, for example
"pass success 31% of 26".

| Evidence | Parameter moved |
|---|---|
| Shots that mostly give the ball away | `shootMinY` (shoot from closer) |
| Low or high pass success rate | `passPreference` (pass less or more) |
| Dribbles often lose the ball | `avoidRadius` / `avoidWeight` up |
| Dribbles keep the ball and make progress | `durationScale` up (longer commands) |
| Press or tackle recovery rate | `pressCooldownMs`, `tackleCooldownMs` |

Every update is stored as a **new policy version** (`policy_versions` table) with:
- model id, version, kind (BASELINE or ADAPTIVE) and parent;
- the parameters JSON, the list of changes with evidence, and the evaluation metrics;
- the dataset provenance (the session ids) and compatibility information.

The baseline row is never modified. With "auto-activate" off, new versions stay as candidates. From the Learning tab,
the user can activate any version or **Restore baseline**. The engine reloads the parameters immediately.

This is **not** reinforcement learning. It is an interpretable rule set over observed outcome statistics.

## 4. Optional offline pipeline (`training/`)
The pipeline covers JSONL reading, episode filtering, observation and action alignment, invalid-data removal, time-based
train/validation splits, action normalisation, behaviour cloning, evaluation, ONNX export with metadata, and an offline
AWR (advantage-weighted regression) experiment scaffold with seeds, checkpoints and a reward config. See
[training/README.md](../training/README.md). The app's **Export diagnostics** zip contains `decisions.jsonl` in the format
the pipeline reads (`dls_train.app_export`).

Offline result, on one sample AutoDLS episode only, with a time-based split, so it is not a meaningful benchmark:

| Metric | Value |
|---|---|
| Train / validation samples | 2681 / 671 |
| Movement cosine similarity | 0.802 |
| Movement MSE | 0.149 |
| Button accuracy | 0.678, which equals the majority-class baseline (455/671). **No better than majority.** |
| AWR smoke run (n=3352) | loss 1.506 to 1.365. This only shows that the code runs, not that the policy improves. |

The exported ONNX model is **not** bundled with or loaded by the app.
