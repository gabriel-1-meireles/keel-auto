package com.keel.auto.core.mirroring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for [MirrorTelemetry], [MirrorTelemetryTracker], and [OsdGeometry].
 *
 * @invariant INV-MIR-01 Telemetry tracking and OSD banner geometry remain pure, deterministic,
 *     and clamped strictly inside TransformSnapshot.drawnRect.
 */
class MirrorTelemetryAndOsdTest {
    @Test
    fun mirrorTelemetryDefaultsAreZeroed() {
        val defaults = MirrorTelemetry()
        assertEquals(0f, defaults.actualFps, 0.0001f)
        assertEquals(0L, defaults.droppedFrames)
        assertEquals(0, defaults.captureWidth)
        assertEquals(0, defaults.captureHeight)
        assertEquals(0, defaults.outputWidth)
        assertEquals(0, defaults.outputHeight)
    }

    @Test
    fun telemetryTrackerThrottlesFpsToOneSecondAndEmitsDimensionChangesImmediately() {
        val tracker = MirrorTelemetryTracker()

        val captureUpdate = tracker.updateCaptureDimensions(864, 1920)
        assertEquals(MirrorTelemetry(captureWidth = 864, captureHeight = 1920), captureUpdate)
        assertNull(tracker.updateCaptureDimensions(864, 1920))

        val outputUpdate = tracker.updateOutputDimensions(1280, 720)
        assertEquals(
            MirrorTelemetry(captureWidth = 864, captureHeight = 1920, outputWidth = 1280, outputHeight = 720),
            outputUpdate
        )
        assertNull(tracker.updateOutputDimensions(1280, 720))

        // First frame anchors window; subsequent frames within < 1s are throttled.
        val t0 = 1_000_000_000L
        assertNull(tracker.onFrameRendered(t0))
        repeat(58) { idx ->
            assertNull(tracker.onFrameRendered(t0 + (idx + 1) * 16_000_000L))
        }
        tracker.onFramesDropped(3L)

        // At 1.0s elapsed (60th frame after t0), telemetry publishes ~60fps + droppedFrames.
        val tick = tracker.onFrameRendered(t0 + 1_000_000_000L)
        assertEquals(60.0f, tick!!.actualFps, 0.2f)
        assertEquals(3L, tick.droppedFrames)
        assertEquals(864, tick.captureWidth)
        assertEquals(1920, tick.captureHeight)
        assertEquals(1280, tick.outputWidth)
        assertEquals(720, tick.outputHeight)

        // Resetting timing clears FPS while preserving dimensions and dropped count.
        val afterDetach = tracker.resetTiming()
        assertEquals(0f, afterDetach!!.actualFps, 0.0001f)
        assertEquals(3L, afterDetach.droppedFrames)
        assertEquals(864, afterDetach.captureWidth)

        // Clearing capture zeroes capture dimensions and FPS.
        val afterClear = tracker.clearCapture()
        assertEquals(0, afterClear!!.captureWidth)
        assertEquals(0, afterClear.captureHeight)
        assertEquals(1280, afterClear.outputWidth)
        assertEquals(720, afterClear.outputHeight)
    }

    @Test
    fun osdGeometryAlwaysFitsInsideDrawnRectAcrossAspectRatios() {
        val rects =
            listOf(
                ViewportRect(478f, 0f, 802f, 720f), // Portrait phone FIT inside 1280x720
                ViewportRect(0f, 0f, 1816f, 696f), // Ultrawide G20
                ViewportRect(40f, 20f, 240f, 110f), // Compact viewport
                ViewportRect(10f, 10f, 90f, 50f) // Very small rect
            )

        for (drawn in rects) {
            for (hasProgress in listOf(false, true)) {
                val pill = OsdGeometry.computeBannerRect(drawn, hasProgress)
                assertTrue("Pill width must be positive for $drawn", pill.width() > 0f)
                assertTrue("Pill height must be positive for $drawn", pill.height() > 0f)
                assertTrue("Pill left >= drawn.left ($pill vs $drawn)", pill.left >= drawn.left)
                assertTrue("Pill top >= drawn.top ($pill vs $drawn)", pill.top >= drawn.top)
                assertTrue("Pill right <= drawn.right ($pill vs $drawn)", pill.right <= drawn.right)
                assertTrue("Pill bottom <= drawn.bottom ($pill vs $drawn)", pill.bottom <= drawn.bottom)
            }
        }

        val empty = OsdGeometry.computeBannerRect(ViewportRect(10f, 10f, 10f, 50f), hasProgress = true)
        assertEquals(0f, empty.width(), 0.0001f)
        assertEquals(0f, empty.height(), 0.0001f)
    }
}
