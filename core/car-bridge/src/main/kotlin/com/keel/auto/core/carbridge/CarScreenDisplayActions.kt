package com.keel.auto.core.carbridge

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Header
import androidx.car.app.model.Row
import androidx.core.graphics.drawable.IconCompat

internal const val MAX_TEMPLATE_STACK = 5
internal const val MAX_HUB_PUSH_STACK = 4
internal const val SEEK_STEP_MS = 15_000L
internal const val DEFAULT_HOME_URL = "https://www.google.com"
internal const val YOUTUBE_HOME_URL = "https://www.youtube.com"
private const val DEFAULT_LIST_LIMIT = 12
private const val MIN_LIST_LIMIT = 6

internal fun buildCarIcon(carContext: CarContext, resId: Int, tint: CarColor? = null): CarIcon {
    val builder = CarIcon.Builder(IconCompat.createWithResource(carContext, resId))
    if (tint != null) {
        builder.setTint(tint)
    }
    return builder.build()
}

internal fun buildBackHeader(carContext: CarContext, titleRes: Int): Header = Header
    .Builder()
    .setStartHeaderAction(Action.BACK)
    .setTitle(carContext.getString(titleRes))
    .build()

internal fun carListLimit(carContext: CarContext): Int = runCatching {
    carContext
        .getCarService(ConstraintManager::class.java)
        .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
}.getOrDefault(DEFAULT_LIST_LIMIT).coerceAtLeast(MIN_LIST_LIMIT)

internal fun showCarToast(carContext: CarContext, message: String, duration: Int = CarToast.LENGTH_SHORT) {
    CarToast.makeText(carContext, message, duration).show()
}

internal fun showModeSwitchedToast(carContext: CarContext, mode: CarVideoSourceMode) {
    val labelRes =
        when (mode) {
            CarVideoSourceMode.SCREEN_MIRROR -> R.string.car_hub_mirror_title
            CarVideoSourceMode.WEB_BROWSER -> R.string.car_hub_browser_title
            CarVideoSourceMode.MEDIA_PLAYER -> R.string.car_hub_media_title
        }
    val modeLabel = carContext.getString(labelRes)
    showCarToast(carContext, carContext.getString(R.string.car_source_mode_toast, modeLabel))
}

internal fun formatScaleMode(carContext: CarContext, mode: CarScaleMode): String = when (mode) {
    CarScaleMode.FIT -> carContext.getString(R.string.car_scale_mode_fit)
    CarScaleMode.FILL -> carContext.getString(R.string.car_scale_mode_fill)
    CarScaleMode.CROP -> carContext.getString(R.string.car_scale_mode_crop)
}

internal fun cycleScaleAndNotify(screen: Screen, dependencies: CarBridgeDependencies) {
    val nextMode = dependencies.videoSource.cycleScaleMode()
    val scaleLabel = formatScaleMode(screen.carContext, nextMode)
    val message = screen.carContext.getString(R.string.car_scale_mode_toast, scaleLabel)
    showCarToast(screen.carContext, message)
    screen.invalidate()
}

internal fun toggleLandscapeAndNotify(screen: Screen, dependencies: CarBridgeDependencies) {
    val forced = dependencies.sessionController.toggleForceLandscape()
    val msgRes = if (forced) R.string.car_landscape_on else R.string.car_landscape_off
    showCarToast(screen.carContext, screen.carContext.getString(msgRes))
    screen.invalidate()
}

internal fun pushScreenIfShallow(
    screen: Screen,
    maxDepth: Int = MAX_TEMPLATE_STACK,
    createTarget: () -> Screen
): Boolean {
    if (screen.screenManager.stackSize >= maxDepth) {
        showCarToast(screen.carContext, screen.carContext.getString(R.string.car_stack_limit_reached))
        return false
    }
    screen.screenManager.push(createTarget())
    return true
}

internal fun buildScaleOptionRow(screen: Screen, dependencies: CarBridgeDependencies): Row {
    val ctx = screen.carContext
    val currentScale = formatScaleMode(ctx, dependencies.videoSource.scaleMode.value)
    return Row
        .Builder()
        .setImage(buildCarIcon(ctx, R.drawable.ic_keel_scale))
        .setTitle(ctx.getString(R.string.car_option_scale))
        .addText(ctx.getString(R.string.car_option_scale_desc, currentScale))
        .setOnClickListener { cycleScaleAndNotify(screen, dependencies) }
        .build()
}

internal fun formatRenderQuality(carContext: CarContext, quality: CarRenderQuality): String = when (quality) {
    CarRenderQuality.BALANCED -> carContext.getString(R.string.car_render_quality_balanced)
    CarRenderQuality.HIGH_SHARPNESS -> carContext.getString(R.string.car_render_quality_high)
}

internal fun cycleRenderQualityAndNotify(screen: Screen, dependencies: CarBridgeDependencies) {
    val nextQuality = dependencies.videoSource.cycleRenderQuality()
    val qualityLabel = formatRenderQuality(screen.carContext, nextQuality)
    val message = screen.carContext.getString(R.string.car_render_quality_toast, qualityLabel)
    showCarToast(screen.carContext, message)
    screen.invalidate()
}

internal fun buildRenderQualityOptionRow(screen: Screen, dependencies: CarBridgeDependencies): Row {
    val ctx = screen.carContext
    val currentQuality = formatRenderQuality(ctx, dependencies.videoSource.currentRenderQuality())
    return Row
        .Builder()
        .setImage(buildCarIcon(ctx, R.drawable.ic_keel_settings))
        .setTitle(ctx.getString(R.string.car_option_render_quality))
        .addText(ctx.getString(R.string.car_option_render_quality_desc, currentQuality))
        .setOnClickListener { cycleRenderQualityAndNotify(screen, dependencies) }
        .build()
}

internal fun buildLandscapeOptionRow(screen: Screen, dependencies: CarBridgeDependencies): Row {
    val ctx = screen.carContext
    val descRes =
        if (dependencies.sessionController.isForceLandscape.value) {
            R.string.car_landscape_on
        } else {
            R.string.car_landscape_off
        }
    return Row
        .Builder()
        .setImage(buildCarIcon(ctx, R.drawable.ic_keel_rotate))
        .setTitle(ctx.getString(R.string.car_option_landscape))
        .addText(ctx.getString(descRes))
        .setOnClickListener { toggleLandscapeAndNotify(screen, dependencies) }
        .build()
}
