package com.keel.auto.core.mirroring

import android.graphics.SurfaceTexture
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Message
import android.os.Process
import android.util.Log
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Rendering quality preset for OES external texture sampling in [GlMirrorRenderer]. */
enum class MirrorRenderQuality {
    BALANCED,
    HIGH_SHARPNESS
}

/**
 * Dedicated KeelGLThread OpenGL ES 2.0 renderer for Phase 2 live phone mirroring.
 * Consumes VirtualDisplay frames via SurfaceTexture (GL_TEXTURE_EXTERNAL_OES), applies
 * FIT/FILL/CROP geometry, and publishes immutable TransformSnapshots for inverse touch mapping.
 */
@Suppress("LargeClass", "TooManyFunctions")
class GlMirrorRenderer(
    initialSourceWidth: Int = DEFAULT_SOURCE_WIDTH,
    initialSourceHeight: Int = DEFAULT_SOURCE_HEIGHT
) : MirrorInputSurfaceSink {
    private val stateLock = Any()
    private val surfaceLock = Any()

    private val released = AtomicBoolean(false)
    private val surfaceGeneration = AtomicLong(0L)

    private var sourceWidth = initialSourceWidth.coerceAtLeast(1)
    private var sourceHeight = initialSourceHeight.coerceAtLeast(1)
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var visibleRect = ViewportRect(0f, 0f, 0f, 0f)
    private var hasExplicitVisibleArea = false
    private var hostVisibleRect: ViewportRect? = null
    private var hostStableRect: ViewportRect? = null
    private var observedShrunkHostVisibleRect: ViewportRect? = null
    private var observedSplitPanelRect: ViewportRect? = null
    private var currentScaleMode = ScaleMode.FIT
    private var currentRenderQuality = MirrorRenderQuality.BALANCED
    private var currentVisualConfig = MirrorVisualConfig()
    private var mediaPlaybackPacingActive = false
    private var browserEcoPacingActive = false
    private var cursorOverlay = CursorOverlayState()
    private var tapRipple = TapRippleState()
    private var osdOverlay = OsdOverlayState()
    private var menuPillOverlay = MenuPillOverlayState()
    private var subtitleOverlay = SubtitleOverlayState()
    private var mediaControlsOverlay = MediaControlsOverlayState()
    private var hostBarsHidden = false
    private var lastBarsHiddenAtNs = 0L
    private var lastMenuPillHitRect: ViewportRect? = null
    private var osdVersion = 0L
    private var mediaHudVersion = 0L
    private var attachedSurface: Surface? = null

    private val _scaleMode = MutableStateFlow(ScaleMode.FIT)
    val scaleMode: StateFlow<ScaleMode> = _scaleMode.asStateFlow()

    private val _renderQuality = MutableStateFlow(MirrorRenderQuality.BALANCED)
    val renderQuality: StateFlow<MirrorRenderQuality> = _renderQuality.asStateFlow()

    private val _visualConfig = MutableStateFlow(MirrorVisualConfig())
    val visualConfig: StateFlow<MirrorVisualConfig> = _visualConfig.asStateFlow()

    private val telemetryTracker = MirrorTelemetryTracker()
    private val _telemetry = MutableStateFlow(MirrorTelemetry())
    val telemetry: StateFlow<MirrorTelemetry> = _telemetry.asStateFlow()

    private val _snapshot =
        MutableStateFlow(
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 0,
                surfaceHeight = 0,
                visibleRect = visibleRect,
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                scaleMode = ScaleMode.FIT
            )
        )
    val snapshot: StateFlow<TransformSnapshot> = _snapshot.asStateFlow()

    private val eglContext = EglSurfaceContext()
    private val glProgram = OesMirrorGlProgram()
    private val stMatrix = FloatArray(MATRIX_SIZE)

    private var surfaceTexture: SurfaceTexture? = null
    private var inputSurface: Surface? = null
    private var surfaceTextureAttachedToGl = false
    private val pendingFrames = AtomicInteger(0)
    private val renderScheduled = AtomicBoolean(false)
    private var hasFrame = false
    private var lastFrameRenderNs = 0L
    private var lastPrivacyCurtainKey: PrivacyCurtainRenderKey? = null

    private val glThreadLock = Any()

    @Volatile
    private var glThread: HandlerThread? = null

    @Volatile
    private var glHandler: Handler? = null

    /** Attaches a car [surface] of [width]x[height] and renders incoming OES frames on KeelGLThread. */
    fun attachSurface(surface: Surface, width: Int, height: Int) {
        val canAttach = !released.get() && surface.isValid
        if (!canAttach || width <= 0 || height <= 0) {
            return
        }
        synchronized(stateLock) {
            val sameSize = surfaceWidth == width && surfaceHeight == height
            surfaceWidth = width
            surfaceHeight = height
            if (!sameSize) {
                resetHostAreaTrackingLocked()
            }
            visibleRect = resolveEffectiveViewportLocked()
            hasExplicitVisibleArea =
                safeVisualConfig().viewportMode == MirrorViewportMode.SAFE_AREA &&
                (hostStableRect != null || observedShrunkHostVisibleRect != null || hostVisibleRect != null)
            syncMenuPillLocked()
            publishSnapshotLocked()
        }
        val generation =
            synchronized(surfaceLock) {
                attachedSurface = surface
                surfaceGeneration.incrementAndGet()
            }
        val handler = ensureGlThreadStarted()
        if (handler != null && safeGlThreadAlive()) {
            handler.post { attachWindowOnGlThread(surface, generation) }
        }
    }

    private fun attachWindowOnGlThread(surface: Surface, generation: Long) {
        val stillCurrent = !released.get() && surfaceGeneration.get() == generation
        if (stillCurrent && surface.isValid && eglContext.attachWindowSurface(surface)) {
            safeGlHandler()?.removeCallbacksAndMessages(RENDER_MESSAGE_TOKEN)
            renderScheduled.set(false)
            lastFrameRenderNs = 0L
            lastPrivacyCurtainKey = null
            val (quality, privacyActive) =
                synchronized(stateLock) {
                    currentRenderQuality to safeVisualConfig().privacyCurtainActive
                }
            if (!hasFrame && !privacyActive) {
                clearAttachedOutputOnGlThread()
            }
            glProgram.ensureInitialized(quality)
            consumeAndDrawFrame(generation)
        }
    }

    /**
     * Tracks the transient unobscured car surface area reported by `SurfaceCallback.onVisibleAreaChanged`.
     * Updates Menu pill visibility without resizing the rendered viewport when hover bars toggle.
     */
    fun updateVisibleArea(left: Int, top: Int, right: Int, bottom: Int) {
        if (released.get()) {
            return
        }
        val shouldRender =
            synchronized(stateLock) {
                val rawRect = ViewportRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
                val clamped = TransformCalculator.clampVisibleRect(rawRect, surfaceWidth, surfaceHeight) ?: return
                hostVisibleRect = clamped
                val isInset = MenuPillGeometry.isInsetFromSurface(clamped, surfaceWidth, surfaceHeight)
                if (hostStableRect == null && isInset) {
                    observedShrunkHostVisibleRect = clamped
                }
                applyHostAreaChangeLocked()
            }
        if (shouldRender && isSurfaceAttached()) {
            scheduleRender(surfaceGeneration.get())
        }
    }

    /**
     * Updates the stable unobscured car surface area reported by `SurfaceCallback.onStableAreaChanged`.
     * Anchors rendering in [MirrorViewportMode.SAFE_AREA] and drives bar-hidden detection for the Menu pill.
     */
    fun updateStableArea(left: Int, top: Int, right: Int, bottom: Int) {
        if (released.get()) {
            return
        }
        val shouldRender =
            synchronized(stateLock) {
                val rawRect = ViewportRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
                val clamped = TransformCalculator.clampVisibleRect(rawRect, surfaceWidth, surfaceHeight) ?: return
                hostStableRect = clamped
                applyHostAreaChangeLocked()
            }
        if (shouldRender && isSurfaceAttached()) {
            scheduleRender(surfaceGeneration.get())
        }
    }

    /** Sets the car display framing mode ([MirrorViewportMode.FULL_SCREEN] or [MirrorViewportMode.SAFE_AREA]). */
    fun setViewportMode(mode: MirrorViewportMode) {
        updateVisualConfig { it.copy(viewportMode = mode) }
    }

    /**
     * Enables native-cadence (60 fps) pacing during active IPTV/video playback so mirroring FPS caps
     * do not judder 50/60 fps broadcasts while keeping thermal throttling protection active.
     */
    fun setMediaPlaybackPacingActive(active: Boolean) {
        if (released.get()) {
            return
        }
        synchronized(stateLock) {
            mediaPlaybackPacingActive = active
        }
    }

    /**
     * Enables 30 fps Eco Mode pacing for offscreen browser rendering when opted in by the user,
     * reducing GPU swap rate without affecting native media player cadence.
     */
    fun setBrowserEcoPacingActive(active: Boolean) {
        if (released.get()) {
            return
        }
        synchronized(stateLock) {
            browserEcoPacingActive = active
        }
    }

    /** Toggles between [MirrorViewportMode.FULL_SCREEN] and [MirrorViewportMode.SAFE_AREA]. */
    fun cycleViewportMode(): MirrorViewportMode {
        if (released.get()) {
            return synchronized(stateLock) { safeVisualConfig().viewportMode }
        }
        var nextMode = MirrorViewportMode.FULL_SCREEN
        updateVisualConfig { current ->
            nextMode = current.viewportMode.next()
            current.copy(viewportMode = nextMode)
        }
        return nextMode
    }

    /** Returns `true` when `([carX], [carY])` hits the active or recently hidden corner Menu pill. */
    fun isMenuPillTap(carX: Float, carY: Float, nowNs: Long = System.nanoTime()): Boolean = synchronized(stateLock) {
        val current = safeMenuPillOverlay()
        val hitsVisible = current.visible && current.hitRect.contains(carX, carY)
        val recentHit =
            lastMenuPillHitRect?.contains(carX, carY) == true &&
                lastBarsHiddenAtNs > 0L &&
                (nowNs - lastBarsHiddenAtNs) in 0L..MENU_PILL_WAKE_GRACE_NS
        hitsVisible || recentHit
    }

    /** Returns `true` when in [MirrorViewportMode.SAFE_AREA] and `([carX], [carY])` falls in the outer bar margin. */
    fun isSafeAreaMarginTap(carX: Float, carY: Float): Boolean = synchronized(stateLock) {
        val mode = safeVisualConfig().viewportMode
        val hasSurface = surfaceWidth > 0 && surfaceHeight > 0
        val hasViewport = hasSurface && visibleRect.width() > 0f && visibleRect.height() > 0f
        mode == MirrorViewportMode.SAFE_AREA && hasViewport && !visibleRect.contains(carX, carY)
    }

    /** Applies [mode] and recomputes the published [TransformSnapshot]. */
    fun setScaleMode(mode: ScaleMode) {
        if (released.get()) {
            return
        }
        synchronized(stateLock) {
            if (currentScaleMode == mode) {
                return
            }
            currentScaleMode = mode
            _scaleMode.value = mode
            publishSnapshotLocked(renderAfter = isSurfaceAttached())
        }
    }

    /** Cycles through [ScaleMode.FIT], [ScaleMode.FILL], and [ScaleMode.CROP]. */
    fun cycleScaleMode(): ScaleMode = synchronized(stateLock) {
        val entries = ScaleMode.entries
        val next = entries[(currentScaleMode.ordinal + 1) % entries.size]
        currentScaleMode = next
        _scaleMode.value = next
        publishSnapshotLocked(renderAfter = true)
        next
    }

    /** Switches the OES fragment shader quality preset and schedules a redraw when attached. */
    fun setRenderQuality(quality: MirrorRenderQuality) {
        if (released.get()) {
            return
        }
        val changed =
            synchronized(stateLock) {
                if (currentRenderQuality == quality) {
                    false
                } else {
                    currentRenderQuality = quality
                    _renderQuality.value = quality
                    true
                }
            }
        if (changed) {
            MirroringRuntime.requestCaptureSizeRefresh()
            if (isSurfaceAttached()) {
                scheduleRender(surfaceGeneration.get())
            }
        }
    }

    /** Atomically transforms [MirrorVisualConfig], recomputes [TransformSnapshot], and redraws when attached. */
    fun updateVisualConfig(transform: (MirrorVisualConfig) -> MirrorVisualConfig) {
        if (released.get()) {
            return
        }
        synchronized(stateLock) {
            val previous = safeVisualConfig()
            val candidate = transform(previous)
            val next = candidate.copy(overscan = candidate.overscan.sanitized())
            if (next == previous) {
                return
            }
            currentVisualConfig = next
            safeVisualConfigFlow()?.value = next
            if (next.viewportMode != previous.viewportMode) {
                lastMenuPillHitRect = null
                lastBarsHiddenAtNs = 0L
                if (surfaceWidth > 0 && surfaceHeight > 0) {
                    visibleRect = resolveEffectiveViewportLocked()
                    hasExplicitVisibleArea =
                        next.viewportMode == MirrorViewportMode.SAFE_AREA &&
                        (hostStableRect != null || observedShrunkHostVisibleRect != null || hostVisibleRect != null)
                    syncMenuPillLocked()
                }
            }
            publishSnapshotLocked(renderAfter = isSurfaceAttached())
        }
    }

    /** Enables or disables UV cropping of Android status and navigation system bars. */
    fun setCropSystemBars(enabled: Boolean) {
        updateVisualConfig { it.copy(cropSystemBars = enabled) }
    }

    /** Sets explicit clockwise GL output [rotation] and recomputes geometry. */
    fun setRotation(rotation: MirrorRotation) {
        updateVisualConfig { it.copy(rotation = rotation) }
    }

    /** Cycles clockwise GL output rotation (`0 -> 90 -> 180 -> 270 -> 0`) and returns the next value. */
    fun cycleRotation(): MirrorRotation {
        if (released.get()) {
            return synchronized(stateLock) { safeVisualConfig().rotation }
        }
        var nextRotation = MirrorRotation.DEG_0
        updateVisualConfig { current ->
            nextRotation = current.rotation.next()
            current.copy(rotation = nextRotation)
        }
        return nextRotation
    }

    /** Applies symmetric visible-area [overscan] inset margins for OEM displays that clip edges. */
    fun setOverscan(overscan: MirrorOverscanMargins) {
        updateVisualConfig { it.copy(overscan = overscan.sanitized()) }
    }

    /** Enables or disables the night comfort warmth/attenuation shader filter (active in car dark mode). */
    fun setNightFilterEnabled(enabled: Boolean) {
        updateVisualConfig { it.copy(nightFilterEnabled = enabled) }
    }

    /** Updates whether the car head unit is currently in dark mode for the night comfort filter. */
    fun setCarDarkMode(enabled: Boolean) {
        updateVisualConfig { it.copy(carDarkModeActive = enabled) }
    }

    /** Sets the global output luminance [boost] applied in the OES fragment shader across all modes. */
    fun setBrightnessBoost(boost: MirrorBrightnessBoost) {
        updateVisualConfig { it.copy(brightnessBoost = boost) }
    }

    /** Cycles through [MirrorBrightnessBoost] presets (`0 -> +20 -> +40 -> +60 -> 0`) and returns the next value. */
    fun cycleBrightnessBoost(): MirrorBrightnessBoost {
        if (released.get()) {
            return synchronized(stateLock) { safeVisualConfig().brightnessBoost }
        }
        var nextBoost = MirrorBrightnessBoost.NORMAL
        updateVisualConfig { current ->
            nextBoost = current.brightnessBoost.next()
            current.copy(brightnessBoost = nextBoost)
        }
        return nextBoost
    }

    /** Enables or disables the ambient blurred pillarbox backdrop in FIT mode. */
    fun setAmbientPillarboxEnabled(enabled: Boolean) {
        updateVisualConfig { it.copy(ambientPillarboxEnabled = enabled) }
    }

    /** Enables or disables the GL privacy curtain while keeping MediaProjection alive. */
    fun setPrivacyCurtain(active: Boolean) {
        updateVisualConfig { it.copy(privacyCurtainActive = active) }
    }

    /** Sets the target frame pacing cap for KeelGLThread rendering. */
    fun setFpsCap(cap: MirrorFpsCap) {
        updateVisualConfig { it.copy(fpsCap = cap) }
    }

    /** Cycles through [MirrorFpsCap] presets (`30 -> 45 -> 60 -> 30`) and returns the next value. */
    fun cycleFpsCap(): MirrorFpsCap {
        if (released.get()) {
            return synchronized(stateLock) { safeVisualConfig().fpsCap }
        }
        var nextCap = MirrorFpsCap.FPS_60
        updateVisualConfig { current ->
            nextCap = current.fpsCap.next()
            current.copy(fpsCap = nextCap)
        }
        return nextCap
    }

    /** Enables or disables automatic 30fps throttling when device thermal status reaches moderate+. */
    fun setThermalEcoEnabled(enabled: Boolean) {
        updateVisualConfig { it.copy(thermalEcoEnabled = enabled) }
    }

    /** Updates whether the host device is currently reporting thermal throttling. */
    fun setThermalThrottled(throttled: Boolean) {
        updateVisualConfig { current ->
            val nextLevel =
                if (throttled) {
                    if (current.thermalLevel == MirrorThermalLevel.NONE) {
                        MirrorThermalLevel.MODERATE_OR_HIGHER
                    } else {
                        current.thermalLevel
                    }
                } else {
                    MirrorThermalLevel.NONE
                }
            current.copy(thermalThrottled = throttled, thermalLevel = nextLevel)
        }
    }

    /** Updates progressive thermal pressure tier from PowerManager.OnThermalStatusChangedListener. */
    fun setThermalLevel(level: MirrorThermalLevel) {
        updateVisualConfig {
            it.copy(
                thermalLevel = level,
                thermalThrottled = level != MirrorThermalLevel.NONE
            )
        }
    }

    /** Enables 15 FPS idle frame pacing while the phone is locked or captured content is hidden. */
    fun setIdleCapturePacing(active: Boolean) {
        updateVisualConfig { it.copy(idleCapturePacing = active) }
    }

    /** Triggers a transient expanding cyan tap ripple at normalized `([normX], [normY])` inside drawnRect. */
    fun showTapRipple(normX: Float, normY: Float) {
        if (released.get()) {
            return
        }
        val clampedX = if (normX.isFinite()) normX.coerceIn(0f, 1f) else 0f
        val clampedY = if (normY.isFinite()) normY.coerceIn(0f, 1f) else 0f
        synchronized(stateLock) {
            tapRipple =
                TapRippleState(
                    active = true,
                    normX = clampedX,
                    normY = clampedY,
                    startedAtNs = System.nanoTime()
                )
        }
        if (isSurfaceAttached()) {
            scheduleRender(surfaceGeneration.get())
        }
    }

    /** Updates the normalized virtual cursor overlay position inside drawnRect and triggers a redraw when attached. */
    fun setCursorOverlay(enabled: Boolean, normX: Float, normY: Float) {
        if (released.get()) {
            return
        }
        val clampedX = if (normX.isNaN()) 0f else normX.coerceIn(0f, 1f)
        val clampedY = if (normY.isNaN()) 0f else normY.coerceIn(0f, 1f)
        val nextCursor = CursorOverlayState(enabled = enabled, normX = clampedX, normY = clampedY)
        val changed =
            synchronized(stateLock) {
                if (cursorOverlay == nextCursor) {
                    false
                } else {
                    cursorOverlay = nextCursor
                    true
                }
            }
        if (changed && isSurfaceAttached()) {
            scheduleRender(surfaceGeneration.get())
        }
    }

    /**
     * Displays a brief dark-tech OSD pill banner inside `drawnRect` on `CarSurface`
     * with optional normalized [progress01] and auto-dismisses after [durationMs].
     */
    fun showOsd(text: String, progress01: Float? = null, durationMs: Long = DEFAULT_OSD_DURATION_MS) {
        if (released.get()) {
            return
        }
        val trimmedText = text.trim()
        if (durationMs <= 0L || (trimmedText.isEmpty() && progress01 == null)) {
            clearOsd()
            return
        }
        val clampedProgress = progress01?.let { if (it.isNaN()) 0f else it.coerceIn(0f, 1f) }
        val version =
            synchronized(stateLock) {
                osdVersion += 1L
                osdOverlay =
                    OsdOverlayState(
                        visible = true,
                        text = trimmedText,
                        progress01 = clampedProgress,
                        expiresAtNs = System.nanoTime() + durationMs * NANOS_PER_MS,
                        version = osdVersion
                    )
                osdVersion
            }
        val surfaceAttached = isSurfaceAttached()
        if (surfaceAttached) {
            ensureGlThreadStarted()
        }
        scheduleOsdExpiryOnHandler(version, durationMs)
        if (surfaceAttached) {
            scheduleRender(surfaceGeneration.get())
        }
    }

    /** Immediately hides any active OSD banner overlay and schedules a redraw if attached. */
    fun clearOsd() {
        if (released.get()) {
            return
        }
        val wasVisible =
            synchronized(stateLock) {
                osdVersion += 1L
                val current = safeOsdOverlay()
                osdOverlay = OsdOverlayState()
                current.visible
            }
        safeGlHandler()?.removeCallbacksAndMessages(OSD_EXPIRE_TOKEN)
        if (wasVisible && isSurfaceAttached()) {
            scheduleRender(surfaceGeneration.get())
        }
    }

    /** Updates active closed-caption subtitle lines drawn on the GL surface; pass empty list to clear. */
    fun setSubtitleLines(lines: List<String>) {
        if (released.get()) {
            return
        }
        val normalized = SubtitleGeometry.normalizeLines(lines)
        val changed =
            synchronized(stateLock) {
                val current = safeSubtitleOverlay()
                if (current.lines == normalized) {
                    false
                } else {
                    subtitleOverlay = SubtitleOverlayState(lines = normalized)
                    true
                }
            }
        if (changed && isSurfaceAttached()) {
            ensureGlThreadStarted()
            scheduleRender(surfaceGeneration.get())
        }
    }

    /** Shows or refreshes the interactive Media Player HUD overlay with optional auto-hide timeout. */
    fun showMediaControls(state: MediaControlsOverlayState, autoHideMs: Long = DEFAULT_MEDIA_HUD_DURATION_MS) {
        if (released.get()) {
            return
        }
        val shouldAutoHide = autoHideMs > 0L && state.isPlaying
        val version =
            synchronized(stateLock) {
                mediaHudVersion += 1L
                mediaControlsOverlay =
                    state.copy(
                        visible = true,
                        expiresAtNs = if (shouldAutoHide) System.nanoTime() + autoHideMs * NANOS_PER_MS else 0L,
                        version = mediaHudVersion
                    )
                mediaHudVersion
            }
        val surfaceAttached = isSurfaceAttached()
        if (surfaceAttached) {
            ensureGlThreadStarted()
        }
        if (shouldAutoHide) {
            scheduleMediaHudExpiryOnHandler(version, autoHideMs)
        } else {
            safeGlHandler()?.removeCallbacksAndMessages(MEDIA_HUD_EXPIRE_TOKEN)
        }
        if (surfaceAttached) {
            scheduleRender(surfaceGeneration.get())
        }
    }

    /** Updates Media Player HUD playback metrics without popping the HUD open when currently hidden. */
    fun updateMediaControlsIfVisible(state: MediaControlsOverlayState) {
        if (released.get()) {
            return
        }
        val (updated, scheduleAutoHide) =
            synchronized(stateLock) {
                val current = safeMediaControlsOverlay()
                if (!current.visible) {
                    false to null
                } else {
                    val transitionedToPlaying = !current.isPlaying && state.isPlaying
                    val nextExpires =
                        when {
                            !state.isPlaying -> 0L
                            transitionedToPlaying -> System.nanoTime() + DEFAULT_MEDIA_HUD_DURATION_MS * NANOS_PER_MS
                            else -> current.expiresAtNs
                        }
                    val nextVersion = if (transitionedToPlaying) ++mediaHudVersion else current.version
                    mediaControlsOverlay =
                        state.copy(
                            visible = true,
                            expiresAtNs = nextExpires,
                            version = nextVersion
                        )
                    true to if (transitionedToPlaying) nextVersion else null
                }
            }
        if (!updated) {
            return
        }
        if (!state.isPlaying) {
            safeGlHandler()?.removeCallbacksAndMessages(MEDIA_HUD_EXPIRE_TOKEN)
        } else if (scheduleAutoHide != null) {
            scheduleMediaHudExpiryOnHandler(scheduleAutoHide, DEFAULT_MEDIA_HUD_DURATION_MS)
        }
        if (isSurfaceAttached()) {
            scheduleRender(surfaceGeneration.get())
        }
    }

    /** Immediately hides the interactive Media Player HUD overlay and schedules a redraw if attached. */
    fun hideMediaControls() {
        if (released.get()) {
            return
        }
        val wasVisible =
            synchronized(stateLock) {
                mediaHudVersion += 1L
                val current = safeMediaControlsOverlay()
                mediaControlsOverlay = MediaControlsOverlayState()
                current.visible
            }
        safeGlHandler()?.removeCallbacksAndMessages(MEDIA_HUD_EXPIRE_TOKEN)
        if (wasVisible && isSurfaceAttached()) {
            scheduleRender(surfaceGeneration.get())
        }
    }

    /** Returns `true` when the interactive Media Player HUD overlay is currently visible. */
    fun isMediaControlsVisible(nowNs: Long = System.nanoTime()): Boolean = synchronized(stateLock) {
        val current = safeMediaControlsOverlay()
        current.visible && (current.expiresAtNs == 0L || nowNs < current.expiresAtNs)
    }

    /** Hit-tests `([carX], [carY])` against the active Media Player HUD controls inside `drawnRect`. */
    fun hitTestMediaControls(carX: Float, carY: Float, nowNs: Long = System.nanoTime()): MediaHudHitResult? =
        synchronized(stateLock) {
            val current = safeMediaControlsOverlay()
            val active = current.visible && (current.expiresAtNs == 0L || nowNs < current.expiresAtNs)
            if (!active) {
                null
            } else {
                MediaHudGeometry.hitTest(_snapshot.value.drawnRect, current, carX, carY)
            }
        }

    /** Updates active capture dimensions reported to live [telemetry]. */
    override fun updateCaptureDimensions(width: Int, height: Int) {
        if (released.get() || width < 0 || height < 0) {
            return
        }
        synchronized(stateLock) {
            publishTelemetryUpdateLocked(safeTelemetryTracker()?.updateCaptureDimensions(width, height))
        }
    }

    private fun isSurfaceAttached(): Boolean = synchronized(surfaceLock) { attachedSurface != null }

    /** Detaches the current car surface and synchronously releases its EGLSurface on KeelGLThread. */
    fun detachSurface() {
        val generation =
            synchronized(surfaceLock) {
                attachedSurface = null
                surfaceGeneration.incrementAndGet()
            }
        synchronized(stateLock) {
            resetHostAreaTrackingLocked()
            if (surfaceWidth > 0 && surfaceHeight > 0) {
                visibleRect = ViewportRect(0f, 0f, surfaceWidth.toFloat(), surfaceHeight.toFloat())
                publishSnapshotLocked()
            }
            publishTelemetryUpdateLocked(safeTelemetryTracker()?.resetTiming())
        }
        if (!released.get() && safeGlThreadAlive()) {
            runOnGlSync {
                if (surfaceGeneration.get() == generation) {
                    lastPrivacyCurtainKey = null
                    eglContext.destroyWindowSurface()
                    drainOffscreenIfPending(synchronized(stateLock) { currentRenderQuality })
                }
            }
        }
    }

    /** Permanently stops KeelGLThread and releases SurfaceTexture, OES program, and EGL resources. */
    fun release() {
        if (!released.compareAndSet(false, true)) {
            return
        }
        synchronized(surfaceLock) {
            attachedSurface = null
            surfaceGeneration.incrementAndGet()
        }
        val thread: HandlerThread?
        val handler: Handler?
        synchronized(glThreadInitLock()) {
            thread = glThread
            handler = safeGlHandler()
        }
        handler?.removeCallbacksAndMessages(null)
        safeRenderScheduled()?.set(false)
        safePendingFrames()?.set(0)
        if (thread != null && thread.isAlive) {
            runOnGlSync {
                releaseInputSurfaceOnGlThread()
                glProgram.release()
                eglContext.release()
            }
            thread.quitSafely()
        }
    }

    override fun prepareInputSurface(width: Int, height: Int): Surface? {
        if (released.get() || width <= 0 || height <= 0) {
            return null
        }
        synchronized(stateLock) {
            sourceWidth = width
            sourceHeight = height
            publishTelemetryUpdateLocked(safeTelemetryTracker()?.updateCaptureDimensions(width, height))
            publishSnapshotLocked()
        }
        val handler = ensureGlThreadStarted()
        return if (handler == null) {
            null
        } else {
            runOnGlSync { createInputSurfaceOnGlThread(width, height, handler) }
        }
    }

    private fun createInputSurfaceOnGlThread(width: Int, height: Int, handler: Handler): Surface {
        releaseInputSurfaceOnGlThread()
        val hasCurrentGl = eglContext.makeCurrentOffscreen()
        val quality = synchronized(stateLock) { currentRenderQuality }
        val texId = if (hasCurrentGl) glProgram.ensureInitialized(quality) else 0
        val texture =
            if (texId != 0) {
                surfaceTextureAttachedToGl = true
                SurfaceTexture(texId)
            } else {
                surfaceTextureAttachedToGl = false
                SurfaceTexture(false)
            }
        texture.setDefaultBufferSize(width, height)
        texture.setOnFrameAvailableListener(
            {
                pendingFrames.incrementAndGet()
                scheduleRender(surfaceGeneration.get())
            },
            handler
        )
        return Surface(texture).also { createdSurface ->
            surfaceTexture = texture
            inputSurface = createdSurface
        }
    }

    override fun updateSourceSize(width: Int, height: Int) {
        updateSourceGeometry(width = width, height = height, resizeSurfaceTexture = true)
    }

    override fun updateSourceAspect(width: Int, height: Int) {
        updateSourceGeometry(width = width, height = height, resizeSurfaceTexture = false)
    }

    override fun clearInputSurface() {
        if (!released.get() && safeGlThreadAlive()) {
            runOnGlSync { releaseInputSurfaceOnGlThread() }
        }
    }

    private fun updateSourceGeometry(width: Int, height: Int, resizeSurfaceTexture: Boolean) {
        if (released.get() || width <= 0 || height <= 0) {
            return
        }
        synchronized(stateLock) {
            sourceWidth = width
            sourceHeight = height
            publishTelemetryUpdateLocked(safeTelemetryTracker()?.updateCaptureDimensions(width, height))
            publishSnapshotLocked()
        }
        val handler = safeGlHandler()
        if (!released.get() && handler != null && safeGlThreadAlive()) {
            val generation = surfaceGeneration.get()
            handler.post {
                if (resizeSurfaceTexture) {
                    surfaceTexture?.setDefaultBufferSize(width, height)
                }
                scheduleRender(generation)
            }
        }
    }

    override fun targetOutputDimensions(): Pair<Int, Int>? {
        val rect = synchronized(stateLock) { visibleRect }
        val width = rect.width().roundToInt()
        val height = rect.height().roundToInt()
        return if (width > 0 && height > 0) width to height else null
    }

    override fun currentRenderQuality(): MirrorRenderQuality = synchronized(stateLock) { currentRenderQuality }

    override fun isThermalEcoEnabled(): Boolean = synchronized(stateLock) { safeVisualConfig().thermalEcoEnabled }

    private fun releaseInputSurfaceOnGlThread() {
        safeGlHandler()?.removeCallbacksAndMessages(RENDER_MESSAGE_TOKEN)
        renderScheduled.set(false)
        pendingFrames.set(0)
        lastFrameRenderNs = 0L
        lastPrivacyCurtainKey = null
        hasFrame = false
        surfaceTextureAttachedToGl = false
        surfaceTexture?.setOnFrameAvailableListener(null)
        inputSurface?.release()
        inputSurface = null
        surfaceTexture?.release()
        surfaceTexture = null
        synchronized(stateLock) {
            publishTelemetryUpdateLocked(safeTelemetryTracker()?.clearCapture())
        }
        clearAttachedOutputOnGlThread()
    }

    private fun clearAttachedOutputOnGlThread() {
        val surface = synchronized(surfaceLock) { attachedSurface }
        if (released.get() || surface?.isValid != true) {
            return
        }
        if (!eglContext.canSwap() || !eglContext.makeCurrent()) {
            return
        }
        val currentSnapshot = synchronized(stateLock) { _snapshot.value }
        if (currentSnapshot.carSurfaceWidth > 0 && currentSnapshot.carSurfaceHeight > 0) {
            GLES20.glViewport(0, 0, currentSnapshot.carSurfaceWidth, currentSnapshot.carSurfaceHeight)
        }
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glClearColor(VOID_CLEAR_RED, VOID_CLEAR_GREEN, VOID_CLEAR_BLUE, VOID_CLEAR_ALPHA)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        eglContext.swapBuffers()
    }

    private fun scheduleRender(generation: Long, delayMs: Long = 0L) {
        val handler = safeGlHandler()
        if (released.get() || handler == null || !safeGlThreadAlive()) {
            return
        }
        if (renderScheduled.compareAndSet(false, true)) {
            val message =
                Message.obtain(handler) {
                    renderScheduled.set(false)
                    consumeAndDrawFrame(generation)
                }.apply {
                    obj = RENDER_MESSAGE_TOKEN
                }
            val posted =
                if (delayMs > 0L) {
                    handler.sendMessageDelayed(message, delayMs)
                } else {
                    handler.sendMessage(message)
                }
            if (!posted) {
                message.recycle()
                renderScheduled.set(false)
            }
        }
    }

    private fun consumeAndDrawFrame(expectedGeneration: Long) {
        val surface = activeSurfaceForGeneration(expectedGeneration)
        val config =
            synchronized(stateLock) {
                RenderConfig(
                    snapshot = _snapshot.value,
                    quality = currentRenderQuality,
                    cursor = cursorOverlay,
                    osd = safeOsdOverlay(),
                    visualConfig = safeVisualConfig(),
                    tapRipple = safeTapRipple(),
                    menuPill = safeMenuPillOverlay(),
                    subtitle = safeSubtitleOverlay(),
                    mediaControls = safeMediaControlsOverlay(),
                    mediaPlaybackPacingActive = mediaPlaybackPacingActive,
                    browserEcoPacingActive = browserEcoPacingActive
                )
            }
        val hasViewport = config.snapshot.carSurfaceWidth > 0 && config.snapshot.carSurfaceHeight > 0
        if (surface == null || !hasViewport || !eglContext.canSwap()) {
            drainOffscreenIfPending(config.quality)
            return
        }
        val privacyActive = config.visualConfig.privacyCurtainActive
        if (privacyActive) {
            renderPrivacyCurtainIfChanged(expectedGeneration, surface, config)
            return
        }
        lastPrivacyCurtainKey = null
        val effectiveQuality = config.visualConfig.effectiveRenderQuality(config.quality)
        val minIntervalNs =
            resolveEffectiveMinFrameIntervalNs(
                config = config.visualConfig,
                mediaPlaybackPacingActive = config.mediaPlaybackPacingActive,
                browserEcoPacingActive = config.browserEcoPacingActive
            )
        val remainingMs =
            computePacingDelayMs(
                hasFrame = hasFrame,
                lastFrameRenderNs = lastFrameRenderNs,
                nowNs = System.nanoTime(),
                minFrameIntervalNs = minIntervalNs
            )
        if (remainingMs != null) {
            scheduleRender(expectedGeneration, remainingMs)
        } else if (eglContext.makeCurrent()) {
            val textureReady = drainPendingFrames(glProgram.ensureInitialized(effectiveQuality))
            val canDraw = textureReady && hasFrame
            if (canDraw && isGenerationCurrent(expectedGeneration) && surface.isValid) {
                drawPacedFrame(expectedGeneration, config)
            }
        }
    }

    private fun renderPrivacyCurtainIfChanged(expectedGeneration: Long, surface: Surface, config: RenderConfig) {
        if (!eglContext.makeCurrent()) {
            return
        }
        drainPendingFrames(glProgram.ensureInitialized(MirrorRenderQuality.BALANCED))
        if (isGenerationCurrent(expectedGeneration) && surface.isValid) {
            val nowNs = System.nanoTime()
            val activeOsd = resolveActiveOsd(config.osd, nowNs)
            val curtainKey =
                PrivacyCurtainRenderKey(
                    surfaceGeneration = expectedGeneration,
                    snapshot = config.snapshot,
                    osd = activeOsd,
                    menuPill = config.menuPill
                )
            if (!shouldSkipPrivacyCurtainRedraw(lastPrivacyCurtainKey, curtainKey)) {
                val swapped =
                    drawPacedFrame(expectedGeneration, config, precomputedNowNs = nowNs, precomputedOsd = activeOsd)
                if (swapped) {
                    lastPrivacyCurtainKey = curtainKey
                }
            }
        }
    }

    private fun drainOffscreenIfPending(quality: MirrorRenderQuality) {
        if (released.get() || pendingFrames.get() <= 0 || surfaceTexture == null) {
            return
        }
        if (eglContext.makeCurrentOffscreen()) {
            drainPendingFrames(glProgram.ensureInitialized(quality))
        }
    }

    private fun drawPacedFrame(
        expectedGeneration: Long,
        config: RenderConfig,
        precomputedNowNs: Long? = null,
        precomputedOsd: OsdOverlayState? = null
    ): Boolean {
        val nowNs = precomputedNowNs ?: System.nanoTime()
        val activeOsd = precomputedOsd ?: resolveActiveOsd(config.osd, nowNs)
        val activeMediaControls = resolveActiveMediaControls(config.mediaControls, nowNs)
        val rippleProgress = resolveActiveRippleProgress(config.tapRipple, nowNs)
        val effectiveQuality = config.visualConfig.effectiveRenderQuality(config.quality)
        val effectiveVisualConfig =
            if (config.visualConfig.ambientPillarboxEnabled != config.visualConfig.effectiveAmbientPillarboxEnabled()) {
                config.visualConfig.copy(ambientPillarboxEnabled = false)
            } else {
                config.visualConfig
            }
        glProgram.drawFrame(
            snapshot = config.snapshot,
            texMatrix = stMatrix,
            quality = effectiveQuality,
            cursorOverlay = config.cursor,
            osdOverlay = activeOsd,
            visualConfig = effectiveVisualConfig,
            tapRipple = config.tapRipple,
            rippleProgress = rippleProgress,
            menuPillOverlay = config.menuPill,
            subtitleOverlay = config.subtitle,
            mediaControlsOverlay = activeMediaControls
        )
        val swapped = eglContext.swapBuffers()
        lastFrameRenderNs = nowNs
        recordFrameTelemetryOnGlThread(swapped, nowNs)
        if (!config.visualConfig.privacyCurtainActive) {
            if (pendingFrames.get() > 0) {
                scheduleRender(expectedGeneration)
            } else if (rippleProgress != null) {
                scheduleRender(expectedGeneration, RIPPLE_FRAME_DELAY_MS)
            }
        }
        return swapped
    }

    private fun resolveActiveRippleProgress(ripple: TapRippleState, nowNs: Long): Float? {
        if (!ripple.active) {
            return null
        }
        val progress = ripple.progress(nowNs)
        if (progress == null) {
            synchronized(stateLock) {
                val current = safeTapRipple()
                if (current.active && current.startedAtNs == ripple.startedAtNs) {
                    tapRipple = TapRippleState()
                }
            }
        }
        return progress
    }

    private fun resolveActiveOsd(osd: OsdOverlayState, nowNs: Long): OsdOverlayState {
        if (!osd.visible || nowNs < osd.expiresAtNs) {
            return osd
        }
        synchronized(stateLock) {
            val current = safeOsdOverlay()
            if (current.visible && current.version == osd.version) {
                osdOverlay = OsdOverlayState()
            }
        }
        return OsdOverlayState()
    }

    private fun resolveActiveMediaControls(
        controls: MediaControlsOverlayState,
        nowNs: Long
    ): MediaControlsOverlayState {
        if (!controls.visible || controls.expiresAtNs == 0L || nowNs < controls.expiresAtNs) {
            return controls
        }
        synchronized(stateLock) {
            val current = safeMediaControlsOverlay()
            if (current.visible && current.version == controls.version) {
                mediaControlsOverlay = MediaControlsOverlayState()
            }
        }
        return MediaControlsOverlayState()
    }

    private fun recordFrameTelemetryOnGlThread(swapped: Boolean, nowNs: Long) {
        synchronized(stateLock) {
            val tracker = safeTelemetryTracker() ?: return
            if (swapped) {
                publishTelemetryUpdateLocked(tracker.onFrameRendered(nowNs))
            } else {
                tracker.onFramesDropped(1L)
            }
        }
    }

    private fun activeSurfaceForGeneration(expectedGeneration: Long): Surface? {
        if (!isGenerationCurrent(expectedGeneration)) {
            return null
        }
        val surface = synchronized(surfaceLock) { attachedSurface }
        return surface?.takeIf { it.isValid }
    }

    private fun isGenerationCurrent(expectedGeneration: Long): Boolean =
        !released.get() && surfaceGeneration.get() == expectedGeneration

    private fun drainPendingFrames(texId: Int): Boolean {
        val texture = surfaceTexture
        var ready = texId != 0 && texture != null
        if (ready && !surfaceTextureAttachedToGl) {
            ready =
                runCatching {
                    texture!!.attachToGLContext(texId)
                    surfaceTextureAttachedToGl = true
                }.onFailure { error -> Log.w(TAG, "attachToGLContext failed", error) }.isSuccess
        }
        val queuedFrames = if (ready) pendingFrames.getAndSet(0) else 0
        if (ready && queuedFrames > 0) {
            ready =
                runCatching {
                    repeat(queuedFrames) {
                        texture!!.updateTexImage()
                    }
                    texture!!.getTransformMatrix(stMatrix)
                    hasFrame = true
                }.onFailure { error -> Log.w(TAG, "updateTexImage failed", error) }.isSuccess
            recordQueuedFrameDrops(queuedFrames, succeeded = ready)
        }
        return ready
    }

    private fun recordQueuedFrameDrops(queuedFrames: Int, succeeded: Boolean) {
        val dropped = if (succeeded) (queuedFrames - 1).toLong() else queuedFrames.toLong()
        if (dropped > 0L) {
            synchronized(stateLock) {
                safeTelemetryTracker()?.onFramesDropped(dropped)
            }
        }
    }

    private fun publishSnapshotLocked(renderAfter: Boolean = false) {
        val visual = safeVisualConfig()
        _snapshot.value =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = surfaceWidth,
                surfaceHeight = surfaceHeight,
                visibleRect = visibleRect,
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                scaleMode = currentScaleMode,
                rotation = visual.rotation,
                cropInsets = visual.effectiveCropInsets(),
                overscan = visual.overscan
            )
        val outWidth = visibleRect.width().roundToInt().coerceAtLeast(0)
        val outHeight = visibleRect.height().roundToInt().coerceAtLeast(0)
        publishTelemetryUpdateLocked(safeTelemetryTracker()?.updateOutputDimensions(outWidth, outHeight))
        if (renderAfter) {
            scheduleRender(surfaceGeneration.get())
        }
    }

    private fun scheduleOsdExpiryOnHandler(version: Long, durationMs: Long) {
        val handler = safeGlHandler() ?: return
        if (!safeGlThreadAlive()) {
            return
        }
        handler.removeCallbacksAndMessages(OSD_EXPIRE_TOKEN)
        val message =
            Message.obtain(handler) {
                val cleared =
                    synchronized(stateLock) {
                        val current = safeOsdOverlay()
                        if (current.visible && current.version == version) {
                            osdOverlay = OsdOverlayState()
                            true
                        } else {
                            false
                        }
                    }
                if (cleared && isSurfaceAttached()) {
                    scheduleRender(surfaceGeneration.get())
                }
            }.apply {
                obj = OSD_EXPIRE_TOKEN
            }
        if (!handler.sendMessageDelayed(message, durationMs)) {
            message.recycle()
        }
    }

    private fun scheduleMediaHudExpiryOnHandler(version: Long, durationMs: Long) {
        val handler = safeGlHandler() ?: return
        if (!safeGlThreadAlive()) {
            return
        }
        handler.removeCallbacksAndMessages(MEDIA_HUD_EXPIRE_TOKEN)
        val message =
            Message.obtain(handler) {
                val cleared =
                    synchronized(stateLock) {
                        val current = safeMediaControlsOverlay()
                        if (current.visible && current.version == version && current.expiresAtNs > 0L) {
                            mediaControlsOverlay = MediaControlsOverlayState()
                            true
                        } else {
                            false
                        }
                    }
                if (cleared && isSurfaceAttached()) {
                    scheduleRender(surfaceGeneration.get())
                }
            }.apply {
                obj = MEDIA_HUD_EXPIRE_TOKEN
            }
        if (!handler.sendMessageDelayed(message, durationMs)) {
            message.recycle()
        }
    }

    private fun publishTelemetryUpdateLocked(updated: MirrorTelemetry?) {
        if (updated != null) {
            safeTelemetryFlow()?.value = updated
        }
    }

    @Suppress("SENSELESS_COMPARISON")
    private fun safeTelemetryFlow(): MutableStateFlow<MirrorTelemetry>? = if (_telemetry != null) _telemetry else null

    @Suppress("SENSELESS_COMPARISON")
    private fun safeTelemetryTracker(): MirrorTelemetryTracker? =
        if (telemetryTracker != null) telemetryTracker else null

    private fun safeGlHandler(): Handler? = glHandler

    private fun safeGlThreadAlive(): Boolean = glThread?.isAlive == true

    @Suppress("SENSELESS_COMPARISON")
    private fun safeRenderScheduled(): AtomicBoolean? = if (renderScheduled != null) renderScheduled else null

    @Suppress("SENSELESS_COMPARISON")
    private fun safePendingFrames(): AtomicInteger? = if (pendingFrames != null) pendingFrames else null

    @Suppress("SENSELESS_COMPARISON")
    private fun glThreadInitLock(): Any = if (glThreadLock != null) glThreadLock else this

    @Suppress("SENSELESS_COMPARISON")
    private fun ensureGlThreadStarted(): Handler? {
        if (released.get() || eglContext == null) {
            return null
        }
        val existingHandler = safeGlHandler()
        return if (existingHandler != null && safeGlThreadAlive()) {
            existingHandler
        } else {
            synchronized(glThreadInitLock()) {
                if (!released.get() && glThread == null) {
                    val thread = HandlerThread(GL_THREAD_NAME, Process.THREAD_PRIORITY_DISPLAY).apply { start() }
                    glThread = thread
                    glHandler = Handler(thread.looper)
                }
                if (released.get()) null else safeGlHandler()
            }
        }
    }

    @Suppress("SENSELESS_COMPARISON")
    private fun safeOsdOverlay(): OsdOverlayState = if (osdOverlay != null) osdOverlay else OsdOverlayState()

    @Suppress("SENSELESS_COMPARISON")
    private fun safeSubtitleOverlay(): SubtitleOverlayState =
        if (subtitleOverlay != null) subtitleOverlay else SubtitleOverlayState()

    @Suppress("SENSELESS_COMPARISON")
    private fun safeMediaControlsOverlay(): MediaControlsOverlayState =
        if (mediaControlsOverlay != null) mediaControlsOverlay else MediaControlsOverlayState()

    @Suppress("SENSELESS_COMPARISON")
    private fun safeVisualConfig(): MirrorVisualConfig =
        if (currentVisualConfig != null) currentVisualConfig else MirrorVisualConfig()

    @Suppress("SENSELESS_COMPARISON")
    private fun safeVisualConfigFlow(): MutableStateFlow<MirrorVisualConfig>? =
        if (_visualConfig != null) _visualConfig else null

    private fun applyHostAreaChangeLocked(): Boolean {
        val effective = resolveEffectiveViewportLocked()
        val viewportChanged = effective != visibleRect
        if (viewportChanged) {
            visibleRect = effective
            hasExplicitVisibleArea =
                safeVisualConfig().viewportMode == MirrorViewportMode.SAFE_AREA &&
                (hostStableRect != null || observedShrunkHostVisibleRect != null || hostVisibleRect != null)
            publishSnapshotLocked(renderAfter = false)
        }
        val pillChanged = syncMenuPillLocked()
        return viewportChanged || pillChanged
    }

    private fun resolveEffectiveViewportLocked(): ViewportRect {
        val fullSurface = ViewportRect(0f, 0f, surfaceWidth.toFloat(), surfaceHeight.toFloat())
        val raw =
            when (safeVisualConfig().viewportMode) {
                MirrorViewportMode.FULL_SCREEN -> {
                    val resolved =
                        MenuPillGeometry.resolveFullScreenPanelRect(
                            surfaceWidth = surfaceWidth,
                            surfaceHeight = surfaceHeight,
                            hostVisibleRect = hostVisibleRect,
                            hostStableRect = hostStableRect,
                            cachedSplitPanelRect = observedSplitPanelRect
                        )
                    observedSplitPanelRect = if (resolved == fullSurface) null else resolved
                    resolved
                }
                MirrorViewportMode.SAFE_AREA ->
                    hostStableRect ?: observedShrunkHostVisibleRect ?: hostVisibleRect ?: fullSurface
            }
        return TransformCalculator.clampVisibleRect(raw, surfaceWidth, surfaceHeight) ?: fullSurface
    }

    private fun syncMenuPillLocked(nowNs: Long = System.nanoTime()): Boolean {
        val referenceInset = hostStableRect ?: observedShrunkHostVisibleRect
        val nextHidden =
            MenuPillGeometry.areHostBarsHidden(
                surfaceWidth = surfaceWidth,
                surfaceHeight = surfaceHeight,
                hostVisibleRect = hostVisibleRect,
                referenceInsetRect = referenceInset
            )
        val previousPill = safeMenuPillOverlay()
        if (hostBarsHidden && !nextHidden && previousPill.visible) {
            lastBarsHiddenAtNs = nowNs
            lastMenuPillHitRect = previousPill.hitRect
        }
        hostBarsHidden = nextHidden
        val nextPill =
            MenuPillGeometry.computeState(
                MenuPillLayoutInput(
                    surfaceWidth = surfaceWidth,
                    surfaceHeight = surfaceHeight,
                    viewportMode = safeVisualConfig().viewportMode,
                    barsHidden = nextHidden,
                    stableRect = referenceInset,
                    panelRect = visibleRect
                )
            )
        menuPillOverlay = nextPill
        return nextPill != previousPill
    }

    private fun resetHostAreaTrackingLocked() {
        hasExplicitVisibleArea = false
        hostVisibleRect = null
        hostStableRect = null
        observedShrunkHostVisibleRect = null
        observedSplitPanelRect = null
        hostBarsHidden = false
        lastBarsHiddenAtNs = 0L
        lastMenuPillHitRect = null
        menuPillOverlay = MenuPillOverlayState()
    }

    @Suppress("SENSELESS_COMPARISON")
    private fun safeTapRipple(): TapRippleState = if (tapRipple != null) tapRipple else TapRippleState()

    @Suppress("SENSELESS_COMPARISON")
    private fun safeMenuPillOverlay(): MenuPillOverlayState =
        if (menuPillOverlay != null) menuPillOverlay else MenuPillOverlayState()

    private fun <T> runOnGlSync(block: () -> T): T? {
        var result: T? = null
        val thread = glThread
        val handler = safeGlHandler()
        if (thread != null && Thread.currentThread() === thread) {
            result = block()
        } else if (handler != null && thread?.isAlive == true) {
            val latch = CountDownLatch(1)
            val posted =
                handler.post {
                    try {
                        result = block()
                    } finally {
                        latch.countDown()
                    }
                }
            if (!posted || !latch.await(SYNC_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                result = null
            }
        }
        return result
    }

    private data class RenderConfig(
        val snapshot: TransformSnapshot,
        val quality: MirrorRenderQuality,
        val cursor: CursorOverlayState,
        val osd: OsdOverlayState,
        val visualConfig: MirrorVisualConfig,
        val tapRipple: TapRippleState,
        val menuPill: MenuPillOverlayState,
        val subtitle: SubtitleOverlayState = SubtitleOverlayState(),
        val mediaControls: MediaControlsOverlayState = MediaControlsOverlayState(),
        val mediaPlaybackPacingActive: Boolean = false,
        val browserEcoPacingActive: Boolean = false
    )

    internal data class PrivacyCurtainRenderKey(
        val surfaceGeneration: Long,
        val snapshot: TransformSnapshot,
        val osd: OsdOverlayState,
        val menuPill: MenuPillOverlayState
    )

    internal companion object {
        private const val TAG = "GlMirrorRenderer"
        private const val GL_THREAD_NAME = "KeelGLThread"
        private const val DEFAULT_SOURCE_WIDTH = 1080
        private const val DEFAULT_SOURCE_HEIGHT = 2400
        private const val DEFAULT_OSD_DURATION_MS = 1800L
        internal const val DEFAULT_MEDIA_HUD_DURATION_MS = 4500L
        private const val RIPPLE_FRAME_DELAY_MS = 16L
        private const val MATRIX_SIZE = 16
        private const val SYNC_TIMEOUT_MS = 1000L
        internal const val MIN_FRAME_INTERVAL_NS = 16_666_666L
        internal const val IDLE_FRAME_INTERVAL_NS = 66_666_666L
        internal const val MENU_PILL_WAKE_GRACE_NS = 450_000_000L
        private const val NANOS_PER_MS = 1_000_000L
        private val RENDER_MESSAGE_TOKEN = Any()
        private val OSD_EXPIRE_TOKEN = Any()
        private val MEDIA_HUD_EXPIRE_TOKEN = Any()
        private const val VOID_CLEAR_RED = 0.027f
        private const val VOID_CLEAR_GREEN = 0.031f
        private const val VOID_CLEAR_BLUE = 0.039f
        private const val VOID_CLEAR_ALPHA = 1f

        internal fun shouldSkipPrivacyCurtainRedraw(
            lastKey: PrivacyCurtainRenderKey?,
            nextKey: PrivacyCurtainRenderKey
        ): Boolean = lastKey != null && lastKey == nextKey

        internal fun resolveEffectiveMinFrameIntervalNs(
            config: MirrorVisualConfig,
            mediaPlaybackPacingActive: Boolean,
            browserEcoPacingActive: Boolean = false
        ): Long = when {
            mediaPlaybackPacingActive && config.effectiveThermalLevel() == MirrorThermalLevel.NONE ->
                MIN_FRAME_INTERVAL_NS
            config.idleCapturePacing && !mediaPlaybackPacingActive ->
                maxOf(config.effectiveFpsCap().frameIntervalNs, IDLE_FRAME_INTERVAL_NS)
            browserEcoPacingActive ->
                maxOf(config.effectiveFpsCap().frameIntervalNs, MirrorFpsCap.FPS_30.frameIntervalNs)
            else -> config.effectiveFpsCap().frameIntervalNs
        }

        internal fun computePacingDelayMs(
            hasFrame: Boolean,
            lastFrameRenderNs: Long,
            nowNs: Long,
            minFrameIntervalNs: Long = MIN_FRAME_INTERVAL_NS
        ): Long? {
            val elapsedNs = if (hasFrame && lastFrameRenderNs != 0L) nowNs - lastFrameRenderNs else -1L
            return if (elapsedNs in 0 until minFrameIntervalNs) {
                ((minFrameIntervalNs - elapsedNs + NANOS_PER_MS - 1L) / NANOS_PER_MS).coerceAtLeast(1L)
            } else {
                null
            }
        }
    }
}
