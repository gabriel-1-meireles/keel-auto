package com.keel.auto.core.mirroring

import kotlin.math.roundToInt

/**
 * Immutable live mirroring telemetry published by [GlMirrorRenderer].
 */
data class MirrorTelemetry(
    val actualFps: Float = 0f,
    val droppedFrames: Long = 0L,
    val captureWidth: Int = 0,
    val captureHeight: Int = 0,
    val outputWidth: Int = 0,
    val outputHeight: Int = 0
)

/**
 * Pure JVM-safe tracker that aggregates frame pacing, dropped frames, and active
 * capture/output dimensions into throttled [MirrorTelemetry] snapshots (~1x/sec or on dimension change).
 */
internal class MirrorTelemetryTracker {
    private var windowStartNs = 0L
    private var renderedFramesInWindow = 0
    private var actualFps = 0f
    private var droppedFrames = 0L
    private var captureWidth = 0
    private var captureHeight = 0
    private var outputWidth = 0
    private var outputHeight = 0

    fun current(): MirrorTelemetry = buildSnapshot()

    fun onFramesDropped(count: Long) {
        if (count > 0L) {
            droppedFrames += count
        }
    }

    fun onFrameRendered(nowNs: Long): MirrorTelemetry? {
        var published: MirrorTelemetry? = null
        if (windowStartNs == 0L || nowNs < windowStartNs) {
            windowStartNs = nowNs
            renderedFramesInWindow = 1
        } else {
            renderedFramesInWindow += 1
            val elapsedNs = nowNs - windowStartNs
            if (elapsedNs >= TELEMETRY_INTERVAL_NS) {
                val rawFps = renderedFramesInWindow.toDouble() * NANOS_PER_SECOND / elapsedNs.toDouble()
                actualFps = (rawFps * FPS_SCALE).roundToInt() / FPS_SCALE
                windowStartNs = nowNs
                renderedFramesInWindow = 0
                published = buildSnapshot()
            }
        }
        return published
    }

    fun updateCaptureDimensions(width: Int, height: Int): MirrorTelemetry? {
        val safeW = width.coerceAtLeast(0)
        val safeH = height.coerceAtLeast(0)
        if (safeW == captureWidth && safeH == captureHeight) {
            return null
        }
        captureWidth = safeW
        captureHeight = safeH
        return buildSnapshot()
    }

    fun updateOutputDimensions(width: Int, height: Int): MirrorTelemetry? {
        val safeW = width.coerceAtLeast(0)
        val safeH = height.coerceAtLeast(0)
        if (safeW == outputWidth && safeH == outputHeight) {
            return null
        }
        outputWidth = safeW
        outputHeight = safeH
        return buildSnapshot()
    }

    fun resetTiming(): MirrorTelemetry? {
        windowStartNs = 0L
        renderedFramesInWindow = 0
        if (actualFps == 0f) {
            return null
        }
        actualFps = 0f
        return buildSnapshot()
    }

    fun clearCapture(): MirrorTelemetry? {
        windowStartNs = 0L
        renderedFramesInWindow = 0
        val changed = captureWidth != 0 || captureHeight != 0 || actualFps != 0f
        captureWidth = 0
        captureHeight = 0
        actualFps = 0f
        return if (changed) buildSnapshot() else null
    }

    private fun buildSnapshot(): MirrorTelemetry = MirrorTelemetry(
        actualFps = actualFps,
        droppedFrames = droppedFrames,
        captureWidth = captureWidth,
        captureHeight = captureHeight,
        outputWidth = outputWidth,
        outputHeight = outputHeight
    )

    companion object {
        internal const val TELEMETRY_INTERVAL_NS = 1_000_000_000L
        private const val NANOS_PER_SECOND = 1_000_000_000.0
        private const val FPS_SCALE = 10f
    }
}
