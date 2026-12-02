package com.keel.auto.core.carbridge

import android.content.Intent
import android.content.res.Configuration
import android.media.session.PlaybackState
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Android Auto [Session] orchestrating audio focus, platform [KeelMediaSession],
 * configuration updates, and shallow screen routing between [MirrorNavigationScreen]
 * and [PreconditionScreen].
 */
class KeelCarSession(private val dependencies: CarBridgeDependencies = NoOpCarBridgeDependencies.create()) : Session() {
    private var audioFocusManager: CarAudioFocusManager? = null
    private var mediaSession: KeelMediaSession? = null
    private val observerJobs = mutableListOf<Job>()
    private var lastRoutedState: VideoSourceState? = null
    private var isLifecycleObserverRegistered = false
    private var hasRequestedAudioFocus = false

    override fun onCreateScreen(intent: Intent): Screen {
        ensureBridgeStarted()
        dependencies.browserController?.setCarDarkMode(carContext.isDarkMode)
        dependencies.mirrorProController?.setCarDarkMode(carContext.isDarkMode)
        val autoResumed = applyAutoResumeIfConfigured(dependencies)
        val initialState = dependencies.videoSource.state.value
        val effectiveState = if (autoResumed) VideoSourceState.Active else initialState
        lastRoutedState = effectiveState
        syncAudioFocusForState(initialState)
        if (autoResumed) {
            syncAudioFocusForState(VideoSourceState.Active)
        }
        syncMediaSessionForVideoState(dependencies, mediaSession, effectiveState)
        return createScreenForState(effectiveState)
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        super.onCarConfigurationChanged(newConfiguration)
        dependencies.browserController?.setCarDarkMode(carContext.isDarkMode)
        dependencies.mirrorProController?.setCarDarkMode(carContext.isDarkMode)
        val screenManager = carContext.getCarService(ScreenManager::class.java)
        if (screenManager.stackSize > 0) {
            screenManager.top.invalidate()
        }
    }

    private fun ensureBridgeStarted() {
        if (mediaSession == null) {
            val session =
                KeelMediaSession(
                    context = carContext,
                    actions = buildCarMediaSessionActions(dependencies)
                ).also { it.start() }
            mediaSession = session
            audioFocusManager =
                CarAudioFocusManager(carContext) { focusState ->
                    if (!isMediaPlayerManagingAudioFocus(dependencies)) {
                        session.onAudioFocusChanged(focusState)
                    }
                    CarSessionMediaRouter.forwardAudioFocusToBrowser(dependencies, focusState)
                }
        }
        if (observerJobs.isEmpty()) {
            startObservers()
        }
        if (!isLifecycleObserverRegistered) {
            isLifecycleObserverRegistered = true
            lifecycle.addObserver(
                object : DefaultLifecycleObserver {
                    override fun onDestroy(owner: LifecycleOwner) {
                        releaseBridge()
                    }
                }
            )
        }
    }

    private fun startObservers() {
        observerJobs +=
            lifecycleScope.launch {
                dependencies.videoSource.state.collect { state ->
                    routeToState(state)
                }
            }
        dependencies.sourceSwitcher?.activeMode?.let { activeModeFlow ->
            observerJobs +=
                lifecycleScope.launch {
                    activeModeFlow.drop(1).collect {
                        syncAudioFocusForState(dependencies.videoSource.state.value)
                        syncMediaSessionForVideoState(dependencies, mediaSession, dependencies.videoSource.state.value)
                        invalidateRelevantTopScreen()
                    }
                }
        }
        dependencies.browserController?.state?.let { browserStateFlow ->
            observerJobs +=
                lifecycleScope.launch {
                    browserStateFlow
                        .map(CarSessionMediaRouter::toBrowserUiKey)
                        .distinctUntilChanged()
                        .drop(1)
                        .collect { key ->
                            syncBrowserMediaMetadata(carContext, dependencies, mediaSession, key)
                            invalidateRelevantTopScreen(includeMirrorNavigation = false)
                        }
                }
            observerJobs +=
                lifecycleScope.launch {
                    browserStateFlow
                        .map { it.activeInputRequest }
                        .distinctUntilChanged()
                        .collect { request ->
                            if (request != null) {
                                openBrowserInputScreenIfActive(carContext, dependencies, request)
                            } else {
                                closeBrowserInputScreenIfTop(carContext)
                            }
                        }
                }
        }
        dependencies.mirrorProController?.displayState?.let { displayStateFlow ->
            observerJobs +=
                lifecycleScope.launch {
                    displayStateFlow.drop(1).collect {
                        val screenManager = carContext.getCarService(ScreenManager::class.java)
                        val top = if (screenManager.stackSize > 0) screenManager.top else null
                        if (top is CarDisplayOptionsScreen || top is CarMirrorAdvancedScreen) {
                            top.invalidate()
                        }
                    }
                }
        }
        observeMediaController()
    }

    internal fun observeMediaController(
        scope: CoroutineScope = lifecycleScope,
        notifyUi: Boolean = true,
        defaultTitle: String? = null
    ) {
        val controller = dependencies.mediaController ?: return
        val resolvedDefaultTitle = defaultTitle ?: carContext.getString(R.string.car_app_title)
        val initialMedia = controller.state.value
        syncMediaSessionMetadata(initialMedia, resolvedDefaultTitle)
        var lastMediaPlaybackActive = CarSessionMediaRouter.isMediaPlaybackActive(initialMedia.status)
        if (lastMediaPlaybackActive) {
            ensureAudioFocusRequested()
        }
        if (isMediaPlayerManagingAudioFocus(dependencies)) {
            syncMediaSessionPlaybackState(mediaSession, initialMedia.status)
        }
        var lastToastedMediaError: Pair<String?, String>? = null
        observerJobs +=
            scope.launch {
                controller.state
                    .map(::toMediaUiKey)
                    .distinctUntilChanged()
                    .drop(1)
                    .collect {
                        val current = controller.state.value
                        syncMediaSessionMetadata(current, resolvedDefaultTitle)
                        val nextPlaybackActive = CarSessionMediaRouter.isMediaPlaybackActive(current.status)
                        val playbackToggled = nextPlaybackActive != lastMediaPlaybackActive
                        lastMediaPlaybackActive = nextPlaybackActive
                        if (nextPlaybackActive) {
                            ensureAudioFocusRequested()
                        }
                        if (isMediaPlayerManagingAudioFocus(dependencies)) {
                            syncMediaSessionPlaybackState(mediaSession, current.status)
                        }
                        if (notifyUi) {
                            val (nextErrorKey, toastText) = resolveMediaErrorToast(current, lastToastedMediaError)
                            lastToastedMediaError = nextErrorKey
                            if (toastText != null) {
                                CarToast.makeText(carContext, toastText, CarToast.LENGTH_LONG).show()
                            }
                            invalidateRelevantTopScreen(includeMirrorNavigation = playbackToggled)
                        }
                    }
            }
    }

    private fun syncMediaSessionMetadata(
        mediaState: CarMediaState,
        defaultTitle: String = carContext.getString(R.string.car_app_title)
    ) {
        val item = mediaState.currentItem
        val title = item?.title?.takeIf { it.isNotBlank() } ?: defaultTitle
        val subtitle = item?.subtitle.orEmpty()
        val durationMs = if (mediaState.durationMs > 0L) mediaState.durationMs else -1L
        mediaSession?.updateMetadata(title = title, subtitle = subtitle, durationMs = durationMs)
    }

    private fun syncAudioFocusForState(state: VideoSourceState) {
        when (state) {
            VideoSourceState.Active -> ensureAudioFocusRequested()
            VideoSourceState.Idle, VideoSourceState.WaitingPermission -> abandonAudioFocusIfHeld()
            VideoSourceState.Paused -> Unit
        }
    }

    private fun ensureAudioFocusRequested() {
        if (isMediaPlayerManagingAudioFocus(dependencies)) {
            abandonAudioFocusIfHeld()
        } else if (!hasRequestedAudioFocus) {
            val manager = audioFocusManager
            if (manager != null) {
                hasRequestedAudioFocus = true
                manager.requestFocus()
            }
        }
    }

    private fun abandonAudioFocusIfHeld() {
        if (!hasRequestedAudioFocus) return
        hasRequestedAudioFocus = false
        audioFocusManager?.abandonFocus()
    }

    private fun invalidateRelevantTopScreen(includeMirrorNavigation: Boolean = true) {
        val screenManager = carContext.getCarService(ScreenManager::class.java)
        if (screenManager.stackSize == 0) return
        val top = screenManager.top
        when (top) {
            is MirrorNavigationScreen -> if (includeMirrorNavigation) top.invalidate()
            is PreconditionScreen,
            is CarBrowserMenuScreen,
            is CarBrowserTabsScreen,
            is CarMediaCatalogScreen,
            is CarMediaGroupScreen,
            is CarMediaSearchScreen -> top.invalidate()
        }
    }

    private fun routeToState(state: VideoSourceState) {
        syncAudioFocusForState(state)
        syncMediaSessionForVideoState(dependencies, mediaSession, state)
        val screenManager = carContext.getCarService(ScreenManager::class.java)
        if (screenManager.stackSize == 0) return
        val isAlreadySynced = lastRoutedState == state && isTopMatchingState(screenManager.top, state)
        if (isAlreadySynced) return

        lastRoutedState = state
        if (isTopMatchingState(screenManager.top, state)) {
            screenManager.top.invalidate()
        } else {
            if (screenManager.stackSize > 1) {
                screenManager.popToRoot()
            }
            val currentTop = screenManager.top
            if (isTopMatchingState(currentTop, state)) {
                currentTop.invalidate()
            } else {
                screenManager.push(createScreenForState(state))
            }
        }
    }

    private fun isTopMatchingState(topScreen: Screen, state: VideoSourceState): Boolean = when (state) {
        VideoSourceState.Active, VideoSourceState.Paused -> topScreen is MirrorNavigationScreen
        VideoSourceState.Idle, VideoSourceState.WaitingPermission -> topScreen is PreconditionScreen
    }

    private fun createScreenForState(state: VideoSourceState): Screen = when (state) {
        VideoSourceState.Active, VideoSourceState.Paused ->
            MirrorNavigationScreen(carContext, dependencies)
        VideoSourceState.Idle, VideoSourceState.WaitingPermission ->
            PreconditionScreen(carContext, dependencies)
    }

    private fun releaseBridge() {
        observerJobs.forEach { it.cancel() }
        observerJobs.clear()
        abandonAudioFocusIfHeld()
        audioFocusManager = null
        mediaSession?.release()
        mediaSession = null
    }

    @Suppress("LongParameterList")
    internal data class MediaUiKey(
        val status: CarMediaPlaybackStatus,
        val currentItemId: String?,
        val currentTitle: String?,
        val currentSubtitle: String?,
        val durationMs: Long,
        val itemCount: Int,
        val playbackSpeed: Float,
        val selectedAudioTrackId: String?,
        val selectedSubtitleTrackId: String?,
        val groupCount: Int,
        val errorMessage: String?,
        val preferSoftwareVideoDecoder: Boolean = false
    )
}

private fun toMediaUiKey(state: CarMediaState): KeelCarSession.MediaUiKey = KeelCarSession.MediaUiKey(
    status = state.status,
    currentItemId = state.currentItem?.id,
    currentTitle = state.currentItem?.title,
    currentSubtitle = state.currentItem?.subtitle,
    durationMs = state.durationMs,
    itemCount = state.items.size,
    playbackSpeed = state.playbackSpeed,
    selectedAudioTrackId = state.audioTracks.firstOrNull { t -> t.selected }?.id,
    selectedSubtitleTrackId = state.subtitleTracks.firstOrNull { t -> t.selected }?.id,
    groupCount = state.groups.size,
    errorMessage = state.errorMessage,
    preferSoftwareVideoDecoder = state.preferSoftwareVideoDecoder
)

internal fun applyAutoResumeIfConfigured(dependencies: CarBridgeDependencies): Boolean {
    val resumeMode = dependencies.autoResumeMode?.value ?: return false
    val shouldAutoResume =
        resumeMode == CarVideoSourceMode.WEB_BROWSER ||
            resumeMode == CarVideoSourceMode.MEDIA_PLAYER
    if (shouldAutoResume) {
        dependencies.sourceSwitcher?.selectMode(resumeMode)
    }
    return shouldAutoResume
}

internal fun resolveMediaErrorToast(
    state: CarMediaState,
    lastErrorKey: Pair<String?, String>?
): Pair<Pair<String?, String>?, String?> {
    val message = state.errorMessage?.trim().orEmpty()
    val result: Pair<Pair<String?, String>?, String?> =
        if (state.status != CarMediaPlaybackStatus.ERROR || message.isEmpty()) {
            null to null
        } else {
            val key = state.currentItem?.id to message
            if (key == lastErrorKey) {
                lastErrorKey to null
            } else {
                val prefix = state.currentItem?.title?.trim().orEmpty()
                val toastText = if (prefix.isNotEmpty()) "$prefix: $message" else message
                key to toastText
            }
        }
    return result
}

private fun openBrowserInputScreenIfActive(
    carContext: CarContext,
    dependencies: CarBridgeDependencies,
    request: CarBrowserInputRequest
) {
    val activeMode = dependencies.sourceSwitcher?.activeMode?.value ?: CarVideoSourceMode.SCREEN_MIRROR
    if (activeMode != CarVideoSourceMode.WEB_BROWSER) return
    val screenManager = carContext.getCarService(ScreenManager::class.java)
    if (screenManager.stackSize == 0) return
    val top = screenManager.top
    if (top is MirrorNavigationScreen) {
        pushScreenIfShallow(top) { CarWebInputScreen(carContext, dependencies, request) }
    }
}

private fun closeBrowserInputScreenIfTop(carContext: CarContext) {
    val screenManager = carContext.getCarService(ScreenManager::class.java)
    if (screenManager.stackSize > 1 && screenManager.top is CarWebInputScreen) {
        screenManager.pop()
    }
}

private fun buildCarMediaSessionActions(dependencies: CarBridgeDependencies): MediaSessionActions =
    CarSessionMediaRouter.buildMediaSessionActions(dependencies)

private fun syncBrowserMediaMetadata(
    carContext: CarContext,
    dependencies: CarBridgeDependencies,
    mediaSession: KeelMediaSession?,
    key: BrowserSessionUiKey
) {
    if (dependencies.sourceSwitcher?.activeMode?.value == CarVideoSourceMode.WEB_BROWSER) {
        val title = key.pageTitle.ifBlank { carContext.getString(R.string.car_hub_browser_title) }
        mediaSession?.updateMetadata(title = title, subtitle = key.currentUrl)
    }
}

internal fun isMediaPlayerManagingAudioFocus(dependencies: CarBridgeDependencies): Boolean {
    val activeMode = dependencies.sourceSwitcher?.activeMode?.value
    val mediaStatus = dependencies.mediaController?.state?.value?.status
    return activeMode == CarVideoSourceMode.MEDIA_PLAYER ||
        (mediaStatus != null && CarSessionMediaRouter.isMediaPlaybackActive(mediaStatus))
}

internal fun syncMediaSessionForVideoState(
    dependencies: CarBridgeDependencies,
    mediaSession: KeelMediaSession?,
    videoState: VideoSourceState
) {
    if (isMediaPlayerManagingAudioFocus(dependencies)) {
        syncMediaSessionForCurrentMode(dependencies, mediaSession)
    } else {
        mediaSession?.onVideoStateChanged(videoState)
    }
}

internal fun syncMediaSessionForCurrentMode(dependencies: CarBridgeDependencies, mediaSession: KeelMediaSession?) {
    if (isMediaPlayerManagingAudioFocus(dependencies)) {
        val status = dependencies.mediaController?.state?.value?.status ?: CarMediaPlaybackStatus.IDLE
        syncMediaSessionPlaybackState(mediaSession, status)
    }
}

private fun syncMediaSessionPlaybackState(mediaSession: KeelMediaSession?, status: CarMediaPlaybackStatus) {
    val playbackState =
        when (status) {
            CarMediaPlaybackStatus.PLAYING, CarMediaPlaybackStatus.BUFFERING -> PlaybackState.STATE_PLAYING
            CarMediaPlaybackStatus.PAUSED -> PlaybackState.STATE_PAUSED
            CarMediaPlaybackStatus.IDLE, CarMediaPlaybackStatus.ERROR -> PlaybackState.STATE_STOPPED
        }
    mediaSession?.updatePlaybackState(playbackState)
}
