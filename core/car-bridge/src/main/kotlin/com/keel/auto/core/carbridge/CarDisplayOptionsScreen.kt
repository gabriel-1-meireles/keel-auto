package com.keel.auto.core.carbridge

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template

internal enum class DisplayOptionKind {
    QUICK_APPS,
    PRIVACY_CURTAIN,
    NEXT_TAP_LONG_PRESS,
    TEXT_INPUT,
    ADVANCED_DISPLAY,
    RECENTS,
    NOTIFICATIONS,
    LANDSCAPE,
    SCALE,
    SAVE_APP_PROFILE,
    ZOOM_IN,
    ZOOM_OUT,
    RENDER_QUALITY,
    CURSOR_LONG_PRESS,
    OPEN_HUB
}

internal fun selectDisplayOptionKinds(dependencies: CarBridgeDependencies, limit: Int): List<DisplayOptionKind> {
    val kinds =
        if (dependencies.mirrorProController != null) {
            selectMirrorProDisplayOptionKinds(dependencies)
        } else {
            selectLegacyDisplayOptionKinds(dependencies)
        }
    return kinds.take(limit.coerceAtLeast(0))
}

private fun selectLegacyDisplayOptionKinds(dependencies: CarBridgeDependencies): List<DisplayOptionKind> = buildList {
    add(DisplayOptionKind.RECENTS)
    add(DisplayOptionKind.NOTIFICATIONS)
    add(DisplayOptionKind.LANDSCAPE)
    add(DisplayOptionKind.SCALE)
    if (dependencies.appProfileController?.foregroundPackage?.value != null) {
        add(DisplayOptionKind.SAVE_APP_PROFILE)
    }
    add(DisplayOptionKind.ZOOM_IN)
    add(DisplayOptionKind.ZOOM_OUT)
    if (dependencies.videoSource.supportsRenderQuality()) {
        add(DisplayOptionKind.RENDER_QUALITY)
    }
    if (dependencies.cursorController != null) {
        add(DisplayOptionKind.CURSOR_LONG_PRESS)
    }
    add(DisplayOptionKind.OPEN_HUB)
}

private fun selectMirrorProDisplayOptionKinds(dependencies: CarBridgeDependencies): List<DisplayOptionKind> =
    buildList {
        add(DisplayOptionKind.QUICK_APPS)
        add(DisplayOptionKind.PRIVACY_CURTAIN)
        add(DisplayOptionKind.NEXT_TAP_LONG_PRESS)
        add(DisplayOptionKind.ADVANCED_DISPLAY)
        add(DisplayOptionKind.LANDSCAPE)
        add(DisplayOptionKind.SCALE)
        add(DisplayOptionKind.TEXT_INPUT)
        if (dependencies.appProfileController?.foregroundPackage?.value != null) {
            add(DisplayOptionKind.SAVE_APP_PROFILE)
        }
        add(DisplayOptionKind.RECENTS)
        add(DisplayOptionKind.NOTIFICATIONS)
        add(DisplayOptionKind.ZOOM_IN)
        add(DisplayOptionKind.ZOOM_OUT)
        if (dependencies.cursorController != null) {
            add(DisplayOptionKind.CURSOR_LONG_PRESS)
        }
        add(DisplayOptionKind.OPEN_HUB)
    }

/**
 * Secondary options screen for Screen Mirror mode providing Quick Apps, Privacy Curtain,
 * Next-Tap Long Press, Car Keyboard Text Input, Advanced Display, Recents, Notifications,
 * Pinch Zoom, orientation, scaling, app profile saving, optional virtual cursor long-press,
 * and source hub access.
 */
class CarDisplayOptionsScreen(carContext: CarContext, private val dependencies: CarBridgeDependencies) :
    Screen(carContext) {
    override fun onGetTemplate(): Template {
        val limit = carListLimit(carContext)
        val kinds = selectDisplayOptionKinds(dependencies, limit)
        val listBuilder = ItemList.Builder()
        kinds.forEach { kind ->
            listBuilder.addItem(buildOptionRow(kind))
        }

        return ListTemplate
            .Builder()
            .setHeader(buildBackHeader(carContext, R.string.car_display_options_title))
            .setSingleList(listBuilder.build())
            .build()
    }

    private fun buildOptionRow(kind: DisplayOptionKind): Row =
        CarMirrorProRows.buildOptionRowOrNull(this, carContext, dependencies, kind)
            ?: buildBaseOptionRow(kind)

    private fun buildBaseOptionRow(kind: DisplayOptionKind): Row = when (kind) {
        DisplayOptionKind.RECENTS -> buildRecentsRow()
        DisplayOptionKind.NOTIFICATIONS -> buildNotificationsRow()
        DisplayOptionKind.LANDSCAPE -> buildLandscapeOptionRow(this, dependencies)
        DisplayOptionKind.SCALE -> buildScaleOptionRow(this, dependencies)
        DisplayOptionKind.SAVE_APP_PROFILE -> buildSaveAppProfileRow()
        DisplayOptionKind.ZOOM_IN -> buildPinchZoomRow(zoomIn = true)
        DisplayOptionKind.ZOOM_OUT -> buildPinchZoomRow(zoomIn = false)
        DisplayOptionKind.RENDER_QUALITY -> buildRenderQualityOptionRow(this, dependencies)
        DisplayOptionKind.CURSOR_LONG_PRESS ->
            buildCursorLongPressRow(checkNotNull(dependencies.cursorController))
        DisplayOptionKind.OPEN_HUB -> buildStopMirrorRow()
        else -> error("Unhandled display option kind: $kind")
    }

    private fun buildRecentsRow(): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_recents))
        .setTitle(carContext.getString(R.string.car_action_recents))
        .addText(carContext.getString(R.string.car_action_recents_desc))
        .setOnClickListener {
            notifyAccessibilityRequiredIfMissing(
                carContext = carContext,
                dependencies = dependencies,
                mirrorModeOnly = false
            )
            dependencies.inputSink.performRecents()
            screenManager.pop()
        }
        .build()

    private fun buildNotificationsRow(): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_settings))
        .setTitle(carContext.getString(R.string.car_option_notifications))
        .addText(carContext.getString(R.string.car_option_notifications_desc))
        .setOnClickListener {
            notifyAccessibilityRequiredIfMissing(
                carContext = carContext,
                dependencies = dependencies,
                mirrorModeOnly = false
            )
            dependencies.inputSink.performNotifications()
            screenManager.pop()
        }
        .build()

    private fun buildPinchZoomRow(zoomIn: Boolean): Row {
        val titleRes = if (zoomIn) R.string.car_option_zoom_in else R.string.car_option_zoom_out
        val descRes = if (zoomIn) R.string.car_option_zoom_in_desc else R.string.car_option_zoom_out_desc
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_scale))
            .setTitle(carContext.getString(titleRes))
            .addText(carContext.getString(descRes))
            .setOnClickListener {
                notifyAccessibilityRequiredIfMissing(
                    carContext = carContext,
                    dependencies = dependencies,
                    mirrorModeOnly = false
                )
                dependencies.inputSink.dispatchPinchZoom(zoomIn)
            }
            .build()
    }

    private fun buildSaveAppProfileRow(): Row {
        val controller = checkNotNull(dependencies.appProfileController)
        val pkg = controller.foregroundPackage.value.orEmpty()
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_bookmarks))
            .setTitle(carContext.getString(R.string.car_option_save_app_profile))
            .addText(carContext.getString(R.string.car_option_save_app_profile_desc, pkg))
            .setOnClickListener {
                val saved =
                    controller.saveCurrentAppProfile(
                        forceLandscape = dependencies.sessionController.isForceLandscape.value,
                        scaleMode = dependencies.videoSource.scaleMode.value
                    )
                val msgRes = if (saved) R.string.car_app_profile_saved else R.string.car_app_profile_save_failed
                showCarToast(carContext, carContext.getString(msgRes))
            }
            .build()
    }

    private fun buildCursorLongPressRow(cursorController: CarCursorController): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_touch_hold))
        .setTitle(carContext.getString(R.string.car_option_cursor_long_press))
        .addText(carContext.getString(R.string.car_option_cursor_long_press_desc))
        .setOnClickListener {
            if (cursorController.triggerLongPressAtCursor()) {
                screenManager.pop()
            } else {
                showCarToast(carContext, carContext.getString(R.string.car_cursor_long_press_unavailable))
            }
        }
        .build()

    private fun buildStopMirrorRow(): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_source))
        .setTitle(carContext.getString(R.string.car_option_open_hub))
        .addText(carContext.getString(R.string.car_option_open_hub_desc))
        .setOnClickListener {
            val switcher = dependencies.sourceSwitcher
            if (switcher != null && switcher.activeMode.value != CarVideoSourceMode.SCREEN_MIRROR) {
                switcher.selectMode(CarVideoSourceMode.SCREEN_MIRROR)
            }
            dependencies.sessionController.stopSession()
        }
        .build()
}

internal fun notifyAccessibilityRequiredIfMissing(
    carContext: CarContext,
    dependencies: CarBridgeDependencies,
    mirrorModeOnly: Boolean,
    alreadyNotified: Boolean = false
): Boolean {
    val activeMode = dependencies.sourceSwitcher?.activeMode?.value ?: CarVideoSourceMode.SCREEN_MIRROR
    val a11yEnabled = dependencies.accessibilityEnabled?.value ?: true
    val shouldNotify = !a11yEnabled && (!mirrorModeOnly || activeMode == CarVideoSourceMode.SCREEN_MIRROR)
    if (shouldNotify && !alreadyNotified) {
        showCarToast(carContext, carContext.getString(R.string.car_accessibility_required), CarToast.LENGTH_LONG)
    }
    return when {
        a11yEnabled -> false
        shouldNotify -> true
        else -> alreadyNotified
    }
}
