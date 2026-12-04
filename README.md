<p align="center">
  <img src="keel-auto-logo.png" alt="Keel Auto Logo" width="140" />
</p>

<h1 align="center">Keel Auto</h1>

<p align="center">
  <strong>Open-source Android Auto companion for screen mirroring, built-in web browsing, and local/IPTV media playback — without Root or Shizuku.</strong>
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPLv3-blue.svg" alt="License: GPLv3" /></a>
  <img src="https://img.shields.io/badge/Android-10%E2%80%9315%20(API%2029%E2%80%9335)-3DDC84?logo=android&logoColor=white" alt="Android 10-15" />
  <a href="https://github.com/gabriel-1-meireles/keel-auto/actions/workflows/ci.yml"><img src="https://github.com/gabriel-1-meireles/keel-auto/actions/workflows/ci.yml/badge.svg" alt="CI" /></a>
  <a href="https://github.com/gabriel-1-meireles/keel-auto/releases"><img src="https://img.shields.io/github/v/release/gabriel-1-meireles/keel-auto?include_prereleases" alt="Latest Release" /></a>
</p>

https://github.com/user-attachments/assets/9bf294f0-34bb-4602-a49e-7d1a3a9c31fd

> [!WARNING]
> **Road Safety & Legal Notice:** Keel Auto is intended **strictly for parked use**. Never watch video or interact with mirrored apps while driving. You are solely responsible for obeying local traffic laws. Keel Auto is an independent open-source project and is **not affiliated with, endorsed by, or connected to Google LLC or Android Auto**.

---

## Why Keel Auto?

I originally used Fermata Auto for IPTV and web browsing in my car, and I appreciate what it pioneered. However, on my car's widescreen head unit, video and web content stayed confined to one half of the Android Auto split-screen instead of filling the full display, the UI/UX felt dated for quick in-car navigation, and I kept running into issues getting reliable phone screen mirroring.

Seeing that navigation apps like Waze render full-screen across the entire head unit sparked a simple engineering question: *could I use the same Jetpack Car App Library (`NavigationTemplate` + `SurfaceCallback`) architecture to build a clean, modern, 100% open-source app that unifies **Screen Mirroring**, a **Built-in Web Browser**, and **Local/Link/IPTV Media Playback** — centered and full-screen, with no Root and no Shizuku?*

Keel Auto is the result.

## Features

- **Screen Mirroring (No Root / No Shizuku)**
  - Hardware-accelerated OpenGL ES video pipeline (`VirtualDisplay` -> `SurfaceTexture` -> `GlMirrorRenderer` -> Car `Surface`).
  - `FIT`, `FILL`, and `CROP` aspect-ratio modes plus optional forced-landscape rotation.
  - Direct touch & scroll forwarding from the car head unit via `AccessibilityService.dispatchGesture` with inverse coordinate mapping.
  - Hybrid session start: launch from the phone or request mirroring directly from the car screen.
- **Built-in Web Browser**
  - Renders web content directly to the car display via an offscreen `VirtualDisplay` + `Presentation` — **no `MediaProjection` or `AccessibilityService` required** for browser mode.
  - Bookmarks and car-friendly navigation controls.
- **Local Media Player & IPTV (BYO M3U / Xtream)**
  - Powered by AndroidX `Media3` / `ExoPlayer` with explicit `AudioFocus` (`USAGE_MEDIA`) and `MediaSession` support.
  - Play local video/audio files or bring your own M3U playlists and Xtream Codes credentials.
- **Car Dashboard & Controls**
  - Car-friendly launcher/dashboard with native Android Auto `NavigationTemplate` `ActionStrip` / `MapActionStrip` controls.
  - Global display brightness control for comfortable night viewing.
- **100% FOSS & Privacy-First**
  - Zero Google Play Services, zero Firebase, zero analytics, zero ads, and reproducible-build friendly Gradle configuration.

## Screenshots

### Android Auto (Head Unit)

| Home Hub | Screen Mirroring |
| :---: | :---: |
| <img src="docs/images/android-auto/1-home.png" width="420" alt="Android Auto Home Hub" /> | <img src="docs/images/android-auto/2-mirroring.png" width="420" alt="Android Auto Screen Mirroring" /> |
| **Web Browser** | **Media Player / IPTV** |
| <img src="docs/images/android-auto/3-browser.png" width="420" alt="Android Auto Web Browser" /> | <img src="docs/images/android-auto/4-media.png" width="420" alt="Android Auto Media Player" /> |

### Phone Companion

| Dashboard | Screen Mirroring | Car Browser | Media Player / IPTV |
| :---: | :---: | :---: | :---: |
| <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="200" alt="Dashboard" /> | <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="200" alt="Screen Mirroring" /> | <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="200" alt="Car Browser" /> | <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="200" alt="Media Player / IPTV" /> |

---

## Installation for Android Auto

> [!IMPORTANT]
> **Critical Note on Android 14+ Installer Source (`installerPackageName`):**
> On Android 14 and newer, Android Auto checks which installer package installed the app. Installing the APK directly through a file manager, **Obtainium**, or the **F-Droid** client may cause Keel Auto to **not appear on your car's head unit**, even when *Unknown Sources* is enabled.
>
> To ensure Keel Auto appears in Android Auto, install the APK using **ADB** or **KingInstaller** below.

### Step 1: Enable Android Auto Developer Mode

1. Open **Android Auto** settings on your phone (*Settings -> Connected devices -> Connection preferences -> Android Auto*).
2. Scroll to the bottom and tap **Version** 10 times until Developer Mode is enabled.
3. Tap the **⋮** menu (top right) -> **Developer settings**.
4. Enable **Unknown sources**.

### Step 2: Install the APK

Download the latest signed APK from [GitHub Releases](https://github.com/gabriel-1-meireles/keel-auto/releases) and verify its `.sha256` checksum if desired, then choose one of the two methods below:

#### Option A: ADB (Recommended — No Third-Party Apps)

With [Android Platform Tools (`adb`)](https://developer.android.com/tools/releases/platform-tools) and USB Debugging enabled:

```bash
adb install -r -i com.android.vending keel-auto-v0.1.2-beta.apk
```

The `-i com.android.vending` flag sets the installer package metadata required by Android Auto on Android 14+.

#### Option B: KingInstaller (No PC Required)

If you do not have a PC available, you can install the APK on-device using **KingInstaller** (a community installer tool that sets the Play Store installer source):

1. Download the Keel Auto APK from [GitHub Releases](https://github.com/gabriel-1-meireles/keel-auto/releases).
2. Open **KingInstaller**, select the downloaded `keel-auto-*.apk`, and complete the installation.

> [!NOTE]
> **KingInstaller** is an external, closed-source community tool **not developed by or affiliated with Keel Auto**. If you prefer a fully verifiable workflow without third-party installers, use **Option A (ADB)**.

### Step 3: Grant Permissions (Android 13–15 Restricted Settings)

Screen Mirroring requires `MediaProjection` (requested per session on Android 14+), `AccessibilityService` (for touch forwarding), and `SYSTEM_ALERT_WINDOW` (optional overlay/forced landscape).

On **Android 13, 14, and 15**, sideloaded apps have *Accessibility* greyed out by default:

1. Open **Settings -> Apps -> Keel Auto**.
2. Tap the **⋮** menu (top right) -> **Allow restricted settings** (authenticate with PIN/biometrics).
3. Return to **Settings -> Accessibility** and enable **Keel Auto**.

For more details on Android 10–15 restrictions, `FLAG_SECURE`, and Desktop Head Unit (DHU) setup, see [ANDROID_LIMITATIONS_AND_DEV_MODE.md](docs/ANDROID_LIMITATIONS_AND_DEV_MODE.md).

---

## Build from Source

### Prerequisites

- **JDK 21** (e.g. Eclipse Temurin 21)
- **Android SDK** with API 35 (`compileSdk = 35`, `minSdk = 29`)

### Commands

```bash
git clone https://github.com/gabriel-1-meireles/keel-auto.git
cd keel-auto

# Build debug APK
./gradlew assembleDebug

# Run linter, static analysis, and unit tests
./gradlew ktlintCheck detekt testDebugUnitTest

# Build unsigned release APK (reproducible / F-Droid compatible)
./gradlew assembleRelease
```

To build a locally signed release APK, export `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` before running `./gradlew assembleRelease`.

---

## Architecture & Documentation

Keel Auto uses a multi-module Gradle architecture in **Kotlin**, **Jetpack Compose**, **Coroutines/Flow**, **OpenGL ES**, and the **Jetpack Car App Library**:

| Module | Responsibility |
| :--- | :--- |
| `:app` | Application wiring, dependency graph, Android Auto service registration, and main phone UI shell |
| `:core:car-bridge` | Isolated Jetpack Car App Library integration (`CarAppService`, `NavigationTemplate`, `SurfaceCallback`, `AudioFocus`, `MediaSession`) |
| `:core:mirroring` | `MediaProjection` capture, `VirtualDisplay`, OpenGL ES `GlMirrorRenderer`, and `TransformSnapshot` |
| `:core:input` | Inverse touch coordinate mapping and batched `AccessibilityService.dispatchGesture` forwarding |
| `:feature:launcher` | Phone companion dashboard, permission setup, and car launcher controls |
| `:feature:browser` | Offscreen `VirtualDisplay` + `Presentation` web browser for the car screen |
| `:feature:media-player` | Local media playback and BYO M3U / Xtream IPTV player built on `Media3` / `ExoPlayer` |

### Technical Docs

- [ARCHITECTURE.md](docs/ARCHITECTURE.md) — Multi-module boundaries, video/input/state data flows, and extensibility.
- [TECHNICAL_DECISIONS.md](docs/TECHNICAL_DECISIONS.md) — Architecture Decision Records (ADR-001 to ADR-010).
- [RENDERING_AND_INPUT_SPEC.md](docs/RENDERING_AND_INPUT_SPEC.md) — OpenGL ES pipeline, inverse touch math, and gesture batching.
- [ANDROID_AUTO_BEST_PRACTICES.md](docs/ANDROID_AUTO_BEST_PRACTICES.md) — Car App Library guidelines, `HostValidator`, template limits, and DHU testing.
- [ANDROID_LIMITATIONS_AND_DEV_MODE.md](docs/ANDROID_LIMITATIONS_AND_DEV_MODE.md) — Android 10–15 constraints, sideloading, *Restricted Settings*, and `FLAG_SECURE`.
- [DESIGN.md](DESIGN.md) — Visual design system and OKLCH tokens.

---

## Disclaimers

- **Road Safety:** Keel Auto is strictly for **parked use**. Do not operate mirrored applications, the web browser, or video playback while driving.
- **Media & IPTV (BYO Content):** Keel Auto is a media player for local files and user-supplied playlists (M3U / Xtream). It **does not include, host, provide, or distribute** any TV channels, streams, playlists, or copyrighted content. Users are solely responsible for the legality of the media and streams they load.
- **No Affiliation:** Android and Android Auto are trademarks of Google LLC. Keel Auto is an independent community project.

---

## Contributing & Support

Contributions, bug reports, and pull requests are welcome! Please read [CONTRIBUTING.md](CONTRIBUTING.md) before opening a PR.

- **Report a bug or request a feature:** [GitHub Issues](https://github.com/gabriel-1-meireles/keel-auto/issues)
- **Support development:** Keel Auto is 100% free and open source under GPLv3. Optional voluntary donations help support ongoing maintenance and testing across Android Auto head units (see `.github/FUNDING.yml`).

---

## License

Copyright (c) 2026 **Gabriel Meireles**.

Keel Auto is free software licensed under the **GNU General Public License v3.0 (GPL-3.0)**. See [LICENSE](LICENSE) for the full license text.
