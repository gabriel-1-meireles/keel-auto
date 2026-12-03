package com.keel.auto.core.mirroring

import kotlin.math.max
import kotlin.math.roundToInt

/** Target capture dimensions and density for VirtualDisplay creation and resizing. */
data class CaptureSize(val width: Int, val height: Int, val densityDpi: Int)

/**
 * Pure JVM-safe calculator bounding VirtualDisplay capture dimensions to [DEFAULT_MAX_DIMENSION]
 * on the longest edge while preserving aspect ratio and even-pixel alignment.
 */
object CaptureDimensions {
    const val DEFAULT_MAX_DIMENSION = 1920
    const val MIN_DYNAMIC_MAX_DIMENSION = 1280
    const val MIN_BALANCED_MAX_DIMENSION = 960
    const val THERMAL_MAX_DIMENSION = 1280
    const val SHARP_SUPERSAMPLE_FACTOR = 1.5f
    const val MIN_DIMENSION = 2
    const val DEFAULT_DENSITY_DPI = 320

    @Suppress("LongParameterList")
    fun computeForQuality(
        displayWidth: Int,
        displayHeight: Int,
        densityDpi: Int,
        targetWidth: Int,
        targetHeight: Int,
        quality: MirrorRenderQuality,
        thermalSevereOrModerate: Boolean = false,
        maxDimension: Int = DEFAULT_MAX_DIMENSION
    ): CaptureSize {
        val boundedMax =
            if (thermalSevereOrModerate && maxDimension >= MIN_DIMENSION) {
                minOf(maxDimension, THERMAL_MAX_DIMENSION)
            } else {
                maxDimension
            }
        val effectiveMax =
            if (targetWidth > 0 && targetHeight > 0 && boundedMax >= MIN_DIMENSION) {
                val targetMax = max(targetWidth, targetHeight)
                val desiredMax =
                    if (thermalSevereOrModerate || quality == MirrorRenderQuality.BALANCED) {
                        max(targetMax, MIN_BALANCED_MAX_DIMENSION)
                    } else {
                        max((targetMax * SHARP_SUPERSAMPLE_FACTOR).roundToInt(), MIN_DYNAMIC_MAX_DIMENSION)
                    }
                desiredMax.coerceIn(MIN_DIMENSION, boundedMax)
            } else {
                boundedMax
            }
        return compute(displayWidth, displayHeight, densityDpi, effectiveMax)
    }

    @Suppress("LongParameterList")
    fun computeForTarget(
        displayWidth: Int,
        displayHeight: Int,
        densityDpi: Int,
        targetWidth: Int,
        targetHeight: Int,
        maxDimension: Int = DEFAULT_MAX_DIMENSION
    ): CaptureSize {
        val effectiveMax =
            if (targetWidth > 0 && targetHeight > 0 && maxDimension >= MIN_DIMENSION) {
                max(max(targetWidth, targetHeight) * 2, MIN_DYNAMIC_MAX_DIMENSION)
                    .coerceIn(MIN_DIMENSION, maxDimension)
            } else {
                maxDimension
            }
        return compute(displayWidth, displayHeight, densityDpi, effectiveMax)
    }

    fun compute(
        displayWidth: Int,
        displayHeight: Int,
        densityDpi: Int,
        maxDimension: Int = DEFAULT_MAX_DIMENSION
    ): CaptureSize {
        val safeDpi = densityDpi.coerceAtLeast(1)
        if (displayWidth <= 0 || displayHeight <= 0 || maxDimension < MIN_DIMENSION) {
            return CaptureSize(MIN_DIMENSION, MIN_DIMENSION, safeDpi)
        }
        val longest = max(displayWidth, displayHeight)
        return if (longest <= maxDimension) {
            CaptureSize(alignEven(displayWidth), alignEven(displayHeight), safeDpi)
        } else {
            val scale = maxDimension.toDouble() / longest.toDouble()
            CaptureSize(
                width = alignEven((displayWidth * scale).roundToInt()).coerceAtMost(maxDimension),
                height = alignEven((displayHeight * scale).roundToInt()).coerceAtMost(maxDimension),
                densityDpi = (safeDpi * scale).roundToInt().coerceAtLeast(1)
            )
        }
    }

    private fun alignEven(value: Int): Int {
        val clamped = value.coerceAtLeast(MIN_DIMENSION)
        return if (clamped % 2 == 0) clamped else clamped - 1
    }
}
