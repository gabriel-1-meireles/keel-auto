# Technical Specification: OpenGL ES Rendering & Input Mapping

This document details the internals of the video rendering pipeline (`:core:mirroring`) and the inverse coordinate and gesture translation layer (`:core:input`).

---

## 1. OpenGL ES Rendering Pipeline (`:core:mirroring`)

### 1.1 `GLThread` Architecture

All EGL/OpenGL ES state lives exclusively on a single dedicated thread (`HandlerThread("KeelGLThread")`) to satisfy `EGLContext` thread-affinity requirements.

```text
[Phone Display]
      │
      ▼ (MediaProjection.createVirtualDisplay)
[SurfaceTexture (OES Texture ID)]
      │  onFrameAvailable() -> signal GLThread
      ▼
[GLThread: OES Shader -> Quad]
      │  Apply Transform (FIT / FILL / CROP) + Viewport + Brightness
      ▼
[EGLSurface (Car Surface)] ──► eglSwapBuffers() ──► Android Auto Head Unit
```

### 1.2 `VirtualDisplay` Sizing

To avoid wasting GPU bandwidth and introducing aliasing:
- The `VirtualDisplay` does not need to exceed the useful upper bound between the phone screen and the `CarSurface` (e.g., capping the longest edge proportionally when the phone is `1080x2400` and the head unit is `1280x720`).
- Whenever `DisplayManager.DisplayListener.onDisplayChanged` detects a rotation change (`Surface.ROTATION_0`, `90`, `180`, `270`) or display resize, `VirtualDisplay.resize(w, h, dpi)` is invoked and `TransformSnapshot` is recomputed.

### 1.3 Scale Modes (`ScaleMode`)

Let:
- $(W_p, H_p)$ be the current dimensions of the captured phone texture (accounting for current display rotation).
- $(W_c, H_c)$ be the dimensions of the visible area of `CarSurface` (derived from `visibleArea` reported by `SurfaceCallback.onVisibleAreaChanged`, so interactive content is not drawn underneath the `NavigationTemplate` `ActionStrip`).

Define the aspect ratios:
$$R_p = \frac{W_p}{H_p}, \quad R_c = \frac{W_c}{H_c}$$

1. **`FIT` (Letterbox / Pillarbox — Zero cropping):**
   - Preserves the entire frame without cropping, adding black bars when $R_p \neq R_c$.
   - If $R_p > R_c$ (source wider than car): `drawnWidth = W_c`, `drawnHeight = W_c / R_p`.
   - If $R_p \le R_c$ (source taller than car, e.g. portrait phone): `drawnHeight = H_c`, `drawnWidth = H_c * R_p`.
2. **`FILL` / `CROP` (Center Crop — No black bars):**
   - Fills the entire visible car area while preserving aspect ratio, cropping overflow edges.
   - If $R_p > R_c$: `drawnHeight = H_c`, `drawnWidth = H_c * R_p` (crops left/right).
   - If $R_p \le R_c$: `drawnWidth = W_c`, `drawnHeight = W_c / R_p` (crops top/bottom).
3. **`STRETCH` (Optional):**
   - `drawnWidth = W_c`, `drawnHeight = H_c` (stretches aspect ratio to fill).

### 1.4 `TransformSnapshot` (Immutable Input Contract)

Every geometry change publishes an immutable snapshot:

```kotlin
data class TransformSnapshot(
    val carSurfaceWidth: Int,
    val carSurfaceHeight: Int,
    val visibleRect: RectF,     // unobstructed area reported by onVisibleAreaChanged
    val drawnRect: RectF,       // actual rectangle where the phone frame is drawn on CarSurface
    val phoneWidth: Int,        // current logical width of the phone display
    val phoneHeight: Int,       // current logical height of the phone display
    val scaleMode: ScaleMode
)
```

---

## 2. Inverse Coordinate & Gesture Mapping (`:core:input`)

### 2.1 Converting `(carX, carY)` to `(phoneX, phoneY)`

When `SurfaceCallback.onClick(x, y)` arrives in `:core:car-bridge`:

1. Check whether `(x, y)` lies inside `drawnRect` (in `FIT` mode, taps outside `drawnRect` hit letterbox bars and are ignored to prevent accidental clicks).
2. Normalize within the drawn rectangle:
   $$u = \frac{x - \text{drawnRect.left}}{\text{drawnRect.width()}}, \quad v = \frac{y - \text{drawnRect.top}}{\text{drawnRect.height()}}$$
3. Map to physical phone coordinates:
   $$\text{phoneX} = \text{clamp}(u \cdot \text{phoneWidth}, 0, \text{phoneWidth} - 1)$$
   $$\text{phoneY} = \text{clamp}(v \cdot \text{phoneHeight}, 0, \text{phoneHeight} - 1)$$

> **Note for `CROP`/`FILL` mode:** Because `drawnRect` extends past `visibleRect` (e.g. `left < 0` or `top < 0`), the normalized formula remains mathematically exact: a negative `drawnRect.left` shifts $u$ into the visible slice of the source texture.

### 2.2 Tap (`onClick`)

- Build a `Path` at `(phoneX, phoneY)`.
- Create `GestureDescription.StrokeDescription(path, startTime = 0L, duration = 50L)`.
- Dispatch via `AccessibilityService.dispatchGesture(...)`.

### 2.3 Scroll (`onScroll(distanceX, distanceY)`)

Because Jetpack Car App Library's `SurfaceCallback.onScroll(distanceX, distanceY)` delivers **incremental deltas** (often many callbacks per second during a drag) without guaranteeing the initial finger coordinates across all host versions:

1. **Time-Window Batching:**
   - Accumulate `accDx += distanceX` and `accDy += distanceY` over a short window (e.g. `60–100 ms`) or until a minimum pixel threshold is reached before dispatching, avoiding saturating `AccessibilityService` with micro-gestures.
2. **Swipe Anchor Point:**
   - Use the center of the phone display `(phoneWidth / 2f, phoneHeight / 2f)` (or the most recent `onClick` coordinate if recent).
3. **Direction, Scaling & Edge Clamping:**
   - Follow Android `GestureDetector.onScroll` sign conventions (`distanceX > 0` = finger dragged left).
   - Scale `(accDx, accDy)` by `(phoneWidth / drawnRect.width(), phoneHeight / drawnRect.height())` and clamp endpoints within `[margin, phoneDim - margin]` so swipes never accidentally trigger Android system edge-back gestures.
4. **Gesture Duration:**
   - `duration = 150L–250L ms` for smooth scrolling without unintended aggressive flings.

---

## 3. Force Landscape Rotation (`SYSTEM_ALERT_WINDOW`)

When the user enables **Force Landscape** from the car screen:
- `OverlayManager` attaches a transparent `1x1 px` `View` to `WindowManager` with:
  - `type`: `WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY`
  - `flags`: `FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCHABLE or FLAG_LAYOUT_NO_LIMITS`
  - `screenOrientation`: `ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE` (or `SCREEN_ORIENTATION_USER_LANDSCAPE`)
- This instructs Android's `WindowManager` to rotate the display to landscape even when foreground apps default to portrait (unless the app strictly locks orientation at the system level).
- When toggled off or when the Android Auto session ends, the `View` is removed immediately to restore normal phone orientation behavior.
