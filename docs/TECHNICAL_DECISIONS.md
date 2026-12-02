# Technical Decisions (ADRs)

This document records the core architectural and technical decisions made for **Keel Auto**, including context, alternatives considered, and consequences. Additional module-specific ADRs live in `docs/decisions/`.

---

## ADR-001: Product Scope — Modular Video-Source Core

- **Decision:** Build screen mirroring + lightweight launcher on top of a modular `CarVideoSource` architecture capable of hosting additional native car sources (media player, IPTV, offscreen web browser).
- **Alternatives considered:**
  1. *Pure mirroring monolith:* Faster on day 1, but hard to evolve cleanly into native media/browser modes without major rewrites.
  2. *Full suite in a single module:* High coupling between Android Auto templates, OpenGL ES, and feature UIs.
- **Consequences:** `:core:car-bridge` stays agnostic to the video producer, allowing Mirroring, Media Player, and Browser to share the same Android Auto `Surface` contract.

---

## ADR-002: Privilege Model — No Root, No Shizuku

- **Decision:** Rely strictly on standard Android APIs without root or ADB/Shizuku: `MediaProjection` for screen capture, `AccessibilityService` for gesture/global-action injection, and `SYSTEM_ALERT_WINDOW` for force-landscape/overlay controls.
- **Alternatives considered:**
  1. *Shizuku / Root for an isolated `VirtualDisplay`:* Allows running apps offscreen at the car's native resolution without occupying the phone display, but requires Wireless Debugging after every reboot or a rooted device.
  2. *Hybrid abstraction from day 1:* Unnecessary complexity for the target audience.
- **Consequences:**
  - Works on stock Android 10–15 devices without a PC after installation.
  - During screen mirroring, the phone's main display mirrors what is shown in the car and must remain unlocked.
  - Apps protected with `FLAG_SECURE` (DRM streaming, banking) render black under `MediaProjection`.

---

## ADR-003: Android Auto Integration Layer — Jetpack Car App Library

- **Decision:** Use the official **Jetpack Car App Library** (`androidx.car.app`) with `CarAppService`, `CATEGORY_NAVIGATION`, and `NavigationTemplate` + `SurfaceCallback`, isolated inside `:core:car-bridge`.
- **Alternatives considered:**
  1. *Unofficial / reverse-engineered SDKs (`aauto-sdk` / `CarActivity`):* Full-screen canvas without navigation chrome and raw `MotionEvent` access, but breaks frequently across Android Auto updates and lacks native DHU support.
- **Consequences:**
  - Fast local development and automated unit testing via **Desktop Head Unit (DHU)** and `androidx.car.app:app-testing`.
  - `NavigationTemplate` provides native `ActionStrip` / `MapActionStrip` controls (strictly capped at 4 actions each).
  - `SurfaceCallback` exposes high-level gestures (`onClick`, `onScroll`, `onFling`, `onScale`) rather than raw `ACTION_DOWN/MOVE/UP` events.

---

## ADR-004: Video Rendering Pipeline — OpenGL ES GPU Zero-Copy

- **Decision:** Capture the `VirtualDisplay` into a `SurfaceTexture` bound to a `GL_TEXTURE_EXTERNAL_OES` texture and render via OpenGL ES (`EGL14`) onto the Android Auto `Surface`.
- **Alternatives considered:**
  1. *Direct `VirtualDisplay` to `CarSurface`:* Simpler, but offers no control over aspect-ratio modes (`FIT` / `FILL` / `CROP`), dynamic rotation, brightness shaders, or exact `TransformSnapshot` geometry.
- **Consequences:**
  - Low CPU overhead and minimal latency (no `ImageReader` bitmap copies).
  - Full control over MVP/viewport transforms and exact inverse coordinate mapping for `:core:input`.
  - Requires strict EGL lifecycle management on a dedicated `GLThread` to prevent crashes during `onSurfaceDestroyed`.

---

## ADR-005: Launcher & Quick Controls — Hybrid Architecture

- **Decision:** Combine:
  1. **Native car controls** (`ActionStrip` / `MapActionStrip` on `NavigationTemplate`: Home, Back, Recents, Rotate, Fit/Fill, Stop).
  2. **`CarLauncherActivity` on the phone** (landscape Jetpack Compose launcher).
  3. **Optional floating dock** (`SYSTEM_ALERT_WINDOW`) on the phone.
- **Alternatives considered:**
  1. *Everything inside Android Auto templates (`GridTemplate`):* Forces leaving and re-entering templates when switching apps, interrupting mirroring fluidity.
  2. *Phone-only overlay controls:* More fragile against system navigation gestures and lacks native head-unit buttons.
- **Consequences:** Critical controls (`Back`, `Home`, `Rotate`, `Scale`) stay immediately reachable on the car head unit while preserving uninterrupted video rendering.

---

## ADR-006: Touch Mapping — Direct Inverse Mapping (Tap + Batched Scroll)

- **Decision:** Implement direct inverse coordinate mapping for **Taps** (`SurfaceCallback.onClick` -> `dispatchGesture` tap) and **Scrolls** (`SurfaceCallback.onScroll` -> time-batched delta accumulation -> `dispatchGesture` swipe), keeping `CarInputSink` extensible.
- **Alternatives considered:**
  1. *Virtual cursor / mouse mode first:* Useful for rotary-only cars, but slower on touchscreens.
  2. *Long-press mode toggle in v1:* Adds state complexity to `ActionStrip` and gesture queueing.
- **Consequences:** Lean, responsive touch interaction for touchscreen head units; long-press and rotary cursor modes remain clean future extensions.

---

## ADR-007: `MediaProjection` Consent Flow — Hybrid (Phone or Car)

- **Decision:** Allow starting the mirroring session from the phone before plugging in, **or** requesting consent from a button on the car screen (`PreconditionScreen`) that launches the phone prompt and transitions automatically once approved.
- **Alternatives considered:**
  1. *Phone-only start:* Simpler, but inconvenient when the user connects the phone first.
- **Consequences:** Reactive `StateFlow` synchronization between `MirroringForegroundService` / `MediaProjectionPromptActivity` and `KeelCarSession`.

---

## ADR-008: Orientation & Aspect Ratio — Optional Force Landscape + Fit/Fill/Crop

- **Decision:** Provide a car-side toggle for **Force Landscape** (via an invisible, non-touchable 1x1 `SYSTEM_ALERT_WINDOW` view) combined with `FIT` / `FILL` / `CROP` scale modes in `GlMirrorRenderer`.
- **Alternatives considered:**
  1. *Always follow app orientation:* Leaves portrait-only apps tiny on ultrawide car displays.
  2. *Always force landscape:* Can break layouts of strictly portrait apps.
- **Consequences:** Per-app flexibility; `CoordinateTransformer` always reads the latest `TransformSnapshot` whenever scale mode or phone orientation changes.

---

## ADR-009: Technical Stack — Multi-Module Kotlin + Coroutines/Flow + Compose

- **Decision:** Multi-module Gradle project written 100% in **Kotlin**, using **Coroutines / StateFlow** for asynchronous state and **Jetpack Compose** for phone UIs.
- **Alternatives considered:**
  1. *Single `:app` module:* Faster initially, but makes accidental coupling between `CarAppService`, OpenGL ES, and feature UIs easy.
- **Consequences:** Compiler-enforced module boundaries and clean addition of `:feature:media-player` and `:feature:browser` without modifying core contracts.

---

## ADR-010: Target Android Versions & Audio Strategy

- **Decision:** Set `minSdk = 29` (Android 10) and `targetSdk = 35` (Android 15), with explicit **`AudioFocus`** handling (`USAGE_MEDIA`) and a base **`MediaSession`** in `:core:car-bridge`.
- **Alternatives considered:**
  1. *`minSdk = 31` without audio management:* Excludes older dedicated car phones and lacks media-button infrastructure.
  2. *`minSdk = 26`:* Adds legacy edge cases around `ForegroundService`, `DisplayManager`, and permissions.
- **Consequences:** Clean support across Android 10–15, covering `FOREGROUND_SERVICE_MEDIA_PROJECTION` (API 29+), *Restricted Settings* (API 33+), and single-use `MediaProjection` tokens + `MediaProjection.Callback.onStop()` (API 34+).
