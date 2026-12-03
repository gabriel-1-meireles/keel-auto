package com.keel.auto.core.mirroring

import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Golden-vector and property-based invariant tests for [CaptureDimensions].
 *
 * @invariant INV-MIR-06 CaptureDimensions caps the capture longest side at 1920px (even-aligned)
 *     while preserving aspect ratio and positive densityDpi across display size updates.
 */
class CaptureDimensionsTest {
    private data class GoldenVector(
        val label: String,
        val displayWidth: Int,
        val displayHeight: Int,
        val densityDpi: Int,
        val maxDimension: Int = CaptureDimensions.DEFAULT_MAX_DIMENSION,
        val expected: CaptureSize
    )

    @Test
    fun goldenVectorsDownscaleLargePhoneDisplaysToMaxDimension() {
        val vectors =
            listOf(
                GoldenVector("1080x2400", 1080, 2400, 420, expected = CaptureSize(864, 1920, 336)),
                GoldenVector("2400x1080", 2400, 1080, 420, expected = CaptureSize(1920, 864, 336)),
                GoldenVector("1440x3200", 1440, 3200, 560, expected = CaptureSize(864, 1920, 336)),
                GoldenVector("3200x1440", 3200, 1440, 560, expected = CaptureSize(1920, 864, 336))
            )
        vectors.forEach { vector ->
            val actual =
                CaptureDimensions.compute(
                    displayWidth = vector.displayWidth,
                    displayHeight = vector.displayHeight,
                    densityDpi = vector.densityDpi,
                    maxDimension = vector.maxDimension
                )
            assertEquals(vector.label, vector.expected, actual)
        }
    }

    @Test
    fun goldenVectorsPreserveDisplaysAtOrBelowMaxDimension() {
        val vectors =
            listOf(
                GoldenVector("1280x720", 1280, 720, 320, expected = CaptureSize(1280, 720, 320)),
                GoldenVector("800x480", 800, 480, 240, expected = CaptureSize(800, 480, 240)),
                GoldenVector("1920x1080", 1920, 1080, 400, expected = CaptureSize(1920, 1080, 400)),
                GoldenVector("1080x1920", 1080, 1920, 400, expected = CaptureSize(1080, 1920, 400))
            )
        vectors.forEach { vector ->
            val actual = CaptureDimensions.compute(vector.displayWidth, vector.displayHeight, vector.densityDpi)
            assertEquals(vector.label, vector.expected, actual)
        }
    }

    @Test
    fun goldenVectorsAlignOddDimensionsToEvenBounds() {
        val vectors =
            listOf(
                GoldenVector("odd-below-max", 1081, 1919, 400, expected = CaptureSize(1080, 1918, 400)),
                GoldenVector("odd-scaled-portrait", 1079, 2400, 420, expected = CaptureSize(862, 1920, 336)),
                GoldenVector("odd-scaled-landscape", 2400, 1079, 420, expected = CaptureSize(1920, 862, 336)),
                GoldenVector("min-odd-1x1", 1, 1, 160, expected = CaptureSize(2, 2, 160)),
                GoldenVector("small-odd-3x5", 3, 5, 160, expected = CaptureSize(2, 4, 160)),
                GoldenVector(
                    "odd-custom-max",
                    1280,
                    720,
                    320,
                    maxDimension = 1001,
                    expected = CaptureSize(1000, 562, 250)
                )
            )
        vectors.forEach { vector ->
            val actual =
                CaptureDimensions.compute(
                    displayWidth = vector.displayWidth,
                    displayHeight = vector.displayHeight,
                    densityDpi = vector.densityDpi,
                    maxDimension = vector.maxDimension
                )
            assertEquals(vector.label, vector.expected, actual)
        }
    }

    @Test
    fun zeroAndNegativeEdgeCasesClampSafely() {
        assertEquals(CaptureSize(2, 2, 420), CaptureDimensions.compute(0, 2400, 420))
        assertEquals(CaptureSize(2, 2, 420), CaptureDimensions.compute(1080, 0, 420))
        assertEquals(CaptureSize(2, 2, 420), CaptureDimensions.compute(-1080, 2400, 420))
        assertEquals(CaptureSize(2, 2, 420), CaptureDimensions.compute(1080, -2400, 420))
        assertEquals(CaptureSize(2, 2, 1), CaptureDimensions.compute(0, 0, 0))
        assertEquals(CaptureSize(864, 1920, 1), CaptureDimensions.compute(1080, 2400, -10))
        assertEquals(CaptureSize(2, 2, 320), CaptureDimensions.compute(1080, 2400, 320, maxDimension = 1))
        assertEquals(CaptureSize(2, 2, 320), CaptureDimensions.compute(1080, 2400, 320, maxDimension = 0))
        assertEquals(CaptureSize(2, 2, 320), CaptureDimensions.compute(1080, 2400, 320, maxDimension = -100))
    }

    @Test
    fun computeForTargetSizesDynamicallyWithinBoundsAndFallsBackOnNonPositiveTargets() {
        assertEquals(1280, CaptureDimensions.MIN_DYNAMIC_MAX_DIMENSION)
        assertEquals(1920, CaptureDimensions.DEFAULT_MAX_DIMENSION)

        // target 800x480 -> effectiveMax = max(800 * 2, 1280) = 1600
        assertEquals(
            CaptureSize(720, 1600, 280),
            CaptureDimensions.computeForTarget(1080, 2400, 420, targetWidth = 800, targetHeight = 480)
        )
        // target 400x300 -> floors at MIN_DYNAMIC_MAX_DIMENSION = 1280
        assertEquals(
            CaptureSize(576, 1280, 224),
            CaptureDimensions.computeForTarget(1080, 2400, 420, targetWidth = 400, targetHeight = 300)
        )
        // target 1816x696 (BMW G20) -> 1816 * 2 = 3632, capped at DEFAULT_MAX_DIMENSION = 1920
        assertEquals(
            CaptureSize(864, 1920, 336),
            CaptureDimensions.computeForTarget(1080, 2400, 420, targetWidth = 1816, targetHeight = 696)
        )
        // non-positive target falls back to DEFAULT_MAX_DIMENSION = 1920
        val expectedFallback = CaptureSize(864, 1920, 336)
        assertEquals(expectedFallback, CaptureDimensions.computeForTarget(1080, 2400, 420, 0, 480))
        assertEquals(expectedFallback, CaptureDimensions.computeForTarget(1080, 2400, 420, 800, 0))
        assertEquals(expectedFallback, CaptureDimensions.computeForTarget(1080, 2400, 420, -800, 480))
        assertEquals(expectedFallback, CaptureDimensions.computeForTarget(1080, 2400, 420, 0, -1))
    }

    @Test
    fun computeForQualityAdaptsResolutionForBalancedSharpnessAndThermalCap() {
        // BALANCED on 800x480 -> 1.0x with floor 960px (saves >64% pixels vs legacy 1600px)
        assertEquals(
            CaptureSize(432, 960, 168),
            CaptureDimensions.computeForQuality(
                displayWidth = 1080,
                displayHeight = 2400,
                densityDpi = 420,
                targetWidth = 800,
                targetHeight = 480,
                quality = MirrorRenderQuality.BALANCED
            )
        )
        // BALANCED on 1280x720 -> 1.0x = 1280px
        assertEquals(
            CaptureSize(576, 1280, 224),
            CaptureDimensions.computeForQuality(
                displayWidth = 1080,
                displayHeight = 2400,
                densityDpi = 420,
                targetWidth = 1280,
                targetHeight = 720,
                quality = MirrorRenderQuality.BALANCED
            )
        )
        // HIGH_SHARPNESS on 800x480 -> 1.5x = 1200, floored at 1280px
        assertEquals(
            CaptureSize(576, 1280, 224),
            CaptureDimensions.computeForQuality(
                displayWidth = 1080,
                displayHeight = 2400,
                densityDpi = 420,
                targetWidth = 800,
                targetHeight = 480,
                quality = MirrorRenderQuality.HIGH_SHARPNESS
            )
        )
        // HIGH_SHARPNESS on 1280x720 -> 1.5x = 1920px
        assertEquals(
            CaptureSize(864, 1920, 336),
            CaptureDimensions.computeForQuality(
                displayWidth = 1080,
                displayHeight = 2400,
                densityDpi = 420,
                targetWidth = 1280,
                targetHeight = 720,
                quality = MirrorRenderQuality.HIGH_SHARPNESS
            )
        )
        // Thermal MODERATE+ caps HIGH_SHARPNESS on 1280x720 and 1816x696 to 1280px (1.0x)
        assertEquals(
            CaptureSize(576, 1280, 224),
            CaptureDimensions.computeForQuality(
                displayWidth = 1080,
                displayHeight = 2400,
                densityDpi = 420,
                targetWidth = 1816,
                targetHeight = 696,
                quality = MirrorRenderQuality.HIGH_SHARPNESS,
                thermalSevereOrModerate = true
            )
        )
    }

    @Test
    fun propertyBasedComputeForTargetPreservesDynamicBoundsEvenAlignmentAndAspect() {
        val rng = Random(SEED_TARGET_MAX)
        repeat(PROPERTY_ITERATIONS) { iteration ->
            val width = rng.nextInt(320, 3841)
            val height = rng.nextInt(320, 3841)
            val dpi = rng.nextInt(120, 641)
            val targetW = rng.nextInt(-100, 2201)
            val targetH = rng.nextInt(-100, 1401)
            val expectedMax =
                if (targetW > 0 && targetH > 0) {
                    max(max(targetW, targetH) * 2, CaptureDimensions.MIN_DYNAMIC_MAX_DIMENSION)
                        .coerceAtMost(CaptureDimensions.DEFAULT_MAX_DIMENSION)
                } else {
                    CaptureDimensions.DEFAULT_MAX_DIMENSION
                }
            val actual = CaptureDimensions.computeForTarget(width, height, dpi, targetW, targetH)
            assertCaptureInvariants(
                tag = "target-iter-$iteration-${width}x$height-to-${targetW}x$targetH",
                displayWidth = width,
                displayHeight = height,
                maxDimension = expectedMax,
                actual = actual
            )
        }
    }

    @Test
    fun propertyBasedDefaultCapPreservesAspectEvenAlignmentAndPositiveDpi() {
        val rng = Random(SEED_DEFAULT_MAX)
        repeat(PROPERTY_ITERATIONS) { iteration ->
            val width = rng.nextInt(240, 4321)
            val height = rng.nextInt(240, 4321)
            val dpi = rng.nextInt(120, 641)
            val actual = CaptureDimensions.compute(width, height, dpi)
            assertCaptureInvariants(
                tag = "default-iter-$iteration-${width}x$height",
                displayWidth = width,
                displayHeight = height,
                maxDimension = CaptureDimensions.DEFAULT_MAX_DIMENSION,
                actual = actual
            )
        }
    }

    @Test
    fun propertyBasedCustomMaxDimensionRespectsBoundsEvenAlignmentAndDpi() {
        val rng = Random(SEED_CUSTOM_MAX)
        repeat(PROPERTY_ITERATIONS) { iteration ->
            val width = rng.nextInt(320, 3841)
            val height = rng.nextInt(320, 3841)
            val dpi = rng.nextInt(0, 641)
            val maxDim = rng.nextInt(480, 2561)
            val actual = CaptureDimensions.compute(width, height, dpi, maxDim)
            assertCaptureInvariants(
                tag = "custom-iter-$iteration-${width}x$height-max-$maxDim",
                displayWidth = width,
                displayHeight = height,
                maxDimension = maxDim,
                actual = actual
            )
        }
    }

    private fun assertCaptureInvariants(
        tag: String,
        displayWidth: Int,
        displayHeight: Int,
        maxDimension: Int,
        actual: CaptureSize
    ) {
        assertTrue("$tag width < MIN_DIMENSION", actual.width >= CaptureDimensions.MIN_DIMENSION)
        assertTrue("$tag height < MIN_DIMENSION", actual.height >= CaptureDimensions.MIN_DIMENSION)
        assertTrue("$tag longest side exceeds $maxDimension: $actual", max(actual.width, actual.height) <= maxDimension)
        assertEquals("$tag width must be even", 0, actual.width % 2)
        assertEquals("$tag height must be even", 0, actual.height % 2)
        assertTrue("$tag densityDpi must be positive", actual.densityDpi >= 1)

        val longest = max(displayWidth, displayHeight)
        val scale = if (longest <= maxDimension) 1.0 else maxDimension.toDouble() / longest.toDouble()
        assertTrue("$tag width rounding drift > 1.5px", abs(actual.width - displayWidth * scale) <= 1.5)
        assertTrue("$tag height rounding drift > 1.5px", abs(actual.height - displayHeight * scale) <= 1.5)

        val expectedAspect = displayWidth.toDouble() / displayHeight.toDouble()
        val actualAspect = actual.width.toDouble() / actual.height.toDouble()
        val relativeError = abs(actualAspect - expectedAspect) / expectedAspect
        assertTrue(
            "$tag aspect mismatch: expected=$expectedAspect actual=$actualAspect relErr=$relativeError",
            relativeError <= ASPECT_TOLERANCE
        )
    }

    private companion object {
        const val PROPERTY_ITERATIONS = 150
        const val SEED_DEFAULT_MAX = 20261116
        const val SEED_CUSTOM_MAX = 20261117
        const val SEED_TARGET_MAX = 20261118
        const val ASPECT_TOLERANCE = 0.025
    }
}
