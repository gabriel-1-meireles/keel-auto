package com.keel.auto.carbridge

import com.keel.auto.core.carbridge.CarBrowserBookmark
import com.keel.auto.core.carbridge.CarBrowserController
import com.keel.auto.core.carbridge.CarBrowserInputRequest
import com.keel.auto.core.carbridge.CarBrowserMediaAction
import com.keel.auto.core.carbridge.CarBrowserState
import com.keel.auto.core.carbridge.CarBrowserTab
import com.keel.auto.core.carbridge.CarMediaController
import com.keel.auto.core.carbridge.CarMediaEntry
import com.keel.auto.core.carbridge.CarMediaPlaybackStatus
import com.keel.auto.core.carbridge.CarMediaPlaylist
import com.keel.auto.core.carbridge.CarMediaState
import com.keel.auto.core.carbridge.CarMediaTrack
import com.keel.auto.feature.browser.BrowserBookmark
import com.keel.auto.feature.browser.BrowserHistoryEntry
import com.keel.auto.feature.browser.BrowserInputRequest
import com.keel.auto.feature.browser.BrowserMediaCommand
import com.keel.auto.feature.browser.BrowserSiteSettingsResolver
import com.keel.auto.feature.browser.BrowserTabSummary
import com.keel.auto.feature.browser.BrowserUiState
import com.keel.auto.feature.browser.OffscreenBrowserController
import com.keel.auto.feature.mediaplayer.MediaPlayerController
import com.keel.auto.feature.mediaplayer.MediaPlayerStatus
import com.keel.auto.feature.mediaplayer.MediaPlayerUiState
import com.keel.auto.feature.mediaplayer.MediaSourceItem
import com.keel.auto.feature.mediaplayer.MediaTrackOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Adapts [OffscreenBrowserController] to the decoupled `:core:car-bridge` [CarBrowserController] contract. */
@Suppress("TooManyFunctions")
class AppCarBrowserController(
    private val browserController: OffscreenBrowserController,
    scope: CoroutineScope,
    private val onBrowserActivated: () -> Unit,
    private val onOpenStreamInMediaPlayer: (url: String, title: String) -> Boolean
) : CarBrowserController {
    constructor(
        browserController: OffscreenBrowserController,
        scope: CoroutineScope,
        onBrowserActivated: () -> Unit
    ) : this(
        browserController = browserController,
        scope = scope,
        onBrowserActivated = onBrowserActivated,
        onOpenStreamInMediaPlayer = { _, _ -> false }
    )
    override val state: StateFlow<CarBrowserState> =
        browserController.uiState
            .map { it.toCarBrowserState() }
            .stateIn(
                scope = scope,
                started = SharingStarted.Eagerly,
                initialValue = browserController.uiState.value.toCarBrowserState()
            )

    override fun goBack() {
        browserController.goBack()
    }

    override fun goForward() {
        browserController.goForward()
    }

    override fun reload() {
        browserController.reload()
    }

    override fun stopLoading() {
        browserController.stopLoading()
    }

    override fun loadUrlOrSearch(queryOrUrl: String): Boolean {
        val loaded = browserController.loadUrlOrSearch(queryOrUrl)
        if (loaded) {
            onBrowserActivated()
        }
        return loaded
    }

    override fun selectBookmark(bookmarkId: String): Boolean {
        val loaded = browserController.selectBookmark(bookmarkId)
        if (loaded) {
            onBrowserActivated()
        }
        return loaded
    }

    override fun openSpeedDial() {
        browserController.openSpeedDial()
        onBrowserActivated()
    }

    override fun createTab(): Boolean = browserController.createTab() != null

    override fun switchTab(tabId: String): Boolean = browserController.switchTab(tabId)

    override fun closeTab(tabId: String): Boolean = browserController.closeTab(tabId)

    override fun addCurrentBookmark(): Boolean = browserController.addCurrentPageAsBookmark()

    override fun removeBookmark(bookmarkId: String): Boolean = browserController.removeBookmark(bookmarkId)

    override fun submitInputText(text: String, submit: Boolean) {
        browserController.submitInputText(text, submit)
    }

    override fun dismissInputRequest() {
        browserController.dismissInputRequest()
    }

    override fun toggleDesktopMode() {
        browserController.toggleDesktopMode()
    }

    override fun toggleAdBlock() {
        browserController.toggleAdBlock()
    }

    override fun toggleCookieBannerBlock() {
        browserController.toggleCookieBannerBlock()
    }

    override fun toggleBackgroundAudio() {
        browserController.toggleBackgroundAudio()
    }

    override fun toggleEcoMode() {
        browserController.toggleEcoMode()
    }

    override fun enterVideoFullscreen() {
        browserController.enterVideoFullscreen()
    }

    override fun togglePrivateMode() {
        browserController.togglePrivateMode()
    }

    override fun toggleCurrentHostAllowlist(): Boolean = browserController.toggleHostAdBlockAllowlist()

    override fun saveCurrentSiteOverride(): Boolean = browserController.saveSiteOverrideForCurrentPage()

    override fun adjustTextZoom(deltaPercent: Int) {
        browserController.setTextZoom(browserController.uiState.value.textZoom + deltaPercent)
    }

    override fun clearHistory() {
        browserController.clearHistory()
    }

    override fun setCarDarkMode(enabled: Boolean) {
        browserController.setCarDarkMode(enabled)
    }

    override fun dispatchMediaAction(action: CarBrowserMediaAction) {
        browserController.dispatchMediaCommand(action.toBrowserMediaCommand())
    }

    override fun onAudioFocusChanged(ducked: Boolean, paused: Boolean) {
        browserController.onAudioFocusChanged(ducked = ducked, paused = paused)
    }

    override fun openDetectedStreamInMediaPlayer(): Boolean {
        val stream = browserController.uiState.value.detectedStream ?: return false
        return onOpenStreamInMediaPlayer(stream.url, stream.pageTitle)
    }
}

/** Adapts [MediaPlayerController] to the decoupled `:core:car-bridge` [CarMediaController] contract. */
class AppCarMediaController(
    private val mediaController: MediaPlayerController,
    scope: CoroutineScope,
    private val onSetPreferSoftwareVideoDecoder: (Boolean) -> Unit = mediaController::setPreferSoftwareVideoDecoder,
    private val onMediaActivated: () -> Unit
) : CarMediaController {
    override val state: StateFlow<CarMediaState> =
        mediaController.uiState
            .map { uiState -> uiState.toCarMediaState() }
            .stateIn(
                scope = scope,
                started = SharingStarted.Eagerly,
                initialValue = mediaController.uiState.value.toCarMediaState()
            )

    override fun togglePlayPause() {
        mediaController.togglePlayPause()
    }

    override fun next() {
        mediaController.next()
    }

    override fun previous() {
        mediaController.previous()
    }

    override fun seekBy(deltaMs: Long) {
        mediaController.seekBy(deltaMs)
    }

    override fun selectItem(itemId: String): Boolean {
        if (!mediaController.hasPlayableItem(itemId)) {
            return false
        }
        onMediaActivated()
        return mediaController.selectItem(itemId)
    }

    override fun stop() {
        mediaController.stop()
    }

    override fun setPlaybackSpeed(speed: Float) {
        mediaController.setPlaybackSpeed(speed)
    }

    override fun selectAudioTrack(trackId: String) {
        mediaController.selectAudioTrack(trackId)
    }

    override fun selectSubtitleTrack(trackId: String?) {
        mediaController.selectSubtitleTrack(trackId)
    }

    override fun refreshPlaylists() {
        mediaController.refreshM3uSubscriptions()
    }

    override fun refreshPlaylists(onComplete: (Int, String?) -> Unit) {
        mediaController.refreshM3uSubscriptions(onComplete)
    }

    override fun setPreferSoftwareVideoDecoder(enabled: Boolean) {
        onSetPreferSoftwareVideoDecoder(enabled)
    }

    private fun MediaPlayerUiState.toCarMediaState(): CarMediaState {
        val items = mediaController.availableCatalogItems().ifEmpty { queue }
        val activePlaylists = playlists.filter { it.enabled && it.itemCount > 0 }
        val playlistNameById = activePlaylists.associate { it.id to it.name }
        val showOriginName = activePlaylists.size > 1
        val countByPlaylist = items.groupingBy { it.playlistId }.eachCount()
        val carPlaylists =
            activePlaylists.mapNotNull { pl ->
                val visibleCount = countByPlaylist[pl.id] ?: 0
                if (visibleCount > 0) {
                    CarMediaPlaylist(pl.id, pl.name, visibleCount, pl.isRefreshing)
                } else {
                    null
                }
            }
        return CarMediaState(
            status = status.toCarMediaStatus(),
            currentItem = currentItem?.toCarMediaEntry(playlistNameById, showOriginName),
            items = items.map { it.toCarMediaEntry(playlistNameById, showOriginName) },
            positionMs = positionMs,
            durationMs = durationMs,
            errorMessage = errorMessage,
            playbackSpeed = playbackSpeed,
            audioTracks = audioTracks.map(MediaTrackOption::toCarMediaTrack),
            subtitleTracks = subtitleTracks.map(MediaTrackOption::toCarMediaTrack),
            groups = visibleGroups.ifEmpty { mediaController.iptvGroupNames() },
            playlists = carPlaylists,
            isRefreshingPlaylists = isRefreshingPlaylists,
            preferSoftwareVideoDecoder = preferSoftwareVideoDecoder
        )
    }
}

private const val SEEK_STEP_SECONDS = 15

private fun CarBrowserMediaAction.toBrowserMediaCommand(): BrowserMediaCommand = when (this) {
    CarBrowserMediaAction.PLAY -> BrowserMediaCommand.Play
    CarBrowserMediaAction.PAUSE -> BrowserMediaCommand.Pause
    CarBrowserMediaAction.TOGGLE_PLAY_PAUSE -> BrowserMediaCommand.TogglePlayPause
    CarBrowserMediaAction.NEXT -> BrowserMediaCommand.Next
    CarBrowserMediaAction.PREVIOUS -> BrowserMediaCommand.Previous
    CarBrowserMediaAction.SEEK_FORWARD -> BrowserMediaCommand.SeekBySeconds(SEEK_STEP_SECONDS)
    CarBrowserMediaAction.SEEK_BACK -> BrowserMediaCommand.SeekBySeconds(-SEEK_STEP_SECONDS)
}

private fun BrowserUiState.toCarBrowserState(): CarBrowserState {
    val host = currentHost
    val isAllowlisted = host != null && BrowserSiteSettingsResolver.isHostAllowlisted(host, adBlockAllowlist)
    val hasOverride = host != null && host in siteOverrides
    return CarBrowserState(
        currentUrl = currentUrl,
        pageTitle = pageTitle,
        isLoading = isLoading,
        canGoBack = canGoBack,
        canGoForward = canGoForward,
        isSpeedDialVisible = isSpeedDialVisible,
        errorMessage = errorMessage,
        bookmarks = bookmarks.map(BrowserBookmark::toCarBrowserBookmark),
        activeInputRequest = activeInputRequest?.toCarBrowserInputRequest(),
        isDesktopMode = isDesktopMode,
        isAdBlockEnabled = isAdBlockEnabled,
        isCookieBannerBlockEnabled = isCookieBannerBlockEnabled,
        isBackgroundAudioEnabled = isBackgroundAudioEnabled,
        isEcoModeEnabled = isEcoModeEnabled,
        isPrivateMode = isPrivateMode,
        blockedAdCount = blockedAdCount,
        currentHost = host,
        isCurrentHostAllowlisted = isAllowlisted,
        hasCurrentSiteOverride = hasOverride,
        textZoom = textZoom,
        history = history.map(BrowserHistoryEntry::toCarBrowserBookmark),
        tabs = tabs.map(BrowserTabSummary::toCarBrowserTab),
        detectedStreamUrl = detectedStream?.url,
        detectedStreamTitle = detectedStream?.pageTitle.orEmpty(),
        hasActiveWebMedia = webMediaState.hasMedia && webMediaState.isPlaying
    )
}

private fun BrowserTabSummary.toCarBrowserTab(): CarBrowserTab = CarBrowserTab(
    id = id,
    title = title,
    url = url,
    isActive = isActive,
    isSpeedDial = isSpeedDial
)

private fun BrowserInputRequest.toCarBrowserInputRequest(): CarBrowserInputRequest = CarBrowserInputRequest(
    requestId = requestId,
    initialText = initialText,
    hint = hint,
    isPassword = isPassword,
    submitOnDone = submitOnDone
)

private fun BrowserBookmark.toCarBrowserBookmark(): CarBrowserBookmark = CarBrowserBookmark(
    id = id,
    title = title,
    url = url
)

private fun BrowserHistoryEntry.toCarBrowserBookmark(): CarBrowserBookmark = CarBrowserBookmark(
    id = "history:$url",
    title = title.ifBlank { url },
    url = url
)

private fun MediaPlayerStatus.toCarMediaStatus(): CarMediaPlaybackStatus = when (this) {
    MediaPlayerStatus.IDLE -> CarMediaPlaybackStatus.IDLE
    MediaPlayerStatus.BUFFERING -> CarMediaPlaybackStatus.BUFFERING
    MediaPlayerStatus.PLAYING -> CarMediaPlaybackStatus.PLAYING
    MediaPlayerStatus.PAUSED -> CarMediaPlaybackStatus.PAUSED
    MediaPlayerStatus.ERROR -> CarMediaPlaybackStatus.ERROR
}

private fun MediaTrackOption.toCarMediaTrack(): CarMediaTrack = CarMediaTrack(
    id = id,
    label = label,
    language = language,
    selected = selected
)

private fun MediaSourceItem.toCarMediaEntry(
    playlistNameById: Map<String, String> = emptyMap(),
    includePlaylistName: Boolean = false
): CarMediaEntry = CarMediaEntry(
    id = id,
    title = title,
    subtitle = groupTitle.ifBlank { category.name },
    uri = uri,
    category = category.name,
    group = groupTitle,
    playlistId = playlistId,
    playlistName = if (includePlaylistName) playlistId?.let(playlistNameById::get).orEmpty() else ""
)
