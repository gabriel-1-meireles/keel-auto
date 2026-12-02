package com.keel.auto.core.carbridge

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Template

/**
 * Shallow Android Auto screen for switching between open browser tabs (up to 4), opening a new
 * Speed Dial tab, or closing the active tab within `carListLimit`.
 */
class CarBrowserTabsScreen(carContext: CarContext, private val dependencies: CarBridgeDependencies) :
    Screen(carContext) {
    override fun onGetTemplate(): Template {
        val state = dependencies.browserController?.state?.value ?: CarBrowserState()
        val limit = carListLimit(carContext)
        val actionRows = buildActionRows(state)
        val maxTabs = (limit - actionRows.size).coerceAtLeast(1)
        val visibleTabs = state.tabs.take(maxTabs)
        val visibleActions = actionRows.take((limit - visibleTabs.size).coerceAtLeast(0))

        val builder =
            ListTemplate
                .Builder()
                .setHeader(buildBackHeader(carContext, R.string.car_browser_tabs_screen_title))

        if (visibleTabs.isNotEmpty()) {
            val tabList = ItemList.Builder()
            visibleTabs.forEach { tab -> tabList.addItem(buildTabRow(tab)) }
            builder.addSectionedList(
                SectionedItemList.create(
                    tabList.build(),
                    carContext.getString(R.string.car_browser_tabs_section_open)
                )
            )
        }

        if (visibleActions.isNotEmpty()) {
            val actionsList = ItemList.Builder()
            visibleActions.forEach { actionsList.addItem(it) }
            builder.addSectionedList(
                SectionedItemList.create(
                    actionsList.build(),
                    carContext.getString(R.string.car_browser_tabs_section_actions)
                )
            )
        }

        return builder.build()
    }

    private fun buildTabRow(tab: CarBrowserTab): Row {
        val displayTitle =
            tab.title.ifBlank {
                if (tab.isSpeedDial) {
                    carContext.getString(R.string.car_browser_tab_speed_dial)
                } else {
                    tab.url
                }
            }
        val subtitleBase =
            if (tab.isSpeedDial) {
                carContext.getString(R.string.car_browser_tab_speed_dial)
            } else {
                tab.url
            }
        val subtitle =
            if (tab.isActive) {
                carContext.getString(R.string.car_browser_tab_active_desc, subtitleBase)
            } else {
                subtitleBase
            }
        return Row
            .Builder()
            .setImage(
                buildCarIcon(
                    carContext,
                    if (tab.isActive) R.drawable.ic_keel_browser_active else R.drawable.ic_keel_browser
                )
            )
            .setTitle(displayTitle)
            .addText(subtitle)
            .setOnClickListener {
                dependencies.browserController?.switchTab(tab.id)
                popToMirrorOrRoot()
            }
            .build()
    }

    private fun buildActionRows(state: CarBrowserState): List<Row> = buildList {
        add(
            Row
                .Builder()
                .setImage(buildCarIcon(carContext, R.drawable.ic_keel_browser))
                .setTitle(carContext.getString(R.string.car_browser_tab_new_title))
                .addText(carContext.getString(R.string.car_browser_tab_new_desc))
                .setOnClickListener {
                    val created = dependencies.browserController?.createTab() == true
                    if (created) {
                        popToMirrorOrRoot()
                    } else {
                        showCarToast(carContext, carContext.getString(R.string.car_browser_tab_limit_toast))
                    }
                }
                .build()
        )
        val activeTab = state.tabs.firstOrNull { it.isActive }
        if (activeTab != null) {
            add(
                Row
                    .Builder()
                    .setImage(buildCarIcon(carContext, R.drawable.ic_keel_stop))
                    .setTitle(carContext.getString(R.string.car_browser_tab_close_title))
                    .addText(carContext.getString(R.string.car_browser_tab_close_desc))
                    .setOnClickListener {
                        dependencies.browserController?.closeTab(activeTab.id)
                        invalidate()
                    }
                    .build()
            )
        }
    }

    private fun popToMirrorOrRoot() {
        while (screenManager.stackSize > 1 && screenManager.top !is MirrorNavigationScreen) {
            screenManager.pop()
        }
    }
}
