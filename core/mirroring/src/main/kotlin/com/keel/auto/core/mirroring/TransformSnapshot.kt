package com.keel.auto.core.mirroring

/** Scaling mode applied by GlMirrorRenderer when mapping phone display to CarSurface. */
enum class ScaleMode {
    FIT,
    FILL,
    CROP
}

/** Pure JVM-safe rectangle representing surface bounds in car display pixels. */
data class ViewportRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun width(): Float = right - left

    fun height(): Float = bottom - top

    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom
}

/** Immutable geometry snapshot published by GlMirrorRenderer for inverse touch mapping. */
data class TransformSnapshot(
    val carSurfaceWidth: Int,
    val carSurfaceHeight: Int,
    val visibleRect: ViewportRect,
    val drawnRect: ViewportRect,
    val phoneWidth: Int,
    val phoneHeight: Int,
    val scaleMode: ScaleMode,
    val rotationDegrees: Int = 0,
    val cropTopFraction: Float = 0f,
    val cropBottomFraction: Float = 0f,
    val cropLeftFraction: Float = 0f,
    val cropRightFraction: Float = 0f
)
