package com.keel.auto.core.input

import com.keel.auto.core.mirroring.ScaleMode
import com.keel.auto.core.mirroring.TransformSnapshot
import com.keel.auto.core.mirroring.ViewportRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [ScrollAccumulator] time-window batching, displacement threshold, anchor TTL, and safe clamping.
 *
 * @invariant INV-INP-02 ScrollAccumulator batches onScroll deltas over a 60-100ms window (or >= 24px
 *     displacement), converts deltas to target display space, anchors at recent tap (< 1500ms) or screen
 *     center, and clamps start/end within safe edge margins (>= 24px).
 */
class ScrollAccumulatorTest {
    private val snapshot =
        TransformSnapshot(
            carSurfaceWidth = 1280,
            carSurfaceHeight = 720,
            visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
            drawnRect = ViewportRect(0f, 0f, 540f, 1200f),
            phoneWidth = 1080,
            phoneHeight = 2400,
            scaleMode = ScaleMode.FIT
        )

    @Test
    fun timeWindowHoldsSubThresholdDeltasUntil80msAndFlushesCombinedDelta() {
        val accumulator = ScrollAccumulator()

        assertNull(accumulator.onScroll(0f, 0f, nowMs = 100L, snapshot, 1080, 2400))
        assertNull(accumulator.onScroll(Float.NaN, 5f, nowMs = 105L, snapshot, 1080, 2400))
        assertNull(accumulator.onScroll(5f, Float.POSITIVE_INFINITY, nowMs = 110L, snapshot, 1080, 2400))

        assertNull(accumulator.onScroll(3f, 4f, nowMs = 200L, snapshot, 1080, 2400))
        assertNull(accumulator.onScroll(4f, 5f, nowMs = 250L, snapshot, 1080, 2400))
        assertNull(accumulator.onScroll(1f, 2f, nowMs = 279L, snapshot, 1080, 2400))

        val flushed = accumulator.onScroll(2f, 4f, nowMs = 280L, snapshot, 1080, 2400)
        assertNotNull(flushed)
        // Combined car deltas: dx=10, dy=15; scaleX=2, scaleY=2; inverted sign -> (-20, -30)
        assertEquals(540f, flushed!!.startX, EPSILON)
        assertEquals(1200f, flushed.startY, EPSILON)
        assertEquals(520f, flushed.endX, EPSILON)
        assertEquals(1170f, flushed.endY, EPSILON)

        // New window starts cleanly after emission
        assertNull(accumulator.onScroll(2f, 2f, nowMs = 300L, snapshot, 1080, 2400))
    }

    @Test
    fun fastWindow60msHoldsDeltasAt59msAndFlushesAt60ms() {
        assertEquals(80L, ScrollAccumulator.DEFAULT_WINDOW_MS)
        assertEquals(60L, ScrollAccumulator.FAST_WINDOW_MS)
        assertTrue(ScrollAccumulator.FAST_WINDOW_MS in 60L..100L)

        val accumulator = ScrollAccumulator(windowMs = ScrollAccumulator.FAST_WINDOW_MS)

        assertNull(accumulator.onScroll(3f, 4f, nowMs = 1000L, snapshot, 1080, 2400))
        assertNull(accumulator.onScroll(2f, 3f, nowMs = 1059L, snapshot, 1080, 2400))
        assertNull(accumulator.flushIfReady(nowMs = 1059L, snapshot, 1080, 2400))

        val flushedOnScroll = accumulator.onScroll(5f, 8f, nowMs = 1060L, snapshot, 1080, 2400)
        assertNotNull(flushedOnScroll)
        assertEquals(540f, flushedOnScroll!!.startX, EPSILON)
        assertEquals(1200f, flushedOnScroll.startY, EPSILON)
        assertEquals(520f, flushedOnScroll.endX, EPSILON)
        assertEquals(1170f, flushedOnScroll.endY, EPSILON)

        // Verify flushIfReady also obeys the exact 59ms hold / 60ms flush boundary
        assertNull(accumulator.onScroll(4f, 6f, nowMs = 2000L, snapshot, 1080, 2400))
        assertNull(accumulator.flushIfReady(nowMs = 2059L, snapshot, 1080, 2400))

        val flushedExplicitly = accumulator.flushIfReady(nowMs = 2060L, snapshot, 1080, 2400)
        assertNotNull(flushedExplicitly)
        assertEquals(532f, flushedExplicitly!!.endX, EPSILON)
        assertEquals(1188f, flushedExplicitly.endY, EPSILON)
    }

    @Test
    fun earlyFlushTriggersWhenAccumulatedDisplacementReaches24px() {
        val accumulator = ScrollAccumulator()

        assertNull(accumulator.onScroll(12f, 0f, nowMs = 1000L, snapshot, 1080, 2400))
        assertNull(accumulator.onScroll(3f, 10f, nowMs = 1015L, snapshot, 1080, 2400))

        // Accumulated (15, 20) -> hypot = 25 >= 24px before 80ms elapsed
        val flushed = accumulator.onScroll(0f, 10f, nowMs = 1020L, snapshot, 1080, 2400)
        assertNotNull(flushed)
        assertEquals(540f - 30f, flushed!!.endX, EPSILON)
        assertEquals(1200f - 40f, flushed.endY, EPSILON)

        // Subsequent small scroll waits in a fresh window
        assertNull(accumulator.onScroll(1f, 1f, nowMs = 1025L, snapshot, 1080, 2400))
    }

    @Test
    fun recentTapAnchorReusedBeforeTtlAndExpiresToScreenCenterAfter1500ms() {
        val accumulator = ScrollAccumulator()
        val anchor = PhonePoint(220f, 650f)
        accumulator.recordTapAnchor(anchor, nowMs = 1000L)

        val withinTtl = accumulator.onScroll(0f, 30f, nowMs = 2499L, snapshot, 1080, 2400)
        assertNotNull(withinTtl)
        assertEquals(220f, withinTtl!!.startX, EPSILON)
        assertEquals(650f, withinTtl.startY, EPSILON)
        assertEquals(590f, withinTtl.endY, EPSILON)

        val atExactBoundary = accumulator.onScroll(0f, 30f, nowMs = 2500L, snapshot, 1080, 2400)
        assertNotNull(atExactBoundary)
        assertEquals(220f, atExactBoundary!!.startX, EPSILON)
        assertEquals(650f, atExactBoundary.startY, EPSILON)

        val expired = accumulator.onScroll(0f, 30f, nowMs = 2501L, snapshot, 1080, 2400)
        assertNotNull(expired)
        assertEquals(540f, expired!!.startX, EPSILON)
        assertEquals(1200f, expired.startY, EPSILON)
        assertEquals(1140f, expired.endY, EPSILON)
    }

    @Test
    fun safeEdgeMarginsClampAnchorAndHugeScrollEndpoints() {
        val accumulator = ScrollAccumulator()
        accumulator.recordTapAnchor(PhonePoint(4f, 8f), nowMs = 100L)

        val segment = accumulator.onScroll(2000f, -2000f, nowMs = 200L, snapshot, 1080, 2400)
        assertNotNull(segment)
        assertEquals(24f, segment!!.startX, EPSILON)
        assertEquals(24f, segment.startY, EPSILON)
        assertEquals(24f, segment.endX, EPSILON)
        assertEquals(2399f - 24f, segment.endY, EPSILON)
        assertTrue(segment.startX >= 24f && segment.endX >= 24f)
        assertTrue(segment.startY >= 24f && segment.endY <= 2399f - 24f)
    }

    @Test
    fun flushIfReadyAndResetManagePendingWindowAndAnchors() {
        val accumulator = ScrollAccumulator()
        accumulator.recordTapAnchor(PhonePoint(300f, 700f), nowMs = 500L)

        assertNull(accumulator.flushIfReady(nowMs = 600L, snapshot, 1080, 2400))
        assertNull(accumulator.onScroll(5f, 10f, nowMs = 600L, snapshot, 1080, 2400))
        assertNull(accumulator.flushIfReady(nowMs = 679L, snapshot, 1080, 2400))

        val flushed = accumulator.flushIfReady(nowMs = 680L, snapshot, 1080, 2400)
        assertNotNull(flushed)
        assertEquals(300f, flushed!!.startX, EPSILON)
        assertEquals(700f, flushed.startY, EPSILON)
        assertEquals(290f, flushed.endX, EPSILON)
        assertEquals(680f, flushed.endY, EPSILON)
        assertNull(accumulator.flushIfReady(nowMs = 800L, snapshot, 1080, 2400))

        assertNull(accumulator.onScroll(6f, 6f, nowMs = 900L, snapshot, 1080, 2400))
        accumulator.reset()
        assertNull(accumulator.flushIfReady(nowMs = 1200L, snapshot, 1080, 2400))

        val postReset = accumulator.onScroll(30f, 0f, nowMs = 1250L, snapshot, 1080, 2400)
        assertNotNull(postReset)
        assertEquals(540f, postReset!!.startX, EPSILON)
        assertEquals(1200f, postReset.startY, EPSILON)
    }

    private companion object {
        const val EPSILON = 0.001f
    }
}
