package com.keel.auto.feature.browser

import android.content.Context
import android.content.res.Resources
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Handler
import android.os.Looper
import com.keel.auto.core.input.SwipeSegment
import com.keel.auto.core.mirroring.MirrorInputSurfaceSink
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Target offscreen `VirtualDisplay` viewport dimensions and density for the car browser. */
data class BrowserViewport(
    val width: Int,
    val height: Int,
    val densityDpi: Int = OffscreenBrowserController.DEFAULT_DPI
)

/**
 * Coordinates the offscreen `WebView` pool + [CarWebPresentation] + private `VirtualDisplay`
 * (`OWN_CONTENT_ONLY | PRESENTATION`) bound to a [MirrorInputSurfaceSink] without `MediaProjection`
 * or `AccessibilityService`.
 */
@Suppress("TooManyFunctions", "LargeClass")
class OffscreenBrowserController(context: Context) {
    private val appContext: Context = context.applicationContext ?: context
    private val displayManager: DisplayManager? = appContext.getSystemService(DisplayManager::class.java)
    private val bookmarksStore = BrowserBookmarksStore(appContext)
    private val preferencesStore = BrowserPreferencesStore(appContext)

    @Volatile
    private var webViewPool: BrowserWebViewPool? = BrowserWebViewPool()

    @Volatile
    private var tabManager: BrowserTabManager? = BrowserTabManager()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val bookmarkLock = Any()
    private val prefsLock = Any()

    @Volatile
    private var tabLock: Any? = Any()
    private val attachGeneration = AtomicLong(0L)
    private val presentationGeneration = AtomicLong(0L)
    private val released = AtomicBoolean(false)
    private var ioExecutor: ExecutorService? = null

    @Volatile
    private var asyncHydrationPending = false

    private val _uiState = MutableStateFlow(BrowserUiState())
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    @Volatile
    private var bookmarksCoordinator: BrowserBookmarksCoordinator? = null

    @Volatile
    private var prefsCoordinator: BrowserPreferencesCoordinator? = null

    private fun bookmarksCoord(): BrowserBookmarksCoordinator = bookmarksCoordinator ?: synchronized(bookmarkLock) {
        bookmarksCoordinator
            ?: BrowserBookmarksCoordinator(
                bookmarksStore = bookmarksStore,
                uiState = _uiState,
                isHydrationPending = { asyncHydrationPending },
                onBookmarksChanged = ::refreshSpeedDialIfVisible,
                lock = bookmarkLock
            ).also { bookmarksCoordinator = it }
    }

    private fun prefsCoord(): BrowserPreferencesCoordinator = prefsCoordinator ?: synchronized(prefsLock) {
        prefsCoordinator
            ?: BrowserPreferencesCoordinator(
                preferencesStore = preferencesStore,
                uiState = _uiState,
                isHydrationPending = { asyncHydrationPending },
                lock = prefsLock
            ).also { prefsCoordinator = it }
    }

    private fun tabs(): BrowserTabManager = tabManager ?: synchronized(lock) {
        tabManager ?: BrowserTabManager(_uiState.value.currentUrl).also { tabManager = it }
    }

    private fun tabSyncLock(): Any = tabLock ?: synchronized(lock) {
        tabLock ?: Any().also { tabLock = it }
    }

    private fun pool(): BrowserWebViewPool = webViewPool ?: synchronized(lock) {
        webViewPool ?: BrowserWebViewPool().also { webViewPool = it }
    }

    @Volatile
    private var _displayWidth: Int = DEFAULT_WIDTH
    val displayWidth: Int
        get() = _displayWidth

    @Volatile
    private var _displayHeight: Int = DEFAULT_HEIGHT
    val displayHeight: Int
        get() = _displayHeight

    @Volatile
    private var _displayDensityDpi: Int = DEFAULT_DPI
    val displayDensityDpi: Int
        get() = _displayDensityDpi

    private var attachedSink: MirrorInputSurfaceSink? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: CarWebPresentation? = null

    init {
        val executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "keel-browser-io").apply { isDaemon = true }
            }
        ioExecutor = executor
        asyncHydrationPending = true
        try {
            executor.execute { hydrateStores() }
        } catch (_: RejectedExecutionException) {
            asyncHydrationPending = false
        }
    }

    /**
     * Attaches the offscreen browser to [sink], creating a private `VirtualDisplay` with
     * `OWN_CONTENT_ONLY or PRESENTATION` and showing [CarWebPresentation] on the main thread.
     */
    fun attachToSink(
        sink: MirrorInputSurfaceSink,
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
        densityDpi: Int = DEFAULT_DPI
    ): Boolean {
        val validDimensions = width > 0 && height > 0 && densityDpi > 0
        val inputSurface =
            if (!released.get() && validDimensions) {
                if (synchronized(lock) { attachedSink != null }) detachFromSink(destroyWebViews = false)
                sink.prepareInputSurface(width, height)
            } else {
                null
            }
        val viewport = BrowserViewport(width = width, height = height, densityDpi = densityDpi)
        return when {
            inputSurface == null -> false
            rebindExistingVirtualDisplay(sink, inputSurface, viewport) -> true
            else -> attachFreshVirtualDisplay(sink, inputSurface, viewport)
        }
    }

    private fun attachFreshVirtualDisplay(
        sink: MirrorInputSurfaceSink,
        inputSurface: android.view.Surface,
        viewport: BrowserViewport
    ): Boolean {
        val createdDisplay = createPrivateVirtualDisplayOn(displayManager, mainHandler, viewport, inputSurface)
        if (createdDisplay == null) {
            sink.clearInputSurface()
        } else {
            val generation = commitAttachedDisplay(sink, createdDisplay, viewport)
            attachPresentationOnMain(mainHandler, buildAttachParams(createdDisplay, generation))
        }
        return createdDisplay != null
    }

    private fun rebindExistingVirtualDisplay(
        sink: MirrorInputSurfaceSink,
        inputSurface: android.view.Surface,
        viewport: BrowserViewport
    ): Boolean {
        val (display, existingPresentation, sizeChanged) =
            synchronized(lock) {
                val changed =
                    viewport != BrowserViewport(_displayWidth, _displayHeight, _displayDensityDpi)
                Triple(virtualDisplay, presentation, changed)
            }
        val rebound = display != null && tryRebindDisplaySurface(display, inputSurface, viewport, sizeChanged)
        if (display != null && !rebound) {
            synchronized(lock) {
                if (virtualDisplay === display) virtualDisplay = null
                if (presentation === existingPresentation) presentation = null
            }
            discardStaleDisplayAndPresentation(mainHandler, display, existingPresentation)
        } else if (rebound) {
            val generation = commitAttachedDisplay(sink, display!!, viewport)
            resumeOrReattachPresentation(existingPresentation, viewport) {
                if (!released.get() && attachGeneration.get() == generation) {
                    attachPresentationOnMain(mainHandler, buildAttachParams(display, generation))
                }
            }
        }
        return rebound
    }

    private fun commitAttachedDisplay(
        sink: MirrorInputSurfaceSink,
        display: VirtualDisplay,
        viewport: BrowserViewport
    ): Long = attachGeneration.incrementAndGet().also {
        synchronized(lock) {
            attachedSink = sink
            virtualDisplay = display
            _displayWidth = viewport.width
            _displayHeight = viewport.height
            _displayDensityDpi = viewport.densityDpi
        }
    }

    /** Validates [rawUrl] via [BrowserUrlValidator.sanitizeUrl] and loads it in the active tab. */
    fun loadUrl(rawUrl: String): Boolean {
        val sanitized = BrowserUrlValidator.sanitizeUrl(rawUrl)
        if (sanitized == null) {
            _uiState.update { it.copy(errorMessage = resolveInvalidUrlMessage()) }
            return false
        }
        val (activeTabId, summaries) =
            synchronized(tabSyncLock()) {
                val manager = tabs()
                val updated =
                    manager.updateTab {
                        it.copy(
                            url = sanitized,
                            isSpeedDial = false,
                            isLoading = true,
                            loadProgress = 10,
                            errorMessage = null,
                            detectedStream = null,
                            detectedSubtitles = emptyList()
                        )
                    }
                updated.id to manager.summaries()
            }
        prefsCoord().recordDirectLoad(sanitized, activeTabId, summaries)
        applyEffectiveSiteSettingsToPresentation()
        synchronized(lock) { presentation }?.loadUrl(sanitized)
        return true
    }

    /** Opens the local OKLCH Speed Dial home page in the active tab. */
    fun openSpeedDial() {
        val updatedTab =
            synchronized(tabSyncLock()) {
                val manager = tabs()
                manager.updateTab {
                    it.copy(
                        title = BrowserTabManager.SPEED_DIAL_TITLE,
                        isSpeedDial = true,
                        isLoading = false,
                        loadProgress = 100,
                        errorMessage = null,
                        detectedStream = null,
                        detectedSubtitles = emptyList()
                    )
                }.also { applyTabRecordToUiState(_uiState, manager, it) }
            }
        val html = buildSpeedDialHtml(_uiState.value)
        synchronized(lock) { presentation }?.loadSpeedDial(html)
        if (updatedTab.isSpeedDial) {
            _uiState.update { it.copy(isSpeedDialVisible = true) }
        }
    }

    /** Creates and activates a new tab (capped at [BrowserTabManager.MAX_TABS]), returning its ID or `null`. */
    fun createTab(initialUrl: String? = null): String? {
        val created =
            synchronized(tabSyncLock()) {
                val manager = tabs()
                manager.createTab(url = initialUrl, speedDial = initialUrl == null)?.also {
                    applyTabRecordToUiState(_uiState, manager, it)
                }
            } ?: return null
        applyEffectiveSiteSettingsToPresentation()
        val dialHtml = if (created.isSpeedDial) buildSpeedDialHtml(_uiState.value) else null
        synchronized(lock) { presentation }?.activateTab(created.id, created.url, dialHtml)
        return created.id
    }

    /** Switches the active tab to [tabId], restoring its live `WebView` when attached. */
    fun switchTab(tabId: String): Boolean {
        val target =
            synchronized(tabSyncLock()) {
                val manager = tabs()
                manager.switchTab(tabId)?.also { applyTabRecordToUiState(_uiState, manager, it) }
            } ?: return false
        applyEffectiveSiteSettingsToPresentation()
        val dialHtml = if (target.isSpeedDial) buildSpeedDialHtml(_uiState.value) else null
        synchronized(lock) { presentation }?.activateTab(target.id, target.url, dialHtml)
        return true
    }

    /** Closes [tabId] (resetting to Speed Dial if it was the last remaining tab). */
    fun closeTab(tabId: String): Boolean {
        val result =
            synchronized(tabSyncLock()) {
                val manager = tabs()
                manager.closeTab(tabId)?.also { applyTabRecordToUiState(_uiState, manager, it.second) }
            } ?: return false
        val (closedId, nextActive) = result
        val activePresentation = synchronized(lock) { presentation }
        if (closedId != nextActive.id) {
            activePresentation?.destroyTabWebView(closedId)
        }
        applyEffectiveSiteSettingsToPresentation()
        val dialHtml = if (nextActive.isSpeedDial) buildSpeedDialHtml(_uiState.value) else null
        activePresentation?.activateTab(nextActive.id, nextActive.url, dialHtml)
        return true
    }

    /** Navigates back in the offscreen `WebView` history or exits fullscreen video when active. */
    fun goBack() {
        _uiState.update { it.copy(activeInputRequest = null) }
        synchronized(lock) { presentation }?.goBack()
    }

    /** Navigates forward in the offscreen `WebView` history when available. */
    fun goForward() {
        _uiState.update { it.copy(activeInputRequest = null) }
        synchronized(lock) { presentation }?.goForward()
    }

    /** Reloads the currently loaded page in the offscreen `WebView`. */
    fun reload() {
        _uiState.update { it.copy(activeInputRequest = null) }
        if (_uiState.value.isSpeedDialVisible) {
            openSpeedDial()
            return
        }
        synchronized(lock) { presentation }?.reload()
    }

    /** Stops the currently in-flight page load. */
    fun stopLoading() {
        synchronized(lock) { presentation }?.stopLoading()
    }

    /** Resolves [queryOrUrl] using the active search engine or URL validator and loads it when valid. */
    fun loadUrlOrSearch(queryOrUrl: String): Boolean {
        val engine = _uiState.value.searchEngine
        val resolved = BrowserUrlValidator.resolveUrlOrSearch(queryOrUrl, engine)
        return if (resolved != null) loadUrl(resolved) else loadUrl(queryOrUrl)
    }

    /** Loads the bookmark matching [bookmarkId] from [uiState] when present. */
    fun selectBookmark(bookmarkId: String): Boolean {
        val bookmark = _uiState.value.bookmarks.firstOrNull { it.id == bookmarkId } ?: return false
        return loadUrl(bookmark.url)
    }

    /** Saves the currently loaded page (`currentUrl` + `pageTitle`) as a bookmark. */
    fun addCurrentPageAsBookmark(): Boolean {
        val state = _uiState.value
        val title = state.pageTitle.ifBlank { state.currentUrl }
        return !state.isSpeedDialVisible && addBookmark(title = title, url = state.currentUrl)
    }

    /** Validates [url], persists a bookmark with [title], and updates [uiState]. */
    fun addBookmark(title: String, url: String): Boolean = bookmarksCoord().addBookmark(title, url)

    /** Updates an existing bookmark's [title] and [url] when valid. */
    fun updateBookmark(bookmarkId: String, title: String, url: String): Boolean =
        bookmarksCoord().updateBookmark(bookmarkId, title, url)

    /** Reorders bookmark [bookmarkId] by [delta] (`-1` up, `+1` down) and persists the new order. */
    fun moveBookmark(bookmarkId: String, delta: Int): Boolean = bookmarksCoord().moveBookmark(bookmarkId, delta)

    /** Removes the bookmark matching [bookmarkId] from persistence and [uiState]. */
    fun removeBookmark(bookmarkId: String): Boolean = bookmarksCoord().removeBookmark(bookmarkId)

    /** Exports current sanitized bookmarks as a portable JSON array string. */
    fun exportBookmarksJson(): String = bookmarksCoord().exportJson()

    /** Imports sanitized bookmarks from JSON, returning count added or `-1` on invalid JSON. */
    fun importBookmarksJson(rawJson: String): Int = bookmarksCoord().importJson(rawJson)

    /** Clamps [percent] to `75..175`, persists it, updates [uiState], and applies it to the WebView. */
    fun setTextZoom(percent: Int) {
        val clamped = prefsCoord().setTextZoom(percent)
        synchronized(lock) { presentation }?.setTextZoom(clamped)
    }

    /** Switches desktop vs mobile user-agent mode, persists it, and reloads the active page. */
    fun setDesktopMode(enabled: Boolean) {
        prefsCoord().setDesktopMode(enabled)
        syncDensityForDesktopMode(enabled)
        synchronized(lock) { presentation }?.setDesktopMode(enabled)
    }

    /** Toggles desktop vs mobile user-agent mode, persists it, and reloads the active page. */
    fun toggleDesktopMode() {
        val next = prefsCoord().toggleDesktopMode()
        syncDensityForDesktopMode(next)
        synchronized(lock) { presentation }?.setDesktopMode(next)
    }

    private fun syncDensityForDesktopMode(isDesktopMode: Boolean) {
        val width = _displayWidth
        val height = _displayHeight
        val targetDpi = resolveDensityDpi(width, isDesktopMode)
        if (_displayDensityDpi != targetDpi) {
            resizeViewport(width, height, targetDpi)
        }
    }

    /** Enables or disables lightweight ad/tracker blocking and persists the setting. */
    fun setAdBlockEnabled(enabled: Boolean) {
        prefsCoord().setAdBlockEnabled(enabled)
        synchronized(lock) { presentation }?.setAdBlockEnabled(enabled)
    }

    /** Toggles lightweight ad/tracker blocking and persists the setting. */
    fun toggleAdBlock() {
        val next = prefsCoord().toggleAdBlock()
        synchronized(lock) { presentation }?.setAdBlockEnabled(next)
    }

    /** Enables or disables GDPR/cookie-banner CSS hiding and persists the setting. */
    fun setCookieBannerBlockEnabled(enabled: Boolean) {
        prefsCoord().setCookieBannerBlockEnabled(enabled)
        synchronized(lock) { presentation }?.setCookieBannerBlockEnabled(enabled)
    }

    /** Toggles GDPR/cookie-banner CSS hiding and persists the setting. */
    fun toggleCookieBannerBlock() {
        setCookieBannerBlockEnabled(!_uiState.value.isCookieBannerBlockEnabled)
    }

    /** Enables or disables continuing web audio when switching away from `WEB_BROWSER`. */
    fun setBackgroundAudioEnabled(enabled: Boolean) {
        prefsCoord().setBackgroundAudioEnabled(enabled)
    }

    /** Toggles optional background web audio when switching modes. */
    fun toggleBackgroundAudio() {
        setBackgroundAudioEnabled(!_uiState.value.isBackgroundAudioEnabled)
    }

    /** Enables or disables opt-in Browser Eco Mode (`720p` viewport cap + `30 fps` GL pacing). */
    fun setEcoModeEnabled(enabled: Boolean) {
        prefsCoord().setEcoModeEnabled(enabled)
    }

    /** Toggles opt-in Browser Eco Mode (`720p` viewport cap + `30 fps` GL pacing) and returns the new state. */
    fun toggleEcoMode(): Boolean = prefsCoord().toggleEcoMode()

    /** Enables or disables private mode (suppressing history and `lastUrl` persistence while active). */
    fun setPrivateMode(enabled: Boolean) {
        _uiState.update { it.copy(isPrivateMode = enabled) }
    }

    /** Toggles private browsing mode for the current session. */
    fun togglePrivateMode() {
        _uiState.update { it.copy(isPrivateMode = !it.isPrivateMode) }
    }

    /** Synchronizes Android Auto car day/night mode to algorithmic darkening, error chrome, and Speed Dial. */
    fun setCarDarkMode(enabled: Boolean) {
        val changed = _uiState.value.isCarDarkMode != enabled
        _uiState.update { it.copy(isCarDarkMode = enabled) }
        synchronized(lock) { presentation }?.setCarDarkMode(enabled)
        if (changed) {
            refreshSpeedDialIfVisible()
        }
    }

    /** Toggles [host] (defaults to current host) in the per-site AdBlock/Cookie-Banner allowlist. */
    fun toggleHostAdBlockAllowlist(host: String? = _uiState.value.currentHost): Boolean {
        val normalized = BrowserSiteSettingsResolver.normalizeHost(host) ?: return false
        val updated = prefsCoord().toggleHostAllowlist(normalized)
        synchronized(lock) { presentation }?.setAdBlockAllowlist(updated)
        applyEffectiveSiteSettingsToPresentation()
        return normalized in updated
    }

    /** Saves current effective desktop/zoom/adblock settings as a per-site override for [host]. */
    fun saveSiteOverrideForCurrentPage(host: String? = _uiState.value.currentHost): Boolean {
        val normalized = BrowserSiteSettingsResolver.normalizeHost(host) ?: return false
        val snapshot = _uiState.value
        prefsCoord().saveSiteOverride(
            BrowserSiteOverride(
                host = normalized,
                desktopMode = snapshot.isDesktopMode,
                textZoom = snapshot.textZoom,
                adBlockEnabled = snapshot.isAdBlockEnabled
            )
        )
        return true
    }

    /** Removes a persisted per-site override for [host] and re-applies global defaults. */
    fun removeSiteOverride(host: String): Boolean {
        val normalized = BrowserSiteSettingsResolver.normalizeHost(host) ?: return false
        val removed = prefsCoord().removeSiteOverride(normalized)
        if (removed) {
            applyEffectiveSiteSettingsToPresentation()
        }
        return removed
    }

    /** Sets and persists the active [BrowserSearchEngine] used by [loadUrlOrSearch]. */
    fun setSearchEngine(engine: BrowserSearchEngine) {
        prefsCoord().setSearchEngine(engine)
        refreshSpeedDialIfVisible()
    }

    /** Clears recent browsing history from both [uiState] and persisted storage. */
    fun clearHistory() {
        prefsCoord().clearHistory()
        refreshSpeedDialIfVisible()
    }

    /** Clears granular browsing data (`CACHE`, `COOKIES`, `SITE_STORAGE`, `HISTORY`, or `ALL`). */
    fun clearBrowsingData(target: BrowserClearTarget) {
        when (target) {
            BrowserClearTarget.CACHE -> synchronized(lock) { presentation }?.clearWebCache()
            BrowserClearTarget.COOKIES -> BrowserDataCleaner.clearCookies()
            BrowserClearTarget.SITE_STORAGE -> BrowserDataCleaner.clearSiteStorage()
            BrowserClearTarget.HISTORY -> clearHistory()
            BrowserClearTarget.ALL -> {
                synchronized(lock) { presentation }?.clearWebCache()
                BrowserDataCleaner.clearCookies()
                BrowserDataCleaner.clearSiteStorage()
                clearHistory()
            }
        }
    }

    /** Dispatches an HTML5 media transport command (e.g. steering-wheel Play/Pause/Next/Prev/Seek). */
    fun dispatchMediaCommand(command: BrowserMediaCommand) {
        synchronized(lock) { presentation }?.dispatchMediaCommand(command)
    }

    /** Requests native fullscreen on the active HTML5 `<video>` element to eliminate surrounding DOM compositing. */
    fun enterVideoFullscreen() {
        dispatchMediaCommand(BrowserMediaCommand.EnterFullscreen)
    }

    /** Force-pauses active web video/audio and WebView timers prior to Media Player handoff. */
    fun pauseForStreamHandoff() {
        synchronized(lock) { presentation }?.pauseActiveMediaForHandoff()
    }

    /** Adjusts active HTML5 web media in response to Android Auto audio focus ducking/loss/gain. */
    fun onAudioFocusChanged(ducked: Boolean, paused: Boolean) {
        val activePresentation = synchronized(lock) { presentation } ?: return
        when {
            paused -> activePresentation.dispatchMediaCommand(BrowserMediaCommand.Pause)
            ducked -> activePresentation.dispatchMediaCommand(BrowserMediaCommand.SetVolume(DUCK_VOLUME))
            else -> activePresentation.dispatchMediaCommand(BrowserMediaCommand.SetVolume(FULL_VOLUME))
        }
    }

    /** Dispatches a single tap directly to the offscreen [CarWebPresentation]. */
    fun onTouchTap(phoneX: Float, phoneY: Float) {
        synchronized(lock) { presentation }?.dispatchTap(phoneX, phoneY)
    }

    /** Dispatches a swipe segment directly to the offscreen [CarWebPresentation]. */
    fun onTouchScroll(segment: SwipeSegment) {
        synchronized(lock) { presentation }?.dispatchSwipe(segment)
    }

    /** Dispatches a continuous scroll delta directly to the offscreen [CarWebPresentation]. */
    fun onTouchScrollDelta(anchorX: Float, anchorY: Float, deltaX: Float, deltaY: Float) {
        synchronized(lock) { presentation }?.dispatchScrollDelta(anchorX, anchorY, deltaX, deltaY)
    }

    /** Dispatches an inertial fling gesture directly to the offscreen [CarWebPresentation]. */
    fun onTouchFling(startX: Float, startY: Float, velocityX: Float, velocityY: Float) {
        synchronized(lock) { presentation }?.dispatchFling(startX, startY, velocityX, velocityY)
    }

    /** Dispatches a pinch-to-zoom scale factor directly to the offscreen [CarWebPresentation]. */
    fun onTouchScale(scaleFactor: Float) {
        synchronized(lock) { presentation }?.dispatchScale(scaleFactor)
    }

    /** Writes [text] into the currently focused web input field and optionally submits it. */
    fun submitInputText(text: String, submit: Boolean = true) {
        _uiState.update { it.copy(activeInputRequest = null) }
        synchronized(lock) { presentation }?.applyInputText(text, submit)
    }

    /** Clears any pending web text-input request without mutating the page. */
    fun dismissInputRequest() {
        _uiState.update { it.copy(activeInputRequest = null) }
    }

    /**
     * Resizes the active `VirtualDisplay` and updates the attached [MirrorInputSurfaceSink]
     * source size without dismissing or recreating [CarWebPresentation] or its `WebView`.
     */
    fun resizeViewport(width: Int, height: Int, densityDpi: Int = DEFAULT_DPI): Boolean {
        val validDimensions = width > 0 && height > 0 && densityDpi > 0
        var targetDisplay: VirtualDisplay? = null
        var targetSink: MirrorInputSurfaceSink? = null
        var targetPresentation: CarWebPresentation? = null
        if (!released.get() && validDimensions) {
            synchronized(lock) {
                val display = virtualDisplay
                val changed = _displayWidth != width || _displayHeight != height || _displayDensityDpi != densityDpi
                if (!released.get() && display != null && changed) {
                    _displayWidth = width
                    _displayHeight = height
                    _displayDensityDpi = densityDpi
                    targetDisplay = display
                    targetSink = attachedSink
                    targetPresentation = presentation
                }
            }
        }
        val displayToResize = targetDisplay ?: return false
        targetSink?.updateSourceSize(width, height)
        displayToResize.resize(width, height, densityDpi)
        targetPresentation?.onViewportResized(width, height)
        return true
    }

    /**
     * Suspends the `VirtualDisplay` output surface and pauses WebView timers when the car display
     * surface detaches (e.g. user switches to Maps or opens `CarWebInputScreen` on Android Auto),
     * keeping live tabs and any pending web input request warm for resume.
     */
    fun suspendOutputSurface() {
        detachFromSink(destroyWebViews = false, clearInputRequest = false)
    }

    /**
     * Suspends the `VirtualDisplay` surface on mode switches while preserving live `WebView` +
     * `Presentation` state, or permanently tears them down when [destroyWebViews] is `true`.
     */
    fun detachFromSink(
        sink: MirrorInputSurfaceSink? = null,
        destroyWebViews: Boolean = false,
        clearInputRequest: Boolean = true
    ) {
        attachGeneration.incrementAndGet()
        if (clearInputRequest) {
            _uiState.update { it.copy(activeInputRequest = null) }
        }
        val (targetPresentation, targetDisplay, sinkToClear) =
            synchronized(lock) {
                val triple = Triple(presentation, virtualDisplay, sink ?: attachedSink)
                attachedSink = null
                if (destroyWebViews) {
                    presentation = null
                    virtualDisplay = null
                }
                triple
            }
        if (!destroyWebViews) {
            targetPresentation?.pauseForBackground(keepBackgroundAudio = _uiState.value.isBackgroundAudioEnabled)
            runCatching { targetDisplay?.setSurface(null) }
        } else {
            dispatchOnMain(mainHandler) { targetPresentation?.dismiss() ?: pool().destroyAll() }
            targetDisplay?.release()
        }
        sinkToClear?.clearInputSurface()
    }

    /** Permanently detaches and destroys all offscreen browser resources and pooled WebViews. */
    fun release() {
        if (released.compareAndSet(false, true)) {
            ioExecutor?.shutdownNow()
            ioExecutor = null
            detachFromSink(destroyWebViews = true)
        }
    }

    private fun buildAttachParams(createdDisplay: VirtualDisplay, generation: Long): PresentationAttachParams {
        val presGen = presentationGeneration.incrementAndGet()
        return PresentationAttachParams(
            context = appContext,
            display = createdDisplay.display,
            generation = generation,
            attachGeneration = attachGeneration,
            released = released,
            lock = lock,
            webViewPool = pool(),
            uiState = _uiState,
            getPresentation = { presentation },
            setPresentation = { presentation = it },
            callbacks = buildPresentationCallbacks(presGen),
            buildSpeedDialHtml = ::buildSpeedDialHtml
        )
    }

    private fun buildPresentationCallbacks(presGen: Long): CarWebPresentationCallbacks = CarWebPresentationCallbacks(
        onStateUpdate = ::handleWebStateUpdate,
        onInputRequested = { request ->
            if (!released.get() && presentationGeneration.get() == presGen) {
                _uiState.update { it.copy(activeInputRequest = request) }
            }
        },
        onAdBlocked = {
            if (!released.get() && presentationGeneration.get() == presGen) {
                _uiState.update { it.copy(blockedAdCount = it.blockedAdCount + 1) }
            }
        },
        onStreamDetected = { tabId, stream ->
            if (!released.get() && presentationGeneration.get() == presGen) {
                applyDetectedStreamUpdate(tabSyncLock(), ::tabs, _uiState, tabId, stream)
            }
        },
        onSubtitleDetected = { tabId, subtitle ->
            if (!released.get() && presentationGeneration.get() == presGen) {
                applyDetectedSubtitleUpdate(tabSyncLock(), ::tabs, _uiState, tabId, subtitle)
            }
        },
        onMediaStateUpdated = { mediaState ->
            if (!released.get() && presentationGeneration.get() == presGen) {
                _uiState.update { it.copy(webMediaState = mediaState) }
            }
        }
    )

    private fun handleWebStateUpdate(snapshot: WebPageStateSnapshot) {
        val safeUrl =
            if (snapshot.isSpeedDial) {
                null
            } else {
                snapshot.url.takeIf { it.isNotBlank() }?.let(BrowserUrlValidator::sanitizeUrl)
            }
        val previousHost = _uiState.value.currentHost
        val (updatedTab, isActive, summaries) = updateTabFromSnapshot(snapshot, safeUrl)
        if (!isActive) {
            _uiState.update { it.copy(tabs = summaries) }
            return
        }
        prefsCoord().applyActivePageUpdate(safeUrl, snapshot, updatedTab, summaries)
        val nextHost = _uiState.value.currentHost
        if (nextHost != null && nextHost != previousHost) {
            applyEffectiveSiteSettingsToPresentation()
        }
    }

    private fun updateTabFromSnapshot(
        snapshot: WebPageStateSnapshot,
        safeUrl: String?
    ): Triple<BrowserTabRecord, Boolean, List<BrowserTabSummary>> = synchronized(tabSyncLock()) {
        applyTabSnapshotUpdate(tabs(), snapshot, safeUrl)
    }

    private fun applyEffectiveSiteSettingsToPresentation() {
        val activePresentation = synchronized(lock) { presentation } ?: return
        val snapshot = _uiState.value
        val effective = resolveEffectiveForState(snapshot)
        activePresentation.setAdBlockAllowlist(snapshot.adBlockAllowlist)
        activePresentation.setTextZoom(effective.textZoom)
        activePresentation.setDesktopMode(effective.isDesktopMode, reloadIfChanged = false)
        activePresentation.setAdBlockEnabled(effective.isAdBlockEnabled)
        activePresentation.setCookieBannerBlockEnabled(effective.isCookieBannerBlockEnabled)
    }

    private fun refreshSpeedDialIfVisible() {
        val snapshot = _uiState.value
        if (snapshot.isSpeedDialVisible) {
            synchronized(lock) { presentation }?.loadSpeedDial(buildBrowserSpeedDialHtml(snapshot))
        }
    }

    private fun buildSpeedDialHtml(state: BrowserUiState): String = buildBrowserSpeedDialHtml(state)

    private fun resolveInvalidUrlMessage(): String = resolveInvalidUrlMessageFrom(appContext)

    private fun hydrateStores() {
        BrowserAdBlocker.loadPackagedDomains(appContext)
        val initial = if (released.get()) null else loadInitialUiState(bookmarksStore, preferencesStore)
        if (initial != null && !released.get()) {
            bookmarksCoord().applyHydrated(initial.bookmarks)
            val snapshot =
                prefsCoord().applyHydrated(
                    initial = initial,
                    isReleased = released::get,
                    onComplete = { asyncHydrationPending = false }
                )
            if (!prefsCoord().wasUrlMutated()) {
                synchronized(tabSyncLock()) {
                    val manager = tabs()
                    manager.updateTab { it.copy(url = snapshot.currentUrl) }
                    _uiState.update { it.copy(tabs = manager.summaries()) }
                }
            }
            val activePresentation = synchronized(lock) { if (released.get()) null else presentation }
            if (activePresentation != null) {
                syncHydratedPresentationTo(
                    activePresentation = activePresentation,
                    snapshot = snapshot,
                    effective = resolveEffectiveForState(snapshot),
                    desktopMutated = prefsCoord().wasDesktopModeMutated(),
                    urlMutated = prefsCoord().wasUrlMutated()
                )
            }
        } else {
            asyncHydrationPending = false
        }
    }

    companion object {
        const val DEFAULT_WIDTH = 1280
        const val DEFAULT_HEIGHT = 720
        const val DEFAULT_DPI = 160
        const val MOBILE_TABLET_DPI = 240
        const val MOBILE_ULTRAWIDE_DPI = 320
        const val MOBILE_TABLET_WIDTH_THRESHOLD = 1000
        const val MOBILE_ULTRAWIDE_WIDTH_THRESHOLD = 1500
        const val MIN_VIEWPORT_WIDTH = 640
        const val MAX_VIEWPORT_WIDTH = 1920
        const val ECO_MAX_VIEWPORT_WIDTH = 1280
        const val MIN_VIEWPORT_HEIGHT = 360
        const val MAX_VIEWPORT_HEIGHT = 1080
        const val ECO_MAX_VIEWPORT_HEIGHT = 720

        private const val DUCK_VOLUME = 0.25f
        private const val FULL_VOLUME = 1.0f

        /**
         * Resolves the VirtualDisplay density DPI for the active viewport width and Desktop Mode.
         * Keeps CSS viewport width below the 1024px desktop breakpoint on 16:9/ultrawide car screens
         * when Desktop Mode is off, and restores 160 dpi when Desktop Mode is explicitly enabled.
         */
        fun resolveDensityDpi(width: Int, isDesktopMode: Boolean): Int = when {
            isDesktopMode -> DEFAULT_DPI
            width >= MOBILE_ULTRAWIDE_WIDTH_THRESHOLD -> MOBILE_ULTRAWIDE_DPI
            width >= MOBILE_TABLET_WIDTH_THRESHOLD -> MOBILE_TABLET_DPI
            else -> DEFAULT_DPI
        }

        fun computeTargetViewport(
            visibleWidth: Int,
            visibleHeight: Int,
            densityDpi: Int = DEFAULT_DPI,
            ecoMode: Boolean = false
        ): BrowserViewport = computeBoundedBrowserViewport(visibleWidth, visibleHeight, densityDpi, ecoMode)
    }
}

private const val FALLBACK_INVALID_URL_MSG = "URL inválida ou esquema não suportado"

private fun createPrivateVirtualDisplayOn(
    displayManager: DisplayManager?,
    mainHandler: Handler,
    viewport: BrowserViewport,
    inputSurface: android.view.Surface
): VirtualDisplay? {
    val manager = displayManager ?: return null
    val flags =
        DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
    return try {
        manager.createVirtualDisplay(
            "KeelAutoBrowserDisplay",
            viewport.width,
            viewport.height,
            viewport.densityDpi,
            inputSurface,
            flags,
            null,
            mainHandler
        )
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun resumeOrReattachPresentation(
    existingPresentation: CarWebPresentation?,
    viewport: BrowserViewport,
    reattach: () -> Unit
) {
    if (existingPresentation != null) {
        existingPresentation.resumeOnSurfaceReattached(viewport.width, viewport.height, reattach)
    } else {
        reattach()
    }
}

private fun discardStaleDisplayAndPresentation(
    mainHandler: Handler,
    brokenDisplay: VirtualDisplay,
    stalePresentation: CarWebPresentation?
) {
    stalePresentation?.let { stale ->
        stale.markPreservePoolOnDismiss()
        dispatchOnMain(mainHandler) { stale.dismissPreservingSession(keepBackgroundAudio = true) }
    }
    runCatching { brokenDisplay.release() }
}

private fun tryRebindDisplaySurface(
    display: VirtualDisplay,
    inputSurface: android.view.Surface,
    viewport: BrowserViewport,
    sizeChanged: Boolean
): Boolean = try {
    if (sizeChanged) {
        display.resize(viewport.width, viewport.height, viewport.densityDpi)
    }
    display.setSurface(inputSurface)
    true
} catch (_: SecurityException) {
    false
} catch (_: IllegalStateException) {
    false
} catch (_: IllegalArgumentException) {
    false
}

private fun buildBrowserSpeedDialHtml(state: BrowserUiState): String = BrowserSpeedDialHtml.buildHtml(
    bookmarks = state.bookmarks,
    history = state.history,
    searchEngine = state.searchEngine,
    isDarkMode = state.isCarDarkMode
)

private fun resolveInvalidUrlMessageFrom(context: Context): String = try {
    context.getString(R.string.browser_error_invalid_url).ifBlank { FALLBACK_INVALID_URL_MSG }
} catch (_: Resources.NotFoundException) {
    FALLBACK_INVALID_URL_MSG
} catch (_: IllegalStateException) {
    FALLBACK_INVALID_URL_MSG
}

private fun applyDetectedStreamUpdate(
    tabLock: Any,
    tabManagerProvider: () -> BrowserTabManager,
    uiState: MutableStateFlow<BrowserUiState>,
    tabId: String,
    stream: BrowserDetectedStream
) {
    val activeSnapshot = uiState.value
    if (activeSnapshot.activeTabId == tabId &&
        !BrowserStreamDetector.shouldReplace(activeSnapshot.detectedStream, stream)
    ) {
        return
    }
    synchronized(tabLock) {
        val manager = tabManagerProvider()
        var mergedStream: BrowserDetectedStream? = null
        manager.updateTab(tabId) { current ->
            if (BrowserStreamDetector.shouldReplace(current.detectedStream, stream)) {
                val combinedSubs =
                    stream.subtitles.fold(current.detectedSubtitles) { acc, sub ->
                        BrowserSubtitleDetector.merge(acc, sub)
                    }
                val enriched = stream.copy(subtitles = combinedSubs)
                mergedStream = enriched
                current.copy(detectedStream = enriched, detectedSubtitles = combinedSubs)
            } else {
                current
            }
        }
        val finalStream = mergedStream
        if (finalStream != null && manager.activeTabId() == tabId) {
            uiState.update { it.copy(detectedStream = finalStream) }
        }
    }
}

private fun applyDetectedSubtitleUpdate(
    tabLock: Any,
    tabManagerProvider: () -> BrowserTabManager,
    uiState: MutableStateFlow<BrowserUiState>,
    tabId: String,
    subtitle: BrowserDetectedSubtitle
) {
    synchronized(tabLock) {
        val manager = tabManagerProvider()
        var updatedStream: BrowserDetectedStream? = null
        var changed = false
        manager.updateTab(tabId) { current ->
            val merged = BrowserSubtitleDetector.merge(current.detectedSubtitles, subtitle)
            if (merged == current.detectedSubtitles) {
                current
            } else {
                changed = true
                val nextStream = current.detectedStream?.copy(subtitles = merged)
                updatedStream = nextStream
                current.copy(detectedSubtitles = merged, detectedStream = nextStream)
            }
        }
        if (changed && updatedStream != null && manager.activeTabId() == tabId) {
            uiState.update { it.copy(detectedStream = updatedStream) }
        }
    }
}

private fun applyTabSnapshotUpdate(
    manager: BrowserTabManager,
    snapshot: WebPageStateSnapshot,
    safeUrl: String?
): Triple<BrowserTabRecord, Boolean, List<BrowserTabSummary>> {
    val dialFallback = if (snapshot.isSpeedDial) BrowserTabManager.SPEED_DIAL_TITLE else ""
    val updated =
        manager.updateTab(snapshot.tabId) { tab ->
            val resolvedTitle = snapshot.title.ifBlank { dialFallback.ifBlank { tab.title } }
            val streamReset = snapshot.isLoading && snapshot.loadProgress <= 15
            tab.copy(
                url = safeUrl ?: tab.url,
                title = resolvedTitle,
                isSpeedDial = snapshot.isSpeedDial,
                isLoading = snapshot.isLoading,
                loadProgress = snapshot.loadProgress,
                canGoBack = snapshot.canGoBack,
                canGoForward = snapshot.canGoForward,
                errorMessage = snapshot.error,
                detectedStream = if (streamReset) null else tab.detectedStream,
                detectedSubtitles = if (streamReset) emptyList() else tab.detectedSubtitles
            )
        }
    return Triple(updated, snapshot.tabId == manager.activeTabId(), manager.summaries())
}

private fun syncHydratedPresentationTo(
    activePresentation: CarWebPresentation,
    snapshot: BrowserUiState,
    effective: EffectiveSiteSettings,
    desktopMutated: Boolean,
    urlMutated: Boolean
) {
    activePresentation.setAdBlockAllowlist(snapshot.adBlockAllowlist)
    activePresentation.setTextZoom(effective.textZoom)
    activePresentation.setAdBlockEnabled(effective.isAdBlockEnabled)
    activePresentation.setCookieBannerBlockEnabled(effective.isCookieBannerBlockEnabled)
    if (!desktopMutated && effective.isDesktopMode) {
        activePresentation.setDesktopMode(true)
    }
    val shouldLoadLast = !urlMutated && !snapshot.isSpeedDialVisible
    if (shouldLoadLast && snapshot.currentUrl != BrowserUiState.DEFAULT_HOME_URL) {
        activePresentation.loadUrl(snapshot.currentUrl)
    }
}

private fun computeBoundedBrowserViewport(
    visibleWidth: Int,
    visibleHeight: Int,
    densityDpi: Int,
    ecoMode: Boolean = false
): BrowserViewport {
    val safeDpi = if (densityDpi > 0) densityDpi else OffscreenBrowserController.DEFAULT_DPI
    if (visibleWidth <= 0 || visibleHeight <= 0) {
        return BrowserViewport(
            OffscreenBrowserController.DEFAULT_WIDTH,
            OffscreenBrowserController.DEFAULT_HEIGHT,
            safeDpi
        )
    }
    val maxWidth =
        if (ecoMode) {
            OffscreenBrowserController.ECO_MAX_VIEWPORT_WIDTH
        } else {
            OffscreenBrowserController.MAX_VIEWPORT_WIDTH
        }
    val maxHeight =
        if (ecoMode) {
            OffscreenBrowserController.ECO_MAX_VIEWPORT_HEIGHT
        } else {
            OffscreenBrowserController.MAX_VIEWPORT_HEIGHT
        }
    val needsScale = visibleWidth > maxWidth || visibleHeight > maxHeight
    val rawWidth: Int
    val rawHeight: Int
    if (needsScale) {
        val scale =
            minOf(
                maxWidth.toDouble() / visibleWidth.toDouble(),
                maxHeight.toDouble() / visibleHeight.toDouble()
            )
        rawWidth = (visibleWidth * scale).roundToInt()
        rawHeight = (visibleHeight * scale).roundToInt()
    } else {
        rawWidth = visibleWidth
        rawHeight = visibleHeight
    }
    val boundedWidth = rawWidth.coerceIn(OffscreenBrowserController.MIN_VIEWPORT_WIDTH, maxWidth)
    val boundedHeight = rawHeight.coerceIn(OffscreenBrowserController.MIN_VIEWPORT_HEIGHT, maxHeight)
    return BrowserViewport(
        width = boundedWidth - (boundedWidth and 1),
        height = boundedHeight - (boundedHeight and 1),
        densityDpi = safeDpi
    )
}
