# Module Contract: `mirroring`

- **Scope:** OpenGL ES (`EGL14`) rendering (`GlTestPatternRenderer` + `GlMirrorRenderer` via `SurfaceTexture`/`GL_TEXTURE_EXTERNAL_OES`), `TransformSnapshot` geometry (`FIT`/`FILL`/`CROP`), `MediaProjection` Foreground Service, `VirtualDisplay`, and `MediaProjectionPromptActivity`.
- **Owned Tables:** none
- **Domain Required:** true
- **Max Complexity:** AST <= 15

## Business Rules & Non-Negotiable Invariants
- `[INV-MIR-01]` All `EGL14` / `GLES20` context, surface, and draw calls live exclusively on a dedicated `HandlerThread` (`KeelGLThread`); `CarSurface`, `visibleRect`, and `ScaleMode` updates cross threads via immutable values/thread-safe synchronization.
- `[INV-MIR-02]` `GlTestPatternRenderer` and `GlMirrorRenderer` validate active `Surface` and `EGLSurface` validity before `eglSwapBuffers()` and release EGL/OES/`SurfaceTexture` resources deterministically on surface detach/destroy.
- `[INV-MIR-03]` `TransformSnapshot` (`drawnRect` inside `visibleRect`) is recomputed deterministically for `ScaleMode.FIT`, `ScaleMode.FILL`, and `ScaleMode.CROP` whenever surface dimensions, `visibleRect`, `sourceWidth`/`sourceHeight`, or `ScaleMode` change.
- `[INV-MIR-04]` `MirroringForegroundService` declares `foregroundServiceType="mediaProjection"` and calls `startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)` **before** calling `MediaProjectionManager.getMediaProjection(resultCode, data)`.
- `[INV-MIR-05]` Single-use `MediaProjection` consent tokens (API 34+) are never reused after `stop()`: `MediaProjection.Callback.onStop()` tears down `VirtualDisplay`, detaches the OES input surface, and transitions `MirroringSessionState` to `WaitingConsent`.
- `[INV-MIR-06]` `CaptureDimensions` caps the capture longest side at `1920px` (even-aligned), and `VirtualDisplayController` reacts to `DisplayManager.DisplayListener` changes via `VirtualDisplay.resize(w, h, dpi)` without recreating `MediaProjection`.

## Public Seams & Contracts
- `MirrorDisplayConfig.kt`: `MirrorRotation` (`0/90/180/270`), `MirrorFpsCap` (`30/45/60`), `MirrorCaptureMode` (`FULL_SCREEN`/`SINGLE_APP`), `MirrorViewportMode` (`FULL_SCREEN` default / `SAFE_AREA`), `MirrorBrightnessBoost` (`0/+20/+40/+60%` global output luminance boost), `MirrorThermalLevel` (`NONE`/`LIGHT`/`MODERATE_OR_HIGHER`), `MirrorCropInsets` (`SYSTEM_BARS`), `MirrorOverscanMargins`, `MirrorVisualConfig` (night filter, ambient pillarbox, privacy curtain, 2-tier thermal eco, idle capture pacing, viewport mode, brightness boost), and `TapRippleState`.
- `TransformSnapshot.kt` & `TransformCalculator.kt`: `ScaleMode`, `ViewportRect`, `TransformSnapshot` (with `rotationDegrees` & UV crop fractions), `TransformCalculator` (`applyOverscan`, crop/rotation-aware `calculateSnapshot`).
- `CaptureDimensions.kt`: Pure JVM `CaptureSize`, `CaptureDimensions.compute(...)`, `CaptureDimensions.computeForTarget(...)`, and quality/thermal-aware `CaptureDimensions.computeForQuality(...)` (`BALANCED` 1.0x min `960px`, `HIGH_SHARPNESS` 1.5x min `1280px`, `MODERATE_OR_HIGHER` cap `1280px`; `INV-MIR-06` even-aligned <= `1920px`).
- `MirroringRuntime.kt`: `MirroringSessionState`, `MirrorInputSurfaceSink` (`currentRenderQuality`, `isThermalEcoEnabled`), `MirrorCaptureBinding` (`onRefreshCaptureSize`), and `MirroringRuntime` (`capturePaused`, `preferredCaptureMode`, `privacyCurtainActive`, `capturedContentVisible`, `thermalThrottled`, `thermalLevel`, `deviceLocked`, `requestCaptureSizeRefresh`, `registerDimmerToggleHandler`).
- `EglSurfaceContext.kt`, `TestPatternGlProgram.kt`, `GlTestPatternRenderer.kt`: EGL14 context/surface (`EGL_RECORDABLE_ANDROID` config preference with standard fallback + best-effort `eglSwapInterval(0)`) and Phase 1 GLES20 test renderer.
- `MirrorTelemetry.kt`, `OsdOverlayGlProgram.kt`, & `MenuPillOverlayGlProgram.kt`: Immutable `MirrorTelemetry`, throttled `MirrorTelemetryTracker`, `OsdGeometry.computeBannerRect`, `MenuPillGeometry` (host bar-hidden detection + corner/margin pill placement), and offscreen `Canvas` -> `GL_TEXTURE_2D` overlays rendered on `KeelGLThread`.
- `OesMirrorGlProgram.kt`, `CursorOverlayGlProgram.kt`, `TapRippleGlProgram.kt`, & `GlMirrorRenderer.kt`: `MirrorRenderQuality`, `visualConfig: StateFlow<MirrorVisualConfig>`, stable `FULL_SCREEN`/`SAFE_AREA` viewport locking (`updateStableArea` + `isMenuPillTap` with 450ms wake grace window + `isSafeAreaMarginTap`), UV crop/rotation, `mediump` color ALU + `highp` UV OES fragment shaders, `uBrightnessBoost` gamma shadow-lift shader, `uNightFilter` warm comfort shader, zero-overdraw scissored `uAmbientMode` FIT pillarbox strips (`computePillarboxStrips`), 0 FPS static GL privacy curtain, `TapRippleGlProgram` expanding cyan tap feedback ring, and dynamic FPS/2-tier thermal-eco/15 FPS idle/browser-eco (`setBrowserEcoPacingActive`) frame pacing.
- `VirtualDisplayController.kt`, `MirroringForegroundService.kt`, `MediaProjectionPromptActivity.kt`, `MirroringConsentLauncher.kt`: API 34+ `MediaProjectionConfig` (`FULL_SCREEN` vs `SINGLE_APP`), `onCapturedContentResize`/`onCapturedContentVisibilityChanged`, `refreshCaptureSize()` hot-resize on quality/thermal changes, 2-tier `PowerManager.OnThermalStatusChangedListener` (`LIGHT`/`MODERATE+`), screen-lock receiver, 3 notification actions (Privacy Curtain, Dimmer, Stop), and 5-min paused-capture auto-stop.

## Verification & Invariant Tests
- `core/mirroring/src/test/kotlin/com/keel/auto/core/mirroring/TransformSnapshotTest.kt` & `TransformCalculatorTest.kt` (`@invariant INV-MIR-01..03`).
- `core/mirroring/src/test/kotlin/com/keel/auto/core/mirroring/CaptureDimensionsTest.kt` (`@invariant INV-MIR-06`).
- `core/mirroring/src/test/kotlin/com/keel/auto/core/mirroring/MirroringRuntimeTest.kt` (`@invariant INV-MIR-04`, `@invariant INV-MIR-05`).
- `core/mirroring/src/test/kotlin/com/keel/auto/core/mirroring/GlMirrorRendererTest.kt`, `MirrorTelemetryAndOsdTest.kt`, & `MirrorProFeaturesTest.kt` (`@invariant INV-MIR-01`, `@invariant INV-MIR-03`).
- Command: `./scripts/harness.sh test-ui-unit` & `./scripts/harness.sh typecheck`.
