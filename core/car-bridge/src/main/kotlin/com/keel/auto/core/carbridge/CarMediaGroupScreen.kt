package com.keel.auto.core.carbridge

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Template

/**
 * Secondary media catalog screen displaying playable items belonging to a category or IPTV group.
 */
class CarMediaGroupScreen(
    carContext: CarContext,
    private val dependencies: CarBridgeDependencies,
    private val groupTitle: String,
    private val itemMatcher: (CarMediaEntry) -> Boolean = { entry ->
        entry.group.equals(groupTitle, ignoreCase = true) ||
            entry.category.equals(groupTitle, ignoreCase = true) ||
            entry.subtitle.equals(groupTitle, ignoreCase = true)
    }
) : Screen(carContext) {
    override fun onGetTemplate(): Template {
        val mediaState = dependencies.mediaController?.state?.value ?: CarMediaState()
        val items = mediaState.items.filter(itemMatcher).take(carListLimit(carContext))
        val listBuilder =
            ItemList
                .Builder()
                .setNoItemsMessage(carContext.getString(R.string.car_media_group_empty))
        items.forEach { entry ->
            listBuilder.addItem(
                buildMediaItemRow(
                    screen = this,
                    dependencies = dependencies,
                    entry = entry,
                    isCurrent = entry.id == mediaState.currentItem?.id
                )
            )
        }
        val header =
            Header
                .Builder()
                .setStartHeaderAction(Action.BACK)
                .setTitle(groupTitle)
                .addEndHeaderAction(buildMediaSearchHeaderAction(this, dependencies))
                .build()
        return ListTemplate
            .Builder()
            .setHeader(header)
            .setSingleList(listBuilder.build())
            .build()
    }
}
