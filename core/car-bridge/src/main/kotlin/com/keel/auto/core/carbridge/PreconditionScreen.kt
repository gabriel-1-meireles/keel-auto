package com.keel.auto.core.carbridge

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.versioning.CarAppApiLevels

/**
 * Android Auto Car Hub [ListTemplate] screen presenting source choices
 * (Mirror, Web Browser, Media Player / IPTV) and a direct resume action.
 */
class PreconditionScreen(carContext: CarContext, private val dependencies: CarBridgeDependencies) :
    Screen(carContext) {
    override fun onGetTemplate(): Template {
        val state = dependencies.videoSource.state.value
        val itemList =
            ItemList
                .Builder()
                .addItem(buildMirrorHubRow(state))
                .addItem(buildBrowserHubRow())
                .addItem(buildMediaHubRow())
                .build()

        return ListTemplate
            .Builder()
            .setHeader(
                Header
                    .Builder()
                    .setStartHeaderAction(Action.APP_ICON)
                    .setTitle(carContext.getString(R.string.car_app_title))
                    .addEndHeaderAction(buildResumeAction())
                    .build()
            )
            .setSingleList(itemList)
            .build()
    }

    private fun buildMirrorHubRow(state: VideoSourceState): Row {
        val statusTextRes =
            when (state) {
                VideoSourceState.WaitingPermission -> R.string.car_precondition_waiting_title
                VideoSourceState.Active, VideoSourceState.Paused -> R.string.car_hub_mirror_active
                VideoSourceState.Idle -> R.string.car_precondition_idle_title
            }
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_mirror))
            .setTitle(carContext.getString(R.string.car_hub_mirror_title))
            .addText(carContext.getString(statusTextRes))
            .setOnClickListener {
                dependencies.sourceSwitcher?.selectMode(CarVideoSourceMode.SCREEN_MIRROR)
                dependencies.sessionController.requestConsentFromPhone()
            }
            .build()
    }

    private fun buildBrowserHubRow(): Row {
        val url = dependencies.browserController?.state?.value?.currentUrl?.takeIf { it.isNotBlank() }
        val subtitle = url ?: carContext.getString(R.string.car_hub_browser_default)
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_browser))
            .setTitle(carContext.getString(R.string.car_hub_browser_title))
            .addText(subtitle)
            .setOnClickListener {
                selectHubMode(CarVideoSourceMode.WEB_BROWSER)
            }
            .build()
    }

    private fun buildMediaHubRow(): Row {
        val mediaState = dependencies.mediaController?.state?.value
        val trackTitle = mediaState?.currentItem?.title?.takeIf { it.isNotBlank() }
        val subtitle =
            when {
                trackTitle != null -> trackTitle
                mediaState != null && mediaState.items.isNotEmpty() ->
                    carContext.getString(R.string.car_hub_media_count, mediaState.items.size)
                else -> carContext.getString(R.string.car_hub_media_default)
            }
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_media))
            .setTitle(carContext.getString(R.string.car_hub_media_title))
            .addText(subtitle)
            .setOnClickListener {
                selectHubMode(CarVideoSourceMode.MEDIA_PLAYER)
            }
            .build()
    }

    private fun selectHubMode(targetMode: CarVideoSourceMode) {
        val switcher = dependencies.sourceSwitcher
        if (switcher == null) {
            showCarToast(carContext, carContext.getString(R.string.car_mode_unavailable))
            return
        }
        val alreadyActive =
            switcher.activeMode.value == targetMode &&
                dependencies.videoSource.state.value is VideoSourceState.Active
        switcher.selectMode(targetMode)
        if (alreadyActive) {
            if (screenManager.stackSize > 1) {
                screenManager.popToRoot()
            } else {
                pushScreenIfShallow(this) { MirrorNavigationScreen(carContext, dependencies) }
            }
        }
    }

    private fun buildResumeAction(): Action {
        val builder =
            Action
                .Builder()
                .setTitle(carContext.getString(R.string.car_action_resume))
                .setOnClickListener {
                    dependencies.sessionController.requestConsentFromPhone()
                }
        if (carContext.carAppApiLevel >= CarAppApiLevels.LEVEL_4) {
            builder.setFlags(Action.FLAG_PRIMARY)
        }
        return builder.build()
    }
}
