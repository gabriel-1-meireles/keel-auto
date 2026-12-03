package com.keel.auto.core.carbridge

import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Current lifecycle state of a car video source attached to Android Auto's Surface. */
sealed interface VideoSourceState {
    data object Idle : VideoSourceState

    data object WaitingPermission : VideoSourceState

    data object Active : VideoSourceState

    data object Paused : VideoSourceState
}

/** Scaling modes supported on the car display surface without coupling to :core:mirroring. */
enum class CarScaleMode {
    FIT,
    FILL,
    CROP
}

/** Rendering quality presets supported by car video sources without coupling to :core:mirroring. */
enum class CarRenderQuality {
    BALANCED,
    HIGH_SHARPNESS
}

/** Car display framing modes isolating layout from Android Auto hover-bar auto-hide transitions. */
enum class CarViewportMode {
    FULL_SCREEN,
    SAFE_AREA
}

/** Active video source mode selected in Phase 5 multi-source car switching. */
enum class CarVideoSourceMode {
    SCREEN_MIRROR,
    MEDIA_PLAYER,
    WEB_BROWSER
}

/** Abstraction for any video producer rendering onto the Android Auto car surface. */
@Suppress("TooManyFunctions")
interface CarVideoSource {
    val id: String
    val state: StateFlow<VideoSourceState>
    val scaleMode: StateFlow<CarScaleMode>

    fun attachOutputSurface(surface: Surface, width: Int, height: Int)

    fun updateVisibleArea(left: Int, top: Int, right: Int, bottom: Int)

    fun updateStableArea(left: Int, top: Int, right: Int, bottom: Int)

    fun cycleScaleMode(): CarScaleMode

    fun detachOutputSurface()

    fun onTouchClick(x: Float, y: Float)

    fun onTouchScroll(dx: Float, dy: Float)

    fun onTouchFling(velocityX: Float, velocityY: Float) = Unit

    fun onTouchScale(focusX: Float, focusY: Float, scaleFactor: Float) = Unit

    fun supportsRenderQuality(): Boolean = false

    fun currentRenderQuality(): CarRenderQuality = CarRenderQuality.BALANCED

    fun cycleRenderQuality(): CarRenderQuality = CarRenderQuality.BALANCED

    fun currentViewportMode(): CarViewportMode = CarViewportMode.FULL_SCREEN

    fun cycleViewportMode(): CarViewportMode = CarViewportMode.FULL_SCREEN

    fun setMenuWakeHandler(handler: (() -> Unit)?) = Unit

    fun supportsCursorInMode(mode: CarVideoSourceMode): Boolean = mode == CarVideoSourceMode.SCREEN_MIRROR
}

/** Global car input sink contract implemented outside :core:car-bridge. */
interface CarInputSink {
    fun performBack()

    fun performHome()

    fun performRecents()

    fun performNotifications(): Boolean = false

    fun dispatchPinchZoom(zoomIn: Boolean): Boolean = false
}

/** Coordinates mirroring consent and session transitions without coupling to MediaProjection. */
interface MirrorSessionController {
    val state: StateFlow<VideoSourceState>
    val isForceLandscape: StateFlow<Boolean>

    fun requestConsentFromPhone()

    fun stopSession()

    fun toggleForceLandscape(): Boolean
}

/** Optional Phase 5 controller switching between Mirroring, Media Player, and Car Browser. */
interface CarVideoSourceSwitcher {
    val activeMode: StateFlow<CarVideoSourceMode>

    fun selectMode(mode: CarVideoSourceMode)

    fun cycleMode(): CarVideoSourceMode
}

/** Optional Phase 5 virtual cursor / rotary long-press controller. */
interface CarCursorController {
    val cursorModeEnabled: StateFlow<Boolean>

    fun toggleCursorMode(): Boolean

    fun triggerLongPressAtCursor(): Boolean
}

/** Browser bookmark entry exposed to `:core:car-bridge` without depending on `:feature:browser`. */
data class CarBrowserBookmark(val id: String, val title: String, val url: String)

/** Lightweight open browser tab summary exposed to Android Auto screens. */
data class CarBrowserTab(
    val id: String,
    val title: String,
    val url: String,
    val isActive: Boolean,
    val isSpeedDial: Boolean = false
)

/** Steering-wheel / car media commands routed to HTML5 `<video>`/`<audio>` in the browser. */
enum class CarBrowserMediaAction {
    PLAY,
    PAUSE,
    TOGGLE_PLAY_PAUSE,
    NEXT,
    PREVIOUS,
    SEEK_FORWARD,
    SEEK_BACK
}

/** Active web text-input field request shown via an Android Auto keyboard screen. */
data class CarBrowserInputRequest(
    val requestId: Long,
    val initialText: String = "",
    val hint: String = "",
    val isPassword: Boolean = false,
    val submitOnDone: Boolean = true
)

/** Immutable browser snapshot rendered by Android Auto car screens. */
@Suppress("LongParameterList")
data class CarBrowserState(
    val currentUrl: String = "",
    val pageTitle: String = "",
    val isLoading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isSpeedDialVisible: Boolean = false,
    val errorMessage: String? = null,
    val bookmarks: List<CarBrowserBookmark> = emptyList(),
    val activeInputRequest: CarBrowserInputRequest? = null,
    val isDesktopMode: Boolean = false,
    val isAdBlockEnabled: Boolean = true,
    val isCookieBannerBlockEnabled: Boolean = true,
    val isBackgroundAudioEnabled: Boolean = false,
    val isEcoModeEnabled: Boolean = false,
    val isPrivateMode: Boolean = false,
    val blockedAdCount: Int = 0,
    val currentHost: String? = null,
    val isCurrentHostAllowlisted: Boolean = false,
    val hasCurrentSiteOverride: Boolean = false,
    val textZoom: Int = 100,
    val history: List<CarBrowserBookmark> = emptyList(),
    val tabs: List<CarBrowserTab> = emptyList(),
    val detectedStreamUrl: String? = null,
    val detectedStreamTitle: String = "",
    val hasActiveWebMedia: Boolean = false
)

/** Decoupled car-screen browser actions implemented in `:app`. */
@Suppress("TooManyFunctions")
interface CarBrowserController {
    val state: StateFlow<CarBrowserState>

    fun goBack()

    fun goForward(): Unit = Unit

    fun reload()

    fun stopLoading(): Unit = Unit

    fun loadUrlOrSearch(queryOrUrl: String): Boolean

    fun selectBookmark(bookmarkId: String): Boolean

    fun openSpeedDial(): Unit = Unit

    fun createTab(): Boolean = false

    fun switchTab(tabId: String): Boolean = false

    fun closeTab(tabId: String): Boolean = false

    fun addCurrentBookmark(): Boolean = false

    fun removeBookmark(bookmarkId: String): Boolean = false

    fun submitInputText(text: String, submit: Boolean = true): Unit = Unit

    fun dismissInputRequest(): Unit = Unit

    fun toggleDesktopMode(): Unit = Unit

    fun toggleAdBlock(): Unit = Unit

    fun toggleCookieBannerBlock(): Unit = Unit

    fun toggleBackgroundAudio(): Unit = Unit

    fun toggleEcoMode(): Unit = Unit

    fun enterVideoFullscreen(): Unit = Unit

    fun togglePrivateMode(): Unit = Unit

    fun toggleCurrentHostAllowlist(): Boolean = false

    fun saveCurrentSiteOverride(): Boolean = false

    fun adjustTextZoom(deltaPercent: Int): Unit = Unit

    fun clearHistory(): Unit = Unit

    fun setCarDarkMode(enabled: Boolean): Unit = Unit

    fun dispatchMediaAction(action: CarBrowserMediaAction): Unit = Unit

    fun onAudioFocusChanged(ducked: Boolean, paused: Boolean): Unit = Unit

    fun openDetectedStreamInMediaPlayer(): Boolean = false
}

/** Playback status values exposed to `:core:car-bridge` without depending on `:feature:media-player`. */
enum class CarMediaPlaybackStatus {
    IDLE,
    BUFFERING,
    PLAYING,
    PAUSED,
    ERROR
}

/** Selectable audio or subtitle track exposed to Android Auto car screens. */
data class CarMediaTrack(val id: String, val label: String, val language: String = "", val selected: Boolean = false)

/** Active IPTV playlist summary exposed to Android Auto car screens. */
data class CarMediaPlaylist(val id: String, val name: String, val itemCount: Int, val isRefreshing: Boolean = false)

/** Playable media/IPTV catalog item exposed to Android Auto car screens. */
@Suppress("LongParameterList")
data class CarMediaEntry(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val uri: String = "",
    val category: String = "",
    val group: String = "",
    val playlistId: String? = null,
    val playlistName: String = ""
)

/** Immutable media playback snapshot rendered by Android Auto car screens. */
@Suppress("LongParameterList")
data class CarMediaState(
    val status: CarMediaPlaybackStatus = CarMediaPlaybackStatus.IDLE,
    val currentItem: CarMediaEntry? = null,
    val items: List<CarMediaEntry> = emptyList(),
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val errorMessage: String? = null,
    val playbackSpeed: Float = 1.0f,
    val audioTracks: List<CarMediaTrack> = emptyList(),
    val subtitleTracks: List<CarMediaTrack> = emptyList(),
    val groups: List<String> = emptyList(),
    val playlists: List<CarMediaPlaylist> = emptyList(),
    val isRefreshingPlaylists: Boolean = false,
    val preferSoftwareVideoDecoder: Boolean = false
)

/** Decoupled car-screen media transport and catalog controls implemented in `:app`. */
@Suppress("TooManyFunctions")
interface CarMediaController {
    val state: StateFlow<CarMediaState>

    fun togglePlayPause()

    fun next()

    fun previous()

    fun seekBy(deltaMs: Long)

    fun selectItem(itemId: String): Boolean

    fun stop()

    fun setPlaybackSpeed(speed: Float): Unit = Unit

    fun selectAudioTrack(trackId: String): Unit = Unit

    fun selectSubtitleTrack(trackId: String?): Unit = Unit

    fun refreshPlaylists(): Unit = Unit

    fun refreshPlaylists(onComplete: (Int, String?) -> Unit) {
        refreshPlaylists()
        onComplete(0, null)
    }

    fun setPreferSoftwareVideoDecoder(enabled: Boolean): Unit = Unit
}

/** Optional controller for saving per-app orientation and scale profiles from Android Auto. */
interface CarAppProfileController {
    val foregroundPackage: StateFlow<String?>

    fun saveCurrentAppProfile(forceLandscape: Boolean, scaleMode: CarScaleMode): Boolean
}

/** Lightweight installed/favorite app entry exposed to `:core:car-bridge` Quick Apps screen. */
data class CarQuickApp(val packageName: String, val label: String, val isFavorite: Boolean = false)

/** Immutable Mirroring Pro settings snapshot rendered on Android Auto options/advanced screens. */
data class CarMirrorDisplayState(
    val privacyCurtainActive: Boolean = false,
    val nextTapLongPressArmed: Boolean = false,
    val cropSystemBars: Boolean = false,
    val nightFilterEnabled: Boolean = false,
    val ambientPillarboxEnabled: Boolean = false,
    val globalDimmerActive: Boolean = false,
    val autoDndEnabled: Boolean = false,
    val rotationDegrees: Int = 0,
    val fpsCap: Int = 60,
    val overscanPercent: Int = 0,
    val brightnessBoostPercent: Int = 0
)

/** Decoupled Mirroring Pro controls implemented in `:app` (keeps `:core:car-bridge` isolated per INV-CB-01). */
@Suppress("TooManyFunctions")
interface CarMirrorProController {
    val displayState: StateFlow<CarMirrorDisplayState>

    fun togglePrivacyCurtain(): Boolean = false

    fun armNextTapLongPress(): Boolean = false

    fun toggleCropSystemBars(): Boolean = false

    fun toggleNightFilter(): Boolean = false

    fun toggleAmbientPillarbox(): Boolean = false

    fun toggleGlobalDimmer(): Boolean = false

    fun toggleAutoDnd(): Boolean = false

    fun cycleRotation(): Int = 0

    fun cycleFpsCap(): Int = 60

    fun cycleOverscan(): Int = 0

    fun cycleBrightnessBoost(): Int = 0

    fun setCarDarkMode(enabled: Boolean): Unit = Unit

    fun injectText(text: String): Boolean = false

    fun getQuickApps(): List<CarQuickApp> = emptyList()

    fun launchQuickApp(packageName: String): Boolean = false
}

/** Optional session startup preferences exposed to `:core:car-bridge`. */
data class CarSessionPreferences(val autoResumeMode: CarVideoSourceMode? = null)

/** Bundled dependencies provided by :app to KeelCarAppService / KeelCarSession. */
@Suppress("LongParameterList")
data class CarBridgeDependencies(
    val videoSource: CarVideoSource,
    val inputSink: CarInputSink,
    val sessionController: MirrorSessionController,
    val sourceSwitcher: CarVideoSourceSwitcher? = null,
    val cursorController: CarCursorController? = null,
    val browserController: CarBrowserController? = null,
    val mediaController: CarMediaController? = null,
    val accessibilityEnabled: StateFlow<Boolean>? = null,
    val appProfileController: CarAppProfileController? = null,
    val autoResumeMode: StateFlow<CarVideoSourceMode?>? = null,
    val mirrorProController: CarMirrorProController? = null
)

/** Implemented by Application in :app to inject dependencies into KeelCarAppService. */
interface CarBridgeProvider {
    fun provideCarBridgeDependencies(): CarBridgeDependencies
}

/** Lightweight default no-op dependencies used only as fallback in standalone tests. */
object NoOpCarBridgeDependencies {
    fun create(): CarBridgeDependencies {
        val stateFlow = MutableStateFlow<VideoSourceState>(VideoSourceState.Active)
        val scaleFlow = MutableStateFlow(CarScaleMode.FIT)
        val landscapeFlow = MutableStateFlow(false)
        val source =
            object : CarVideoSource {
                override val id: String = "noop"
                override val state: StateFlow<VideoSourceState> = stateFlow.asStateFlow()
                override val scaleMode: StateFlow<CarScaleMode> = scaleFlow.asStateFlow()

                override fun attachOutputSurface(surface: Surface, width: Int, height: Int) = Unit

                override fun updateVisibleArea(left: Int, top: Int, right: Int, bottom: Int) = Unit

                override fun updateStableArea(left: Int, top: Int, right: Int, bottom: Int) = Unit

                override fun cycleScaleMode(): CarScaleMode {
                    val entries = CarScaleMode.entries
                    val next = entries[(scaleFlow.value.ordinal + 1) % entries.size]
                    scaleFlow.value = next
                    return next
                }

                override fun detachOutputSurface() = Unit

                override fun onTouchClick(x: Float, y: Float) = Unit

                override fun onTouchScroll(dx: Float, dy: Float) = Unit
            }
        val inputSink =
            object : CarInputSink {
                override fun performBack() = Unit

                override fun performHome() = Unit

                override fun performRecents() = Unit
            }
        val sessionController =
            object : MirrorSessionController {
                override val state: StateFlow<VideoSourceState> = stateFlow.asStateFlow()
                override val isForceLandscape: StateFlow<Boolean> = landscapeFlow.asStateFlow()

                override fun requestConsentFromPhone() {
                    stateFlow.value = VideoSourceState.Active
                }

                override fun stopSession() {
                    stateFlow.value = VideoSourceState.WaitingPermission
                }

                override fun toggleForceLandscape(): Boolean {
                    val next = !landscapeFlow.value
                    landscapeFlow.value = next
                    return next
                }
            }
        return CarBridgeDependencies(source, inputSink, sessionController)
    }
}
