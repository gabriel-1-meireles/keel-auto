package com.keel.auto.core.input

import com.keel.auto.core.mirroring.ScaleMode
import com.keel.auto.core.mirroring.TransformSnapshot
import com.keel.auto.core.mirroring.ViewportRect
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [VirtualCursorController] and [InputActionQueue] `LongPress` priority invariants.
 *
 * @invariant INV-INP-05 VirtualCursorController maintains bounded normalized/clamped cursor
 *     coordinates for rotary/long-press interaction (LongPress >= 550ms within safe display margins).
 */
class VirtualCursorControllerTest {
    @Test
    fun toggleAndSetEnabledPreserveNormalizedPosition() {
        val controller = VirtualCursorController()
        assertFalse(controller.state.value.enabled)
        assertEquals(0.5f, controller.state.value.normX, EPSILON)
        assertEquals(0.5f, controller.state.value.normY, EPSILON)

        controller.updateFromPhonePoint(PhonePoint(270f, 600f), TARGET_W, TARGET_H)
        assertTrue(controller.toggle())
        assertTrue(controller.state.value.enabled)
        assertEquals(0.25f, controller.state.value.normX, EPSILON)
        assertEquals(0.25f, controller.state.value.normY, EPSILON)

        assertFalse(controller.toggle())
        assertFalse(controller.state.value.enabled)
        assertEquals(0.25f, controller.state.value.normX, EPSILON)
        assertEquals(0.25f, controller.state.value.normY, EPSILON)

        controller.setEnabled(true)
        assertTrue(controller.state.value.enabled)
    }

    @Test
    fun moveByCarDeltaScalesAndClampsWithinSafeMarginsAcrossAllScaleModes() {
        val margin = CoordinateTransformer.DEFAULT_EDGE_MARGIN_PX
        val maxSafeX = (TARGET_W - 1) - margin
        val maxSafeY = (TARGET_H - 1) - margin

        val fitSnapshot =
            snapshotFor(
                mode = ScaleMode.FIT,
                drawnRect = ViewportRect(left = 478f, top = 0f, right = 802f, bottom = 720f)
            )
        val fillSnapshot =
            snapshotFor(
                mode = ScaleMode.FILL,
                drawnRect = ViewportRect(left = -160f, top = -90f, right = 1440f, bottom = 810f)
            )
        val cropSnapshot =
            snapshotFor(
                mode = ScaleMode.CROP,
                drawnRect = ViewportRect(left = 0f, top = -1062f, right = 1280f, bottom = 1782f)
            )

        for (snapshot in listOf(fitSnapshot, fillSnapshot, cropSnapshot)) {
            val controller = VirtualCursorController()
            val expectedScaleX = TARGET_W.toFloat() / snapshot.drawnRect.width()
            val expectedScaleY = TARGET_H.toFloat() / snapshot.drawnRect.height()

            val stepped = controller.moveByCarDelta(10f, -20f, snapshot, TARGET_W, TARGET_H)
            assertNotNull(stepped)
            assertEquals(540f + 10f * expectedScaleX, stepped!!.x, EPSILON)
            assertEquals(1200f - 20f * expectedScaleY, stepped.y, EPSILON)

            val topLeftClamped = controller.moveByCarDelta(-5000f, -5000f, snapshot, TARGET_W, TARGET_H)
            assertNotNull(topLeftClamped)
            assertEquals(margin, topLeftClamped!!.x, EPSILON)
            assertEquals(margin, topLeftClamped.y, EPSILON)

            val bottomRightClamped = controller.moveByCarDelta(5000f, 5000f, snapshot, TARGET_W, TARGET_H)
            assertNotNull(bottomRightClamped)
            assertEquals(maxSafeX, bottomRightClamped!!.x, EPSILON)
            assertEquals(maxSafeY, bottomRightClamped.y, EPSILON)
        }
    }

    @Test
    fun moveByCarDeltaRejectsInvalidInputsAndDegenerateBounds() {
        val controller = VirtualCursorController()
        val valid = snapshotFor(ScaleMode.FIT, ViewportRect(0f, 0f, 540f, 1200f))
        val zeroDrawn = snapshotFor(ScaleMode.FIT, ViewportRect(100f, 100f, 100f, 1200f))
        val nanDrawn = snapshotFor(ScaleMode.FILL, ViewportRect(0f, 0f, Float.NaN, 1200f))

        assertNull(controller.moveByCarDelta(Float.NaN, 5f, valid, TARGET_W, TARGET_H))
        assertNull(controller.moveByCarDelta(5f, Float.POSITIVE_INFINITY, valid, TARGET_W, TARGET_H))
        assertNull(controller.moveByCarDelta(5f, 5f, valid, 0, TARGET_H))
        assertNull(controller.moveByCarDelta(5f, 5f, valid, TARGET_W, -1))
        assertNull(controller.moveByCarDelta(5f, 5f, zeroDrawn, TARGET_W, TARGET_H))
        assertNull(controller.moveByCarDelta(5f, 5f, nanDrawn, TARGET_W, TARGET_H))
        assertEquals(0.5f, controller.state.value.normX, EPSILON)
        assertEquals(0.5f, controller.state.value.normY, EPSILON)
    }

    @Test
    fun updateFromPhonePointCurrentPhonePointAndResetEnforceSafeMargins() {
        val controller = VirtualCursorController()
        val margin = CoordinateTransformer.DEFAULT_EDGE_MARGIN_PX

        controller.updateFromPhonePoint(PhonePoint(-50f, 3000f), TARGET_W, TARGET_H)
        val clamped = controller.currentPhonePoint(TARGET_W, TARGET_H)
        assertNotNull(clamped)
        assertEquals(margin, clamped!!.x, EPSILON)
        assertEquals((TARGET_H - 1) - margin, clamped.y, EPSILON)

        // Invalid phone points or target dimensions must not mutate state
        controller.updateFromPhonePoint(PhonePoint(Float.NaN, 100f), TARGET_W, TARGET_H)
        controller.updateFromPhonePoint(PhonePoint(500f, 500f), 0, TARGET_H)
        assertEquals(clamped, controller.currentPhonePoint(TARGET_W, TARGET_H))
        assertNull(controller.currentPhonePoint(0, TARGET_H))
        assertNull(controller.currentPhonePoint(TARGET_W, 0))

        controller.setEnabled(true)
        controller.reset()
        assertFalse(controller.state.value.enabled)
        assertEquals(0.5f, controller.state.value.normX, EPSILON)
        assertEquals(0.5f, controller.state.value.normY, EPSILON)
        val recentered = controller.currentPhonePoint(TARGET_W, TARGET_H)
        assertEquals(PhonePoint(540f, 1200f), recentered)
    }

    @Test
    fun constructorSanitizesEdgeMarginAndPropertyRunStaysInSafeMargins() {
        val nanMarginController = VirtualCursorController(edgeMarginPx = Float.NaN)
        nanMarginController.updateFromPhonePoint(PhonePoint(0f, 0f), TARGET_W, TARGET_H)
        assertEquals(24f, nanMarginController.currentPhonePoint(TARGET_W, TARGET_H)!!.x, EPSILON)

        val negativeMarginController = VirtualCursorController(edgeMarginPx = -10f)
        negativeMarginController.updateFromPhonePoint(PhonePoint(-5f, -5f), TARGET_W, TARGET_H)
        assertEquals(0f, negativeMarginController.currentPhonePoint(TARGET_W, TARGET_H)!!.x, EPSILON)

        val rng = Random(SEED)
        val modes = ScaleMode.entries
        val propController = VirtualCursorController()
        repeat(PROPERTY_ITERATIONS) {
            val mode = modes[rng.nextInt(modes.size)]
            val drawnLeft = rng.nextInt(-400, 400).toFloat()
            val drawnTop = rng.nextInt(-400, 400).toFloat()
            val drawnW = rng.nextInt(100, 1800).toFloat()
            val drawnH = rng.nextInt(100, 1800).toFloat()
            val snap = snapshotFor(mode, ViewportRect(drawnLeft, drawnTop, drawnLeft + drawnW, drawnTop + drawnH))
            val point = propController.moveByCarDelta(
                dx = rng.nextFloat() * 1200f - 600f,
                dy = rng.nextFloat() * 1200f - 600f,
                snapshot = snap,
                targetWidth = TARGET_W,
                targetHeight = TARGET_H
            )
            assertNotNull(point)
            assertTrue(point!!.x in 24f..(TARGET_W - 1 - 24f))
            assertTrue(point.y in 24f..(TARGET_H - 1 - 24f))
            assertTrue(propController.state.value.normX in 0f..1f)
            assertTrue(propController.state.value.normY in 0f..1f)
        }
    }

    @Test
    fun longPressGestureMeetsMinimum550msThresholdAndEvictsSwipesOnQueueFull() {
        assertTrue(InputGesture.DEFAULT_LONG_PRESS_DURATION_MS >= 550L)
        val defaultLongPress = InputGesture.LongPress(540f, 1200f)
        assertTrue(defaultLongPress.durationMs >= 550L)

        val dispatched = mutableListOf<InputGesture>()
        val callbacks = ArrayDeque<() -> Unit>()
        val queue =
            InputActionQueue(
                executor = { gesture, onFinished ->
                    dispatched += gesture
                    callbacks.addLast(onFinished)
                    true
                }
            )

        queue.enqueue(InputGesture.Tap(10f, 10f))
        val preservedLongPress = InputGesture.LongPress(200f, 300f, durationMs = 600L)
        val swipes = (1..31).map { InputGesture.Swipe(0f, 0f, it.toFloat(), it.toFloat()) }
        queue.enqueue(preservedLongPress)
        swipes.forEach(queue::enqueue)
        assertEquals(InputActionQueue.DEFAULT_MAX_QUEUE_SIZE, queue.pendingCount())

        val overflowLongPress = InputGesture.LongPress(450f, 900f, durationMs = 650L)
        queue.enqueue(overflowLongPress)
        assertEquals(InputActionQueue.DEFAULT_MAX_QUEUE_SIZE, queue.pendingCount())

        while (callbacks.isNotEmpty()) {
            callbacks.removeFirst().invoke()
        }
        assertFalse(queue.isDispatching())
        assertTrue(dispatched.contains(preservedLongPress))
        assertTrue(dispatched.contains(overflowLongPress))
        assertFalse(dispatched.contains(swipes.first()))
        assertTrue(dispatched.contains(swipes[1]))
    }

    @Test
    fun moveByNormalizedDeltaAndArbitraryBrowserViewportDimensionsWorkSeamlessly() {
        val controller = VirtualCursorController()
        val browserW = 1280
        val browserH = 720
        val margin = CoordinateTransformer.DEFAULT_EDGE_MARGIN_PX

        // Normalized stepping without target dimensions
        val normStep = controller.moveByNormalizedDelta(0.25f, -0.25f)
        assertEquals(0.75f, normStep.normX, EPSILON)
        assertEquals(0.25f, normStep.normY, EPSILON)

        // Non-finite normalized deltas do not mutate state
        val unchanged = controller.moveByNormalizedDelta(Float.NaN, 0.1f)
        assertEquals(normStep, unchanged)

        // Mapping current normalized cursor into browser viewport dimensions (different from phone 1080x2400)
        val browserPoint = controller.currentPhonePoint(browserW, browserH)
        assertNotNull(browserPoint)
        assertEquals(960f, browserPoint!!.x, EPSILON)
        assertEquals(180f, browserPoint.y, EPSILON)

        // Normalized delta mapped directly into browser viewport with safe margin clamping
        val mappedStep = controller.moveByNormalizedDelta(-0.5f, 0.5f, browserW, browserH)
        assertNotNull(mappedStep)
        assertEquals(320f, mappedStep!!.x, EPSILON)
        assertEquals(540f, mappedStep.y, EPSILON)

        val clampedCorner = controller.moveByNormalizedDelta(-2f, 2f, browserW, browserH)
        assertNotNull(clampedCorner)
        assertEquals(margin, clampedCorner!!.x, EPSILON)
        assertEquals((browserH - 1) - margin, clampedCorner.y, EPSILON)
        assertNull(controller.moveByNormalizedDelta(Float.POSITIVE_INFINITY, 0f, browserW, browserH))
        assertNull(controller.moveByNormalizedDelta(0.1f, 0.1f, 0, browserH))

        // Car-surface delta targeting browser viewport (snapshot phoneWidth/Height differs from browserW/H)
        controller.reset()
        val carSnapshot = snapshotFor(ScaleMode.FIT, ViewportRect(0f, 0f, 1280f, 720f))
        val carMoved = controller.moveByCarDelta(100f, -50f, carSnapshot, browserW, browserH)
        assertNotNull(carMoved)
        assertEquals(740f, carMoved!!.x, EPSILON)
        assertEquals(310f, carMoved.y, EPSILON)

        // Tiny viewport smaller than 2*margin still stays cleanly bounded
        val tinyPoint = controller.moveByNormalizedDelta(0.1f, 0.1f, 16, 16)
        assertNotNull(tinyPoint)
        assertTrue(tinyPoint!!.x in 0f..15f)
        assertTrue(tinyPoint.y in 0f..15f)
    }

    private fun snapshotFor(mode: ScaleMode, drawnRect: ViewportRect): TransformSnapshot = TransformSnapshot(
        carSurfaceWidth = 1280,
        carSurfaceHeight = 720,
        visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
        drawnRect = drawnRect,
        phoneWidth = TARGET_W,
        phoneHeight = TARGET_H,
        scaleMode = mode
    )

    private companion object {
        const val TARGET_W = 1080
        const val TARGET_H = 2400
        const val EPSILON = 0.001f
        const val PROPERTY_ITERATIONS = 120
        const val SEED = 20261116L
    }
}
