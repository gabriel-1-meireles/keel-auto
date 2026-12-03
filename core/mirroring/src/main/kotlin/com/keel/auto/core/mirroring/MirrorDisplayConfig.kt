package com.keel.auto.core.mirroring

/** Clockwise GL output rotation applied when rendering phone frames onto the car display. */
enum class MirrorRotation(val degrees: Int) {
    DEG_0(0),
    DEG_90(90),
    DEG_180(180),
    DEG_270(270);

    fun next(): MirrorRotation = entries[(ordinal + 1) % entries.size]

    fun swapsAxes(): Boolean = this == DEG_90 || this == DEG_270

    companion object {
        fun fromDegrees(degrees: Int): MirrorRotation {
            val normalized = ((degrees % FULL_CIRCLE) + FULL_CIRCLE) % FULL_CIRCLE
            return entries.firstOrNull { it.degrees == normalized } ?: DEG_0
        }

        private const val FULL_CIRCLE = 360
    }
}

/** Frame pacing cap for GlMirrorRenderer; lower caps reduce wireless encoding load and heat. */
enum class MirrorFpsCap(val fps: Int) {
    FPS_30(30),
    FPS_45(45),
    FPS_60(60);

    val frameIntervalNs: Long
        get() = NANOS_PER_SECOND / fps.toLong()

    fun next(): MirrorFpsCap = entries[(ordinal + 1) % entries.size]

    companion object {
        private const val NANOS_PER_SECOND = 1_000_000_000L

        fun fromFps(fps: Int): MirrorFpsCap = entries.firstOrNull { it.fps == fps } ?: FPS_60
    }
}

/** Android 14+ MediaProjection consent selection mode (full default display vs user-chosen single app). */
enum class MirrorCaptureMode {
    FULL_SCREEN,
    SINGLE_APP
}

/** Car display framing policy isolating content layout from Android Auto hover-bar auto-hide transitions. */
enum class MirrorViewportMode {
    /** Renders full-bleed across the entire CarSurface; shows a subtle corner Menu pill when AA bars hide. */
    FULL_SCREEN,

    /** Locks rendering inside Android Auto's stableArea; tapping outside stableArea wakes AA bars safely. */
    SAFE_AREA;

    fun next(): MirrorViewportMode = when (this) {
        FULL_SCREEN -> SAFE_AREA
        SAFE_AREA -> FULL_SCREEN
    }
}

/** Normalized UV crop insets (`0f..0.20f` per edge) trimmed from the source phone frame before scaling. */
data class MirrorCropInsets(
    val topFraction: Float = 0f,
    val bottomFraction: Float = 0f,
    val leftFraction: Float = 0f,
    val rightFraction: Float = 0f
) {
    fun sanitized(): MirrorCropInsets {
        val t = topFraction.coerceFiniteIn(0f, MAX_EDGE_CROP)
        val b = bottomFraction.coerceFiniteIn(0f, MAX_EDGE_CROP)
        val l = leftFraction.coerceFiniteIn(0f, MAX_EDGE_CROP)
        val r = rightFraction.coerceFiniteIn(0f, MAX_EDGE_CROP)
        return MirrorCropInsets(topFraction = t, bottomFraction = b, leftFraction = l, rightFraction = r)
    }

    fun isZero(): Boolean = topFraction == 0f && bottomFraction == 0f && leftFraction == 0f && rightFraction == 0f

    companion object {
        const val MAX_EDGE_CROP = 0.20f
        const val SYSTEM_BAR_TOP_CROP = 0.045f
        const val SYSTEM_BAR_BOTTOM_CROP = 0.035f

        val NONE = MirrorCropInsets()
        val SYSTEM_BARS = MirrorCropInsets(topFraction = SYSTEM_BAR_TOP_CROP, bottomFraction = SYSTEM_BAR_BOTTOM_CROP)
    }
}

/** Symmetric visible-area overscan calibration inset (`0..6%`) for OEM head units that clip screen edges. */
data class MirrorOverscanMargins(val horizontalFraction: Float = 0f, val verticalFraction: Float = 0f) {
    fun sanitized(): MirrorOverscanMargins = MirrorOverscanMargins(
        horizontalFraction = horizontalFraction.coerceFiniteIn(0f, MAX_OVERSCAN_FRACTION),
        verticalFraction = verticalFraction.coerceFiniteIn(0f, MAX_OVERSCAN_FRACTION)
    )

    val percent: Int
        get() = (maxOf(horizontalFraction, verticalFraction) * PERCENT_SCALE).toInt()

    companion object {
        const val MAX_OVERSCAN_FRACTION = 0.10f
        private const val PERCENT_SCALE = 100f
        private val CYCLE_PERCENTS = listOf(0, 2, 4, 6)

        fun fromPercent(percent: Int): MirrorOverscanMargins {
            val clamped = percent.coerceIn(0, (MAX_OVERSCAN_FRACTION * PERCENT_SCALE).toInt())
            val fraction = clamped / PERCENT_SCALE
            return MirrorOverscanMargins(horizontalFraction = fraction, verticalFraction = fraction)
        }

        fun nextPercent(currentPercent: Int): Int {
            val idx = CYCLE_PERCENTS.indexOfFirst { it >= currentPercent }
            return if (idx < 0 || idx == CYCLE_PERCENTS.lastIndex) {
                CYCLE_PERCENTS.first()
            } else {
                CYCLE_PERCENTS[idx + 1]
            }
        }
    }
}

/** Output luminance boost preset applied via gamma shadow-lift in OesMirrorGlProgram across all car modes. */
enum class MirrorBrightnessBoost(val percent: Int, val gammaInv: Float, val gain: Float) {
    NORMAL(0, 1.0f, 1.0f),
    BOOST_20(20, 0.85f, 1.04f),
    BOOST_40(40, 0.72f, 1.08f),
    BOOST_60(60, 0.62f, 1.12f);

    fun next(): MirrorBrightnessBoost = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromPercent(percent: Int): MirrorBrightnessBoost = entries.firstOrNull { it.percent == percent } ?: NORMAL
    }
}

/** Progressive thermal pressure tier reported by PowerManager.OnThermalStatusChangedListener. */
enum class MirrorThermalLevel {
    NONE,
    LIGHT,
    MODERATE_OR_HIGHER
}

/** Immutable rendering configuration applied on KeelGLThread for Phase 8 Mirroring Pro features. */
data class MirrorVisualConfig(
    val cropSystemBars: Boolean = false,
    val rotation: MirrorRotation = MirrorRotation.DEG_0,
    val overscan: MirrorOverscanMargins = MirrorOverscanMargins(),
    val nightFilterEnabled: Boolean = false,
    val carDarkModeActive: Boolean = false,
    val ambientPillarboxEnabled: Boolean = false,
    val privacyCurtainActive: Boolean = false,
    val fpsCap: MirrorFpsCap = MirrorFpsCap.FPS_60,
    val thermalEcoEnabled: Boolean = true,
    val thermalThrottled: Boolean = false,
    val thermalLevel: MirrorThermalLevel = MirrorThermalLevel.NONE,
    val idleCapturePacing: Boolean = false,
    val viewportMode: MirrorViewportMode = MirrorViewportMode.FULL_SCREEN,
    val brightnessBoost: MirrorBrightnessBoost = MirrorBrightnessBoost.NORMAL
) {
    fun effectiveCropInsets(): MirrorCropInsets =
        if (cropSystemBars) MirrorCropInsets.SYSTEM_BARS else MirrorCropInsets.NONE

    fun effectiveNightFilterStrength(): Float = if (nightFilterEnabled && carDarkModeActive) 1f else 0f

    fun effectiveThermalLevel(): MirrorThermalLevel {
        if (!thermalEcoEnabled) {
            return MirrorThermalLevel.NONE
        }
        val legacyLevel = if (thermalThrottled) MirrorThermalLevel.LIGHT else MirrorThermalLevel.NONE
        return if (thermalLevel.ordinal >= legacyLevel.ordinal) thermalLevel else legacyLevel
    }

    fun effectiveRenderQuality(requested: MirrorRenderQuality): MirrorRenderQuality =
        if (effectiveThermalLevel() != MirrorThermalLevel.NONE) {
            MirrorRenderQuality.BALANCED
        } else {
            requested
        }

    fun effectiveAmbientPillarboxEnabled(): Boolean =
        ambientPillarboxEnabled && effectiveThermalLevel() != MirrorThermalLevel.MODERATE_OR_HIGHER

    fun effectiveFpsCap(): MirrorFpsCap =
        if (effectiveThermalLevel() != MirrorThermalLevel.NONE && fpsCap.fps > MirrorFpsCap.FPS_30.fps) {
            MirrorFpsCap.FPS_30
        } else {
            fpsCap
        }
}

/** Transient expanding cyan ring rendered on CarSurface to confirm touch injection latency. */
internal data class TapRippleState(
    val active: Boolean = false,
    val normX: Float = 0.5f,
    val normY: Float = 0.5f,
    val startedAtNs: Long = 0L,
    val durationNs: Long = DEFAULT_DURATION_NS
) {
    fun progress(nowNs: Long): Float? {
        if (!active || durationNs <= 0L) return null
        val elapsed = nowNs - startedAtNs
        return if (elapsed < 0L || elapsed >= durationNs) {
            null
        } else {
            (elapsed.toFloat() / durationNs.toFloat()).coerceIn(0f, 1f)
        }
    }

    companion object {
        const val DEFAULT_DURATION_NS = 180_000_000L
    }
}

private fun Float.coerceFiniteIn(minValue: Float, maxValue: Float): Float =
    if (isFinite()) coerceIn(minValue, maxValue) else minValue
