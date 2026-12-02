package com.keel.auto.core.mirroring

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Golden-vector and property-based invariant tests for [TransformCalculator].
 *
 * @invariant INV-MIR-01 Geometry calculation is pure JVM-safe and produces immutable snapshots.
 * @invariant INV-MIR-02 Zero/negative surface or source bounds never produce NaN or divide-by-zero errors.
 * @invariant INV-MIR-03 FIT stays inside visibleRect; FILL/CROP cover visibleRect; centering and aspect hold.
 */
class TransformCalculatorTest {
    private data class GoldenVector(
        val label: String,
        val surface: Pair<Int, Int>,
        val source: Pair<Int, Int>,
        val scaleMode: ScaleMode,
        val expectedRect: ViewportRect
    )

    @Test
    fun goldenVectorsFitModeAcrossPhoneOrientationsAndCarSurfaces() {
        val vectors =
            listOf(
                GoldenVector("p-800x480", 800 to 480, 1080 to 2400, ScaleMode.FIT, ViewportRect(292f, 0f, 508f, 480f)),
                GoldenVector("l-800x480", 800 to 480, 2400 to 1080, ScaleMode.FIT, ViewportRect(0f, 60f, 800f, 420f)),
                GoldenVector(
                    "p-1280x720",
                    1280 to 720,
                    1080 to 2400,
                    ScaleMode.FIT,
                    ViewportRect(478f, 0f, 802f, 720f)
                ),
                GoldenVector(
                    "l-1280x720",
                    1280 to 720,
                    2400 to 1080,
                    ScaleMode.FIT,
                    ViewportRect(0f, 72f, 1280f, 648f)
                ),
                GoldenVector(
                    "p-1920x1080",
                    1920 to 1080,
                    1080 to 2400,
                    ScaleMode.FIT,
                    ViewportRect(717f, 0f, 1203f, 1080f)
                ),
                GoldenVector(
                    "l-1920x1080",
                    1920 to 1080,
                    2400 to 1080,
                    ScaleMode.FIT,
                    ViewportRect(0f, 108f, 1920f, 972f)
                )
            )
        vectors.forEach { verifyGoldenVector(it) }
    }

    @Test
    fun goldenVectorsFillAndCropModesAcrossPhoneOrientationsAndCarSurfaces() {
        val baseVectors =
            listOf(
                GoldenVector(
                    "p-800x480",
                    800 to 480,
                    1080 to 2400,
                    ScaleMode.FILL,
                    ViewportRect(0f, -648.8889f, 800f, 1128.8889f)
                ),
                GoldenVector(
                    "l-800x480",
                    800 to 480,
                    2400 to 1080,
                    ScaleMode.FILL,
                    ViewportRect(-133.33333f, 0f, 933.3333f, 480f)
                ),
                GoldenVector(
                    "p-1280x720",
                    1280 to 720,
                    1080 to 2400,
                    ScaleMode.FILL,
                    ViewportRect(0f, -1062.2222f, 1280f, 1782.2222f)
                ),
                GoldenVector(
                    "l-1280x720",
                    1280 to 720,
                    2400 to 1080,
                    ScaleMode.FILL,
                    ViewportRect(-160f, 0f, 1440f, 720f)
                ),
                GoldenVector(
                    "p-1920x1080",
                    1920 to 1080,
                    1080 to 2400,
                    ScaleMode.FILL,
                    ViewportRect(0f, -1593.3333f, 1920f, 2673.3333f)
                ),
                GoldenVector(
                    "l-1920x1080",
                    1920 to 1080,
                    2400 to 1080,
                    ScaleMode.FILL,
                    ViewportRect(-240f, 0f, 2160f, 1080f)
                )
            )
        baseVectors.forEach { vector ->
            verifyGoldenVector(vector)
            verifyGoldenVector(vector.copy(label = "${vector.label}-crop", scaleMode = ScaleMode.CROP))
        }
    }

    @Test
    fun exactAspectMatchProducesIdenticalBoundsAcrossAllScaleModes() {
        val visibleRect = ViewportRect(0f, 0f, 1280f, 720f)
        ScaleMode.entries.forEach { mode ->
            val drawn = TransformCalculator.calculateDrawnRect(visibleRect, 1920, 1080, mode)
            assertRectEquals("exact-aspect-$mode", visibleRect, drawn)
        }
    }

    @Test
    fun shiftedAndInsetVisibleRectPreservesDrawnRectCentering() {
        val fullVisible = ViewportRect(0f, 0f, 1280f, 720f)
        val actionStripInsetVisible = ViewportRect(140f, 24f, 1240f, 704f)
        val phoneDimensions = listOf(1080 to 2400, 2400 to 1080)

        phoneDimensions.forEach { (sourceW, sourceH) ->
            ScaleMode.entries.forEach { mode ->
                val fullDrawn = TransformCalculator.calculateDrawnRect(fullVisible, sourceW, sourceH, mode)
                val insetDrawn =
                    TransformCalculator.calculateDrawnRect(actionStripInsetVisible, sourceW, sourceH, mode)

                assertCenteredInside(actionStripInsetVisible, insetDrawn, "$mode-${sourceW}x$sourceH")
                assertAspectMatches(sourceW, sourceH, insetDrawn, "$mode-${sourceW}x$sourceH")

                val fullCenterX = (fullDrawn.left + fullDrawn.right) * HALF
                val insetCenterX = (insetDrawn.left + insetDrawn.right) * HALF
                // ActionStrip shifts visible center from 640 to (140 + 1240) / 2 = 690 (+50px).
                assertEquals(50f, insetCenterX - fullCenterX, EPSILON)
            }
        }
    }

    @Test
    fun propertyFitDrawnRectAlwaysContainedInVisibleRectAndPreservesAspect() {
        val rng = Random(SEED_FIT)
        repeat(PROPERTY_ITERATIONS) { iteration ->
            val surfaceW = rng.nextInt(320, 3841)
            val surfaceH = rng.nextInt(240, 2161)
            val visibleRect = randomVisibleRect(rng, surfaceW, surfaceH)
            val sourceW = rng.nextInt(240, 3201)
            val sourceH = rng.nextInt(240, 3201)

            val drawn = TransformCalculator.calculateDrawnRect(visibleRect, sourceW, sourceH, ScaleMode.FIT)
            val tag = "fit-iter-$iteration"

            assertFiniteRect(drawn, tag)
            assertTrue("$tag left out of bounds", drawn.left >= visibleRect.left - EPSILON)
            assertTrue("$tag top out of bounds", drawn.top >= visibleRect.top - EPSILON)
            assertTrue("$tag right out of bounds", drawn.right <= visibleRect.right + EPSILON)
            assertTrue("$tag bottom out of bounds", drawn.bottom <= visibleRect.bottom + EPSILON)
            assertCenteredInside(visibleRect, drawn, tag)
            assertAspectMatches(sourceW, sourceH, drawn, tag)
        }
    }

    @Test
    fun propertyFillAndCropAlwaysCoverVisibleRectAndPreserveAspect() {
        val rng = Random(SEED_FILL_CROP)
        repeat(PROPERTY_ITERATIONS) { iteration ->
            val surfaceW = rng.nextInt(320, 3841)
            val surfaceH = rng.nextInt(240, 2161)
            val visibleRect = randomVisibleRect(rng, surfaceW, surfaceH)
            val sourceW = rng.nextInt(240, 3201)
            val sourceH = rng.nextInt(240, 3201)

            val fillDrawn = TransformCalculator.calculateDrawnRect(visibleRect, sourceW, sourceH, ScaleMode.FILL)
            val cropDrawn = TransformCalculator.calculateDrawnRect(visibleRect, sourceW, sourceH, ScaleMode.CROP)
            val tag = "fill-crop-iter-$iteration"

            assertFiniteRect(fillDrawn, tag)
            assertRectEquals("$tag-fill-eq-crop", fillDrawn, cropDrawn)
            assertTrue("$tag left does not cover", fillDrawn.left <= visibleRect.left + EPSILON)
            assertTrue("$tag top does not cover", fillDrawn.top <= visibleRect.top + EPSILON)
            assertTrue("$tag right does not cover", fillDrawn.right >= visibleRect.right - EPSILON)
            assertTrue("$tag bottom does not cover", fillDrawn.bottom >= visibleRect.bottom - EPSILON)
            assertCenteredInside(visibleRect, fillDrawn, tag)
            assertAspectMatches(sourceW, sourceH, fillDrawn, tag)
        }
    }

    @Test
    fun zeroAndNegativeDimensionsHandledSafelyWithoutNaN() {
        val degenerateVisible =
            listOf(
                ViewportRect(10f, 20f, 10f, 400f),
                ViewportRect(10f, 20f, 400f, 20f),
                ViewportRect(200f, 100f, 50f, 300f),
                ViewportRect(10f, 300f, 400f, 100f)
            )
        degenerateVisible.forEach { rect ->
            ScaleMode.entries.forEach { mode ->
                val drawn = TransformCalculator.calculateDrawnRect(rect, 1080, 2400, mode)
                assertFiniteRect(drawn, "degenerate-visible-$mode")
                assertEquals(ViewportRect(rect.left, rect.top, rect.left, rect.top), drawn)
            }
        }

        val validVisible = ViewportRect(80f, 0f, 1280f, 720f)
        val degenerateSources = listOf(0 to 2400, 1080 to 0, -1080 to 2400, 1080 to -2400, 0 to 0)
        degenerateSources.forEach { (sourceW, sourceH) ->
            ScaleMode.entries.forEach { mode ->
                val snapshot =
                    TransformCalculator.calculateSnapshot(1280, 720, validVisible, sourceW, sourceH, mode)
                assertFiniteRect(snapshot.drawnRect, "degenerate-source-${sourceW}x$sourceH-$mode")
                assertEquals(validVisible, snapshot.drawnRect)
            }
        }
    }

    @Test
    fun snapshotRecomputesDeterministicallyAcrossScaleModesAndVisibleAreaUpdates() {
        val fullVisible = ViewportRect(0f, 0f, 1280f, 720f)
        val insetVisible = ViewportRect(112f, 16f, 1264f, 704f)

        val fitFull = TransformCalculator.calculateSnapshot(1280, 720, fullVisible, 1080, 2400, ScaleMode.FIT)
        val fillInset = TransformCalculator.calculateSnapshot(1280, 720, insetVisible, 1080, 2400, ScaleMode.FILL)
        val cropInset = TransformCalculator.calculateSnapshot(1280, 720, insetVisible, 1080, 2400, ScaleMode.CROP)
        val fitFullAgain = TransformCalculator.calculateSnapshot(1280, 720, fullVisible, 1080, 2400, ScaleMode.FIT)

        assertEquals(fitFull, fitFullAgain)
        assertEquals(fillInset.drawnRect, cropInset.drawnRect)
        assertTrue(fitFull.drawnRect.width() < fillInset.drawnRect.width())
        assertEquals(ScaleMode.CROP, cropInset.scaleMode)
    }

    private fun verifyGoldenVector(vector: GoldenVector) {
        val (surfaceW, surfaceH) = vector.surface
        val (sourceW, sourceH) = vector.source
        val visibleRect = ViewportRect(0f, 0f, surfaceW.toFloat(), surfaceH.toFloat())
        val snapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = surfaceW,
                surfaceHeight = surfaceH,
                visibleRect = visibleRect,
                sourceWidth = sourceW,
                sourceHeight = sourceH,
                scaleMode = vector.scaleMode
            )
        assertRectEquals(vector.label, vector.expectedRect, snapshot.drawnRect)
    }

    private fun randomVisibleRect(rng: Random, surfaceW: Int, surfaceH: Int): ViewportRect {
        val left = rng.nextInt(0, surfaceW / 3).toFloat()
        val top = rng.nextInt(0, surfaceH / 3).toFloat()
        val right = rng.nextInt((surfaceW / 2).coerceAtLeast(left.toInt() + 16), surfaceW + 1).toFloat()
        val bottom = rng.nextInt((surfaceH / 2).coerceAtLeast(top.toInt() + 16), surfaceH + 1).toFloat()
        return ViewportRect(left, top, right, bottom)
    }

    private fun assertRectEquals(label: String, expected: ViewportRect, actual: ViewportRect) {
        assertEquals("$label left", expected.left, actual.left, EPSILON)
        assertEquals("$label top", expected.top, actual.top, EPSILON)
        assertEquals("$label right", expected.right, actual.right, EPSILON)
        assertEquals("$label bottom", expected.bottom, actual.bottom, EPSILON)
    }

    private fun assertFiniteRect(rect: ViewportRect, label: String) {
        assertFalse("$label left NaN", rect.left.isNaN())
        assertFalse("$label top NaN", rect.top.isNaN())
        assertFalse("$label right NaN", rect.right.isNaN())
        assertFalse("$label bottom NaN", rect.bottom.isNaN())
        assertTrue("$label left infinite", rect.left.isFinite())
        assertTrue("$label top infinite", rect.top.isFinite())
        assertTrue("$label right infinite", rect.right.isFinite())
        assertTrue("$label bottom infinite", rect.bottom.isFinite())
    }

    private fun assertCenteredInside(visibleRect: ViewportRect, drawnRect: ViewportRect, label: String) {
        val visibleCenterX = (visibleRect.left + visibleRect.right) * HALF
        val visibleCenterY = (visibleRect.top + visibleRect.bottom) * HALF
        val drawnCenterX = (drawnRect.left + drawnRect.right) * HALF
        val drawnCenterY = (drawnRect.top + drawnRect.bottom) * HALF
        assertEquals("$label centerX", visibleCenterX, drawnCenterX, EPSILON)
        assertEquals("$label centerY", visibleCenterY, drawnCenterY, EPSILON)
    }

    private fun assertAspectMatches(sourceW: Int, sourceH: Int, drawnRect: ViewportRect, label: String) {
        val expectedAspect = sourceW.toFloat() / sourceH.toFloat()
        val actualAspect = drawnRect.width() / drawnRect.height()
        val relativeError = abs(actualAspect - expectedAspect) / expectedAspect
        assertTrue("$label aspect mismatch: expected=$expectedAspect actual=$actualAspect", relativeError < ASPECT_TOL)
    }

    private companion object {
        const val EPSILON = 0.01f
        const val ASPECT_TOL = 0.001f
        const val HALF = 0.5f
        const val PROPERTY_ITERATIONS = 150
        const val SEED_FIT = 20261116
        const val SEED_FILL_CROP = 20261117
    }
}
