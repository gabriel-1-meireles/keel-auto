package com.keel.auto.feature.launcher

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract tests for [LauncherTheme], [LauncherScreen], and `DESIGN.md` OKLCH `dark-tech` token invariants.
 *
 * @invariant INV-LNC-04 LauncherTheme and LauncherScreen / CarLauncherActivity map DESIGN.md OKLCH
 *     dark-tech tokens via ColorSpaces.Oklab (light-dark-system) with max 1 primary CTA and >= 48dp touch targets.
 */
class LauncherThemeContractTest {
    @Test
    fun launcherSourcesMapOklabTokensWithoutRawHexColorLiterals() {
        val mainDir = resolveMainKotlinDir()
        val ktFiles = mainDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("Expected Kotlin source files in $mainDir", ktFiles.isNotEmpty())

        val rawHexColorRegex = Regex("""Color\s*\(\s*0x[0-9a-fA-F]+""")
        val rawAndroidColorRegex = Regex("""android\.graphics\.Color\.parseColor""")

        for (file in ktFiles) {
            val content = file.readText()
            assertFalse("Raw hex Color literal in ${file.name}", rawHexColorRegex.containsMatchIn(content))
            assertFalse("Raw parseColor in ${file.name}", rawAndroidColorRegex.containsMatchIn(content))
        }

        val themeSource = resolveLauncherSource("LauncherTheme.kt").readText()
        assertTrue(themeSource.contains("ColorSpaces.Oklab"))
        assertTrue(themeSource.contains("isSystemInDarkTheme()"))
        assertTrue(themeSource.contains("darkColorScheme("))
        assertTrue(themeSource.contains("lightColorScheme("))

        val overlaySource = resolveLauncherSource("OverlayManager.kt").readText()
        assertTrue(overlaySource.contains("ColorSpaces.Oklab"))
    }

    @Test
    fun oklabConversionProducesValidSrgbPolaritiesForLightAndDarkSchemes() {
        val darkBackground = oklabColor(0.125f, 0.010f, 240.0f).convert(ColorSpaces.Srgb)
        val darkOnBackground = oklabColor(0.955f, 0.006f, 240.0f).convert(ColorSpaces.Srgb)
        val darkPrimary = oklabColor(0.740f, 0.105f, 192.0f).convert(ColorSpaces.Srgb)

        val lightBackground = oklabColor(0.978f, 0.004f, 240.0f).convert(ColorSpaces.Srgb)
        val lightOnBackground = oklabColor(0.175f, 0.016f, 240.0f).convert(ColorSpaces.Srgb)
        val lightPrimary = oklabColor(0.485f, 0.080f, 195.0f).convert(ColorSpaces.Srgb)

        listOf(
            darkBackground,
            darkOnBackground,
            darkPrimary,
            lightBackground,
            lightOnBackground,
            lightPrimary
        ).forEach { color ->
            assertTrue("red in [0,1]: ${color.red}", color.red in 0f..1f)
            assertTrue("green in [0,1]: ${color.green}", color.green in 0f..1f)
            assertTrue("blue in [0,1]: ${color.blue}", color.blue in 0f..1f)
            assertEquals(1f, color.alpha, 0.001f)
        }

        assertTrue(darkOnBackground.red > darkBackground.red)
        assertTrue(lightBackground.red > lightOnBackground.red)
        assertTrue(darkPrimary.green > darkBackground.green)
        assertTrue(lightPrimary.blue > lightPrimary.red)
    }

    @Test
    fun launcherScreenEnforcesTouchTargetFloorSinglePrimaryCtaAndActivityTheme() {
        val screenSource = resolveLauncherSource("LauncherScreen.kt").readText()
        assertTrue(screenSource.contains("TOUCH_TARGET_MIN = 48.dp"))
        assertTrue(screenSource.contains("CARD_HEIGHT_MIN = 72.dp"))

        val touchFloorUsages = Regex("""TOUCH_TARGET_MIN""").findAll(screenSource).count()
        assertTrue("Expected TOUCH_TARGET_MIN applied across interactive controls", touchFloorUsages >= 5)

        val buttonUsages = Regex("""\bButton\s*\(""").findAll(screenSource).count()
        assertEquals("Expected max 1 Button CTA in Empty state and 1 in Error state", 2, buttonUsages)

        val overlaySource = resolveLauncherSource("OverlayManager.kt").readText()
        assertTrue(overlaySource.contains("MIN_TOUCH_TARGET_DP = 48"))

        val activitySource = resolveLauncherSource("CarLauncherActivity.kt").readText()
        assertTrue(activitySource.contains("LauncherTheme {"))
        assertTrue(activitySource.contains("LauncherScreen("))
        assertTrue(activitySource.contains("DIMMED_SCREEN_BRIGHTNESS = 0.01f"))
        assertTrue(activitySource.contains("WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE"))
        assertTrue(activitySource.contains("applyDimBrightness(dimmed = false)"))

        val dimOverlaySource = resolveLauncherSource("ScreenDimOverlay.kt").readText()
        assertTrue(dimOverlaySource.contains("LauncherTheme(darkTheme = true)"))
        assertTrue(dimOverlaySource.contains("MaterialTheme.colorScheme.surfaceContainerLow"))
        assertFalse(dimOverlaySource.contains("Color.Black"))
    }

    @Test
    fun launcherActivityUsesPackageReceiverAndBatchedIconsAndScreenCachesDrawGeometry() {
        val activitySource = resolveLauncherSource("CarLauncherActivity.kt").readText()
        assertTrue(activitySource.contains("Intent.ACTION_PACKAGE_ADDED"))
        assertTrue(activitySource.contains("Intent.ACTION_PACKAGE_REMOVED"))
        assertTrue(activitySource.contains("Intent.ACTION_PACKAGE_CHANGED"))
        assertTrue(activitySource.contains("addDataScheme(\"package\")"))
        assertTrue(activitySource.contains("unregisterReceiver(packageChangeReceiver)"))
        assertTrue(activitySource.contains("mutableStateMapOf"))
        assertFalse(activitySource.contains("getCachedIconsSnapshot()"))

        val screenSource = resolveLauncherSource("LauncherScreen.kt").readText()
        val drawWithCacheUsages = Regex("""drawWithCache""").findAll(screenSource).count()
        assertTrue("Expected drawWithCache in ProfileEditButton and StarIcon", drawWithCacheUsages >= 2)
    }

    private fun oklabColor(lightness: Float, chroma: Float, hueDegrees: Float): Color {
        val radians = hueDegrees * (PI / 180.0)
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

    private fun resolveMainKotlinDir(): File {
        val mainDir =
            listOf(
                File("src/main/kotlin"),
                File("feature/launcher/src/main/kotlin")
            ).firstOrNull { it.isDirectory }
        return checkNotNull(mainDir) { "Expected :feature:launcher main source directory to exist" }
    }

    private fun resolveLauncherSource(fileName: String): File =
        File(resolveMainKotlinDir(), "com/keel/auto/feature/launcher/$fileName").also { file ->
            check(file.isFile) { "Expected source file ${file.path}" }
        }
}
