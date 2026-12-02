# Android / Android Auto Limitations & Developer Mode Guide

Because **Keel Auto** runs outside the Google Play Store (**Developer Mode** and **no root**), Android and the Android Auto host enforce strict OS-level rules that affect installation and daily usage.

---

## 1. Installing & Enabling on Android Auto (Sideloading)

### 1.1 Android Auto Developer Mode
For Android Auto to recognize a sideloaded app:
1. Open **Settings -> Android Auto** on your phone.
2. Tap **Version** at the bottom ~10 times until **Developer settings** are enabled.
3. Open the **⋮** menu -> **Developer settings**:
   - Enable **Unknown sources**.

### 1.2 Installer Source Verification (`com.android.vending`) on Android 14+
Recent versions of Android Auto check the APK's `installerPackageName` and may **hide sideloaded apps from the car screen** if they were installed directly via a file manager, browser, **Obtainium**, or the **F-Droid client** — even with *Unknown sources* enabled.

Two recommended installation methods:

1. **Via ADB (no third-party apps required):**
   ```bash
   adb install -r -i com.android.vending keel-auto.apk
   ```
   *(On some Android 11–15 OEM ROMs where `adb install -i` is restricted, `adb push` + `adb shell pm install -i com.android.vending` works instead.)*
2. **Without a PC (via KingInstaller):**
   - Download the signed `keel-auto.apk` from GitHub Releases and install it through **KingInstaller** (a widely used third-party community tool that sets the Play Store installer package name).
   - *Note:* KingInstaller is an external, unaffiliated tool; always verify downloads and prefer ADB if you have a computer available.

---

## 2. Android 10–15 Restrictions (`minSdk 29` / `targetSdk 35`)

### 2.1 Restricted Settings for `AccessibilityService` (Android 13+)
Sideloaded APKs have `AccessibilityService` blocked by default on Android 13+.
- **Symptom:** Attempting to toggle `MirrorAccessibilityService` shows *"Restricted setting — For your security, this setting is currently unavailable"*.
- **One-time fix per install:**
  1. Open **Settings -> Apps -> Keel Auto**.
  2. Tap the **⋮** menu (top right) -> **Allow restricted settings**.
  3. Return to **Accessibility** and enable **Keel Auto**.

### 2.2 `MediaProjection` & Foreground Service (Android 14+ / API 34+)
- **Mandatory Foreground Service type:** `MirroringForegroundService` declares `android:foregroundServiceType="mediaProjection"` and calls `startForeground(..., ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)` **before** calling `MediaProjectionManager.getMediaProjection(resultCode, data)`.
- **Required permissions:** `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, and `POST_NOTIFICATIONS` (Android 13+).
- **Single-use consent tokens:** Starting with Android 14, each `MediaProjection` consent `Intent` can only be used once and cannot be reused after `stop()`. Stopping capture requires a fresh user consent prompt.
- **Lock screen:** If the phone locks, screen mirroring captures the lock screen until unlocked.

### 2.3 DRM / Protected Content (`FLAG_SECURE`)
- DRM streaming apps (Netflix, Prime Video, Disney+, etc.) and banking apps mark their windows with `WindowManager.LayoutParams.FLAG_SECURE`.
- **Without root**, standard `MediaProjection` renders a **black screen** for `FLAG_SECURE` windows (even if audio continues). This is an Android OS security boundary with no non-root workaround.

### 2.4 `SurfaceCallback` & Car Hardware Constraints
- `NavigationTemplate` reserves screen space for `ActionStrip` / `MapActionStrip`. Always honor `visibleArea` (`onVisibleAreaChanged`) so mirrored content is not obscured by car buttons.
- Direct coordinate tapping requires a **touchscreen head unit** (and Car App API Level 5 for `onClick`). Rotary-only head units can navigate `ActionStrip` buttons and templates, but cannot click arbitrary `Surface` coordinates without a cursor mode.
- Video mirroring, web browsing, and media playback are intended strictly for **parked use**.

---

## 3. Local Development with DHU (Desktop Head Unit)

Before testing in a real car, validate changes using Google's **Android Auto Desktop Head Unit (DHU)**:
1. Install **Android Auto Desktop Head Unit emulator** via Android Studio SDK Manager (*SDK Tools*).
2. Enable **Start head unit server** in Android Auto Developer Settings on your phone/emulator.
3. Forward the USB port via ADB and launch DHU:
   ```bash
   adb forward tcp:5277 tcp:5277
   ./desktop-head-unit
   ```
4. DHU lets you test `Surface` taps, `visibleArea` changes, day/night mode, and multiple resolutions/DPIs (`800x480`, `1280x720`, `1920x1080` widescreen).

### 3.1 Reference Ultrawide Profile: BMW G20 (2020) — 10.25" (`1920x720`)

The 10.25" iDrive 7 display in a **BMW 3 Series (G20 2020)** has a physical resolution of **1920x720** (8:3 ultrawide) with touchscreen + rotary controller.

- **DHU constraint:** `desktop-head-unit` only accepts `800x480`, `1280x720`, or `1920x1080` in `resolution` (other values fall back to `800x480`). To emulate `1920x720`, set `resolution = 1920x1080` with `marginheight = 360` (`1080 - 360 = 720`).
- **Project profile:** Included at `config/dhu/bmw-g20-2020.ini`:
  ```ini
  [general]
  touch = true
  touchpad = false
  controller = true
  instrumentcluster = false
  resolution = 1920x1080
  marginheight = 360
  dpi = 160
  framerate = 30

  [sensors]
  location = true
  night_mode = true
  driving_status = true
  ```
- **Run with this profile:**
  ```bash
  ./desktop-head-unit -c config/dhu/bmw-g20-2020.ini
  ```
- **Full local startup (Phone/Emulator + DHU):**
  ```bash
  adb install -r -i com.android.vending app/build/outputs/apk/debug/app-debug.apk
  # Enable "Start head unit server" in Android Auto Developer Settings
  adb forward tcp:5277 tcp:5277
  "$ANDROID_HOME/extras/google/auto/desktop-head-unit" -c config/dhu/bmw-g20-2020.ini
  ```
