# DLS Autopilot v0.1: implementation report

Date: 2026-11-30. Build: debug and release, versionName 0.1.0, minSdk 29, targetSdk 35.

## Summary
The source project is complete. It builds reproducibly into installable debug and signed release APKs, and every automated test passes:
62 core JVM tests, 19 app tests (Robolectric and JVM) and 15 Python tests. Installation, launch and the update check
were run on an Android 14 emulator. No phone was available, so overlay behaviour, capture, gestures and, most
importantly, a real offline DLS 26 gameplay sequence are **NOT VERIFIED**. Do not treat v0.1 as a proven autonomous player until those
on-device tests have been run.

## Deliverables
| # | Deliverable | Implementation | Status |
|---|---|---|---|
| 1 | Native Android project | `:core` (JVM) and `:app` modules, Gradle Kotlin DSL, AGP 8.7.3, Kotlin 2.0.21 | Done, builds |
| 2 | Professional UI | Compose, dark theme with green/cyan accents. Tabs: Home, Setup, Learning, Debug, Settings | Done (not seen on a device) |
| 3 | Floating overlay | `AutopilotService` + `OverlayPanel`: draggable, expandable stats and settings, START/PAUSE/RESUME/EMERGENCY STOP/CLOSE | Done |
| 4 | MediaProjection capture | Consent activity, FGS `mediaProjection`, VirtualDisplay + ImageReader on a HandlerThread, latest-frame-wins | Done |
| 5 | Accessibility input | `GestureEngine`: continued strokes for the joystick, tap/hold buttons, cancel, `releaseAll`, joystick deadline | Done |
| 6 | Calibration | Full-screen editor (joystick centre and radius, A, B and its radius, minimap corners), normalised, stored in Room | Done |
| 7 | Preprocessing | OpenCV downscale and colour conversion, ROI crops, canonical minimap resample | Done |
| 8 | Ball and minimap detection | `MinimapAnalyzer` heuristic + Kalman tracker | Baseline heuristic |
| 9 | Possession | B-button label templates (96.8 % agreement with AutoDLS labels on the sample) | Done |
| 10 | Game state machine | 10 states, hysteresis, timeouts, online block | Done |
| 11 | Deterministic policy | `BaselinePolicy` behind the `Policy` interface: hierarchical modes ATTACK…UNCERTAIN | Done |
| 12 | Autonomous sequences | Engine loop: perception, state, policy, gestures, outcome | Implemented, **NOT VERIFIED in a match** |
| 13 | Emergency stop | Overlay button, `releaseAll`, session end | Done (unit-level only) |
| 14 | Experience DB | Room: sessions, decisions, events, policy versions, calibrations | Done, tested |
| 15 | Metrics | `PerformanceMetrics`, observed values only | Done |
| 16 | Adaptive parameters | `AdaptiveLearner`: bounded rules, minimum 12 samples | Done |
| 17 | Learning dashboard | Three separated layers, trends, versions, log | Done |
| 18 | Versioning | `policy_versions` with config, provenance, metrics, compatibility | Done, tested |
| 19 | Baseline restore | Repository and UI | Done, tested |
| 20 | Tests | Core, app (Robolectric) and Python | See below |
| 21 | Documentation | README and docs/* | Done |
| 22 | Reproducible APK | `./gradlew :app:assembleDebug` | Done |
| 23 | In-app updates | `UpdateManager`: GitHub Releases check, ABI-matched APK, SHA-256 and package/versionCode checks, PackageInstaller session; `release.yml` publishes signed APKs on `v*` tags | Done. Release v0.1.0 published (signed locally by `scripts/release.sh`). In-app download and install **NOT VERIFIED** |

## Test results

### Automated tests (run on 2026-11-30)
| Suite | Command | Result |
|---|---|---|
| Core JVM (vision, tracking, state machine, policy, learning, calibration) | `./gradlew :core:test` | **PASSED**: 62 tests, 0 failures (includes 8 multilingual HUD keyword tests) |
| App (Room data layer, GestureEngine safety, update version parsing; Robolectric SDK 34) | `./gradlew :app:testDebugUnitTest` | **PASSED**: 19 tests, 0 failures (10 data, 7 gesture, 2 version) |
| Python training pipeline | `python -m pytest tests` (in `training/`) | **PASSED**: 15 tests |
| APK build | `./gradlew :app:assembleDebug :app:assembleRelease` | **PASSED**. Release (signed, `apksigner verify` OK): arm64-v8a 81 MB, x86_64 116 MB, universal 149 MB |

### Acceptance criteria (spec section 14)
| Criterion | Status | Evidence / note |
|---|---|---|
| Successful installation | PASSED (emulator) | Release x86_64 APK installed and launched on an Android 14 emulator (`dls34`, google_apis x86_64); wizard and Settings rendered. Not yet on a phone. |
| Update check | PASSED (emulator) | "Check now" reached GitHub; with no public release it showed "No release found. If the repository is private, add a read-only token." Release v0.1.0 is now published. Its x86_64 APK passed the `.sha256` check and installed over a 0.0.9 debug build signed with the same key (`adb install -r`, versionCode 9 to 100), so the signing and versionCode chain works. The in-app download and PackageInstaller path NOT VERIFIED: it needs a token in the app while the repository is private. |
| Overlay visibility and movement | NOT VERIFIED | Implemented. Needs a device. |
| Permission handling | NOT VERIFIED | The wizard checks overlay, notifications, accessibility and projection live. |
| Screen capture | NOT VERIFIED | Implemented. Needs a device. |
| Joystick calibration | PARTIAL | `defaultProfileIsValid` and `joystickPointMapsPitchUpToScreenUp` PASSED, and the calibration Room round trip PASSED. Editor UI NOT VERIFIED. |
| Button calibration | PARTIAL | Same as above. |
| Gesture execution and release | PARTIAL | 7 `GestureEngineTest` cases PASSED with a fake dispatcher: halted until armed, one gesture in flight, `releaseAll` ends every stroke and blocks input until re-armed, `idle()` lifts, the joystick deadline lifts a stale stick, a cancelled gesture recovers. Real `dispatchGesture` on a device NOT VERIFIED. |
| Ball detection | PARTIAL | Synthetic ball and the dataset pipeline PASSED. Live DLS frames NOT VERIFIED. |
| Minimap processing | PARTIAL | Dataset frame valid PASSED. Live NOT VERIFIED. |
| Game state detection | PASSED (unit) | 7 state-machine tests. Live NOT VERIFIED. |
| Policy decisions | PASSED (unit) | 13 policy tests: shoot zone and cooldown, pass lanes, avoidance, anti-stuck, press/tackle sparingly, deterministic. |
| Experience persistence | PASSED (unit) | Room decisions round trip and paging. |
| Adaptive parameter updates | PASSED (unit) | Minimum samples, bounded pass preference, dribble avoidance. |
| Policy restoration | PASSED (unit) | `restoreBaseline`, `switchTo`. |
| Emergency stop | PARTIAL | `releaseAll` behaviour PASSED in `GestureEngineTest`. On a device NOT VERIFIED. |
| Capture interruption recovery | PARTIAL | `captureErrorThenRecovery` PASSED (state machine). The Android revoke flow is NOT VERIFIED. |
| Memory stability | NOT VERIFIED | Designed for it (reused buffers, Image closed immediately, conflated queue). Not profiled. |
| **Real gameplay sequence in an offline DLS 26 match** | **NOT VERIFIED** | Requires a phone with DLS 26. This is the most important open test. |

## Known limitations
- **Not tested on a phone.** Only install, launch and the update check ran, on an emulator. DLS cannot run there, so
  capture, gestures and gameplay remain untested.
- **Vision is heuristic.**
  - The minimap analysis relies on colour assumptions: green pitch, white ball, two distinguishable kit colours.
  - Similar kits, unusual minimap skins, or overlays covering the minimap make the frame invalid. The agent then idles
    instead of guessing.
  - The training pipeline's white-blob ball heuristic found the ball in only about 20 % of the sample atlas frames.
- **The 3D pitch view is not analysed.** Only the minimap, the B-button label and OCR text are used. The controlled
  player is approximated by the ball position when we have possession, and otherwise by the teammate nearest the ball. Goals and pitch boundaries are known only in
  minimap coordinates.
- **Possession** depends on the B-button label. The 96.8 % figure is agreement with another detector's labels on one episode.
- **OCR** keywords cover English, Spanish, Portuguese, French, German, Italian, Turkish and Indonesian, matched as whole
  words with accents removed. The non-English words were not checked against the real localised DLS screens. The state machine
  still requires a valid minimap and a visible B button to play.
- **Attacking direction** has to be learned from movement evidence at the start of each match, and after half time.
- **Adaptive learning** is rule-based and slow. It needs at least 12 observed samples per rule. It is not RL.
- **The offline BC model is not useful yet.** On one episode its button accuracy equals the majority-class baseline, and
  the ONNX export is not loaded by the app. The dataset ships no pretrained weights.
- **Capture loss** pauses the agent. RESUME (or START) asks for capture consent again and then continues the same session.
  Android requires that new consent; it cannot be skipped.
- **Updates**: debug and release builds now share the release key, and versionCode follows versionName. A phone with a
  build signed by another key must uninstall it once. While the repository is private, the updater needs a read-only
  token. CI signing secrets are not set; releases are published from this machine with `scripts/release.sh`.
- **APK size** is large (93 MB arm64) because of OpenCV, which is used only for resize and colour conversion.
- Gestures go through `dispatchGesture`. Latency and multitouch behaviour vary by device and were not measured.

## Roadmap (v0.2+)
1. **On-device validation**:
   - Run the setup wizard and input test on a Samsung phone.
   - Record diagnostics from real offline matches.
   - Measure processing FPS, gesture latency and memory over 30 minutes.
   - Fix whatever fails.
2. **Labelled live frames**: build a small labelled set from exported debug screenshots, then measure ball, player and
   possession accuracy on the phone's own crops.
3. **Learned detector**: a small on-device detector (TFLite or ONNX Runtime) for the ball and players on the minimap, and
   possibly the 3D view. Keep the heuristic as a fallback.
4. **Model loading**: load an ONNX policy behind the existing `Policy` interface, gated by the version's compatibility
   field and an offline evaluation gate. Keep the baseline for restore.
5. **Training data**: train BC and offline RL on many episodes, with episode-independent splits and app exports, and
   only promote a model that beats the baseline on held-out data.
6. **Contextual bandits**: choose between tactical options per situation, as an alternative to fixed rules.
7. **Smaller APK**: replace OpenCV with platform scaling, or use the OpenCV core module only.
8. **Localisation**: verify the OCR keyword sets against real localised DLS screens, and add more languages.
