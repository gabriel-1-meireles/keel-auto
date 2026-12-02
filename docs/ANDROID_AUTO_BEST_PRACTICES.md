# Android Auto Best Practices (`androidx.car.app`)

This guide summarizes the official **Android for Cars App Library** (`developer.android.com`) best practices as applied to **Keel Auto** (`CarAppService` + `CATEGORY_NAVIGATION` + `NavigationTemplate` + `SurfaceCallback`).

---

## 1. Core Architecture: `CarAppService`, `Session`, and `Screen`

### 1.1 `CarAppService` and `HostValidator`
- Export `CarAppService` in `AndroidManifest.xml` (`android:exported="true"`) with the `androidx.car.app.CarAppService` intent filter and `androidx.car.app.category.NAVIGATION` category.
- **Keep `CarAppService` thin:** delegate all heavy work (capture, rendering, input, media playback) to dedicated controllers/services.
- **Secure `createHostValidator()`:**
  - Use `HostValidator.ALLOW_ALL_HOSTS_VALIDATOR` **only** in debuggable builds (`FLAG_DEBUGGABLE != 0`) for DHU testing.
  - In release builds, explicitly validate against the official host allowlist (`HostValidator.Builder(applicationContext).addAllowedHosts(...).build()`).

```kotlin
class KeelCarAppService : CarAppService() {
    override fun createHostValidator(): HostValidator {
        return if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(R.array.hosts_allowlist_sample)
                .build()
        }
    }

    override fun onCreateSession(sessionInfo: SessionInfo): Session = KeelCarSession()
}
```

### 1.2 `Session` and Back Stack
- `Session` implements `LifecycleOwner` and represents an active car connection. Use its `lifecycleScope` to collect `StateFlow` updates for permissions and mirroring/playback state.
- Keep navigation stacks shallow (`PreconditionScreen` -> `MirrorNavigationScreen`) so Back navigation is always predictable.

### 1.3 `Screen`, `invalidate()`, and Template Quotas
- Car UI is strictly **template-driven** (`onGetTemplate()`), never standard Android Views.
- To update an active screen (e.g. toggling scale mode or permission status), call `invalidate()`:
  - **Quota Rule:** Returning the **same template type** after `invalidate()` counts as a **refresh** and does **not** consume the 5-step task flow quota.
- **5-Step Task Flow Limit:** Keep template flows well within 5 screens on `ScreenManager`.

---

## 2. Manifest, Permissions, and Car API Levels

### 2.1 Required Permissions & Metadata
Using `NavigationTemplate` and accessing the car `Surface` requires:

```xml
<uses-permission android:name="androidx.car.app.NAVIGATION_TEMPLATES" />
<uses-permission android:name="androidx.car.app.ACCESS_SURFACE" />

<application ...>
    <meta-data
        android:name="androidx.car.app.minCarApiLevel"
        android:value="1" />
</application>
```

### 2.2 Progressive Compatibility (`CarAppApiLevels` & `@RequiresCarApi`)
- Check `carContext.carAppApiLevel` at runtime before relying on newer capabilities and annotate level-gated methods with `@RequiresCarApi(...)`.
- Key levels for Keel Auto:
  - `SurfaceCallback.onScroll`, `onFling`, and `onScale`: **Car App API Level 2**.
  - `SurfaceCallback.onClick(x, y)`: **Car App API Level 5** (`CarAppApiLevels.LEVEL_5`).

---

## 3. Critical `NavigationTemplate` & `SurfaceCallback` Rules

### 3.1 `Action.PAN` Is Mandatory for Surface Gestures
- For the host to deliver `onClick`, `onScroll`, `onFling`, and `onScale` to `SurfaceCallback`, `NavigationTemplate` **must include `Action.PAN`** inside `MapActionStrip` (`setMapActionStrip(...)`) and register `setPanModeListener(...)`.
- Without `Action.PAN`, the Android Auto host will **not forward** surface touch or gesture events to the app.

### 3.2 Strict ActionStrip & MapActionStrip Limits
Exceeding these limits throws a runtime exception in the Car App Library:
- **Standard templates** (`PaneTemplate`, `ListTemplate`): max **2 actions** in `ActionStrip`.
- **`NavigationTemplate` (`setActionStrip`)**: max **4 actions**, with **at most 1 action containing text** (the rest must be icon-only).
- **`NavigationTemplate` (`setMapActionStrip`)**: max **4 actions** (all icon-only, always including `Action.PAN`).

### 3.3 `onVisibleAreaChanged` vs. `onStableAreaChanged`
- **`onStableAreaChanged(Rect stableArea)`**: Smallest rectangle **always visible**, even when floating bars or `ActionStrip` are expanded. Use for critical fixed indicators.
- **`onVisibleAreaChanged(Rect visibleArea)`**: Currently unobstructed `Surface` area. Expands when the host auto-hides `ActionStrip` and shrinks when controls reappear. Use to update the renderer viewport and `TransformSnapshot` so touch mapping stays aligned.

### 3.4 `Surface` Thread Safety
- Update `Surface`, `visibleArea`, and `stableArea` in a thread-safe manner (`@Volatile` or posted to `GLThread`), and always verify the `Surface` is still valid before calling `eglSwapBuffers()` after `onSurfaceDestroyed`.

---

## 4. UX Quality, Dark Mode, and Driver Safety

- **Responsiveness (`DR-1`):** Every car action must respond in **under 2 seconds** (never block the main thread inside `Action.onClick` or `onGetTemplate()`).
- **Light / Dark Mode (`onCarConfigurationChanged`):** Cars switch day/night themes automatically (tunnels, headlights). Handle `Session.onCarConfigurationChanged(newConfiguration)` and `carContext.isDarkMode()` to keep icons and overlays legible.
- **Road Safety:** Video mirroring, web browsing, and media playback on the head unit are strictly intended for **parked use only**. Never use visual mirroring while driving.

---

## 5. Audio Management (`AudioFocus`)

To coexist cleanly with phone calls, car radio, and navigation prompts:
- Request focus with `AudioFocusRequest.Builder(...)` using `AudioAttributes.USAGE_MEDIA` (`AUDIOFOCUS_GAIN`).
- Handle `AudioManager.OnAudioFocusChangeListener` explicitly:
  - `AUDIOFOCUS_LOSS`: pause/stop playback and release focus immediately.
  - `AUDIOFOCUS_LOSS_TRANSIENT` / `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK`: pause or duck volume until `AUDIOFOCUS_GAIN` returns.

---

## 6. Testing Strategy (JVM + DHU)

### 6.1 Carless JVM Unit Tests (`androidx.car.app:app-testing`)
- Use `TestCarContext`, `SessionController`, and `ScreenController` in `:core:car-bridge` to verify:
  - `PreconditionScreen` <-> `MirrorNavigationScreen` transitions.
  - `NavigationTemplate` always includes `Action.PAN` and respects the max-4 action limits.
  - Behavior across `CarAppApiLevels` and `onCarConfigurationChanged` (day/night).

### 6.2 Desktop Head Unit (DHU) Integration Testing
- Validate on the **DHU** before testing in a physical vehicle:
  - Multiple resolutions and aspect ratios (`800x480`, `1280x720`, `1920x720` ultrawide).
  - Auto-hiding `ActionStrip` (`onVisibleAreaChanged` vs. `onStableAreaChanged`).
  - Day/night transitions, `AudioFocus` loss/gain, and touch vs. rotary input.
