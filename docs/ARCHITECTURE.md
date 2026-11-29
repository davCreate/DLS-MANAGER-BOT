# Architecture

## Modules
- **`:core`** (pure Kotlin/JVM, no Android dependency, so all of it is unit-testable on a PC)
  - `image/RgbImage`: the platform-independent ARGB frame.
  - `calibration/`: `CalibrationProfile` with normalised screen coordinates (`NPoint`, `NormRect`), `validate()`,
    the joystick-point mapping, and `DirectionEstimator`, which learns the rotation between the joystick and the minimap.
  - `vision/`: `MinimapAnalyzer`, `PossessionClassifier` (B-button label templates), `HudText` (OCR text to cues) and
    connected-component `Blobs`.
  - `tracking/`: a constant-velocity Kalman ball tracker and smoothed possession and player tracks.
  - `pipeline/PerceptionPipeline`: combines everything above into a `PerceptionResult(observation, cues, minimap, …)`.
  - `state/GameStateMachine`: the 10 states (IDLE, APP_DETECTED, MAIN_MENU, MATCH_LOADING, PLAYING, HALF_TIME,
    MATCH_FINISHED, PAUSED, UNKNOWN, ERROR), with hysteresis, timeouts and an online-mode block.
  - `policy/`: the `Policy` interface, `BaselinePolicy` (deterministic and hierarchical), and `SemanticButton` mapped to
    `PhysicalButton` by `ButtonMapping`.
  - `learning/`: `OutcomeEvaluator` (assigns observed outcomes and rewards to decisions), `PerformanceMetrics` and
    `AdaptiveLearner` (bounded parameter updates).
- **`:app`** (Android)
  - `capture/`: `ProjectionRequestActivity` (system consent dialog) and `ScreenCapturer` (VirtualDisplay, ImageReader,
    downscale with OpenCV, latest-frame-wins).
  - `input/`: `AutopilotAccessibilityService` and `GestureEngine` (continued strokes for the joystick, button
    press/hold, cancellation, `releaseAll`).
  - `overlay/`: `AutopilotService` (foreground service of type `specialUse`, plus `mediaProjection` once consent is
    given; it hosts the floating panel and tool windows), `OverlayPanel`, and `ToolOverlays` (calibration editor, input test).
  - `engine/AutopilotEngine`: the real-time loop.
  - `vision/OcrEngine`: on-device ML Kit text recognition, using the bundled model, which works offline.
  - `data/`: the Room database (sessions, decisions, events, policy versions, calibrations) and repositories.
  - `update/`: `UpdateManager` (GitHub Releases check, download, verification, PackageInstaller) and its result receiver.
    This is the only code that uses the network.
  - `ui/`: the Compose screens (Home, Setup wizard, Learning, Debug, Settings) and the diagnostics export.

## Data flow (per frame)
```
ImageReader --(latest frame only, CONFLATED channel)--> engine worker thread
  PerceptionPipeline (minimap ROI -> ball/players -> Kalman; B-button patch -> possession)
  OCR every 500 ms (async)          -> HudText cues
  GameStateMachine.update(cues)     -> StateSnapshot
  if RUNNING && accessibility && calibration && snapshot.allowsGameplay(threshold) && decision due:
      BaselinePolicy.decide(observation, tuning) -> AgentAction (pitch coords)
      DirectionEstimator: pitch -> joystick rotation
      GestureEngine.setJoystick / pressButton (A/B via ButtonMapping)
      OutcomeEvaluator.record(...)   -> evaluated later, flushed to Room every 2 s
  else: GestureEngine.idle()        (no input is held outside confident PLAYING)
```
On session end, the engine computes `PerformanceMetrics`, then `AdaptiveLearner` runs over recent decisions. Any update
is stored as a new policy version and activated only when the auto-activate setting is on.

## Threading and resources
- The main thread only renders the UI. Capture callbacks run on a dedicated HandlerThread, and processing runs on a single
  worker thread fed by a conflated channel. That is a bounded queue of 1, so stale frames are dropped and never queued.
- Each `Image` is closed right after it is copied into a reused, downscaled buffer. The processing height is configurable
  (default 720 px). The VirtualDisplay and ImageReader are released on stop and recreated on rotation.
- Database writes are batched (every 2 s). The DAOs are synchronous and called on `Dispatchers.IO` only.
- Debug snapshots (thumbnail, minimap crop) are produced at about 3 Hz, and only while the Debug or Setup screen is visible
  or debug mode is on. Optional debug screenshots are 640 px JPEGs at 1 Hz, capped at 300 files.

## Safety design
- The agent never starts by itself. START is an explicit tap on the overlay, and the wizard never starts gameplay.
- Inputs are allowed only when the state is PLAYING with confidence at or above the threshold, and no online cue was seen
  recently. In any other state, `GestureEngine.idle()` releases every input.
- PAUSE and EMERGENCY STOP call `releaseAll`. It halts the gesture engine, clears the joystick target and queued presses,
  and ends held strokes so that every pointer lifts in the next gesture segment, which is short. No new press is accepted
  until the engine is re-armed by START or RESUME. EMERGENCY STOP also ends the session.
- One gesture is in flight at a time, so there are no overlapping gestures. Each joystick segment has a validity
  deadline, so a stuck stick is released when decisions stop arriving.
- When a full-screen tool window (calibration, input test) opens, the agent is paused.
- Capture interruptions: when the projection stops (user revoke, or the screen-sharing chip is tapped), the engine
  receives `onCaptureStopped`. It releases inputs, puts the state machine in ERROR, and moves a RUNNING agent to PAUSED.
  RESUME (or START) on a PAUSED agent asks for capture consent again, because Android requires new consent for every
  projection, and then resumes the same session. START from any other state ends an open session before starting a new one.
