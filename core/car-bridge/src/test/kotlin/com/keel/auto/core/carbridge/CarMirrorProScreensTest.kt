package com.keel.auto.core.carbridge

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for Phase 8 Mirroring Pro Android Auto screens, options budgets, and dark-mode sync.
 *
 * @invariant INV-CB-01
 * @invariant INV-CB-03
 * @invariant INV-CB-04
 */
class CarMirrorProScreensTest {
    @Test
    fun displayOptionsAndAdvancedOptionsExposeMirrorProRowsWithinCarListLimits() {
        val base = createRecordingDependencies()
        val stateFlow = MutableStateFlow(CarMirrorDisplayState())
        val launched = mutableListOf<String>()
        val injected = mutableListOf<String>()
        val proController =
            object : CarMirrorProController {
                override val displayState: StateFlow<CarMirrorDisplayState> = stateFlow.asStateFlow()
                override fun getQuickApps(): List<CarQuickApp> = listOf(
                    CarQuickApp("com.waze", "Waze", isFavorite = true),
                    CarQuickApp("com.spotify.music", "Spotify", isFavorite = false)
                )
                override fun launchQuickApp(packageName: String): Boolean {
                    launched += packageName
                    return true
                }
                override fun injectText(text: String): Boolean {
                    injected += text
                    return true
                }
            }
        val deps = base.dependencies.copy(mirrorProController = proController)

        val options12 = selectDisplayOptionKinds(deps, limit = 12)
        assertTrue(DisplayOptionKind.QUICK_APPS in options12)
        assertTrue(DisplayOptionKind.PRIVACY_CURTAIN in options12)
        assertTrue(DisplayOptionKind.NEXT_TAP_LONG_PRESS in options12)
        assertTrue(DisplayOptionKind.TEXT_INPUT in options12)
        assertTrue(DisplayOptionKind.ADVANCED_DISPLAY in options12)
        assertTrue(options12.size <= 12)
        val options6 = selectDisplayOptionKinds(deps, limit = 6)
        assertEquals(6, options6.size)
        assertTrue(DisplayOptionKind.ADVANCED_DISPLAY in options6)

        val adv12 = selectMirrorAdvancedOptionKinds(deps, limit = 12)
        assertTrue(MirrorAdvancedOptionKind.VIEWPORT_MODE in adv12)
        assertTrue(MirrorAdvancedOptionKind.BRIGHTNESS_BOOST in adv12)
        assertTrue(MirrorAdvancedOptionKind.CROP_SYSTEM_BARS in adv12)
        assertTrue(MirrorAdvancedOptionKind.ROTATION in adv12)
        assertTrue(MirrorAdvancedOptionKind.FPS_CAP in adv12)
        assertTrue(MirrorAdvancedOptionKind.NIGHT_FILTER in adv12)
        assertTrue(MirrorAdvancedOptionKind.AMBIENT_PILLARBOX in adv12)
        assertTrue(MirrorAdvancedOptionKind.OVERSCAN in adv12)
        assertTrue(MirrorAdvancedOptionKind.GLOBAL_DIMMER in adv12)
        assertTrue(MirrorAdvancedOptionKind.AUTO_DND in adv12)
        val adv6 = selectMirrorAdvancedOptionKinds(deps, limit = 6)
        assertEquals(6, adv6.size)
        assertTrue(MirrorAdvancedOptionKind.BRIGHTNESS_BOOST in adv6)

        assertTrue(proController.launchQuickApp("com.waze"))
        assertTrue(proController.injectText("Porto"))
        assertEquals(listOf("com.waze"), launched)
        assertEquals(listOf("Porto"), injected)
    }

    @Test
    fun mirrorProScreensAndSessionDarkModeSyncAreWiredCleanly() {
        val quickAppsSrc = resolveMainFile("CarQuickAppsScreen.kt").readText()
        val textInputSrc = resolveMainFile("CarMirrorTextInputScreen.kt").readText()
        val advancedSrc = resolveMainFile("CarMirrorAdvancedScreen.kt").readText()
        val sessionSrc = resolveMainFile("KeelCarSession.kt").readText()
        val mirrorNavSrc = resolveMainFile("MirrorNavigationScreen.kt").readText()
        val browserMenuSrc = resolveMainFile("CarBrowserMenuScreen.kt").readText()
        val mediaCatalogSrc = resolveMainFile("CarMediaCatalogScreen.kt").readText()

        assertTrue(quickAppsSrc.contains("ListTemplate"))
        assertTrue(quickAppsSrc.contains("launchQuickApp"))
        assertTrue(textInputSrc.contains("SearchTemplate"))
        assertTrue(textInputSrc.contains("injectText"))
        assertTrue(advancedSrc.contains("selectMirrorAdvancedOptionKinds"))
        assertTrue(sessionSrc.contains("mirrorProController?.setCarDarkMode(carContext.isDarkMode)"))
        assertTrue(sessionSrc.contains("invalidateRelevantTopScreen(includeMirrorNavigation = false)"))
        assertTrue(mirrorNavSrc.contains("setMenuWakeHandler"))
        assertTrue(browserMenuSrc.contains("buildViewportModeOptionRow"))
        assertTrue(browserMenuSrc.contains("buildBrightnessBoostOptionRow"))
        assertTrue(mediaCatalogSrc.contains("buildBrightnessBoostOptionRow"))
        assertEquals(0, CarMirrorDisplayState().brightnessBoostPercent)
        assertEquals(listOf(CarViewportMode.FULL_SCREEN, CarViewportMode.SAFE_AREA), CarViewportMode.entries)
        assertTrue(R.string.car_option_viewport_mode != 0)
        assertTrue(R.string.car_viewport_mode_full_screen != 0)
        assertTrue(R.string.car_viewport_mode_safe_area != 0)
        assertTrue(R.string.car_option_brightness_boost != 0)
        assertTrue(R.string.car_brightness_boost_normal != 0)
        assertTrue(R.drawable.ic_keel_brightness != 0)
        assertTrue(R.string.car_quick_apps_title != 0)
        assertTrue(R.string.car_mirror_text_input_hint != 0)
        assertTrue(R.string.car_mirror_advanced_title != 0)
    }

    private fun resolveMainFile(fileName: String): File {
        val relative = "com/keel/auto/core/carbridge/$fileName"
        return listOf(
            File("src/main/kotlin/$relative"),
            File("core/car-bridge/src/main/kotlin/$relative")
        ).first { it.isFile }
    }
}
