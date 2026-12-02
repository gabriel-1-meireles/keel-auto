package com.keel.auto.feature.launcher

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Material 3 launcher theme mapping DESIGN.md OKLCH dark-tech tokens (`light-dark-system`)
 * through [ColorSpaces.Oklab] without raw hex/rgb literals.
 */
@Composable
fun LauncherTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colorScheme = if (darkTheme) LauncherDarkColorScheme else LauncherLightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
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

private val StatusDanger = oklch(0.555f, 0.175f, 27.0f)

private val LauncherDarkColorScheme: ColorScheme =
    darkColorScheme(
        primary = oklch(0.740f, 0.105f, 192.0f),
        onPrimary = oklch(0.135f, 0.014f, 240.0f),
        primaryContainer = oklch(0.245f, 0.015f, 240.0f),
        onPrimaryContainer = oklch(0.740f, 0.105f, 192.0f),
        secondary = oklch(0.785f, 0.095f, 192.0f),
        onSecondary = oklch(0.135f, 0.014f, 240.0f),
        background = oklch(0.125f, 0.010f, 240.0f),
        onBackground = oklch(0.955f, 0.006f, 240.0f),
        surface = oklch(0.168f, 0.012f, 240.0f),
        onSurface = oklch(0.955f, 0.006f, 240.0f),
        surfaceVariant = oklch(0.212f, 0.014f, 240.0f),
        onSurfaceVariant = oklch(0.775f, 0.012f, 240.0f),
        surfaceContainerLow = oklch(0.102f, 0.008f, 240.0f),
        surfaceContainer = oklch(0.168f, 0.012f, 240.0f),
        surfaceContainerHigh = oklch(0.212f, 0.014f, 240.0f),
        surfaceContainerHighest = oklch(0.245f, 0.015f, 240.0f),
        outline = oklch(0.600f, 0.016f, 240.0f),
        outlineVariant = oklch(0.255f, 0.014f, 240.0f),
        error = oklch(0.720f, 0.145f, 27.0f),
        onError = oklch(0.135f, 0.014f, 240.0f)
    )

private val LauncherLightColorScheme: ColorScheme =
    lightColorScheme(
        primary = oklch(0.485f, 0.080f, 195.0f),
        onPrimary = oklch(0.990f, 0.003f, 240.0f),
        primaryContainer = oklch(0.952f, 0.006f, 240.0f),
        onPrimaryContainer = oklch(0.485f, 0.080f, 195.0f),
        secondary = oklch(0.435f, 0.070f, 195.0f),
        onSecondary = oklch(0.990f, 0.003f, 240.0f),
        background = oklch(0.978f, 0.004f, 240.0f),
        onBackground = oklch(0.175f, 0.016f, 240.0f),
        surface = oklch(0.995f, 0.002f, 240.0f),
        onSurface = oklch(0.175f, 0.016f, 240.0f),
        surfaceVariant = oklch(0.952f, 0.006f, 240.0f),
        onSurfaceVariant = oklch(0.360f, 0.016f, 240.0f),
        surfaceContainerLow = oklch(0.952f, 0.006f, 240.0f),
        surfaceContainer = oklch(0.995f, 0.002f, 240.0f),
        surfaceContainerHigh = oklch(1.000f, 0.000f, 0f),
        surfaceContainerHighest = oklch(0.968f, 0.005f, 240.0f),
        outline = oklch(0.570f, 0.015f, 240.0f),
        outlineVariant = oklch(0.895f, 0.008f, 240.0f),
        error = StatusDanger,
        onError = oklch(0.990f, 0.003f, 240.0f)
    )
