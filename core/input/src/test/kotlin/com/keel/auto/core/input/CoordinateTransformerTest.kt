package com.keel.auto.core.input

import com.keel.auto.core.mirroring.ScaleMode
import com.keel.auto.core.mirroring.TransformSnapshot
import com.keel.auto.core.mirroring.ViewportRect
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [CoordinateTransformer] inverse touch mapping, scroll delta scaling, and safe clamping.
 *
 * @invariant INV-INP-01 CoordinateTransformer.carToPhone maps via TransformSnapshot.drawnRect, rejecting
 *     out-of-bounds taps in ScaleMode.FIT (null) and clamping FILL/CROP inside [0, targetW - 1] x [0, targetH - 1].
 */
class CoordinateTransformerTest {
    @Test
    fun fitModeRejectsLetterboxTapAndMapsCenterAndCorners() {
        val snapshot =
            TransformSnapshot(
                carSurfaceWidth = 1280,
                carSurfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                drawnRect = ViewportRect(478f, 0f, 802f, 720f),
                phoneWidth = 1080,
                phoneHeight = 2400,
                scaleMode = ScaleMode.FIT
            )

        assertNull(CoordinateTransformer.carToPhone(100f, 360f, snapshot))
        assertNull(CoordinateTransformer.carToPhone(477.9f, 360f, snapshot))
        assertNull(CoordinateTransformer.carToPhone(802.1f, 360f, snapshot))
        assertNull(CoordinateTransformer.carToPhone(640f, -0.5f, snapshot))
        assertNull(CoordinateTransformer.carToPhone(640f, 720.5f, snapshot))

        val topLeft = CoordinateTransformer.carToPhone(478f, 0f, snapshot)
        assertNotNull(topLeft)
        assertEquals(0f, topLeft!!.x, EPSILON)
        assertEquals(0f, topLeft.y, EPSILON)

        val center = CoordinateTransformer.carToPhone(640f, 360f, snapshot)
        assertNotNull(center)
        assertEquals(540f, center!!.x, 1f)
        assertEquals(1200f, center.y, 1f)

        val bottomRight = CoordinateTransformer.carToPhone(802f, 720f, snapshot)
        assertNotNull(bottomRight)
        assertEquals(1079f, bottomRight!!.x, EPSILON)
        assertEquals(2399f, bottomRight.y, EPSILON)
    }

    @Test
    fun fillAndCropNegativeDrawnRectOffsetMapsAndClampsInsideTargetBounds() {
        val cropSnapshot =
            TransformSnapshot(
                carSurfaceWidth = 1280,
                carSurfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                drawnRect = ViewportRect(0f, -1062f, 1280f, 1782f),
                phoneWidth = 1080,
                phoneHeight = 2400,
                scaleMode = ScaleMode.CROP
            )

        val center = CoordinateTransformer.carToPhone(640f, 360f, cropSnapshot)
        assertNotNull(center)
        assertEquals(540f, center!!.x, EPSILON)
        assertEquals(1200f, center.y, EPSILON)

        val fillSnapshot =
            TransformSnapshot(
                carSurfaceWidth = 1280,
                carSurfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                drawnRect = ViewportRect(-160f, -90f, 1440f, 810f),
                phoneWidth = 1080,
                phoneHeight = 2400,
                scaleMode = ScaleMode.FILL
            )

        val topLeftOut = CoordinateTransformer.carToPhone(-300f, -200f, fillSnapshot)
        assertNotNull(topLeftOut)
        assertEquals(0f, topLeftOut!!.x, EPSILON)
        assertEquals(0f, topLeftOut.y, EPSILON)

        val bottomRightOut = CoordinateTransformer.carToPhone(1600f, 1000f, fillSnapshot)
        assertNotNull(bottomRightOut)
        assertEquals(1079f, bottomRightOut!!.x, EPSILON)
        assertEquals(2399f, bottomRightOut.y, EPSILON)

        val negativeOffsetCenter = CoordinateTransformer.carToPhone(640f, 360f, fillSnapshot)
        assertNotNull(negativeOffsetCenter)
        assertEquals(540f, negativeOffsetCenter!!.x, EPSILON)
        assertEquals(1200f, negativeOffsetCenter.y, EPSILON)
    }

    @Test
    fun shiftedVisibleRectAccountsForActionStripInset() {
        val hiddenStripSnapshot =
            TransformSnapshot(
                carSurfaceWidth = 1280,
                carSurfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                drawnRect = ViewportRect(478f, 0f, 802f, 720f),
                phoneWidth = 1080,
                phoneHeight = 2400,
                scaleMode = ScaleMode.FIT
            )
        val visibleStripSnapshot =
            TransformSnapshot(
                carSurfaceWidth = 1280,
                carSurfaceHeight = 720,
                visibleRect = ViewportRect(120f, 0f, 1280f, 720f),
                drawnRect = ViewportRect(538f, 0f, 862f, 720f),
                phoneWidth = 1080,
                phoneHeight = 2400,
                scaleMode = ScaleMode.FIT
            )

        val hiddenCenter = CoordinateTransformer.carToPhone(640f, 360f, hiddenStripSnapshot)
        val shiftedCenter = CoordinateTransformer.carToPhone(700f, 360f, visibleStripSnapshot)
        assertNotNull(hiddenCenter)
        assertNotNull(shiftedCenter)
        assertEquals(540f, hiddenCenter!!.x, 1f)
        assertEquals(540f, shiftedCenter!!.x, 1f)

        val shiftedAt640 = CoordinateTransformer.carToPhone(640f, 360f, visibleStripSnapshot)
        assertNotNull(shiftedAt640)
        assertTrue(shiftedAt640!!.x < hiddenCenter.x)

        assertNull(CoordinateTransformer.carToPhone(60f, 360f, visibleStripSnapshot))
    }

    @Test
    fun downscaledSnapshotScalesToPhysicalTargetPhoneDimensions() {
        val snapshot =
            TransformSnapshot(
                carSurfaceWidth = 1280,
                carSurfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                drawnRect = ViewportRect(478f, 0f, 802f, 720f),
                phoneWidth = 864,
                phoneHeight = 1920,
                scaleMode = ScaleMode.FIT
            )

        val center = CoordinateTransformer.carToPhone(
            carX = 640f,
            carY = 360f,
            snapshot = snapshot,
            targetPhoneWidth = 1080,
            targetPhoneHeight = 2400
        )
        assertNotNull(center)
        assertEquals(540f, center!!.x, 1f)
        assertEquals(1200f, center.y, 1f)

        val quarter = CoordinateTransformer.carToPhone(
            carX = 478f + (324f * 0.25f),
            carY = 180f,
            snapshot = snapshot,
            targetPhoneWidth = 1080,
            targetPhoneHeight = 2400
        )
        assertNotNull(quarter)
        assertEquals(270f, quarter!!.x, 1f)
        assertEquals(600f, quarter.y, 1f)
    }

    @Test
    fun clampPointToSafeAreaEnforcesMarginsAndHandlesTightOrZeroBounds() {
        val clamped = CoordinateTransformer.clampPointToSafeArea(
            point = PhonePoint(-10f, 2500f),
            width = 1080,
            height = 2400,
            marginPx = 24f
        )
        assertEquals(24f, clamped.x, EPSILON)
        assertEquals(2399f - 24f, clamped.y, EPSILON)

        val tight = CoordinateTransformer.clampPointToSafeArea(
            point = PhonePoint(100f, 100f),
            width = 30,
            height = 20,
            marginPx = 24f
        )
        assertEquals(14.5f, tight.x, EPSILON)
        assertEquals(9.5f, tight.y, EPSILON)

        val zeroBoundsClamped = CoordinateTransformer.clampPointToSafeArea(
            point = PhonePoint(50f, 50f),
            width = 0,
            height = -5,
            marginPx = 24f
        )
        assertEquals(0f, zeroBoundsClamped.x, EPSILON)
        assertEquals(0f, zeroBoundsClamped.y, EPSILON)
    }

    @Test
    fun mapScrollDeltaEnforcesSafeMarginsAndRejectsDegenerateBounds() {
        val snapshot =
            TransformSnapshot(
                carSurfaceWidth = 1280,
                carSurfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                drawnRect = ViewportRect(0f, 0f, 540f, 1200f),
                phoneWidth = 1080,
                phoneHeight = 2400,
                scaleMode = ScaleMode.FIT
            )

        val swipe = CoordinateTransformer.mapScrollDelta(
            accDx = 50f,
            accDy = 100f,
            snapshot = snapshot,
            targetPhoneWidth = 1080,
            targetPhoneHeight = 2400,
            anchor = PhonePoint(10f, 2395f)
        )
        assertNotNull(swipe)
        assertEquals(24f, swipe!!.startX, EPSILON)
        assertEquals(2399f - 24f, swipe.startY, EPSILON)
        assertEquals(24f, swipe.endX, EPSILON)
        assertEquals((2399f - 24f) - 200f, swipe.endY, EPSILON)

        val inverted = CoordinateTransformer.mapScrollDelta(
            accDx = 25f,
            accDy = 40f,
            snapshot = snapshot,
            targetPhoneWidth = 1080,
            targetPhoneHeight = 2400,
            anchor = PhonePoint(500f, 1000f),
            invertDirection = true
        )
        assertNotNull(inverted)
        assertEquals(550f, inverted!!.endX, EPSILON)
        assertEquals(1080f, inverted.endY, EPSILON)

        val zeroDrawnSnapshot = snapshot.copy(drawnRect = ViewportRect(100f, 100f, 100f, 500f))
        val negativeDrawnSnapshot = snapshot.copy(drawnRect = ViewportRect(500f, 500f, 200f, 100f))
        assertNull(CoordinateTransformer.carToPhone(100f, 100f, zeroDrawnSnapshot))
        assertNull(CoordinateTransformer.carToPhone(100f, 100f, negativeDrawnSnapshot))
        assertNull(CoordinateTransformer.carToPhone(100f, 100f, snapshot, 0, 2400))
        assertNull(CoordinateTransformer.carToPhone(100f, 100f, snapshot, 1080, -10))
        assertNull(CoordinateTransformer.mapScrollDelta(10f, 10f, zeroDrawnSnapshot, 1080, 2400))
        assertNull(CoordinateTransformer.mapScrollDelta(10f, 10f, negativeDrawnSnapshot, 1080, 2400))
        assertNull(CoordinateTransformer.mapScrollDelta(10f, 10f, snapshot, 0, 2400))
        assertNull(CoordinateTransformer.mapScrollDelta(10f, 10f, snapshot, 1080, -1))
    }

    @Test
    fun propertyMappedPointsAlwaysRemainWithinTargetPhoneBounds() {
        val random = Random(SEED)
        val modes = ScaleMode.entries

        repeat(PROPERTY_ITERATIONS) {
            val targetW = random.nextInt(320, 2161)
            val targetH = random.nextInt(480, 3201)
            val drawnLeft = random.nextInt(-600, 600).toFloat()
            val drawnTop = random.nextInt(-600, 600).toFloat()
            val drawnW = random.nextInt(100, 2000).toFloat()
            val drawnH = random.nextInt(100, 2000).toFloat()
            val mode = modes[random.nextInt(modes.size)]

            val snapshot =
                TransformSnapshot(
                    carSurfaceWidth = 1280,
                    carSurfaceHeight = 720,
                    visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                    drawnRect = ViewportRect(drawnLeft, drawnTop, drawnLeft + drawnW, drawnTop + drawnH),
                    phoneWidth = random.nextInt(320, 1441),
                    phoneHeight = random.nextInt(480, 2561),
                    scaleMode = mode
                )

            val carX = random.nextFloat() * 3000f - 800f
            val carY = random.nextFloat() * 3000f - 800f
            val mapped = CoordinateTransformer.carToPhone(carX, carY, snapshot, targetW, targetH)

            if (mode == ScaleMode.FIT && !snapshot.drawnRect.contains(carX, carY)) {
                assertNull(mapped)
            } else {
                assertNotNull(mapped)
                assertTrue("x=${mapped!!.x} out of [0, ${targetW - 1}]", mapped.x in 0f..(targetW - 1).toFloat())
                assertTrue("y=${mapped.y} out of [0, ${targetH - 1}]", mapped.y in 0f..(targetH - 1).toFloat())
            }

            val swipe = CoordinateTransformer.mapScrollDelta(
                accDx = random.nextFloat() * 4000f - 2000f,
                accDy = random.nextFloat() * 4000f - 2000f,
                snapshot = snapshot,
                targetPhoneWidth = targetW,
                targetPhoneHeight = targetH,
                anchor = PhonePoint(random.nextFloat() * 3000f - 500f, random.nextFloat() * 3500f - 500f)
            )
            assertNotNull(swipe)
            assertTrue(swipe!!.startX in 24f..(targetW - 1 - 24f))
            assertTrue(swipe.startY in 24f..(targetH - 1 - 24f))
            assertTrue(swipe.endX in 24f..(targetW - 1 - 24f))
            assertTrue(swipe.endY in 24f..(targetH - 1 - 24f))
        }
    }

    private companion object {
        const val EPSILON = 0.001f
        const val PROPERTY_ITERATIONS = 150
        const val SEED = 20261116L
    }
}
