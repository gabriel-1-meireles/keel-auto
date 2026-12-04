package com.keel.auto.carbridge

import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.service.quicksettings.Tile
import com.keel.auto.AutoDndController
import com.keel.auto.MirrorQuickSettingsTileService
import com.keel.auto.core.carbridge.CarVideoSourceMode
import com.keel.auto.core.carbridge.CarViewportMode
import com.keel.auto.core.carbridge.VideoSourceState
import com.keel.auto.core.mirroring.GlMirrorRenderer
import com.keel.auto.core.mirroring.MirrorBrightnessBoost
import com.keel.auto.core.mirroring.MirrorRenderQuality
import com.keel.auto.core.mirroring.MirrorViewportMode
import com.keel.auto.core.mirroring.MirrorVisualConfig
import com.keel.auto.core.mirroring.MirroringSessionState
import com.keel.auto.core.mirroring.ScaleMode
import com.keel.auto.core.mirroring.TransformCalculator
import com.keel.auto.core.mirroring.ViewportRect
import com.keel.auto.feature.browser.OffscreenBrowserController
import com.keel.auto.feature.launcher.AppCatalogRepository
import com.keel.auto.feature.mediaplayer.MediaPlayerController
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for Phase 8 Mirroring Pro `:app` wiring:
 * mirror fling/pinch gestures, one-shot long-press, surface-detach auto-pause,
 * Auto-DND save/restore, and Quick Settings Tile state mapping.
 */
class Phase8MirrorProWiringTest {
    @Test
    fun mirrorOneShotLongPressAndDetachAutoPauseWorkDeterministically() {
        val harness = createSourceHarness()
        assertEquals(CarVideoSourceMode.SCREEN_MIRROR, harness.source.activeMode.value)

        assertTrue(harness.source.armNextTapLongPress())
        assertTrue(harness.source.nextTapLongPressArmed.value)
        harness.source.onTouchClick(640f, 360f)
        assertFalse(harness.source.nextTapLongPressArmed.value)
        assertEquals(1, harness.longPresses.size)
        assertEquals(0, harness.taps.size)

        harness.source.onTouchClick(640f, 360f)
        assertEquals(1, harness.taps.size)

        harness.source.detachOutputSurface()
        assertEquals(1, harness.pausedCalls)
        assertEquals(0, harness.resumedCalls)
    }

    @Test
    fun mirrorFlingAndDebouncedPinchScaleDispatchGestures() {
        val harness = createSourceHarness()
        harness.source.onTouchFling(0f, -1800f)
        assertEquals(1, harness.swipes.size)

        harness.nowMs = 2000L
        harness.source.onTouchScale(640f, 360f, 1.25f)
        harness.source.onTouchScale(640f, 360f, 1.30f)
        harness.nowMs = 2200L
        harness.source.onTouchScale(640f, 360f, 0.80f)
        assertEquals(2, harness.pinches.size)
        assertTrue(harness.pinches[0].third)
        assertFalse(harness.pinches[1].third)
    }

    @Test
    fun virtualCursorClickAndLongPressRespectUvCropAndGlRotation() {
        val harness = createSourceHarness(
            cropTop = 0.10f,
            cropBottom = 0.10f,
            rotationDegrees = 0
        )
        assertTrue(harness.source.toggleCursorMode())
        // Move cursor to top-left corner (normX=0, normY=0) inside drawnRect.
        harness.source.onTouchScroll(-2000f, -2000f)
        harness.source.onTouchClick(0f, 0f)
        assertEquals(1, harness.taps.size)
        // With 10% top crop on 2400px tall phone, top safe-margin cursor (~0.01 normY) maps to ~259px (not 24px).
        val mappedTapY = harness.taps.first().second
        assertTrue("Expected cropped Y in 240..270, got $mappedTapY", mappedTapY in 240f..270f)

        assertTrue(harness.source.triggerLongPressAtCursor())
        assertEquals(1, harness.longPresses.size)
        assertEquals(mappedTapY, harness.longPresses.first().second, 0.5f)
    }

    @Test
    fun menuPillTapAndSafeAreaMarginTapWakeMenuWithoutClickingContent() {
        val harness = createSourceHarness()
        var wakeCount = 0
        harness.source.setMenuWakeHandler { wakeCount += 1 }
        assertEquals(CarViewportMode.FULL_SCREEN, harness.source.currentViewportMode())

        // Establish stable area and auto-hide bars -> Menu pill appears in top-left.
        harness.source.updateStableArea(0, 108, 1200, 720)
        harness.source.updateVisibleArea(0, 108, 1200, 720)
        harness.source.updateVisibleArea(0, 0, 1280, 720)

        // Tapping the Menu pill wakes the menu and absorbs the tap (zero phone clicks).
        harness.source.onTouchClick(40f, 30f)
        assertEquals(1, wakeCount)
        assertEquals(0, harness.taps.size)

        // Tapping normal content passes through directly on the first tap.
        harness.source.onTouchClick(640f, 360f)
        assertEquals(1, wakeCount)
        assertEquals(1, harness.taps.size)

        // Switch to SAFE_AREA and ScaleMode.FILL: outer bar margin taps do NOT wake menu (only Menu pill wakes it).
        assertEquals(CarViewportMode.SAFE_AREA, harness.source.cycleViewportMode())
        harness.source.setScaleMode(com.keel.auto.core.carbridge.CarScaleMode.FILL)
        harness.source.onTouchClick(640f, 40f)
        assertEquals(1, wakeCount)
        assertEquals(2, harness.taps.size)

        // Tapping inside safeArea delivers click to phone normally.
        harness.source.onTouchClick(600f, 400f)
        assertEquals(1, wakeCount)
        assertEquals(3, harness.taps.size)
    }

    private fun createSourceHarness(
        cropTop: Float = 0f,
        cropBottom: Float = 0f,
        rotationDegrees: Int = 0
    ): SourceHarness {
        val renderer = createTestRenderer(cropTop, cropBottom, rotationDegrees)
        val stateFlow = MutableStateFlow<VideoSourceState>(VideoSourceState.Active)
        val harness = SourceHarness()
        harness.source =
            CompositeCarVideoSource(
                renderer = renderer,
                mirrorSessionState = stateFlow.asStateFlow(),
                mediaPlayerControllerProvider = { allocateWithoutConstructor(MediaPlayerController::class.java) },
                browserControllerProvider = { allocateWithoutConstructor(OffscreenBrowserController::class.java) },
                uptimeMsProvider = { harness.nowMs },
                displaySizeProvider = { 1080 to 2400 },
                tapDispatcher = { x, y ->
                    harness.taps += x to y
                    true
                },
                longPressDispatcher = { x, y, d ->
                    harness.longPresses += Triple(x, y, d)
                    true
                },
                swipeDispatcher = { _, _, _, _, d ->
                    harness.swipes += d
                    true
                },
                mirrorSinkRegistrar = {},
                mirrorPauseHandler = { harness.pausedCalls += 1 },
                mirrorResumeHandler = { harness.resumedCalls += 1 },
                pinchZoomDispatcher = { x, y, zoomIn, _ ->
                    harness.pinches += Triple(x, y, zoomIn)
                    true
                },
                sessionActiveProvider = { true }
            )
        return harness
    }

    private class SourceHarness {
        lateinit var source: CompositeCarVideoSource
        var nowMs = 1000L
        var pausedCalls = 0
        var resumedCalls = 0
        val taps = mutableListOf<Pair<Float, Float>>()
        val longPresses = mutableListOf<Triple<Float, Float, Long>>()
        val swipes = mutableListOf<Long>()
        val pinches = mutableListOf<Triple<Float, Float, Boolean>>()
    }

    @Test
    fun autoDndControllerSavesAppliesAndRestoresInterruptionFilterSafely() {
        var policyGranted = false
        var currentFilter = NotificationManager.INTERRUPTION_FILTER_ALL
        val writes = mutableListOf<Int>()
        val fakeContext: Context =
            object : ContextWrapper(null) {
                override fun getApplicationContext(): Context = this
            }
        val controller =
            AutoDndController(
                context = fakeContext,
                policyAccessChecker = { policyGranted },
                filterReader = { currentFilter },
                filterWriter = { filter ->
                    writes += filter
                    currentFilter = filter
                    true
                }
            )

        assertFalse(controller.syncForMirroring(mirroringActive = true, autoDndEnabled = true))
        assertTrue(writes.isEmpty())

        policyGranted = true
        assertTrue(controller.syncForMirroring(mirroringActive = true, autoDndEnabled = true))
        assertTrue(controller.isAppliedByMirroring.value)
        assertEquals(listOf(NotificationManager.INTERRUPTION_FILTER_PRIORITY), writes)

        assertFalse(controller.syncForMirroring(mirroringActive = false, autoDndEnabled = true))
        assertFalse(controller.isAppliedByMirroring.value)
        assertEquals(
            listOf(NotificationManager.INTERRUPTION_FILTER_PRIORITY, NotificationManager.INTERRUPTION_FILTER_ALL),
            writes
        )
    }

    @Test
    fun quickSettingsTileMapsSessionStatesCorrectly() {
        assertEquals(
            Tile.STATE_ACTIVE,
            MirrorQuickSettingsTileService.resolveTileState(MirroringSessionState.Active(1280, 720))
        )
        assertEquals(
            Tile.STATE_UNAVAILABLE,
            MirrorQuickSettingsTileService.resolveTileState(MirroringSessionState.Starting)
        )
        assertEquals(
            Tile.STATE_INACTIVE,
            MirrorQuickSettingsTileService.resolveTileState(MirroringSessionState.WaitingConsent)
        )
        assertEquals(
            Tile.STATE_INACTIVE,
            MirrorQuickSettingsTileService.resolveTileState(MirroringSessionState.Error("err"))
        )
    }

    @Test
    fun appMirrorProControllerMapsAndCyclesBrightnessBoostPercent() {
        val visualFlow = MutableStateFlow(MirrorVisualConfig(brightnessBoost = MirrorBrightnessBoost.BOOST_20))
        val boolFlow = MutableStateFlow(false)
        var cycles = 0
        val controller =
            AppMirrorProController(
                visualConfigFlow = visualFlow.asStateFlow(),
                nextTapLongPressFlow = boolFlow.asStateFlow(),
                globalDimmerFlow = boolFlow.asStateFlow(),
                autoDndFlow = boolFlow.asStateFlow(),
                appCatalogRepositoryProvider = { allocateWithoutConstructor(AppCatalogRepository::class.java) },
                onTogglePrivacyCurtain = { false },
                onArmNextTapLongPress = { false },
                onToggleCropSystemBars = { false },
                onToggleNightFilter = { false },
                onToggleAmbientPillarbox = { false },
                onToggleGlobalDimmer = { false },
                onToggleAutoDnd = { false },
                onCycleRotation = { 0 },
                onCycleFpsCap = { 60 },
                onCycleOverscan = { 0 },
                onSetCarDarkMode = {},
                onSelectMirrorMode = {},
                onCycleBrightnessBoost = {
                    cycles += 1
                    val next = visualFlow.value.brightnessBoost.next()
                    visualFlow.value = visualFlow.value.copy(brightnessBoost = next)
                    next.percent
                }
            )
        assertEquals(20, controller.displayState.value.brightnessBoostPercent)
        assertEquals(40, controller.cycleBrightnessBoost())
        assertEquals(1, cycles)
        assertEquals(40, controller.displayState.value.brightnessBoostPercent)
    }

    @Test
    fun browserEcoModeSyncsRendererPacingAndViewportAndSurfaceDetachSuspendsBrowser() {
        val renderer = createTestRenderer()
        val largeVisible = ViewportRect(0f, 0f, 1920f, 1080f)
        val largeSnapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1920,
                surfaceHeight = 1080,
                visibleRect = largeVisible,
                sourceWidth = 1920,
                sourceHeight = 1080,
                scaleMode = ScaleMode.FIT
            )
        setField(renderer, "surfaceWidth", 1920)
        setField(renderer, "surfaceHeight", 1080)
        setField(renderer, "visibleRect", largeVisible)
        val snapshotFlow = MutableStateFlow(largeSnapshot)
        setField(renderer, "_snapshot", snapshotFlow)
        setField(renderer, "snapshot", snapshotFlow.asStateFlow())

        val stateFlow = MutableStateFlow<VideoSourceState>(VideoSourceState.Active)
        val browserStateFlow = MutableStateFlow(com.keel.auto.feature.browser.BrowserUiState())
        val browser = allocateWithoutConstructor(OffscreenBrowserController::class.java)
        setField(browser, "lock", Any())
        setField(browser, "attachGeneration", AtomicLong(0L))
        setField(browser, "released", AtomicBoolean(false))
        setField(browser, "_uiState", browserStateFlow)
        setField(browser, "uiState", browserStateFlow.asStateFlow())
        setField(browser, "_displayWidth", 1920)
        setField(browser, "_displayHeight", 1080)

        val source =
            CompositeCarVideoSource(
                renderer = renderer,
                mirrorSessionState = stateFlow.asStateFlow(),
                mediaPlayerControllerProvider = { allocateWithoutConstructor(MediaPlayerController::class.java) },
                browserControllerProvider = { browser },
                mirrorSinkRegistrar = {},
                mirrorPauseHandler = {},
                mirrorResumeHandler = {}
            )

        // Default (ecoMode = false) keeps native 1920x1080; ecoMode = true caps to 1280x720
        assertEquals(1920, source.computeBrowserViewport(ecoMode = false).width)
        assertEquals(1080, source.computeBrowserViewport(ecoMode = false).height)
        assertEquals(1280, source.computeBrowserViewport(ecoMode = true).width)
        assertEquals(720, source.computeBrowserViewport(ecoMode = true).height)

        // Switching to WEB_BROWSER and toggling Eco Mode enables/disables 30 fps pacing on renderer
        source.selectMode(CarVideoSourceMode.WEB_BROWSER)
        assertFalse(readBooleanField(renderer, "browserEcoPacingActive"))
        source.onBrowserEcoModeChanged(true)
        assertTrue(readBooleanField(renderer, "browserEcoPacingActive"))

        // Detaching output surface suspends browser and disables browser Eco pacing until re-attach
        source.detachOutputSurface()
        assertFalse(readBooleanField(renderer, "browserEcoPacingActive"))
        val detachedPaused = readField<AtomicBoolean>(source, "surfaceDetachedPaused")
        assertTrue(detachedPaused.get())
    }

    private fun readBooleanField(target: Any, name: String): Boolean {
        val field = target::class.java.getDeclaredField(name)
        field.isAccessible = true
        return field.getBoolean(target)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> readField(target: Any, name: String): T {
        val field = target::class.java.getDeclaredField(name)
        field.isAccessible = true
        return field.get(target) as T
    }

    private fun createTestRenderer(
        cropTop: Float = 0f,
        cropBottom: Float = 0f,
        rotationDegrees: Int = 0
    ): GlMirrorRenderer {
        val renderer = allocateWithoutConstructor(GlMirrorRenderer::class.java)
        val snapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FIT,
                rotation = com.keel.auto.core.mirroring.MirrorRotation.fromDegrees(rotationDegrees),
                cropInsets = com.keel.auto.core.mirroring.MirrorCropInsets(
                    topFraction = cropTop,
                    bottomFraction = cropBottom
                )
            )
        val snapshotFlow = MutableStateFlow(snapshot)
        val scaleFlow = MutableStateFlow(ScaleMode.FIT)
        val qualityFlow = MutableStateFlow(MirrorRenderQuality.BALANCED)
        val visualFlow = MutableStateFlow(MirrorVisualConfig())
        setField(renderer, "stateLock", Any())
        setField(renderer, "surfaceLock", Any())
        setField(renderer, "released", AtomicBoolean(false))
        setField(renderer, "surfaceGeneration", AtomicLong(0L))
        setField(renderer, "surfaceWidth", 1280)
        setField(renderer, "surfaceHeight", 720)
        setField(renderer, "sourceWidth", 1080)
        setField(renderer, "sourceHeight", 2400)
        setField(renderer, "visibleRect", snapshot.visibleRect)
        setField(renderer, "currentScaleMode", ScaleMode.FIT)
        setField(renderer, "currentVisualConfig", MirrorVisualConfig())
        setField(renderer, "_snapshot", snapshotFlow)
        setField(renderer, "snapshot", snapshotFlow.asStateFlow())
        setField(renderer, "_scaleMode", scaleFlow)
        setField(renderer, "scaleMode", scaleFlow.asStateFlow())
        setField(renderer, "_renderQuality", qualityFlow)
        setField(renderer, "renderQuality", qualityFlow.asStateFlow())
        setField(renderer, "_visualConfig", visualFlow)
        setField(renderer, "visualConfig", visualFlow.asStateFlow())
        assertEquals(MirrorViewportMode.FULL_SCREEN, renderer.visualConfig.value.viewportMode)
        return renderer
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val field = target::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }

    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val f = unsafeClass.getDeclaredField("theUnsafe")
        f.isAccessible = true
        val unsafe = f.get(null)
        val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
        @Suppress("UNCHECKED_CAST")
        return allocate.invoke(unsafe, clazz) as T
    }
}
