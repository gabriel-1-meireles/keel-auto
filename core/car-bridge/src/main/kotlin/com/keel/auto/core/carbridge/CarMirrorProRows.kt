package com.keel.auto.core.carbridge

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Row

/**
 * Row builders for Phase 8 Mirroring Pro controls rendered inside [CarDisplayOptionsScreen].
 */
internal object CarMirrorProRows {
    fun buildOptionRowOrNull(
        screen: Screen,
        carContext: CarContext,
        dependencies: CarBridgeDependencies,
        kind: DisplayOptionKind
    ): Row? = when (kind) {
        DisplayOptionKind.QUICK_APPS -> buildQuickAppsRow(screen, carContext, dependencies)
        DisplayOptionKind.PRIVACY_CURTAIN -> buildPrivacyCurtainRow(screen, carContext, dependencies)
        DisplayOptionKind.NEXT_TAP_LONG_PRESS -> buildNextTapLongPressRow(screen, carContext, dependencies)
        DisplayOptionKind.TEXT_INPUT -> buildTextInputRow(screen, carContext, dependencies)
        DisplayOptionKind.ADVANCED_DISPLAY -> buildAdvancedDisplayRow(screen, carContext, dependencies)
        else -> null
    }

    private fun buildQuickAppsRow(screen: Screen, carContext: CarContext, dependencies: CarBridgeDependencies): Row =
        Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_bookmarks))
            .setTitle(carContext.getString(R.string.car_quick_apps_title))
            .addText(carContext.getString(R.string.car_quick_apps_desc))
            .setOnClickListener {
                pushScreenIfShallow(screen) { CarQuickAppsScreen(carContext, dependencies) }
            }
            .build()

    private fun buildPrivacyCurtainRow(
        screen: Screen,
        carContext: CarContext,
        dependencies: CarBridgeDependencies
    ): Row {
        val state = dependencies.mirrorProController?.displayState?.value ?: CarMirrorDisplayState()
        val statusRes =
            if (state.privacyCurtainActive) {
                R.string.car_option_privacy_curtain_on
            } else {
                R.string.car_option_privacy_curtain_off
            }
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_mirror))
            .setTitle(carContext.getString(R.string.car_option_privacy_curtain))
            .addText(carContext.getString(statusRes))
            .setOnClickListener {
                val active = dependencies.mirrorProController?.togglePrivacyCurtain() == true
                val msgRes =
                    if (active) {
                        R.string.car_option_privacy_curtain_toast_on
                    } else {
                        R.string.car_option_privacy_curtain_toast_off
                    }
                showCarToast(carContext, carContext.getString(msgRes))
                screen.invalidate()
            }
            .build()
    }

    private fun buildNextTapLongPressRow(
        screen: Screen,
        carContext: CarContext,
        dependencies: CarBridgeDependencies
    ): Row {
        val state = dependencies.mirrorProController?.displayState?.value ?: CarMirrorDisplayState()
        val descRes =
            if (state.nextTapLongPressArmed) {
                R.string.car_option_next_tap_long_press_armed
            } else {
                R.string.car_option_next_tap_long_press_idle
            }
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_touch_hold))
            .setTitle(carContext.getString(R.string.car_option_next_tap_long_press))
            .addText(carContext.getString(descRes))
            .setOnClickListener {
                val armed = dependencies.mirrorProController?.armNextTapLongPress() == true
                if (armed) {
                    showCarToast(carContext, carContext.getString(R.string.car_option_next_tap_long_press_toast))
                    popToMirrorOrRoot(screen)
                } else {
                    showCarToast(
                        carContext,
                        carContext.getString(R.string.car_option_next_tap_long_press_unavailable)
                    )
                }
            }
            .build()
    }

    private fun buildTextInputRow(screen: Screen, carContext: CarContext, dependencies: CarBridgeDependencies): Row =
        Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_search))
            .setTitle(carContext.getString(R.string.car_mirror_text_input_title))
            .addText(carContext.getString(R.string.car_mirror_text_input_desc))
            .setOnClickListener {
                pushScreenIfShallow(screen) { CarMirrorTextInputScreen(carContext, dependencies) }
            }
            .build()

    private fun buildAdvancedDisplayRow(
        screen: Screen,
        carContext: CarContext,
        dependencies: CarBridgeDependencies
    ): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_settings))
        .setTitle(carContext.getString(R.string.car_option_advanced_display))
        .addText(carContext.getString(R.string.car_option_advanced_display_desc))
        .setOnClickListener {
            pushScreenIfShallow(screen) { CarMirrorAdvancedScreen(carContext, dependencies) }
        }
        .build()
}

internal fun popToMirrorOrRoot(screen: Screen) {
    val manager = screen.screenManager
    while (manager.stackSize > 1 && manager.top !is MirrorNavigationScreen) {
        manager.pop()
    }
}

internal fun buildViewportModeOptionRow(screen: Screen, dependencies: CarBridgeDependencies): Row {
    val ctx = screen.carContext
    val currentLabelRes =
        when (dependencies.videoSource.currentViewportMode()) {
            CarViewportMode.FULL_SCREEN -> R.string.car_viewport_mode_full_screen
            CarViewportMode.SAFE_AREA -> R.string.car_viewport_mode_safe_area
        }
    return Row
        .Builder()
        .setImage(buildCarIcon(ctx, R.drawable.ic_keel_scale))
        .setTitle(ctx.getString(R.string.car_option_viewport_mode))
        .addText(ctx.getString(R.string.car_option_viewport_mode_desc, ctx.getString(currentLabelRes)))
        .setOnClickListener {
            val nextLabelRes =
                when (dependencies.videoSource.cycleViewportMode()) {
                    CarViewportMode.FULL_SCREEN -> R.string.car_viewport_mode_full_screen
                    CarViewportMode.SAFE_AREA -> R.string.car_viewport_mode_safe_area
                }
            showCarToast(ctx, ctx.getString(R.string.car_viewport_mode_toast, ctx.getString(nextLabelRes)))
            screen.invalidate()
        }
        .build()
}

internal fun formatBrightnessBoost(carContext: CarContext, percent: Int): String = if (percent <= 0) {
    carContext.getString(R.string.car_brightness_boost_normal)
} else {
    carContext.getString(R.string.car_brightness_boost_value, percent)
}

internal fun buildBrightnessBoostOptionRow(screen: Screen, dependencies: CarBridgeDependencies): Row? {
    val controller = dependencies.mirrorProController ?: return null
    val ctx = screen.carContext
    val currentLabel = formatBrightnessBoost(ctx, controller.displayState.value.brightnessBoostPercent)
    return Row
        .Builder()
        .setImage(buildCarIcon(ctx, R.drawable.ic_keel_brightness))
        .setTitle(ctx.getString(R.string.car_option_brightness_boost))
        .addText(ctx.getString(R.string.car_option_brightness_boost_desc, currentLabel))
        .setOnClickListener {
            val nextPercent = controller.cycleBrightnessBoost()
            val nextLabel = formatBrightnessBoost(ctx, nextPercent)
            showCarToast(ctx, ctx.getString(R.string.car_brightness_boost_toast, nextLabel))
            screen.invalidate()
        }
        .build()
}
