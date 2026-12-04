package com.keel.auto

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.keel.auto.carbridge.AccessibilityCarInputSink
import com.keel.auto.carbridge.AppCarBrowserController
import com.keel.auto.carbridge.AppCarMediaController
import com.keel.auto.carbridge.AppCarProfileController
import com.keel.auto.carbridge.CompositeCarVideoSource
import com.keel.auto.carbridge.Phase2MirrorSessionController
import com.keel.auto.core.carbridge.CarBridgeDependencies
import com.keel.auto.core.carbridge.CarBridgeProvider
import com.keel.auto.core.carbridge.CarMirrorProController
import com.keel.auto.core.carbridge.CarVideoSourceMode
import com.keel.auto.core.carbridge.VideoSourceState
import com.keel.auto.core.input.InputRuntime
import com.keel.auto.core.input.VirtualCursorController
import com.keel.auto.core.input.VirtualCursorState
import com.keel.auto.core.mirroring.GlMirrorRenderer
import com.keel.auto.core.mirroring.MirrorCaptureMode
import com.keel.auto.core.mirroring.MirrorRenderQuality
import com.keel.auto.core.mirroring.MirrorTelemetry
import com.keel.auto.core.mirroring.MirrorVisualConfig
import com.keel.auto.core.mirroring.MirroringRuntime
import com.keel.auto.core.mirroring.MirroringSessionState
import com.keel.auto.core.mirroring.ScaleMode
import com.keel.auto.core.mirroring.TransformSnapshot
import com.keel.auto.feature.browser.BrowserSearchEngine
import com.keel.auto.feature.browser.BrowserUiState
import com.keel.auto.feature.browser.OffscreenBrowserController
import com.keel.auto.feature.launcher.AppCatalogRepository
import com.keel.auto.feature.launcher.AppDisplayProfile
import com.keel.auto.feature.launcher.AppProfileApplier
import com.keel.auto.feature.launcher.AppProfileStore
import com.keel.auto.feature.launcher.CarLauncherActivity
import com.keel.auto.feature.launcher.OverlayManager
import com.keel.auto.feature.launcher.OverlayManagerProvider
import com.keel.auto.feature.launcher.ProfileScaleMode
import com.keel.auto.feature.mediaplayer.MediaPlayerController
import com.keel.auto.feature.mediaplayer.MediaPlayerControllerProvider
import com.keel.auto.feature.mediaplayer.MediaPlayerRuntime
import com.keel.auto.feature.mediaplayer.MediaPlayerUiState
import com.keel.auto.feature.mediaplayer.MediaSubtitleSource
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

/** Global application entrypoint wiring Phase 2-8 mirroring, car-bridge, launcher, media, and browser. */
@Suppress("TooManyFunctions", "LargeClass")
class KeelAutoApplication :
    Application(),
    CarBridgeProvider,
    OverlayManagerProvider,
    AppProfileApplier,
    MediaPlayerControllerProvider {
    private val appScopeLazy = lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    private val appScope: CoroutineScope by appScopeLazy

    private val rendererLazy =
        lazy {
            GlMirrorRenderer().also { renderer ->
                renderer.setRenderQuality(_renderQuality.value)
                renderer.setScaleMode(_scaleMode.value)
                mirrorProCoordinator.applyInitialToRenderer(renderer)
                MirroringRuntime.registerInputSink(renderer)
                observeRendererPreferences(renderer)
            }
        }
    private val mirrorRenderer: GlMirrorRenderer by rendererLazy

    private val overlayManagerLazy =
        lazy {
            OverlayManager(
                context = this,
                onStopMirroring = { stopMirroring() },
                onOpenLauncher = { openCarLauncher() },
                onToggleCursor = { toggleCursorMode() },
                onToggleDimScreen = { mirrorProCoordinator.toggleGlobalDimmer() }
            )
        }
    private val overlayManager: OverlayManager by overlayManagerLazy

    private val autoDndController: AutoDndController by lazy { AutoDndController(this) }

    private val appCatalogRepository: AppCatalogRepository by lazy {
        AppCatalogRepository(
            context = this,
            profileStore = appProfileStore,
            onAppProfileResolved = { profile -> applyAppProfile(profile.packageName) }
        )
    }

    internal val mirrorProCoordinator: MirrorProRuntimeCoordinator by lazy {
        MirrorProRuntimeCoordinator(
            preferencesStore = appPreferencesStore,
            rendererProvider = { mirrorRenderer },
            isRendererInitialized = { rendererLazy.isInitialized() },
            overlayManagerProvider = { overlayManager },
            autoDndController = autoDndController,
            appCatalogRepositoryProvider = { appCatalogRepository },
            onArmNextTapLongPress = { videoSource.armNextTapLongPress() },
            nextTapLongPressFlowProvider = { videoSource.nextTapLongPressArmed },
            onSelectMirrorMode = { selectSourceMode(CarVideoSourceMode.SCREEN_MIRROR) },
            onViewportModeChanged = {
                if (videoSourceLazy.isInitialized()) {
                    videoSource.onViewportModeChanged()
                }
            },
            onOverlayPermissionRequired = { openOverlayPermissionSettings() },
            onDndPermissionRequired = { openDndPolicySettings() },
            scope = appScope
        )
    }

    private val carMirrorProController: CarMirrorProController by lazy {
        mirrorProCoordinator.createCarController()
    }

    private val mediaPlayerControllerLazy =
        lazy {
            (
                MediaPlayerRuntime.getController()
                    ?: MediaPlayerController(applicationContext).also { controller ->
                        MediaPlayerRuntime.registerController(controller)
                    }
                ).also { controller ->
                controller.setPreferSoftwareVideoDecoder(_preferSoftwareVideoDecoder.value)
            }
        }
    private val mediaPlayerController: MediaPlayerController by mediaPlayerControllerLazy

    private val browserControllerLazy =
        lazy {
            OffscreenBrowserController(applicationContext).also(::observeBrowserController)
        }
    private val browserController: OffscreenBrowserController by browserControllerLazy

    private val virtualCursorController = VirtualCursorController()

    private val appProfileStore: AppProfileStore by lazy {
        AppProfileStore(applicationContext)
    }

    private val appPreferencesStore: AppPreferencesStore by lazy {
        AppPreferencesStore(this)
    }

    private val _renderQuality = MutableStateFlow(MirrorRenderQuality.BALANCED)

    /** Read-only OES shader render quality preset for mirroring diagnostics and controls. */
    val renderQuality: StateFlow<MirrorRenderQuality> = _renderQuality.asStateFlow()

    private val _scaleMode = MutableStateFlow(ScaleMode.FIT)

    /** Read-only mirroring scale mode (`FIT`, `FILL`, `CROP`) synced with [GlMirrorRenderer]. */
    val scaleMode: StateFlow<ScaleMode> = _scaleMode.asStateFlow()

    private val _autoResumeEnabled = MutableStateFlow(false)

    /** Read-only preference controlling automatic resumption of the last car media/browser mode. */
    val autoResumeEnabled: StateFlow<Boolean> = _autoResumeEnabled.asStateFlow()

    private val _dynamicColorEnabled = MutableStateFlow(false)

    /** Read-only preference enabling Android 12+ Material You Dynamic Color on the phone UI. */
    val dynamicColorEnabled: StateFlow<Boolean> = _dynamicColorEnabled.asStateFlow()

    private val _preferSoftwareVideoDecoder = MutableStateFlow(false)

    /** Read-only preference forcing compatibility software video decoding across IPTV channels. */
    val preferSoftwareVideoDecoder: StateFlow<Boolean> = _preferSoftwareVideoDecoder.asStateFlow()

    private var lastActiveSourceMode: CarVideoSourceMode = CarVideoSourceMode.SCREEN_MIRROR

    private val _autoResumeTargetMode = MutableStateFlow<CarVideoSourceMode?>(null)

    /** Resolved target mode (`WEB_BROWSER` or `MEDIA_PLAYER`) passed to [CarBridgeDependencies]. */
    val autoResumeTargetMode: StateFlow<CarVideoSourceMode?> = _autoResumeTargetMode.asStateFlow()

    private val carAppProfileController: AppCarProfileController by lazy {
        AppCarProfileController(
            appProfileStore = appProfileStore,
            foregroundPackage = InputRuntime.foregroundPackage,
            selfPackageName = safeSelfPackageName(),
            applyProfile = ::applyAppProfile,
            extrasProvider = { mirrorProCoordinator.currentProfileExtras() }
        )
    }

    private val sessionController: Phase2MirrorSessionController by lazy {
        Phase2MirrorSessionController(
            context = this,
            renderer = mirrorRenderer,
            scope = appScope,
            forceLandscapeToggler = { enabled ->
                overlayManager.setForceLandscape(enabled) && enabled
            },
            onMirrorStopped = {
                mirrorProCoordinator.onMirrorStopped()
                if (overlayManagerLazy.isInitialized()) {
                    overlayManager.setForceLandscape(false)
                    overlayManager.setFloatingDockEnabled(false)
                    overlayManager.setGlobalDimmerEnabled(false)
                }
            },
            onOverlayPermissionRequired = { openOverlayPermissionSettings() }
        )
    }

    private val videoSourceLazy =
        lazy {
            CompositeCarVideoSource(
                renderer = mirrorRenderer,
                mirrorSessionState = sessionController.state,
                mediaPlayerControllerProvider = { mediaPlayerController },
                browserControllerProvider = { browserController },
                cursorController = virtualCursorController,
                scope = appScope
            ).also { source ->
                observeVideoSource(source)
            }
        }
    private val videoSource: CompositeCarVideoSource by videoSourceLazy

    private val inputSink: AccessibilityCarInputSink by lazy {
        AccessibilityCarInputSink(
            onLaunchCarLauncher = { openCarLauncher() }
        )
    }

    private val carBrowserController: AppCarBrowserController by lazy {
        AppCarBrowserController(
            browserController = browserController,
            scope = appScope,
            onBrowserActivated = { videoSource.selectMode(CarVideoSourceMode.WEB_BROWSER) },
            onOpenStreamInMediaPlayer = { _, _ -> openDetectedBrowserStreamInMediaPlayer() }
        )
    }

    private val carMediaController: AppCarMediaController by lazy {
        AppCarMediaController(
            mediaController = mediaPlayerController,
            scope = appScope,
            onMediaActivated = { videoSource.selectMode(CarVideoSourceMode.MEDIA_PLAYER) },
            onSetPreferSoftwareVideoDecoder = ::setMediaSoftwareDecoderEnabled
        )
    }

    private val carBridgeDependencies: CarBridgeDependencies by lazy {
        CarBridgeDependencies(
            videoSource = videoSource,
            inputSink = inputSink,
            sessionController = sessionController,
            sourceSwitcher = videoSource,
            cursorController = videoSource,
            browserController = carBrowserController,
            mediaController = carMediaController,
            accessibilityEnabled = accessibilityEnabled,
            appProfileController = carAppProfileController,
            autoResumeMode = autoResumeTargetMode,
            mirrorProController = carMirrorProController
        )
    }

    /** Read-only active video source state for Android Auto and phone UI observers. */
    val videoSourceState: StateFlow<VideoSourceState>
        get() = videoSource.state

    /** Read-only active car video source mode (`SCREEN_MIRROR`, `MEDIA_PLAYER`, `WEB_BROWSER`). */
    val activeSourceMode: StateFlow<CarVideoSourceMode>
        get() = videoSource.activeMode

    /** Read-only runtime MediaProjection session state for 4-state phone UI rendering. */
    val mirroringSessionState: StateFlow<MirroringSessionState>
        get() = MirroringRuntime.sessionState

    /** Read-only latest GL transform geometry snapshot for diagnostics UI. */
    val transformSnapshot: StateFlow<TransformSnapshot>
        get() = mirrorRenderer.snapshot

    /** Read-only AccessibilityService connection state for phone onboarding UI. */
    val accessibilityEnabled: StateFlow<Boolean> = InputRuntime.isEnabled

    /** Read-only active state of the 1x1 force-landscape overlay. */
    val forceLandscapeActive: StateFlow<Boolean>
        get() = overlayManager.isForceLandscapeActive

    /** Read-only active state of the floating edge dock overlay. */
    val floatingDockActive: StateFlow<Boolean>
        get() = overlayManager.isFloatingDockActive

    /** Read-only ExoPlayer / IPTV playback state for phone and car UI. */
    val mediaPlayerState: StateFlow<MediaPlayerUiState>
        get() = mediaPlayerController.uiState

    /** Read-only offscreen WebView browser state for phone and car UI. */
    val browserState: StateFlow<BrowserUiState>
        get() = browserController.uiState

    /** Read-only virtual cursor normalized state for rotary/long-press control. */
    val cursorState: StateFlow<VirtualCursorState>
        get() = virtualCursorController.state

    /** Read-only live FPS, dropped frame, and resolution telemetry from [GlMirrorRenderer]. */
    val mirrorTelemetry: StateFlow<MirrorTelemetry>
        get() = mirrorRenderer.telemetry

    /** Read-only live Mirroring Pro visual configuration from [GlMirrorRenderer]. */
    val mirrorVisualConfig: StateFlow<MirrorVisualConfig>
        get() = mirrorRenderer.visualConfig

    /** Read-only one-shot long-press armed state for the next mirror tap. */
    val nextTapLongPressArmed: StateFlow<Boolean>
        get() = videoSource.nextTapLongPressArmed

    /** Read-only active state of the global 1x1 phone dimmer + keep-screen-on overlay. */
    val globalDimmerActive: StateFlow<Boolean>
        get() = overlayManager.isGlobalDimmerActive

    /** Read-only preference for automatic Do Not Disturb while mirroring. */
    val autoDndEnabled: StateFlow<Boolean>
        get() = mirrorProCoordinator.autoDndEnabled

    /** Read-only Android 14+ capture mode preference (`FULL_SCREEN` vs `SINGLE_APP`). */
    val captureMode: StateFlow<MirrorCaptureMode>
        get() = mirrorProCoordinator.captureMode

    override fun onCreate() {
        super.onCreate()
        hydratePreferences()
    }

    /** Switches the OES fragment shader quality preset on [GlMirrorRenderer] and persists it. */
    fun setRenderQuality(quality: MirrorRenderQuality) {
        _renderQuality.value = quality
        appPreferencesStore.saveRenderQuality(quality)
        if (rendererLazy.isInitialized()) {
            mirrorRenderer.setRenderQuality(quality)
        }
        MirroringRuntime.requestCaptureSizeRefresh()
    }

    /** Updates whether Android Auto should auto-resume the last media or browser mode on connect. */
    fun setAutoResumeEnabled(enabled: Boolean) {
        appPreferencesStore.saveAutoResumeLastMode(enabled)
        _autoResumeEnabled.value = enabled
        _autoResumeTargetMode.value =
            AppPreferencesStore.resolveAutoResumeTarget(enabled, lastActiveSourceMode)
    }

    /** Updates whether the phone UI uses Android 12+ Material You Dynamic Color. */
    fun setDynamicColorEnabled(enabled: Boolean) {
        appPreferencesStore.saveDynamicColorEnabled(enabled)
        _dynamicColorEnabled.value = enabled
    }

    /** Cycles ExoPlayer playback speed (`1.0x`, `1.25x`, `1.5x`, `2.0x`). */
    fun cycleMediaPlaybackSpeed(): Float = mediaPlayerController.cyclePlaybackSpeed()

    /** Enables or disables compatibility software video decoding and persists the preference. */
    fun setMediaSoftwareDecoderEnabled(enabled: Boolean) {
        _preferSoftwareVideoDecoder.value = enabled
        appPreferencesStore.savePreferSoftwareVideoDecoder(enabled)
        if (mediaPlayerControllerLazy.isInitialized()) {
            mediaPlayerController.setPreferSoftwareVideoDecoder(enabled)
        }
    }

    /** Selects ExoPlayer audio track matching [trackId]. */
    fun selectMediaAudioTrack(trackId: String): Boolean = mediaPlayerController.selectAudioTrack(trackId)

    /** Selects ExoPlayer subtitle track matching [trackId], or disables subtitles when `null`. */
    fun selectMediaSubtitleTrack(trackId: String?): Boolean = mediaPlayerController.selectSubtitleTrack(trackId)

    /** Refreshes persisted M3U playlist subscriptions off the main thread. */
    fun refreshMediaSubscriptions(onComplete: (Int, String?) -> Unit = { _, _ -> }) {
        mediaPlayerController.refreshM3uSubscriptions(onComplete)
    }

    /** Toggles desktop vs mobile user-agent in the offscreen browser. */
    fun toggleBrowserDesktopMode() {
        browserController.toggleDesktopMode()
    }

    /** Toggles lightweight ad/tracker blocking in the offscreen browser. */
    fun toggleBrowserAdBlock() {
        browserController.toggleAdBlock()
    }

    /** Toggles opt-in Browser Eco Mode (`720p` viewport + `30 fps` GL pacing). */
    fun toggleBrowserEcoMode(): Boolean = browserController.toggleEcoMode()

    /** Requests native fullscreen on the active HTML5 `<video>` element in the offscreen browser. */
    fun enterBrowserVideoFullscreen() {
        browserController.enterVideoFullscreen()
    }

    /** Updates the active search engine for non-URL browser address-bar queries. */
    fun setBrowserSearchEngine(engine: BrowserSearchEngine) {
        browserController.setSearchEngine(engine)
    }

    /** Clears persisted recent browsing history. */
    fun clearBrowserHistory() {
        browserController.clearHistory()
    }

    /** Validates and imports an M3U/M3U8 playlist from an HTTP(S) [url]. */
    fun importM3uFromUrl(url: String, onComplete: (Int, String?) -> Unit = { _, _ -> }) {
        mediaPlayerController.importM3uFromUrl(url, onComplete)
    }

    /** Reads and imports an M3U/M3U8 playlist from a SAF document [uri]. */
    fun importM3uFromContentUri(uri: Uri, onComplete: (Int) -> Unit = {}) {
        mediaPlayerController.importM3uFromContentUri(uri, onComplete)
    }

    /** Adds a local SAF media [uri] to the catalog, activates `MEDIA_PLAYER` first, and starts playback. */
    fun addLocalMediaUri(uri: Uri, title: String = ""): Boolean {
        if (mediaPlayerController.isValidPlayableUri(uri.toString())) {
            videoSource.selectMode(CarVideoSourceMode.MEDIA_PLAYER)
        }
        return mediaPlayerController.addLocalMediaUri(uri, title)
    }

    /** Toggles favorite status for catalog item [itemId]. */
    fun toggleMediaFavorite(itemId: String): Boolean = mediaPlayerController.toggleFavorite(itemId)

    /** Removes catalog item [itemId] from persistence and active catalog state. */
    fun removeMediaItem(itemId: String): Boolean = mediaPlayerController.removeCatalogItem(itemId)

    /** Switches the car surface to `MEDIA_PLAYER` before starting playback for catalog item [itemId]. */
    fun selectMediaItem(itemId: String): Boolean {
        if (!mediaPlayerController.hasPlayableItem(itemId)) {
            return false
        }
        videoSource.selectMode(CarVideoSourceMode.MEDIA_PLAYER)
        return mediaPlayerController.selectItem(itemId)
    }

    /** Saves the current offscreen browser page as a persisted bookmark. */
    fun addCurrentBrowserBookmark(): Boolean = browserController.addCurrentPageAsBookmark()

    /** Removes persisted browser bookmark [bookmarkId]. */
    fun removeBrowserBookmark(bookmarkId: String): Boolean = browserController.removeBookmark(bookmarkId)

    /** Updates offscreen browser text zoom percentage (`75..175`). */
    fun setBrowserTextZoom(percent: Int) {
        browserController.setTextZoom(percent)
    }

    /** Requests MediaProjection consent from the phone or via fallback notification. */
    fun startMirroring() {
        sessionController.requestConsentFromPhone()
    }

    /** Stops the active MediaProjection session and detaches the car EGL surface. */
    fun stopMirroring() {
        sessionController.stopSession()
    }

    /** Switches the active car video producer mode (`SCREEN_MIRROR`, `MEDIA_PLAYER`, `WEB_BROWSER`). */
    fun selectSourceMode(mode: CarVideoSourceMode) {
        videoSource.selectMode(mode)
    }

    /** Switches the car surface to `MEDIA_PLAYER` when [uri] is valid and starts playback on Media3. */
    @Suppress("LongParameterList")
    fun playMediaUri(
        uri: String,
        title: String = "",
        userAgent: String = "",
        referer: String = "",
        origin: String = "",
        cookie: String = "",
        mimeType: String = "",
        externalSubtitles: List<MediaSubtitleSource> = emptyList()
    ): Boolean {
        if (mediaPlayerController.isValidPlayableUri(uri)) {
            videoSource.selectMode(CarVideoSourceMode.MEDIA_PLAYER)
        }
        return mediaPlayerController.playUri(
            uri = uri,
            title = title,
            userAgent = userAgent,
            referer = referer,
            origin = origin,
            cookie = cookie,
            mimeType = mimeType,
            externalSubtitles = externalSubtitles
        )
    }

    /** Loads [url] or search phrase in the offscreen WebView and switches to `WEB_BROWSER` when valid. */
    fun loadBrowserUrl(url: String): Boolean {
        val loaded = browserController.loadUrlOrSearch(url)
        if (loaded) {
            videoSource.selectMode(CarVideoSourceMode.WEB_BROWSER)
        }
        return loaded
    }

    /** Transfers the currently detected browser video stream (and any discovered subtitles) into `:feature:media-player`. */
    fun openDetectedBrowserStreamInMediaPlayer(): Boolean {
        val stream = browserController.uiState.value.detectedStream ?: return false
        browserController.pauseForStreamHandoff()
        val subtitles =
            stream.subtitles.map { sub ->
                MediaSubtitleSource(
                    uri = sub.url,
                    mimeType = sub.mimeType,
                    language = sub.language,
                    label = sub.label,
                    isDefault = sub.isDefault
                )
            }
        return playMediaUri(
            uri = stream.url,
            title = stream.pageTitle,
            userAgent = stream.userAgent,
            referer = stream.referer,
            origin = stream.origin,
            cookie = stream.cookie,
            mimeType = stream.mimeHint,
            externalSubtitles = subtitles
        )
    }

    /** Exposes the shared [OffscreenBrowserController] to phone browser UI actions in `:app`. */
    fun provideBrowserController(): OffscreenBrowserController = browserController

    /** Toggles virtual cursor mode for rotary/DPAD interaction during screen mirroring. */
    fun toggleCursorMode(): Boolean = videoSource.toggleCursorMode()

    /** Dispatches an accessibility long-press at the current virtual cursor coordinates. */
    fun triggerCursorLongPress(): Boolean = videoSource.triggerLongPressAtCursor()

    /** Resolves and applies the persisted per-app [AppDisplayProfile] for [packageName]. */
    override fun applyAppProfile(packageName: String): AppDisplayProfile {
        val normalized = packageName.trim()
        val defaultScaleMode =
            if (rendererLazy.isInitialized()) {
                mirrorRenderer.scaleMode.value.toProfileScaleMode()
            } else {
                _scaleMode.value.toProfileScaleMode()
            }
        val stored = if (normalized.isNotEmpty()) appProfileStore.getProfile(normalized) else null
        val extras = mirrorProCoordinator.currentProfileExtras()
        val resolved =
            stored
                ?: AppDisplayProfile(
                    packageName = normalized,
                    forceLandscape = overlayManager.isForceLandscapeActive.value,
                    scaleMode = defaultScaleMode,
                    cropSystemBars = extras.cropSystemBars,
                    fpsCap = extras.fpsCap,
                    dimPhoneScreen = extras.dimPhoneScreen,
                    nightFilter = extras.nightFilter,
                    rotationDegrees = extras.rotationDegrees
                )
        val mirrorScale = resolved.scaleMode.toMirrorScaleMode()
        _scaleMode.value = mirrorScale
        mirrorRenderer.setScaleMode(mirrorScale)
        val canUpdateLandscape = overlayManager.canDrawOverlays() || !resolved.forceLandscape
        if (canUpdateLandscape && resolved.forceLandscape != sessionController.isForceLandscape.value) {
            sessionController.toggleForceLandscape()
        }
        if (stored != null) {
            mirrorProCoordinator.applyExtendedAppProfile(stored)
        }
        return resolved
    }

    /** Persists a per-app [AppDisplayProfile] override into [AppProfileStore]. */
    fun saveAppProfile(profile: AppDisplayProfile) {
        appProfileStore.saveProfile(profile)
    }

    /** Opens the landscape car launcher activity on the phone, returning `true` if started. */
    fun openCarLauncher(): Boolean = runCatching {
        val intent =
            Intent(this, CarLauncherActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
            }
        startActivity(intent)
        true
    }.getOrDefault(false)

    /** Toggles the 1x1 force-landscape overlay, prompting for overlay permission when missing. */
    fun toggleForceLandscape() {
        sessionController.toggleForceLandscape()
    }

    /** Toggles the floating edge dock overlay, prompting for overlay permission when missing. */
    fun toggleFloatingDock() {
        if (!overlayManager.canDrawOverlays()) {
            openOverlayPermissionSettings()
            return
        }
        overlayManager.setFloatingDockEnabled(!overlayManager.isFloatingDockActive.value)
    }

    override fun provideCarBridgeDependencies(): CarBridgeDependencies = carBridgeDependencies

    override fun provideOverlayManager(): OverlayManager = overlayManager

    override fun provideMediaPlayerController(): MediaPlayerController = mediaPlayerController

    override fun onTerminate() {
        if (mediaPlayerControllerLazy.isInitialized()) {
            mediaPlayerController.release()
        }
        if (browserControllerLazy.isInitialized()) {
            browserController.release()
        }
        if (overlayManagerLazy.isInitialized()) {
            overlayManager.release()
        }
        if (rendererLazy.isInitialized()) {
            MirroringRuntime.registerInputSink(null)
            mirrorRenderer.release()
        }
        if (appScopeLazy.isInitialized()) {
            appScope.cancel()
        }
        super.onTerminate()
    }

    private fun hydratePreferences() {
        val prefs = appPreferencesStore.load()
        _renderQuality.value = prefs.renderQuality
        _scaleMode.value = prefs.scaleMode
        lastActiveSourceMode = prefs.lastActiveSourceMode
        _autoResumeEnabled.value = prefs.autoResumeLastMode
        _autoResumeTargetMode.value =
            AppPreferencesStore.resolveAutoResumeTarget(prefs.autoResumeLastMode, prefs.lastActiveSourceMode)
        _dynamicColorEnabled.value = prefs.dynamicColorEnabled
        _preferSoftwareVideoDecoder.value = prefs.preferSoftwareVideoDecoder
        if (mediaPlayerControllerLazy.isInitialized()) {
            mediaPlayerController.setPreferSoftwareVideoDecoder(prefs.preferSoftwareVideoDecoder)
        }
        mirrorProCoordinator.hydrate(prefs)
    }

    private fun observeRendererPreferences(renderer: GlMirrorRenderer) {
        renderer.renderQuality
            .drop(1)
            .onEach { quality ->
                _renderQuality.value = quality
                appPreferencesStore.saveRenderQuality(quality)
            }
            .launchIn(appScope)
        renderer.scaleMode
            .drop(1)
            .onEach { scaleMode ->
                _scaleMode.value = scaleMode
                appPreferencesStore.saveScaleMode(scaleMode)
            }
            .launchIn(appScope)
        renderer.visualConfig
            .map { it.viewportMode }
            .distinctUntilChanged()
            .drop(1)
            .onEach { viewportMode ->
                appPreferencesStore.saveViewportMode(viewportMode)
            }
            .launchIn(appScope)
    }

    private fun observeBrowserController(controller: OffscreenBrowserController) {
        controller.uiState
            .map { it.isEcoModeEnabled }
            .distinctUntilChanged()
            .drop(1)
            .onEach { enabled ->
                if (videoSourceLazy.isInitialized()) {
                    videoSource.onBrowserEcoModeChanged(enabled)
                }
            }
            .launchIn(appScope)
        controller.uiState
            .map { it.detectedStream?.url }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach {
                if (videoSourceLazy.isInitialized() &&
                    videoSource.activeMode.value == CarVideoSourceMode.WEB_BROWSER
                ) {
                    mirrorRenderer.showOsd(getString(R.string.browser_stream_detected_osd))
                }
            }
            .launchIn(appScope)
    }

    private fun observeVideoSource(source: CompositeCarVideoSource) {
        combine(virtualCursorController.state, source.activeMode) { state, mode ->
            state to mode
        }.onEach { (state, mode) ->
            mirrorRenderer.setCursorOverlay(
                enabled = state.enabled && source.supportsCursorInMode(mode),
                normX = state.normX,
                normY = state.normY
            )
        }.launchIn(appScope)
        source.activeMode
            .drop(1)
            .onEach { mode ->
                lastActiveSourceMode = mode
                appPreferencesStore.saveLastActiveSourceMode(mode)
                _autoResumeTargetMode.value =
                    AppPreferencesStore.resolveAutoResumeTarget(_autoResumeEnabled.value, mode)
                if (mode == CarVideoSourceMode.MEDIA_PLAYER) {
                    ensureMediaOverlayObserversStarted(source)
                }
            }
            .launchIn(appScope)
        if (source.activeMode.value == CarVideoSourceMode.MEDIA_PLAYER) {
            ensureMediaOverlayObserversStarted(source)
        }
        val selfPkg = safeSelfPackageName()
        combine(
            InputRuntime.foregroundPackage,
            source.activeMode,
            mirroringSessionState
        ) { foregroundPkg, mode, sessionState ->
            resolveAutoProfilePackage(foregroundPkg, selfPkg, mode, sessionState)
        }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach { pkg -> applyAppProfile(pkg) }
            .launchIn(appScope)
    }

    private val mediaOverlayObserversStarted = AtomicBoolean(false)

    private fun ensureMediaOverlayObserversStarted(source: CompositeCarVideoSource) {
        if (!mediaOverlayObserversStarted.compareAndSet(false, true)) {
            return
        }
        combine(mediaPlayerController.activeSubtitleLines, source.activeMode) { lines, mode ->
            if (mode == CarVideoSourceMode.MEDIA_PLAYER) lines else emptyList()
        }
            .distinctUntilChanged()
            .onEach { lines -> mirrorRenderer.setSubtitleLines(lines) }
            .launchIn(appScope)
        mediaPlayerController.uiState
            .onEach { state ->
                if (source.activeMode.value == CarVideoSourceMode.MEDIA_PLAYER) {
                    mirrorRenderer.updateMediaControlsIfVisible(source.buildMediaControlsOverlayState(state))
                }
            }
            .launchIn(appScope)
    }

    private fun safeSelfPackageName(): String = runCatching { packageName }.getOrNull().orEmpty()

    private fun openOverlayPermissionSettings() {
        val intent =
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        runCatching { startActivity(intent) }
    }

    internal fun openDndPolicySettings() {
        runCatching { startActivity(AutoDndController.createPolicyAccessSettingsIntent()) }
    }
}

private fun ScaleMode.toProfileScaleMode(): ProfileScaleMode = when (this) {
    ScaleMode.FIT -> ProfileScaleMode.FIT
    ScaleMode.FILL -> ProfileScaleMode.FILL
    ScaleMode.CROP -> ProfileScaleMode.CROP
}

private fun ProfileScaleMode.toMirrorScaleMode(): ScaleMode = when (this) {
    ProfileScaleMode.FIT -> ScaleMode.FIT
    ProfileScaleMode.FILL -> ScaleMode.FILL
    ProfileScaleMode.CROP -> ScaleMode.CROP
}

internal fun resolveAutoProfilePackage(
    foregroundPackage: String?,
    selfPackageName: String,
    activeMode: CarVideoSourceMode,
    sessionState: MirroringSessionState
): String? {
    val isMirrorActive =
        activeMode == CarVideoSourceMode.SCREEN_MIRROR && sessionState is MirroringSessionState.Active
    val normalizedPkg = foregroundPackage?.trim()?.takeIf { it.isNotEmpty() && it != selfPackageName }
    return if (isMirrorActive) normalizedPkg else null
}
