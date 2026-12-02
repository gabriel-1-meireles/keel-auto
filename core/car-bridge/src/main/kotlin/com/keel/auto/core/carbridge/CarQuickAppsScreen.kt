package com.keel.auto.core.carbridge

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template

/**
 * Native Android Auto [ListTemplate] screen listing favorite and launchable phone apps
 * exposed by [CarMirrorProController.getQuickApps].
 */
class CarQuickAppsScreen(carContext: CarContext, private val dependencies: CarBridgeDependencies) :
    Screen(carContext) {
    override fun onGetTemplate(): Template {
        val apps = dependencies.mirrorProController?.getQuickApps().orEmpty().take(carListLimit(carContext))
        val listBuilder =
            ItemList
                .Builder()
                .setNoItemsMessage(carContext.getString(R.string.car_quick_apps_empty))
        apps.forEach { app ->
            listBuilder.addItem(buildQuickAppRow(app))
        }
        return ListTemplate
            .Builder()
            .setHeader(buildBackHeader(carContext, R.string.car_quick_apps_title))
            .setSingleList(listBuilder.build())
            .build()
    }

    private fun buildQuickAppRow(app: CarQuickApp): Row {
        val displayLabel = app.label.ifBlank { app.packageName }
        val subtitle =
            if (app.isFavorite) {
                carContext.getString(R.string.car_quick_apps_favorite)
            } else {
                app.packageName
            }
        val iconRes = if (app.isFavorite) R.drawable.ic_keel_bookmarks else R.drawable.ic_keel_mirror
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, iconRes))
            .setTitle(displayLabel)
            .addText(subtitle)
            .setOnClickListener {
                val launched = dependencies.mirrorProController?.launchQuickApp(app.packageName) == true
                if (launched) {
                    popToMirrorOrRoot(this)
                } else {
                    showCarToast(carContext, carContext.getString(R.string.car_quick_apps_launch_failed, displayLabel))
                }
            }
            .build()
    }
}
