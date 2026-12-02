package com.keel.auto.core.input

import com.keel.auto.core.mirroring.TransformSnapshot
import kotlin.math.hypot

/**
 * Thread-safe time-windowed and displacement-thresholded accumulator for car `onScroll` deltas.
 * Batches small incremental scroll deltas and converts them into margin-safe [SwipeSegment]s
 * anchored at a recent tap point or the phone screen center.
 */
class ScrollAccumulator(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val minDisplacementPx: Float = DEFAULT_MIN_DISPLACEMENT_PX,
    private val anchorTtlMs: Long = DEFAULT_ANCHOR_TTL_MS
) {
    private val lock = Any()
    private var accDx: Float = 0f
    private var accDy: Float = 0f
    private var windowStartMs: Long? = null
    private var lastAnchor: PhonePoint? = null
    private var lastAnchorTimeMs: Long = 0L

    /** Records the latest mapped tap location as a candidate anchor for subsequent scroll swipes. */
    fun recordTapAnchor(point: PhonePoint, nowMs: Long) {
        synchronized(lock) {
            lastAnchor = point
            lastAnchorTimeMs = nowMs
        }
    }

    /**
     * Accumulates a car-space scroll delta and emits a [SwipeSegment] once either [windowMs] has
     * elapsed or accumulated displacement reaches [minDisplacementPx].
     */
    @Suppress("LongParameterList")
    fun onScroll(
        dx: Float,
        dy: Float,
        nowMs: Long,
        snapshot: TransformSnapshot,
        targetPhoneWidth: Int,
        targetPhoneHeight: Int
    ): SwipeSegment? {
        if (!dx.isFinite() || !dy.isFinite()) return null
        return synchronized(lock) {
            if (windowStartMs == null) {
                if (dx == 0f && dy == 0f) return@synchronized null
                windowStartMs = nowMs
            }
            accDx += dx
            accDy += dy
            if (!isReadyLocked(nowMs)) return@synchronized null
            emitAndResetLocked(
                nowMs = nowMs,
                snapshot = snapshot,
                targetPhoneWidth = targetPhoneWidth,
                targetPhoneHeight = targetPhoneHeight
            )
        }
    }

    /** Flushes any pending accumulated scroll deltas if the window or displacement threshold is met. */
    fun flushIfReady(
        nowMs: Long,
        snapshot: TransformSnapshot,
        targetPhoneWidth: Int,
        targetPhoneHeight: Int
    ): SwipeSegment? = synchronized(lock) {
        if (!isReadyLocked(nowMs)) return@synchronized null
        emitAndResetLocked(
            nowMs = nowMs,
            snapshot = snapshot,
            targetPhoneWidth = targetPhoneWidth,
            targetPhoneHeight = targetPhoneHeight
        )
    }

    /** Clears all accumulated deltas, active window timing, and stored tap anchors. */
    fun reset() {
        synchronized(lock) {
            accDx = 0f
            accDy = 0f
            windowStartMs = null
            lastAnchor = null
            lastAnchorTimeMs = 0L
        }
    }

    private fun isReadyLocked(nowMs: Long): Boolean {
        val startMs = windowStartMs ?: return false
        return (nowMs - startMs) >= windowMs || hypot(accDx, accDy) >= minDisplacementPx
    }

    private fun emitAndResetLocked(
        nowMs: Long,
        snapshot: TransformSnapshot,
        targetPhoneWidth: Int,
        targetPhoneHeight: Int
    ): SwipeSegment? {
        val dx = accDx
        val dy = accDy
        accDx = 0f
        accDy = 0f
        windowStartMs = null
        if (dx == 0f && dy == 0f) return null

        val anchor =
            if (lastAnchor != null && (nowMs - lastAnchorTimeMs) in 0L..anchorTtlMs) {
                lastAnchor
            } else {
                null
            }
        return CoordinateTransformer.mapScrollDelta(
            accDx = dx,
            accDy = dy,
            snapshot = snapshot,
            targetPhoneWidth = targetPhoneWidth,
            targetPhoneHeight = targetPhoneHeight,
            anchor = anchor
        )
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 80L
        const val FAST_WINDOW_MS = 60L
        const val DEFAULT_MIN_DISPLACEMENT_PX = 24f
        const val DEFAULT_ANCHOR_TTL_MS = 1500L
    }
}
