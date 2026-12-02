package com.keel.auto.carbridge

import android.os.SystemClock
import android.view.Surface
import com.keel.auto.core.carbridge.CarScaleMode
import com.keel.auto.core.carbridge.CarVideoSource
import com.keel.auto.core.carbridge.VideoSourceState
import com.keel.auto.core.input.CoordinateTransformer
import com.keel.auto.core.input.InputGesture
import com.keel.auto.core.input.InputRuntime
import com.keel.auto.core.input.ScrollAccumulator
import com.keel.auto.core.mirroring.GlMirrorRenderer
import com.keel.auto.core.mirroring.ScaleMode
import com.keel.auto.core.mirroring.TransformSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Phase 2/3 [CarVideoSource] delegating Android Auto surface lifecycle, visible-area updates,
 * scale mode transitions to [GlMirrorRenderer], and inverse touch/scroll injection via
 * [CoordinateTransformer], [ScrollAccumulator], and [InputRuntime].
 */
@Suppress("LongParameterList")
class ScreenMirrorCarVideoSource(
    private val renderer: GlMirrorRenderer,
    override val state: StateFlow<VideoSourceState>,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    private val scrollAccumulator: ScrollAccumulator = ScrollAccumulator(),
    private val uptimeMsProvider: () -> Long = { SystemClock.uptimeMillis() },
    private val displaySizeProvider: () -> Pair<Int, Int>? = { InputRuntime.currentDisplaySize() },
    private val tapDispatcher: (Float, Float) -> Boolean = InputRuntime::dispatchTap,
    private val swipeDispatcher: (Float, Float, Float, Float, Long) -> Boolean = InputRuntime::dispatchSwipe
) : CarVideoSource {
    override val id: String = VIDEO_SOURCE_ID

    override val scaleMode: StateFlow<CarScaleMode> =
        renderer.scaleMode
            .map { it.toCarScaleMode() }
            .stateIn(
                scope = scope,
                started = SharingStarted.Eagerly,
                initialValue = renderer.scaleMode.value.toCarScaleMode()
            )

    override fun attachOutputSurface(surface: Surface, width: Int, height: Int) {
        renderer.attachSurface(surface, width, height)
    }

    override fun updateVisibleArea(left: Int, top: Int, right: Int, bottom: Int) {
        renderer.updateVisibleArea(left, top, right, bottom)
    }

    override fun updateStableArea(left: Int, top: Int, right: Int, bottom: Int) {
        renderer.updateStableArea(left, top, right, bottom)
    }

    override fun cycleScaleMode(): CarScaleMode = renderer.cycleScaleMode().toCarScaleMode()

    /** Updates the active renderer scale mode from a car-bridge [CarScaleMode] value. */
    fun setScaleMode(mode: CarScaleMode) {
        renderer.setScaleMode(mode.toMirrorScaleMode())
    }

    override fun detachOutputSurface() {
        scrollAccumulator.reset()
        renderer.detachSurface()
    }

    override fun onTouchClick(x: Float, y: Float) {
        val snapshot = renderer.snapshot.value
        val (targetW, targetH) = resolveTargetDisplaySize(snapshot)
        val mapped = CoordinateTransformer.carToPhone(x, y, snapshot, targetW, targetH) ?: return
        scrollAccumulator.recordTapAnchor(mapped, uptimeMsProvider())
        tapDispatcher(mapped.x, mapped.y)
    }

    override fun onTouchScroll(dx: Float, dy: Float) {
        val snapshot = renderer.snapshot.value
        val (targetW, targetH) = resolveTargetDisplaySize(snapshot)
        if (!hasValidGeometry(snapshot, targetW, targetH)) return
        val segment =
            scrollAccumulator.onScroll(
                dx = dx,
                dy = dy,
                nowMs = uptimeMsProvider(),
                snapshot = snapshot,
                targetPhoneWidth = targetW,
                targetPhoneHeight = targetH
            ) ?: return
        swipeDispatcher(
            segment.startX,
            segment.startY,
            segment.endX,
            segment.endY,
            InputGesture.DEFAULT_SWIPE_DURATION_MS
        )
    }

    private fun resolveTargetDisplaySize(snapshot: TransformSnapshot): Pair<Int, Int> {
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

    private companion object {
        private const val VIDEO_SOURCE_ID = "phase2-screen-mirror"
    }
}
