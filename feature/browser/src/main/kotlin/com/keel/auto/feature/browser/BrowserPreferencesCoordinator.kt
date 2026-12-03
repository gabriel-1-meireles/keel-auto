package com.keel.auto.feature.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Thread-safe coordinator encapsulating preference, history, allowlist, and per-site override
 * persistence and hydration merging for [OffscreenBrowserController].
 */
@Suppress("TooManyFunctions")
internal class BrowserPreferencesCoordinator(
    private val preferencesStore: BrowserPreferencesStore,
    private val uiState: MutableStateFlow<BrowserUiState>,
    private val isHydrationPending: () -> Boolean,
    private val lock: Any = Any()
) {

    @Volatile
    private var urlMutated = false

    @Volatile
    private var historyMutated = false

    @Volatile
    private var textZoomMutated = false

    @Volatile
    private var desktopModeMutated = false

    @Volatile
    private var adBlockMutated = false

    @Volatile
    private var cookieBannerMutated = false

    @Volatile
    private var backgroundAudioMutated = false

    @Volatile
    private var ecoModeMutated = false

    @Volatile
    private var allowlistMutated = false

    @Volatile
    private var siteOverridesMutated = false

    @Volatile
    private var searchEngineMutated = false

    fun wasUrlMutated(): Boolean = urlMutated

    fun wasDesktopModeMutated(): Boolean = desktopModeMutated

    fun recordDirectLoad(sanitizedUrl: String, activeTabId: String, summaries: List<BrowserTabSummary>) {
        synchronized(lock) {
            urlMutated = true
            val isPrivate = uiState.value.isPrivateMode
            val updatedHistory =
                if (isPrivate) {
                    uiState.value.history
                } else {
                    val baseHistory = loadBaseHistoryUnlocked()
                    historyMutated = true
                    runPrefsSafely("save lastUrl", null) { preferencesStore.saveLastUrl(sanitizedUrl) }
                    recordHistoryEntry(
                        store = preferencesStore,
                        currentHistory = baseHistory,
                        url = sanitizedUrl,
                        title = "",
                        visitedAtMs = System.currentTimeMillis()
                    )
                }
            uiState.update {
                it.copy(
                    currentUrl = sanitizedUrl,
                    isLoading = true,
                    loadProgress = 10,
                    isSpeedDialVisible = false,
                    errorMessage = null,
                    activeInputRequest = null,
                    detectedStream = null,
                    history = updatedHistory,
                    activeTabId = activeTabId,
                    tabs = summaries
                )
            }
        }
    }

    fun applyActivePageUpdate(
        safeUrl: String?,
        snapshot: WebPageStateSnapshot,
        updatedTab: BrowserTabRecord,
        summaries: List<BrowserTabSummary>
    ) {
        synchronized(lock) {
            val current = uiState.value
            val nextUrl = safeUrl ?: current.currentUrl
            val isPrivate = current.isPrivateMode
            if (safeUrl != null && !isPrivate) {
                urlMutated = true
                if (safeUrl != current.currentUrl) {
                    runPrefsSafely("save lastUrl", null) { preferencesStore.saveLastUrl(safeUrl) }
                }
            }
            val nextHistory = resolveUpdatedHistoryUnlocked(safeUrl, snapshot, isPrivate, current.history)
            uiState.update {
                it.copy(
                    currentUrl = nextUrl,
                    pageTitle = updatedTab.title,
                    isLoading = snapshot.isLoading,
                    loadProgress = snapshot.loadProgress,
                    canGoBack = snapshot.canGoBack,
                    canGoForward = snapshot.canGoForward,
                    isSpeedDialVisible = snapshot.isSpeedDial,
                    errorMessage = snapshot.error,
                    detectedStream = updatedTab.detectedStream,
                    history = nextHistory,
                    tabs = summaries
                )
            }
        }
    }

    fun setTextZoom(percent: Int): Int {
        val clamped = percent.coerceIn(BrowserUiState.MIN_TEXT_ZOOM, BrowserUiState.MAX_TEXT_ZOOM)
        synchronized(lock) {
            textZoomMutated = true
            runPrefsSafely("save textZoom", clamped) { preferencesStore.saveTextZoom(clamped) }
            uiState.update { it.copy(textZoom = clamped) }
        }
        return clamped
    }

    fun setDesktopMode(enabled: Boolean) {
        synchronized(lock) {
            desktopModeMutated = true
            runPrefsSafely("save desktopMode", Unit) { preferencesStore.saveDesktopMode(enabled) }
            uiState.update { it.copy(isDesktopMode = enabled) }
        }
    }

    fun toggleDesktopMode(): Boolean = synchronized(lock) {
        desktopModeMutated = true
        val updated = !uiState.value.isDesktopMode
        runPrefsSafely("save desktopMode", Unit) { preferencesStore.saveDesktopMode(updated) }
        uiState.update { it.copy(isDesktopMode = updated) }
        updated
    }

    fun setAdBlockEnabled(enabled: Boolean) {
        synchronized(lock) {
            adBlockMutated = true
            runPrefsSafely("save adBlock", Unit) { preferencesStore.saveAdBlockEnabled(enabled) }
            uiState.update { it.copy(isAdBlockEnabled = enabled) }
        }
    }

    fun toggleAdBlock(): Boolean = synchronized(lock) {
        adBlockMutated = true
        val updated = !uiState.value.isAdBlockEnabled
        runPrefsSafely("save adBlock", Unit) { preferencesStore.saveAdBlockEnabled(updated) }
        uiState.update { it.copy(isAdBlockEnabled = updated) }
        updated
    }

    fun setCookieBannerBlockEnabled(enabled: Boolean) {
        synchronized(lock) {
            cookieBannerMutated = true
            runPrefsSafely("save cookieBanner", Unit) { preferencesStore.saveCookieBannerBlockEnabled(enabled) }
            uiState.update { it.copy(isCookieBannerBlockEnabled = enabled) }
        }
    }

    fun setBackgroundAudioEnabled(enabled: Boolean) {
        synchronized(lock) {
            backgroundAudioMutated = true
            runPrefsSafely("save backgroundAudio", Unit) { preferencesStore.saveBackgroundAudioEnabled(enabled) }
            uiState.update { it.copy(isBackgroundAudioEnabled = enabled) }
        }
    }

    fun setEcoModeEnabled(enabled: Boolean) {
        synchronized(lock) {
            ecoModeMutated = true
            runPrefsSafely("save ecoMode", Unit) { preferencesStore.saveEcoModeEnabled(enabled) }
            uiState.update { it.copy(isEcoModeEnabled = enabled) }
        }
    }

    fun toggleEcoMode(): Boolean = synchronized(lock) {
        ecoModeMutated = true
        val updated = !uiState.value.isEcoModeEnabled
        runPrefsSafely("save ecoMode", Unit) { preferencesStore.saveEcoModeEnabled(updated) }
        uiState.update { it.copy(isEcoModeEnabled = updated) }
        updated
    }

    fun toggleHostAllowlist(host: String): Set<String> = synchronized(lock) {
        allowlistMutated = true
        val current = uiState.value.adBlockAllowlist
        val next = if (host in current) current - host else current + host
        val saved = runPrefsSafely("save allowlist", next) { preferencesStore.saveAdBlockAllowlist(next) }
        uiState.update { it.copy(adBlockAllowlist = saved) }
        saved
    }

    fun saveSiteOverride(entry: BrowserSiteOverride) {
        synchronized(lock) {
            siteOverridesMutated = true
            val next = uiState.value.siteOverrides + (entry.host to entry)
            val saved = runPrefsSafely("save site overrides", next) { preferencesStore.saveSiteOverrides(next) }
            uiState.update { it.copy(siteOverrides = saved) }
        }
    }

    fun removeSiteOverride(host: String): Boolean {
        var removed = false
        synchronized(lock) {
            siteOverridesMutated = true
            val current = uiState.value.siteOverrides
            if (host in current) {
                val next = current - host
                val saved = runPrefsSafely("save site overrides", next) { preferencesStore.saveSiteOverrides(next) }
                uiState.update { it.copy(siteOverrides = saved) }
                removed = true
            }
        }
        return removed
    }

    fun setSearchEngine(engine: BrowserSearchEngine) {
        synchronized(lock) {
            searchEngineMutated = true
            runPrefsSafely("save searchEngine", Unit) { preferencesStore.saveSearchEngine(engine) }
            uiState.update { it.copy(searchEngine = engine) }
        }
    }

    fun clearHistory() {
        synchronized(lock) {
            historyMutated = true
            runPrefsSafely("clear history", Unit) { preferencesStore.clearHistory() }
            uiState.update { it.copy(history = emptyList()) }
        }
    }

    fun applyHydrated(initial: BrowserUiState, isReleased: () -> Boolean, onComplete: () -> Unit): BrowserUiState {
        var hydratedSnapshot = initial
        synchronized(lock) {
            if (!isReleased()) {
                uiState.update { current -> mergeHydrated(current, initial).also { hydratedSnapshot = it } }
            }
            onComplete()
        }
        return hydratedSnapshot
    }

    private fun mergeHydrated(current: BrowserUiState, initial: BrowserUiState): BrowserUiState {
        val step1 = mergeCorePrefs(current, initial)
        return mergeExtendedPrefs(step1, initial)
    }

    private fun mergeCorePrefs(current: BrowserUiState, initial: BrowserUiState): BrowserUiState = current.copy(
        currentUrl = if (urlMutated) current.currentUrl else initial.currentUrl,
        textZoom = if (textZoomMutated) current.textZoom else initial.textZoom,
        isDesktopMode = if (desktopModeMutated) current.isDesktopMode else initial.isDesktopMode,
        isAdBlockEnabled = if (adBlockMutated) current.isAdBlockEnabled else initial.isAdBlockEnabled,
        searchEngine = if (searchEngineMutated) current.searchEngine else initial.searchEngine,
        history = if (historyMutated) current.history else initial.history
    )

    private fun mergeExtendedPrefs(current: BrowserUiState, initial: BrowserUiState): BrowserUiState {
        val cookieEnabled =
            if (cookieBannerMutated) current.isCookieBannerBlockEnabled else initial.isCookieBannerBlockEnabled
        val bgAudio =
            if (backgroundAudioMutated) current.isBackgroundAudioEnabled else initial.isBackgroundAudioEnabled
        val ecoMode =
            if (ecoModeMutated) current.isEcoModeEnabled else initial.isEcoModeEnabled
        return current.copy(
            isCookieBannerBlockEnabled = cookieEnabled,
            isBackgroundAudioEnabled = bgAudio,
            isEcoModeEnabled = ecoMode,
            adBlockAllowlist = if (allowlistMutated) current.adBlockAllowlist else initial.adBlockAllowlist,
            siteOverrides = if (siteOverridesMutated) current.siteOverrides else initial.siteOverrides
        )
    }

    private fun resolveUpdatedHistoryUnlocked(
        safeUrl: String?,
        snapshot: WebPageStateSnapshot,
        isPrivate: Boolean,
        fallbackHistory: List<BrowserHistoryEntry>
    ): List<BrowserHistoryEntry> {
        val shouldRecord = safeUrl != null && snapshot.error == null && !isPrivate
        return if (shouldRecord) {
            val baseHistory = loadBaseHistoryUnlocked()
            historyMutated = true
            updateHistoryForNavigation(
                store = preferencesStore,
                currentHistory = baseHistory,
                url = safeUrl!!,
                title = snapshot.title,
                visitedAtMs = System.currentTimeMillis()
            )
        } else {
            fallbackHistory
        }
    }

    private fun loadBaseHistoryUnlocked(): List<BrowserHistoryEntry> = if (isHydrationPending() && !historyMutated) {
        runPrefsSafely("read history", emptyList()) { preferencesStore.loadPreferences().history }
    } else {
        uiState.value.history
    }
}
