package com.keel.auto.core.carbridge

import android.graphics.Rect
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.versioning.CarAppApiLevels
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

/**
 * Primary [NavigationTemplate] screen that hosts the Android Auto rendering surface,
 * mode selection bar, and mode-specific action strip through [CarBridgeDependencies].
 */
class MirrorNavigationScreen(carContext: CarContext, private val dependencies: CarBridgeDependencies) :
    Screen(carContext) {
    private var hasShownTouchUnsupportedToast = false
    private var hasShownAccessibilityToast = false
    internal var isSurfaceScreenActive = true

    private val surfaceCallback =
        object : SurfaceCallback {
            override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
                val surface = surfaceContainer.surface ?: return
                dependencies.videoSource.attachOutputSurface(
                    surface,
                    surfaceContainer.width,
                    surfaceContainer.height
                )
            }

            override fun onVisibleAreaChanged(visibleArea: Rect) {
                if (!isTopScreenForSurface()) return
                dependencies.videoSource.updateVisibleArea(
                    visibleArea.left,
                    visibleArea.top,
                    visibleArea.right,
                    visibleArea.bottom
                )
            }

            override fun onStableAreaChanged(stableArea: Rect) {
                dependencies.videoSource.updateStableArea(
                    stableArea.left,
                    stableArea.top,
                    stableArea.right,
                    stableArea.bottom
                )
            }

            override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
                dependencies.videoSource.detachOutputSurface()
            }

            override fun onClick(x: Float, y: Float) {
                if (carContext.carAppApiLevel < CarAppApiLevels.LEVEL_5) {
                    showUnsupportedTouchToastOnce()
                    return
                }
                hasShownAccessibilityToast =
                    notifyAccessibilityRequiredIfMissing(
                        carContext = carContext,
                        dependencies = dependencies,
                        mirrorModeOnly = true,
                        alreadyNotified = hasShownAccessibilityToast
                    )
                dependencies.videoSource.onTouchClick(x, y)
            }

            override fun onScroll(distanceX: Float, distanceY: Float) {
                hasShownAccessibilityToast =
                    notifyAccessibilityRequiredIfMissing(
                        carContext = carContext,
                        dependencies = dependencies,
                        mirrorModeOnly = true,
                        alreadyNotified = hasShownAccessibilityToast
                    )
                dependencies.videoSource.onTouchScroll(distanceX, distanceY)
            }

            override fun onFling(velocityX: Float, velocityY: Float) {
                dependencies.videoSource.onTouchFling(velocityX, velocityY)
            }

            override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
                dependencies.videoSource.onTouchScale(focusX, focusY, scaleFactor)
            }
        }

    init {
        marker = MIRROR_NAVIGATION_MARKER
        registerSurfaceCallback()
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    isSurfaceScreenActive = true
                    registerSurfaceCallback()
                }

                override fun onStop(owner: LifecycleOwner) {
                    isSurfaceScreenActive = false
                    dependencies.videoSource.setMenuWakeHandler(null)
                }

                override fun onDestroy(owner: LifecycleOwner) {
                    isSurfaceScreenActive = false
                    dependencies.videoSource.setMenuWakeHandler(null)
                    carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
                }
            }
        )
    }

    override fun onGetTemplate(): Template = NavigationTemplate
        .Builder()
        .setActionStrip(buildActionStrip())
        .setMapActionStrip(buildMapActionStrip())
        .setPanModeListener { isInPanMode -> handlePanModeChanged(isInPanMode) }
        .build()

    private fun registerSurfaceCallback() {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(surfaceCallback)
        dependencies.videoSource.setMenuWakeHandler {
            if (isTopScreenForSurface()) {
                invalidate()
            }
        }
    }

    private fun buildActionStrip(): ActionStrip {
        val activeMode = dependencies.sourceSwitcher?.activeMode?.value ?: CarVideoSourceMode.SCREEN_MIRROR
        return when (activeMode) {
            CarVideoSourceMode.SCREEN_MIRROR -> buildMirrorActionStrip()
            CarVideoSourceMode.WEB_BROWSER -> buildBrowserActionStrip()
            CarVideoSourceMode.MEDIA_PLAYER -> buildMediaActionStrip()
        }
    }

    private fun buildMirrorActionStrip(): ActionStrip {
        val homeAction = buildIconAction(R.drawable.ic_keel_home) { dependencies.inputSink.performHome() }
        val backAction =
            buildIconAction(R.drawable.ic_keel_back) {
                hasShownAccessibilityToast =
                    notifyAccessibilityRequiredIfMissing(
                        carContext = carContext,
                        dependencies = dependencies,
                        mirrorModeOnly = true,
                        alreadyNotified = hasShownAccessibilityToast
                    )
                dependencies.inputSink.performBack()
            }
        val settingsAction =
            buildIconAction(R.drawable.ic_keel_settings) {
                pushScreenIfShallow(this) { CarDisplayOptionsScreen(carContext, dependencies) }
            }
        val stopAction =
            Action
                .Builder()
                .setIcon(buildCarIcon(carContext, R.drawable.ic_keel_stop))
                .setTitle(carContext.getString(R.string.car_action_stop))
                .setOnClickListener {
                    val switcher = dependencies.sourceSwitcher
                    if (switcher != null && switcher.activeMode.value != CarVideoSourceMode.SCREEN_MIRROR) {
                        switcher.selectMode(CarVideoSourceMode.SCREEN_MIRROR)
                    }
                    dependencies.sessionController.stopSession()
                }
                .build()

        return ActionStrip
            .Builder()
            .addAction(homeAction)
            .addAction(backAction)
            .addAction(settingsAction)
            .addAction(stopAction)
            .build()
    }

    private fun buildBrowserActionStrip(): ActionStrip {
        val backAction =
            buildIconAction(R.drawable.ic_keel_back) {
                dependencies.browserController?.goBack() ?: dependencies.inputSink.performBack()
            }
        val reloadOrStopAction =
            buildIconAction(R.drawable.ic_keel_reload) {
                if (dependencies.browserController?.state?.value?.isLoading == true) {
                    dependencies.browserController?.stopLoading()
                } else {
                    dependencies.browserController?.reload()
                }
            }
        val searchAction =
            buildIconAction(R.drawable.ic_keel_search) {
                pushScreenIfShallow(this) { CarBrowserSearchScreen(carContext, dependencies) }
            }
        val sitesAction =
            Action
                .Builder()
                .setIcon(buildCarIcon(carContext, R.drawable.ic_keel_bookmarks))
                .setTitle(carContext.getString(R.string.car_action_sites))
                .setOnClickListener {
                    pushScreenIfShallow(this) { CarBrowserMenuScreen(carContext, dependencies) }
                }
                .build()

        return ActionStrip
            .Builder()
            .addAction(backAction)
            .addAction(reloadOrStopAction)
            .addAction(searchAction)
            .addAction(sitesAction)
            .build()
    }

    private fun buildMediaActionStrip(): ActionStrip {
        val mediaState = dependencies.mediaController?.state?.value
        val isActivePlayback =
            mediaState?.status == CarMediaPlaybackStatus.PLAYING ||
                mediaState?.status == CarMediaPlaybackStatus.BUFFERING
        val prevAction =
            buildIconAction(R.drawable.ic_keel_prev) {
                handleMediaStep(isNext = false)
            }
        val playPauseAction =
            buildIconAction(if (isActivePlayback) R.drawable.ic_keel_pause else R.drawable.ic_keel_play) {
                handleMediaPlayPause()
            }
        val nextAction =
            buildIconAction(R.drawable.ic_keel_next) {
                handleMediaStep(isNext = true)
            }
        val mediaCatalogAction =
            Action
                .Builder()
                .setIcon(buildCarIcon(carContext, R.drawable.ic_keel_playlist))
                .setTitle(carContext.getString(R.string.car_action_media))
                .setOnClickListener {
                    pushScreenIfShallow(this) { CarMediaCatalogScreen(carContext, dependencies) }
                }
                .build()

        return ActionStrip
            .Builder()
            .addAction(prevAction)
            .addAction(playPauseAction)
            .addAction(nextAction)
            .addAction(mediaCatalogAction)
            .build()
    }

    private fun handleMediaPlayPause() {
        val controller = dependencies.mediaController
        if (controller == null) {
            openMediaCatalogFallback()
            return
        }
        val state = controller.state.value
        if (state.status == CarMediaPlaybackStatus.IDLE && state.currentItem?.id == null) {
            val firstItem = state.items.firstOrNull()
            if (firstItem != null) {
                controller.selectItem(firstItem.id)
                invalidate()
            } else {
                openMediaCatalogFallback()
            }
            return
        }
        controller.togglePlayPause()
    }

    private fun handleMediaStep(isNext: Boolean) {
        val controller = dependencies.mediaController
        if (controller == null) {
            openMediaCatalogFallback()
            return
        }
        val state = controller.state.value
        if (state.items.isEmpty() && state.currentItem?.id == null && state.status == CarMediaPlaybackStatus.IDLE) {
            openMediaCatalogFallback()
            return
        }
        if (state.items.size > 1) {
            if (isNext) controller.next() else controller.previous()
        } else {
            controller.seekBy(if (isNext) SEEK_STEP_MS else -SEEK_STEP_MS)
        }
    }

    private fun openMediaCatalogFallback() {
        showCarToast(carContext, carContext.getString(R.string.car_media_empty_desc))
        pushScreenIfShallow(this) { CarMediaCatalogScreen(carContext, dependencies) }
    }

    private fun buildMapActionStrip(): ActionStrip {
        val switcher = dependencies.sourceSwitcher
        if (switcher == null) {
            return ActionStrip
                .Builder()
                .addAction(Action.PAN)
                .addAction(buildIconAction(R.drawable.ic_keel_rotate) { toggleLandscapeAndNotify(this, dependencies) })
                .addAction(buildIconAction(R.drawable.ic_keel_scale) { cycleScaleAndNotify(this, dependencies) })
                .build()
        }
        val activeMode = switcher.activeMode.value
        return ActionStrip
            .Builder()
            .addAction(Action.PAN)
            .addAction(
                buildModeMapAction(
                    switcher,
                    R.drawable.ic_keel_mirror,
                    R.drawable.ic_keel_mirror_active,
                    CarVideoSourceMode.SCREEN_MIRROR,
                    activeMode
                )
            )
            .addAction(
                buildModeMapAction(
                    switcher,
                    R.drawable.ic_keel_browser,
                    R.drawable.ic_keel_browser_active,
                    CarVideoSourceMode.WEB_BROWSER,
                    activeMode
                )
            )
            .addAction(
                buildModeMapAction(
                    switcher,
                    R.drawable.ic_keel_media,
                    R.drawable.ic_keel_media_active,
                    CarVideoSourceMode.MEDIA_PLAYER,
                    activeMode
                )
            )
            .build()
    }

    private fun buildModeMapAction(
        switcher: CarVideoSourceSwitcher,
        inactiveIconRes: Int,
        activeIconRes: Int,
        mode: CarVideoSourceMode,
        activeMode: CarVideoSourceMode
    ): Action {
        val isActive = activeMode == mode
        val iconRes = if (isActive) activeIconRes else inactiveIconRes
        val tint = if (isActive) CarColor.PRIMARY else null
        return Action
            .Builder()
            .setIcon(buildCarIcon(carContext, iconRes, tint))
            .setOnClickListener {
                switcher.selectMode(mode)
                if (!dependencies.videoSource.supportsCursorInMode(mode) &&
                    dependencies.cursorController?.cursorModeEnabled?.value == true
                ) {
                    dependencies.cursorController.toggleCursorMode()
                }
                if (!isActive) {
                    showModeSwitchedToast(carContext, mode)
                }
                if (mode == CarVideoSourceMode.SCREEN_MIRROR &&
                    dependencies.videoSource.state.value !is VideoSourceState.Active
                ) {
                    dependencies.sessionController.requestConsentFromPhone()
                }
                invalidate()
            }
            .build()
    }

    private fun handlePanModeChanged(isInPanMode: Boolean) {
        val msgRes = syncCursorModeForPan(dependencies, isInPanMode) ?: return
        showCarToast(carContext, carContext.getString(msgRes))
    }

    private fun buildIconAction(iconResId: Int, onClick: () -> Unit): Action = Action
        .Builder()
        .setIcon(buildCarIcon(carContext, iconResId))
        .setOnClickListener(onClick)
        .build()

    private fun showUnsupportedTouchToastOnce() {
        if (hasShownTouchUnsupportedToast) return
        hasShownTouchUnsupportedToast = true
        showCarToast(carContext, carContext.getString(R.string.car_touch_unsupported), CarToast.LENGTH_LONG)
    }

    internal companion object {
        internal const val MIRROR_NAVIGATION_MARKER = "keel_mirror_navigation"
    }
}

internal fun MirrorNavigationScreen.isTopScreenForSurface(): Boolean =
    isSurfaceScreenActive && (screenManager.stackSize == 0 || screenManager.top === this)

internal fun syncCursorModeForPan(dependencies: CarBridgeDependencies, isInPanMode: Boolean): Int? {
    val controller = dependencies.cursorController ?: return null
    val activeMode = dependencies.sourceSwitcher?.activeMode?.value ?: CarVideoSourceMode.SCREEN_MIRROR
    return if (!dependencies.videoSource.supportsCursorInMode(activeMode)) {
        if (controller.cursorModeEnabled.value) {
            controller.toggleCursorMode()
        }
        if (isInPanMode) R.string.car_cursor_mode_unsupported else null
    } else {
        val enabled =
            if (controller.cursorModeEnabled.value != isInPanMode) {
                controller.toggleCursorMode()
            } else {
                controller.cursorModeEnabled.value
            }
        if (enabled) R.string.car_cursor_mode_on else R.string.car_cursor_mode_off
    }
}
