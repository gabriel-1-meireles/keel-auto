package com.keel.auto.core.carbridge

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template

internal enum class MirrorAdvancedOptionKind {
    VIEWPORT_MODE,
    BRIGHTNESS_BOOST,
    CROP_SYSTEM_BARS,
    ROTATION,
    FPS_CAP,
    NIGHT_FILTER,
    AMBIENT_PILLARBOX,
    OVERSCAN,
    GLOBAL_DIMMER,
    AUTO_DND,
    RENDER_QUALITY
}

internal fun selectMirrorAdvancedOptionKinds(
    dependencies: CarBridgeDependencies,
    limit: Int
): List<MirrorAdvancedOptionKind> = buildList {
    add(MirrorAdvancedOptionKind.VIEWPORT_MODE)
    add(MirrorAdvancedOptionKind.BRIGHTNESS_BOOST)
    add(MirrorAdvancedOptionKind.CROP_SYSTEM_BARS)
    add(MirrorAdvancedOptionKind.ROTATION)
    add(MirrorAdvancedOptionKind.FPS_CAP)
    add(MirrorAdvancedOptionKind.NIGHT_FILTER)
    add(MirrorAdvancedOptionKind.AMBIENT_PILLARBOX)
    add(MirrorAdvancedOptionKind.OVERSCAN)
    add(MirrorAdvancedOptionKind.GLOBAL_DIMMER)
    add(MirrorAdvancedOptionKind.AUTO_DND)
    if (dependencies.videoSource.supportsRenderQuality()) {
        add(MirrorAdvancedOptionKind.RENDER_QUALITY)
    }
}.take(limit.coerceAtLeast(0))

/**
 * Native Android Auto [ListTemplate] screen exposing advanced Mirroring Pro display and
 * performance toggles/cyclers within `carListLimit`.
 */
class CarMirrorAdvancedScreen(carContext: CarContext, private val dependencies: CarBridgeDependencies) :
    Screen(carContext) {
    override fun onGetTemplate(): Template {
        val state = dependencies.mirrorProController?.displayState?.value ?: CarMirrorDisplayState()
        val kinds = selectMirrorAdvancedOptionKinds(dependencies, carListLimit(carContext))
        val listBuilder = ItemList.Builder()
        kinds.forEach { kind ->
            listBuilder.addItem(buildAdvancedRow(kind, state))
        }
        return ListTemplate
            .Builder()
            .setHeader(buildBackHeader(carContext, R.string.car_mirror_advanced_title))
            .setSingleList(listBuilder.build())
            .build()
    }

    private fun buildAdvancedRow(kind: MirrorAdvancedOptionKind, state: CarMirrorDisplayState): Row = when (kind) {
        MirrorAdvancedOptionKind.VIEWPORT_MODE -> buildViewportModeOptionRow(this, dependencies)
        MirrorAdvancedOptionKind.BRIGHTNESS_BOOST -> buildBrightnessBoostRow(state)
        MirrorAdvancedOptionKind.CROP_SYSTEM_BARS -> buildCropSystemBarsRow(state)
        MirrorAdvancedOptionKind.ROTATION -> buildRotationRow(state)
        MirrorAdvancedOptionKind.FPS_CAP -> buildFpsCapRow(state)
        MirrorAdvancedOptionKind.NIGHT_FILTER -> buildNightFilterRow(state)
        MirrorAdvancedOptionKind.AMBIENT_PILLARBOX -> buildAmbientPillarboxRow(state)
        MirrorAdvancedOptionKind.OVERSCAN -> buildOverscanRow(state)
        MirrorAdvancedOptionKind.GLOBAL_DIMMER -> buildGlobalDimmerRow(state)
        MirrorAdvancedOptionKind.AUTO_DND -> buildAutoDndRow(state)
        MirrorAdvancedOptionKind.RENDER_QUALITY -> buildRenderQualityOptionRow(this, dependencies)
    }

    private fun buildBrightnessBoostRow(state: CarMirrorDisplayState): Row {
        val currentLabel = formatBrightnessBoost(carContext, state.brightnessBoostPercent)
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_brightness))
            .setTitle(carContext.getString(R.string.car_option_brightness_boost))
            .addText(carContext.getString(R.string.car_option_brightness_boost_desc, currentLabel))
            .setOnClickListener {
                val nextPercent = dependencies.mirrorProController?.cycleBrightnessBoost()
                    ?: state.brightnessBoostPercent
                val nextLabel = formatBrightnessBoost(carContext, nextPercent)
                showCarToast(carContext, carContext.getString(R.string.car_brightness_boost_toast, nextLabel))
                invalidate()
            }
            .build()
    }

    private fun buildCropSystemBarsRow(state: CarMirrorDisplayState): Row = buildToggleRow(
        spec = ToggleRowSpec(
            iconRes = R.drawable.ic_keel_scale,
            titleRes = R.string.car_adv_crop_bars_title,
            statusRes = if (state.cropSystemBars) R.string.car_adv_crop_bars_on else R.string.car_adv_crop_bars_off,
            toastOnRes = R.string.car_adv_crop_bars_toast_on,
            toastOffRes = R.string.car_adv_crop_bars_toast_off
        ),
        onToggle = { dependencies.mirrorProController?.toggleCropSystemBars() == true }
    )

    private fun buildRotationRow(state: CarMirrorDisplayState): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_rotate))
        .setTitle(carContext.getString(R.string.car_adv_rotation_title))
        .addText(carContext.getString(R.string.car_adv_rotation_desc, state.rotationDegrees))
        .setOnClickListener {
            val next = dependencies.mirrorProController?.cycleRotation() ?: state.rotationDegrees
            showCarToast(carContext, carContext.getString(R.string.car_adv_rotation_toast, next))
            invalidate()
        }
        .build()

    private fun buildFpsCapRow(state: CarMirrorDisplayState): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_settings))
        .setTitle(carContext.getString(R.string.car_adv_fps_cap_title))
        .addText(carContext.getString(R.string.car_adv_fps_cap_desc, state.fpsCap))
        .setOnClickListener {
            val next = dependencies.mirrorProController?.cycleFpsCap() ?: state.fpsCap
            showCarToast(carContext, carContext.getString(R.string.car_adv_fps_cap_toast, next))
            invalidate()
        }
        .build()

    private fun buildNightFilterRow(state: CarMirrorDisplayState): Row {
        val statusRes =
            if (state.nightFilterEnabled) R.string.car_adv_night_filter_on else R.string.car_adv_night_filter_off
        return buildToggleRow(
            spec = ToggleRowSpec(
                iconRes = R.drawable.ic_keel_settings,
                titleRes = R.string.car_adv_night_filter_title,
                statusRes = statusRes,
                toastOnRes = R.string.car_adv_night_filter_toast_on,
                toastOffRes = R.string.car_adv_night_filter_toast_off
            ),
            onToggle = { dependencies.mirrorProController?.toggleNightFilter() == true }
        )
    }

    private fun buildAmbientPillarboxRow(state: CarMirrorDisplayState): Row {
        val statusRes =
            if (state.ambientPillarboxEnabled) {
                R.string.car_adv_ambient_pillarbox_on
            } else {
                R.string.car_adv_ambient_pillarbox_off
            }
        return buildToggleRow(
            spec = ToggleRowSpec(
                iconRes = R.drawable.ic_keel_mirror,
                titleRes = R.string.car_adv_ambient_pillarbox_title,
                statusRes = statusRes,
                toastOnRes = R.string.car_adv_ambient_pillarbox_toast_on,
                toastOffRes = R.string.car_adv_ambient_pillarbox_toast_off
            ),
            onToggle = { dependencies.mirrorProController?.toggleAmbientPillarbox() == true }
        )
    }

    private fun buildOverscanRow(state: CarMirrorDisplayState): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_scale))
        .setTitle(carContext.getString(R.string.car_adv_overscan_title))
        .addText(carContext.getString(R.string.car_adv_overscan_desc, state.overscanPercent))
        .setOnClickListener {
            val next = dependencies.mirrorProController?.cycleOverscan() ?: state.overscanPercent
            showCarToast(carContext, carContext.getString(R.string.car_adv_overscan_toast, next))
            invalidate()
        }
        .build()

    private fun buildGlobalDimmerRow(state: CarMirrorDisplayState): Row {
        val statusRes =
            if (state.globalDimmerActive) R.string.car_adv_global_dimmer_on else R.string.car_adv_global_dimmer_off
        return buildToggleRow(
            spec = ToggleRowSpec(
                iconRes = R.drawable.ic_keel_settings,
                titleRes = R.string.car_adv_global_dimmer_title,
                statusRes = statusRes,
                toastOnRes = R.string.car_adv_global_dimmer_toast_on,
                toastOffRes = R.string.car_adv_global_dimmer_toast_off
            ),
            onToggle = { dependencies.mirrorProController?.toggleGlobalDimmer() == true }
        )
    }

    private fun buildAutoDndRow(state: CarMirrorDisplayState): Row = buildToggleRow(
        spec = ToggleRowSpec(
            iconRes = R.drawable.ic_keel_settings,
            titleRes = R.string.car_adv_auto_dnd_title,
            statusRes = if (state.autoDndEnabled) R.string.car_adv_auto_dnd_on else R.string.car_adv_auto_dnd_off,
            toastOnRes = R.string.car_adv_auto_dnd_toast_on,
            toastOffRes = R.string.car_adv_auto_dnd_toast_off
        ),
        onToggle = { dependencies.mirrorProController?.toggleAutoDnd() == true }
    )

    private fun buildToggleRow(spec: ToggleRowSpec, onToggle: () -> Boolean): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, spec.iconRes))
        .setTitle(carContext.getString(spec.titleRes))
        .addText(carContext.getString(spec.statusRes))
        .setOnClickListener {
            val enabled = onToggle()
            val msgRes = if (enabled) spec.toastOnRes else spec.toastOffRes
            showCarToast(carContext, carContext.getString(msgRes))
            invalidate()
        }
        .build()

    private data class ToggleRowSpec(
        val iconRes: Int,
        val titleRes: Int,
        val statusRes: Int,
        val toastOnRes: Int,
        val toastOffRes: Int
    )
}
