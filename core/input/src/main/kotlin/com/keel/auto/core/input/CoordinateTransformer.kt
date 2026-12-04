package com.keel.auto.core.input

import com.keel.auto.core.mirroring.ScaleMode
import com.keel.auto.core.mirroring.TransformSnapshot
import kotlin.math.hypot
import kotlin.math.roundToLong

/** Mapped coordinate in physical phone screen space. */
data class PhonePoint(val x: Float, val y: Float)

/** Clamped start/end swipe path in physical phone screen space. */
data class SwipeSegment(val startX: Float, val startY: Float, val endX: Float, val endY: Float)

/** Mapped momentum fling swipe segment and duration in physical phone screen space. */
data class FlingSwipe(val segment: SwipeSegment, val durationMs: Long)

/** Converts Android Auto surface coordinates, scroll deltas, and fling velocities back to physical phone space. */
object CoordinateTransformer {
    const val DEFAULT_EDGE_MARGIN_PX = 24f
    const val MIN_FLING_VELOCITY_PX_PER_SEC = 280f
    const val MIN_FLING_DURATION_MS = 75L
    const val MAX_FLING_DURATION_MS = 160L
    private const val FLING_DISPLACEMENT_TIME_SEC = 0.22f
    private const val MAX_FLING_TRAVEL_FRACTION = 0.45f
    private const val FAST_FLING_VELOCITY_REF = 2400f
    private const val FULL_CIRCLE = 360
    private const val ROTATION_90 = 90
    private const val ROTATION_180 = 180
    private const val ROTATION_270 = 270

    fun carToPhone(carX: Float, carY: Float, snapshot: TransformSnapshot): PhonePoint? = carToPhone(
        carX = carX,
        carY = carY,
        snapshot = snapshot,
        targetPhoneWidth = snapshot.phoneWidth,
        targetPhoneHeight = snapshot.phoneHeight
    )

    fun carToPhone(
        carX: Float,
        carY: Float,
        snapshot: TransformSnapshot,
        targetPhoneWidth: Int,
        targetPhoneHeight: Int
    ): PhonePoint? {
        val drawnWidth = snapshot.drawnRect.width()
        val drawnHeight = snapshot.drawnRect.height()
        val invalidGeometry =
            targetPhoneWidth <= 0 ||
                targetPhoneHeight <= 0 ||
                drawnWidth <= 0f ||
                drawnHeight <= 0f
        val letterboxTap =
            snapshot.scaleMode == ScaleMode.FIT &&
                !snapshot.drawnRect.contains(carX, carY)
        if (invalidGeometry || letterboxTap) return null

        val rawU = (carX - snapshot.drawnRect.left) / drawnWidth
        val rawV = (carY - snapshot.drawnRect.top) / drawnHeight
        val (unrotatedU, unrotatedV) = inverseRotateNormalized(rawU, rawV, snapshot.rotationDegrees)
        val phoneU = mapCroppedAxis(unrotatedU, snapshot.cropLeftFraction, snapshot.cropRightFraction)
        val phoneV = mapCroppedAxis(unrotatedV, snapshot.cropTopFraction, snapshot.cropBottomFraction)
        val maxPhoneX = (targetPhoneWidth - 1).coerceAtLeast(0).toFloat()
        val maxPhoneY = (targetPhoneHeight - 1).coerceAtLeast(0).toFloat()

        return PhonePoint(
            x = (phoneU * targetPhoneWidth).coerceIn(0f, maxPhoneX),
            y = (phoneV * targetPhoneHeight).coerceIn(0f, maxPhoneY)
        )
    }

    /**
     * Converts car-space scroll deltas into a safe, margin-clamped [SwipeSegment] in phone pixels.
     * In Android GestureDetector.onScroll convention, positive distanceX/Y means content scrolls
     * forward (finger moves opposite), so swipe direction defaults to (-dx, -dy) when not inverted.
     */
    @Suppress("LongParameterList")
    fun mapScrollDelta(
        accDx: Float,
        accDy: Float,
        snapshot: TransformSnapshot,
        targetPhoneWidth: Int,
        targetPhoneHeight: Int,
        anchor: PhonePoint? = null,
        edgeMarginPx: Float = DEFAULT_EDGE_MARGIN_PX,
        invertDirection: Boolean = false
    ): SwipeSegment? {
        val drawnWidth = snapshot.drawnRect.width()
        val drawnHeight = snapshot.drawnRect.height()
        if (!hasValidBounds(targetPhoneWidth, targetPhoneHeight, drawnWidth, drawnHeight)) {
            return null
        }
        val sign = if (invertDirection) 1f else -1f
        val (deltaPhoneX, deltaPhoneY) =
            mapDeltaToPhone(accDx * sign, accDy * sign, snapshot, targetPhoneWidth, targetPhoneHeight)

        val start = clampPointToSafeArea(
            point = anchor ?: PhonePoint(targetPhoneWidth / 2f, targetPhoneHeight / 2f),
            width = targetPhoneWidth,
            height = targetPhoneHeight,
            marginPx = edgeMarginPx
        )
        val end = clampPointToSafeArea(
            point = PhonePoint(start.x + deltaPhoneX, start.y + deltaPhoneY),
            width = targetPhoneWidth,
            height = targetPhoneHeight,
            marginPx = edgeMarginPx
        )
        return SwipeSegment(start.x, start.y, end.x, end.y)
    }

    /**
     * Converts car-space fling velocities (`px/sec`) into a fast momentum [FlingSwipe] in phone pixels,
     * returning `null` when geometry is invalid or velocity is below [MIN_FLING_VELOCITY_PX_PER_SEC].
     */
    @Suppress("LongParameterList")
    fun mapFlingVelocity(
        velocityX: Float,
        velocityY: Float,
        snapshot: TransformSnapshot,
        targetPhoneWidth: Int,
        targetPhoneHeight: Int,
        anchor: PhonePoint? = null,
        edgeMarginPx: Float = DEFAULT_EDGE_MARGIN_PX
    ): FlingSwipe? {
        val drawnWidth = snapshot.drawnRect.width()
        val drawnHeight = snapshot.drawnRect.height()
        val speed = if (velocityX.isFinite() && velocityY.isFinite()) hypot(velocityX, velocityY) else 0f
        if (!hasValidBounds(targetPhoneWidth, targetPhoneHeight, drawnWidth, drawnHeight) ||
            speed < MIN_FLING_VELOCITY_PX_PER_SEC
        ) {
            return null
        }
        val (rawDx, rawDy) =
            mapDeltaToPhone(
                dx = velocityX * FLING_DISPLACEMENT_TIME_SEC,
                dy = velocityY * FLING_DISPLACEMENT_TIME_SEC,
                snapshot = snapshot,
                targetPhoneWidth = targetPhoneWidth,
                targetPhoneHeight = targetPhoneHeight
            )
        val maxTravelX = targetPhoneWidth * MAX_FLING_TRAVEL_FRACTION
        val maxTravelY = targetPhoneHeight * MAX_FLING_TRAVEL_FRACTION
        val clampedDx = rawDx.coerceIn(-maxTravelX, maxTravelX)
        val clampedDy = rawDy.coerceIn(-maxTravelY, maxTravelY)

        val start = clampPointToSafeArea(
            point = anchor ?: PhonePoint(targetPhoneWidth / 2f, targetPhoneHeight / 2f),
            width = targetPhoneWidth,
            height = targetPhoneHeight,
            marginPx = edgeMarginPx
        )
        val end = clampPointToSafeArea(
            point = PhonePoint(start.x + clampedDx, start.y + clampedDy),
            width = targetPhoneWidth,
            height = targetPhoneHeight,
            marginPx = edgeMarginPx
        )
        val speedRatio = (speed / FAST_FLING_VELOCITY_REF).coerceIn(0f, 1f)
        val durationMs =
            (MAX_FLING_DURATION_MS - (MAX_FLING_DURATION_MS - MIN_FLING_DURATION_MS) * speedRatio)
                .roundToLong()
                .coerceIn(MIN_FLING_DURATION_MS, MAX_FLING_DURATION_MS)
        return FlingSwipe(SwipeSegment(start.x, start.y, end.x, end.y), durationMs)
    }

    fun clampPointToSafeArea(
        point: PhonePoint,
        width: Int,
        height: Int,
        marginPx: Float = DEFAULT_EDGE_MARGIN_PX
    ): PhonePoint {
        val safeMaxX = (width - 1).coerceAtLeast(0).toFloat()
        val safeMaxY = (height - 1).coerceAtLeast(0).toFloat()
        val effectiveMarginX = marginPx.coerceIn(0f, safeMaxX / 2f)
        val effectiveMarginY = marginPx.coerceIn(0f, safeMaxY / 2f)
        return PhonePoint(
            x = point.x.coerceIn(effectiveMarginX, safeMaxX - effectiveMarginX),
            y = point.y.coerceIn(effectiveMarginY, safeMaxY - effectiveMarginY)
        )
    }

    /** Converts a car-space displacement vector `(dx, dy)` into target phone/viewport pixel deltas. */
    fun mapDeltaToPhone(
        dx: Float,
        dy: Float,
        snapshot: TransformSnapshot,
        targetPhoneWidth: Int,
        targetPhoneHeight: Int
    ): Pair<Float, Float> {
        val drawnWidth = snapshot.drawnRect.width()
        val drawnHeight = snapshot.drawnRect.height()
        if (!hasValidBounds(targetPhoneWidth, targetPhoneHeight, drawnWidth, drawnHeight)) {
            return 0f to 0f
        }
        val du = dx / drawnWidth
        val dv = dy / drawnHeight
        val (unrotatedDu, unrotatedDv) = inverseRotateVector(du, dv, snapshot.rotationDegrees)
        val spanU = (1f - snapshot.cropLeftFraction - snapshot.cropRightFraction).coerceIn(0.1f, 1f)
        val spanV = (1f - snapshot.cropTopFraction - snapshot.cropBottomFraction).coerceIn(0.1f, 1f)
        return (unrotatedDu * spanU * targetPhoneWidth) to (unrotatedDv * spanV * targetPhoneHeight)
    }

    private fun inverseRotateNormalized(u: Float, v: Float, rotationDegrees: Int): Pair<Float, Float> =
        when (((rotationDegrees % FULL_CIRCLE) + FULL_CIRCLE) % FULL_CIRCLE) {
            ROTATION_90 -> v to (1f - u)
            ROTATION_180 -> (1f - u) to (1f - v)
            ROTATION_270 -> (1f - v) to u
            else -> u to v
        }

    private fun inverseRotateVector(du: Float, dv: Float, rotationDegrees: Int): Pair<Float, Float> =
        when (((rotationDegrees % FULL_CIRCLE) + FULL_CIRCLE) % FULL_CIRCLE) {
            ROTATION_90 -> dv to -du
            ROTATION_180 -> -du to -dv
            ROTATION_270 -> -dv to du
            else -> du to dv
        }

    private fun mapCroppedAxis(coord: Float, startInset: Float, endInset: Float): Float {
        val span = (1f - startInset - endInset).coerceIn(0.1f, 1f)
        return startInset + coord * span
    }

    private fun hasValidBounds(targetWidth: Int, targetHeight: Int, drawnWidth: Float, drawnHeight: Float): Boolean {
        val validTarget = targetWidth > 0 && targetHeight > 0
        val validDrawn = drawnWidth > 0f && drawnHeight > 0f
        return validTarget && validDrawn
    }
}
