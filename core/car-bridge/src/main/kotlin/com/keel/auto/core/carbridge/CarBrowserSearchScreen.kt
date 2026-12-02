package com.keel.auto.core.carbridge

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template

/**
 * Car-safe search screen allowing the driver to filter browser bookmarks and recent history,
 * or submit a URL / search query directly to [CarBrowserController].
 */
class CarBrowserSearchScreen(carContext: CarContext, private val dependencies: CarBridgeDependencies) :
    Screen(carContext) {
    private var currentQuery: String = ""

    private val searchCallback =
        object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) {
                currentQuery = searchText
                invalidate()
            }

            override fun onSearchSubmitted(searchText: String) {
                val trimmed = searchText.trim()
                if (trimmed.isNotEmpty()) {
                    dependencies.browserController?.loadUrlOrSearch(trimmed)
                }
                popToMirrorOrRoot()
            }
        }

    override fun onGetTemplate(): Template {
        val state = dependencies.browserController?.state?.value ?: CarBrowserState()
        val limit = carListLimit(carContext)
        val trimmedQuery = currentQuery.trim()
        val listBuilder =
            ItemList
                .Builder()
                .setNoItemsMessage(carContext.getString(R.string.car_browser_no_bookmarks))
        var remaining = limit
        if (trimmedQuery.isNotEmpty() && remaining > 0) {
            listBuilder.addItem(buildDirectQueryRow(trimmedQuery))
            remaining -= 1
        }
        val suggestions = combineSuggestions(state.bookmarks, state.history, trimmedQuery).take(remaining)
        suggestions.forEach { suggestion ->
            listBuilder.addItem(buildSuggestionRow(suggestion))
        }
        return SearchTemplate
            .Builder(searchCallback)
            .setHeaderAction(Action.BACK)
            .setSearchHint(carContext.getString(R.string.car_browser_search_hint))
            .setShowKeyboardByDefault(true)
            .setItemList(listBuilder.build())
            .build()
    }

    private fun buildDirectQueryRow(query: String): Row {
        val looksLikeUrl = !query.any { it.isWhitespace() } && (query.contains("://") || query.contains('.'))
        val titleRes =
            if (looksLikeUrl) {
                R.string.car_browser_search_submit_url
            } else {
                R.string.car_browser_search_submit_query
            }
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_search))
            .setTitle(carContext.getString(titleRes, query))
            .addText(carContext.getString(R.string.car_browser_search_submit_desc))
            .setOnClickListener {
                dependencies.browserController?.loadUrlOrSearch(query)
                popToMirrorOrRoot()
            }
            .build()
    }

    private fun buildSuggestionRow(entry: SearchSuggestion): Row {
        val iconRes = if (entry.isHistory) R.drawable.ic_keel_recents else R.drawable.ic_keel_bookmarks
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, iconRes))
            .setTitle(entry.bookmark.title.ifBlank { entry.bookmark.url })
            .addText(entry.bookmark.url)
            .setOnClickListener {
                val controller = dependencies.browserController
                if (entry.isHistory) {
                    controller?.loadUrlOrSearch(entry.bookmark.url)
                } else {
                    controller?.selectBookmark(entry.bookmark.id)
                }
                popToMirrorOrRoot()
            }
            .build()
    }

    private fun popToMirrorOrRoot() {
        while (screenManager.stackSize > 1 && screenManager.top !is MirrorNavigationScreen) {
            screenManager.pop()
        }
    }

    private fun combineSuggestions(
        bookmarks: List<CarBrowserBookmark>,
        history: List<CarBrowserBookmark>,
        query: String
    ): List<SearchSuggestion> {
        val matchedBookmarks = filterEntries(bookmarks, query)
        val seenUrls = matchedBookmarks.map { it.url.trimEnd('/') }.toHashSet()
        val matchedHistory =
            filterEntries(history, query)
                .filter { seenUrls.add(it.url.trimEnd('/')) }
        return matchedBookmarks.map { SearchSuggestion(it, isHistory = false) } +
            matchedHistory.map { SearchSuggestion(it, isHistory = true) }
    }

    private fun filterEntries(entries: List<CarBrowserBookmark>, query: String): List<CarBrowserBookmark> {
        if (query.isEmpty()) return entries
        return entries.filter {
            it.title.contains(query, ignoreCase = true) ||
                it.url.contains(query, ignoreCase = true)
        }
    }

    private data class SearchSuggestion(val bookmark: CarBrowserBookmark, val isHistory: Boolean)
}
