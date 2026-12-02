# Module Contract: `input`

- **Scope:** Inverse coordinate mapping (`CoordinateTransformer`), time-batched scroll accumulation (`ScrollAccumulator`), virtual cursor/long-press (`VirtualCursorController`), serialized gesture queuing (`InputActionQueue`), `InputRuntime`, and `MirrorAccessibilityService`.
- **Owned Tables:** none
- **Domain Required:** true
- **Max Complexity:** AST <= 15

## Business Rules & Non-Negotiable Invariants
- `[INV-INP-01]` `CoordinateTransformer.carToPhone` maps via `TransformSnapshot.drawnRect`, rejecting out-of-bounds taps in `ScaleMode.FIT` (`null`) and clamping `FILL`/`CROP` inside `[0, targetWidth - 1]` x `[0, targetHeight - 1]`.
- `[INV-INP-02]` `ScrollAccumulator` batches `onScroll` deltas over a `60-100ms` window (or `>= 24px` displacement), converts deltas to target display space, anchors at recent tap (`< 1500ms`) or screen center, and clamps start/end within safe edge margins (`>= 24px`).
- `[INV-INP-03]` `InputActionQueue` serializes `Tap`, `LongPress`, `Swipe`, and `Pinch` gestures so concurrent `AccessibilityService.dispatchGesture` calls never overlap or deadlock if a callback stalls.
- `[INV-INP-04]` `:core:input` never depends on `:core:car-bridge`; `MirrorAccessibilityService` publishes connection status and `foregroundPackage`, and executes `dispatchGesture` / `performGlobalAction` through `InputRuntime`.
- `[INV-INP-05]` `VirtualCursorController` maintains bounded normalized/clamped cursor coordinates for rotary/long-press interaction (`LongPress >= 550ms` within safe display margins) across arbitrary target dimensions.

## Public Seams & Contracts
- `CoordinateTransformer.kt` & `VirtualCursorController.kt`: Inverse touch mapping (rotation- & crop-aware), `FlingSwipe` / `mapFlingVelocity` momentum swipe mapping, bounded virtual cursor state, and `moveByNormalizedDelta` / `moveByCarDelta`.
- `ScrollAccumulator.kt`: Time-windowed scroll batching (`DEFAULT_WINDOW_MS = 80L`, `FAST_WINDOW_MS = 60L`, `DEFAULT_MIN_DISPLACEMENT_PX = 24f`).
- `InputActionQueue.kt`: `InputGesture` (`Tap`, `LongPress`, `Swipe`, `Pinch` with `FAST_TAP_DURATION_MS = 36L`, `FAST_SWIPE_DURATION_MS = 120L`, `DEFAULT_PINCH_DURATION_MS = 220L`) and serialized `InputActionQueue`.
- `InputRuntime.kt`, `MirrorAccessibilityService.kt`, & `AccessibilityServiceSupport.kt`: `GlobalInputAction`, `InputBridge` (`injectText`), `InputRuntime` (`foregroundPackage`, `isProtectedContentActive`, `injectTextIntoFocusedField`, `dispatchPinchZoom`), and `MirrorAccessibilityService` (`TYPE_WINDOW_STATE_CHANGED` filtering, DRM/protected-app detection, `FOCUS_INPUT` + `ACTION_SET_TEXT` injection, two-stroke pinch zoom).

## Verification & Invariant Tests
- `core/input/src/test/kotlin/com/keel/auto/core/input/CoordinateTransformerTest.kt` (`@invariant INV-INP-01`).
- `core/input/src/test/kotlin/com/keel/auto/core/input/ScrollAccumulatorTest.kt` (`@invariant INV-INP-02`).
- `core/input/src/test/kotlin/com/keel/auto/core/input/InputActionQueueTest.kt` (`@invariant INV-INP-03`, `@invariant INV-INP-04`).
- `core/input/src/test/kotlin/com/keel/auto/core/input/AccessibilityServiceSupportTest.kt` & `MirrorProInputTest.kt` (crop/rotation inversion, fling velocity, DRM detection, text injection).
- `core/input/src/test/kotlin/com/keel/auto/core/input/VirtualCursorControllerTest.kt` (`@invariant INV-INP-05`).
- Command: `./scripts/harness.sh test-ui-unit` & `./scripts/harness.sh typecheck`.
