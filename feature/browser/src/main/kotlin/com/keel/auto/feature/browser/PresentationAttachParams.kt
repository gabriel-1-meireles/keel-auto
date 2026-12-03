package com.keel.auto.feature.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal data class PresentationAttachParams(
    val context: Context,
    val display: Display,
    val generation: Long,
    val attachGeneration: AtomicLong,
    val released: AtomicBoolean,
    val lock: Any,
    val webViewPool: BrowserWebViewPool,
    val uiState: MutableStateFlow<BrowserUiState>,
    val getPresentation: () -> CarWebPresentation?,
    val setPresentation: (CarWebPresentation?) -> Unit,
    val callbacks: CarWebPresentationCallbacks,
    val buildSpeedDialHtml: (BrowserUiState) -> String
)

internal fun attachPresentationOnMain(mainHandler: Handler, params: PresentationAttachParams) {
    dispatchOnMain(mainHandler) {
        if (!params.released.get() && params.attachGeneration.get() == params.generation) {
            val initialSnapshot = params.uiState.value
            val created =
                CarWebPresentation(
                    outerContext = params.context,
                    display = params.display,
                    webViewPool = params.webViewPool,
                    callbacks = params.callbacks,
                    initialDarkMode = initialSnapshot.isCarDarkMode
                )
            val committed =
                synchronized(params.lock) {
                    val stillCurrent =
                        !params.released.get() && params.attachGeneration.get() == params.generation
                    if (stillCurrent) {
                        params.getPresentation()?.dismissPreservingSession(keepBackgroundAudio = true)
                        params.setPresentation(created)
                    }
                    stillCurrent
                }
            if (committed) {
                val snapshot = params.uiState.value
                val effective = resolveEffectiveForState(snapshot)
                created.show()
                created.setCarDarkMode(snapshot.isCarDarkMode)
                created.setAdBlockAllowlist(snapshot.adBlockAllowlist)
                created.setTextZoom(effective.textZoom)
                created.setDesktopMode(effective.isDesktopMode, reloadIfChanged = false)
                created.setAdBlockEnabled(effective.isAdBlockEnabled)
                created.setCookieBannerBlockEnabled(effective.isCookieBannerBlockEnabled)
                val dialHtml = if (snapshot.isSpeedDialVisible) params.buildSpeedDialHtml(snapshot) else null
                created.activateTab(
                    tabId = snapshot.activeTabId,
                    fallbackUrl = snapshot.currentUrl,
                    speedDialHtml = dialHtml
                )
            } else {
                created.dismissPreservingSession(keepBackgroundAudio = true)
            }
        }
    }
}

internal fun resolveEffectiveForState(state: BrowserUiState): EffectiveSiteSettings =
    BrowserSiteSettingsResolver.resolve(
        url = if (state.isSpeedDialVisible) null else state.currentUrl,
        globalDesktopMode = state.isDesktopMode,
        globalTextZoom = state.textZoom,
        globalAdBlockEnabled = state.isAdBlockEnabled,
        globalCookieBannerBlockEnabled = state.isCookieBannerBlockEnabled,
        overrides = state.siteOverrides,
        adBlockAllowlist = state.adBlockAllowlist
    )

internal fun dispatchOnMain(mainHandler: Handler, block: () -> Unit) {
    if (Looper.myLooper() == Looper.getMainLooper()) {
        block()
    } else {
        mainHandler.post(block)
    }
}

internal fun generateBookmarkId(safeUrl: String, existing: List<BrowserBookmark>): String {
    val base = "bm_${safeUrl.hashCode().toUInt().toString(16)}"
    var candidate = base
    var suffix = 1
    while (existing.any { it.id == candidate && it.url != safeUrl }) {
        candidate = "${base}_$suffix"
        suffix += 1
    }
    return candidate
}

internal fun persistBookmarks(
    bookmarksStore: BrowserBookmarksStore,
    bookmarks: List<BrowserBookmark>
): List<BrowserBookmark> = try {
    bookmarksStore.saveBookmarks(bookmarks)
} catch (error: IllegalStateException) {
    Log.w("OffscreenBrowserCtrl", "Unable to persist bookmarks store; keeping in-memory update", error)
    bookmarks
} catch (error: SecurityException) {
    Log.w("OffscreenBrowserCtrl", "Unable to persist bookmarks store; keeping in-memory update", error)
    bookmarks
}

internal fun loadInitialBookmarksFromStore(bookmarksStore: BrowserBookmarksStore): List<BrowserBookmark> = try {
    bookmarksStore.getBookmarks()
} catch (error: IllegalStateException) {
    Log.w("OffscreenBrowserCtrl", "Unable to read bookmarks store; using defaults", error)
    BrowserUiState.DEFAULT_BOOKMARKS
} catch (error: SecurityException) {
    Log.w("OffscreenBrowserCtrl", "Unable to read bookmarks store; using defaults", error)
    BrowserUiState.DEFAULT_BOOKMARKS
} catch (error: ClassCastException) {
    Log.w("OffscreenBrowserCtrl", "Corrupted bookmarks store entry; using defaults", error)
    BrowserUiState.DEFAULT_BOOKMARKS
}

internal fun loadInitialUiState(
    bookmarksStore: BrowserBookmarksStore,
    preferencesStore: BrowserPreferencesStore
): BrowserUiState {
    val bookmarks = loadInitialBookmarksFromStore(bookmarksStore)
    val prefs = runPrefsSafely("read", BrowserPreferences()) { preferencesStore.loadPreferences() }
    return BrowserUiState(
        currentUrl = prefs.lastUrl,
        bookmarks = bookmarks,
        textZoom = prefs.textZoom,
        isDesktopMode = prefs.isDesktopMode,
        isAdBlockEnabled = prefs.isAdBlockEnabled,
        isCookieBannerBlockEnabled = prefs.isCookieBannerBlockEnabled,
        isBackgroundAudioEnabled = prefs.isBackgroundAudioEnabled,
        isEcoModeEnabled = prefs.isEcoModeEnabled,
        adBlockAllowlist = prefs.adBlockAllowlist,
        siteOverrides = prefs.siteOverrides,
        searchEngine = prefs.searchEngine,
        history = prefs.history,
        tabs =
        listOf(
            BrowserTabSummary(
                id = BrowserUiState.DEFAULT_TAB_ID,
                title = "",
                url = prefs.lastUrl,
                isActive = true,
                isSpeedDial = false
            )
        )
    )
}

internal fun recordHistoryEntry(
    store: BrowserPreferencesStore,
    currentHistory: List<BrowserHistoryEntry>,
    url: String,
    title: String,
    visitedAtMs: Long
): List<BrowserHistoryEntry> {
    val safeUrl = BrowserUrlValidator.sanitizeUrl(url) ?: return currentHistory
    val combined =
        listOf(BrowserHistoryEntry(safeUrl, title.trim(), visitedAtMs)) +
            currentHistory.filterNot { it.url == safeUrl }
    val fallback = combined.take(BrowserUiState.MAX_HISTORY_ENTRIES)
    return runPrefsSafely("record history", fallback) {
        store.recordVisit(currentHistory, safeUrl, title, visitedAtMs)
    }
}

internal fun updateHistoryForNavigation(
    store: BrowserPreferencesStore,
    currentHistory: List<BrowserHistoryEntry>,
    url: String,
    title: String,
    visitedAtMs: Long
): List<BrowserHistoryEntry> {
    val safeUrl = BrowserUrlValidator.sanitizeUrl(url) ?: return currentHistory
    val cleanTitle = title.trim()
    val top = currentHistory.firstOrNull()
    val sameTopPage = top != null && top.url.trimEnd('/') == safeUrl.trimEnd('/')
    return if (sameTopPage) {
        if (cleanTitle.isNotEmpty() && top.title != cleanTitle) {
            val updated = listOf(top.copy(url = safeUrl, title = cleanTitle)) + currentHistory.drop(1)
            runPrefsSafely("save history", updated) { store.saveHistory(updated) }
        } else {
            currentHistory
        }
    } else {
        recordHistoryEntry(store, currentHistory, safeUrl, cleanTitle, visitedAtMs)
    }
}

internal inline fun <T> runPrefsSafely(action: String, fallback: T, block: () -> T): T = try {
    block()
} catch (error: IllegalStateException) {
    Log.w("OffscreenBrowserCtrl", "Unable to $action preferences store; using fallback", error)
    fallback
} catch (error: SecurityException) {
    Log.w("OffscreenBrowserCtrl", "Unable to $action preferences store; using fallback", error)
    fallback
} catch (error: ClassCastException) {
    Log.w("OffscreenBrowserCtrl", "Corrupted preferences store entry ($action); using fallback", error)
    fallback
}

internal fun applyTabRecordToUiState(
    uiState: MutableStateFlow<BrowserUiState>,
    tabManager: BrowserTabManager,
    activeTab: BrowserTabRecord
) {
    uiState.update {
        it.copy(
            currentUrl = activeTab.url,
            pageTitle = activeTab.title,
            isLoading = activeTab.isLoading,
            loadProgress = activeTab.loadProgress,
            canGoBack = activeTab.canGoBack,
            canGoForward = activeTab.canGoForward,
            isSpeedDialVisible = activeTab.isSpeedDial,
            errorMessage = activeTab.errorMessage,
            detectedStream = activeTab.detectedStream,
            activeInputRequest = null,
            activeTabId = activeTab.id,
            tabs = tabManager.summaries()
        )
    }
}
