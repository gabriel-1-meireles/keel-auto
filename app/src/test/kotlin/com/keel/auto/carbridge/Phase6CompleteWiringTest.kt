package com.keel.auto.carbridge

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.keel.auto.KeelAutoApplication
import com.keel.auto.MirrorControlStateMapper
import com.keel.auto.MirrorControlUiState
import com.keel.auto.core.carbridge.CarBridgeProvider
import com.keel.auto.core.carbridge.CarRenderQuality
import com.keel.auto.core.carbridge.VideoSourceState
import com.keel.auto.core.mirroring.GlMirrorRenderer
import com.keel.auto.core.mirroring.MirrorRenderQuality
import com.keel.auto.core.mirroring.MirroringRuntime
import com.keel.auto.core.mirroring.MirroringSessionState
import com.keel.auto.core.mirroring.ScaleMode
import com.keel.auto.core.mirroring.TransformCalculator
import com.keel.auto.core.mirroring.ViewportRect
import com.keel.auto.feature.browser.BrowserBookmarksStore
import com.keel.auto.feature.browser.BrowserInputRequest
import com.keel.auto.feature.browser.BrowserPreferencesStore
import com.keel.auto.feature.browser.BrowserUiState
import com.keel.auto.feature.browser.OffscreenBrowserController
import com.keel.auto.feature.launcher.AppProfileApplier
import com.keel.auto.feature.launcher.OverlayManagerProvider
import com.keel.auto.feature.mediaplayer.MediaPlayerController
import com.keel.auto.feature.mediaplayer.MediaPlayerControllerProvider
import com.keel.auto.feature.mediaplayer.MediaPlayerRuntime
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 6 JVM unit tests for [CompositeCarVideoSource] render quality, [AppCarBrowserController]
 * bookmark management, [MirrorControlStateMapper] Phase 6 fields, and [KeelAutoApplication] boundaries.
 */
class Phase6CompleteWiringTest {
    private lateinit var testScope: CoroutineScope

    @Before
    fun setUp() {
        MirroringRuntime.resetForTest()
        MediaPlayerRuntime.registerController(null)
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        testScope.cancel()
        MirroringRuntime.resetForTest()
        MediaPlayerRuntime.registerController(null)
    }

    @Test
    fun compositeCarVideoSourceCyclesRenderQualityAndUpdatesGlMirrorRenderer() {
        val renderer = createJvmSafeGlMirrorRenderer()
        val source = createCompositeSource(renderer = renderer)

        assertTrue(source.supportsRenderQuality())
        assertEquals(CarRenderQuality.BALANCED, source.currentRenderQuality())
        assertEquals(MirrorRenderQuality.BALANCED, renderer.renderQuality.value)

        assertEquals(CarRenderQuality.HIGH_SHARPNESS, source.cycleRenderQuality())
        assertEquals(CarRenderQuality.HIGH_SHARPNESS, source.currentRenderQuality())
        assertEquals(MirrorRenderQuality.HIGH_SHARPNESS, renderer.renderQuality.value)

        assertEquals(CarRenderQuality.BALANCED, source.cycleRenderQuality())
        assertEquals(CarRenderQuality.BALANCED, source.currentRenderQuality())
        assertEquals(MirrorRenderQuality.BALANCED, renderer.renderQuality.value)
    }

    @Test
    fun appCarBrowserControllerAddCurrentBookmarkAndRemoveBookmarkUpdateCarState() {
        val browserController = createJvmSafeOffscreenBrowserController()
        val carBrowser = AppCarBrowserController(browserController, testScope) {}
        val initialCount = carBrowser.state.value.bookmarks.size

        setBrowserUiState(
            browserController,
            browserController.uiState.value.copy(
                currentUrl = "https://phase6.example.org/watch",
                pageTitle = "Phase 6 Stream"
            )
        )

        assertTrue(carBrowser.addCurrentBookmark())
        assertEquals(initialCount + 1, carBrowser.state.value.bookmarks.size)
        val added = carBrowser.state.value.bookmarks.last()
        assertEquals("Phase 6 Stream", added.title)
        assertEquals("https://phase6.example.org/watch", added.url)
        assertEquals(carBrowser.state.value.bookmarks.size, browserController.uiState.value.bookmarks.size)

        assertFalse(carBrowser.removeBookmark("missing-bookmark-id"))
        assertTrue(carBrowser.removeBookmark(added.id))
        assertEquals(initialCount, carBrowser.state.value.bookmarks.size)
        assertTrue(carBrowser.state.value.bookmarks.none { it.id == added.id })
        assertTrue(browserController.uiState.value.bookmarks.none { it.id == added.id })
    }

    @Test
    fun appCarBrowserControllerMapsAndClearsActiveInputRequest() {
        val browserController = createJvmSafeOffscreenBrowserController()
        val carBrowser = AppCarBrowserController(browserController, testScope) {}

        val inputRequest =
            BrowserInputRequest(
                requestId = 55L,
                initialText = "hello",
                hint = "Pesquisar",
                isPassword = false,
                submitOnDone = true
            )
        setBrowserUiState(
            browserController,
            browserController.uiState.value.copy(activeInputRequest = inputRequest)
        )

        val mapped = carBrowser.state.value.activeInputRequest
        assertNotNull(mapped)
        assertEquals(55L, mapped!!.requestId)
        assertEquals("hello", mapped.initialText)
        assertEquals("Pesquisar", mapped.hint)
        assertFalse(mapped.isPassword)
        assertTrue(mapped.submitOnDone)

        carBrowser.submitInputText("world", submit = true)
        assertEquals(null, browserController.uiState.value.activeInputRequest)
        assertEquals(null, carBrowser.state.value.activeInputRequest)

        setBrowserUiState(
            browserController,
            browserController.uiState.value.copy(activeInputRequest = inputRequest.copy(requestId = 56L))
        )
        assertEquals(56L, carBrowser.state.value.activeInputRequest?.requestId)
        carBrowser.dismissInputRequest()
        assertEquals(null, carBrowser.state.value.activeInputRequest)
    }

    @Test
    fun mirrorControlStateMapperPropagatesRenderQualityAndBrowserTextZoomAcrossAllStates() {
        val snapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FIT
            )
        val states =
            listOf(
                MirroringSessionState.WaitingConsent,
                MirroringSessionState.Starting,
                MirroringSessionState.Active(captureWidth = 1080, captureHeight = 2400),
                MirroringSessionState.Error("Projection failed")
            )

        states.forEach { sessionState ->
            val defaults = MirrorControlStateMapper.map(sessionState, snapshot)
            assertEquals(MirrorRenderQuality.BALANCED, defaults.renderQuality)
            assertEquals(MirrorControlUiState.DEFAULT_TEXT_ZOOM, defaults.browserTextZoom)

            val mapped =
                MirrorControlStateMapper.map(
                    sessionState = sessionState,
                    snapshot = snapshot,
                    renderQuality = MirrorRenderQuality.HIGH_SHARPNESS,
                    browserTextZoom = 150
                )
            assertEquals(MirrorRenderQuality.HIGH_SHARPNESS, mapped.renderQuality)
            assertEquals(150, mapped.browserTextZoom)
        }

        assertTrue(MirrorControlStateMapper.map(states[0], snapshot) is MirrorControlUiState.Ready)
        assertTrue(MirrorControlStateMapper.map(states[1], snapshot) is MirrorControlUiState.Loading)
        assertTrue(MirrorControlStateMapper.map(states[2], snapshot) is MirrorControlUiState.Active)
        assertTrue(MirrorControlStateMapper.map(states[3], snapshot) is MirrorControlUiState.Error)
    }

    @Test
    fun keelAutoApplicationPreservesModuleBoundaryAndLazyJvmConstruction() {
        assertEquals("com.keel.auto", KeelAutoApplication::class.java.packageName)
        assertTrue(CarBridgeProvider::class.java.isAssignableFrom(KeelAutoApplication::class.java))
        assertTrue(OverlayManagerProvider::class.java.isAssignableFrom(KeelAutoApplication::class.java))
        assertTrue(AppProfileApplier::class.java.isAssignableFrom(KeelAutoApplication::class.java))
        assertTrue(MediaPlayerControllerProvider::class.java.isAssignableFrom(KeelAutoApplication::class.java))

        val app = KeelAutoApplication()
        assertNotNull(app)
        val expectedMethods =
            listOf(
                "getRenderQuality",
                "setRenderQuality",
                "addCurrentBrowserBookmark",
                "removeBrowserBookmark",
                "setBrowserTextZoom",
                "importM3uFromUrl",
                "importM3uFromContentUri",
                "addLocalMediaUri",
                "toggleMediaFavorite",
                "removeMediaItem",
                "selectMediaItem"
            )
        val declaredNames = KeelAutoApplication::class.java.methods.map { it.name }.toSet()
        expectedMethods.forEach { methodName ->
            assertTrue("Missing KeelAutoApplication method: $methodName", methodName in declaredNames)
        }
    }

    private fun createCompositeSource(renderer: GlMirrorRenderer): CompositeCarVideoSource {
        val mediaPlayerController =
            MediaPlayerController(
                context = createJvmFakeContext(),
                mainDispatcher = { action -> action() }
            )
        return CompositeCarVideoSource(
            renderer = renderer,
            mirrorSessionState = MutableStateFlow<VideoSourceState>(VideoSourceState.Active).asStateFlow(),
            mediaPlayerController = mediaPlayerController,
            browserController = createJvmSafeOffscreenBrowserController(),
            scope = testScope
        )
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
        setField(renderer, "_snapshot", snapshotFlow)
        setField(renderer, "snapshot", snapshotFlow.asStateFlow())
        return renderer
    }

    private fun createJvmSafeOffscreenBrowserController(): OffscreenBrowserController {
        val controller = allocateWithoutConstructor(OffscreenBrowserController::class.java)
        val context = createJvmFakeContext()
        val store = BrowserBookmarksStore(context)
        val uiStateFlow = MutableStateFlow(BrowserUiState(bookmarks = store.getBookmarks()))

        setField(controller, "appContext", context)
        setField(controller, "displayManager", null)
        setField(controller, "bookmarksStore", store)
        setField(controller, "preferencesStore", BrowserPreferencesStore(context))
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

    private fun createJvmFakeContext(): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this

        override fun getSystemService(name: String): Any? = null

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences? = null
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
}
