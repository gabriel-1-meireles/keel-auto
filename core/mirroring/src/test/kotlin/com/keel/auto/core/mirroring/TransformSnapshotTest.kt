package com.keel.auto.core.mirroring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [ViewportRect], [TransformSnapshot], and [TransformCalculator.clampVisibleRect].
 *
 * @invariant INV-MIR-01 Immutable snapshot values safely cross thread boundaries from KeelGLThread.
 * @invariant INV-MIR-02 Surface and visible-area bounds are validated and clamped deterministically.
 * @invariant INV-MIR-03 TransformSnapshot deterministically mirrors surface, visibleRect, and ScaleMode updates.
 */
class TransformSnapshotTest {
    @Test
    fun viewportRectCalculatesDimensionsAndContainment() {
        val rect = ViewportRect(left = 100f, top = 0f, right = 700f, bottom = 480f)
        assertEquals(600f, rect.width(), EPSILON)
        assertEquals(480f, rect.height(), EPSILON)
        assertTrue(rect.contains(400f, 240f))
        assertFalse(rect.contains(50f, 240f))
    }

    @Test
    fun viewportRectHandlesBoundaryAndDegenerateDimensions() {
        val rect = ViewportRect(left = 120f, top = 40f, right = 1120f, bottom = 680f)
        assertTrue(rect.contains(120f, 40f))
        assertTrue(rect.contains(1120f, 680f))
        assertFalse(rect.contains(119.9f, 40f))
        assertFalse(rect.contains(120f, 680.1f))

        val inverted = ViewportRect(left = 500f, top = 300f, right = 200f, bottom = 100f)
        assertEquals(-300f, inverted.width(), EPSILON)
        assertEquals(-200f, inverted.height(), EPSILON)
        assertFalse(inverted.contains(350f, 200f))
    }

    @Test
    fun transformSnapshotIsImmutableValueTypeWithDeterministicEquality() {
        val visible = ViewportRect(left = 120f, top = 0f, right = 1280f, bottom = 720f)
        val first =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = visible,
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FIT
            )
        val identical =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = visible,
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FIT
            )
        val updatedMode = first.copy(scaleMode = ScaleMode.CROP)

        assertEquals(first, identical)
        assertNotEquals(first, updatedMode)
        assertEquals(ScaleMode.FIT, first.scaleMode)
    }

    @Test
    fun calculateSnapshotPopulatesAllGeometryFieldsDeterministically() {
        val visible = ViewportRect(left = 96f, top = 16f, right = 1264f, bottom = 704f)
        val expectedDrawn =
            TransformCalculator.calculateDrawnRect(
                visibleRect = visible,
                sourceWidth = 2400,
                sourceHeight = 1080,
                scaleMode = ScaleMode.FILL
            )

        val snapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = visible,
                sourceWidth = 2400,
                sourceHeight = 1080,
                scaleMode = ScaleMode.FILL
            )

        assertEquals(1280, snapshot.carSurfaceWidth)
        assertEquals(720, snapshot.carSurfaceHeight)
        assertEquals(visible, snapshot.visibleRect)
        assertEquals(expectedDrawn, snapshot.drawnRect)
        assertEquals(2400, snapshot.phoneWidth)
        assertEquals(1080, snapshot.phoneHeight)
        assertEquals(ScaleMode.FILL, snapshot.scaleMode)
    }

    @Test
    fun clampVisibleRectPreservesOrClampsValidBounds() {
        val inside = ViewportRect(left = 120f, top = 24f, right = 1260f, bottom = 700f)
        assertEquals(inside, TransformCalculator.clampVisibleRect(inside, 1280, 720))

        val overhanging = ViewportRect(left = -40f, top = -10f, right = 1400f, bottom = 750f)
        assertEquals(
            ViewportRect(left = 0f, top = 0f, right = 1280f, bottom = 720f),
            TransformCalculator.clampVisibleRect(overhanging, 1280, 720)
        )

        assertEquals(inside, TransformCalculator.clampVisibleRect(inside, 0, 720))
        assertEquals(inside, TransformCalculator.clampVisibleRect(inside, 1280, -1))
    }

    @Test
    fun clampVisibleRectReturnsNullForEmptyOrDisjointRects() {
        assertNull(TransformCalculator.clampVisibleRect(ViewportRect(100f, 100f, 100f, 400f), 1280, 720))
        assertNull(TransformCalculator.clampVisibleRect(ViewportRect(400f, 100f, 200f, 400f), 1280, 720))
        assertNull(TransformCalculator.clampVisibleRect(ViewportRect(100f, 500f, 400f, 200f), 1280, 720))
        assertNull(TransformCalculator.clampVisibleRect(ViewportRect(1300f, 0f, 1500f, 720f), 1280, 720))
        assertNull(TransformCalculator.clampVisibleRect(ViewportRect(-300f, 0f, -10f, 720f), 1280, 720))
    }

    private companion object {
        const val EPSILON = 0.001f
    }
}
