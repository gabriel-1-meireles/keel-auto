package com.keel.auto.feature.browser

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.keel.auto.core.input.SwipeSegment
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** Snapshot published by [CarWebPresentation] on page, progress, fullscreen, or error changes. */
@Suppress("LongParameterList")
internal data class WebPageStateSnapshot(
    val tabId: String,
    val url: String,
    val title: String,
    val isLoading: Boolean,
    val loadProgress: Int,
    val canGoBack: Boolean,
    val canGoForward: Boolean,
    val isSpeedDial: Boolean,
    val error: String?
)

/** Callbacks wired from [OffscreenBrowserController] into [CarWebPresentation]. */
internal data class CarWebPresentationCallbacks(
    val onStateUpdate: (WebPageStateSnapshot) -> Unit,
    val onInputRequested: (BrowserInputRequest) -> Unit = {},
    val onAdBlocked: (tabId: String) -> Unit = {},
    val onStreamDetected: (tabId: String, BrowserDetectedStream) -> Unit = { _, _ -> },
    val onSubtitleDetected: (tabId: String, BrowserDetectedSubtitle) -> Unit = { _, _ -> },
    val onMediaStateUpdated: (BrowserWebMediaState) -> Unit = {}
)

/**
 * Holds reusable hardened [WebView] instances across `WEB_BROWSER` detach/re-attach transitions
 * so open tabs, scroll positions, and video playback state survive mode switches without leaks.
 */
internal class BrowserWebViewPool {
    private val viewsByTabId = linkedMapOf<String, WebView>()

    @Volatile
    var normalizedMobileUserAgent: String? = null

    @Volatile
    var timersPaused: Boolean = false

    fun get(tabId: String): WebView? = viewsByTabId[tabId]

    fun put(tabId: String, webView: WebView) {
        viewsByTabId[tabId] = webView
    }

    fun removeAndDestroy(tabId: String) {
        val view = viewsByTabId.remove(tabId) ?: return
        destroySingleWebView(view)
    }

    fun allViews(): List<WebView> = viewsByTabId.values.toList()

    fun detachAllFromParents() {
        viewsByTabId.values.forEach { view ->
            (view.parent as? ViewGroup)?.removeView(view)
        }
    }

    fun destroyAll() {
        val snapshot = viewsByTabId.values.toList()
        viewsByTabId.clear()
        snapshot.forEach(::destroySingleWebView)
    }

    private fun destroySingleWebView(view: WebView) {
        (view.parent as? ViewGroup)?.removeView(view)
        view.stopLoading()
        view.webChromeClient = null
        view.webViewClient = WebViewClient()
        view.destroy()
    }
}

/**
 * Presentation hosted on a private `VirtualDisplay` (`OWN_CONTENT_ONLY`) rendering hardened
 * offscreen [WebView] tab(s) with direct [MotionEvent] touch/fling/pinch injection, slim progress
 * chrome, dark/light error overlay, fullscreen video host, ad/cookie-banner filtering, and media bridge.
 */
@Suppress("LargeClass", "TooManyFunctions")
internal class CarWebPresentation(
    outerContext: Context,
    display: Display,
    private val webViewPool: BrowserWebViewPool,
    private val callbacks: CarWebPresentationCallbacks,
    initialDarkMode: Boolean = true
) : Presentation(outerContext, display) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchDispatcher = TimedSwipeDispatcher(mainHandler)
    private val customViewHost = FullscreenCustomViewHost(context)
    private val overlayChrome =
        BrowserOverlayChromeHost(
            context = context,
            onRetry = { reload() },
            onGoBack = { goBack() }
        )
    private val inputRequestSeq = AtomicLong(0L)
    private val adBlockEnabled = AtomicBoolean(true)
    private val cookieBannerBlockEnabled = AtomicBoolean(true)
    private val allowlistRef = AtomicReference<Set<String>>(emptySet())
    private val activePageHostRef = AtomicReference<String?>(null)

    private var rootView: FrameLayout? = null
    private var webViewSlot: FrameLayout? = null
    private var webView: WebView? = null
    private var activeTabId: String = BrowserUiState.DEFAULT_TAB_ID
    private var pendingUrl: String? = null
    private var pendingSpeedDialHtml: String? = null
    private var pendingInputCheck: Runnable? = null
    private var currentTextZoom: Int = BrowserUiState.DEFAULT_TEXT_ZOOM

    @Volatile
    private var isDesktopMode: Boolean = false
    private var isCarDarkMode: Boolean = initialDarkMode
    private var isSpeedDialActive: Boolean = false

    @Volatile
    private var defaultUserAgent: String? = webViewPool.normalizedMobileUserAgent

    @Volatile
    private var lastUrl: String = BrowserUiState.DEFAULT_HOME_URL

    @Volatile
    private var lastTitle: String = ""
    private var lastLoading: Boolean = false
    private var lastProgress: Int = 100
    private var lastError: String? = null

    @Volatile
    private var preservePoolOnDismiss: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container =
            FrameLayout(context).apply {
                setBackgroundColor(VOID_BACKGROUND_COLOR)
                layoutParams = matchParentLayout()
            }
        val slot =
            FrameLayout(context).apply {
                setBackgroundColor(VOID_BACKGROUND_COLOR)
                layoutParams = matchParentLayout()
            }
        container.addView(slot, matchParentFrameLayout())
        overlayChrome.attachTo(container, isCarDarkMode)
        rootView = container
        webViewSlot = slot
        setContentView(container)
        applyInitialWindowLayout(window, context.resources.displayMetrics)

        val activeView = attachOrCreateTabWebView(activeTabId)
        val initialDial = pendingSpeedDialHtml
        val initialUrl = pendingUrl?.let(BrowserUrlValidator::sanitizeUrl)
        pendingSpeedDialHtml = null
        pendingUrl = null
        when {
            initialDial != null -> loadSpeedDialInternal(activeView, initialDial)
            initialUrl != null && activeView.url.isNullOrBlank() -> activeView.loadUrl(initialUrl)
            !activeView.url.isNullOrBlank() -> syncFromExistingWebView(activeView)
        }
    }

    /** Switches the active tab [tabId], reusing any live pooled `WebView` or loading [fallbackUrl]/[speedDialHtml]. */
    fun activateTab(tabId: String, fallbackUrl: String?, speedDialHtml: String?) {
        runOnMain(mainHandler) {
            cancelPendingInputCheck()
            if (customViewHost.isActive()) {
                customViewHost.hide(rootView, webView)
            }
            activeTabId = tabId
            if (webViewSlot == null) {
                pendingSpeedDialHtml = speedDialHtml
                pendingUrl = fallbackUrl
                return@runOnMain
            }
            val view = attachOrCreateTabWebView(tabId)
            val existingUrl = view.url.orEmpty()
            when {
                speedDialHtml != null -> loadSpeedDialInternal(view, speedDialHtml)
                existingUrl.isBlank() || existingUrl == "about:blank" -> {
                    val safe = fallbackUrl?.let(BrowserUrlValidator::sanitizeUrl)
                    if (safe != null) {
                        isSpeedDialActive = false
                        overlayChrome.hideError()
                        view.loadUrl(safe)
                    }
                }
                else -> syncFromExistingWebView(view)
            }
        }
    }

    /** Destroys the pooled `WebView` associated with a closed tab [tabId]. */
    fun destroyTabWebView(tabId: String) {
        runOnMain(mainHandler) {
            if (activeTabId == tabId) {
                webView = null
            }
            webViewPool.removeAndDestroy(tabId)
        }
    }

    /** Loads [url] after validating it through [BrowserUrlValidator.sanitizeUrl]. */
    fun loadUrl(url: String) {
        val safeUrl = BrowserUrlValidator.sanitizeUrl(url) ?: return
        runOnMain(mainHandler) {
            cancelPendingInputCheck()
            isSpeedDialActive = false
            pendingSpeedDialHtml = null
            activePageHostRef.set(BrowserSiteSettingsResolver.extractHost(safeUrl))
            val activeView = webView
            if (activeView == null) {
                pendingUrl = safeUrl
            } else {
                lastError = null
                overlayChrome.hideError()
                activeView.loadUrl(safeUrl)
            }
        }
    }

    /** Loads the local OKLCH Speed Dial HTML document into the active tab. */
    fun loadSpeedDial(html: String) {
        runOnMain(mainHandler) {
            cancelPendingInputCheck()
            val activeView = webView
            if (activeView == null) {
                pendingSpeedDialHtml = html
                pendingUrl = null
            } else {
                loadSpeedDialInternal(activeView, html)
            }
        }
    }

    /** Applies a clamped text zoom percentage (`75..175`) to the active [WebView] settings. */
    fun setTextZoom(percent: Int) {
        val clamped = percent.coerceIn(BrowserUiState.MIN_TEXT_ZOOM, BrowserUiState.MAX_TEXT_ZOOM)
        runOnMain(mainHandler) {
            currentTextZoom = clamped
            webView?.settings?.textZoom = clamped
        }
    }

    /** Switches between mobile default and desktop Linux/Chrome user-agent and reloads when [reloadIfChanged]. */
    fun setDesktopMode(enabled: Boolean, reloadIfChanged: Boolean = true) {
        runOnMain(mainHandler) {
            val changed = isDesktopMode != enabled
            isDesktopMode = enabled
            val activeView = webView ?: return@runOnMain
            applyUserAgentSettings(activeView.settings, enabled)
            val shouldReload = changed && reloadIfChanged && !isSpeedDialActive
            if (shouldReload && !activeView.url.isNullOrBlank()) {
                cancelPendingInputCheck()
                activeView.reload()
            }
        }
    }

    /** Toggles between desktop and mobile user-agent mode and reloads the active page. */
    fun toggleDesktopMode() {
        runOnMain(mainHandler) {
            setDesktopMode(!isDesktopMode)
        }
    }

    /** Enables or disables lightweight ad/tracker sub-resource blocking. */
    fun setAdBlockEnabled(enabled: Boolean) {
        adBlockEnabled.set(enabled)
    }

    /** Toggles lightweight ad/tracker sub-resource blocking atomically. */
    fun toggleAdBlock() {
        while (true) {
            val current = adBlockEnabled.get()
            if (adBlockEnabled.compareAndSet(current, !current)) {
                break
            }
        }
    }

    /** Updates GDPR/cookie-banner CSS blocker state and injects/removes rules on the active page. */
    fun setCookieBannerBlockEnabled(enabled: Boolean) {
        cookieBannerBlockEnabled.set(enabled)
        runOnMain(mainHandler) {
            val activeView = webView ?: return@runOnMain
            if (!isSpeedDialActive) {
                val shouldApply = enabled && !isCurrentHostAllowlisted()
                activeView.evaluateJavascript(
                    if (shouldApply) BrowserCookieBannerCss.INJECT_JS else BrowserCookieBannerCss.REMOVE_JS,
                    null
                )
            }
        }
    }

    /** Updates the per-domain ad-block/cookie-banner allowlist atomically. */
    fun setAdBlockAllowlist(allowlist: Set<String>) {
        allowlistRef.set(allowlist)
    }

    /** Synchronizes Android Auto car day/night mode to algorithmic darkening and native overlays. */
    fun setCarDarkMode(enabled: Boolean) {
        runOnMain(mainHandler) {
            isCarDarkMode = enabled
            overlayChrome.applyTheme(enabled)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                webViewPool.allViews().forEach { view ->
                    view.settings.isAlgorithmicDarkeningAllowed = enabled
                }
            }
        }
    }

    /** Exits fullscreen video when active, or navigates back in [WebView] history. */
    fun goBack() {
        runOnMain(mainHandler) {
            cancelPendingInputCheck()
            if (customViewHost.isActive()) {
                customViewHost.hide(rootView, webView)
                publishState(webView)
                return@runOnMain
            }
            val activeView = webView
            if (activeView != null && activeView.canGoBack()) {
                overlayChrome.hideError()
                activeView.goBack()
            }
        }
    }

    /** Navigates forward in [WebView] history when available. */
    fun goForward() {
        runOnMain(mainHandler) {
            cancelPendingInputCheck()
            val activeView = webView
            if (activeView != null && activeView.canGoForward()) {
                overlayChrome.hideError()
                activeView.goForward()
            }
        }
    }

    /** Reloads the current web page. */
    fun reload() {
        runOnMain(mainHandler) {
            cancelPendingInputCheck()
            overlayChrome.hideError()
            webView?.reload()
        }
    }

    /** Stops an in-flight page load. */
    fun stopLoading() {
        runOnMain(mainHandler) {
            webView?.stopLoading()
            lastLoading = false
            lastProgress = 100
            overlayChrome.updateProgress(100, isLoading = false)
            publishState(webView)
        }
    }

    /** Injects a synthetic tap (`ACTION_DOWN` -> `ACTION_UP`) onto `rootView.dispatchTouchEvent`. */
    fun dispatchTap(x: Float, y: Float) {
        runOnMain(mainHandler) {
            cancelPendingInputCheck()
            val activeView = webView
            activeView?.requestFocus()
            activeView?.evaluateJavascript(WebInputBridge.INSTALL_TRACKER_JS, null)
            val tapStartMs = System.currentTimeMillis()
            touchDispatcher.dispatchTap(rootView, x, y)
            if (!customViewHost.isActive()) {
                scheduleInputCheck(x, y, tapStartMs)
            }
        }
    }

    /** Injects a timed swipe (`ACTION_DOWN` -> delayed `ACTION_MOVE`s -> `ACTION_UP`) onto `rootView`. */
    fun dispatchSwipe(segment: SwipeSegment) {
        runOnMain(mainHandler) {
            cancelPendingInputCheck()
            touchDispatcher.dispatchSwipe(rootView, segment)
        }
    }

    /** Injects a continuous scroll delta (`ACTION_DOWN` -> `ACTION_MOVE` stream -> idle `ACTION_UP`). */
    fun dispatchScrollDelta(anchorX: Float, anchorY: Float, deltaX: Float, deltaY: Float) {
        runOnMain(mainHandler) {
            cancelPendingInputCheck()
            touchDispatcher.dispatchScrollDelta(rootView, anchorX, anchorY, deltaX, deltaY)
        }
    }

    /** Dispatches an inertial fling gesture converted from Android Auto `SurfaceCallback.onFling`. */
    fun dispatchFling(startX: Float, startY: Float, velocityX: Float, velocityY: Float) {
        runOnMain(mainHandler) {
            cancelPendingInputCheck()
            val container = rootView ?: return@runOnMain
            val width = container.width.toFloat().coerceAtLeast(1f)
            val height = container.height.toFloat().coerceAtLeast(1f)
            val dx = (velocityX * FLING_DISTANCE_FACTOR).coerceIn(-width * 0.65f, width * 0.65f)
            val dy = (velocityY * FLING_DISTANCE_FACTOR).coerceIn(-height * 0.65f, height * 0.65f)
            if (abs(dx) < MIN_FLING_DELTA_PX && abs(dy) < MIN_FLING_DELTA_PX) return@runOnMain
            val endX = (startX + dx).coerceIn(0f, width)
            val endY = (startY + dy).coerceIn(0f, height)
            touchDispatcher.dispatchSwipe(container, SwipeSegment(startX, startY, endX, endY), stepMs = FLING_STEP_MS)
        }
    }

    /** Applies pinch-to-zoom [scaleFactor] directly to the active [WebView]. */
    fun dispatchScale(scaleFactor: Float) {
        if (!scaleFactor.isFinite() || scaleFactor <= 0f) return
        val clamped = scaleFactor.coerceIn(MIN_ZOOM_BY, MAX_ZOOM_BY)
        runOnMain(mainHandler) {
            webView?.zoomBy(clamped)
        }
    }

    /** Executes an HTML5 `<video>`/`<audio>` command via [WebMediaBridge] and refreshes media telemetry. */
    fun dispatchMediaCommand(command: BrowserMediaCommand) {
        runOnMain(mainHandler) {
            val activeView = webView ?: return@runOnMain
            activeView.evaluateJavascript(WebMediaBridge.buildCommandScript(command)) {
                inspectActiveMedia(activeView)
            }
        }
    }

    /** Clears HTTP cache across all live pooled `WebView` instances. */
    fun clearWebCache() {
        runOnMain(mainHandler) {
            webViewPool.allViews().forEach { it.clearCache(true) }
        }
    }

    /** Writes [text] into the currently focused editable WebView element and optionally submits it. */
    fun applyInputText(text: String, submit: Boolean) {
        runOnMain(mainHandler) {
            val activeView = webView ?: return@runOnMain
            resumeWebTimersIfNeeded(activeView)
            activeView.onResume()
            activeView.requestFocus()
            activeView.evaluateJavascript(WebInputBridge.buildApplyTextScript(text, submit)) { raw ->
                if (webView === activeView && submit && WebInputBridge.shouldDispatchNativeEnterKey(raw)) {
                    activeView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                    activeView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                }
            }
        }
    }

    /** Synchronizes the Presentation window and WebView layout after a VirtualDisplay resize. */
    fun onViewportResized(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        runOnMain(mainHandler) {
            applyWindowViewportSize(width, height)
        }
    }

    override fun onDisplayChanged() {
        super.onDisplayChanged()
        val metrics = context.resources.displayMetrics
        if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
            applyWindowViewportSize(metrics.widthPixels, metrics.heightPixels)
        } else {
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            rootView?.requestLayout()
        }
    }

    private fun applyWindowViewportSize(width: Int, height: Int) {
        if (!isShowing) return
        window?.setLayout(width, height)
        rootView?.let { container ->
            val params =
                container.layoutParams?.apply {
                    this.width = width
                    this.height = height
                } ?: FrameLayout.LayoutParams(width, height)
            container.layoutParams = params
            container.requestLayout()
            container.invalidate()
        }
        webViewSlot?.requestLayout()
        webView?.requestLayout()
    }

    /** Marks the WebView pool as preserved synchronously before `VirtualDisplay.release()` runs. */
    fun markPreservePoolOnDismiss() {
        preservePoolOnDismiss = true
    }

    /** Suspends active gestures and media/WebView timers while keeping the Presentation & VirtualDisplay alive. */
    fun pauseForBackground(keepBackgroundAudio: Boolean, forcePauseMedia: Boolean = false) {
        runOnMain(mainHandler) {
            cancelPendingInputCheck()
            touchDispatcher.cancelPendingSwipes(target = null, dispatchCancel = false)
            if (customViewHost.isActive()) customViewHost.hide(rootView, webView)
            if (forcePauseMedia || !keepBackgroundAudio) {
                pausePooledWebViews(webViewPool)
                pauseWebTimersIfNeeded()
            }
        }
    }

    /** Force-pauses all HTML5 `<video>`/`<audio>` and WebView timers before handing playback to ExoPlayer. */
    fun pauseActiveMediaForHandoff() {
        pauseForBackground(keepBackgroundAudio = false, forcePauseMedia = true)
    }

    /**
     * Resumes the live WebView and forces a viewport + frame redraw after `VirtualDisplay.setSurface`
     * rebinds to a new output surface, or invokes [onPresentationLost] if the Presentation was dismissed.
     */
    fun resumeOnSurfaceReattached(width: Int, height: Int, onPresentationLost: () -> Unit) {
        runOnMain(mainHandler) {
            if (!isShowing) {
                onPresentationLost()
            } else {
                resumeWebTimersIfNeeded()
                webView?.onResume()
                webView?.requestFocus()
                if (width > 0 && height > 0) applyWindowViewportSize(width, height)
                rootView?.invalidate()
                webView?.invalidate()
            }
        }
    }

    /**
     * Dismisses the `Presentation` while preserving live `WebView` instances in [webViewPool] so
     * switching away from `WEB_BROWSER` and back retains page/video state.
     */
    fun dismissPreservingSession(keepBackgroundAudio: Boolean) {
        preservePoolOnDismiss = true
        runOnMain(mainHandler) {
            cancelPendingInputCheck()
            touchDispatcher.cancelPendingSwipes(target = null, dispatchCancel = false)
            if (customViewHost.isActive()) customViewHost.hide(rootView, webView)
            if (!keepBackgroundAudio) {
                pausePooledWebViews(webViewPool)
                pauseWebTimersIfNeeded()
            }
            webViewPool.detachAllFromParents()
            webView = null
            webViewSlot = null
            rootView = null
            overlayChrome.cleanup()
            super.dismiss()
        }
    }

    override fun dismiss() {
        if (!preservePoolOnDismiss) {
            cleanupWebView()
        }
        super.dismiss()
    }

    override fun onStop() {
        if (!preservePoolOnDismiss) {
            cleanupWebView()
        }
        super.onStop()
    }

    private fun attachOrCreateTabWebView(tabId: String): WebView {
        val slot = webViewSlot
        val existing = webViewPool.get(tabId)
        if (existing != null) {
            (existing.context as? MutableContextWrapper)?.baseContext = context
        }
        val target = existing ?: createHardenedWebView().also { webViewPool.put(tabId, it) }
        if (defaultUserAgent == null) {
            val cached = webViewPool.normalizedMobileUserAgent
            val currentUa = target.settings.userAgentString
            val resolved =
                cached
                    ?: currentUa
                        ?.takeIf { it != BrowserUiState.DESKTOP_USER_AGENT }
                        ?.let(BrowserUserAgentPolicy::normalizeMobileUserAgent)
                    ?: currentUa
            defaultUserAgent = resolved
            if (resolved != null && resolved != BrowserUiState.DESKTOP_USER_AGENT) {
                webViewPool.normalizedMobileUserAgent = resolved
            }
        }
        target.webChromeClient = buildWebChromeClient(tabId)
        target.webViewClient = buildWebViewClient(tabId)
        target.removeJavascriptInterface(WebStreamSnifferBridge.JS_BRIDGE_NAME)
        target.addJavascriptInterface(
            StreamSnifferJsReceiver(
                onDetected = { rawUrl, mimeHint, isMaster ->
                    handleSniffedStream(tabId, rawUrl, mimeHint, isMaster)
                },
                onSubtitleDetected = { rawUrl, mimeHint, language, label, isDefault ->
                    handleSniffedSubtitle(tabId, rawUrl, mimeHint, language, label, isDefault)
                }
            ),
            WebStreamSnifferBridge.JS_BRIDGE_NAME
        )
        applyUserAgentSettings(target.settings, isDesktopMode)
        target.settings.textZoom = currentTextZoom
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            target.settings.isAlgorithmicDarkeningAllowed = isCarDarkMode
        }
        val previousView = webView
        if (previousView != null && previousView !== target) {
            previousView.evaluateJavascript(WebMediaBridge.buildCommandScript(BrowserMediaCommand.Pause), null)
            previousView.onPause()
        }
        (target.parent as? ViewGroup)?.removeView(target)
        slot?.removeAllViews()
        slot?.addView(target, matchParentFrameLayout())
        resumeWebTimersIfNeeded(target)
        target.onResume()
        target.requestFocus()
        if (existing != null) {
            target.requestLayout()
            target.invalidate()
        }
        webView = target
        return target
    }

    private fun loadSpeedDialInternal(activeView: WebView, html: String) {
        isSpeedDialActive = true
        lastUrl = BrowserUiState.DEFAULT_HOME_URL
        lastTitle = context.getString(R.string.browser_speed_dial_title)
        lastLoading = false
        lastProgress = 100
        lastError = null
        activePageHostRef.set(null)
        overlayChrome.hideError()
        overlayChrome.updateProgress(100, isLoading = false)
        activeView.loadDataWithBaseURL(BrowserSpeedDialHtml.BASE_URL, html, "text/html", "utf-8", null)
        publishState(activeView)
    }

    private fun syncFromExistingWebView(activeView: WebView) {
        val currentUrl = activeView.url.orEmpty()
        isSpeedDialActive = currentUrl.startsWith(BrowserSpeedDialHtml.BASE_URL)
        if (!isSpeedDialActive && currentUrl.isNotBlank()) {
            lastUrl = currentUrl
            activePageHostRef.set(BrowserSiteSettingsResolver.extractHost(currentUrl))
        }
        lastTitle = activeView.title.orEmpty()
        lastLoading = false
        lastProgress = 100
        lastError = null
        overlayChrome.hideError()
        overlayChrome.updateProgress(100, isLoading = false)
        publishState(activeView)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createHardenedWebView(): WebView = WebView(MutableContextWrapper(context)).apply {
        setBackgroundColor(VOID_BACKGROUND_COLOR)
        isVerticalScrollBarEnabled = true
        isHorizontalScrollBarEnabled = true
        scrollBarFadeDuration = SCROLLBAR_FADE_DURATION_MS
        scrollBarDefaultDelayBeforeFade = SCROLLBAR_DELAY_BEFORE_FADE_MS
        settings.apply {
            allowFileAccess = false
            allowContentAccess = false
            javaScriptEnabled = true
            domStorageEnabled = true
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            defaultUserAgent =
                BrowserUserAgentPolicy.normalizeMobileUserAgent(userAgentString) ?: userAgentString
            webViewPool.normalizedMobileUserAgent = defaultUserAgent
            applyUserAgentSettings(this, isDesktopMode)
            textZoom = currentTextZoom
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                isAlgorithmicDarkeningAllowed = isCarDarkMode
            }
        }
        enableThirdPartyCookiesOn(this)
        webChromeClient = buildWebChromeClient(activeTabId)
        webViewClient = buildWebViewClient(activeTabId)
    }

    private fun applyUserAgentSettings(settings: WebSettings, desktopMode: Boolean) {
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.userAgentString =
            if (desktopMode) BrowserUiState.DESKTOP_USER_AGENT else defaultUserAgent
    }

    private fun buildWebChromeClient(tabId: String): WebChromeClient = object : WebChromeClient() {
        override fun onReceivedTitle(view: WebView?, title: String?) {
            if (tabId != activeTabId) return
            lastTitle = title.orEmpty()
            publishState(view)
        }

        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            if (tabId != activeTabId) return
            lastProgress = newProgress.coerceIn(0, 100)
            lastLoading = lastProgress < 100
            overlayChrome.updateProgress(lastProgress, lastLoading)
            publishState(view)
        }

        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
            customViewHost.show(rootView, webView, view, callback)
            publishState(webView)
        }

        override fun onHideCustomView() {
            customViewHost.hide(rootView, webView)
            publishState(webView)
        }

        override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
            result?.cancel()
            return true
        }

        override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
            result?.cancel()
            return true
        }

        override fun onJsPrompt(
            view: WebView?,
            url: String?,
            message: String?,
            defaultValue: String?,
            result: JsPromptResult?
        ): Boolean {
            result?.cancel()
            return true
        }

        override fun onPermissionRequest(request: PermissionRequest?) {
            if (request == null) return
            val origin = request.origin?.toString()
            if (BrowserProtectedMediaPolicy.shouldGrantProtectedMedia(origin, request.resources)) {
                request.grant(arrayOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID))
            } else {
                request.deny()
            }
        }
    }

    private fun buildWebViewClient(tabId: String): WebViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
            val isMainFrame = request?.isForMainFrame == true
            val enabled = adBlockEnabled.get()
            val urlString = request?.url?.toString()
            val host = if (enabled && !isMainFrame) request?.url?.host else null
            val pageHost = activePageHostRef.get()
            val allowlist = allowlistRef.get()
            if (BrowserAdBlocker.shouldBlockHost(host, isMainFrame, enabled, pageHost, allowlist)) {
                callbacks.onAdBlocked(tabId)
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(EMPTY_BYTES))
            }
            if (!isMainFrame && BrowserStreamDetector.hasStreamCandidateHint(urlString)) {
                val fallbackUa =
                    if (isDesktopMode) BrowserUiState.DESKTOP_USER_AGENT else defaultUserAgent.orEmpty()
                val alreadyCheckedAdBlock =
                    enabled && (pageHost == null || !BrowserSiteSettingsResolver.isHostAllowlisted(pageHost, allowlist))
                detectBrowserStreamForRequest(
                    urlString = urlString!!,
                    request = request,
                    pageTitle = lastTitle,
                    fallbackReferer = lastUrl,
                    fallbackUserAgent = fallbackUa,
                    skipAdBlockCheck = alreadyCheckedAdBlock
                )?.let { detected ->
                    callbacks.onStreamDetected(tabId, detected)
                }
            } else if (!isMainFrame && BrowserSubtitleDetector.hasCandidateHint(urlString)) {
                val alreadyCheckedAdBlock =
                    enabled && (pageHost == null || !BrowserSiteSettingsResolver.isHostAllowlisted(pageHost, allowlist))
                BrowserSubtitleDetector.detect(
                    rawUrl = urlString,
                    skipAdBlockCheck = alreadyCheckedAdBlock
                )?.let { subtitle ->
                    callbacks.onSubtitleDetected(tabId, subtitle)
                }
            }
            return super.shouldInterceptRequest(view, request)
        }

        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            val rawUrl = request?.url?.toString().orEmpty()
            if (rawUrl.startsWith(BrowserSpeedDialHtml.BASE_URL)) {
                return false
            }
            val sanitized = BrowserUrlValidator.sanitizeUrl(rawUrl)
            val shouldBlock = sanitized == null
            if (!shouldBlock && sanitized != rawUrl && request?.isForMainFrame == true) {
                view?.loadUrl(sanitized)
            }
            return shouldBlock || (sanitized != rawUrl && request?.isForMainFrame == true)
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            if (tabId != activeTabId) return
            val isDial = url?.startsWith(BrowserSpeedDialHtml.BASE_URL) == true
            isSpeedDialActive = isDial
            if (!isDial && !url.isNullOrBlank()) {
                lastUrl = url
                activePageHostRef.set(BrowserSiteSettingsResolver.extractHost(url))
            }
            lastLoading = !isDial
            lastProgress = if (isDial) 100 else 10
            lastError = null
            overlayChrome.hideError()
            overlayChrome.updateProgress(lastProgress, lastLoading)
            if (!isDial) {
                view?.evaluateJavascript(WebStreamSnifferBridge.INSTALL_SNIFFER_JS, null)
            }
            publishState(view)
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            if (tabId != activeTabId) return
            val resolvedUrl = url?.takeIf { it.isNotBlank() } ?: view?.url
            val isDial = resolvedUrl?.startsWith(BrowserSpeedDialHtml.BASE_URL) == true
            isSpeedDialActive = isDial
            if (!isDial && !resolvedUrl.isNullOrBlank()) {
                lastUrl = resolvedUrl
                activePageHostRef.set(BrowserSiteSettingsResolver.extractHost(resolvedUrl))
            }
            val viewTitle = view?.title
            if (!viewTitle.isNullOrBlank()) {
                lastTitle = viewTitle
            }
            lastLoading = false
            lastProgress = 100
            overlayChrome.updateProgress(100, isLoading = false)
            injectPageBridges(view, isDial)
            publishState(view)
        }

        override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
            if (tabId != activeTabId || request?.isForMainFrame != true) return
            val desc = error?.description?.toString()?.takeIf { it.isNotBlank() }
            val resolvedError = desc ?: context.getString(R.string.browser_error_load_failed)
            lastError = resolvedError
            lastLoading = false
            lastProgress = 100
            overlayChrome.showError(resolvedError)
            publishState(view)
        }

        override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
            handler?.cancel()
            if (tabId != activeTabId) return
            val sslMessage = context.getString(R.string.browser_error_ssl)
            lastError = sslMessage
            lastLoading = false
            lastProgress = 100
            overlayChrome.showError(sslMessage)
            publishState(view)
        }

        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
            Log.w(
                PRESENTATION_LOG_TAG,
                "WebView render process gone (didCrash=${detail?.didCrash()}); recovering tab $tabId"
            )
            recoverCrashedTab(tabId)
            return true
        }
    }

    private fun injectPageBridges(view: WebView?, isSpeedDial: Boolean) {
        val activeView = view ?: return
        activeView.evaluateJavascript(WebInputBridge.INSTALL_TRACKER_JS, null)
        activeView.evaluateJavascript(BrowserPageScripts.SAME_TAB_LINK_BRIDGE_JS, null)
        if (!isSpeedDial) {
            activeView.evaluateJavascript(WebStreamSnifferBridge.INSTALL_SNIFFER_JS, null)
        }
        if (!isSpeedDial && cookieBannerBlockEnabled.get() && !isCurrentHostAllowlisted()) {
            activeView.evaluateJavascript(BrowserCookieBannerCss.INJECT_JS, null)
        }
        if (!isSpeedDial) {
            inspectActiveMedia(activeView)
        }
    }

    private fun handleSniffedStream(tabId: String, rawUrl: String?, mimeHint: String?, isMaster: Boolean) {
        runOnMain(mainHandler) {
            if (tabId != activeTabId || isSpeedDialActive) return@runOnMain
            val fallbackUa = if (isDesktopMode) BrowserUiState.DESKTOP_USER_AGENT else defaultUserAgent.orEmpty()
            BrowserStreamDetector.detectFromContentSniffer(
                rawUrl = rawUrl,
                contentType = mimeHint,
                isMasterPlaylist = isMaster,
                pageTitle = lastTitle,
                userAgent = fallbackUa,
                referer = lastUrl,
                cookieProvider = { safeUrl ->
                    runCatching { CookieManager.getInstance().getCookie(safeUrl) }.getOrNull().orEmpty()
                }
            )?.let { detected ->
                callbacks.onStreamDetected(tabId, detected)
            }
        }
    }

    @Suppress("LongParameterList")
    private fun handleSniffedSubtitle(
        tabId: String,
        rawUrl: String?,
        mimeHint: String?,
        language: String?,
        label: String?,
        isDefault: Boolean
    ) {
        runOnMain(mainHandler) {
            if (tabId != activeTabId || isSpeedDialActive) return@runOnMain
            BrowserSubtitleDetector.detect(
                rawUrl = rawUrl,
                mimeHint = mimeHint,
                language = language.orEmpty(),
                label = label.orEmpty(),
                isDefault = isDefault
            )?.let { subtitle ->
                callbacks.onSubtitleDetected(tabId, subtitle)
            }
        }
    }

    private fun inspectActiveMedia(view: WebView) {
        view.evaluateJavascript(WebMediaBridge.INSPECT_MEDIA_STATE_JS) { raw ->
            WebMediaBridge.parseMediaStateResult(raw)?.let(callbacks.onMediaStateUpdated)
        }
    }

    private fun recoverCrashedTab(tabId: String) {
        runOnMain(mainHandler) {
            val recoveryUrl =
                BrowserUrlValidator.sanitizeUrl(lastUrl) ?: BrowserUiState.DEFAULT_HOME_URL
            webViewPool.removeAndDestroy(tabId)
            if (tabId == activeTabId && webViewSlot != null) {
                val recreated = attachOrCreateTabWebView(tabId)
                lastError = context.getString(R.string.browser_error_renderer_restarted)
                overlayChrome.hideError()
                recreated.loadUrl(recoveryUrl)
                publishState(recreated)
            }
        }
    }

    private fun pauseWebTimersIfNeeded() {
        if (!webViewPool.timersPaused) {
            (webView ?: webViewPool.allViews().firstOrNull())?.pauseTimers()
            webViewPool.timersPaused = true
        }
    }

    private fun resumeWebTimersIfNeeded(preferredView: WebView? = null) {
        if (webViewPool.timersPaused) {
            (preferredView ?: webView ?: webViewPool.allViews().firstOrNull())?.resumeTimers()
            webViewPool.timersPaused = false
        }
    }

    private fun isCurrentHostAllowlisted(): Boolean {
        val pageHost = activePageHostRef.get() ?: return false
        return BrowserSiteSettingsResolver.isHostAllowlisted(pageHost, allowlistRef.get())
    }

    private fun scheduleInputCheck(x: Float, y: Float, tapStartMs: Long) {
        val checkRunnable =
            Runnable {
                pendingInputCheck = null
                val activeView = webView ?: return@Runnable
                val width = activeView.width
                val height = activeView.height
                if (width <= 0 || height <= 0) return@Runnable
                val normX = (x / width.toFloat()).coerceIn(0f, 1f)
                val normY = (y / height.toFloat()).coerceIn(0f, 1f)
                val script = WebInputBridge.buildInspectInputScript(tapStartMs, normX, normY)
                activeView.evaluateJavascript(script) { rawResult ->
                    val requestId = inputRequestSeq.incrementAndGet()
                    WebInputBridge.parseInputRequestResult(rawResult, requestId)?.let(callbacks.onInputRequested)
                }
            }
        pendingInputCheck = checkRunnable
        mainHandler.postDelayed(checkRunnable, INPUT_CHECK_DELAY_MS)
    }

    private fun cancelPendingInputCheck() {
        pendingInputCheck?.let(mainHandler::removeCallbacks)
        pendingInputCheck = null
    }

    private fun publishState(view: WebView?) {
        val canBack = (view?.canGoBack() == true) || customViewHost.isActive()
        val canForward = !customViewHost.isActive() && (view?.canGoForward() == true)
        callbacks.onStateUpdate(
            WebPageStateSnapshot(
                tabId = activeTabId,
                url = lastUrl,
                title = lastTitle,
                isLoading = lastLoading,
                loadProgress = lastProgress,
                canGoBack = canBack,
                canGoForward = canForward,
                isSpeedDial = isSpeedDialActive,
                error = lastError
            )
        )
    }

    private fun cleanupWebView() {
        cancelPendingInputCheck()
        touchDispatcher.cancelPendingSwipes(target = null, dispatchCancel = false)
        mainHandler.removeCallbacksAndMessages(null)
        val container = rootView
        webView = null
        webViewSlot = null
        rootView = null
        val destroyAction = {
            resumeWebTimersIfNeeded()
            customViewHost.cleanup(container)
            overlayChrome.cleanup()
            container?.removeAllViews()
            webViewPool.destroyAll()
        }
        runOnMain(mainHandler, destroyAction)
    }

    private companion object {
        const val VOID_BACKGROUND_COLOR = 0xFF07080A.toInt()
        const val INPUT_CHECK_DELAY_MS = 120L
        const val FLING_DISTANCE_FACTOR = 0.14f
        const val MIN_FLING_DELTA_PX = 16f
        const val FLING_STEP_MS = 14L
        const val MIN_ZOOM_BY = 0.5f
        const val MAX_ZOOM_BY = 2.0f
        const val SCROLLBAR_FADE_DURATION_MS = 600
        const val SCROLLBAR_DELAY_BEFORE_FADE_MS = 1200
        val EMPTY_BYTES = ByteArray(0)
    }
}

private class FullscreenCustomViewHost(private val context: Context) {
    private var overlay: FrameLayout? = null
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    fun isActive(): Boolean = customView != null

    fun show(container: FrameLayout?, webView: WebView?, view: View?, callback: WebChromeClient.CustomViewCallback?) {
        if (view == null || container == null || customView != null) {
            callback?.onCustomViewHidden()
            return
        }
        (view.parent as? ViewGroup)?.removeView(view)
        val createdOverlay =
            FrameLayout(context).apply {
                setBackgroundColor(VOID_BG)
                layoutParams =
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            }
        webView?.visibility = View.GONE
        container.addView(createdOverlay)
        overlay = createdOverlay
        customView = view
        customViewCallback = callback
    }

    fun hide(container: FrameLayout?, webView: WebView?) {
        val activeOverlay = overlay
        val activeView = customView
        val callback = customViewCallback
        overlay = null
        customView = null
        customViewCallback = null
        if (activeOverlay != null) {
            if (activeView != null) {
                activeOverlay.removeView(activeView)
            }
            container?.removeView(activeOverlay)
        }
        webView?.visibility = View.VISIBLE
        callback?.onCustomViewHidden()
    }

    fun cleanup(container: FrameLayout?) {
        hide(container, webView = null)
    }

    private companion object {
        const val VOID_BG = 0xFF07080A.toInt()
    }
}

private class TimedSwipeDispatcher(private val mainHandler: Handler) {
    private val swipeLock = Any()
    private val pendingSwipeRunnables = mutableListOf<Runnable>()
    private val scrollMachine = ContinuousScrollGestureMachine()
    private var pendingScrollEndRunnable: Runnable? = null
    private var activeSwipeDownTime: Long = 0L
    private var activeSwipeLastX: Float = 0f
    private var activeSwipeLastY: Float = 0f
    private var isSwipeActive: Boolean = false

    fun dispatchTap(target: FrameLayout?, x: Float, y: Float) {
        endContinuousScroll(target, cancel = false)
        cancelTimedSwipes(target, dispatchCancel = true)
        target?.let { container ->
            val downTime = SystemClock.uptimeMillis()
            sendTouch(container, TouchEventSpec(downTime, downTime, MotionEvent.ACTION_DOWN, x, y))
            sendTouch(
                container,
                TouchEventSpec(downTime, downTime + TAP_DURATION_MS, MotionEvent.ACTION_UP, x, y)
            )
        }
    }

    fun dispatchScrollDelta(target: FrameLayout?, anchorX: Float, anchorY: Float, deltaX: Float, deltaY: Float) {
        cancelTimedSwipes(target, dispatchCancel = true)
        val container = target ?: return
        val width = container.width.toFloat().coerceAtLeast(1f)
        val height = container.height.toFloat().coerceAtLeast(1f)
        val nowMs = SystemClock.uptimeMillis()
        val previousEnd: Runnable?
        val events: List<TouchEventSpec>
        synchronized(swipeLock) {
            previousEnd = pendingScrollEndRunnable
            pendingScrollEndRunnable = null
            events = scrollMachine.onScrollDelta(anchorX, anchorY, deltaX, deltaY, width, height, nowMs)
        }
        previousEnd?.let(mainHandler::removeCallbacks)
        events.forEach { sendTouch(container, it) }
        if (events.isNotEmpty()) {
            scheduleScrollIdleEnd(container)
        }
    }

    fun dispatchSwipe(target: FrameLayout?, segment: SwipeSegment, stepMs: Long = SWIPE_STEP_MS) {
        endContinuousScroll(target, cancel = false)
        cancelTimedSwipes(target, dispatchCancel = true)
        val container = target ?: return
        val downTime = SystemClock.uptimeMillis()
        synchronized(swipeLock) {
            activeSwipeDownTime = downTime
            activeSwipeLastX = segment.startX
            activeSwipeLastY = segment.startY
            isSwipeActive = true
        }
        sendTouch(
            container,
            TouchEventSpec(downTime, downTime, MotionEvent.ACTION_DOWN, segment.startX, segment.startY)
        )
        scheduleSwipeSteps(container, downTime, segment, stepMs)
    }

    fun cancelPendingSwipes(target: FrameLayout?, dispatchCancel: Boolean) {
        endContinuousScroll(target, cancel = dispatchCancel)
        cancelTimedSwipes(target, dispatchCancel)
    }

    private fun scheduleScrollIdleEnd(target: FrameLayout) {
        val endRunnable = Runnable { endContinuousScroll(target, cancel = false) }
        synchronized(swipeLock) {
            pendingScrollEndRunnable = endRunnable
        }
        mainHandler.postDelayed(endRunnable, ContinuousScrollGestureMachine.SCROLL_IDLE_END_MS)
    }

    private fun endContinuousScroll(target: FrameLayout?, cancel: Boolean) {
        val endRunnable: Runnable?
        val endSpec: TouchEventSpec?
        val nowMs = SystemClock.uptimeMillis()
        synchronized(swipeLock) {
            endRunnable = pendingScrollEndRunnable
            pendingScrollEndRunnable = null
            endSpec = scrollMachine.finishGesture(nowMs, cancel = cancel)
        }
        endRunnable?.let(mainHandler::removeCallbacks)
        if (endSpec != null && target != null) {
            sendTouch(target, endSpec)
        }
    }

    private fun cancelTimedSwipes(target: FrameLayout?, dispatchCancel: Boolean) {
        val toCancel: List<Runnable>
        val shouldDispatchCancel: Boolean
        val downTime: Long
        val lastX: Float
        val lastY: Float
        synchronized(swipeLock) {
            toCancel = pendingSwipeRunnables.toList()
            pendingSwipeRunnables.clear()
            shouldDispatchCancel = dispatchCancel && isSwipeActive
            downTime = activeSwipeDownTime
            lastX = activeSwipeLastX
            lastY = activeSwipeLastY
            isSwipeActive = false
        }
        toCancel.forEach(mainHandler::removeCallbacks)
        if (shouldDispatchCancel && target != null) {
            val spec =
                TouchEventSpec(
                    downTime,
                    SystemClock.uptimeMillis(),
                    MotionEvent.ACTION_CANCEL,
                    lastX,
                    lastY
                )
            sendTouch(target, spec)
        }
    }

    private fun scheduleSwipeSteps(target: FrameLayout, downTime: Long, segment: SwipeSegment, stepMs: Long) {
        for (step in 1..SWIPE_STEPS) {
            val fraction = step.toFloat() / SWIPE_STEPS
            val x = segment.startX + (segment.endX - segment.startX) * fraction
            val y = segment.startY + (segment.endY - segment.startY) * fraction
            val moveRunnable =
                Runnable {
                    val shouldSend =
                        synchronized(swipeLock) {
                            if (!isSwipeActive) {
                                false
                            } else {
                                activeSwipeLastX = x
                                activeSwipeLastY = y
                                true
                            }
                        }
                    if (shouldSend) {
                        val spec = TouchEventSpec(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, x, y)
                        sendTouch(target, spec)
                    }
                }
            synchronized(swipeLock) {
                pendingSwipeRunnables.add(moveRunnable)
            }
            mainHandler.postDelayed(moveRunnable, step * stepMs)
        }
        val upRunnable =
            Runnable {
                val shouldSend =
                    synchronized(swipeLock) {
                        val active = isSwipeActive
                        isSwipeActive = false
                        pendingSwipeRunnables.clear()
                        active
                    }
                if (shouldSend) {
                    val spec =
                        TouchEventSpec(
                            downTime,
                            SystemClock.uptimeMillis(),
                            MotionEvent.ACTION_UP,
                            segment.endX,
                            segment.endY
                        )
                    sendTouch(target, spec)
                }
            }
        synchronized(swipeLock) {
            pendingSwipeRunnables.add(upRunnable)
        }
        mainHandler.postDelayed(upRunnable, (SWIPE_STEPS + 1) * stepMs)
    }

    private companion object {
        const val TAP_DURATION_MS = 16L
        const val SWIPE_STEPS = 5
        const val SWIPE_STEP_MS = 10L
    }
}

internal data class TouchEventSpec(val downTime: Long, val eventTime: Long, val action: Int, val x: Float, val y: Float)

/**
 * Pure JVM-testable continuous touch drag state machine for browser scrolling.
 * Emits a single `ACTION_DOWN` followed by uninterrupted `ACTION_MOVE` events (re-anchoring cleanly
 * with `ACTION_UP` -> `ACTION_DOWN` only when approaching viewport edges) so `WebView` preserves
 * touch slop, nested scroll containers, and scrollbar visibility without `ACTION_CANCEL` churn.
 */
internal class ContinuousScrollGestureMachine {
    private var active: Boolean = false
    private var downTime: Long = 0L
    private var currentX: Float = 0f
    private var currentY: Float = 0f

    fun isActive(): Boolean = active

    @Suppress("LongParameterList")
    fun onScrollDelta(
        anchorX: Float,
        anchorY: Float,
        deltaX: Float,
        deltaY: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        nowMs: Long
    ): List<TouchEventSpec> {
        val valid = anchorX.isFinite() && anchorY.isFinite() && deltaX.isFinite() && deltaY.isFinite()
        if (!valid || (deltaX == 0f && deltaY == 0f)) return emptyList()
        val width = viewportWidth.coerceAtLeast(1f)
        val height = viewportHeight.coerceAtLeast(1f)
        val safeAnchorX = anchorX.coerceIn(0f, width)
        val safeAnchorY = anchorY.coerceIn(0f, height)
        val events = mutableListOf<TouchEventSpec>()
        if (!active) {
            startStroke(events, safeAnchorX, safeAnchorY, nowMs)
        } else if (needsReanchor(currentX + deltaX, currentY + deltaY, deltaX, deltaY, width, height)) {
            events.add(TouchEventSpec(downTime, nowMs, MotionEvent.ACTION_UP, currentX, currentY))
            startStroke(events, safeAnchorX, safeAnchorY, nowMs)
        }
        currentX = (currentX + deltaX).coerceIn(0f, width)
        currentY = (currentY + deltaY).coerceIn(0f, height)
        events.add(TouchEventSpec(downTime, nowMs, MotionEvent.ACTION_MOVE, currentX, currentY))
        return events
    }

    fun finishGesture(nowMs: Long, cancel: Boolean = false): TouchEventSpec? {
        if (!active) return null
        active = false
        val action = if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
        return TouchEventSpec(downTime, nowMs, action, currentX, currentY)
    }

    private fun startStroke(events: MutableList<TouchEventSpec>, x: Float, y: Float, nowMs: Long) {
        active = true
        downTime = nowMs
        currentX = x
        currentY = y
        events.add(TouchEventSpec(downTime, nowMs, MotionEvent.ACTION_DOWN, x, y))
    }

    @Suppress("LongParameterList")
    private fun needsReanchor(
        nextX: Float,
        nextY: Float,
        deltaX: Float,
        deltaY: Float,
        width: Float,
        height: Float
    ): Boolean {
        val marginX = minOf(SAFE_DRAG_MARGIN_PX, width * EDGE_MARGIN_RATIO)
        val marginY = minOf(SAFE_DRAG_MARGIN_PX, height * EDGE_MARGIN_RATIO)
        val hitLeft = deltaX < 0f && nextX <= marginX
        val hitRight = deltaX > 0f && nextX >= width - marginX
        val hitTop = deltaY < 0f && nextY <= marginY
        val hitBottom = deltaY > 0f && nextY >= height - marginY
        return hitLeft || hitRight || hitTop || hitBottom
    }

    internal companion object {
        const val SAFE_DRAG_MARGIN_PX = 24f
        const val EDGE_MARGIN_RATIO = 0.15f
        const val SCROLL_IDLE_END_MS = 140L
    }
}

private fun sendTouch(target: FrameLayout, spec: TouchEventSpec) {
    val event = MotionEvent.obtain(spec.downTime, spec.eventTime, spec.action, spec.x, spec.y, 0)
    event.source = InputDevice.SOURCE_TOUCHSCREEN
    try {
        target.dispatchTouchEvent(event)
    } finally {
        event.recycle()
    }
}

private fun applyInitialWindowLayout(window: android.view.Window?, metrics: android.util.DisplayMetrics) {
    if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
        window?.setLayout(metrics.widthPixels, metrics.heightPixels)
    } else {
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }
}

private const val PRESENTATION_LOG_TAG = "CarWebPresentation"

private fun matchParentLayout(): ViewGroup.LayoutParams =
    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

private fun matchParentFrameLayout(): FrameLayout.LayoutParams =
    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

private fun enableThirdPartyCookiesOn(target: WebView) {
    try {
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(target, true)
    } catch (error: IllegalStateException) {
        Log.w(PRESENTATION_LOG_TAG, "Unable to enable third-party cookies in current runtime", error)
    } catch (error: UnsupportedOperationException) {
        Log.w(PRESENTATION_LOG_TAG, "Unable to enable third-party cookies in current runtime", error)
    } catch (error: SecurityException) {
        Log.w(PRESENTATION_LOG_TAG, "Unable to enable third-party cookies in current runtime", error)
    }
}

@Suppress("LongParameterList")
private fun detectBrowserStreamForRequest(
    urlString: String,
    request: WebResourceRequest?,
    pageTitle: String,
    fallbackReferer: String,
    fallbackUserAgent: String,
    skipAdBlockCheck: Boolean
): BrowserDetectedStream? {
    val headers = request?.requestHeaders
    val userAgent = findHeaderIgnoreCase(headers, "User-Agent").ifBlank { fallbackUserAgent }
    val referer = findHeaderIgnoreCase(headers, "Referer").ifBlank { fallbackReferer }
    val origin = findHeaderIgnoreCase(headers, "Origin")
    val cookie = runCatching { CookieManager.getInstance().getCookie(urlString) }.getOrNull().orEmpty()
    return BrowserStreamDetector.detect(
        rawUrl = urlString,
        pageTitle = pageTitle,
        userAgent = userAgent,
        referer = referer,
        origin = origin,
        cookie = cookie,
        skipAdBlockCheck = skipAdBlockCheck
    )
}

private fun findHeaderIgnoreCase(headers: Map<String, String>?, name: String): String =
    headers?.entries?.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value.orEmpty()

private fun pausePooledWebViews(pool: BrowserWebViewPool) {
    pool.allViews().forEach { view ->
        view.evaluateJavascript(WebMediaBridge.buildCommandScript(BrowserMediaCommand.Pause), null)
        view.onPause()
    }
}

private class StreamSnifferJsReceiver(
    private val onDetected: (String?, String?, Boolean) -> Unit,
    private val onSubtitleDetected: (String?, String?, String?, String?, Boolean) -> Unit
) {
    @JavascriptInterface
    fun onStreamDetected(url: String?, mimeHint: String?, isMaster: Boolean) {
        onDetected(url, mimeHint, isMaster)
    }

    @JavascriptInterface
    fun onSubtitleDetected(url: String?, mimeHint: String?, language: String?, label: String?, isDefault: Boolean) {
        onSubtitleDetected(url, mimeHint, language, label, isDefault)
    }
}

private fun runOnMain(mainHandler: Handler, block: () -> Unit) {
    if (Looper.myLooper() == Looper.getMainLooper()) {
        block()
    } else {
        mainHandler.post(block)
    }
}
