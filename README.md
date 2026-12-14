<div align="center">

# ⚽ DLS Autopilot

**Autonomous Offline Manager & Error-Driven AI Coach for Dream League Soccer (DLS 26 / 27)**

[![Website](https://img.shields.io/badge/Website-Live%20Site-00E676?style=for-the-badge&logo=googlechrome&logoColor=black)](https://davcreate.github.io/DLS-MANAGER-BOT/)
[![Release](https://img.shields.io/badge/release-v0.3.6-00E676?style=for-the-badge&logo=android&logoColor=black)](https://github.com/davCreate/DLS-MANAGER-BOT/releases/latest)
[![Android](https://img.shields.io/badge/Android-10%2B%20(API%2029%2B)-00B0FF?style=for-the-badge&logo=android&logoColor=white)](https://github.com/davCreate/DLS-MANAGER-BOT/releases/latest)
[![Offline Only](https://img.shields.io/badge/Mode-Offline%20Only-FFB300?style=for-the-badge)](#%EF%B8%8F-safety--security)
[![Tests](https://img.shields.io/badge/Tests-66%20core%20%C2%B7%2021%20app-00E676?style=for-the-badge)](#project-layout)

</div>

---

## 📱 Download for Android (Mobile Users)

> **Which file do I download?**  
> Tap **`dls-autopilot-0.3.6-arm64-v8a.apk`** (~39 MB) — it works on **99% of modern Android phones** (Samsung, Xiaomi, Pixel, OnePlus, etc.).  
> *(If your phone says "App not installed" due to CPU architecture, use **`universal.apk`** instead.)*

| Device | Direct Download | Size |
|---|---|---|
| **📱 Android Phone (Recommended)** | [**Download `dls-autopilot-0.3.6-arm64-v8a.apk`**](https://github.com/davCreate/DLS-MANAGER-BOT/releases/latest/download/dls-autopilot-0.3.6-arm64-v8a.apk) | ~39 MB |
| **📱 Any Android (Fallback)** | [Download `dls-autopilot-0.3.6-universal.apk`](https://github.com/davCreate/DLS-MANAGER-BOT/releases/latest/download/dls-autopilot-0.3.6-universal.apk) | ~107 MB |
| **📦 All Releases & Checksums** | [GitHub Releases Page](https://github.com/davCreate/DLS-MANAGER-BOT/releases/latest) | — |

### 3-Step Phone Install
1. **Tap** the **`arm64-v8a.apk`** link above on your phone.
2. Open the downloaded `.apk` and allow **"Install unknown apps"** for your browser/files app when Android asks.
3. Launch **DLS Autopilot** and follow the **Setup** tab wizard (takes ~2 minutes).

> **If Android / Samsung says "App is dangerous" or "Blocked":**  
> `v0.3.5` removes `REQUEST_INSTALL_PACKAGES` and enables APK v3 signing, so it has no self-installer permission. However, because it is sideloaded (not on Google Play) and uses Accessibility + Screen Capture for gameplay automation:  
> - **Google Play Protect:** Tap **More details → Install anyway**.  
> - **Samsung Auto Blocker** (*Settings › Security and privacy › Auto Blocker*): Turn it off temporarily to install sideloaded APKs (or install via PC USB: `adb install -r dls-autopilot-0.3.6-arm64-v8a.apk`).  
> - **Android 13+ Restricted Settings (for Accessibility):** If the Accessibility toggle is greyed out after installing, open **Settings › Apps › DLS Autopilot › ⋮ (top right) › Allow restricted settings**.

> **Note:** On-device gameplay in a live DLS 26/27 match on physical hardware is still being field-tested. See [docs/REPORT.md](docs/REPORT.md).

---

## ✨ What It Does

DLS Autopilot watches your **offline** Dream League Soccer match via Android screen capture, reads the minimap and scoreboard locally on-device, and plays or manages the match via accessibility gestures — **without root, game file edits, or memory hooks**.

### 🧠 DLS 27 Manager Mode (`v0.2+`)
- **Full A / B / C Controls:** Shoot (`A`), pass/press (`B`), plus lofted crosses from the wings & defensive player switching (`C`).
- **Dynamic Sideline Mentality (`AUTO`):** Automatically shifts between **Defensive**, **Balanced**, **Attacking**, and **All-Out Attack** based on the live scoreline and match clock (or cycle manually from the overlay).
- **Offline Match-Flow Automation:** Optional **Manager auto-advance** taps Continue at Half-Time, Full-Time, and Kick-Off screens (strictly disabled if any online cue is detected).

### 🔁 Error-and-Improvement Learning (`v0.2+`)
- **Mistake Diagnosis:** Automatically classifies errors (`BAD_SHOT`, `TURNOVER_PASS`, `DISPOSSESSED_DRIBBLE`, `STUCK_IN_PLACE`, `MISSED_PRESS_OR_TACKLE`, `CONCEDED_GOAL`).
- **Live One-Tap Coaching:** Tap **`✕ MISTAKE`** or **`✓ GOOD`** on the floating overlay while watching a match to teach the bot immediately.
- **Contextual Bandit + Policy Versioning:** Penalizes repeated mistakes in the same pitch/pressure situation and refines parameters at half-time and full-time, with full version history and **Restore baseline**.

### 🛡️ Safety & Security (`v0.3+`)
- **Offline-Only Gameplay:** Refuses to act if any online/PvP cue is detected; zero gameplay network calls and zero telemetry.
- **Privacy-Safe Accessibility:** `canRetrieveWindowContent="false"` — the service only dispatches gestures and checks the foreground package; it never reads screen text, messages, or passwords.
- **Hardened Build:** `allowBackup="false"`, `usesCleartextTraffic="false"`, data extraction exclusions, R8 minification & resource shrinking, and HTTPS-only + SHA-256 verified in-app updates.

---

## 🎮 Setup & Playing on Your Phone

1. **Setup Wizard:** Open **DLS Autopilot → Setup** to grant Overlay, Notifications, and Accessibility (*Settings › Accessibility › Installed apps*).
2. **Calibrate Controls:** Open an offline DLS match or training pitch, launch the **Calibration editor**, and drag the markers onto:
   - **JOY / JOY R** (joystick)
   - **A** (shoot/tackle), **B / B R** (pass/press), **C** (cross/switch)
   - **Minimap** corners & **Continue** button (for HT/FT auto-advance)
3. **Play:** Start an **offline** match in DLS and tap **START AI** on the floating overlay. Use **PAUSE** or **EMERGENCY STOP** anytime to lift all touches immediately.
4. **Update Anytime:** Tap **Check for updates** right on the **Home** tab (or configure auto-checks in **Settings › App updates**).

---

## 📚 Documentation

| Document | Contents |
|---|---|
| [docs/REPORT.md](docs/REPORT.md) | Implementation report, test results, known limitations, roadmap |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | Modules, data flow, threading, safety design |
| [docs/VISION.md](docs/VISION.md) | Minimap, ball, possession, HUD/OCR and game-state detection |
| [docs/LEARNING.md](docs/LEARNING.md) | Experience DB, metrics, adaptive updates, Python training pipeline |
| [training/README.md](training/README.md) | Optional offline Python BC / RL pipeline |

---

<details>
<summary><b>🛠️ Developer Build & Release Instructions</b></summary>

### Requirements
JDK 17 and Android SDK (platform 35, build-tools). Gradle 8.10.2 is fetched by the wrapper.

```bash
# local.properties
sdk.dir=C\:/Users/<you>/android-dev/sdk        # forward slashes on Windows

export JAVA_HOME=/path/to/jdk-17
./gradlew :core:test :app:testDebugUnitTest      # 66 core + 21 app unit tests
./gradlew :app:assembleDebug
```

### Publishing a Release
Updates install only when signed with the same key (`keystore/dls-release.jks` + `keystore.properties`, both git-ignored).
- Local signed release: `./scripts/release.sh 0.3.0 "release notes"`
- Or via CI if `DLS_KEYSTORE_BASE64`, `DLS_KEYSTORE_PASSWORD`, `DLS_KEY_ALIAS`, and `DLS_KEY_PASSWORD` secrets are configured: `git tag v0.3.0 && git push origin v0.3.0`.

### Project Layout
```
core/       pure-Kotlin JVM module: vision, tracking, state machine, manager & error-learning (unit-tested)
app/        Android app: capture, accessibility input, overlay, engine, Room DB, Compose UI, updater
training/   optional offline Python pipeline (BC / offline RL / ONNX export)
docs/       architecture, vision, learning, and verification docs
```

</details>
