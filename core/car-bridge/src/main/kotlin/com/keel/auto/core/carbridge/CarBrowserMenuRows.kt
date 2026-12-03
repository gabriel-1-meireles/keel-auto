package com.keel.auto.core.carbridge

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Row

/**
 * Row builders for extended browser controls (detected stream handoff, multi-tab navigation,
 * forward, Speed Dial, AdBlock counter/allowlist, cookie banners, background audio, private mode,
 * and per-site override) rendered inside [CarBrowserMenuScreen].
 */
internal object CarBrowserMenuRows {
    fun buildExtendedControls(
        screen: Screen,
        carContext: CarContext,
        dependencies: CarBridgeDependencies,
        state: CarBrowserState
    ): List<Row> = buildList {
        if (!state.detectedStreamUrl.isNullOrBlank()) {
            add(buildOpenStreamRow(screen, carContext, dependencies, state))
        }
        add(buildTabsRow(screen, carContext, dependencies, state))
        if (state.hasActiveWebMedia || (!state.isSpeedDialVisible && !state.currentHost.isNullOrBlank())) {
            add(buildVideoFullscreenMenuRow(screen, carContext, dependencies))
        }
        add(buildEcoModeMenuRow(screen, carContext, dependencies, state))
        if (state.canGoForward) {
            add(buildForwardRow(screen, carContext, dependencies))
        }
        add(buildSpeedDialRow(screen, carContext, dependencies))
        add(buildCookieBannerRow(screen, carContext, dependencies, state))
        add(buildBackgroundAudioRow(screen, carContext, dependencies, state))
        add(buildPrivateModeRow(screen, carContext, dependencies, state))
        val host = state.currentHost
        if (!host.isNullOrBlank()) {
            add(buildAllowlistRow(screen, carContext, dependencies, host, state.isCurrentHostAllowlisted))
            add(buildSaveSiteOverrideRow(screen, carContext, dependencies, host))
        }
    }

    private fun buildOpenStreamRow(
        screen: Screen,
        carContext: CarContext,
        dependencies: CarBridgeDependencies,
        state: CarBrowserState
    ): Row {
        val desc =
            state.detectedStreamTitle.ifBlank {
                carContext.getString(R.string.car_browser_open_stream_desc)
            }
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_play))
            .setTitle(carContext.getString(R.string.car_browser_open_stream_title))
            .addText(desc)
            .setOnClickListener {
                val opened = dependencies.browserController?.openDetectedStreamInMediaPlayer() == true
                if (opened) {
                    showCarToast(carContext, carContext.getString(R.string.car_browser_open_stream_toast))
                    screen.screenManager.pop()
                }
            }
            .build()
    }

    private fun buildTabsRow(
        screen: Screen,
        carContext: CarContext,
        dependencies: CarBridgeDependencies,
        state: CarBrowserState
    ): Row {
        val count = state.tabs.size.coerceAtLeast(1)
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_browser))
            .setTitle(carContext.getString(R.string.car_browser_tabs_row_title, count))
            .addText(carContext.getString(R.string.car_browser_tabs_row_desc))
            .setOnClickListener {
                pushScreenIfShallow(screen) { CarBrowserTabsScreen(carContext, dependencies) }
            }
            .build()
    }

    private fun buildForwardRow(screen: Screen, carContext: CarContext, dependencies: CarBridgeDependencies): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_next))
        .setTitle(carContext.getString(R.string.car_browser_forward_title))
        .addText(carContext.getString(R.string.car_browser_forward_desc))
        .setOnClickListener {
            dependencies.browserController?.goForward()
            screen.screenManager.pop()
        }
        .build()

    private fun buildSpeedDialRow(screen: Screen, carContext: CarContext, dependencies: CarBridgeDependencies): Row =
        Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_home))
            .setTitle(carContext.getString(R.string.car_browser_speed_dial_row_title))
            .addText(carContext.getString(R.string.car_browser_speed_dial_row_desc))
            .setOnClickListener {
                dependencies.browserController?.openSpeedDial()
                screen.screenManager.pop()
            }
            .build()

    private fun buildCookieBannerRow(
        screen: Screen,
        carContext: CarContext,
        dependencies: CarBridgeDependencies,
        state: CarBrowserState
    ): Row {
        val statusRes =
            if (state.isCookieBannerBlockEnabled) {
                R.string.car_browser_cookie_banner_on
            } else {
                R.string.car_browser_cookie_banner_off
            }
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_settings))
            .setTitle(carContext.getString(R.string.car_browser_cookie_banner_title))
            .addText(carContext.getString(statusRes))
            .setOnClickListener {
                dependencies.browserController?.toggleCookieBannerBlock()
                screen.invalidate()
            }
            .build()
    }

    private fun buildBackgroundAudioRow(
        screen: Screen,
        carContext: CarContext,
        dependencies: CarBridgeDependencies,
        state: CarBrowserState
    ): Row {
        val statusRes =
            if (state.isBackgroundAudioEnabled) {
                R.string.car_browser_bg_audio_on
            } else {
                R.string.car_browser_bg_audio_off
            }
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_media))
            .setTitle(carContext.getString(R.string.car_browser_bg_audio_title))
            .addText(carContext.getString(statusRes))
            .setOnClickListener {
                dependencies.browserController?.toggleBackgroundAudio()
                screen.invalidate()
            }
            .build()
    }

    private fun buildPrivateModeRow(
        screen: Screen,
        carContext: CarContext,
        dependencies: CarBridgeDependencies,
        state: CarBrowserState
    ): Row {
        val statusRes =
            if (state.isPrivateMode) {
                R.string.car_browser_private_mode_on
            } else {
                R.string.car_browser_private_mode_off
            }
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_settings))
            .setTitle(carContext.getString(R.string.car_browser_private_mode_title))
            .addText(carContext.getString(statusRes))
            .setOnClickListener {
                dependencies.browserController?.togglePrivateMode()
                screen.invalidate()
            }
            .build()
    }

    private fun buildAllowlistRow(
        screen: Screen,
        carContext: CarContext,
        dependencies: CarBridgeDependencies,
        host: String,
        isAllowlisted: Boolean
    ): Row {
        val statusRes =
            if (isAllowlisted) R.string.car_browser_allowlist_on else R.string.car_browser_allowlist_off
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_settings))
            .setTitle(carContext.getString(R.string.car_browser_allowlist_title, host))
            .addText(carContext.getString(statusRes))
            .setOnClickListener {
                dependencies.browserController?.toggleCurrentHostAllowlist()
                screen.invalidate()
            }
            .build()
    }

    private fun buildSaveSiteOverrideRow(
        screen: Screen,
        carContext: CarContext,
        dependencies: CarBridgeDependencies,
        host: String
    ): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_settings))
        .setTitle(carContext.getString(R.string.car_browser_site_override_title))
        .addText(carContext.getString(R.string.car_browser_site_override_desc, host))
        .setOnClickListener {
            val saved = dependencies.browserController?.saveCurrentSiteOverride() == true
            if (saved) {
                showCarToast(carContext, carContext.getString(R.string.car_browser_site_override_saved))
                screen.invalidate()
            }
        }
        .build()
}

private fun buildVideoFullscreenMenuRow(
    screen: Screen,
    carContext: CarContext,
    dependencies: CarBridgeDependencies
): Row = Row
    .Builder()
    .setImage(buildCarIcon(carContext, R.drawable.ic_keel_scale))
    .setTitle(carContext.getString(R.string.car_browser_video_fullscreen_title))
    .addText(carContext.getString(R.string.car_browser_video_fullscreen_desc))
    .setOnClickListener {
        dependencies.browserController?.enterVideoFullscreen()
        screen.screenManager.pop()
    }
    .build()

private fun buildEcoModeMenuRow(
    screen: Screen,
    carContext: CarContext,
    dependencies: CarBridgeDependencies,
    state: CarBrowserState
): Row {
    val statusRes =
        if (state.isEcoModeEnabled) {
            R.string.car_browser_eco_mode_on
        } else {
            R.string.car_browser_eco_mode_off
        }
    return Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_settings))
        .setTitle(carContext.getString(R.string.car_browser_eco_mode_title))
        .addText(carContext.getString(statusRes))
        .setOnClickListener {
            dependencies.browserController?.toggleEcoMode()
            val nextStatus =
                if (!state.isEcoModeEnabled) {
                    R.string.car_browser_eco_mode_on
                } else {
                    R.string.car_browser_eco_mode_off
                }
            showCarToast(carContext, carContext.getString(nextStatus))
            screen.invalidate()
        }
        .build()
}
