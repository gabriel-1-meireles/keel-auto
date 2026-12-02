# Contributing to Keel Auto

Thank you for your interest in contributing to **Keel Auto**! This guide covers how to set up your environment, follow the project's architecture and FOSS rules, and submit pull requests.

---

## Prerequisites

- **JDK 21** (Eclipse Temurin recommended)
- **Android SDK** with API 35 (`compileSdk = 35`, `minSdk = 29`)
- **Android Auto Desktop Head Unit (DHU)** for testing car screen UI and touch interactions without a physical car (see [docs/ANDROID_LIMITATIONS_AND_DEV_MODE.md](docs/ANDROID_LIMITATIONS_AND_DEV_MODE.md))

---

## Architectural Guardrails

Before making changes, please review [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) and keep these core invariants in mind:

1. **100% FOSS Dependencies Only:** Do **not** add Google Play Services, Firebase, proprietary SDKs, analytics, or closed-source binary blobs. Keel Auto is designed for reproducible builds and F-Droid compatibility.
2. **Module Boundaries:** `:core:car-bridge` must never depend directly on `MediaProjection` or `AccessibilityService` implementations. Communicate via `CarVideoSource`, `MirrorSessionController`, and `CarInputSink` contracts wired in `:app`.
3. **Dedicated GL Thread:** All EGL / OpenGL ES state (`GlMirrorRenderer`) lives exclusively on its dedicated `GLThread`. Any updates to `Surface`, `visibleArea`, or `TransformSnapshot` must be thread-safe.
4. **Android Auto Template Limits:** `NavigationTemplate` enforces at most 4 actions in `ActionStrip` (at most 1 with text) and at most 4 icon-only actions in `MapActionStrip` (always keeping `Action.PAN` for `SurfaceCallback`).
5. **Security & Release Safety:** `HostValidator.ALLOW_ALL_HOSTS_VALIDATOR` is only permitted in debuggable builds; release builds must use an explicit host allowlist.
6. **No Bundled Streams or Content:** Never commit sample IPTV playlists, stream URLs, or copyrighted media assets.

---

## Local Development & Quality Checks

Run the same checks enforced by GitHub Actions CI before opening a pull request:

```bash
# Code formatting (ktlint)
./gradlew ktlintCheck

# Static analysis (detekt)
./gradlew detekt

# Unit tests across all modules
./gradlew testDebugUnitTest

# Debug APK build
./gradlew assembleDebug
```

To auto-format Kotlin files with ktlint:

```bash
./gradlew ktlintFormat
```

---

## Submitting Changes

1. **Discuss large changes first:** For new features or architectural changes, open a Feature Request issue to align before writing significant code.
2. **Keep PRs focused:** One feature or bug fix per pull request, with unit tests covering new behavior or regressions.
3. **Include verification notes:** Mention whether you tested on the **Desktop Head Unit (DHU)** and/or a **physical car head unit**, along with your Android and Android Auto versions.
4. **Use English:** Keep code comments, commit messages, documentation, and issue/PR descriptions in English.

---

## Reporting Bugs

When reporting a bug, please use the **Bug Report** issue template and include:

- Android version and device model
- Android Auto version
- Car / head unit model (or DHU)
- Installation method (`adb install -i com.android.vending`, KingInstaller, direct APK, self-built)
- Relevant `adb logcat` output (filtered for `keel` / `CarApp` / `AndroidRuntime`)

---

## License

By contributing to Keel Auto, you agree that your contributions will be licensed under the **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE).
