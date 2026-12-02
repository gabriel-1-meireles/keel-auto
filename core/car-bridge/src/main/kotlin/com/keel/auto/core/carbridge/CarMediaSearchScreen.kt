package com.keel.auto.core.carbridge

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template

internal fun filterMediaEntries(items: List<CarMediaEntry>, query: String): List<CarMediaEntry> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return items
    return items.filter { entry ->
        entry.title.contains(trimmed, ignoreCase = true) ||
            entry.subtitle.contains(trimmed, ignoreCase = true) ||
            entry.group.contains(trimmed, ignoreCase = true) ||
            entry.category.contains(trimmed, ignoreCase = true)
    }
}

/**
 * Car-safe search screen filtering the media / IPTV catalog via [SearchTemplate].
 */
class CarMediaSearchScreen(carContext: CarContext, private val dependencies: CarBridgeDependencies) :
    Screen(carContext) {
    private var currentQuery: String = ""

    private val searchCallback =
        object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) {
                currentQuery = searchText
                invalidate()
            }

            override fun onSearchSubmitted(searchText: String) {
                currentQuery = searchText
                invalidate()
            }
        }

    override fun onGetTemplate(): Template {
        val mediaState = dependencies.mediaController?.state?.value ?: CarMediaState()
        val matches = filterMediaEntries(mediaState.items, currentQuery).take(carListLimit(carContext))
        val listBuilder =
            ItemList
                .Builder()
                .setNoItemsMessage(carContext.getString(R.string.car_media_search_empty))
        matches.forEach { entry ->
            listBuilder.addItem(
                buildMediaItemRow(
                    screen = this,
                    dependencies = dependencies,
                    entry = entry,
                    isCurrent = entry.id == mediaState.currentItem?.id
                )
            )
        }
        return SearchTemplate
            .Builder(searchCallback)
            .setHeaderAction(Action.BACK)
            .setSearchHint(carContext.getString(R.string.car_media_search_hint))
            .setShowKeyboardByDefault(true)
            .setItemList(listBuilder.build())
            .build()
    }
}
