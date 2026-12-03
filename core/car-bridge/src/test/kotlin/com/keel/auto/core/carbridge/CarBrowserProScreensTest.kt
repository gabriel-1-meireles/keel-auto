package com.keel.auto.core.carbridge

import android.view.Surface
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for Phase 7 car-bridge browser integration: steering-wheel media routing,
 * audio focus forwarding to HTML5 web media, and extended CarBrowserState/Controller defaults.
 *
 * @invariant INV-CB-01 :core:car-bridge communicates strictly through CarContracts.
 * @invariant INV-CB-05 CarAudioFocusManager and KeelMediaSession route focus and steering controls cleanly.
 */
class CarBrowserProScreensTest {
    @Test
    fun steeringWheelAndAudioFocusRouteToBrowserWhenWebBrowserIsActiveAndMediaIsIdle() {
        val browserEvents = mutableListOf<String>()
        val mediaEvents = mutableListOf<String>()

        val browser = createRecordingBrowserController(browserEvents)

        val media = createIdleMediaController(mediaEvents)

        val switcher =
            object : CarVideoSourceSwitcher {
                private val mode = MutableStateFlow(CarVideoSourceMode.WEB_BROWSER)
                override val activeMode: StateFlow<CarVideoSourceMode> = mode.asStateFlow()

                override fun selectMode(mode: CarVideoSourceMode) {
                    this.mode.value = mode
                }

                override fun cycleMode(): CarVideoSourceMode = mode.value
            }

        val base = NoOpCarBridgeDependencies.create()
        val deps =
            base.copy(
                sourceSwitcher = switcher,
                browserController = browser,
                mediaController = media
            )

        val actions = CarSessionMediaRouter.buildMediaSessionActions(deps)
        actions.onPlay()
        actions.onPause()
        actions.onNext()
        actions.onPrevious()
        actions.onStop()
        actions.onSeekTo(15_000L)

        assertEquals(
            listOf(
                "media:PLAY",
                "media:PAUSE",
                "media:NEXT",
                "media:PREVIOUS",
                "media:PAUSE",
                "media:SEEK_FORWARD"
            ),
            browserEvents
        )
        assertTrue(mediaEvents.isEmpty())

        browserEvents.clear()
        CarSessionMediaRouter.forwardAudioFocusToBrowser(deps, CarAudioFocusState.DUCKED)
        CarSessionMediaRouter.forwardAudioFocusToBrowser(deps, CarAudioFocusState.LOSS_TRANSIENT)
        CarSessionMediaRouter.forwardAudioFocusToBrowser(deps, CarAudioFocusState.GAINED)
        assertEquals(
            listOf(
                "focus:duck=true,pause=false",
                "focus:duck=false,pause=true",
                "focus:duck=false,pause=false"
            ),
            browserEvents
        )
    }

    @Test
    fun carVideoSourceDefaultFlingAndScaleHooksDoNotBreakExistingImplementations() {
        val stateFlow = MutableStateFlow<VideoSourceState>(VideoSourceState.Active)
        val scaleFlow = MutableStateFlow(CarScaleMode.FIT)
        val source =
            object : CarVideoSource {
                override val id: String = "test"
                override val state: StateFlow<VideoSourceState> = stateFlow.asStateFlow()
                override val scaleMode: StateFlow<CarScaleMode> = scaleFlow.asStateFlow()

                override fun attachOutputSurface(surface: Surface, width: Int, height: Int) = Unit

                override fun updateVisibleArea(left: Int, top: Int, right: Int, bottom: Int) = Unit

                override fun updateStableArea(left: Int, top: Int, right: Int, bottom: Int) = Unit

                override fun cycleScaleMode(): CarScaleMode = CarScaleMode.FIT

                override fun detachOutputSurface() = Unit

                override fun onTouchClick(x: Float, y: Float) = Unit

                override fun onTouchScroll(dx: Float, dy: Float) = Unit
            }

        source.onTouchFling(100f, -200f)
        source.onTouchScale(500f, 300f, 1.25f)
        assertEquals("test", source.id)
    }

    @Test
    fun carBridgeBrowserScreensPreserveGestureDarkModeTabsAndStreamContracts() {
        val mirrorSrc = resolveSource("MirrorNavigationScreen.kt")
        assertTrue(mirrorSrc.contains("override fun onFling("))
        assertTrue(mirrorSrc.contains("override fun onScale("))
        assertTrue(mirrorSrc.contains("stopLoading()"))

        val sessionSrc = resolveSource("KeelCarSession.kt")
        assertTrue(sessionSrc.contains("setCarDarkMode(carContext.isDarkMode)"))
        assertTrue(sessionSrc.contains("closeBrowserInputScreenIfTop"))
        assertTrue(sessionSrc.contains("is CarBrowserTabsScreen"))

        val searchSrc = resolveSource("CarBrowserSearchScreen.kt")
        assertTrue(searchSrc.contains("combineSuggestions(state.bookmarks, state.history"))
        assertTrue(searchSrc.contains("buildDirectQueryRow"))

        val tabsSrc = resolveSource("CarBrowserTabsScreen.kt")
        assertTrue(tabsSrc.contains("carListLimit(carContext)"))
        assertTrue(tabsSrc.contains("switchTab(tab.id)"))
        assertTrue(tabsSrc.contains("createTab()"))
        assertTrue(tabsSrc.contains("closeTab(activeTab.id)"))
        assertTrue(tabsSrc.contains("popToMirrorOrRoot()"))
        assertTrue(!tabsSrc.contains("screenManager.popToRoot()"))

        val menuSrc = resolveSource("CarBrowserMenuScreen.kt")
        assertTrue(menuSrc.indexOf("tabsRow?.let(::add)") < menuSrc.indexOf("add(buildDesktopModeRow(state))"))

        val menuRowsSrc = resolveSource("CarBrowserMenuRows.kt")
        assertTrue(menuRowsSrc.contains("openDetectedStreamInMediaPlayer()"))
        assertTrue(menuRowsSrc.contains("enterVideoFullscreen()"))
        assertTrue(menuRowsSrc.contains("toggleEcoMode()"))
        assertTrue(menuRowsSrc.contains("openSpeedDial()"))
        assertTrue(menuRowsSrc.contains("toggleCookieBannerBlock()"))
        assertTrue(menuRowsSrc.contains("toggleBackgroundAudio()"))
        assertTrue(menuRowsSrc.contains("togglePrivateMode()"))
        assertTrue(menuRowsSrc.contains("toggleCurrentHostAllowlist()"))
        assertTrue(menuRowsSrc.contains("saveCurrentSiteOverride()"))
        assertEquals(false, CarBrowserState().isEcoModeEnabled)
    }

    private fun createRecordingBrowserController(browserEvents: MutableList<String>): CarBrowserController =
        object : CarBrowserController {
            override val state: StateFlow<CarBrowserState> =
                MutableStateFlow(
                    CarBrowserState(
                        currentUrl = "https://m.youtube.com/watch?v=1",
                        pageTitle = "Demo",
                        isBackgroundAudioEnabled = true,
                        hasActiveWebMedia = true
                    )
                ).asStateFlow()

            override fun goBack() = Unit

            override fun reload() = Unit

            override fun loadUrlOrSearch(queryOrUrl: String): Boolean = true

            override fun selectBookmark(bookmarkId: String): Boolean = true

            override fun dispatchMediaAction(action: CarBrowserMediaAction) {
                browserEvents.add("media:${action.name}")
            }

            override fun onAudioFocusChanged(ducked: Boolean, paused: Boolean) {
                browserEvents.add("focus:duck=$ducked,pause=$paused")
            }
        }

    private fun createIdleMediaController(mediaEvents: MutableList<String>): CarMediaController =
        object : CarMediaController {
            override val state: StateFlow<CarMediaState> =
                MutableStateFlow(CarMediaState(status = CarMediaPlaybackStatus.IDLE)).asStateFlow()

            override fun togglePlayPause() {
                mediaEvents.add("playPause")
            }

            override fun next() {
                mediaEvents.add("next")
            }

            override fun previous() {
                mediaEvents.add("prev")
            }

            override fun seekBy(deltaMs: Long) {
                mediaEvents.add("seek:$deltaMs")
            }

            override fun selectItem(itemId: String): Boolean = false

            override fun stop() {
                mediaEvents.add("stop")
            }
        }

    private fun resolveSource(fileName: String): String {
        val relative = "com/keel/auto/core/carbridge/$fileName"
        val resolved =
            listOf(
                File("src/main/kotlin/$relative"),
                File("core/car-bridge/src/main/kotlin/$relative")
            ).firstOrNull { it.isFile }
        return checkNotNull(resolved) { "Expected $fileName" }.readText()
    }
}
