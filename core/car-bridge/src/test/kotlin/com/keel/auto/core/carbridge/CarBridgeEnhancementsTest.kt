package com.keel.auto.core.carbridge

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for extended `:core:car-bridge` screen budgets, grouped/searchable media catalog,
 * browser controls/history, display options, cursor-in-browser, and auto-resume contracts.
 *
 * @invariant INV-CB-01
 * @invariant INV-CB-03
 * @invariant INV-CB-04
 */
class CarBridgeEnhancementsTest {
    @Test
    fun mediaGroupingSearchSpeedAndTrackHelpersBehaveDeterministically() {
        val fav = CarMediaEntry("f1", "RTP 1", "Direto", "https://ex.com/1.m3u8", category = "FAVORITES")
        val local = CarMediaEntry("l1", "Podcast.mp3", "Local", "file:///a.mp3", category = "LOCAL_MEDIA")
        val iptv = CarMediaEntry("i1", "Sport TV", "Desporto", "https://ex.com/2.m3u8", "IPTV_STREAMS", "Desporto")
        val state =
            CarMediaState(
                items = listOf(fav, local, iptv),
                groups = listOf("Desporto"),
                audioTracks = listOf(
                    CarMediaTrack("a1", "Português", "pt", selected = true),
                    CarMediaTrack("a2", "Inglês", "en", selected = false)
                ),
                subtitleTracks = listOf(
                    CarMediaTrack("s1", "PT", "pt", selected = false),
                    CarMediaTrack("s2", "EN", "en", selected = true)
                )
            )

        val buckets = buildMediaGroupBuckets(state, "Favoritos", "Locais", "IPTV")
        assertEquals(listOf("Favoritos", "Locais", "IPTV", "Desporto"), buckets.map { it.title })
        assertEquals(listOf(fav), buckets[0].items)
        assertEquals(listOf(local), buckets[1].items)
        assertEquals(listOf(iptv), buckets[2].items)
        assertEquals(listOf(iptv), buckets[3].items)

        assertEquals(listOf(iptv), filterMediaEntries(state.items, "desporto"))
        assertEquals(listOf(fav), filterMediaEntries(state.items, "rtp"))
        assertEquals(state.items, filterMediaEntries(state.items, "   "))

        assertEquals(1.25f, nextMediaPlaybackSpeed(1.0f))
        assertEquals(1.5f, nextMediaPlaybackSpeed(1.25f))
        assertEquals(2.0f, nextMediaPlaybackSpeed(1.5f))
        assertEquals(1.0f, nextMediaPlaybackSpeed(2.0f))
        assertEquals("1.25x", formatMediaPlaybackSpeed(1.25f))

        assertEquals("a2", nextAudioTrackOption(state.audioTracks)?.id)
        assertNull(nextSubtitleTrackOption(state.subtitleTracks))
        assertEquals("s1", nextSubtitleTrackOption(listOf(CarMediaTrack("s1", "PT"), CarMediaTrack("s2", "EN")))?.id)

        for (limit in listOf(6, 8, 12)) {
            val budget = computeMediaCatalogBudget(limit, controlTotal = 8, browseTotal = 5)
            assertTrue(budget.controlCount >= 1)
            assertTrue(budget.browseCount >= 1)
            assertTrue(budget.controlCount + budget.browseCount <= limit)
        }
    }

    @Test
    fun mediaCatalogScreensUseSearchTemplateShallowPushAndPtPtStrings() {
        val catalogSrc = resolveMainFile("CarMediaCatalogScreen.kt").readText()
        val groupSrc = resolveMainFile("CarMediaGroupScreen.kt").readText()
        val searchSrc = resolveMainFile("CarMediaSearchScreen.kt").readText()

        assertTrue(catalogSrc.contains("pushScreenIfShallow"))
        assertTrue(catalogSrc.contains("CarMediaGroupScreen"))
        assertTrue(catalogSrc.contains("CarMediaSearchScreen"))
        assertTrue(groupSrc.contains("buildMediaSearchHeaderAction"))
        assertTrue(searchSrc.contains("SearchTemplate"))
        assertTrue(searchSrc.contains("setShowKeyboardByDefault(true)"))
        assertTrue(R.string.car_media_search_row_title != 0)
        assertTrue(R.string.car_media_group_favorites != 0)
        assertTrue(R.string.car_media_group_local != 0)
        assertTrue(R.string.car_media_group_iptv != 0)
        assertTrue(R.string.car_media_speed_title != 0)
        assertTrue(R.string.car_media_refresh_title != 0)
        assertTrue(R.string.car_media_audio_track_title != 0)
        assertTrue(R.string.car_media_subtitle_track_title != 0)
        assertTrue(R.string.car_media_decoder_title != 0)
        assertTrue(R.string.car_media_decoder_auto != 0)
        assertTrue(R.string.car_media_decoder_software != 0)
        assertTrue(catalogSrc.contains("buildDecoderModeRow"))
        assertTrue(catalogSrc.contains("setPreferSoftwareVideoDecoder"))
    }

    @Test
    fun browserControlsZoomCycleAndHistoryBudgetAreConsistent() {
        assertEquals(110, nextBrowserTextZoom(100))
        assertEquals(130, nextBrowserTextZoom(110))
        assertEquals(90, nextBrowserTextZoom(130))
        assertEquals(90, nextBrowserTextZoom(80))

        val budgetStrict = computeBrowserMenuBudget(limit = 6, totalControls = 8, bookmarkTotal = 4, historyTotal = 4)
        assertTrue(budgetStrict.controlCount >= 1)
        assertEquals(1, budgetStrict.bookmarkCount)
        assertEquals(1, budgetStrict.historyCount)
        assertEquals(6, budgetStrict.controlCount + budgetStrict.bookmarkCount + budgetStrict.historyCount)

        val budgetFull = computeBrowserMenuBudget(limit = 12, totalControls = 8, bookmarkTotal = 2, historyTotal = 1)
        assertEquals(8, budgetFull.controlCount)
        assertEquals(2, budgetFull.bookmarkCount)
        assertEquals(1, budgetFull.historyCount)
        assertTrue(budgetFull.includeClearHistory)

        val defaultBrowser =
            object : CarBrowserController {
                override val state: StateFlow<CarBrowserState> = MutableStateFlow(CarBrowserState())
                override fun goBack() = Unit
                override fun reload() = Unit
                override fun loadUrlOrSearch(queryOrUrl: String): Boolean = false
                override fun selectBookmark(bookmarkId: String): Boolean = false
            }
        defaultBrowser.toggleDesktopMode()
        defaultBrowser.toggleAdBlock()
        defaultBrowser.adjustTextZoom(10)
        defaultBrowser.clearHistory()

        assertTrue(R.string.car_browser_desktop_title != 0)
        assertTrue(R.string.car_browser_adblock_title != 0)
        assertTrue(R.string.car_browser_text_zoom_title != 0)
        assertTrue(R.string.car_browser_section_history != 0)
        assertTrue(R.string.car_browser_clear_history_title != 0)
    }

    @Test
    fun displayOptionsIncludeZoomNotificationsAndOptionalAppProfileWithinLimit() {
        val base = createRecordingDependencies()
        val kindsNoProfile = selectDisplayOptionKinds(base.dependencies, limit = 12)
        assertTrue(DisplayOptionKind.NOTIFICATIONS in kindsNoProfile)
        assertTrue(DisplayOptionKind.ZOOM_IN in kindsNoProfile)
        assertTrue(DisplayOptionKind.ZOOM_OUT in kindsNoProfile)
        assertFalse(DisplayOptionKind.SAVE_APP_PROFILE in kindsNoProfile)

        val pkgFlow = MutableStateFlow<String?>(null)
        val savedCalls = mutableListOf<Pair<Boolean, CarScaleMode>>()
        val profileController =
            object : CarAppProfileController {
                override val foregroundPackage: StateFlow<String?> = pkgFlow.asStateFlow()

                override fun saveCurrentAppProfile(forceLandscape: Boolean, scaleMode: CarScaleMode): Boolean {
                    savedCalls += forceLandscape to scaleMode
                    return true
                }
            }
        val withProfile = base.dependencies.copy(appProfileController = profileController)
        assertFalse(DisplayOptionKind.SAVE_APP_PROFILE in selectDisplayOptionKinds(withProfile, limit = 12))

        pkgFlow.value = "com.spotify.music"
        val kindsWithPkg = selectDisplayOptionKinds(withProfile, limit = 12)
        assertTrue(DisplayOptionKind.SAVE_APP_PROFILE in kindsWithPkg)
        assertTrue(kindsWithPkg.size <= 12)
        assertEquals(6, selectDisplayOptionKinds(withProfile, limit = 6).size)

        assertTrue(profileController.saveCurrentAppProfile(true, CarScaleMode.CROP))
        assertEquals(listOf(true to CarScaleMode.CROP), savedCalls)
        assertTrue(R.string.car_option_zoom_in != 0)
        assertTrue(R.string.car_option_zoom_out != 0)
        assertTrue(R.string.car_option_notifications != 0)
        assertTrue(R.string.car_option_save_app_profile != 0)
    }

    @Test
    fun cursorInBrowserAndAutoResumeBehaveCorrectly() {
        val base = createRecordingDependencies(VideoSourceState.Idle)
        val modeFlow = MutableStateFlow(CarVideoSourceMode.SCREEN_MIRROR)
        val cursorFlow = MutableStateFlow(false)
        val switcher =
            object : CarVideoSourceSwitcher {
                override val activeMode: StateFlow<CarVideoSourceMode> = modeFlow.asStateFlow()
                override fun selectMode(mode: CarVideoSourceMode) {
                    modeFlow.value = mode
                }
                override fun cycleMode(): CarVideoSourceMode = modeFlow.value
            }
        val cursor =
            object : CarCursorController {
                override val cursorModeEnabled: StateFlow<Boolean> = cursorFlow.asStateFlow()
                override fun toggleCursorMode(): Boolean {
                    cursorFlow.value = !cursorFlow.value
                    return cursorFlow.value
                }
                override fun triggerLongPressAtCursor(): Boolean = cursorFlow.value
            }
        val browserCursorSource =
            object : CarVideoSource by base.videoSource {
                override fun supportsCursorInMode(mode: CarVideoSourceMode): Boolean =
                    mode == CarVideoSourceMode.SCREEN_MIRROR || mode == CarVideoSourceMode.WEB_BROWSER
            }

        val deps =
            base.dependencies.copy(
                videoSource = browserCursorSource,
                sourceSwitcher = switcher,
                cursorController = cursor
            )

        modeFlow.value = CarVideoSourceMode.WEB_BROWSER
        assertEquals(R.string.car_cursor_mode_on, syncCursorModeForPan(deps, isInPanMode = true))
        assertTrue(cursorFlow.value)
        assertEquals(R.string.car_cursor_mode_off, syncCursorModeForPan(deps, isInPanMode = false))
        assertFalse(cursorFlow.value)

        // Switching to MEDIA_PLAYER while cursor was active turns it off and reports unsupported on pan.
        modeFlow.value = CarVideoSourceMode.WEB_BROWSER
        syncCursorModeForPan(deps, isInPanMode = true)
        modeFlow.value = CarVideoSourceMode.MEDIA_PLAYER
        assertEquals(R.string.car_cursor_mode_unsupported, syncCursorModeForPan(deps, isInPanMode = true))
        assertFalse(cursorFlow.value)

        // Auto-resume switches mode for WEB_BROWSER and MEDIA_PLAYER, not SCREEN_MIRROR or null.
        val resumeFlow = MutableStateFlow<CarVideoSourceMode?>(null)
        val resumeDeps = deps.copy(autoResumeMode = resumeFlow.asStateFlow())
        modeFlow.value = CarVideoSourceMode.SCREEN_MIRROR
        assertFalse(applyAutoResumeIfConfigured(resumeDeps))
        resumeFlow.value = CarVideoSourceMode.SCREEN_MIRROR
        assertFalse(applyAutoResumeIfConfigured(resumeDeps))
        assertEquals(CarVideoSourceMode.SCREEN_MIRROR, modeFlow.value)

        resumeFlow.value = CarVideoSourceMode.WEB_BROWSER
        assertTrue(applyAutoResumeIfConfigured(resumeDeps))
        assertEquals(CarVideoSourceMode.WEB_BROWSER, modeFlow.value)

        resumeFlow.value = CarVideoSourceMode.MEDIA_PLAYER
        assertTrue(applyAutoResumeIfConfigured(resumeDeps))
        assertEquals(CarVideoSourceMode.MEDIA_PLAYER, modeFlow.value)
    }

    private fun resolveMainFile(fileName: String): File {
        val relative = "com/keel/auto/core/carbridge/$fileName"
        return listOf(
            File("src/main/kotlin/$relative"),
            File("core/car-bridge/src/main/kotlin/$relative")
        ).first { it.isFile }
    }
}
