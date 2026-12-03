# Automated E2E Testing (Phone Emulator + Android Auto DHU)

Keel Auto includes a zero-external-dependency Python E2E harness (`e2e/run_e2e.py`) that drives both the **Android Phone Emulator** and the **Android Auto Desktop Head Unit (`desktop-head-unit`)**, verifying all core user journeys end-to-end:

1. **Phone Companion & Permissions (`01_phone_companion`)** — Installs with `-i com.android.vending`, grants Restricted Settings, Overlay, Notifications, and `MirrorAccessibilityService`, navigates Phone Companion tabs, and asserts `accessibilityEnabled == true`.
2. **Android Auto DHU Connection (`02_dhu_connection`)** — Forwards TCP `5277`, launches `desktop-head-unit`, verifies non-black projection frames, and asserts `day`/`night` mode visual transitions.
3. **Built-in Web Browser (`03_web_browser`)** — Serves deterministic local HTML fixtures via `adb reverse tcp:18080`, verifies `#0066FF` Page 1 on DHU screenshots, taps the Car `Surface` to navigate to `#FF9900` Page 2, and tests bookmarking & desktop mode.
4. **Media Player & IPTV (`04_media_and_iptv`)** — Imports a local `#EXTM3U` playlist and plays a generated cyan (`#00E5FF`) H.264 `.mp4`, verifying `MediaPlayerStatus.PLAYING`, DHU video frames, `AudioFocus`, and playback speed cycling.
5. **Screen Mirroring & Touch Forwarding (`05_mirroring_and_touch`)** — Launches debug-only `E2eTouchTargetActivity`, handles the Android 14+ `MediaProjection` consent dialog via UIAutomator, verifies live GL rendering in `FIT` and `FILL`, and dispatches DHU `tap`/`swipe` commands to prove inverse coordinate mapping and `AccessibilityService.dispatchGesture` delivery.

---

## Release Isolation Guarantee

All Android-side E2E instrumentation (`E2eControlReceiver` and `E2eTouchTargetActivity`) lives strictly under `app/src/debug/`. Release builds (`./gradlew :app:assembleRelease`) and F-Droid reproducible builds contain zero E2E code or manifest entries.

---

## Prerequisites

- Android SDK configured in `local.properties` (`sdk.dir=...`) or `ANDROID_HOME`
- Android Emulator AVD with Google Play / Android Auto (`com.google.android.projection.gearhead`), e.g. `Medium_Phone_API_36.1`
- Android Auto Desktop Head Unit (`$ANDROID_HOME/extras/google/auto/desktop-head-unit`)
- Python 3 + `Pillow` (`PIL`)
- `ffmpeg` on `$PATH` (or `/opt/homebrew/bin/ffmpeg`)

Validate your host and emulator environment at any time:

```bash
python3 e2e/run_e2e.py --setup-check
```

---

## One-Time AVD Setup (`e2e-ready` Snapshot)

1. Boot the emulator (or let the runner boot it):
   ```bash
   python3 e2e/run_e2e.py --bootstrap-avd
   ```
2. Inside the emulator's **Android Auto** settings:
   - Tap **Version** 10 times to unlock **Developer settings**.
   - Open the 3-dot menu -> **Developer settings** -> enable **Unknown sources**.
   - Open the 3-dot menu -> **Start head unit server**.
3. Save a reusable snapshot so future runs start ready in seconds:
   ```bash
   adb emu avd snapshot save e2e-ready
   ```

---

## Running the E2E Suite

Run the full suite (builds `:app:assembleDebug`, installs with `-i com.android.vending`, runs all 5 suites, and writes `e2e/artifacts/<timestamp>/report.md`):

```bash
python3 e2e/run_e2e.py
```

Fast iteration (skip Gradle build and run a single suite):

```bash
python3 e2e/run_e2e.py --skip-build --filter browser
```

Test against the ultrawide BMW G20 DHU profile:

```bash
python3 e2e/run_e2e.py --skip-build --dhu-config config/dhu/bmw-g20-2020.ini
```

---

## Troubleshooting

- **Head Unit Server (port 5277) not listening:** Open Android Auto on the emulator -> 3-dot menu -> *Start head unit server*.
- **Keel Auto does not appear on DHU:** Ensure *Unknown sources* is enabled in Android Auto Developer Settings and that the APK was installed with `-i com.android.vending` (done automatically by `run_e2e.py`).
- **DHU logs & screenshots:** Every run stores `dhu.log`, all captured PNGs, and `report.md` under `e2e/artifacts/<timestamp>/`.
