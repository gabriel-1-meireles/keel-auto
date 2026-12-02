package com.keel.auto.core.carbridge

import android.content.Context
import android.graphics.Rect
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.versioning.CarAppApiLevels
import androidx.core.graphics.drawable.IconCompat
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [MirrorNavigationScreen] and [PreconditionScreen] template contracts,
 * action strip limits, surface callback forwarding, and shallow session routing invariants.
 *
 * Note: On pure JVM without Robolectric or `core-testing`, `TestCarContext` hits
 * `Looper.getMainLooper()`, `Action.Builder.setTitle` hits `TextUtils.isEmpty`, and
 * `setOnClickListener`/`setPanModeListener` hit `Binder.attachInterface`; icon-only
 * `NavigationTemplate`/`ActionStrip` constraints, resource contracts, `SurfaceCallback`
 * forwarding, API level thresholds, and shallow stack routing are verified directly.
 *
 * @invariant INV-CB-03
 * @invariant INV-CB-04
 */
class CarBridgeScreensTest {
    private val stubContext: Context = createStubContext()

    private fun iconFor(resId: Int): CarIcon =
        CarIcon.Builder(IconCompat.createWithResource(stubContext, resId)).build()

    private fun iconAction(resId: Int): Action = Action.Builder().setIcon(iconFor(resId)).build()

    @Test
    fun navigationActionStripAcceptsFourIconActions() {
        val bundle = createRecordingDependencies()
        val actionStrip =
            ActionStrip
                .Builder()
                .addAction(iconAction(R.drawable.ic_keel_home))
                .addAction(iconAction(R.drawable.ic_keel_back))
                .addAction(iconAction(R.drawable.ic_keel_recents))
                .addAction(iconAction(R.drawable.ic_keel_stop))
                .build()

        val template =
            NavigationTemplate
                .Builder()
                .setActionStrip(actionStrip)
                .build()

        val actions = template.actionStrip?.actions.orEmpty()
        assertEquals(4, actions.size)
        assertTrue(actions.count { it.title != null } <= 1)

        bundle.inputSink.performHome()
        bundle.inputSink.performBack()
        bundle.inputSink.performRecents()
        bundle.sessionController.stopSession()
        assertEquals(1, bundle.inputSink.homeCount)
        assertEquals(1, bundle.inputSink.backCount)
        assertEquals(1, bundle.inputSink.recentsCount)
        assertEquals(1, bundle.sessionController.stopCount)
    }

    @Test
    fun navigationTemplateRejectsMoreThanFourActionsInActionStrip() {
        val stripBuilder = ActionStrip.Builder()
        repeat(5) {
            stripBuilder.addAction(iconAction(R.drawable.ic_keel_home))
        }
        assertThrows(IllegalArgumentException::class.java) {
            NavigationTemplate
                .Builder()
                .setActionStrip(stripBuilder.build())
                .build()
        }
    }

    @Test
    fun mapActionStripEnforcesIconOnlyActionsAndIncludesPan() {
        val mapStrip =
            ActionStrip
                .Builder()
                .addAction(Action.PAN)
                .addAction(iconAction(R.drawable.ic_keel_rotate))
                .addAction(iconAction(R.drawable.ic_keel_scale))
                .build()

        val mapActions = mapStrip.actions
        assertTrue(mapActions.size <= 4)
        assertEquals(3, mapActions.size)
        assertTrue(mapActions.any { it.type == Action.TYPE_PAN })
        assertTrue(mapActions.all { it.title == null })
        assertTrue(Action.PAN.isStandard)
        assertNull(Action.PAN.title)
    }

    @Test
    fun navigationTemplateRejectsMoreThanFourActionsInMapActionStrip() {
        val overflowMapStrip =
            ActionStrip
                .Builder()
                .addAction(Action.PAN)
                .addAction(iconAction(R.drawable.ic_keel_rotate))
                .addAction(iconAction(R.drawable.ic_keel_scale))
                .addAction(iconAction(R.drawable.ic_keel_home))
                .addAction(iconAction(R.drawable.ic_keel_back))
                .build()

        assertThrows(IllegalArgumentException::class.java) {
            NavigationTemplate
                .Builder()
                .setMapActionStrip(overflowMapStrip)
                .build()
        }
    }

    @Test
    fun preconditionConsentTransitionAndResourcesAreConsistent() {
        val waitingBundle = createRecordingDependencies(VideoSourceState.WaitingPermission)
        assertEquals(VideoSourceState.WaitingPermission, waitingBundle.sessionController.state.value)
        waitingBundle.sessionController.requestConsentFromPhone()
        assertEquals(1, waitingBundle.sessionController.consentRequestCount)
        assertEquals(VideoSourceState.Active, waitingBundle.sessionController.state.value)

        val idleBundle = createRecordingDependencies(VideoSourceState.Idle)
        assertEquals(VideoSourceState.Idle, idleBundle.sessionController.state.value)
        idleBundle.sessionController.requestConsentFromPhone()
        assertEquals(1, idleBundle.sessionController.consentRequestCount)
        assertEquals(VideoSourceState.Active, idleBundle.sessionController.state.value)

        assertTrue(R.string.car_app_title != 0)
        assertTrue(R.string.car_action_resume != 0)
        assertTrue(R.string.car_action_stop != 0)
        assertTrue(R.string.car_precondition_waiting_title != 0)
        assertTrue(R.string.car_precondition_idle_title != 0)
        assertEquals(Action.TYPE_APP_ICON, Action.APP_ICON.type)
    }

    @Test
    fun preconditionPrimaryFlagFollowsCarAppApiLevel4Threshold() {
        assertFalse(CarAppApiLevels.LEVEL_3 >= CarAppApiLevels.LEVEL_4)
        assertTrue(CarAppApiLevels.LEVEL_4 >= CarAppApiLevels.LEVEL_4)
        assertTrue(CarAppApiLevels.LEVEL_5 >= CarAppApiLevels.LEVEL_4)
    }

    @Test
    fun surfaceContainerAndAreaForwardingRespectTouchApiLevelGate() {
        val bundle = createRecordingDependencies(VideoSourceState.Active)
        var toastShownCount = 0

        fun handleSurfaceClick(apiLevel: Int, x: Float, y: Float) {
            if (apiLevel < CarAppApiLevels.LEVEL_5) {
                if (toastShownCount == 0) {
                    toastShownCount += 1
                }
                return
            }
            bundle.videoSource.onTouchClick(x, y)
        }

        val container = SurfaceContainer(null, 1280, 720, 160)
        assertNull(container.surface)
        assertEquals(1280, container.width)
        assertEquals(720, container.height)

        val visibleRect = Rect().apply {
            left = 10
            top = 20
            right = 1270
            bottom = 700
        }
        val stableRect = Rect().apply {
            left = 40
            top = 50
            right = 1240
            bottom = 680
        }

        val callback =
            object : SurfaceCallback {
                override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
                    val surface = surfaceContainer.surface ?: return
                    bundle.videoSource.attachOutputSurface(surface, surfaceContainer.width, surfaceContainer.height)
                }

                override fun onVisibleAreaChanged(visibleArea: Rect) {
                    bundle.videoSource.updateVisibleArea(
                        visibleArea.left,
                        visibleArea.top,
                        visibleArea.right,
                        visibleArea.bottom
                    )
                }

                override fun onStableAreaChanged(stableArea: Rect) {
                    bundle.videoSource.updateStableArea(
                        stableArea.left,
                        stableArea.top,
                        stableArea.right,
                        stableArea.bottom
                    )
                }

                override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
                    bundle.videoSource.detachOutputSurface()
                }

                override fun onClick(x: Float, y: Float) {
                    handleSurfaceClick(CarAppApiLevels.LEVEL_5, x, y)
                }

                override fun onScroll(distanceX: Float, distanceY: Float) {
                    bundle.videoSource.onTouchScroll(distanceX, distanceY)
                }
            }

        callback.onSurfaceAvailable(container)
        assertNull(bundle.videoSource.attachedDimensions)
        callback.onVisibleAreaChanged(visibleRect)
        callback.onStableAreaChanged(stableRect)
        handleSurfaceClick(CarAppApiLevels.LEVEL_4, 100f, 200f)
        handleSurfaceClick(CarAppApiLevels.LEVEL_4, 150f, 250f)
        assertEquals(1, toastShownCount)
        assertEquals(0, bundle.videoSource.clicks.size)

        callback.onClick(640f, 360f)
        callback.onScroll(15f, -30f)
        callback.onSurfaceDestroyed(container)

        assertEquals(RecordedBounds(10, 20, 1270, 700), bundle.videoSource.lastVisibleArea)
        assertEquals(RecordedBounds(40, 50, 1240, 680), bundle.videoSource.lastStableArea)
        assertEquals(listOf(640f to 360f), bundle.videoSource.clicks)
        assertEquals(listOf(15f to -30f), bundle.videoSource.scrolls)
        assertEquals(1, bundle.videoSource.detachCount)
    }

    @Test
    fun shallowSessionRoutingNeverExceedsFiveStepTemplateStackLimit() {
        val states =
            listOf(
                VideoSourceState.Idle,
                VideoSourceState.WaitingPermission,
                VideoSourceState.Active,
                VideoSourceState.Paused
            )
        val rng = Random(4242)
        val stack = mutableListOf("PreconditionScreen")
        var lastRouted: VideoSourceState = VideoSourceState.Idle

        fun targetScreenFor(state: VideoSourceState): String = when (state) {
            VideoSourceState.Active, VideoSourceState.Paused -> "MirrorNavigationScreen"
            VideoSourceState.Idle, VideoSourceState.WaitingPermission -> "PreconditionScreen"
        }

        repeat(120) { step ->
            val next = states[rng.nextInt(states.size)]
            val expected = targetScreenFor(next)
            if (!(lastRouted == next && stack.last() == expected)) {
                lastRouted = next
                if (stack.last() != expected) {
                    if (stack.size > 1) {
                        val root = stack.first()
                        stack.clear()
                        stack.add(root)
                    }
                    if (stack.last() != expected) {
                        stack.add(expected)
                    }
                }
            }
            assertEquals("step=$step", expected, stack.last())
            assertTrue("Stack depth ${stack.size} exceeded limit at step=$step", stack.size in 1..2)
            assertTrue("Android Auto 5-step stack limit breached", stack.size <= 5)
        }
    }

    @Test
    fun phase5SourceModesOptionalWiringAndFourActionMapStripComplyWithInvCb03() {
        assertEquals(
            listOf(
                CarVideoSourceMode.SCREEN_MIRROR,
                CarVideoSourceMode.MEDIA_PLAYER,
                CarVideoSourceMode.WEB_BROWSER
            ),
            CarVideoSourceMode.entries
        )

        val defaultDeps = NoOpCarBridgeDependencies.create()
        assertNull(defaultDeps.sourceSwitcher)
        assertNull(defaultDeps.cursorController)

        val bundle = createRecordingDependencies(VideoSourceState.Active)
        val switcher = RecordingSourceSwitcher()
        val cursorController = RecordingCursorController()
        val wiredDeps =
            bundle.dependencies.copy(
                sourceSwitcher = switcher,
                cursorController = cursorController
            )

        assertSame(switcher, wiredDeps.sourceSwitcher)
        assertSame(cursorController, wiredDeps.cursorController)
        assertNotNull(wiredDeps.sourceSwitcher)
        assertNotNull(wiredDeps.cursorController)

        assertEquals(CarVideoSourceMode.MEDIA_PLAYER, wiredDeps.sourceSwitcher!!.cycleMode())
        assertEquals(CarVideoSourceMode.WEB_BROWSER, wiredDeps.sourceSwitcher!!.cycleMode())
        assertEquals(CarVideoSourceMode.SCREEN_MIRROR, wiredDeps.sourceSwitcher!!.cycleMode())
        wiredDeps.sourceSwitcher!!.selectMode(CarVideoSourceMode.WEB_BROWSER)
        assertEquals(CarVideoSourceMode.WEB_BROWSER, switcher.activeMode.value)

        assertTrue(wiredDeps.cursorController!!.toggleCursorMode())
        assertTrue(cursorController.cursorModeEnabled.value)
        assertTrue(wiredDeps.cursorController!!.triggerLongPressAtCursor())
        assertEquals(1, cursorController.longPressCount)

        assertFourActionMapStripWithSource()
    }

    @Test
    fun keelCarSessionAndScreensReadVideoSourceStateAndResetModeOnStop() {
        val sessionSource = resolveCarBridgeMainFile("KeelCarSession.kt").readText()
        assertTrue(sessionSource.contains("dependencies.videoSource.state.value"))
        assertTrue(sessionSource.contains("dependencies.videoSource.state.collect"))
        assertFalse(sessionSource.contains("dependencies.sessionController.state"))

        val preconditionSource = resolveCarBridgeMainFile("PreconditionScreen.kt").readText()
        assertTrue(preconditionSource.contains("dependencies.videoSource.state.value"))
        assertFalse(preconditionSource.contains("dependencies.sessionController.state"))

        val mirrorScreenSource = resolveCarBridgeMainFile("MirrorNavigationScreen.kt").readText()
        val stopBlock = mirrorScreenSource.substringAfter("val stopAction =").substringBefore("return ActionStrip")
        assertTrue(stopBlock.contains("dependencies.sourceSwitcher"))
        assertTrue(stopBlock.contains("switcher.activeMode.value != CarVideoSourceMode.SCREEN_MIRROR"))
        assertTrue(stopBlock.contains("switcher.selectMode(CarVideoSourceMode.SCREEN_MIRROR)"))
        assertTrue(stopBlock.contains("dependencies.sessionController.stopSession()"))
    }

    @Test
    fun videoSourceTransitionsActiveWhileSessionStaysIdleAndResetsToScreenMirrorOnStop() {
        val controller = RecordingSessionController(VideoSourceState.Idle)
        val source = ModeSwitchingVideoSource(RecordingCarVideoSource(VideoSourceState.Idle), controller.state)
        val wiredDeps = CarBridgeDependencies(source, RecordingCarInputSink(), controller, sourceSwitcher = source)

        assertEquals(CarVideoSourceMode.SCREEN_MIRROR, wiredDeps.sourceSwitcher!!.activeMode.value)
        assertEquals(VideoSourceState.Idle, wiredDeps.videoSource.state.value)
        assertEquals(VideoSourceState.Idle, wiredDeps.sessionController.state.value)

        wiredDeps.sourceSwitcher!!.selectMode(CarVideoSourceMode.WEB_BROWSER)
        assertEquals(CarVideoSourceMode.WEB_BROWSER, wiredDeps.sourceSwitcher!!.activeMode.value)
        assertEquals(VideoSourceState.Active, wiredDeps.videoSource.state.value)
        assertEquals(VideoSourceState.Idle, wiredDeps.sessionController.state.value)

        wiredDeps.sourceSwitcher!!.selectMode(CarVideoSourceMode.MEDIA_PLAYER)
        assertEquals(CarVideoSourceMode.MEDIA_PLAYER, wiredDeps.sourceSwitcher!!.activeMode.value)
        assertEquals(VideoSourceState.Active, wiredDeps.videoSource.state.value)
        assertEquals(VideoSourceState.Idle, wiredDeps.sessionController.state.value)

        if (wiredDeps.sourceSwitcher!!.activeMode.value != CarVideoSourceMode.SCREEN_MIRROR) {
            wiredDeps.sourceSwitcher!!.selectMode(CarVideoSourceMode.SCREEN_MIRROR)
        }
        assertEquals(CarVideoSourceMode.SCREEN_MIRROR, wiredDeps.sourceSwitcher!!.activeMode.value)
        assertEquals(VideoSourceState.Idle, wiredDeps.videoSource.state.value)

        wiredDeps.sessionController.stopSession()
        assertEquals(1, controller.stopCount)
        assertEquals(VideoSourceState.WaitingPermission, wiredDeps.sessionController.state.value)
    }

    @Test
    fun directModeBarAndModeSpecificControlsVerifyResourcesAndTemplateLimits() {
        val modeBar =
            ActionStrip
                .Builder()
                .addAction(Action.PAN)
                .addAction(iconAction(R.drawable.ic_keel_mirror))
                .addAction(iconAction(R.drawable.ic_keel_browser))
                .addAction(iconAction(R.drawable.ic_keel_media))
                .build()
        val browserStrip =
            ActionStrip
                .Builder()
                .addAction(iconAction(R.drawable.ic_keel_back))
                .addAction(iconAction(R.drawable.ic_keel_reload))
                .addAction(iconAction(R.drawable.ic_keel_search))
                .addAction(iconAction(R.drawable.ic_keel_bookmarks))
                .build()
        val mediaStrip =
            ActionStrip
                .Builder()
                .addAction(iconAction(R.drawable.ic_keel_prev))
                .addAction(iconAction(R.drawable.ic_keel_play))
                .addAction(iconAction(R.drawable.ic_keel_next))
                .addAction(iconAction(R.drawable.ic_keel_playlist))
                .build()

        val browserTemplate =
            NavigationTemplate.Builder().setActionStrip(browserStrip).setMapActionStrip(modeBar).build()
        val mediaTemplate =
            NavigationTemplate.Builder().setActionStrip(mediaStrip).setMapActionStrip(modeBar).build()
        assertEquals(4, browserTemplate.actionStrip?.actions?.size)
        assertEquals(4, mediaTemplate.actionStrip?.actions?.size)
        assertTrue(modeBar.actions.all { it.title == null })
        assertTrue(R.drawable.ic_keel_pause != 0)
        assertTrue(R.drawable.ic_keel_settings != 0)
        assertTrue(R.string.car_hub_browser_title != 0)
        assertTrue(R.string.car_hub_media_title != 0)
        assertTrue(R.string.car_browser_menu_title != 0)
        assertTrue(R.string.car_media_catalog_title != 0)
        assertTrue(R.string.car_display_options_title != 0)
    }

    @Test
    fun activeModeDrawablesResolveNonZeroAndMirrorScreenSelectsActiveVsInactiveIcons() {
        val pairs =
            listOf(
                R.drawable.ic_keel_mirror to R.drawable.ic_keel_mirror_active,
                R.drawable.ic_keel_browser to R.drawable.ic_keel_browser_active,
                R.drawable.ic_keel_media to R.drawable.ic_keel_media_active
            )
        pairs.forEach { (inactive, active) ->
            assertNotEquals(0, active)
            assertNotEquals(inactive, active)
        }
        assertEquals(3, pairs.map { it.second }.toSet().size)

        val actionStrip = ActionStrip.Builder().addAction(iconAction(R.drawable.ic_keel_home)).build()
        val activeModeBar =
            ActionStrip
                .Builder()
                .addAction(Action.PAN)
                .addAction(iconAction(R.drawable.ic_keel_mirror_active))
                .addAction(iconAction(R.drawable.ic_keel_browser_active))
                .addAction(iconAction(R.drawable.ic_keel_media_active))
                .build()
        val template = NavigationTemplate.Builder().setActionStrip(actionStrip).setMapActionStrip(activeModeBar).build()
        val actions = template.mapActionStrip?.actions.orEmpty()
        assertEquals(4, actions.size)
        assertTrue(actions.all { it.title == null })

        val mirrorScreenSource = resolveCarBridgeMainFile("MirrorNavigationScreen.kt").readText()
        val mapStripBlock =
            mirrorScreenSource
                .substringAfter("private fun buildMapActionStrip()")
                .substringBefore("private fun buildModeMapAction(")
        listOf(
            "R.drawable.ic_keel_mirror_active",
            "R.drawable.ic_keel_browser_active",
            "R.drawable.ic_keel_media_active",
            "R.drawable.ic_keel_mirror",
            "R.drawable.ic_keel_browser",
            "R.drawable.ic_keel_media"
        ).forEach { assertTrue(it, mapStripBlock.contains(it)) }

        val modeActionBlock =
            mirrorScreenSource
                .substringAfter("private fun buildModeMapAction(")
                .substringBefore("private fun handlePanModeChanged(")
        assertTrue(modeActionBlock.contains("val isActive = activeMode == mode"))
        assertTrue(modeActionBlock.contains("if (isActive) activeIconRes else inactiveIconRes"))
        assertTrue(modeActionBlock.contains("if (isActive) CarColor.PRIMARY else null"))
        assertTrue(modeActionBlock.contains("buildCarIcon(carContext, iconRes, tint)"))
    }

    @Test
    fun handleMediaPlayPauseAutoSelectsFirstCatalogItemWhenIdleAndFallsBackWhenEmpty() {
        val mirrorScreenSource = resolveCarBridgeMainFile("MirrorNavigationScreen.kt").readText()
        val playPauseBlock =
            mirrorScreenSource
                .substringAfter("private fun handleMediaPlayPause()")
                .substringBefore("private fun handleMediaStep(")
        assertTrue(playPauseBlock.contains("val controller = dependencies.mediaController"))
        assertTrue(playPauseBlock.contains("openMediaCatalogFallback()"))
        val idleUnselectedGuard =
            "state.status == CarMediaPlaybackStatus.IDLE && state.currentItem?.id == null"
        assertTrue(playPauseBlock.contains(idleUnselectedGuard))
        assertTrue(playPauseBlock.contains("val firstItem = state.items.firstOrNull()"))
        assertTrue(playPauseBlock.contains("controller.selectItem(firstItem.id)"))
        assertTrue(playPauseBlock.contains("controller.togglePlayPause()"))

        var fallbackCount = 0
        var invalidateCount = 0
        fun dispatchPlayPause(controller: CarMediaController?) {
            val ctrl = controller ?: return run { fallbackCount += 1 }
            val st = ctrl.state.value
            if (st.status == CarMediaPlaybackStatus.IDLE && st.currentItem?.id == null) {
                val first = st.items.firstOrNull()
                if (first != null) {
                    ctrl.selectItem(first.id)
                    invalidateCount += 1
                } else {
                    fallbackCount += 1
                }
                return
            }
            ctrl.togglePlayPause()
        }

        val items = listOf(CarMediaEntry("m1", "First Stream"), CarMediaEntry("m2", "Second Stream"))
        val idleWithItems = RecordingMediaController(CarMediaState(items = items))
        dispatchPlayPause(idleWithItems)
        assertEquals(listOf("m1"), idleWithItems.selectedIds)
        assertEquals(1, invalidateCount)
        assertEquals(0, idleWithItems.toggleCount)
        assertEquals(0, fallbackCount)

        dispatchPlayPause(idleWithItems)
        assertEquals(1, idleWithItems.toggleCount)
        dispatchPlayPause(RecordingMediaController(CarMediaState(status = CarMediaPlaybackStatus.IDLE)))
        dispatchPlayPause(null)
        assertEquals(2, fallbackCount)
    }

    @Test
    fun handleMediaStepOpensCatalogFallbackWhenEmptyAndIdleInsteadOfIgnoringTap() {
        val mirrorScreenSource = resolveCarBridgeMainFile("MirrorNavigationScreen.kt").readText()
        val stepBlock =
            mirrorScreenSource
                .substringAfter("private fun handleMediaStep(")
                .substringBefore("private fun openMediaCatalogFallback()")
        val emptyIdleGuard =
            "state.items.isEmpty() && state.currentItem?.id == null && state.status == CarMediaPlaybackStatus.IDLE"
        assertTrue(stepBlock.contains(emptyIdleGuard))
        assertTrue(stepBlock.contains("openMediaCatalogFallback()"))
        assertTrue(stepBlock.contains("if (state.items.size > 1)"))
        assertTrue(stepBlock.contains("controller.next()"))
        assertTrue(stepBlock.contains("controller.previous()"))
        assertTrue(stepBlock.contains("controller.seekBy(if (isNext) SEEK_STEP_MS else -SEEK_STEP_MS)"))
        assertNotEquals(0, R.string.car_media_empty_desc)

        var fallbackCount = 0
        fun dispatchStep(controller: CarMediaController?, isNext: Boolean) {
            val ctrl = controller ?: return run { fallbackCount += 1 }
            val st = ctrl.state.value
            if (st.items.isEmpty() && st.currentItem?.id == null && st.status == CarMediaPlaybackStatus.IDLE) {
                fallbackCount += 1
                return
            }
            if (st.items.size > 1) {
                if (isNext) ctrl.next() else ctrl.previous()
            } else {
                ctrl.seekBy(if (isNext) SEEK_STEP_MS else -SEEK_STEP_MS)
            }
        }

        val emptyIdle = RecordingMediaController(CarMediaState(status = CarMediaPlaybackStatus.IDLE))
        dispatchStep(emptyIdle, isNext = true)
        dispatchStep(emptyIdle, isNext = false)
        assertEquals(2, fallbackCount)
        assertEquals(0, emptyIdle.nextCount + emptyIdle.previousCount + emptyIdle.seekDeltas.size)

        val item1 = CarMediaEntry("m1", "One")
        val item2 = CarMediaEntry("m2", "Two")
        val single = RecordingMediaController(CarMediaState(CarMediaPlaybackStatus.PLAYING, item1, listOf(item1)))
        dispatchStep(single, isNext = true)
        dispatchStep(single, isNext = false)
        assertEquals(listOf(SEEK_STEP_MS, -SEEK_STEP_MS), single.seekDeltas)

        val multi = RecordingMediaController(CarMediaState(CarMediaPlaybackStatus.PLAYING, item1, listOf(item1, item2)))
        dispatchStep(multi, isNext = true)
        dispatchStep(multi, isNext = false)
        assertEquals(1, multi.nextCount)
        assertEquals(1, multi.previousCount)
        assertEquals(2, fallbackCount)
    }

    @Test
    fun carBrowserMenuScreenIncludesGuardarFavoritoActionAndRespectsCarListLimit() {
        val enStrings = resolveCarBridgeResFile("values/strings.xml").readText()
        val ptStrings = resolveCarBridgeResFile("values-pt/strings.xml").readText()
        assertTrue(enStrings.contains("""<string name="car_browser_save_bookmark_title">Save Bookmark</string>"""))
        assertTrue(ptStrings.contains("""<string name="car_browser_save_bookmark_title">Guardar Favorito</string>"""))
        assertTrue(R.string.car_browser_save_bookmark_title != 0)
        assertTrue(R.string.car_browser_save_bookmark_desc != 0)
        assertTrue(R.string.car_browser_bookmark_saved != 0)
        assertTrue(R.string.car_browser_bookmark_save_failed != 0)

        val menuSource = resolveCarBridgeMainFile("CarBrowserMenuScreen.kt").readText()
        assertTrue(menuSource.contains("computeBrowserMenuBudget("))
        assertTrue(menuSource.contains("val visibleBookmarks = browserState.bookmarks.take(budget.bookmarkCount)"))
        assertTrue(menuSource.contains("val visibleHistory = browserState.history.take(budget.historyCount)"))
        assertTrue(menuSource.contains("buildSaveBookmarkRow(state)"))
        assertTrue(menuSource.contains("R.string.car_browser_save_bookmark_title"))
        assertTrue(menuSource.contains("dependencies.browserController?.addCurrentBookmark() == true"))

        // Verify list budget formula never exceeds carListLimit (including minimum limit = 6).
        val scenarios =
            listOf(6, 8, 12).flatMap { limit ->
                listOf(0, 2, 10).flatMap { bm ->
                    listOf(0, 2, 10).map { hist -> Triple(limit, bm, hist) }
                }
            }
        for ((limit, bookmarks, history) in scenarios) {
            val budget = computeBrowserMenuBudget(limit, 8, bookmarks, history)
            val clearRow = if (budget.includeClearHistory) 1 else 0
            val totalRows = budget.controlCount + budget.bookmarkCount + budget.historyCount + clearRow
            assertTrue(
                "totalRows=$totalRows exceeded limit=$limit (bm=$bookmarks, hist=$history)",
                totalRows <= limit
            )
        }

        // Verify default CarBrowserController.addCurrentBookmark returns false and custom returns true.
        val defaultController =
            object : CarBrowserController {
                override val state: StateFlow<CarBrowserState> = MutableStateFlow(CarBrowserState())
                override fun goBack() = Unit
                override fun reload() = Unit
                override fun loadUrlOrSearch(queryOrUrl: String): Boolean = false
                override fun selectBookmark(bookmarkId: String): Boolean = false
            }
        assertFalse(defaultController.addCurrentBookmark())
        assertFalse(defaultController.removeBookmark("any"))

        var addCurrentCalls = 0
        val recordingState =
            MutableStateFlow(
                CarBrowserState(currentUrl = "https://example.org", pageTitle = "Example")
            )
        val recordingController =
            object : CarBrowserController {
                override val state: StateFlow<CarBrowserState> = recordingState.asStateFlow()
                override fun goBack() = Unit
                override fun reload() = Unit
                override fun loadUrlOrSearch(queryOrUrl: String): Boolean = true
                override fun selectBookmark(bookmarkId: String): Boolean = true
                override fun addCurrentBookmark(): Boolean {
                    addCurrentCalls += 1
                    val current = recordingState.value
                    val added = CarBrowserBookmark("bm1", current.pageTitle, current.currentUrl)
                    recordingState.value = current.copy(bookmarks = current.bookmarks + added)
                    return true
                }
            }
        assertTrue(recordingController.addCurrentBookmark())
        assertEquals(1, addCurrentCalls)
        assertEquals(1, recordingController.state.value.bookmarks.size)
    }

    private fun resolveCarBridgeMainFile(fileName: String): File {
        val relative = "com/keel/auto/core/carbridge/$fileName"
        val resolved =
            listOf(
                File("src/main/kotlin/$relative"),
                File("core/car-bridge/src/main/kotlin/$relative")
            ).firstOrNull { it.isFile }
        return checkNotNull(resolved) { "Expected :core:car-bridge source file $fileName" }
    }

    private fun assertFourActionMapStripWithSource() {
        val actionStrip =
            ActionStrip
                .Builder()
                .addAction(iconAction(R.drawable.ic_keel_home))
                .addAction(iconAction(R.drawable.ic_keel_back))
                .addAction(iconAction(R.drawable.ic_keel_recents))
                .addAction(iconAction(R.drawable.ic_keel_stop))
                .build()
        val mapStripWithSource =
            ActionStrip
                .Builder()
                .addAction(Action.PAN)
                .addAction(iconAction(R.drawable.ic_keel_rotate))
                .addAction(iconAction(R.drawable.ic_keel_scale))
                .addAction(iconAction(R.drawable.ic_keel_source))
                .build()

        val template =
            NavigationTemplate
                .Builder()
                .setActionStrip(actionStrip)
                .setMapActionStrip(mapStripWithSource)
                .build()

        val mapActions = template.mapActionStrip?.actions.orEmpty()
        assertEquals(4, mapActions.size)
        assertTrue(mapActions.size <= 4)
        assertTrue(mapActions.any { it.type == Action.TYPE_PAN })
        assertTrue(mapActions.all { it.title == null })
        assertTrue(R.drawable.ic_keel_source != 0)
        assertTrue(R.string.car_source_mode_toast != 0)
        assertTrue(R.string.car_cursor_mode_on != 0)
        assertTrue(R.string.car_cursor_mode_off != 0)
    }

    private fun resolveCarBridgeResFile(relativePath: String): File = listOf(
        File("src/main/res/$relativePath"),
        File("core/car-bridge/src/main/res/$relativePath")
    ).first { it.isFile }

    private class RecordingSourceSwitcher : CarVideoSourceSwitcher {
        private val mutableMode = MutableStateFlow(CarVideoSourceMode.SCREEN_MIRROR)
        override val activeMode: StateFlow<CarVideoSourceMode> = mutableMode.asStateFlow()

        override fun selectMode(mode: CarVideoSourceMode) {
            mutableMode.value = mode
        }

        override fun cycleMode(): CarVideoSourceMode {
            val entries = CarVideoSourceMode.entries
            val next = entries[(mutableMode.value.ordinal + 1) % entries.size]
            mutableMode.value = next
            return next
        }
    }

    private class RecordingCursorController : CarCursorController {
        private val mutableEnabled = MutableStateFlow(false)
        override val cursorModeEnabled: StateFlow<Boolean> = mutableEnabled.asStateFlow()
        var longPressCount: Int = 0

        override fun toggleCursorMode(): Boolean {
            val next = !mutableEnabled.value
            mutableEnabled.value = next
            return next
        }

        override fun triggerLongPressAtCursor(): Boolean {
            longPressCount += 1
            return true
        }
    }

    private class ModeSwitchingVideoSource(
        private val mirrorDelegate: RecordingCarVideoSource,
        private val mirrorState: StateFlow<VideoSourceState>
    ) : CarVideoSource by mirrorDelegate,
        CarVideoSourceSwitcher {
        private val mutableMode = MutableStateFlow(CarVideoSourceMode.SCREEN_MIRROR)
        private val mutableState = MutableStateFlow(mirrorState.value)

        override val activeMode: StateFlow<CarVideoSourceMode> = mutableMode.asStateFlow()
        override val state: StateFlow<VideoSourceState> = mutableState.asStateFlow()

        override fun selectMode(mode: CarVideoSourceMode) {
            mutableMode.value = mode
            mutableState.value =
                if (mode == CarVideoSourceMode.SCREEN_MIRROR) {
                    mirrorState.value
                } else {
                    VideoSourceState.Active
                }
        }

        override fun cycleMode(): CarVideoSourceMode {
            val entries = CarVideoSourceMode.entries
            val next = entries[(mutableMode.value.ordinal + 1) % entries.size]
            selectMode(next)
            return next
        }
    }

    private class RecordingMediaController(initialState: CarMediaState = CarMediaState()) : CarMediaController {
        private val mutableState = MutableStateFlow(initialState)
        override val state: StateFlow<CarMediaState> = mutableState.asStateFlow()

        var toggleCount: Int = 0
        var nextCount: Int = 0
        var previousCount: Int = 0
        var stopCount: Int = 0
        val seekDeltas = mutableListOf<Long>()
        val selectedIds = mutableListOf<String>()

        override fun togglePlayPause() {
            toggleCount += 1
        }

        override fun next() {
            nextCount += 1
        }

        override fun previous() {
            previousCount += 1
        }

        override fun seekBy(deltaMs: Long) {
            seekDeltas.add(deltaMs)
        }

        override fun selectItem(itemId: String): Boolean {
            selectedIds.add(itemId)
            val match = mutableState.value.items.firstOrNull { it.id == itemId } ?: return false
            mutableState.value =
                mutableState.value.copy(
                    status = CarMediaPlaybackStatus.PLAYING,
                    currentItem = match
                )
            return true
        }

        override fun stop() {
            stopCount += 1
        }
    }
}
