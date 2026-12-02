package com.keel.auto

import android.os.Build
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Semantic status color palette extending Material 3 [ColorScheme] via DESIGN.md OKLCH tokens. */
@Suppress("LongParameterList")
@Immutable
data class KeelExtendedColors(
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val danger: Color,
    val onDanger: Color,
    val dangerContainer: Color,
    val onDangerContainer: Color
)

/** Standard 4dp/8dp spacing rhythm and 48dp touch floor from DESIGN.md and Material 3 ergonomics. */
object KeelSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val minTouch = 48.dp
}

/** Material 3 Expressive rounded shape scale aligned with DESIGN.md (`organic-soft`). */
val KeelShapes: Shapes =
    Shapes(
        extraSmall = RoundedCornerShape(8.dp),
        small = RoundedCornerShape(12.dp),
        medium = RoundedCornerShape(16.dp),
        large = RoundedCornerShape(20.dp),
        extraLarge = RoundedCornerShape(28.dp)
    )

/** Material 3 Expressive spring physics separating spatial transitions from non-overshooting effects. */
object KeelMotionSpecs {
    private const val SPATIAL_FAST_DAMPING = 0.86f
    private const val SPATIAL_FAST_STIFFNESS = 800f
    private const val SPATIAL_DEFAULT_DAMPING = 0.84f
    private const val SPATIAL_DEFAULT_STIFFNESS = 420f
    private const val SPATIAL_SLOW_DAMPING = 0.88f
    private const val SPATIAL_SLOW_STIFFNESS = 220f
    private const val EFFECT_FAST_STIFFNESS = 1400f
    private const val EFFECT_DEFAULT_STIFFNESS = 700f

    fun <T> spatialFast(): SpringSpec<T> =
        spring(dampingRatio = SPATIAL_FAST_DAMPING, stiffness = SPATIAL_FAST_STIFFNESS)

    fun <T> spatialDefault(): SpringSpec<T> =
        spring(dampingRatio = SPATIAL_DEFAULT_DAMPING, stiffness = SPATIAL_DEFAULT_STIFFNESS)

    fun <T> spatialSlow(): SpringSpec<T> =
        spring(dampingRatio = SPATIAL_SLOW_DAMPING, stiffness = SPATIAL_SLOW_STIFFNESS)

    fun <T> effectFast(): SpringSpec<T> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = EFFECT_FAST_STIFFNESS)

    fun <T> effectDefault(): SpringSpec<T> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = EFFECT_DEFAULT_STIFFNESS)
}

/** CompositionLocal accessors for extended theme tokens outside Material 3 [ColorScheme]. */
object KeelThemeDefaults {
    val colors: KeelExtendedColors
        @Composable get() = LocalKeelColors.current
}

/** Material 3 native typography scale (sp-only, 200% scaling resilient) paired with [tabularNums]. */
val KeelTypography: Typography =
    Typography(
        displaySmall = TextStyle(
            fontWeight = FontWeight.SemiBold,
            fontSize = 28.sp,
            lineHeight = 34.sp,
            letterSpacing = (-0.025).sp
        ),
        headlineMedium = TextStyle(
            fontWeight = FontWeight.SemiBold,
            fontSize = 24.sp,
            lineHeight = 30.sp,
            letterSpacing = (-0.02).sp
        ),
        headlineSmall = TextStyle(
            fontWeight = FontWeight.SemiBold,
            fontSize = 20.sp,
            lineHeight = 26.sp,
            letterSpacing = (-0.015).sp
        ),
        titleLarge = TextStyle(
            fontWeight = FontWeight.SemiBold,
            fontSize = 18.sp,
            lineHeight = 24.sp,
            letterSpacing = (-0.01).sp
        ),
        titleMedium = TextStyle(
            fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp,
            lineHeight = 22.sp,
            letterSpacing = 0.sp
        ),
        titleSmall = TextStyle(
            fontWeight = FontWeight.Medium,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            letterSpacing = 0.sp
        ),
        bodyLarge = TextStyle(
            fontWeight = FontWeight.Normal,
            fontSize = 16.sp,
            lineHeight = 24.sp,
            letterSpacing = 0.sp
        ),
        bodyMedium = TextStyle(
            fontWeight = FontWeight.Normal,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            letterSpacing = 0.sp
        ),
        bodySmall = TextStyle(
            fontWeight = FontWeight.Normal,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            letterSpacing = 0.1.sp
        ),
        labelLarge = TextStyle(
            fontWeight = FontWeight.Medium,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            letterSpacing = 0.1.sp
        ),
        labelMedium = TextStyle(
            fontWeight = FontWeight.Medium,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            letterSpacing = 0.3.sp
        ),
        labelSmall = TextStyle(
            fontWeight = FontWeight.Medium,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            letterSpacing = 0.4.sp
        )
    )

/** Applies OpenType tabular figures (`tnum`) for jitter-free KPIs, FPS, and counters. */
fun TextStyle.tabularNums(): TextStyle = copy(fontFeatureSettings = "tnum")

val LocalKeelColors = staticCompositionLocalOf { KeelDarkExtendedColors }

/**
 * Material 3 Expressive theme mapping DESIGN.md OKLCH tonal tokens (`light-dark-system`)
 * directly through [ColorSpaces.Oklab], with opt-in Android 12+ Material You Dynamic Color.
 */
@Composable
fun KeelAutoTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme =
        if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else if (darkTheme) {
            KeelDarkColorScheme
        } else {
            KeelLightColorScheme
        }
    val extendedColors = if (darkTheme) KeelDarkExtendedColors else KeelLightExtendedColors
    CompositionLocalProvider(LocalKeelColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = KeelTypography,
            shapes = KeelShapes,
            content = content
        )
    }
}

private fun oklch(lightness: Float, chroma: Float, hueDegrees: Float): Color {
    val radians = hueDegrees * (PI / DEGREES_HALF_CIRCLE)
    val a = (chroma * cos(radians)).toFloat()
    val b = (chroma * sin(radians)).toFloat()
    return Color(
        red = lightness,
        green = a,
        blue = b,
        alpha = 1f,
        colorSpace = ColorSpaces.Oklab
    )
}

private const val DEGREES_HALF_CIRCLE = 180.0

private val KeelDarkExtendedColors =
    KeelExtendedColors(
        success = oklch(0.740f, 0.130f, 152.0f),
        onSuccess = oklch(0.135f, 0.014f, 240.0f),
        successContainer = oklch(0.245f, 0.045f, 152.0f),
        onSuccessContainer = oklch(0.860f, 0.075f, 152.0f),
        warning = oklch(0.785f, 0.120f, 78.0f),
        onWarning = oklch(0.135f, 0.014f, 240.0f),
        warningContainer = oklch(0.255f, 0.042f, 78.0f),
        onWarningContainer = oklch(0.875f, 0.070f, 78.0f),
        danger = oklch(0.720f, 0.145f, 27.0f),
        onDanger = oklch(0.135f, 0.014f, 240.0f),
        dangerContainer = oklch(0.245f, 0.055f, 27.0f),
        onDangerContainer = oklch(0.870f, 0.055f, 27.0f)
    )

private val KeelLightExtendedColors =
    KeelExtendedColors(
        success = oklch(0.480f, 0.125f, 152.0f),
        onSuccess = oklch(0.990f, 0.003f, 240.0f),
        successContainer = oklch(0.935f, 0.032f, 152.0f),
        onSuccessContainer = oklch(0.280f, 0.075f, 152.0f),
        warning = oklch(0.500f, 0.105f, 78.0f),
        onWarning = oklch(0.990f, 0.003f, 240.0f),
        warningContainer = oklch(0.945f, 0.032f, 78.0f),
        onWarningContainer = oklch(0.310f, 0.065f, 78.0f),
        danger = oklch(0.520f, 0.165f, 27.0f),
        onDanger = oklch(0.990f, 0.003f, 240.0f),
        dangerContainer = oklch(0.940f, 0.028f, 27.0f),
        onDangerContainer = oklch(0.320f, 0.100f, 27.0f)
    )

private val KeelDarkColorScheme: ColorScheme =
    darkColorScheme(
        primary = oklch(0.740f, 0.105f, 192.0f),
        onPrimary = oklch(0.135f, 0.014f, 240.0f),
        primaryContainer = oklch(0.285f, 0.052f, 194.0f),
        onPrimaryContainer = oklch(0.895f, 0.062f, 192.0f),
        secondary = oklch(0.760f, 0.072f, 200.0f),
        onSecondary = oklch(0.135f, 0.014f, 240.0f),
        secondaryContainer = oklch(0.255f, 0.036f, 200.0f),
        onSecondaryContainer = oklch(0.870f, 0.045f, 195.0f),
        tertiary = oklch(0.750f, 0.085f, 242.0f),
        onTertiary = oklch(0.135f, 0.014f, 240.0f),
        tertiaryContainer = oklch(0.265f, 0.042f, 242.0f),
        onTertiaryContainer = oklch(0.880f, 0.055f, 242.0f),
        background = oklch(0.125f, 0.010f, 240.0f),
        onBackground = oklch(0.955f, 0.006f, 240.0f),
        surface = oklch(0.125f, 0.010f, 240.0f),
        onSurface = oklch(0.955f, 0.006f, 240.0f),
        surfaceVariant = oklch(0.212f, 0.014f, 240.0f),
        onSurfaceVariant = oklch(0.775f, 0.012f, 240.0f),
        surfaceContainerLowest = oklch(0.102f, 0.008f, 240.0f),
        surfaceContainerLow = oklch(0.158f, 0.011f, 240.0f),
        surfaceContainer = oklch(0.186f, 0.012f, 240.0f),
        surfaceContainerHigh = oklch(0.222f, 0.014f, 240.0f),
        surfaceContainerHighest = oklch(0.262f, 0.015f, 240.0f),
        outline = oklch(0.600f, 0.016f, 240.0f),
        outlineVariant = oklch(0.255f, 0.014f, 240.0f),
        error = oklch(0.720f, 0.145f, 27.0f),
        onError = oklch(0.135f, 0.014f, 240.0f),
        errorContainer = oklch(0.255f, 0.058f, 27.0f),
        onErrorContainer = oklch(0.875f, 0.052f, 27.0f)
    )

private val KeelLightColorScheme: ColorScheme =
    lightColorScheme(
        primary = oklch(0.485f, 0.080f, 195.0f),
        onPrimary = oklch(0.990f, 0.003f, 240.0f),
        primaryContainer = oklch(0.905f, 0.036f, 194.0f),
        onPrimaryContainer = oklch(0.250f, 0.052f, 195.0f),
        secondary = oklch(0.455f, 0.055f, 200.0f),
        onSecondary = oklch(0.990f, 0.003f, 240.0f),
        secondaryContainer = oklch(0.920f, 0.028f, 200.0f),
        onSecondaryContainer = oklch(0.270f, 0.045f, 198.0f),
        tertiary = oklch(0.470f, 0.080f, 242.0f),
        onTertiary = oklch(0.990f, 0.003f, 240.0f),
        tertiaryContainer = oklch(0.915f, 0.036f, 242.0f),
        onTertiaryContainer = oklch(0.260f, 0.060f, 242.0f),
        background = oklch(0.978f, 0.004f, 240.0f),
        onBackground = oklch(0.175f, 0.016f, 240.0f),
        surface = oklch(0.978f, 0.004f, 240.0f),
        onSurface = oklch(0.175f, 0.016f, 240.0f),
        surfaceVariant = oklch(0.942f, 0.007f, 240.0f),
        onSurfaceVariant = oklch(0.360f, 0.016f, 240.0f),
        surfaceContainerLowest = oklch(1.000f, 0.000f, 0.0f),
        surfaceContainerLow = oklch(0.958f, 0.005f, 240.0f),
        surfaceContainer = oklch(0.942f, 0.007f, 240.0f),
        surfaceContainerHigh = oklch(0.922f, 0.009f, 240.0f),
        surfaceContainerHighest = oklch(0.900f, 0.010f, 240.0f),
        outline = oklch(0.570f, 0.015f, 240.0f),
        outlineVariant = oklch(0.895f, 0.008f, 240.0f),
        error = oklch(0.520f, 0.165f, 27.0f),
        onError = oklch(0.990f, 0.003f, 240.0f),
        errorContainer = oklch(0.935f, 0.032f, 27.0f),
        onErrorContainer = oklch(0.310f, 0.105f, 27.0f)
    )
