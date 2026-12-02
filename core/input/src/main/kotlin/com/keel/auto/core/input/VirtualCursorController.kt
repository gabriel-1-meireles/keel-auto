package com.keel.auto.core.input

import com.keel.auto.core.mirroring.TransformSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Immutable normalized virtual cursor state for rotary and long-press interaction. */
data class VirtualCursorState(val enabled: Boolean = false, val normX: Float = 0.5f, val normY: Float = 0.5f)

/**
 * Pure JVM-testable controller maintaining bounded normalized virtual cursor coordinates
 * and mapping car-space deltas into margin-safe physical phone coordinates.
 */
class VirtualCursorController(edgeMarginPx: Float = CoordinateTransformer.DEFAULT_EDGE_MARGIN_PX) {
    private val safeEdgeMarginPx =
        if (edgeMarginPx.isFinite()) {
            edgeMarginPx.coerceAtLeast(0f)
        } else {
            CoordinateTransformer.DEFAULT_EDGE_MARGIN_PX
        }
    private val lock = Any()
    private val _state = MutableStateFlow(VirtualCursorState())
    val state: StateFlow<VirtualCursorState> = _state.asStateFlow()

    /** Toggles virtual cursor visibility/mode and returns the resulting enabled flag. */
    fun toggle(): Boolean = synchronized(lock) {
        val nextEnabled = !_state.value.enabled
        _state.value = _state.value.copy(enabled = nextEnabled)
        nextEnabled
    }

    /** Explicitly enables or disables the virtual cursor while preserving its position. */
    fun setEnabled(enabled: Boolean) {
        synchronized(lock) {
            _state.value = _state.value.copy(enabled = enabled)
        }
    }

    /**
     * Advances the virtual cursor by car-surface deltas `(dx, dy)` scaled through [snapshot]
     * and clamped within safe target display/viewport margins.
     */
    fun moveByCarDelta(
        dx: Float,
        dy: Float,
        snapshot: TransformSnapshot,
        targetWidth: Int,
        targetHeight: Int
    ): PhonePoint? {
        val drawnWidth = snapshot.drawnRect.width()
        val drawnHeight = snapshot.drawnRect.height()
        val validInputs =
            hasValidPair(dx, dy) &&
                hasValidTarget(targetWidth, targetHeight) &&
                hasValidDrawnBounds(drawnWidth, drawnHeight)
        if (!validInputs) return null

        val scaleX = targetWidth.toFloat() / drawnWidth
        val scaleY = targetHeight.toFloat() / drawnHeight
        return synchronized(lock) {
            stepAndClampLocked(dx * scaleX, dy * scaleY, targetWidth, targetHeight)
        }
    }

    /**
     * Advances the virtual cursor by normalized deltas `(dNormX, dNormY)` clamped to `[0f, 1f]`.
     * Useful when stepping across arbitrary viewports before target dimensions are bound.
     */
    fun moveByNormalizedDelta(dNormX: Float, dNormY: Float): VirtualCursorState {
        if (!hasValidPair(dNormX, dNormY)) {
            return synchronized(lock) { _state.value }
        }
        return synchronized(lock) {
            val current = _state.value
            val next = current.copy(
                normX = (current.normX + dNormX).coerceIn(0f, 1f),
                normY = (current.normY + dNormY).coerceIn(0f, 1f)
            )
            _state.value = next
            next
        }
    }

    /**
     * Advances the virtual cursor by normalized deltas `(dNormX, dNormY)` mapped into
     * `[targetWidth] x [targetHeight]` and clamped within safe target margins.
     */
    fun moveByNormalizedDelta(dNormX: Float, dNormY: Float, targetWidth: Int, targetHeight: Int): PhonePoint? {
        if (!hasValidPair(dNormX, dNormY) || !hasValidTarget(targetWidth, targetHeight)) {
            return null
        }
        return synchronized(lock) {
            stepAndClampLocked(
                deltaX = dNormX * targetWidth,
                deltaY = dNormY * targetHeight,
                targetWidth = targetWidth,
                targetHeight = targetHeight
            )
        }
    }

    /** Synchronizes normalized cursor coordinates from a physical phone coordinate. */
    fun updateFromPhonePoint(point: PhonePoint, targetWidth: Int, targetHeight: Int) {
        if (!hasValidPair(point.x, point.y) || !hasValidTarget(targetWidth, targetHeight)) {
            return
        }
        synchronized(lock) {
            val clamped = CoordinateTransformer.clampPointToSafeArea(
                point = point,
                width = targetWidth,
                height = targetHeight,
                marginPx = safeEdgeMarginPx
            )
            updateNormalizedLocked(clamped, targetWidth, targetHeight)
        }
    }

    /** Returns the current cursor position mapped to phone pixels within safe edge margins. */
    fun currentPhonePoint(targetWidth: Int, targetHeight: Int): PhonePoint? = synchronized(lock) {
        currentPhonePointLocked(targetWidth, targetHeight)
    }

    /** Resets cursor state to disabled and centered at `(0.5f, 0.5f)`. */
    fun reset() {
        synchronized(lock) {
            _state.value = VirtualCursorState()
        }
    }

    private fun stepAndClampLocked(deltaX: Float, deltaY: Float, targetWidth: Int, targetHeight: Int): PhonePoint? {
        val current = currentPhonePointLocked(targetWidth, targetHeight) ?: return null
        val candidate = PhonePoint(x = current.x + deltaX, y = current.y + deltaY)
        val clamped = CoordinateTransformer.clampPointToSafeArea(
            point = candidate,
            width = targetWidth,
            height = targetHeight,
            marginPx = safeEdgeMarginPx
        )
        updateNormalizedLocked(clamped, targetWidth, targetHeight)
        return clamped
    }

    private fun currentPhonePointLocked(targetWidth: Int, targetHeight: Int): PhonePoint? {
        if (!hasValidTarget(targetWidth, targetHeight)) return null
        val current = _state.value
        val raw = PhonePoint(
            x = current.normX * targetWidth,
            y = current.normY * targetHeight
        )
        return CoordinateTransformer.clampPointToSafeArea(
            point = raw,
            width = targetWidth,
            height = targetHeight,
            marginPx = safeEdgeMarginPx
        )
    }

    private fun updateNormalizedLocked(clamped: PhonePoint, targetWidth: Int, targetHeight: Int) {
        val normX = (clamped.x / targetWidth).coerceIn(0f, 1f)
        val normY = (clamped.y / targetHeight).coerceIn(0f, 1f)
        _state.value = _state.value.copy(normX = normX, normY = normY)
    }

    private fun hasValidTarget(targetWidth: Int, targetHeight: Int): Boolean = targetWidth > 0 && targetHeight > 0

    private fun hasValidPair(first: Float, second: Float): Boolean = first.isFinite() && second.isFinite()

    private fun hasValidDrawnBounds(drawnWidth: Float, drawnHeight: Float): Boolean =
        hasValidPair(drawnWidth, drawnHeight) && drawnWidth > 0f && drawnHeight > 0f
}
