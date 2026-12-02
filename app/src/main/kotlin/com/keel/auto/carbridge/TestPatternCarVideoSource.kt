package com.keel.auto.carbridge

import android.view.Surface
import com.keel.auto.core.carbridge.CarScaleMode
import com.keel.auto.core.carbridge.CarVideoSource
import com.keel.auto.core.carbridge.VideoSourceState
import com.keel.auto.core.mirroring.GlTestPatternRenderer
import com.keel.auto.core.mirroring.ScaleMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Phase 1 [CarVideoSource] delegating Android Auto surface lifecycle, scaling, and touch feedback
 * to [GlTestPatternRenderer] on KeelGLThread.
 */
class TestPatternCarVideoSource(
    private val renderer: GlTestPatternRenderer,
    override val state: StateFlow<VideoSourceState>
) : CarVideoSource {
    override val id: String = VIDEO_SOURCE_ID

    private val _scaleMode = MutableStateFlow(renderer.scaleMode.value.toCarScaleMode())
    override val scaleMode: StateFlow<CarScaleMode> = _scaleMode.asStateFlow()

    override fun attachOutputSurface(surface: Surface, width: Int, height: Int) {
        renderer.attachSurface(surface, width, height)
    }

    override fun updateVisibleArea(left: Int, top: Int, right: Int, bottom: Int) {
        renderer.updateVisibleArea(left, top, right, bottom)
    }

    override fun updateStableArea(left: Int, top: Int, right: Int, bottom: Int) = Unit

    override fun cycleScaleMode(): CarScaleMode {
        val next = renderer.cycleScaleMode().toCarScaleMode()
        _scaleMode.value = next
        return next
    }

    override fun detachOutputSurface() {
        renderer.detachSurface()
    }

    override fun onTouchClick(x: Float, y: Float) {
        renderer.onInteractionPulse(x, y)
    }

    override fun onTouchScroll(dx: Float, dy: Float) {
        val snapshot = renderer.snapshot.value
        val visible = snapshot.visibleRect
        val hasVisibleBounds = visible.width() > 0f && visible.height() > 0f
        val anchorX =
            if (hasVisibleBounds) {
                (visible.left + visible.right) * HALF
            } else {
                snapshot.carSurfaceWidth * HALF
            }
        val anchorY =
            if (hasVisibleBounds) {
                (visible.top + visible.bottom) * HALF
            } else {
                snapshot.carSurfaceHeight * HALF
            }
        val targetX =
            if (hasVisibleBounds) {
                (anchorX - dx).coerceIn(visible.left, visible.right)
            } else {
                anchorX - dx
            }
        val targetY =
            if (hasVisibleBounds) {
                (anchorY - dy).coerceIn(visible.top, visible.bottom)
            } else {
                anchorY - dy
            }
        renderer.onInteractionPulse(targetX, targetY)
    }

    private fun ScaleMode.toCarScaleMode(): CarScaleMode = when (this) {
        ScaleMode.FIT -> CarScaleMode.FIT
        ScaleMode.FILL -> CarScaleMode.FILL
        ScaleMode.CROP -> CarScaleMode.CROP
    }

    private companion object {
        private const val VIDEO_SOURCE_ID = "phase1-test-pattern"
        private const val HALF = 0.5f
    }
}
