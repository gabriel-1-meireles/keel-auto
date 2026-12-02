package com.keel.auto.carbridge

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.keel.auto.AppPreferencesStore
import com.keel.auto.KeelAutoApplication
import com.keel.auto.MirrorControlStateMapper
import com.keel.auto.MirrorControlUiState
import com.keel.auto.core.carbridge.CarScaleMode
import com.keel.auto.core.carbridge.CarVideoSourceMode
import com.keel.auto.core.carbridge.VideoSourceState
import com.keel.auto.core.input.GlobalInputAction
import com.keel.auto.core.input.InputBridge
import com.keel.auto.core.input.InputGesture
import com.keel.auto.core.input.InputRuntime
import com.keel.auto.core.input.VirtualCursorController
import com.keel.auto.core.mirroring.GlMirrorRenderer
import com.keel.auto.core.mirroring.MirrorRenderQuality
import com.keel.auto.core.mirroring.MirrorTelemetry
import com.keel.auto.core.mirroring.MirroringRuntime
import com.keel.auto.core.mirroring.MirroringSessionState
import com.keel.auto.core.mirroring.ScaleMode
import com.keel.auto.core.mirroring.TransformCalculator
import com.keel.auto.core.mirroring.ViewportRect
import com.keel.auto.feature.browser.BrowserBookmarksStore
import com.keel.auto.feature.browser.BrowserHistoryEntry
import com.keel.auto.feature.browser.BrowserPreferencesStore
import com.keel.auto.feature.browser.BrowserUiState
import com.keel.auto.feature.browser.OffscreenBrowserController
import com.keel.auto.feature.launcher.AppProfileStore
import com.keel.auto.feature.launcher.ProfileScaleMode
import com.keel.auto.feature.mediaplayer.MediaCategory
import com.keel.auto.feature.mediaplayer.MediaPlayerController
import com.keel.auto.feature.mediaplayer.MediaPlayerRuntime
import com.keel.auto.feature.mediaplayer.MediaSourceItem
import com.keel.auto.feature.mediaplayer.MediaTrackOption
import com.keel.auto.resolveAutoProfilePackage
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * JVM unit tests for Phase 6+ `:app` wiring:
 * - [AppPreferencesStore] persistence & auto-resume target resolution
 * - [resolveAutoProfilePackage] & [AppCarProfileController]
 * - [AccessibilityCarInputSink] notifications & pinch-zoom dispatch
 * - [CompositeCarVideoSource] browser virtual cursor & OSD banners
 * - [AppCarBrowserController] & [AppCarMediaController] extended contract fields/methods
 * - [MirrorControlStateMapper] telemetry & auto-resume propagation
 */
class Phase6PlusWiringTest {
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
    fun appPreferencesStorePersistsValuesAndResolvesAutoResumeTargets() {
        val prefs = InMemorySharedPreferences()
        val store = AppPreferencesStore(createJvmFakeContext(prefs))

        val initial = store.load()
        assertEquals(MirrorRenderQuality.BALANCED, initial.renderQuality)
        assertEquals(ScaleMode.FIT, initial.scaleMode)
        assertFalse(initial.autoResumeLastMode)
        assertFalse(initial.preferSoftwareVideoDecoder)
        assertEquals(CarVideoSourceMode.SCREEN_MIRROR, initial.lastActiveSourceMode)

        store.saveRenderQuality(MirrorRenderQuality.HIGH_SHARPNESS)
        store.saveScaleMode(ScaleMode.CROP)
        store.saveAutoResumeLastMode(true)
        store.savePreferSoftwareVideoDecoder(true)
        store.saveLastActiveSourceMode(CarVideoSourceMode.WEB_BROWSER)

        val reloaded = store.load()
        assertEquals(MirrorRenderQuality.HIGH_SHARPNESS, reloaded.renderQuality)
        assertEquals(ScaleMode.CROP, reloaded.scaleMode)
        assertTrue(reloaded.autoResumeLastMode)
        assertTrue(reloaded.preferSoftwareVideoDecoder)
        assertEquals(CarVideoSourceMode.WEB_BROWSER, reloaded.lastActiveSourceMode)

        assertNull(AppPreferencesStore.resolveAutoResumeTarget(false, CarVideoSourceMode.WEB_BROWSER))
        assertNull(AppPreferencesStore.resolveAutoResumeTarget(true, CarVideoSourceMode.SCREEN_MIRROR))
        assertEquals(
            CarVideoSourceMode.WEB_BROWSER,
            AppPreferencesStore.resolveAutoResumeTarget(true, CarVideoSourceMode.WEB_BROWSER)
        )
        assertEquals(
            CarVideoSourceMode.MEDIA_PLAYER,
            AppPreferencesStore.resolveAutoResumeTarget(true, CarVideoSourceMode.MEDIA_PLAYER)
        )

        val nullPrefsStore = AppPreferencesStore(createJvmFakeContext(null))
        assertEquals(MirrorRenderQuality.BALANCED, nullPrefsStore.load().renderQuality)
    }

    @Test
    fun resolveAutoProfilePackageAndAppCarProfileControllerFilterSelfAndPersistProfiles() {
        val activeMirror = MirroringSessionState.Active(1080, 2400)
        assertNull(
            resolveAutoProfilePackage(null, "com.keel.auto", CarVideoSourceMode.SCREEN_MIRROR, activeMirror)
        )
        assertNull(
            resolveAutoProfilePackage(
                "com.keel.auto",
                "com.keel.auto",
                CarVideoSourceMode.SCREEN_MIRROR,
                activeMirror
            )
        )
        assertNull(
            resolveAutoProfilePackage(
                "com.waze",
                "com.keel.auto",
                CarVideoSourceMode.WEB_BROWSER,
                activeMirror
            )
        )
        assertNull(
            resolveAutoProfilePackage(
                "com.waze",
                "com.keel.auto",
                CarVideoSourceMode.SCREEN_MIRROR,
                MirroringSessionState.WaitingConsent
            )
        )
        assertEquals(
            "com.waze",
            resolveAutoProfilePackage("com.waze", "com.keel.auto", CarVideoSourceMode.SCREEN_MIRROR, activeMirror)
        )

        val profileStore = AppProfileStore(createJvmFakeContext(InMemorySharedPreferences()))
        val foregroundFlow = MutableStateFlow<String?>(null)
        val appliedPackages = mutableListOf<String>()
        val controller =
            AppCarProfileController(
                appProfileStore = profileStore,
                foregroundPackage = foregroundFlow.asStateFlow(),
                selfPackageName = "com.keel.auto",
                applyProfile = { pkg ->
                    appliedPackages += pkg
                    profileStore.getProfile(pkg)!!
                }
            )

        assertFalse(controller.saveCurrentAppProfile(forceLandscape = true, scaleMode = CarScaleMode.FILL))
        foregroundFlow.value = "com.keel.auto"
        assertFalse(controller.saveCurrentAppProfile(forceLandscape = true, scaleMode = CarScaleMode.FILL))

        foregroundFlow.value = "com.spotify.music"
        assertTrue(controller.saveCurrentAppProfile(forceLandscape = true, scaleMode = CarScaleMode.CROP))
        val saved = profileStore.getProfile("com.spotify.music")
        assertNotNull(saved)
        assertTrue(saved!!.forceLandscape)
        assertEquals(ProfileScaleMode.CROP, saved.scaleMode)
        assertEquals(listOf("com.spotify.music"), appliedPackages)
    }

    @Test
    fun accessibilityCarInputSinkDispatchesNotificationsAndPinchZoomAtDisplayCenter() {
        val bridge = RecordingInputBridge(displaySize = 1080 to 2400, globalActionResult = true)
        InputRuntime.registerBridge(bridge)

        val sink = AccessibilityCarInputSink()
        assertTrue(sink.performNotifications())
        assertEquals(listOf(GlobalInputAction.NOTIFICATIONS), bridge.globalActions)

        assertTrue(sink.dispatchPinchZoom(zoomIn = true))
        assertTrue(sink.dispatchPinchZoom(zoomIn = false))
        assertEquals(2, bridge.pinchCalls.size)
        assertEquals(PinchCall(540f, 1200f, true, InputGesture.DEFAULT_PINCH_DURATION_MS), bridge.pinchCalls[0])
        assertEquals(PinchCall(540f, 1200f, false, InputGesture.DEFAULT_PINCH_DURATION_MS), bridge.pinchCalls[1])

        InputRuntime.registerBridge(null)
        assertFalse(sink.performNotifications())
        assertFalse(sink.dispatchPinchZoom(zoomIn = true))
    }

    @Test
    fun compositeCarVideoSourceSupportsBrowserCursorAndTriggersOsdOnActions() {
        val renderer = createJvmSafeGlMirrorRenderer()
        val cursorController = VirtualCursorController()
        val mediaController =
            MediaPlayerController(
                context = createJvmFakeContext(InMemorySharedPreferences()),
                mainDispatcher = { action -> action() }
            )
        val mediaFlow = getMediaUiStateFlow(mediaController)
        mediaFlow.update { it.copy(positionMs = 30_000L, durationMs = 120_000L) }

        val source =
            CompositeCarVideoSource(
                renderer = renderer,
                mirrorSessionState = MutableStateFlow<VideoSourceState>(VideoSourceState.Active).asStateFlow(),
                mediaPlayerController = mediaController,
                browserController = createJvmSafeOffscreenBrowserController(),
                cursorController = cursorController,
                scope = testScope
            )

        assertTrue(source.supportsCursorInMode(CarVideoSourceMode.SCREEN_MIRROR))
        assertTrue(source.supportsCursorInMode(CarVideoSourceMode.WEB_BROWSER))
        assertFalse(source.supportsCursorInMode(CarVideoSourceMode.MEDIA_PLAYER))

        source.selectMode(CarVideoSourceMode.WEB_BROWSER)
        assertEquals("Modo: Browser", readOsdText(renderer))

        assertTrue(source.toggleCursorMode())
        val initialNormX = cursorController.state.value.normX
        val initialNormY = cursorController.state.value.normY
        source.onTouchScroll(dx = 60f, dy = -40f)
        assertNotEquals(initialNormX, cursorController.state.value.normX)
        assertNotEquals(initialNormY, cursorController.state.value.normY)
        source.onTouchClick(x = 10f, y = 10f)

        source.cycleScaleMode()
        assertTrue(readOsdText(renderer).startsWith("Escala:"))

        source.cycleRenderQuality()
        assertTrue(readOsdText(renderer).startsWith("Qualidade:"))

        source.selectMode(CarVideoSourceMode.MEDIA_PLAYER)
        assertEquals("Modo: Media Player", readOsdText(renderer))
        source.onTouchScroll(dx = 100f, dy = 0f)
        assertTrue(readOsdText(renderer).startsWith("Seek:"))
    }

    @Test
    fun appCarBrowserAndMediaAdaptersWireExtendedFieldsAndControls() {
        val browserController = createJvmSafeOffscreenBrowserController()
        val carBrowser = AppCarBrowserController(browserController, testScope) {}

        assertFalse(carBrowser.state.value.isDesktopMode)
        assertTrue(carBrowser.state.value.isAdBlockEnabled)
        assertEquals(100, carBrowser.state.value.textZoom)

        carBrowser.toggleDesktopMode()
        carBrowser.toggleAdBlock()
        carBrowser.adjustTextZoom(20)
        assertTrue(carBrowser.state.value.isDesktopMode)
        assertFalse(carBrowser.state.value.isAdBlockEnabled)
        assertEquals(120, carBrowser.state.value.textZoom)

        setBrowserUiState(
            browserController,
            browserController.uiState.value.copy(
                history = listOf(BrowserHistoryEntry("https://example.org", "Example", 1000L))
            )
        )
        assertEquals(1, carBrowser.state.value.history.size)
        assertEquals("Example", carBrowser.state.value.history.single().title)
        carBrowser.clearHistory()
        assertTrue(carBrowser.state.value.history.isEmpty())

        val mediaController =
            MediaPlayerController(
                context = createJvmFakeContext(InMemorySharedPreferences()),
                mainDispatcher = { action -> action() }
            )
        mediaController.catalogItems =
            listOf(
                MediaSourceItem(
                    id = "iptv-1",
                    title = "RTP 1",
                    uri = "https://example.com/rtp1.m3u8",
                    category = MediaCategory.IPTV_STREAMS,
                    groupTitle = "Noticias"
                )
            )
        val mediaFlow = getMediaUiStateFlow(mediaController)
        mediaFlow.update {
            it.copy(
                playbackSpeed = 1.25f,
                audioTracks = listOf(MediaTrackOption("a1", "Português", "pt", true)),
                subtitleTracks = listOf(MediaTrackOption("s1", "PT Sub", "pt", false))
            )
        }

        val carMedia = AppCarMediaController(mediaController, testScope) {}
        val mediaState = carMedia.state.value
        assertEquals(1.25f, mediaState.playbackSpeed, 0.001f)
        assertEquals(listOf("Noticias"), mediaState.groups)
        assertEquals(1, mediaState.audioTracks.size)
        assertEquals(1, mediaState.subtitleTracks.size)
        assertEquals("IPTV_STREAMS", mediaState.items.single().category)
        assertEquals("Noticias", mediaState.items.single().group)

        carMedia.setPlaybackSpeed(1.5f)
        assertEquals(1.5f, carMedia.state.value.playbackSpeed, 0.001f)
        carMedia.refreshPlaylists()
    }

    @Test
    fun mirrorControlStateMapperPropagatesTelemetryAndAutoResumeAcrossAllStates() {
        val snapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FIT
            )
        val telemetry =
            MirrorTelemetry(
                actualFps = 59.4f,
                droppedFrames = 2L,
                captureWidth = 1080,
                captureHeight = 2400,
                outputWidth = 1280,
                outputHeight = 720
            )
        val sessionStates =
            listOf(
                MirroringSessionState.WaitingConsent,
                MirroringSessionState.Starting,
                MirroringSessionState.Active(1080, 2400),
                MirroringSessionState.Error("Error")
            )
        sessionStates.forEach { sessionState ->
            val mapped: MirrorControlUiState =
                MirrorControlStateMapper.map(
                    sessionState = sessionState,
                    snapshot = snapshot,
                    telemetry = telemetry,
                    autoResumeEnabled = true
                )
            assertEquals(telemetry, mapped.telemetry)
            assertTrue(mapped.autoResumeEnabled)
        }
    }

    @Test
    fun compositeCarVideoSourceDefersMediaAndBrowserInitializationUntilModeSelected() {
        var mediaCreates = 0
        var browserCreates = 0
        val renderer = createJvmSafeGlMirrorRenderer()
        val source =
            CompositeCarVideoSource(
                renderer = renderer,
                mirrorSessionState = MutableStateFlow<VideoSourceState>(VideoSourceState.Active).asStateFlow(),
                mediaPlayerControllerProvider = {
                    mediaCreates += 1
                    MediaPlayerController(
                        context = createJvmFakeContext(InMemorySharedPreferences()),
                        mainDispatcher = { action -> action() }
                    )
                },
                browserControllerProvider = {
                    browserCreates += 1
                    createJvmSafeOffscreenBrowserController()
                },
                scope = testScope,
                uptimeMsProvider = { 0L },
                displaySizeProvider = { 1080 to 2400 }
            )

        assertEquals(0, mediaCreates)
        assertEquals(0, browserCreates)

        source.updateVisibleArea(0, 0, 1280, 720)
        source.onTouchClick(640f, 360f)
        source.onTouchScroll(0f, 30f)
        source.cycleScaleMode()
        source.cycleRenderQuality()
        assertEquals(0, mediaCreates)
        assertEquals(0, browserCreates)

        source.selectMode(CarVideoSourceMode.MEDIA_PLAYER)
        assertEquals(1, mediaCreates)
        assertEquals(0, browserCreates)

        source.selectMode(CarVideoSourceMode.WEB_BROWSER)
        assertEquals(1, mediaCreates)
        assertEquals(1, browserCreates)
    }

    @Test
    fun keelAutoApplicationHydratesPreferencesWithoutInitializingHeavyControllers() {
        val prefs = InMemorySharedPreferences()
        val store = AppPreferencesStore(createJvmFakeContext(prefs))
        store.saveRenderQuality(MirrorRenderQuality.HIGH_SHARPNESS)
        store.saveScaleMode(ScaleMode.CROP)
        store.saveAutoResumeLastMode(true)
        store.saveLastActiveSourceMode(CarVideoSourceMode.WEB_BROWSER)

        val app = KeelAutoApplication()
        setField(app, "appPreferencesStore\$delegate", lazyOf(store))
        val hydrateMethod = KeelAutoApplication::class.java.getDeclaredMethod("hydratePreferences")
        hydrateMethod.isAccessible = true
        hydrateMethod.invoke(app)

        assertEquals(MirrorRenderQuality.HIGH_SHARPNESS, app.renderQuality.value)
        assertEquals(ScaleMode.CROP, app.scaleMode.value)
        assertTrue(app.autoResumeEnabled.value)
        assertEquals(CarVideoSourceMode.WEB_BROWSER, app.autoResumeTargetMode.value)

        assertFalse(readLazyInitialized(app, "rendererLazy"))
        assertFalse(readLazyInitialized(app, "videoSourceLazy"))
        assertFalse(readLazyInitialized(app, "mediaPlayerControllerLazy"))
        assertFalse(readLazyInitialized(app, "browserControllerLazy"))
        assertFalse(readLazyInitialized(app, "overlayManagerLazy"))

        app.setRenderQuality(MirrorRenderQuality.BALANCED)
        assertEquals(MirrorRenderQuality.BALANCED, app.renderQuality.value)
        assertEquals(MirrorRenderQuality.BALANCED, store.load().renderQuality)
        assertFalse(readLazyInitialized(app, "rendererLazy"))
    }

    private fun readLazyInitialized(target: Any, fieldName: String): Boolean {
        val field = target::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        return (field.get(target) as Lazy<*>).isInitialized()
    }

    private fun readOsdText(renderer: GlMirrorRenderer): String {
        val field = GlMirrorRenderer::class.java.getDeclaredField("osdOverlay")
        field.isAccessible = true
        val overlay = field.get(renderer) ?: return ""
        val textField = overlay::class.java.getDeclaredField("text")
        textField.isAccessible = true
        return textField.get(overlay) as String
    }

    @Suppress("UNCHECKED_CAST")
    private fun getMediaUiStateFlow(
        controller: MediaPlayerController
    ): MutableStateFlow<com.keel.auto.feature.mediaplayer.MediaPlayerUiState> {
        val field = MediaPlayerController::class.java.getDeclaredField("_uiState")
        field.isAccessible = true
        return field.get(controller) as MutableStateFlow<com.keel.auto.feature.mediaplayer.MediaPlayerUiState>
    }

    private fun createJvmSafeGlMirrorRenderer(): GlMirrorRenderer {
        val initialSnapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FIT
            )
        val renderer = allocateWithoutConstructor(GlMirrorRenderer::class.java)
        val scaleFlow = MutableStateFlow(initialSnapshot.scaleMode)
        val qualityFlow = MutableStateFlow(MirrorRenderQuality.BALANCED)
        val snapshotFlow = MutableStateFlow(initialSnapshot)
        val telemetryFlow = MutableStateFlow(MirrorTelemetry())

        setField(renderer, "stateLock", Any())
        setField(renderer, "surfaceLock", Any())
        setField(renderer, "released", AtomicBoolean(false))
        setField(renderer, "surfaceGeneration", AtomicLong(0L))
        setField(renderer, "surfaceWidth", 1280)
        setField(renderer, "surfaceHeight", 720)
        setField(renderer, "sourceWidth", initialSnapshot.phoneWidth)
        setField(renderer, "sourceHeight", initialSnapshot.phoneHeight)
        setField(renderer, "visibleRect", initialSnapshot.visibleRect)
        setField(renderer, "currentScaleMode", initialSnapshot.scaleMode)
        setField(renderer, "currentRenderQuality", MirrorRenderQuality.BALANCED)
        setField(renderer, "_scaleMode", scaleFlow)
        setField(renderer, "scaleMode", scaleFlow.asStateFlow())
        setField(renderer, "_renderQuality", qualityFlow)
        setField(renderer, "renderQuality", qualityFlow.asStateFlow())
        setField(renderer, "_telemetry", telemetryFlow)
        setField(renderer, "telemetry", telemetryFlow.asStateFlow())
        setField(renderer, "_snapshot", snapshotFlow)
        setField(renderer, "snapshot", snapshotFlow.asStateFlow())
        return renderer
    }

    private fun createJvmSafeOffscreenBrowserController(): OffscreenBrowserController {
        val controller = allocateWithoutConstructor(OffscreenBrowserController::class.java)
        val context = createJvmFakeContext(InMemorySharedPreferences())
        val bookmarksStore = BrowserBookmarksStore(context)
        val preferencesStore = BrowserPreferencesStore(context)
        val uiStateFlow = MutableStateFlow(BrowserUiState(bookmarks = bookmarksStore.getBookmarks()))

        setField(controller, "appContext", context)
        setField(controller, "displayManager", null)
        setField(controller, "bookmarksStore", bookmarksStore)
        setField(controller, "preferencesStore", preferencesStore)
        setField(controller, "lock", Any())
        setField(controller, "bookmarkLock", Any())
        setField(controller, "prefsLock", Any())
        setField(controller, "attachGeneration", AtomicLong(0L))
        setField(controller, "released", AtomicBoolean(false))
        setField(controller, "_uiState", uiStateFlow)
        setField(controller, "uiState", uiStateFlow.asStateFlow())
        setField(controller, "_displayWidth", OffscreenBrowserController.DEFAULT_WIDTH)
        setField(controller, "_displayHeight", OffscreenBrowserController.DEFAULT_HEIGHT)
        setField(controller, "presentation", null)
        return controller
    }

    @Suppress("UNCHECKED_CAST")
    private fun setBrowserUiState(controller: OffscreenBrowserController, next: BrowserUiState) {
        val field = OffscreenBrowserController::class.java.getDeclaredField("_uiState")
        field.isAccessible = true
        val flow = field.get(controller) as MutableStateFlow<BrowserUiState>
        flow.update { next }
    }

    private fun createJvmFakeContext(prefs: SharedPreferences?): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this

        override fun getSystemService(name: String): Any? = null

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences? = prefs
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

    private data class PinchCall(val centerX: Float, val centerY: Float, val zoomIn: Boolean, val durationMs: Long)

    private class RecordingInputBridge(
        private val displaySize: Pair<Int, Int>? = null,
        private val globalActionResult: Boolean = true
    ) : InputBridge {
        val globalActions = mutableListOf<GlobalInputAction>()
        val pinchCalls = mutableListOf<PinchCall>()

        override fun currentDisplaySize(): Pair<Int, Int>? = displaySize

        override fun dispatchTap(phoneX: Float, phoneY: Float) = Unit

        override fun dispatchSwipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) = Unit

        override fun dispatchPinchZoom(centerX: Float, centerY: Float, zoomIn: Boolean, durationMs: Long) {
            pinchCalls += PinchCall(centerX, centerY, zoomIn, durationMs)
        }

        override fun performGlobalAction(action: GlobalInputAction): Boolean {
            globalActions += action
            return globalActionResult
        }
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val values = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = values.toMutableMap()

        override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            values[key] as? MutableSet<String> ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue

        override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue

        override fun contains(key: String?): Boolean = values.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }

            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
                if (key != null) pending[key] = values
            }

            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }

            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }

            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }

            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }

            override fun remove(key: String?) = apply { if (key != null) pending[key] = REMOVED }

            override fun clear() = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) values.clear()
                pending.forEach { (k, v) -> if (v === REMOVED) values.remove(k) else values[k] = v }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        private companion object {
            val REMOVED = Any()
        }
    }
}
