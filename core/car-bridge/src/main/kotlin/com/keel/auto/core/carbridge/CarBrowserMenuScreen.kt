package com.keel.auto.core.carbridge

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Template

internal data class BrowserMenuBudget(
    val controlCount: Int,
    val bookmarkCount: Int,
    val historyCount: Int,
    val includeClearHistory: Boolean
)

internal fun computeBrowserMenuBudget(
    limit: Int,
    totalControls: Int,
    bookmarkTotal: Int,
    historyTotal: Int
): BrowserMenuBudget {
    val safeLimit = limit.coerceAtLeast(0)
    val minBookmarkReserve = if (bookmarkTotal > 0) 1 else 0
    val minHistoryReserve = if (historyTotal > 0) 1 else 0
    val maxControls = (safeLimit - minBookmarkReserve - minHistoryReserve).coerceAtLeast(0)
    val controlCount = minOf(totalControls, maxControls)
    val remaining = (safeLimit - controlCount).coerceAtLeast(0)
    val bookmarkCap = (remaining - minHistoryReserve).coerceAtLeast(0)
    val desiredBookmarks =
        if (historyTotal > 0 && remaining >= 4) {
            minOf(bookmarkTotal, remaining / 2)
        } else {
            minOf(bookmarkTotal, bookmarkCap)
        }
    val bookmarkCount = desiredBookmarks.coerceAtMost(bookmarkCap)
    val historyCount = minOf(historyTotal, (remaining - bookmarkCount).coerceAtLeast(0))
    val includeClearHistory = historyTotal > 0 && controlCount + bookmarkCount + historyCount < safeLimit
    return BrowserMenuBudget(
        controlCount = controlCount,
        bookmarkCount = bookmarkCount,
        historyCount = historyCount,
        includeClearHistory = includeClearHistory
    )
}

internal fun nextBrowserTextZoom(currentZoom: Int): Int = when {
    currentZoom < ZOOM_LOW || currentZoom >= ZOOM_HIGH -> ZOOM_LOW
    currentZoom < ZOOM_MID -> ZOOM_MID
    else -> ZOOM_HIGH
}

private const val ZOOM_LOW = 90
private const val ZOOM_MID = 110
private const val ZOOM_HIGH = 130

/**
 * Browser bookmarks, recent history, and browser/display controls menu
 * opened from the Web Browser action strip.
 */
class CarBrowserMenuScreen(carContext: CarContext, private val dependencies: CarBridgeDependencies) :
    Screen(carContext) {
    override fun onGetTemplate(): Template {
        val limit = carListLimit(carContext)
        val browserState = dependencies.browserController?.state?.value ?: CarBrowserState()
        val allControls = buildControlRows(browserState)
        val budget =
            computeBrowserMenuBudget(
                limit = limit,
                totalControls = allControls.size,
                bookmarkTotal = browserState.bookmarks.size,
                historyTotal = browserState.history.size
            )
        val visibleBookmarks = browserState.bookmarks.take(budget.bookmarkCount)
        val visibleHistory = browserState.history.take(budget.historyCount)

        val builder =
            ListTemplate
                .Builder()
                .setHeader(buildBackHeader(carContext, R.string.car_browser_menu_title))

        if (visibleBookmarks.isNotEmpty()) {
            val bookmarksList = ItemList.Builder()
            visibleBookmarks.forEach { bookmarksList.addItem(buildBookmarkRow(it)) }
            builder.addSectionedList(
                SectionedItemList.create(
                    bookmarksList.build(),
                    carContext.getString(R.string.car_browser_section_bookmarks)
                )
            )
        }

        if (visibleHistory.isNotEmpty()) {
            val historyList = ItemList.Builder()
            visibleHistory.forEach { historyList.addItem(buildHistoryRow(it)) }
            if (budget.includeClearHistory) {
                historyList.addItem(buildClearHistoryRow())
            }
            builder.addSectionedList(
                SectionedItemList.create(
                    historyList.build(),
                    carContext.getString(R.string.car_browser_section_history)
                )
            )
        }

        val controlsList = ItemList.Builder()
        allControls.take(budget.controlCount).forEach { controlsList.addItem(it) }
        builder.addSectionedList(
            SectionedItemList.create(
                controlsList.build(),
                carContext.getString(R.string.car_browser_section_controls)
            )
        )
        return builder.build()
    }

    private fun buildControlRows(state: CarBrowserState): List<Row> {
        val extended = CarBrowserMenuRows.buildExtendedControls(this, carContext, dependencies, state)
        val hasStream = !state.detectedStreamUrl.isNullOrBlank()
        val streamRow = if (hasStream) extended.firstOrNull() else null
        val afterStream = if (hasStream) extended.drop(1) else extended
        val tabsRow = afterStream.firstOrNull()
        val remainingExtended = afterStream.drop(1)
        return buildList {
            streamRow?.let(::add)
            tabsRow?.let(::add)
            add(buildSearchRow())
            add(buildSaveBookmarkRow(state))
            add(buildDesktopModeRow(state))
            add(buildAdBlockRow(state))
            add(buildTextZoomRow(state))
            addAll(remainingExtended)
            add(buildViewportModeOptionRow(this@CarBrowserMenuScreen, dependencies))
            buildBrightnessBoostOptionRow(this@CarBrowserMenuScreen, dependencies)?.let(::add)
            add(buildScaleOptionRow(this@CarBrowserMenuScreen, dependencies))
            add(buildLandscapeOptionRow(this@CarBrowserMenuScreen, dependencies))
        }
    }

    private fun buildBookmarkRow(bookmark: CarBrowserBookmark): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_bookmarks))
        .setTitle(bookmark.title)
        .addText(bookmark.url)
        .setOnClickListener {
            dependencies.browserController?.selectBookmark(bookmark.id)
            screenManager.pop()
        }
        .build()

    private fun buildHistoryRow(entry: CarBrowserBookmark): Row {
        val title = entry.title.ifBlank { entry.url }
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_recents))
            .setTitle(title)
            .addText(entry.url)
            .setOnClickListener {
                val browser = dependencies.browserController
                if (entry.url.isNotBlank()) {
                    browser?.loadUrlOrSearch(entry.url)
                } else {
                    browser?.selectBookmark(entry.id)
                }
                screenManager.pop()
            }
            .build()
    }

    private fun buildClearHistoryRow(): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_stop))
        .setTitle(carContext.getString(R.string.car_browser_clear_history_title))
        .addText(carContext.getString(R.string.car_browser_clear_history_desc))
        .setOnClickListener {
            dependencies.browserController?.clearHistory()
            showCarToast(carContext, carContext.getString(R.string.car_browser_history_cleared))
            invalidate()
        }
        .build()

    private fun buildSearchRow(): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_search))
        .setTitle(carContext.getString(R.string.car_browser_search_row_title))
        .addText(carContext.getString(R.string.car_browser_search_row_desc))
        .setOnClickListener {
            pushScreenIfShallow(this) { CarBrowserSearchScreen(carContext, dependencies) }
        }
        .build()

    private fun buildSaveBookmarkRow(state: CarBrowserState): Row {
        val description =
            state.pageTitle.takeIf { it.isNotBlank() }
                ?: state.currentUrl.takeIf { it.isNotBlank() }
                ?: carContext.getString(R.string.car_browser_save_bookmark_desc)
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_bookmarks))
            .setTitle(carContext.getString(R.string.car_browser_save_bookmark_title))
            .addText(description)
            .setOnClickListener {
                val saved = dependencies.browserController?.addCurrentBookmark() == true
                val msgRes =
                    if (saved) {
                        R.string.car_browser_bookmark_saved
                    } else {
                        R.string.car_browser_bookmark_save_failed
                    }
                showCarToast(carContext, carContext.getString(msgRes))
                if (saved) {
                    invalidate()
                }
            }
            .build()
    }

    private fun buildDesktopModeRow(state: CarBrowserState): Row {
        val statusRes = if (state.isDesktopMode) R.string.car_browser_desktop_on else R.string.car_browser_desktop_off
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_browser))
            .setTitle(carContext.getString(R.string.car_browser_desktop_title))
            .addText(carContext.getString(statusRes))
            .setOnClickListener {
                dependencies.browserController?.toggleDesktopMode()
                val nextStatus =
                    if (!state.isDesktopMode) {
                        R.string.car_browser_desktop_on
                    } else {
                        R.string.car_browser_desktop_off
                    }
                showCarToast(carContext, carContext.getString(nextStatus))
                invalidate()
            }
            .build()
    }

    private fun buildAdBlockRow(state: CarBrowserState): Row {
        val statusText =
            when {
                state.isAdBlockEnabled && state.blockedAdCount > 0 ->
                    carContext.getString(R.string.car_browser_adblock_on_count, state.blockedAdCount)
                state.isAdBlockEnabled -> carContext.getString(R.string.car_browser_adblock_on)
                else -> carContext.getString(R.string.car_browser_adblock_off)
            }
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_settings))
            .setTitle(carContext.getString(R.string.car_browser_adblock_title))
            .addText(statusText)
            .setOnClickListener {
                dependencies.browserController?.toggleAdBlock()
                val nextStatus =
                    if (!state.isAdBlockEnabled) {
                        R.string.car_browser_adblock_on
                    } else {
                        R.string.car_browser_adblock_off
                    }
                showCarToast(carContext, carContext.getString(nextStatus))
                invalidate()
            }
            .build()
    }

    private fun buildTextZoomRow(state: CarBrowserState): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_scale))
        .setTitle(carContext.getString(R.string.car_browser_text_zoom_title))
        .addText(carContext.getString(R.string.car_browser_text_zoom_desc, state.textZoom))
        .setOnClickListener {
            val nextZoom = nextBrowserTextZoom(state.textZoom)
            dependencies.browserController?.adjustTextZoom(nextZoom - state.textZoom)
            showCarToast(carContext, carContext.getString(R.string.car_browser_text_zoom_toast, nextZoom))
            invalidate()
        }
        .build()
}
