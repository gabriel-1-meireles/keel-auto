# System Architecture (`keel-auto`)

This document describes the multi-module architecture of **Keel Auto**, module boundaries and contracts, core pipelines (video, touch input, lifecycle, and audio), and video-source extensibility.

---

## 1. Gradle Module Topology

Splitting the codebase into strict Gradle modules prevents the Android Auto protocol (`androidx.car.app`), GPU capture/rendering engine, accessibility input injection, and feature modules from leaking into each other or into the phone UI.

```text
keel-auto/
├── :app                     # Application class, DI/wiring, global orchestration, onboarding & dashboard UI
├── :core:car-bridge         # CarAppService, Session, NavigationTemplate, SurfaceCallback, MediaSession/AudioFocus
├── :core:mirroring          # MirroringForegroundService, MediaProjection, VirtualDisplay, OpenGL ES Renderer
├── :core:input              # MirrorAccessibilityService, CoordinateTransformer (inverse matrix), InputActionQueue
├── :feature:launcher        # CarLauncherActivity (Compose), app catalog, overlay dock & 1x1 force-landscape window
├── :feature:media-player    # Local media & BYO M3U/Xtream IPTV player (Media3 ExoPlayer + Room + Coil)
└── :feature:browser         # Offscreen VirtualDisplay WebView browser with touch/scroll forwarding
```

### Dependency Rules

```mermaid
flowchart TD
    app[":app (Wiring & UI)"]
    car[":core:car-bridge"]
    mir[":core:mirroring"]
    inp[":core:input"]
    lnc[":feature:launcher"]
    med[":feature:media-player"]
    brw[":feature:browser"]

    app --> car
    app --> mir
    app --> inp
    app --> lnc
    app --> med
    app --> brw

    car -. "contracts / interfaces" .-> mir
    car -. "contracts / interfaces" .-> inp
    lnc --> inp
    med --> mir
    brw --> mir
    brw --> inp
```

**Core rule:** `:core:car-bridge` **never depends directly** on `MediaProjection` or `AccessibilityService` implementations. It communicates exclusively through contracts (`CarVideoSource`, `MirrorSessionController`, `CarInputSink`) wired in `:app`. This enables:
1. Testing `:core:car-bridge` in isolation on JVM (`androidx.car.app:app-testing`) and on the **Desktop Head Unit (DHU)** without attaching live screen capture.
2. Swapping or running multiple video sources on the Android Auto `Surface` (**Mirroring**, **Media Player / IPTV**, **Web Browser**) through a single rendering and input pipeline.

---

## 2. Core Data Flow (Video + Input + Control)

```mermaid
sequenceDiagram
    participant Car as Android Auto Head Unit
    participant CB as :core:car-bridge (CarAppService)
    participant MIR as :core:mirroring (Service + GL)
    participant INP as :core:input (AccessibilityService)
    participant Phone as Phone (Target App)

    Car->>CB: onSurfaceAvailable(surfaceContainer)
    CB->>MIR: attachTargetSurface(surface, width, height, dpi)

    alt MediaProjection not yet active
        CB-->>Car: Show PaneTemplate ("Grant permission on phone")
        Car->>CB: User taps "Enable on Phone"
        CB->>MIR: requestConsentFromPhone()
        MIR-->>Phone: Launch MediaProjectionPromptActivity
        Phone-->>MIR: Result OK (single-use Intent token)
        MIR->>MIR: Start ForegroundService (mediaProjection)
        CB-->>Car: Transition to NavigationTemplate
    end

    MIR->>Phone: VirtualDisplay -> SurfaceTexture (OES)
    loop Every available frame (30-60 fps)
        MIR->>MIR: OpenGL ES Shader (scale/rotation/aspect/brightness)
        MIR->>Car: eglSwapBuffers -> Car Surface
    end

    Car->>CB: SurfaceCallback.onClick(x, y) / onScroll(dx, dy)
    CB->>INP: dispatchCarEvent(event, activeTransformSnapshot)
    INP->>INP: Map car (x, y) -> physical phone coordinates
    INP->>Phone: AccessibilityService.dispatchGesture(...)
```

---

## 3. Responsibilities by Module

### 3.1 `:core:car-bridge`
- **`KeelCarAppService` (`CarAppService`)**: Android Auto entry point. Configures `HostValidator` (`ALLOW_ALL_HOSTS_VALIDATOR` only when `FLAG_DEBUGGABLE` is set; explicit host allowlist in release builds).
- **`KeelCarSession` (`Session`)**: Manages the car connection lifecycle (`onCreateScreen`, `onCarConfigurationChanged`).
- **Jetpack Car Screens (`Screen`)**:
  - `PreconditionScreen` (`PaneTemplate` / `MessageTemplate`): Shown when required permissions are missing (`AccessibilityService` disabled, *Restricted Settings*, or `MediaProjection` consent needed). Includes an action to trigger the prompt on the phone.
  - `MirrorNavigationScreen` (`NavigationTemplate`): Owns the `Surface` via `AppManager.setSurfaceCallback(...)` and splits quick controls within the strict **max 4 actions per strip** limit:
    - **`ActionStrip` (max 4, at most 1 with text):** Mode/Home, Back (`GLOBAL_ACTION_BACK`), Recents (`GLOBAL_ACTION_RECENTS`), Stop.
    - **`MapActionStrip` (max 4, icon-only):** Always includes **`Action.PAN`** (mandatory for `SurfaceCallback` gestures), plus Force Landscape and Scale Mode (`FIT` / `FILL` / `CROP`).
- **Base Audio Management**:
  - `CarAudioFocusManager`: Requests `AudioFocus` (`AudioAttributes.USAGE_MEDIA`) during active sessions and handles focus loss and ducking explicitly.
  - `KeelMediaSession`: Base `MediaSession` for steering-wheel and head-unit transport controls.

### 3.2 `:core:mirroring`
- **`MirroringForegroundService` (`Service`)**:
  - Declared with `android:foregroundServiceType="mediaProjection"`.
  - Keeps `MediaProjection` alive while the session runs and registers `MediaProjection.Callback.onStop()` (API 34+) to immediately update `MirrorState` (`StateFlow`).
- **`VirtualDisplayController`**:
  - Creates and resizes the `VirtualDisplay` attached to a `SurfaceTexture`-backed `Surface`.
  - Listens to `DisplayManager.DisplayListener` to adapt to phone rotation/dimension changes without restarting `MediaProjection`.
- **`GlMirrorRenderer` (dedicated `GLThread`)**:
  - Runs `EGL14` + `GL_TEXTURE_EXTERNAL_OES` (`SurfaceTexture`) exclusively on a dedicated `GLThread`.
  - Renders to the Android Auto `EGLSurface` only when a new frame arrives (`onFrameAvailable`) and the target surface is valid.
  - Publishes an immutable **`TransformSnapshot`** (viewport, `drawnRect`, phone dimensions, scale mode) so `:core:input` can compute the exact inverse touch mapping.

### 3.3 `:core:input`
- **`MirrorAccessibilityService` (`AccessibilityService`)**:
  - Executes global navigation actions (`BACK`, `HOME`, `RECENTS`) and dispatches touch gestures via `dispatchGesture(GestureDescription, ...)`.
- **`CoordinateTransformer`**:
  - Converts car `(x, y)` coordinates against `TransformSnapshot.drawnRect` to physical `(phoneX, phoneY)` coordinates, ignoring out-of-bounds taps on letterbox bars in `FIT` mode.
- **`InputActionQueue`**:
  - Serializes gestures and time-batches `onScroll` deltas before calling `dispatchGesture`.

### 3.4 `:feature:launcher`
- **`CarLauncherActivity` (Jetpack Compose)**: Car-friendly landscape app launcher with large icons, high contrast, and pinned favorites.
- **`OverlayManager` (`SYSTEM_ALERT_WINDOW`)**:
  - **1x1 Orientation Window**: Invisible, non-touchable (`FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCHABLE`) window forcing `SCREEN_ORIENTATION_LANDSCAPE` when toggled.
  - **Optional Floating Dock**: Compact translucent control bar on the phone screen.

### 3.5 `:feature:media-player` & `:feature:browser`
- **`:feature:media-player`**: Split local media and BYO M3U / Xtream Codes IPTV engines powered by **AndroidX Media3 (ExoPlayer)**, **Room**, and **Coil**, rendering directly onto the Android Auto `Surface` without needing `MediaProjection`.
- **`:feature:browser`**: Offscreen `VirtualDisplay` `WebView` browser that renders web pages onto the car `Surface` and forwards car touch/scroll gestures directly to the offscreen display.

---

## 4. `CarVideoSource` Abstraction

All video producers plug into `:core:car-bridge` through a unified `CarVideoSource` contract:

```kotlin
interface CarVideoSource {
    val id: String
    val state: StateFlow<VideoSourceState>
    fun attachOutputSurface(surface: Surface, width: Int, height: Int)
    fun detachOutputSurface()
    fun onTouchClick(x: Float, y: Float)
    fun onTouchScroll(dx: Float, dy: Float)
}
```

Implemented sources:
- **`ScreenMirrorSource`** (`:core:mirroring`): `MediaProjection` + `GlMirrorRenderer` + `:core:input`.
- **`MediaPlayerSource`** (`:feature:media-player`): Media3 ExoPlayer rendering local files or user-supplied IPTV streams directly to the car `Surface`.
- **`CarWebBrowserSource`** (`:feature:browser`): Offscreen `VirtualDisplay` `WebView` rendering directly to the car `Surface`.

---

## 5. Global State Machine (`MirrorOrchestrator`)

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> WaitingPermissions: CarConnected (missing accessibility/overlay)
    Idle --> WaitingProjectionConsent: CarConnected (no MediaProjection)
    Idle --> MirroringActive: CarConnected + MediaProjection active

    WaitingPermissions --> WaitingProjectionConsent: Permissions granted
    WaitingProjectionConsent --> MirroringActive: User grants MediaProjection on phone
    WaitingProjectionConsent --> Idle: CarDisconnected / Cancelled

    MirroringActive --> PausedCarHidden: CarSurface destroyed or hidden
    PausedCarHidden --> MirroringActive: onSurfaceAvailable
    MirroringActive --> Idle: User stops / MediaProjection.Callback.onStop() / CarDisconnected
```
