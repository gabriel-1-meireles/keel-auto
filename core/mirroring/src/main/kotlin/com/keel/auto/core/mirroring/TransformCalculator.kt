package com.keel.auto.core.mirroring

import kotlin.math.roundToInt

/**
 * Pure JVM-safe geometry calculator for mapping phone display bounds into a car visible viewport
 * according to docs/RENDERING_AND_INPUT_SPEC.md section 1.3, including UV crop, rotation, and overscan.
 */
object TransformCalculator {
    private const val HALF = 0.5f

    /** Computes the drawn rectangle inside [visibleRect] for [sourceWidth]x[sourceHeight] under [scaleMode]. */
    fun calculateDrawnRect(
        visibleRect: ViewportRect,
        sourceWidth: Int,
        sourceHeight: Int,
        scaleMode: ScaleMode
    ): ViewportRect {
        val visibleWidth = visibleRect.width()
        val visibleHeight = visibleRect.height()
        return when {
            visibleWidth <= 0f || visibleHeight <= 0f ->
                ViewportRect(
                    left = visibleRect.left,
                    top = visibleRect.top,
                    right = visibleRect.left,
                    bottom = visibleRect.top
                )

            sourceWidth <= 0 || sourceHeight <= 0 -> visibleRect

            else -> computeCenteredDrawnRect(visibleRect, sourceWidth, sourceHeight, scaleMode)
        }
    }

    /** Insets [visibleRect] by symmetric [overscan] fractions while guaranteeing a non-empty viewport. */
    fun applyOverscan(visibleRect: ViewportRect, overscan: MirrorOverscanMargins): ViewportRect {
        val safe = overscan.sanitized()
        val width = visibleRect.width()
        val height = visibleRect.height()
        val hasBounds = width > 0f && height > 0f
        val hasInset = safe.horizontalFraction > 0f || safe.verticalFraction > 0f
        if (!hasBounds || !hasInset) {
            return visibleRect
        }
        val insetX = width * safe.horizontalFraction
        val insetY = height * safe.verticalFraction
        val nextLeft = visibleRect.left + insetX
        val nextRight = visibleRect.right - insetX
        val nextTop = visibleRect.top + insetY
        val nextBottom = visibleRect.bottom - insetY
        return if (nextRight > nextLeft && nextBottom > nextTop) {
            ViewportRect(nextLeft, nextTop, nextRight, nextBottom)
        } else {
            visibleRect
        }
    }

    /** Builds an immutable [TransformSnapshot] for the provided car surface and source geometry. */
    @Suppress("LongParameterList")
    fun calculateSnapshot(
        surfaceWidth: Int,
        surfaceHeight: Int,
        visibleRect: ViewportRect,
        sourceWidth: Int,
        sourceHeight: Int,
        scaleMode: ScaleMode,
        rotation: MirrorRotation = MirrorRotation.DEG_0,
        cropInsets: MirrorCropInsets = MirrorCropInsets.NONE,
        overscan: MirrorOverscanMargins = MirrorOverscanMargins()
    ): TransformSnapshot {
        val safeCrop = cropInsets.sanitized()
        val effectiveVisible = applyOverscan(visibleRect, overscan)
        val (effectiveSourceW, effectiveSourceH) =
            computeEffectiveSourceDimensions(sourceWidth, sourceHeight, safeCrop, rotation)
        val drawnRect =
            calculateDrawnRect(
                visibleRect = effectiveVisible,
                sourceWidth = effectiveSourceW,
                sourceHeight = effectiveSourceH,
                scaleMode = scaleMode
            )
        return TransformSnapshot(
            carSurfaceWidth = surfaceWidth,
            carSurfaceHeight = surfaceHeight,
            visibleRect = effectiveVisible,
            drawnRect = drawnRect,
            phoneWidth = sourceWidth,
            phoneHeight = sourceHeight,
            scaleMode = scaleMode,
            rotationDegrees = rotation.degrees,
            cropTopFraction = safeCrop.topFraction,
            cropBottomFraction = safeCrop.bottomFraction,
            cropLeftFraction = safeCrop.leftFraction,
            cropRightFraction = safeCrop.rightFraction
        )
    }

    /** Clamps [rawRect] to [maxWidth]x[maxHeight] when dimensions are positive, or returns null if empty. */
    fun clampVisibleRect(rawRect: ViewportRect, maxWidth: Int, maxHeight: Int): ViewportRect? {
        val rawValid = rawRect.right > rawRect.left && rawRect.bottom > rawRect.top
        return when {
            !rawValid -> null
            maxWidth <= 0 || maxHeight <= 0 -> rawRect
            else -> {
                val cLeft = rawRect.left.coerceIn(0f, maxWidth.toFloat())
                val cTop = rawRect.top.coerceIn(0f, maxHeight.toFloat())
                val cRight = rawRect.right.coerceIn(0f, maxWidth.toFloat())
                val cBottom = rawRect.bottom.coerceIn(0f, maxHeight.toFloat())
                if (cRight > cLeft && cBottom > cTop) {
                    ViewportRect(cLeft, cTop, cRight, cBottom)
                } else {
                    null
                }
            }
        }
    }

    private fun computeEffectiveSourceDimensions(
        sourceWidth: Int,
        sourceHeight: Int,
        crop: MirrorCropInsets,
        rotation: MirrorRotation
    ): Pair<Int, Int> {
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            return sourceWidth to sourceHeight
        }
        val croppedW = (sourceWidth * (1f - crop.leftFraction - crop.rightFraction)).roundToInt().coerceAtLeast(1)
        val croppedH = (sourceHeight * (1f - crop.topFraction - crop.bottomFraction)).roundToInt().coerceAtLeast(1)
        return if (rotation.swapsAxes()) croppedH to croppedW else croppedW to croppedH
    }

    private fun computeCenteredDrawnRect(
        visibleRect: ViewportRect,
        sourceWidth: Int,
        sourceHeight: Int,
        scaleMode: ScaleMode
    ): ViewportRect {
        val visibleWidth = visibleRect.width()
        val visibleHeight = visibleRect.height()
        val sourceAspect = sourceWidth.toFloat() / sourceHeight.toFloat()
        val visibleAspect = visibleWidth / visibleHeight
        val (drawnWidth, drawnHeight) =
            computeDrawnDimensions(
                visibleWidth = visibleWidth,
                visibleHeight = visibleHeight,
                sourceAspect = sourceAspect,
                visibleAspect = visibleAspect,
                scaleMode = scaleMode
            )
        val left = visibleRect.left + (visibleWidth - drawnWidth) * HALF
        val top = visibleRect.top + (visibleHeight - drawnHeight) * HALF
        return ViewportRect(
            left = left,
            top = top,
            right = left + drawnWidth,
            bottom = top + drawnHeight
        )
    }

    private fun computeDrawnDimensions(
        visibleWidth: Float,
        visibleHeight: Float,
        sourceAspect: Float,
        visibleAspect: Float,
        scaleMode: ScaleMode
    ): Pair<Float, Float> = when (scaleMode) {
        ScaleMode.FIT ->
            if (sourceAspect > visibleAspect) {
                visibleWidth to (visibleWidth / sourceAspect)
            } else {
                (visibleHeight * sourceAspect) to visibleHeight
            }

        ScaleMode.FILL, ScaleMode.CROP ->
            if (sourceAspect > visibleAspect) {
                (visibleHeight * sourceAspect) to visibleHeight
            } else {
                visibleWidth to (visibleWidth / sourceAspect)
            }
    }
}
