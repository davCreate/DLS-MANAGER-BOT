# Vision

All perception runs on the device, in pure Kotlin in `:core`. The app downscales each captured frame with OpenCV to the
configured processing height (default 720 px), then crops the calibrated regions of interest. No pretrained detection
network is used, because none was found to be available for DLS 26 (see "AutoDLS findings" below).

## Regions of interest (from calibration, normalised to the screen)
- **Minimap**: the user drags two markers onto its corners in the calibration editor.
- **B button label**: a patch above the calibrated B button, used for possession.
- **Joystick, A and B**: used for input only. The debug overlay draws them on the frame preview.
- **Full frame**: used for OCR (score, clock, screen titles) and the uniform-frame (loading or black screen) test.

## MinimapAnalyzer
The minimap crop is resampled to the canonical AutoDLS minimap size (135 x 197 px, portrait, our goal at the bottom).
This is the representation AutoDLS records in its 300x255 atlas, so dataset frames can test the same code.

1. **Pitch check**: computes the fraction of green pitch pixels. A crop that is not mostly pitch is reported invalid.
   The confidence comes from that fraction.
2. **Blobs**: connected components of non-pitch pixels, filtered by size.
3. **Ball**: a small, bright, low-saturation (white) blob. The candidate closest to the previous track wins.
4. **Players**: shirt icons of about 8-14 px. The pixels are clustered into two team colours. Kits are only separated when
   the two cluster centres are far enough apart (distance 25 in RGB); otherwise the frame produces no team assignment.
5. **Team identity**: goalkeepers share their team's colour. The kit nearest our (bottom) goal votes "ours" and the one
   nearest the top goal votes "theirs". Assignments are marked `teamColorsStable` only after consistent votes over
   several frames.
6. Every output carries a position in pitch coordinates (x is -1..1 left-right, y is -1..1 with +y towards the opponent
   goal), a timestamp, a confidence and a validity flag.

## Tracking
- **Ball**: a constant-velocity Kalman filter with Mahalanobis gating. A single outlier detection is rejected. When the
  ball is not detected, the track coasts for a short time, then becomes invalid. It never reports a stale position as valid.
- **Possession**: smoothed. A switch needs 3 consistent frames, and a short UNKNOWN keeps the previous value for a limited time.
- **Attacking direction** (`DirectionEstimator`): a least-squares rotation between the joystick commands and the ball/player
  displacement on the minimap, with decaying evidence. The camera prior is used until there is enough consistent evidence.
  The estimate re-adapts after a side switch. Inconsistent evidence is reported as not confident.

## Possession (PossessionClassifier)
DLS changes the label above the B button between attack (shoot) and defence (tackle). The classifier compares the
patch with grey-level templates of both labels taken from the dataset. A flat patch (no button drawn) is UNKNOWN.
On the sample episode, it agreed with AutoDLS's `hud.hold` labels on **96.8 %** of held-out frames. That label is itself
imperfect, so this is agreement, not accuracy.

## HUD text (OcrEngine + HudText)
ML Kit on-device text recognition (bundled model, works offline) runs about every 500 ms off the critical path. `HudText`
turns the raw text into cues: score `n - m`, match clock `mm:ss`, and keywords for pause, half time, full time, replay,
loading and online or multiplayer screens. An online cue blocks gameplay. Keywords are matched as whole words after upper-casing and removing accents, in English, Spanish, Portuguese, French, German, Italian, Turkish and Indonesian (the non-English words are not yet checked against real localised DLS screens).

## Game state (GameStateMachine)
The inputs are: game in foreground (accessibility window events), capture OK, minimap valid and its confidence, B button
visible, uniform frame, and the OCR cues. Rules:
- PLAYING needs several consecutive frames with a valid minimap and a visible B button, and no pause, menu or online cue.
- Pause text leaves PLAYING immediately. A single bad frame blocks gameplay for that frame but keeps the state.
- Uniform frames mean MATCH_LOADING. Half/full-time text means HALF_TIME or MATCH_FINISHED. Game not in the foreground
  means IDLE. A capture failure means ERROR, with recovery once frames arrive again. With no evidence the state is UNKNOWN.
- `allowsGameplay(threshold)` is true only for PLAYING at or above the detection-confidence threshold.

## What was verified (unit tests on real dataset frames and synthetic frames)
| Check | Status |
|---|---|
| Possession on 4 dataset atlas frames (100, 800, 1600, 2400) | PASSED |
| Minimap valid on a dataset frame; full pipeline on dataset frames | PASSED |
| Synthetic ball located; synthetic team assignment becomes stable from goalkeeper votes | PASSED |
| Black image is invalid; flat patch is UNKNOWN; OCR score, clock and keyword parsing | PASSED |
| Kalman tracking (constant velocity, coasting, outlier rejection) | PASSED |
| Ball or player detection accuracy on live DLS 26 screen captures | NOT VERIFIED (no device) |
| Ball detection accuracy measured against labels | NOT MEASURED |

## AutoDLS findings
- The dataset (`tqk2811/AutoDLS-facts-fact1-raw`) was inspected through metadata and one small sample episode (31 MB).
  The ~47 GB of video was not downloaded.
- The dataset ships **no pretrained weights**. Its atlas is a re-rendered composition (minimap and HUD patches), not raw
  phone frames, so a model trained on it cannot be assumed to work on the app's crops.
- Labels such as `hud.hold` are produced by AutoDLS's own detectors and are noisy, so they were used for agreement checks only.
