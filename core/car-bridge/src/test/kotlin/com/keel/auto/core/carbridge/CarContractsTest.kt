package com.keel.auto.core.carbridge

import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract and architectural boundary tests for `:core:car-bridge` seams.
 *
 * @invariant INV-CB-01
 */
class CarContractsTest {
    @Test
    fun videoSourceStatesAreDistinct() {
        val states =
            listOf(
                VideoSourceState.Idle,
                VideoSourceState.WaitingPermission,
                VideoSourceState.Active,
                VideoSourceState.Paused
            )
        assertEquals(4, states.toSet().size)
    }

    @Test
    fun carScaleModesMaintainExpectedOrder() {
        assertEquals(
            listOf(CarScaleMode.FIT, CarScaleMode.FILL, CarScaleMode.CROP),
            CarScaleMode.entries
        )
    }

    @Test
    fun noOpDependenciesStartInExpectedDefaultState() {
        val deps = NoOpCarBridgeDependencies.create()
        assertEquals("noop", deps.videoSource.id)
        assertEquals(VideoSourceState.Active, deps.videoSource.state.value)
        assertEquals(VideoSourceState.Active, deps.sessionController.state.value)
        assertEquals(CarScaleMode.FIT, deps.videoSource.scaleMode.value)
        assertFalse(deps.sessionController.isForceLandscape.value)
    }

    @Test
    fun noOpDependenciesCycleScaleModeRoundTrip() {
        val deps = NoOpCarBridgeDependencies.create()
        assertEquals(CarScaleMode.FILL, deps.videoSource.cycleScaleMode())
        assertEquals(CarScaleMode.FILL, deps.videoSource.scaleMode.value)
        assertEquals(CarScaleMode.CROP, deps.videoSource.cycleScaleMode())
        assertEquals(CarScaleMode.CROP, deps.videoSource.scaleMode.value)
        assertEquals(CarScaleMode.FIT, deps.videoSource.cycleScaleMode())
        assertEquals(CarScaleMode.FIT, deps.videoSource.scaleMode.value)
    }

    @Test
    fun noOpDependenciesTransitionConsentAndForceLandscape() {
        val deps = NoOpCarBridgeDependencies.create()
        deps.sessionController.stopSession()
        assertEquals(VideoSourceState.WaitingPermission, deps.sessionController.state.value)
        assertEquals(VideoSourceState.WaitingPermission, deps.videoSource.state.value)

        deps.sessionController.requestConsentFromPhone()
        assertEquals(VideoSourceState.Active, deps.sessionController.state.value)
        assertEquals(VideoSourceState.Active, deps.videoSource.state.value)

        assertTrue(deps.sessionController.toggleForceLandscape())
        assertTrue(deps.sessionController.isForceLandscape.value)
        assertFalse(deps.sessionController.toggleForceLandscape())
        assertFalse(deps.sessionController.isForceLandscape.value)
    }

    @Test
    fun noOpDependenciesSurfaceAndInputCallbacksAreSafe() {
        val deps = NoOpCarBridgeDependencies.create()
        deps.videoSource.updateVisibleArea(0, 10, 1280, 700)
        deps.videoSource.updateStableArea(20, 20, 1260, 680)
        deps.videoSource.onTouchClick(320f, 240f)
        deps.videoSource.onTouchScroll(12.5f, -8.5f)
        deps.videoSource.detachOutputSurface()
        deps.inputSink.performBack()
        deps.inputSink.performHome()
        deps.inputSink.performRecents()
        assertEquals(VideoSourceState.Active, deps.videoSource.state.value)
    }

    @Test
    fun seededPropertyBasedContractTransitionsRemainConsistent() {
        val deps = NoOpCarBridgeDependencies.create()
        val rng = Random(20261116)
        var expectedScaleIdx = 0
        var expectedLandscape = false
        var expectedState: VideoSourceState = VideoSourceState.Active

        repeat(150) { step ->
            when (rng.nextInt(6)) {
                0 -> {
                    expectedScaleIdx = (expectedScaleIdx + 1) % CarScaleMode.entries.size
                    val actual = deps.videoSource.cycleScaleMode()
                    assertEquals("step=$step", CarScaleMode.entries[expectedScaleIdx], actual)
                    assertEquals("step=$step", actual, deps.videoSource.scaleMode.value)
                }
                1 -> {
                    deps.sessionController.stopSession()
                    expectedState = VideoSourceState.WaitingPermission
                    assertEquals("step=$step", expectedState, deps.sessionController.state.value)
                }
                2 -> {
                    deps.sessionController.requestConsentFromPhone()
                    expectedState = VideoSourceState.Active
                    assertEquals("step=$step", expectedState, deps.sessionController.state.value)
                }
                3 -> {
                    expectedLandscape = !expectedLandscape
                    assertEquals("step=$step", expectedLandscape, deps.sessionController.toggleForceLandscape())
                    assertEquals("step=$step", expectedLandscape, deps.sessionController.isForceLandscape.value)
                }
                4 -> {
                    deps.videoSource.onTouchClick(rng.nextFloat() * 1920f, rng.nextFloat() * 1080f)
                    deps.videoSource.onTouchScroll(rng.nextFloat() * 100f - 50f, rng.nextFloat() * 100f - 50f)
                }
                else -> {
                    deps.inputSink.performBack()
                    deps.inputSink.performHome()
                    deps.inputSink.performRecents()
                }
            }
            assertEquals("step=$step", expectedState, deps.videoSource.state.value)
        }
    }

    @Test
    fun carBridgeProviderWiresCustomDependenciesThroughInterfaces() {
        val deps = createRecordingDependencies()
        val provider =
            object : CarBridgeProvider {
                override fun provideCarBridgeDependencies(): CarBridgeDependencies = deps.dependencies
            }

        val provided = provider.provideCarBridgeDependencies()
        assertSame(deps.videoSource, provided.videoSource)
        assertSame(deps.inputSink, provided.inputSink)
        assertSame(deps.sessionController, provided.sessionController)

        provided.inputSink.performHome()
        provided.inputSink.performBack()
        provided.inputSink.performRecents()
        assertEquals(1, deps.inputSink.homeCount)
        assertEquals(1, deps.inputSink.backCount)
        assertEquals(1, deps.inputSink.recentsCount)
    }

    @Test
    fun carBrowserAndMediaModelsMaintainDefaultsAndExpectedEnumOrder() {
        val bookmark = CarBrowserBookmark(id = "yt", title = "YouTube", url = "https://m.youtube.com")
        assertEquals("yt", bookmark.id)
        assertEquals("YouTube", bookmark.title)
        assertEquals("https://m.youtube.com", bookmark.url)

        val defaultBrowserState = CarBrowserState()
        assertEquals("", defaultBrowserState.currentUrl)
        assertEquals("", defaultBrowserState.pageTitle)
        assertFalse(defaultBrowserState.isLoading)
        assertFalse(defaultBrowserState.canGoBack)
        assertNull(defaultBrowserState.errorMessage)
        assertTrue(defaultBrowserState.bookmarks.isEmpty())
        assertFalse(defaultBrowserState.isDesktopMode)
        assertTrue(defaultBrowserState.isAdBlockEnabled)
        assertEquals(100, defaultBrowserState.textZoom)
        assertTrue(defaultBrowserState.history.isEmpty())

        assertEquals(
            listOf(
                CarMediaPlaybackStatus.IDLE,
                CarMediaPlaybackStatus.BUFFERING,
                CarMediaPlaybackStatus.PLAYING,
                CarMediaPlaybackStatus.PAUSED,
                CarMediaPlaybackStatus.ERROR
            ),
            CarMediaPlaybackStatus.entries
        )

        val entry = CarMediaEntry(id = "ch1", title = "Channel 1")
        assertEquals("", entry.subtitle)
        assertEquals("", entry.uri)
        assertEquals("", entry.category)
        assertEquals("", entry.group)

        val track = CarMediaTrack(id = "t1", label = "Português")
        assertEquals("", track.language)
        assertFalse(track.selected)

        val defaultMediaState = CarMediaState()
        assertEquals(CarMediaPlaybackStatus.IDLE, defaultMediaState.status)
        assertNull(defaultMediaState.currentItem)
        assertTrue(defaultMediaState.items.isEmpty())
        assertEquals(0L, defaultMediaState.positionMs)
        assertEquals(0L, defaultMediaState.durationMs)
        assertNull(defaultMediaState.errorMessage)
        assertEquals(1.0f, defaultMediaState.playbackSpeed)
        assertTrue(defaultMediaState.audioTracks.isEmpty())
        assertTrue(defaultMediaState.subtitleTracks.isEmpty())
        assertTrue(defaultMediaState.groups.isEmpty())

        val prefs = CarSessionPreferences()
        assertNull(prefs.autoResumeMode)
    }

    @Test
    fun newContractDefaultsStayBackwardCompatibleAndAcceptOptionalControllers() {
        val noOp = NoOpCarBridgeDependencies.create()
        assertFalse(noOp.inputSink.performNotifications())
        assertFalse(noOp.inputSink.dispatchPinchZoom(zoomIn = true))
        assertFalse(noOp.inputSink.dispatchPinchZoom(zoomIn = false))
        assertTrue(noOp.videoSource.supportsCursorInMode(CarVideoSourceMode.SCREEN_MIRROR))
        assertFalse(noOp.videoSource.supportsCursorInMode(CarVideoSourceMode.WEB_BROWSER))
        assertFalse(noOp.videoSource.supportsCursorInMode(CarVideoSourceMode.MEDIA_PLAYER))
        assertNull(noOp.appProfileController)
        assertNull(noOp.autoResumeMode)

        val pkgFlow = MutableStateFlow<String?>("com.example.app")
        val resumeFlow = MutableStateFlow<CarVideoSourceMode?>(CarVideoSourceMode.WEB_BROWSER)
        val profileController =
            object : CarAppProfileController {
                override val foregroundPackage: StateFlow<String?> = pkgFlow.asStateFlow()

                override fun saveCurrentAppProfile(forceLandscape: Boolean, scaleMode: CarScaleMode): Boolean =
                    forceLandscape && scaleMode == CarScaleMode.FILL
            }
        val extended =
            noOp.copy(
                appProfileController = profileController,
                autoResumeMode = resumeFlow.asStateFlow()
            )
        assertEquals("com.example.app", extended.appProfileController?.foregroundPackage?.value)
        assertTrue(extended.appProfileController?.saveCurrentAppProfile(true, CarScaleMode.FILL) == true)
        assertEquals(CarVideoSourceMode.WEB_BROWSER, extended.autoResumeMode?.value)
    }

    @Test
    fun carBridgeDependenciesDefaultOptionalFieldsToNullAndSupportCustomInjection() {
        val noOp = NoOpCarBridgeDependencies.create()
        assertNull(noOp.sourceSwitcher)
        assertNull(noOp.cursorController)
        assertNull(noOp.browserController)
        assertNull(noOp.mediaController)

        val base = createRecordingDependencies()
        assertNull(base.dependencies.sourceSwitcher)
        assertNull(base.dependencies.cursorController)
        assertNull(base.dependencies.browserController)
        assertNull(base.dependencies.mediaController)

        val browserCalls = mutableListOf<String>()
        val browserController = buildFakeBrowserController(browserCalls)
        val mediaCalls = mutableListOf<String>()
        val mediaController = buildFakeMediaController(mediaCalls)
        val sourceSwitcher = buildFakeSourceSwitcher()
        val cursorController = buildFakeCursorController()

        val injected =
            CarBridgeDependencies(
                videoSource = base.videoSource,
                inputSink = base.inputSink,
                sessionController = base.sessionController,
                sourceSwitcher = sourceSwitcher,
                cursorController = cursorController,
                browserController = browserController,
                mediaController = mediaController
            )
        val provider =
            object : CarBridgeProvider {
                override fun provideCarBridgeDependencies(): CarBridgeDependencies = injected
            }
        val provided = provider.provideCarBridgeDependencies()
        assertSame(sourceSwitcher, provided.sourceSwitcher)
        assertSame(cursorController, provided.cursorController)
        assertSame(browserController, provided.browserController)
        assertSame(mediaController, provided.mediaController)

        verifyInjectedControllers(provided, browserCalls, mediaCalls)
    }

    private fun verifyInjectedControllers(
        provided: CarBridgeDependencies,
        browserCalls: List<String>,
        mediaCalls: List<String>
    ) {
        provided.browserController?.goBack()
        provided.browserController?.reload()
        assertTrue(provided.browserController?.loadUrlOrSearch("youtube.com") == true)
        assertTrue(provided.browserController?.selectBookmark("bm1") == true)
        assertFalse(provided.browserController?.selectBookmark("missing") == true)
        assertEquals(
            listOf("goBack", "reload", "load:youtube.com", "bookmark:bm1", "bookmark:missing"),
            browserCalls
        )

        provided.mediaController?.togglePlayPause()
        provided.mediaController?.next()
        provided.mediaController?.previous()
        provided.mediaController?.seekBy(10_000L)
        assertTrue(provided.mediaController?.selectItem("m1") == true)
        assertFalse(provided.mediaController?.selectItem("missing") == true)
        provided.mediaController?.stop()
        assertEquals(
            listOf("toggle", "next", "previous", "seek:10000", "select:m1", "select:missing", "stop"),
            mediaCalls
        )
    }

    private fun buildFakeBrowserController(calls: MutableList<String>): CarBrowserController {
        val state =
            MutableStateFlow(
                CarBrowserState(
                    currentUrl = "https://www.google.com",
                    pageTitle = "Google",
                    canGoBack = true,
                    bookmarks = listOf(CarBrowserBookmark("bm1", "Google", "https://www.google.com"))
                )
            )
        return object : CarBrowserController {
            override val state: StateFlow<CarBrowserState> = state.asStateFlow()
            override fun goBack() {
                calls += "goBack"
            }
            override fun reload() {
                calls += "reload"
            }
            override fun loadUrlOrSearch(queryOrUrl: String): Boolean {
                calls += "load:$queryOrUrl"
                return queryOrUrl.isNotBlank()
            }
            override fun selectBookmark(bookmarkId: String): Boolean {
                calls += "bookmark:$bookmarkId"
                return bookmarkId == "bm1"
            }
        }
    }

    private fun buildFakeMediaController(calls: MutableList<String>): CarMediaController {
        val mediaEntry = CarMediaEntry("m1", "Stream 1", "News", "https://example.com/1.m3u8")
        val state =
            MutableStateFlow(
                CarMediaState(
                    status = CarMediaPlaybackStatus.PLAYING,
                    currentItem = mediaEntry,
                    items = listOf(mediaEntry),
                    positionMs = 1_500L,
                    durationMs = 60_000L
                )
            )
        return object : CarMediaController {
            override val state: StateFlow<CarMediaState> = state.asStateFlow()
            override fun togglePlayPause() {
                calls += "toggle"
            }
            override fun next() {
                calls += "next"
            }
            override fun previous() {
                calls += "previous"
            }
            override fun seekBy(deltaMs: Long) {
                calls += "seek:$deltaMs"
            }
            override fun selectItem(itemId: String): Boolean {
                calls += "select:$itemId"
                return itemId == "m1"
            }
            override fun stop() {
                calls += "stop"
            }
        }
    }

    private fun buildFakeSourceSwitcher(): CarVideoSourceSwitcher {
        val modeFlow = MutableStateFlow(CarVideoSourceMode.SCREEN_MIRROR)
        return object : CarVideoSourceSwitcher {
            override val activeMode: StateFlow<CarVideoSourceMode> = modeFlow.asStateFlow()
            override fun selectMode(mode: CarVideoSourceMode) {
                modeFlow.value = mode
            }
            override fun cycleMode(): CarVideoSourceMode {
                val entries = CarVideoSourceMode.entries
                val next = entries[(modeFlow.value.ordinal + 1) % entries.size]
                modeFlow.value = next
                return next
            }
        }
    }

    private fun buildFakeCursorController(): CarCursorController {
        val cursorFlow = MutableStateFlow(false)
        return object : CarCursorController {
            override val cursorModeEnabled: StateFlow<Boolean> = cursorFlow.asStateFlow()
            override fun toggleCursorMode(): Boolean {
                cursorFlow.value = !cursorFlow.value
                return cursorFlow.value
            }
            override fun triggerLongPressAtCursor(): Boolean = cursorFlow.value
        }
    }

    @Test
    fun carBridgeMainSourcesNeverImportForbiddenPackages() {
        val mainDir =
            listOf(
                File("src/main/kotlin"),
                File("core/car-bridge/src/main/kotlin")
            ).firstOrNull { it.isDirectory }

        checkNotNull(mainDir) { "Expected :core:car-bridge main source directory to exist" }
        val ktFiles = mainDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("Expected Kotlin source files in $mainDir", ktFiles.isNotEmpty())

        val forbiddenPrefixes =
            listOf(
                "import android.media.projection",
                "import android.accessibilityservice",
                "import com.keel.auto.core.mirroring",
                "import com.keel.auto.core.input",
                "import com.keel.auto.feature"
            )
        for (file in ktFiles) {
            val lines = file.readLines()
            for (forbidden in forbiddenPrefixes) {
                val hit = lines.firstOrNull { it.trim().startsWith(forbidden) }
                assertEquals("Forbidden import in ${file.name}: $hit", null, hit)
            }
        }
    }
}
