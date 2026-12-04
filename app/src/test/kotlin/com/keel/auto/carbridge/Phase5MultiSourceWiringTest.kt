package com.keel.auto.carbridge

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.HandlerThread
import com.keel.auto.KeelAutoApplication
import com.keel.auto.MirrorControlStateMapper
import com.keel.auto.MirrorControlUiState
import com.keel.auto.core.carbridge.CarMediaPlaybackStatus
import com.keel.auto.core.carbridge.CarVideoSourceMode
import com.keel.auto.core.carbridge.CarViewportMode
import com.keel.auto.core.carbridge.VideoSourceState
import com.keel.auto.core.input.CoordinateTransformer
import com.keel.auto.core.input.GlobalInputAction
import com.keel.auto.core.input.InputBridge
import com.keel.auto.core.input.InputGesture
import com.keel.auto.core.input.InputRuntime
import com.keel.auto.core.input.PhonePoint
import com.keel.auto.core.input.ScrollAccumulator
import com.keel.auto.core.input.VirtualCursorController
import com.keel.auto.core.mirroring.GlMirrorRenderer
import com.keel.auto.core.mirroring.MirrorVisualConfig
import com.keel.auto.core.mirroring.MirroringRuntime
import com.keel.auto.core.mirroring.MirroringSessionState
import com.keel.auto.core.mirroring.ScaleMode
import com.keel.auto.core.mirroring.TransformCalculator
import com.keel.auto.core.mirroring.ViewportRect
import com.keel.auto.feature.browser.BrowserPreferencesStore
import com.keel.auto.feature.browser.BrowserUiState
import com.keel.auto.feature.browser.BrowserViewport
import com.keel.auto.feature.browser.OffscreenBrowserController
import com.keel.auto.feature.launcher.AppProfileApplier
import com.keel.auto.feature.mediaplayer.MediaPlayerController
import com.keel.auto.feature.mediaplayer.MediaPlayerControllerProvider
import com.keel.auto.feature.mediaplayer.MediaPlayerRuntime
import com.keel.auto.feature.mediaplayer.MediaPlayerStatus
import com.keel.auto.feature.mediaplayer.MediaSourceItem
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 5 JVM unit tests for [CompositeCarVideoSource] multi-source switching,
 * [VirtualCursorController] rotary cursor & long-press dispatch, and
 * [MirrorControlStateMapper] Phase 5 field propagation.
 */
class Phase5MultiSourceWiringTest {
    private lateinit var testScope: CoroutineScope

    @Before
    fun setUp() {
        InputRuntime.resetForTest()
        MirroringRuntime.resetForTest()
        MediaPlayerRuntime.registerController(null)
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        testScope.cancel()
        InputRuntime.resetForTest()
        MirroringRuntime.resetForTest()
        MediaPlayerRuntime.registerController(null)
    }

    @Test
    fun compositeCarVideoSourceSwitchesModesAndUpdatesVideoSourceState() {
        val renderer = createJvmSafeGlMirrorRenderer()
        val mirrorSessionState = MutableStateFlow<VideoSourceState>(VideoSourceState.WaitingPermission)
        val source = createCompositeSource(renderer = renderer, mirrorSessionState = mirrorSessionState)

        // Starts in SCREEN_MIRROR following mirrorSessionState.
        assertEquals(CarVideoSourceMode.SCREEN_MIRROR, source.activeMode.value)
        assertEquals(VideoSourceState.WaitingPermission, source.state.value)

        mirrorSessionState.value = VideoSourceState.Paused
        assertEquals(VideoSourceState.Paused, source.state.value)

        mirrorSessionState.value = VideoSourceState.WaitingPermission
        assertEquals(VideoSourceState.WaitingPermission, source.state.value)

        // SCREEN_MIRROR -> MEDIA_PLAYER becomes Active immediately regardless of mirrorSessionState.
        source.selectMode(CarVideoSourceMode.MEDIA_PLAYER)
        assertEquals(CarVideoSourceMode.MEDIA_PLAYER, source.activeMode.value)
        assertEquals(VideoSourceState.Active, source.state.value)

        mirrorSessionState.value = VideoSourceState.Idle
        assertEquals(VideoSourceState.Active, source.state.value)

        // MEDIA_PLAYER -> WEB_BROWSER stays Active immediately.
        source.selectMode(CarVideoSourceMode.WEB_BROWSER)
        assertEquals(CarVideoSourceMode.WEB_BROWSER, source.activeMode.value)
        assertEquals(VideoSourceState.Active, source.state.value)

        mirrorSessionState.value = VideoSourceState.WaitingPermission
        assertEquals(VideoSourceState.Active, source.state.value)

        // WEB_BROWSER -> SCREEN_MIRROR resumes following mirrorSessionState and registers renderer sink.
        source.selectMode(CarVideoSourceMode.SCREEN_MIRROR)
        assertEquals(CarVideoSourceMode.SCREEN_MIRROR, source.activeMode.value)
        assertEquals(VideoSourceState.WaitingPermission, source.state.value)
        assertSame(renderer, MirroringRuntime.getInputSink())

        mirrorSessionState.value = VideoSourceState.Active
        assertEquals(VideoSourceState.Active, source.state.value)

        // cycleMode walks SCREEN_MIRROR -> MEDIA_PLAYER -> WEB_BROWSER -> SCREEN_MIRROR.
        assertEquals(CarVideoSourceMode.MEDIA_PLAYER, source.cycleMode())
        assertEquals(VideoSourceState.Active, source.state.value)
        assertEquals(CarVideoSourceMode.WEB_BROWSER, source.cycleMode())
        assertEquals(VideoSourceState.Active, source.state.value)
        mirrorSessionState.value = VideoSourceState.Paused
        assertEquals(CarVideoSourceMode.SCREEN_MIRROR, source.cycleMode())
        assertEquals(VideoSourceState.Paused, source.state.value)
    }

    @Test
    fun virtualCursorModeMovesCursorAndDispatchesLongPressAtCursor() {
        val bridge = RecordingInputBridge(displayWidth = 1080, displayHeight = 2400)
        InputRuntime.registerBridge(bridge)

        val renderer = createJvmSafeGlMirrorRenderer()
        val mirrorSessionState = MutableStateFlow<VideoSourceState>(VideoSourceState.Active)
        val cursorController = VirtualCursorController()
        val source =
            createCompositeSource(
                renderer = renderer,
                mirrorSessionState = mirrorSessionState,
                cursorController = cursorController
            )

        assertFalse(source.cursorModeEnabled.value)
        assertFalse(cursorController.state.value.enabled)

        assertTrue(source.toggleCursorMode())
        assertTrue(source.cursorModeEnabled.value)
        assertTrue(cursorController.state.value.enabled)

        // In cursor mode, scroll deltas move the virtual cursor instead of dispatching a swipe.
        source.onTouchScroll(dx = 80f, dy = -120f)
        assertTrue(bridge.swipes.isEmpty())
        assertNotEquals(0.5f, cursorController.state.value.normX)
        assertNotEquals(0.5f, cursorController.state.value.normY)

        val expectedPoint = cursorController.currentPhonePoint(1080, 2400)
        assertNotNull(expectedPoint)

        // Tapping while cursor mode is active clicks the virtual cursor position.
        source.onTouchClick(x = 12f, y = 18f)
        assertEquals(listOf(expectedPoint!!.x to expectedPoint.y), bridge.taps)

        // Long-press at cursor dispatches >= 550ms LongPress through InputRuntime.
        assertTrue(source.triggerLongPressAtCursor())
        assertEquals(1, bridge.longPresses.size)
        val dispatched = bridge.longPresses.single()
        assertEquals(expectedPoint.x, dispatched.x, 0.01f)
        assertEquals(expectedPoint.y, dispatched.y, 0.01f)
        assertTrue(
            "Expected long press duration >= 550ms, was ${dispatched.durationMs}",
            dispatched.durationMs >= MIN_LONG_PRESS_DURATION_MS
        )
        assertEquals(InputGesture.DEFAULT_LONG_PRESS_DURATION_MS, dispatched.durationMs)

        // Long-press at cursor is disabled outside SCREEN_MIRROR.
        source.selectMode(CarVideoSourceMode.MEDIA_PLAYER)
        assertFalse(source.triggerLongPressAtCursor())
        assertEquals(1, bridge.longPresses.size)

        // Toggling cursor mode off disables cursor mode while preserving readiness.
        assertFalse(source.toggleCursorMode())
        assertFalse(source.cursorModeEnabled.value)
        assertFalse(cursorController.state.value.enabled)
    }

    @Test
    fun mirrorControlStateMapperPropagatesPhase5SourceCursorMediaAndBrowserFieldsAcrossStates() {
        val snapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FIT
            )
        val sessionStates =
            listOf(
                MirroringSessionState.WaitingConsent,
                MirroringSessionState.Starting,
                MirroringSessionState.Active(captureWidth = 1080, captureHeight = 2400),
                MirroringSessionState.Error("Projection failed")
            )
        val phase5Cases = phase5MapperCases()

        sessionStates.forEach { sessionState ->
            val defaultMapped = MirrorControlStateMapper.map(sessionState, snapshot)
            assertPhase5Fields(
                mapped = defaultMapped,
                expected = Phase5MapperCase(CarVideoSourceMode.SCREEN_MIRROR, false, "", "")
            )
            phase5Cases.forEach { case ->
                val mapped =
                    MirrorControlStateMapper.map(
                        sessionState = sessionState,
                        snapshot = snapshot,
                        activeSourceMode = case.mode,
                        cursorModeEnabled = case.cursorEnabled,
                        mediaTitle = case.mediaTitle,
                        browserUrl = case.browserUrl
                    )
                assertPhase5Fields(mapped, case)
            }
        }

        assertTrue(MirrorControlStateMapper.map(sessionStates[0], snapshot) is MirrorControlUiState.Ready)
        assertTrue(MirrorControlStateMapper.map(sessionStates[1], snapshot) is MirrorControlUiState.Loading)
        assertTrue(MirrorControlStateMapper.map(sessionStates[2], snapshot) is MirrorControlUiState.Active)
        assertTrue(MirrorControlStateMapper.map(sessionStates[3], snapshot) is MirrorControlUiState.Error)
    }

    /** @invariant INV-LNC-05 */
    @Test
    fun keelAutoApplicationImplementsLauncherProfileAndSharedMediaPlayerContracts() {
        assertTrue(AppProfileApplier::class.java.isAssignableFrom(KeelAutoApplication::class.java))
        assertTrue(MediaPlayerControllerProvider::class.java.isAssignableFrom(KeelAutoApplication::class.java))

        val sharedController =
            MediaPlayerController(
                context = createJvmFakeContext(),
                mainDispatcher = { action -> action() }
            )
        MediaPlayerRuntime.registerController(sharedController)
        val app = KeelAutoApplication()
        assertSame(sharedController, app.provideMediaPlayerController())

        val launcherPath = "feature/launcher/src/main/kotlin/com/keel/auto/feature/launcher/CarLauncherActivity.kt"
        val launcherSource = resolveRepoFile(launcherPath).readText()
        assertTrue(launcherSource.contains("applicationContext as? AppProfileApplier"))
        assertTrue(
            launcherSource.contains(
                "onAppProfileResolved = { profile -> profileApplier?.applyAppProfile(profile.packageName) }"
            )
        )
    }

    @Test
    fun compositeSourceEmitsActiveInBrowserWhileMirrorRemainsWaitingConsent() {
        val renderer = createJvmSafeGlMirrorRenderer()
        val mirrorSessionState = MutableStateFlow<VideoSourceState>(VideoSourceState.Idle)
        val source = createCompositeSource(renderer = renderer, mirrorSessionState = mirrorSessionState)
        val sessionController =
            Phase2MirrorSessionController(
                context = createJvmFakeContext(),
                renderer = renderer,
                scope = testScope
            )

        assertEquals(CarVideoSourceMode.SCREEN_MIRROR, source.activeMode.value)
        assertEquals(VideoSourceState.Idle, source.state.value)
        assertEquals(MirroringSessionState.WaitingConsent, MirroringRuntime.sessionState.value)
        assertEquals(VideoSourceState.WaitingPermission, sessionController.state.value)

        source.selectMode(CarVideoSourceMode.WEB_BROWSER)
        assertEquals(CarVideoSourceMode.WEB_BROWSER, source.activeMode.value)
        assertEquals(VideoSourceState.Active, source.state.value)
        assertEquals(MirroringSessionState.WaitingConsent, MirroringRuntime.sessionState.value)

        mirrorSessionState.value = sessionController.state.value
        assertEquals(VideoSourceState.Active, source.state.value)

        source.selectMode(CarVideoSourceMode.SCREEN_MIRROR)
        assertEquals(CarVideoSourceMode.SCREEN_MIRROR, source.activeMode.value)
        assertEquals(VideoSourceState.WaitingPermission, source.state.value)
        assertEquals(MirroringSessionState.WaitingConsent, MirroringRuntime.sessionState.value)
    }

    @Test
    fun sourceControlSectionUsesFlowRowWithoutWeightOrEllipsisOnChips() {
        val sourcePath = "app/src/main/kotlin/com/keel/auto/SourceControlSection.kt"
        val sourceText = resolveRepoFile(sourcePath).readText()
        val chipsBlock =
            sourceText
                .substringAfter("private fun SourceModeChips(")
                .substringBefore("private fun CursorControls(")

        assertTrue(chipsBlock.contains("FlowRow("))
        assertFalse(chipsBlock.contains("Modifier.weight("))
        assertFalse(chipsBlock.contains(".weight("))
        assertFalse(chipsBlock.contains("TextOverflow.Ellipsis"))
        assertTrue(chipsBlock.contains("SOURCE_MIN_TOUCH_TARGET"))
    }

    @Test
    fun compositeCarVideoSourceUsesFastScrollWindowAndFastSwipeDuration() {
        assertEquals(60L, ScrollAccumulator.FAST_WINDOW_MS)
        assertEquals(120L, InputGesture.FAST_SWIPE_DURATION_MS)

        val bridge = RecordingInputBridge(displayWidth = 1080, displayHeight = 2400)
        InputRuntime.registerBridge(bridge)
        val uptimeMs = AtomicLong(1000L)
        val source =
            createCompositeSource(
                renderer = createJvmSafeGlMirrorRenderer(),
                mirrorSessionState = MutableStateFlow(VideoSourceState.Active),
                uptimeMsProvider = { uptimeMs.get() }
            )

        // Sub-threshold deltas (< 24px) buffer through 59ms and flush at 60ms (FAST_WINDOW_MS).
        source.onTouchScroll(dx = 0f, dy = 8f)
        assertTrue(bridge.swipes.isEmpty())

        uptimeMs.set(1059L)
        source.onTouchScroll(dx = 0f, dy = 8f)
        assertTrue("Expected scroll deltas at 59ms to remain buffered", bridge.swipes.isEmpty())

        uptimeMs.set(1060L)
        source.onTouchScroll(dx = 0f, dy = 4f)
        assertEquals(1, bridge.swipes.size)
        assertEquals(listOf(InputGesture.FAST_SWIPE_DURATION_MS), bridge.swipeDurations)
        assertEquals(120L, bridge.swipeDurations.single())
    }

    @Test
    fun compositeCarVideoSourceAdaptsBrowserToUltrawideVisibleAreaSafelyWithoutVirtualDisplay() {
        val g20VisibleRect = ViewportRect(left = 0f, top = 0f, right = 1816f, bottom = 696f)
        val renderer =
            createJvmSafeGlMirrorRenderer(
                surfaceWidth = 1920,
                surfaceHeight = 720,
                visibleRect = g20VisibleRect,
                interactive = true
            )
        val browserController = createJvmSafeOffscreenBrowserController()
        val source =
            createCompositeSource(
                renderer = renderer,
                mirrorSessionState = MutableStateFlow(VideoSourceState.WaitingPermission),
                browserController = browserController
            )

        assertEquals(
            BrowserViewport(1816, 696, OffscreenBrowserController.MOBILE_ULTRAWIDE_DPI),
            source.computeBrowserViewport()
        )
        assertEquals(
            BrowserViewport(1816, 696, OffscreenBrowserController.DEFAULT_DPI),
            source.computeBrowserViewport(isDesktopMode = true)
        )

        // Selecting WEB_BROWSER invokes attachToSink(renderer, 1816, 696, 320), updating renderer source size 1:1.
        source.selectMode(CarVideoSourceMode.WEB_BROWSER)
        assertEquals(CarVideoSourceMode.WEB_BROWSER, source.activeMode.value)
        assertEquals(1816, renderer.snapshot.value.phoneWidth)
        assertEquals(696, renderer.snapshot.value.phoneHeight)
        assertEquals(g20VisibleRect, renderer.snapshot.value.drawnRect)

        val mappedCenter =
            CoordinateTransformer.carToPhone(
                carX = 908f,
                carY = 348f,
                snapshot = renderer.snapshot.value,
                targetPhoneWidth = 1816,
                targetPhoneHeight = 696
            )
        assertEquals(PhonePoint(908f, 348f), mappedCenter)

        // In default FULL_SCREEN mode, transient visibleArea bar toggles do not shrink browser viewport.
        source.updateVisibleArea(left = 0, top = 0, right = 1600, bottom = 640)
        assertEquals(
            BrowserViewport(1920, 720, OffscreenBrowserController.MOBILE_ULTRAWIDE_DPI),
            source.computeBrowserViewport()
        )
        assertEquals(ViewportRect(0f, 0f, 1920f, 720f), renderer.snapshot.value.visibleRect)

        // Switching to SAFE_AREA locks browser viewport to stableArea without jumping on visibleArea toggles.
        assertEquals(CarViewportMode.SAFE_AREA, source.cycleViewportMode())
        source.updateStableArea(left = 0, top = 0, right = 1600, bottom = 640)
        assertEquals(
            BrowserViewport(1600, 640, OffscreenBrowserController.MOBILE_ULTRAWIDE_DPI),
            source.computeBrowserViewport()
        )
        assertEquals(ViewportRect(0f, 0f, 1600f, 640f), renderer.snapshot.value.visibleRect)

        source.updateVisibleArea(left = 0, top = 0, right = 1920, bottom = 720)
        assertEquals(ViewportRect(0f, 0f, 1600f, 640f), renderer.snapshot.value.visibleRect)

        // Touch/scroll forwarding remains crash-free when presentation and virtualDisplay are null.
        source.onTouchClick(x = 800f, y = 320f)
        source.onTouchScroll(dx = 0f, dy = 40f)
        source.selectMode(CarVideoSourceMode.SCREEN_MIRROR)
        assertEquals(CarVideoSourceMode.SCREEN_MIRROR, source.activeMode.value)
    }

    @Test
    fun compositeCarVideoSourceRetainsBrowserAnchorFor8SecondsAndRefreshesOnScrollAndFling() {
        val visibleRect = ViewportRect(left = 0f, top = 0f, right = 1280f, bottom = 720f)
        val renderer =
            createJvmSafeGlMirrorRenderer(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = visibleRect,
                interactive = true
            )
        val browserController = createJvmSafeOffscreenBrowserController()
        val uptimeMs = AtomicLong(1_000L)
        val source =
            createCompositeSource(
                renderer = renderer,
                mirrorSessionState = MutableStateFlow(VideoSourceState.Active),
                browserController = browserController,
                uptimeMsProvider = { uptimeMs.get() }
            )

        assertEquals(
            BrowserViewport(1280, 720, OffscreenBrowserController.MOBILE_TABLET_DPI),
            source.computeBrowserViewport()
        )
        source.selectMode(CarVideoSourceMode.WEB_BROWSER)

        // Tap inside an internal side menu at (220, 310).
        source.onTouchClick(x = 220f, y = 310f)
        uptimeMs.set(6_000L)
        assertEquals(PhonePoint(220f, 310f), source.resolveBrowserScrollAnchor(6_000L, 1280, 720))

        // Scrolling at +5s (11s after initial tap) keeps the anchor alive because active scroll refreshes TTL.
        uptimeMs.set(11_000L)
        source.onTouchScroll(dx = 0f, dy = 32f)
        assertEquals(PhonePoint(220f, 310f), source.resolveBrowserScrollAnchor(11_000L, 1280, 720))

        // Fling at +6s (17s) also uses and refreshes the active menu anchor.
        uptimeMs.set(17_000L)
        source.onTouchFling(velocityX = 0f, velocityY = -800f)
        assertEquals(PhonePoint(220f, 310f), source.resolveBrowserScrollAnchor(17_000L, 1280, 720))

        // After >8s of idle time, anchor expires and falls back to viewport center.
        assertEquals(PhonePoint(640f, 360f), source.resolveBrowserScrollAnchor(26_000L, 1280, 720))

        // Switching away clears the browser anchor immediately.
        uptimeMs.set(30_000L)
        source.onTouchClick(x = 180f, y = 260f)
        source.selectMode(CarVideoSourceMode.SCREEN_MIRROR)
        assertEquals(PhonePoint(640f, 360f), source.resolveBrowserScrollAnchor(30_100L, 1280, 720))
    }

    @Test
    fun compositeCarVideoSourcePausesAndResumesMirrorCaptureAcrossModeSwitches() {
        var pauseCount = 0
        var resumeCount = 0
        val recordedSinks = mutableListOf<Any?>()
        val renderer = createJvmSafeGlMirrorRenderer()
        val browserController = createJvmSafeOffscreenBrowserController()
        val fakeContext = createJvmFakeContext()
        val mediaPlayerController =
            MediaPlayerController(
                context = fakeContext,
                mainDispatcher = { action -> action() }
            )
        val source =
            CompositeCarVideoSource(
                renderer = renderer,
                mirrorSessionState = MutableStateFlow<VideoSourceState>(VideoSourceState.Active).asStateFlow(),
                mediaPlayerController = mediaPlayerController,
                browserController = browserController,
                scope = testScope,
                mirrorSinkRegistrar = { sink -> recordedSinks += sink },
                mirrorPauseHandler = { pauseCount += 1 },
                mirrorResumeHandler = { resumeCount += 1 }
            )

        source.selectMode(CarVideoSourceMode.WEB_BROWSER)
        assertEquals(1, pauseCount)
        assertEquals(0, resumeCount)
        assertEquals(listOf<Any?>(null), recordedSinks)

        source.selectMode(CarVideoSourceMode.SCREEN_MIRROR)
        assertEquals(1, pauseCount)
        assertEquals(1, resumeCount)
        assertSame(renderer, recordedSinks.last())
    }

    @Test
    fun appCarBrowserAndMediaAdaptersBridgeControlsAndActivateCarModes() {
        val browserController = createJvmSafeOffscreenBrowserController()
        var browserActivated = 0
        val carBrowser = AppCarBrowserController(browserController, testScope) { browserActivated += 1 }

        assertEquals(BrowserUiState.DEFAULT_BOOKMARKS.size, carBrowser.state.value.bookmarks.size)
        assertTrue(carBrowser.loadUrlOrSearch("tempo lisboa"))
        assertEquals(1, browserActivated)
        assertTrue(carBrowser.state.value.currentUrl.startsWith("https://www.google.com/search?q="))
        assertTrue(carBrowser.selectBookmark("youtube"))
        assertEquals(2, browserActivated)
        assertEquals("https://m.youtube.com", carBrowser.state.value.currentUrl)
        assertFalse(carBrowser.selectBookmark("missing"))
        assertEquals(2, browserActivated)

        val mediaPlayerController =
            MediaPlayerController(
                context = createJvmFakeContext(),
                mainDispatcher = { }
            )
        val items =
            listOf(
                MediaSourceItem(id = "ch1", title = "News Live", uri = "https://example.com/news.m3u8"),
                MediaSourceItem(id = "ch2", title = "Sport HD", uri = "https://example.com/sport.m3u8")
            )
        mediaPlayerController.catalogItems = items
        var mediaActivated = 0
        val carMedia = AppCarMediaController(mediaPlayerController, testScope) { mediaActivated += 1 }

        assertEquals(2, carMedia.state.value.items.size)
        assertTrue(carMedia.selectItem("ch2"))
        assertEquals(1, mediaActivated)
        assertEquals(CarMediaPlaybackStatus.BUFFERING, carMedia.state.value.status)
        assertEquals("ch2", carMedia.state.value.currentItem?.id)
        carMedia.stop()
        assertEquals(CarMediaPlaybackStatus.IDLE, carMedia.state.value.status)
        assertEquals(MediaPlayerStatus.IDLE, mediaPlayerController.uiState.value.status)
    }

    @Test
    fun appCarMediaControllerActivatesMediaPlayerModeBeforeStartingPlayback() {
        val events = mutableListOf<String>()
        val mediaPlayerController =
            MediaPlayerController(
                context = createJvmFakeContext(),
                mainDispatcher = { events += "play_dispatched" }
            )
        mediaPlayerController.catalogItems =
            listOf(
                MediaSourceItem(id = "ch1", title = "RTP 1", uri = "https://example.com/rtp1.m3u8")
            )
        val carMedia =
            AppCarMediaController(mediaPlayerController, testScope) {
                events += "mode_activated"
            }

        assertFalse(carMedia.selectItem(""))
        assertFalse(carMedia.selectItem("   "))
        assertFalse(carMedia.selectItem("missing"))
        assertTrue(events.isEmpty())
        assertEquals(CarMediaPlaybackStatus.IDLE, carMedia.state.value.status)

        assertTrue(carMedia.selectItem("ch1"))
        assertEquals(
            "MEDIA_PLAYER surface must be attached before ExoPlayer.prepare() is dispatched",
            listOf("mode_activated", "play_dispatched"),
            events
        )
        assertEquals(CarMediaPlaybackStatus.BUFFERING, carMedia.state.value.status)
    }

    private fun resolveRepoFile(repoRelativePath: String): File {
        val resolved =
            listOf(File(repoRelativePath), File("../$repoRelativePath")).firstOrNull { it.isFile }
        return checkNotNull(resolved) { "Expected repository file at $repoRelativePath" }
    }

    private fun phase5MapperCases(): List<Phase5MapperCase> = listOf(
        Phase5MapperCase(
            mode = CarVideoSourceMode.SCREEN_MIRROR,
            cursorEnabled = true,
            mediaTitle = "Fermata FM",
            browserUrl = "https://example.com"
        ),
        Phase5MapperCase(
            mode = CarVideoSourceMode.MEDIA_PLAYER,
            cursorEnabled = false,
            mediaTitle = "Live IPTV Channel",
            browserUrl = "https://news.example.org"
        ),
        Phase5MapperCase(
            mode = CarVideoSourceMode.WEB_BROWSER,
            cursorEnabled = true,
            mediaTitle = "",
            browserUrl = "https://maps.example.org/route"
        )
    )

    private fun assertPhase5Fields(mapped: MirrorControlUiState, expected: Phase5MapperCase) {
        assertEquals(expected.mode, mapped.activeSourceMode)
        assertEquals(expected.cursorEnabled, mapped.cursorModeEnabled)
        assertEquals(expected.mediaTitle, mapped.mediaTitle)
        assertEquals(expected.browserUrl, mapped.browserUrl)
    }

    private fun createCompositeSource(
        renderer: GlMirrorRenderer,
        mirrorSessionState: MutableStateFlow<VideoSourceState>,
        cursorController: VirtualCursorController = VirtualCursorController(),
        browserController: OffscreenBrowserController = createJvmSafeOffscreenBrowserController(),
        uptimeMsProvider: () -> Long = { 0L }
    ): CompositeCarVideoSource {
        val fakeContext = createJvmFakeContext()
        val mediaPlayerController =
            MediaPlayerController(
                context = fakeContext,
                mainDispatcher = { action -> action() }
            )
        return CompositeCarVideoSource(
            renderer = renderer,
            mirrorSessionState = mirrorSessionState.asStateFlow(),
            mediaPlayerController = mediaPlayerController,
            browserController = browserController,
            cursorController = cursorController,
            scope = testScope,
            uptimeMsProvider = uptimeMsProvider
        )
    }

    private data class RecordedLongPress(val x: Float, val y: Float, val durationMs: Long)

    private data class Phase5MapperCase(
        val mode: CarVideoSourceMode,
        val cursorEnabled: Boolean,
        val mediaTitle: String,
        val browserUrl: String
    )

    private class RecordingInputBridge(private val displayWidth: Int, private val displayHeight: Int) : InputBridge {
        val taps = mutableListOf<Pair<Float, Float>>()
        val longPresses = mutableListOf<RecordedLongPress>()
        val swipes = mutableListOf<List<Float>>()
        val swipeDurations = mutableListOf<Long>()

        override fun currentDisplaySize(): Pair<Int, Int> = displayWidth to displayHeight

        override fun dispatchTap(phoneX: Float, phoneY: Float) {
            taps += phoneX to phoneY
        }

        override fun dispatchLongPress(phoneX: Float, phoneY: Float, durationMs: Long) {
            longPresses += RecordedLongPress(phoneX, phoneY, durationMs)
        }

        override fun dispatchSwipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) {
            swipes += listOf(startX, startY, endX, endY, durationMs.toFloat())
            swipeDurations += durationMs
        }

        override fun performGlobalAction(action: GlobalInputAction): Boolean = true
    }

    private class JvmFakeAppContext : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this

        override fun getSystemService(name: String): Any? = null

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences? = null
    }

    private fun createJvmFakeContext(): Context = allocateWithoutConstructor(JvmFakeAppContext::class.java)

    private fun createJvmSafeOffscreenBrowserController(): OffscreenBrowserController {
        val controller = allocateWithoutConstructor(OffscreenBrowserController::class.java)
        val uiStateFlow = MutableStateFlow(BrowserUiState())
        setField(controller, "lock", Any())
        setField(controller, "prefsLock", Any())
        setField(controller, "preferencesStore", BrowserPreferencesStore(createJvmFakeContext()))
        setField(controller, "attachGeneration", AtomicLong(0L))
        setField(controller, "released", AtomicBoolean(false))
        setField(controller, "_uiState", uiStateFlow)
        setField(controller, "uiState", uiStateFlow.asStateFlow())
        setField(controller, "_displayWidth", OffscreenBrowserController.DEFAULT_WIDTH)
        setField(controller, "_displayHeight", OffscreenBrowserController.DEFAULT_HEIGHT)
        return controller
    }

    private fun createJvmSafeGlMirrorRenderer(
        surfaceWidth: Int = 1280,
        surfaceHeight: Int = 720,
        visibleRect: ViewportRect = ViewportRect(0f, 0f, surfaceWidth.toFloat(), surfaceHeight.toFloat()),
        interactive: Boolean = false
    ): GlMirrorRenderer {
        val initialSnapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = surfaceWidth,
                surfaceHeight = surfaceHeight,
                visibleRect = visibleRect,
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FIT
            )
        val renderer = allocateWithoutConstructor(GlMirrorRenderer::class.java)
        val scaleFlow = MutableStateFlow(initialSnapshot.scaleMode)
        val visualFlow = MutableStateFlow(MirrorVisualConfig())
        val snapshotFlow = MutableStateFlow(initialSnapshot)

        setField(renderer, "stateLock", Any())
        setField(renderer, "surfaceLock", Any())
        setField(renderer, "released", AtomicBoolean(!interactive))
        setField(renderer, "surfaceGeneration", AtomicLong(0L))
        setField(renderer, "surfaceWidth", surfaceWidth)
        setField(renderer, "surfaceHeight", surfaceHeight)
        setField(renderer, "sourceWidth", initialSnapshot.phoneWidth)
        setField(renderer, "sourceHeight", initialSnapshot.phoneHeight)
        setField(renderer, "visibleRect", initialSnapshot.visibleRect)
        setField(renderer, "currentScaleMode", initialSnapshot.scaleMode)
        setField(renderer, "currentVisualConfig", MirrorVisualConfig())
        setField(renderer, "_scaleMode", scaleFlow)
        setField(renderer, "scaleMode", scaleFlow.asStateFlow())
        setField(renderer, "_visualConfig", visualFlow)
        setField(renderer, "visualConfig", visualFlow.asStateFlow())
        setField(renderer, "_snapshot", snapshotFlow)
        setField(renderer, "snapshot", snapshotFlow.asStateFlow())
        if (interactive) {
            setField(renderer, "glThread", allocateWithoutConstructor(HandlerThread::class.java))
        }
        return renderer
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafeInstance = unsafeField.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateMethod.invoke(unsafeInstance, clazz) as T
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val field = target::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }

    private companion object {
        private const val MIN_LONG_PRESS_DURATION_MS = 550L
    }
}
