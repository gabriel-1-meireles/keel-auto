package com.keel.auto.core.carbridge

/** Snapshot key used by [KeelCarSession] to deduplicate browser template invalidations. */
@Suppress("LongParameterList")
internal data class BrowserSessionUiKey(
    val currentUrl: String,
    val pageTitle: String,
    val isLoading: Boolean,
    val canGoBack: Boolean,
    val canGoForward: Boolean,
    val bookmarkCount: Int,
    val isDesktopMode: Boolean,
    val isAdBlockEnabled: Boolean,
    val isCookieBannerBlockEnabled: Boolean,
    val isBackgroundAudioEnabled: Boolean,
    val isPrivateMode: Boolean,
    val isCurrentHostAllowlisted: Boolean,
    val textZoom: Int,
    val historyCount: Int,
    val tabCount: Int,
    val detectedStreamUrl: String?
)

/**
 * Pure routing coordinator dispatching Android Auto steering-wheel `MediaSession` callbacks
 * and `CarAudioFocusManager` transitions between [CarMediaController] and [CarBrowserController].
 */
internal object CarSessionMediaRouter {
    fun toBrowserUiKey(state: CarBrowserState): BrowserSessionUiKey = BrowserSessionUiKey(
        currentUrl = state.currentUrl,
        pageTitle = state.pageTitle,
        isLoading = state.isLoading,
        canGoBack = state.canGoBack,
        canGoForward = state.canGoForward,
        bookmarkCount = state.bookmarks.size,
        isDesktopMode = state.isDesktopMode,
        isAdBlockEnabled = state.isAdBlockEnabled,
        isCookieBannerBlockEnabled = state.isCookieBannerBlockEnabled,
        isBackgroundAudioEnabled = state.isBackgroundAudioEnabled,
        isPrivateMode = state.isPrivateMode,
        isCurrentHostAllowlisted = state.isCurrentHostAllowlisted,
        textZoom = state.textZoom,
        historyCount = state.history.size,
        tabCount = state.tabs.size,
        detectedStreamUrl = state.detectedStreamUrl
    )

    fun buildMediaSessionActions(dependencies: CarBridgeDependencies): MediaSessionActions = MediaSessionActions(
        onPlay = { dispatchPlay(dependencies) },
        onPause = { dispatchPause(dependencies) },
        onNext = {
            if (shouldRouteSteeringToBrowser(dependencies)) {
                dependencies.browserController?.dispatchMediaAction(CarBrowserMediaAction.NEXT)
            } else {
                resolveActiveMediaController(dependencies)?.next()
            }
        },
        onPrevious = {
            if (shouldRouteSteeringToBrowser(dependencies)) {
                dependencies.browserController?.dispatchMediaAction(CarBrowserMediaAction.PREVIOUS)
            } else {
                resolveActiveMediaController(dependencies)?.previous()
            }
        },
        onStop = {
            if (shouldRouteSteeringToBrowser(dependencies)) {
                dependencies.browserController?.dispatchMediaAction(CarBrowserMediaAction.PAUSE)
            } else {
                resolveActiveMediaController(dependencies)?.stop()
            }
        },
        onSeekTo = { targetPosMs -> dispatchSeekTo(dependencies, targetPosMs) }
    )

    fun forwardAudioFocusToBrowser(dependencies: CarBridgeDependencies, focusState: CarAudioFocusState) {
        val browser = dependencies.browserController ?: return
        val activeMode = dependencies.sourceSwitcher?.activeMode?.value
        val targetBrowser =
            activeMode == CarVideoSourceMode.WEB_BROWSER ||
                browser.state.value.isBackgroundAudioEnabled
        if (!targetBrowser) return
        when (focusState) {
            CarAudioFocusState.DUCKED -> browser.onAudioFocusChanged(ducked = true, paused = false)
            CarAudioFocusState.LOSS_TRANSIENT, CarAudioFocusState.LOST ->
                browser.onAudioFocusChanged(ducked = false, paused = true)
            CarAudioFocusState.GAINED -> browser.onAudioFocusChanged(ducked = false, paused = false)
            CarAudioFocusState.NONE -> Unit
        }
    }

    fun isMediaPlaybackActive(status: CarMediaPlaybackStatus): Boolean =
        status == CarMediaPlaybackStatus.PLAYING || status == CarMediaPlaybackStatus.BUFFERING

    private fun dispatchPlay(dependencies: CarBridgeDependencies) {
        if (shouldRouteSteeringToBrowser(dependencies)) {
            dependencies.browserController?.dispatchMediaAction(CarBrowserMediaAction.PLAY)
        } else {
            val controller = resolveActiveMediaController(dependencies) ?: return
            val mediaState = controller.state.value
            if (mediaState.status == CarMediaPlaybackStatus.IDLE && mediaState.currentItem == null) {
                mediaState.items.firstOrNull()?.let { controller.selectItem(it.id) }
            } else if (!isMediaPlaybackActive(mediaState.status)) {
                controller.togglePlayPause()
            }
        }
    }

    private fun dispatchPause(dependencies: CarBridgeDependencies) {
        if (shouldRouteSteeringToBrowser(dependencies)) {
            dependencies.browserController?.dispatchMediaAction(CarBrowserMediaAction.PAUSE)
            return
        }
        val controller = resolveActiveMediaController(dependencies) ?: return
        if (isMediaPlaybackActive(controller.state.value.status)) {
            controller.togglePlayPause()
        }
    }

    private fun dispatchSeekTo(dependencies: CarBridgeDependencies, targetPosMs: Long) {
        if (shouldRouteSteeringToBrowser(dependencies)) {
            val action =
                if (targetPosMs >= 0L) CarBrowserMediaAction.SEEK_FORWARD else CarBrowserMediaAction.SEEK_BACK
            dependencies.browserController?.dispatchMediaAction(action)
            return
        }
        val controller = resolveActiveMediaController(dependencies) ?: return
        val deltaMs = targetPosMs - controller.state.value.positionMs
        if (deltaMs != 0L) {
            controller.seekBy(deltaMs)
        }
    }

    private fun shouldRouteSteeringToBrowser(dependencies: CarBridgeDependencies): Boolean {
        val browser = dependencies.browserController ?: return false
        val activeMode = dependencies.sourceSwitcher?.activeMode?.value
        val mediaState = dependencies.mediaController?.state?.value
        val mediaPlaying = mediaState != null && isMediaPlaybackActive(mediaState.status)
        return !mediaPlaying &&
            (activeMode == CarVideoSourceMode.WEB_BROWSER || browser.state.value.hasActiveWebMedia)
    }

    private fun resolveActiveMediaController(dependencies: CarBridgeDependencies): CarMediaController? {
        val controller = dependencies.mediaController ?: return null
        val activeMode = dependencies.sourceSwitcher?.activeMode?.value
        val state = controller.state.value
        val isTargeted =
            activeMode == null ||
                activeMode == CarVideoSourceMode.MEDIA_PLAYER ||
                state.currentItem != null ||
                state.status != CarMediaPlaybackStatus.IDLE
        return if (isTargeted) controller else null
    }
}
