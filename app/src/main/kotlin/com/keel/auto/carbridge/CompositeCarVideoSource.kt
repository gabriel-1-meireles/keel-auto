package com.keel.auto.carbridge

import android.os.SystemClock
import android.view.Surface
import com.keel.auto.core.carbridge.CarCursorController
import com.keel.auto.core.carbridge.CarRenderQuality
import com.keel.auto.core.carbridge.CarScaleMode
import com.keel.auto.core.carbridge.CarVideoSource
import com.keel.auto.core.carbridge.CarVideoSourceMode
import com.keel.auto.core.carbridge.CarVideoSourceSwitcher
import com.keel.auto.core.carbridge.CarViewportMode
import com.keel.auto.core.carbridge.VideoSourceState
import com.keel.auto.core.input.CoordinateTransformer
import com.keel.auto.core.input.InputGesture
import com.keel.auto.core.input.InputRuntime
import com.keel.auto.core.input.PhonePoint
import com.keel.auto.core.input.ScrollAccumulator
import com.keel.auto.core.input.VirtualCursorController
import com.keel.auto.core.mirroring.GlMirrorRenderer
import com.keel.auto.core.mirroring.MediaControlsOverlayState
import com.keel.auto.core.mirroring.MirrorInputSurfaceSink
import com.keel.auto.core.mirroring.MirrorRenderQuality
import com.keel.auto.core.mirroring.MirrorViewportMode
import com.keel.auto.core.mirroring.MirroringRuntime
import com.keel.auto.core.mirroring.MirroringSessionState
import com.keel.auto.core.mirroring.ScaleMode
import com.keel.auto.core.mirroring.TransformSnapshot
import com.keel.auto.feature.browser.BrowserViewport
import com.keel.auto.feature.browser.OffscreenBrowserController
import com.keel.auto.feature.mediaplayer.MediaPlayerController
import com.keel.auto.feature.mediaplayer.MediaPlayerUiState
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Multi-source [CarVideoSource], [CarVideoSourceSwitcher], and [CarCursorController]
 * coordinating phone screen mirroring ([GlMirrorRenderer]), [MediaPlayerController],
 * [OffscreenBrowserController], [VirtualCursorController], [ScrollAccumulator],
 * Phase 8 fling/pinch gestures, tap ripples, one-shot long-press, and auto-pause on surface detach.
 */
@Suppress("LongParameterList", "TooManyFunctions")
class CompositeCarVideoSource(
    private val renderer: GlMirrorRenderer,
    mirrorSessionState: StateFlow<VideoSourceState>,
    mediaPlayerControllerProvider: () -> MediaPlayerController,
    browserControllerProvider: () -> OffscreenBrowserController,
    private val cursorController: VirtualCursorController = VirtualCursorController(),
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    private val scrollAccumulator: ScrollAccumulator =
        ScrollAccumulator(windowMs = ScrollAccumulator.FAST_WINDOW_MS),
    private val uptimeMsProvider: () -> Long = { SystemClock.uptimeMillis() },
    private val displaySizeProvider: () -> Pair<Int, Int>? = { InputRuntime.currentDisplaySize() },
    private val tapDispatcher: (Float, Float) -> Boolean = InputRuntime::dispatchTap,
    private val longPressDispatcher: (Float, Float, Long) -> Boolean = { x, y, durationMs ->
        InputRuntime.dispatchLongPress(x, y, durationMs)
    },
    private val swipeDispatcher: (Float, Float, Float, Float, Long) -> Boolean = InputRuntime::dispatchSwipe,
    private val mirrorSinkRegistrar: (MirrorInputSurfaceSink?) -> Unit = MirroringRuntime::registerInputSink,
    private val mirrorPauseHandler: () -> Unit = { MirroringRuntime.setCapturePaused(true) },
    private val mirrorResumeHandler: () -> Unit = { MirroringRuntime.setCapturePaused(false) },
    private val pinchZoomDispatcher: (Float, Float, Boolean, Long) -> Boolean = InputRuntime::dispatchPinchZoom,
    private val sessionActiveProvider: () -> Boolean = {
        MirroringRuntime.sessionState.value is MirroringSessionState.Active
    }
) : CarVideoSource,
    CarVideoSourceSwitcher,
    CarCursorController {
    @Suppress("LongParameterList")
    constructor(
        renderer: GlMirrorRenderer,
        mirrorSessionState: StateFlow<VideoSourceState>,
        mediaPlayerController: MediaPlayerController,
        browserController: OffscreenBrowserController,
        cursorController: VirtualCursorController = VirtualCursorController(),
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        scrollAccumulator: ScrollAccumulator =
            ScrollAccumulator(windowMs = ScrollAccumulator.FAST_WINDOW_MS),
        uptimeMsProvider: () -> Long = { SystemClock.uptimeMillis() },
        displaySizeProvider: () -> Pair<Int, Int>? = { InputRuntime.currentDisplaySize() },
        tapDispatcher: (Float, Float) -> Boolean = InputRuntime::dispatchTap,
        longPressDispatcher: (Float, Float, Long) -> Boolean = { x, y, durationMs ->
            InputRuntime.dispatchLongPress(x, y, durationMs)
        },
        swipeDispatcher: (Float, Float, Float, Float, Long) -> Boolean = InputRuntime::dispatchSwipe,
        mirrorSinkRegistrar: (MirrorInputSurfaceSink?) -> Unit = MirroringRuntime::registerInputSink,
        mirrorPauseHandler: () -> Unit = { MirroringRuntime.setCapturePaused(true) },
        mirrorResumeHandler: () -> Unit = { MirroringRuntime.setCapturePaused(false) }
    ) : this(
        renderer = renderer,
        mirrorSessionState = mirrorSessionState,
        mediaPlayerControllerProvider = { mediaPlayerController },
        browserControllerProvider = { browserController },
        cursorController = cursorController,
        scope = scope,
        scrollAccumulator = scrollAccumulator,
        uptimeMsProvider = uptimeMsProvider,
        displaySizeProvider = displaySizeProvider,
        tapDispatcher = tapDispatcher,
        longPressDispatcher = longPressDispatcher,
        swipeDispatcher = swipeDispatcher,
        mirrorSinkRegistrar = mirrorSinkRegistrar,
        mirrorPauseHandler = mirrorPauseHandler,
        mirrorResumeHandler = mirrorResumeHandler
    )

    private val mediaPlayerController: MediaPlayerController by lazy(mediaPlayerControllerProvider)
    private val browserController: OffscreenBrowserController by lazy(browserControllerProvider)
    private val modeLock = Any()
    private val surfaceDetachedPaused = AtomicBoolean(false)

    @Volatile
    private var lastTapAnchor: PhonePoint? = null

    @Volatile
    private var lastTapAnchorMs: Long = 0L

    private val browserAnchorTracker = BrowserTouchAnchorTracker()

    @Volatile
    private var lastPinchDispatchMs: Long = 0L

    @Volatile
    private var menuWakeHandler: (() -> Unit)? = null

    private val _nextTapLongPressArmed = MutableStateFlow(false)
    val nextTapLongPressArmed: StateFlow<Boolean> = _nextTapLongPressArmed.asStateFlow()

    private val _activeMode = MutableStateFlow(CarVideoSourceMode.SCREEN_MIRROR)
    override val activeMode: StateFlow<CarVideoSourceMode> = _activeMode.asStateFlow()

    override val id: String = VIDEO_SOURCE_ID

    override val state: StateFlow<VideoSourceState> =
        combine(_activeMode, mirrorSessionState) { mode, mirrorState ->
            if (mode == CarVideoSourceMode.SCREEN_MIRROR) {
                mirrorState
            } else {
                VideoSourceState.Active
            }
        }.stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = mirrorSessionState.value
        )

    override val scaleMode: StateFlow<CarScaleMode> =
        renderer.scaleMode
            .map { it.toCarScaleMode() }
            .stateIn(
                scope = scope,
                started = SharingStarted.Eagerly,
                initialValue = renderer.scaleMode.value.toCarScaleMode()
            )

    override val cursorModeEnabled: StateFlow<Boolean> =
        cursorController.state
            .map { it.enabled }
            .stateIn(
                scope = scope,
                started = SharingStarted.Eagerly,
                initialValue = cursorController.state.value.enabled
            )

    override fun attachOutputSurface(surface: Surface, width: Int, height: Int) {
        renderer.attachSurface(surface, width, height)
        if (surfaceDetachedPaused.compareAndSet(true, false)) {
            resumeActiveModeAfterSurfaceAttach()
        }
        syncBrowserViewportIfActive()
        syncMediaViewportIfActive()
    }

    override fun updateVisibleArea(left: Int, top: Int, right: Int, bottom: Int) {
        val previousRect = renderer.snapshot.value.visibleRect
        renderer.updateVisibleArea(left, top, right, bottom)
        if (renderer.snapshot.value.visibleRect != previousRect) {
            syncBrowserViewportIfActive()
            syncMediaViewportIfActive()
        }
    }

    override fun updateStableArea(left: Int, top: Int, right: Int, bottom: Int) {
        val previousRect = renderer.snapshot.value.visibleRect
        renderer.updateStableArea(left, top, right, bottom)
        if (renderer.snapshot.value.visibleRect != previousRect) {
            syncBrowserViewportIfActive()
            syncMediaViewportIfActive()
        }
    }

    override fun currentViewportMode(): CarViewportMode = renderer.visualConfig.value.viewportMode.toCarViewportMode()

    override fun cycleViewportMode(): CarViewportMode {
        val next = renderer.cycleViewportMode().toCarViewportMode()
        syncBrowserViewportIfActive()
        syncMediaViewportIfActive()
        renderer.showOsd("Enquadramento: ${next.osdLabel()}")
        return next
    }

    override fun setMenuWakeHandler(handler: (() -> Unit)?) {
        menuWakeHandler = handler
    }

    /** Re-syncs the active offscreen browser viewport after a framing mode change triggered from the phone. */
    fun onViewportModeChanged() {
        syncBrowserViewportIfActive()
        syncMediaViewportIfActive()
    }

    /** Applies opt-in Browser Eco Mode (`720p` viewport + `30 fps` GL pacing) immediately when in `WEB_BROWSER`. */
    fun onBrowserEcoModeChanged(enabled: Boolean) {
        if (_activeMode.value == CarVideoSourceMode.WEB_BROWSER) {
            renderer.setBrowserEcoPacingActive(enabled)
            syncBrowserViewportIfActive()
            renderer.showOsd(if (enabled) "Modo Eco: 720p · 30 fps" else "Modo Eco: desativado")
        } else {
            renderer.setBrowserEcoPacingActive(false)
        }
    }

    override fun cycleScaleMode(): CarScaleMode {
        val next = renderer.cycleScaleMode().toCarScaleMode()
        renderer.showOsd("Escala: ${next.name}")
        return next
    }

    override fun supportsRenderQuality(): Boolean = true

    override fun supportsCursorInMode(mode: CarVideoSourceMode): Boolean =
        mode == CarVideoSourceMode.SCREEN_MIRROR || mode == CarVideoSourceMode.WEB_BROWSER

    override fun currentRenderQuality(): CarRenderQuality = renderer.renderQuality.value.toCarRenderQuality()

    override fun cycleRenderQuality(): CarRenderQuality {
        val next =
            when (renderer.renderQuality.value) {
                MirrorRenderQuality.BALANCED -> MirrorRenderQuality.HIGH_SHARPNESS
                MirrorRenderQuality.HIGH_SHARPNESS -> MirrorRenderQuality.BALANCED
            }
        renderer.setRenderQuality(next)
        val carQuality = next.toCarRenderQuality()
        renderer.showOsd("Qualidade: ${carQuality.osdLabel()}")
        return carQuality
    }

    /** Updates the active renderer scale mode from a car-bridge [CarScaleMode] value. */
    fun setScaleMode(mode: CarScaleMode) {
        renderer.setScaleMode(mode.toMirrorScaleMode())
    }

    /** Toggles one-shot long-press mode for the next mirror tap and updates the car OSD. */
    fun armNextTapLongPress(): Boolean {
        val armed = !_nextTapLongPressArmed.value
        _nextTapLongPressArmed.value = armed
        renderer.showOsd(if (armed) "Toque longo armado" else "Toque longo cancelado")
        return armed
    }

    override fun detachOutputSurface() {
        scrollAccumulator.reset()
        browserAnchorTracker.clear()
        renderer.detachSurface()
        when (_activeMode.value) {
            CarVideoSourceMode.SCREEN_MIRROR -> {
                if (sessionActiveProvider()) {
                    surfaceDetachedPaused.set(true)
                    mirrorPauseHandler()
                }
            }
            CarVideoSourceMode.WEB_BROWSER -> {
                surfaceDetachedPaused.set(true)
                renderer.setBrowserEcoPacingActive(false)
                browserController.suspendOutputSurface()
            }
            CarVideoSourceMode.MEDIA_PLAYER -> {
                surfaceDetachedPaused.set(true)
                renderer.hideMediaControls()
                renderer.setSubtitleLines(emptyList())
                mediaPlayerController.detachFromSink()
            }
        }
    }

    private fun resumeActiveModeAfterSurfaceAttach() {
        when (_activeMode.value) {
            CarVideoSourceMode.SCREEN_MIRROR -> {
                if (sessionActiveProvider()) {
                    mirrorResumeHandler()
                }
            }
            CarVideoSourceMode.WEB_BROWSER -> attachModeSource(CarVideoSourceMode.WEB_BROWSER)
            CarVideoSourceMode.MEDIA_PLAYER -> attachModeSource(CarVideoSourceMode.MEDIA_PLAYER)
        }
    }

    override fun selectMode(mode: CarVideoSourceMode) {
        val previousMode =
            synchronized(modeLock) {
                val current = _activeMode.value
                if (current == mode) {
                    null
                } else {
                    _activeMode.value = mode
                    current
                }
            }
        if (previousMode != null) {
            applyModeTransition(previousMode, mode)
        }
    }

    override fun cycleMode(): CarVideoSourceMode {
        val entries = CarVideoSourceMode.entries
        val transition =
            synchronized(modeLock) {
                val previous = _activeMode.value
                val next = entries[(previous.ordinal + 1) % entries.size]
                _activeMode.value = next
                previous to next
            }
        applyModeTransition(transition.first, transition.second)
        return transition.second
    }

    override fun toggleCursorMode(): Boolean = cursorController.toggle()

    override fun triggerLongPressAtCursor(): Boolean {
        val point =
            if (_activeMode.value == CarVideoSourceMode.SCREEN_MIRROR) {
                val snapshot = renderer.snapshot.value
                val (targetW, targetH) = resolveMirrorTargetDisplaySize(snapshot)
                resolveCursorPhonePoint(snapshot, targetW, targetH)
            } else {
                null
            }
        return if (point != null) {
            val cursor = cursorController.state.value
            renderer.showTapRipple(cursor.normX, cursor.normY)
            longPressDispatcher(point.x, point.y, InputGesture.DEFAULT_LONG_PRESS_DURATION_MS)
        } else {
            false
        }
    }

    override fun onTouchClick(x: Float, y: Float) {
        if (shouldInterceptMenuWakeTap(x, y)) {
            menuWakeHandler?.invoke()
            return
        }
        when (_activeMode.value) {
            CarVideoSourceMode.SCREEN_MIRROR -> handleMirrorClick(x, y)
            CarVideoSourceMode.WEB_BROWSER -> handleBrowserClick(x, y)
            CarVideoSourceMode.MEDIA_PLAYER -> handleMediaClick(x, y)
        }
    }

    private fun shouldInterceptMenuWakeTap(x: Float, y: Float): Boolean =
        !cursorController.state.value.enabled && renderer.isMenuPillTap(x, y)

    override fun onTouchScroll(dx: Float, dy: Float) {
        when (_activeMode.value) {
            CarVideoSourceMode.SCREEN_MIRROR -> handleMirrorScroll(dx, dy)
            CarVideoSourceMode.WEB_BROWSER -> handleBrowserScroll(dx, dy)
            CarVideoSourceMode.MEDIA_PLAYER -> handleMediaScroll(dx)
        }
    }

    override fun onTouchFling(velocityX: Float, velocityY: Float) {
        if (cursorController.state.value.enabled) return
        when (_activeMode.value) {
            CarVideoSourceMode.SCREEN_MIRROR -> handleMirrorFling(velocityX, velocityY)
            CarVideoSourceMode.WEB_BROWSER -> handleBrowserFling(velocityX, velocityY)
            CarVideoSourceMode.MEDIA_PLAYER -> Unit
        }
    }

    override fun onTouchScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        when (_activeMode.value) {
            CarVideoSourceMode.SCREEN_MIRROR -> handleMirrorScale(focusX, focusY, scaleFactor)
            CarVideoSourceMode.WEB_BROWSER -> browserController.onTouchScale(scaleFactor)
            CarVideoSourceMode.MEDIA_PLAYER -> Unit
        }
    }

    private fun applyModeTransition(previous: CarVideoSourceMode, next: CarVideoSourceMode) {
        scrollAccumulator.reset()
        browserAnchorTracker.clear()
        surfaceDetachedPaused.set(false)
        _nextTapLongPressArmed.value = false
        detachModeSource(previous)
        attachModeSource(next)
        renderer.showOsd("Modo: ${next.osdLabel()}")
    }

    private fun detachModeSource(mode: CarVideoSourceMode) {
        when (mode) {
            CarVideoSourceMode.MEDIA_PLAYER -> {
                renderer.setMediaPlaybackPacingActive(false)
                renderer.hideMediaControls()
                renderer.setSubtitleLines(emptyList())
                mediaPlayerController.detachFromSink()
            }
            CarVideoSourceMode.WEB_BROWSER -> {
                renderer.setBrowserEcoPacingActive(false)
                browserController.detachFromSink()
            }
            CarVideoSourceMode.SCREEN_MIRROR -> {
                mirrorPauseHandler()
                mirrorSinkRegistrar(null)
            }
        }
    }

    private fun attachModeSource(mode: CarVideoSourceMode) {
        when (mode) {
            CarVideoSourceMode.SCREEN_MIRROR -> {
                mirrorSinkRegistrar(renderer)
                mirrorResumeHandler()
            }
            CarVideoSourceMode.MEDIA_PLAYER -> {
                renderer.setMediaPlaybackPacingActive(true)
                val target = renderer.targetOutputDimensions()
                if (target != null) {
                    mediaPlayerController.attachToSink(renderer, width = target.first, height = target.second)
                } else {
                    mediaPlayerController.attachToSink(renderer)
                }
            }
            CarVideoSourceMode.WEB_BROWSER -> {
                val ecoMode = browserController.uiState.value.isEcoModeEnabled
                renderer.setBrowserEcoPacingActive(ecoMode)
                val viewport = computeBrowserViewport(ecoMode = ecoMode)
                browserController.attachToSink(
                    sink = renderer,
                    width = viewport.width,
                    height = viewport.height,
                    densityDpi = viewport.densityDpi
                )
            }
        }
    }

    private fun syncMediaViewportIfActive() {
        if (_activeMode.value == CarVideoSourceMode.MEDIA_PLAYER) {
            val target = renderer.targetOutputDimensions()
            if (target != null) {
                mediaPlayerController.updateOutputViewport(target.first, target.second)
            }
        }
    }

    /** Computes the target offscreen browser viewport from the current car visible area. */
    internal fun computeBrowserViewport(
        ecoMode: Boolean = browserController.uiState.value.isEcoModeEnabled,
        isDesktopMode: Boolean = browserController.uiState.value.isDesktopMode
    ): BrowserViewport {
        val visibleRect = renderer.snapshot.value.visibleRect
        val baseViewport =
            OffscreenBrowserController.computeTargetViewport(
                visibleWidth = visibleRect.width().roundToInt(),
                visibleHeight = visibleRect.height().roundToInt(),
                ecoMode = ecoMode
            )
        val densityDpi = OffscreenBrowserController.resolveDensityDpi(baseViewport.width, isDesktopMode)
        return baseViewport.copy(densityDpi = densityDpi)
    }

    private fun syncBrowserViewportIfActive() {
        if (_activeMode.value == CarVideoSourceMode.WEB_BROWSER) {
            val viewport = computeBrowserViewport()
            val changed =
                viewport.width != browserController.displayWidth ||
                    viewport.height != browserController.displayHeight ||
                    viewport.densityDpi != browserController.displayDensityDpi
            if (changed) {
                browserController.resizeViewport(viewport.width, viewport.height, viewport.densityDpi)
            }
        }
    }

    private fun handleMirrorClick(x: Float, y: Float) {
        val snapshot = renderer.snapshot.value
        val (targetW, targetH) = resolveMirrorTargetDisplaySize(snapshot)
        val longPress = _nextTapLongPressArmed.value
        if (cursorController.state.value.enabled) {
            val point = resolveCursorPhonePoint(snapshot, targetW, targetH) ?: return
            val cursor = cursorController.state.value
            renderer.showTapRipple(cursor.normX, cursor.normY)
            dispatchMirrorPointClick(point, longPress)
        } else {
            val mapped = CoordinateTransformer.carToPhone(x, y, snapshot, targetW, targetH) ?: return
            val nowMs = uptimeMsProvider()
            lastTapAnchor = mapped
            lastTapAnchorMs = nowMs
            scrollAccumulator.recordTapAnchor(mapped, nowMs)
            triggerDirectTapRipple(x, y, snapshot)
            dispatchMirrorPointClick(mapped, longPress)
        }
    }

    private fun dispatchMirrorPointClick(point: PhonePoint, isLongPress: Boolean) {
        if (isLongPress) {
            _nextTapLongPressArmed.value = false
            longPressDispatcher(point.x, point.y, InputGesture.DEFAULT_LONG_PRESS_DURATION_MS)
            renderer.showOsd("Toque longo enviado")
        } else {
            tapDispatcher(point.x, point.y)
        }
    }

    private fun triggerDirectTapRipple(carX: Float, carY: Float, snapshot: TransformSnapshot) {
        val drawn = snapshot.drawnRect
        if (drawn.width() > 0f && drawn.height() > 0f) {
            val normX = ((carX - drawn.left) / drawn.width()).coerceIn(0f, 1f)
            val normY = ((carY - drawn.top) / drawn.height()).coerceIn(0f, 1f)
            renderer.showTapRipple(normX, normY)
        }
    }

    private fun resolveCursorPhonePoint(snapshot: TransformSnapshot, targetW: Int, targetH: Int): PhonePoint? {
        val cursor = cursorController.state.value
        val drawn = snapshot.drawnRect
        return if (drawn.width() > 0f && drawn.height() > 0f) {
            val carX = drawn.left + cursor.normX * drawn.width()
            val carY = drawn.top + cursor.normY * drawn.height()
            CoordinateTransformer.carToPhone(carX, carY, snapshot, targetW, targetH)
                ?: cursorController.currentPhonePoint(targetW, targetH)
        } else {
            cursorController.currentPhonePoint(targetW, targetH)
        }
    }

    private fun handleMirrorScroll(dx: Float, dy: Float) {
        val snapshot = renderer.snapshot.value
        val (targetW, targetH) = resolveMirrorTargetDisplaySize(snapshot)
        if (cursorController.state.value.enabled) {
            cursorController.moveByCarDelta(dx, dy, snapshot, targetW, targetH)
        } else if (hasValidGeometry(snapshot, targetW, targetH)) {
            val segment =
                scrollAccumulator.onScroll(
                    dx = dx,
                    dy = dy,
                    nowMs = uptimeMsProvider(),
                    snapshot = snapshot,
                    targetPhoneWidth = targetW,
                    targetPhoneHeight = targetH
                )
            if (segment != null) {
                swipeDispatcher(
                    segment.startX,
                    segment.startY,
                    segment.endX,
                    segment.endY,
                    InputGesture.FAST_SWIPE_DURATION_MS
                )
            }
        }
    }

    private fun handleMirrorFling(velocityX: Float, velocityY: Float) {
        val snapshot = renderer.snapshot.value
        val (targetW, targetH) = resolveMirrorTargetDisplaySize(snapshot)
        val nowMs = uptimeMsProvider()
        val anchor = lastTapAnchor?.takeIf { nowMs - lastTapAnchorMs <= RECENT_ANCHOR_WINDOW_MS }
        val fling =
            CoordinateTransformer.mapFlingVelocity(
                velocityX = velocityX,
                velocityY = velocityY,
                snapshot = snapshot,
                targetPhoneWidth = targetW,
                targetPhoneHeight = targetH,
                anchor = anchor
            ) ?: return
        swipeDispatcher(
            fling.segment.startX,
            fling.segment.startY,
            fling.segment.endX,
            fling.segment.endY,
            fling.durationMs
        )
    }

    private fun handleMirrorScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        val nowMs = uptimeMsProvider()
        val significantScale = scaleFactor.isFinite() && abs(scaleFactor - 1f) >= MIN_PINCH_SCALE_DELTA
        val ready = significantScale && nowMs - lastPinchDispatchMs >= MIN_PINCH_INTERVAL_MS
        if (!ready) {
            return
        }
        val snapshot = renderer.snapshot.value
        val (targetW, targetH) = resolveMirrorTargetDisplaySize(snapshot)
        if (targetW > 0 && targetH > 0) {
            val focus =
                CoordinateTransformer.carToPhone(focusX, focusY, snapshot, targetW, targetH)
                    ?: PhonePoint(targetW / 2f, targetH / 2f)
            lastPinchDispatchMs = nowMs
            pinchZoomDispatcher(focus.x, focus.y, scaleFactor > 1f, InputGesture.DEFAULT_PINCH_DURATION_MS)
        }
    }

    private fun handleBrowserFling(velocityX: Float, velocityY: Float) {
        val targetW = browserController.displayWidth
        val targetH = browserController.displayHeight
        if (targetW > 0 && targetH > 0) {
            val anchor = resolveBrowserScrollAnchor(uptimeMsProvider(), targetW, targetH)
            browserController.onTouchFling(
                startX = anchor.x,
                startY = anchor.y,
                velocityX = velocityX,
                velocityY = velocityY
            )
        }
    }

    private fun handleBrowserClick(x: Float, y: Float) {
        val snapshot = renderer.snapshot.value
        val targetW = browserController.displayWidth
        val targetH = browserController.displayHeight
        if (cursorController.state.value.enabled) {
            cursorController.currentPhonePoint(targetW, targetH)?.let { point ->
                browserController.onTouchTap(point.x, point.y)
            }
        } else {
            val mapped = CoordinateTransformer.carToPhone(x, y, snapshot, targetW, targetH) ?: return
            browserAnchorTracker.record(mapped, uptimeMsProvider())
            browserController.onTouchTap(mapped.x, mapped.y)
        }
    }

    private fun handleBrowserScroll(dx: Float, dy: Float) {
        val snapshot = renderer.snapshot.value
        val targetW = browserController.displayWidth
        val targetH = browserController.displayHeight
        if (!hasValidGeometry(snapshot, targetW, targetH)) return
        if (cursorController.state.value.enabled) {
            cursorController.moveByCarDelta(dx, dy, snapshot, targetW, targetH)
        } else {
            val anchor = resolveBrowserScrollAnchor(uptimeMsProvider(), targetW, targetH)
            val (deltaX, deltaY) =
                CoordinateTransformer.mapDeltaToPhone(-dx, -dy, snapshot, targetW, targetH)
            browserController.onTouchScrollDelta(anchor.x, anchor.y, deltaX, deltaY)
        }
    }

    internal fun resolveBrowserScrollAnchor(nowMs: Long, targetW: Int, targetH: Int): PhonePoint =
        browserAnchorTracker.resolve(nowMs, targetW, targetH)

    private fun handleMediaClick(x: Float, y: Float) {
        MediaHudTouchCoordinator.handleClick(renderer, mediaPlayerController, x, y)
    }

    private fun handleMediaScroll(dx: Float) {
        MediaHudTouchCoordinator.handleScroll(renderer, mediaPlayerController, dx)
    }

    internal fun buildMediaControlsOverlayState(
        state: MediaPlayerUiState,
        positionOverrideMs: Long? = null
    ): MediaControlsOverlayState = MediaHudTouchCoordinator.buildOverlayState(state, positionOverrideMs)

    private fun resolveMirrorTargetDisplaySize(snapshot: TransformSnapshot): Pair<Int, Int> {
        val liveSize = displaySizeProvider()
        return if (liveSize != null && liveSize.first > 0 && liveSize.second > 0) {
            liveSize
        } else {
            snapshot.phoneWidth to snapshot.phoneHeight
        }
    }

    private fun hasValidGeometry(snapshot: TransformSnapshot, targetWidth: Int, targetHeight: Int): Boolean {
        val validTarget = targetWidth > 0 && targetHeight > 0
        val validDrawn = snapshot.drawnRect.width() > 0f && snapshot.drawnRect.height() > 0f
        return validTarget && validDrawn
    }

    private companion object {
        private const val VIDEO_SOURCE_ID = "phase5-composite-video-source"
        private const val RECENT_ANCHOR_WINDOW_MS = 1500L
        private const val MIN_PINCH_SCALE_DELTA = 0.04f
        private const val MIN_PINCH_INTERVAL_MS = 140L
    }
}

private fun ScaleMode.toCarScaleMode(): CarScaleMode = when (this) {
    ScaleMode.FIT -> CarScaleMode.FIT
    ScaleMode.FILL -> CarScaleMode.FILL
    ScaleMode.CROP -> CarScaleMode.CROP
}

private fun CarScaleMode.toMirrorScaleMode(): ScaleMode = when (this) {
    CarScaleMode.FIT -> ScaleMode.FIT
    CarScaleMode.FILL -> ScaleMode.FILL
    CarScaleMode.CROP -> ScaleMode.CROP
}

private fun MirrorRenderQuality.toCarRenderQuality(): CarRenderQuality = when (this) {
    MirrorRenderQuality.BALANCED -> CarRenderQuality.BALANCED
    MirrorRenderQuality.HIGH_SHARPNESS -> CarRenderQuality.HIGH_SHARPNESS
}

private fun CarVideoSourceMode.osdLabel(): String = when (this) {
    CarVideoSourceMode.SCREEN_MIRROR -> "Espelho"
    CarVideoSourceMode.MEDIA_PLAYER -> "Media Player"
    CarVideoSourceMode.WEB_BROWSER -> "Browser"
}

private fun CarRenderQuality.osdLabel(): String = when (this) {
    CarRenderQuality.BALANCED -> "Equilibrado"
    CarRenderQuality.HIGH_SHARPNESS -> "Nitidez"
}

private fun MirrorViewportMode.toCarViewportMode(): CarViewportMode = when (this) {
    MirrorViewportMode.FULL_SCREEN -> CarViewportMode.FULL_SCREEN
    MirrorViewportMode.SAFE_AREA -> CarViewportMode.SAFE_AREA
}

private fun CarViewportMode.osdLabel(): String = when (this) {
    CarViewportMode.FULL_SCREEN -> "Ecrã Inteiro"
    CarViewportMode.SAFE_AREA -> "Área Segura"
}

private class BrowserTouchAnchorTracker {
    @Volatile
    private var lastAnchor: PhonePoint? = null

    @Volatile
    private var lastAnchorMs: Long = 0L

    fun record(point: PhonePoint, nowMs: Long) {
        lastAnchor = point
        lastAnchorMs = nowMs
    }

    fun clear() {
        lastAnchor = null
        lastAnchorMs = 0L
    }

    fun resolve(nowMs: Long, targetW: Int, targetH: Int): PhonePoint {
        val recent = lastAnchor?.takeIf { nowMs - lastAnchorMs <= BROWSER_ANCHOR_TTL_MS }
        if (recent != null) {
            lastAnchorMs = nowMs
            return PhonePoint(
                x = recent.x.coerceIn(0f, (targetW - 1).coerceAtLeast(0).toFloat()),
                y = recent.y.coerceIn(0f, (targetH - 1).coerceAtLeast(0).toFloat())
            )
        }
        return PhonePoint(targetW / 2f, targetH / 2f)
    }

    private companion object {
        private const val BROWSER_ANCHOR_TTL_MS = 8_000L
    }
}
