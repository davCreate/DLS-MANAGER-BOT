# DLS Autopilot v0.1

DLS Autopilot is an Android app that watches Dream League Soccer 2026 through Android screen capture,
interprets the minimap and HUD on the device, and plays **offline** matches by injecting joystick and button
gestures through an accessibility service you enable yourself. It keeps its experience in a local
database and adjusts a small set of interpretable policy parameters from what it observes.

> **Status:** the app builds and every automated test passes. It has **not yet been run against a real DLS 26
> match on a phone**, so end-to-end autonomous play is **NOT VERIFIED**. See [docs/REPORT.md](docs/REPORT.md).

It runs on offline matches only. It never uses root, hidden APIs, game memory or game files. It does not automate
menus, and it sends inputs only while a match is confidently detected as being played.

## Documentation
| Document | Contents |
|---|---|
| [docs/REPORT.md](docs/REPORT.md) | Feature implementation report, test results (PASSED / FAILED / NOT VERIFIED), known limitations, roadmap |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | Modules, data flow, threading, safety design |
| [docs/VISION.md](docs/VISION.md) | Minimap, ball, possession, HUD/OCR and game-state detection, and what was verified on sample data |
| [docs/LEARNING.md](docs/LEARNING.md) | Experience database, metrics, adaptive updates, policy versioning, offline Python pipeline |
| [training/README.md](training/README.md) | Optional offline imitation-learning / RL pipeline |

## Build
Requirements: JDK 17 and Android SDK (platform 35, build-tools). Gradle 8.10.2 is fetched by the wrapper.

```bash
# local.properties
sdk.dir=C\:/Users/<you>/android-dev/sdk        # forward slashes on Windows

export JAVA_HOME=/path/to/jdk-17
./gradlew :core:test :app:testDebugUnitTest      # 62 core + 19 app unit tests
./gradlew :app:assembleDebug
```
Outputs in `app/build/outputs/apk/debug/`:
- `app-arm64-v8a-debug.apk` (~93 MB): install this one on a phone (all current Samsung devices are arm64).
- `app-x86_64-debug.apk`: for emulators.
- `app-universal-debug.apk`: both ABIs.

Install: `adb install -r app/build/outputs/apk/debug/app-arm64-v8a-debug.apk`. You can also copy the APK to the phone and
allow "Install unknown apps".

## Setup on the phone (first-run wizard, 10 steps)
1. Open **DLS Autopilot**. The **Setup** tab walks through each step and shows its live status.
2. Grant **Display over other apps**, then grant notifications (Android 13+).
3. Enable the **DLS Autopilot** accessibility service. On Samsung it is under *Settings › Accessibility › Installed apps*.
   The service only performs gestures. It does not read window content.
4. Start screen capture and accept the system dialog. Choose *Entire screen*, or the DLS app on Android 14+.
5. Open DLS and start a training or offline match. Open the **calibration editor** and drag JOY onto the joystick centre
   and JOY R onto its edge.
6. In the same editor, drag A onto the pass button and B onto the shoot button (B R onto its edge). Drag the two white markers
   onto the minimap corners, then press **SAVE**.
7. Run the **input test**. It covers the screen with a touch pad, so no input reaches the game. It verifies taps, the joystick
   swipe, a held stick plus button, and that release lifts every pointer.
8. Check the captured test frame.
9. Check the vision detections (minimap, ball, players, possession).
10. Press **Finish**. Setup never starts the agent.

## Playing
Open an **offline** match in DLS. On the floating panel, press **START AI**. **PAUSE**, **RESUME** and
**EMERGENCY STOP** are always on the panel, and both PAUSE and EMERGENCY STOP release the joystick and buttons immediately.
Drag the panel by its header and expand it for live stats and settings. The **Debug** tab shows the captured frame, the
detections, the decision and the input status. The **Learning** tab shows the collected experience, the policy versions
(switch or restore the baseline) and the trends. **Export diagnostics** on the Home tab writes a zip of all local data.

## Updates
The app checks this repository's **GitHub Releases** for a newer version when it starts (at most every 6 hours; it can be
turned off in **Settings › App updates**, which also has **Check now**). When a newer release exists, the Home tab shows
**Download and install**. The app downloads the APK for the phone's ABI, checks its SHA-256 against the `.sha256` file
published with it, checks that it is this app with a higher version code, and hands it to the Android installer. Android
asks you to allow "Install unknown apps" once, and shows its own confirmation before installing.

The network is used **only** for this. Gameplay, vision and learning stay on the device, and nothing about your matches is
sent. If the repository is private, GitHub returns 404 to anonymous requests: paste a fine-grained token with read-only
*Contents* access for this repository into **Settings › App updates**. It is stored in app-private storage only.

### Publishing a release
Updates install only when they are signed with the same key as the installed app.
1. One-time: the release key is `keystore/dls-release.jks`, with its passwords in `keystore.properties`. Both are git-ignored.
   **Back them up**: if the key is lost, installed copies can no longer be updated, only uninstalled and reinstalled.
   Optional, for CI releases: add the GitHub Actions secrets `DLS_KEYSTORE_BASE64` (`base64 -w0 keystore/dls-release.jks`), `DLS_KEYSTORE_PASSWORD`,
   `DLS_KEY_ALIAS` and `DLS_KEY_PASSWORD`.
2. Without CI secrets: `scripts/release.sh 0.2.0` builds, signs and publishes the release from this machine; the key
   never leaves it. With the secrets set: push a tag instead. `git tag v0.2.0 && git push origin v0.2.0`. `.github/workflows/release.yml` runs the tests, builds signed
   release APKs (versionCode = major*10000 + minor*100 + patch; local builds use the same rule), and publishes them with their `.sha256` files.
3. Phones running a release-signed build pick it up on their next check.

Debug builds are signed with the same release key when `keystore.properties` exists, so they update cleanly too. A build
signed with any other key (for example a debug APK built before this change) has to be uninstalled once before the first
release-signed APK can be installed.

Local signed build: `./gradlew :app:assembleRelease -PappVersionName=0.2.0 -PappVersionCode=200`.

## Project layout
```
core/       pure-Kotlin JVM module: vision, tracking, state machine, policy, learning (unit-tested)
app/        Android app: capture, accessibility input, overlay, engine, Room DB, Compose UI
training/   optional offline Python pipeline (BC / offline RL / ONNX export), not needed for the app
docs/       documentation
```
