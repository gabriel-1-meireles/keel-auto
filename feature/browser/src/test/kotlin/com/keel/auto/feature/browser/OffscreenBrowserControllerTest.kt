package com.keel.auto.feature.browser

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [OffscreenBrowserController] bookmark management (`addCurrentPageAsBookmark`,
 * `addBookmark`, `removeBookmark`) and `setTextZoom` clamping (`75..175`).
 *
 * @invariant INV-BRW-01 Browser URLs and bookmarks allow only http/https schemes and clamp text zoom.
 */
class OffscreenBrowserControllerTest {
    @Test
    fun addBookmarkSanitizesUrlsDeduplicatesBySafeUrlAndUpdatesUiState() {
        val controller = createJvmSafeController()

        // Unsafe or invalid URLs are rejected without mutating bookmarks.
        val beforeCount = controller.uiState.value.bookmarks.size
        assertFalse(controller.addBookmark("XSS", "javascript:alert(1)"))
        assertFalse(controller.addBookmark("Local", "file:///etc/passwd"))
        assertFalse(controller.addBookmark("Empty", "   "))
        assertEquals(beforeCount, controller.uiState.value.bookmarks.size)

        // Bare domain normalizes to https:// and blank title falls back to safeUrl.
        assertTrue(controller.addBookmark("  ", "docs.example.org"))
        val added = controller.uiState.value.bookmarks.last()
        assertEquals("https://docs.example.org", added.url)
        assertEquals("https://docs.example.org", added.title)
        assertEquals(beforeCount + 1, controller.uiState.value.bookmarks.size)

        // Re-adding the same URL updates its title without creating a duplicate bookmark.
        assertTrue(controller.addBookmark("Example Docs", "https://docs.example.org"))
        val docsEntries = controller.uiState.value.bookmarks.filter { it.url == "https://docs.example.org" }
        assertEquals(1, docsEntries.size)
        assertEquals(added.id, docsEntries.single().id)
        assertEquals("Example Docs", docsEntries.single().title)
    }

    @Test
    fun addCurrentPageAsBookmarkSavesActivePageTitleAndFallsBackToUrl() {
        val controller = createJvmSafeController()

        setUiState(
            controller,
            controller.uiState.value.copy(
                currentUrl = "https://news.example.org/tech",
                pageTitle = "Tech News"
            )
        )
        assertTrue(controller.addCurrentPageAsBookmark())
        val savedWithTitle = controller.uiState.value.bookmarks.last()
        assertEquals("Tech News", savedWithTitle.title)
        assertEquals("https://news.example.org/tech", savedWithTitle.url)

        setUiState(
            controller,
            controller.uiState.value.copy(
                currentUrl = "https://radio.example.org",
                pageTitle = "   "
            )
        )
        assertTrue(controller.addCurrentPageAsBookmark())
        val savedFallback = controller.uiState.value.bookmarks.last()
        assertEquals("https://radio.example.org", savedFallback.title)
        assertEquals("https://radio.example.org", savedFallback.url)
    }

    @Test
    fun removeBookmarkDeletesMatchingEntryAndIgnoresMissingOrBlankIds() {
        val controller = createJvmSafeController()

        assertTrue(controller.addBookmark("Custom", "https://custom.example.org"))
        val added = controller.uiState.value.bookmarks.first { it.url == "https://custom.example.org" }

        assertFalse(controller.removeBookmark("   "))
        assertFalse(controller.removeBookmark("does-not-exist"))

        assertTrue(controller.removeBookmark(" ${added.id} "))
        assertTrue(controller.uiState.value.bookmarks.none { it.id == added.id })
    }

    @Test
    fun setTextZoomClampsBetween75And175() {
        assertEquals(100, BrowserUiState.DEFAULT_TEXT_ZOOM)
        assertEquals(75, BrowserUiState.MIN_TEXT_ZOOM)
        assertEquals(175, BrowserUiState.MAX_TEXT_ZOOM)

        val controller = createJvmSafeController()
        assertEquals(100, controller.uiState.value.textZoom)

        controller.setTextZoom(10)
        assertEquals(75, controller.uiState.value.textZoom)

        controller.setTextZoom(75)
        assertEquals(75, controller.uiState.value.textZoom)

        controller.setTextZoom(125)
        assertEquals(125, controller.uiState.value.textZoom)

        controller.setTextZoom(175)
        assertEquals(175, controller.uiState.value.textZoom)

        controller.setTextZoom(350)
        assertEquals(175, controller.uiState.value.textZoom)
    }

    @Test
    fun setAndToggleDesktopModeUpdatesUiStateAndPersistsPreference() {
        val prefs = InMemorySharedPreferences()
        val controller = createJvmSafeController(prefs)

        assertFalse(controller.uiState.value.isDesktopMode)
        controller.setDesktopMode(true)
        assertTrue(controller.uiState.value.isDesktopMode)

        controller.toggleDesktopMode()
        assertFalse(controller.uiState.value.isDesktopMode)

        controller.toggleDesktopMode()
        assertTrue(controller.uiState.value.isDesktopMode)

        val restored = createJvmSafeController(prefs)
        assertTrue(restored.uiState.value.isDesktopMode)
    }

    @Test
    fun setAndToggleAdBlockUpdatesUiStateAndPersistsPreference() {
        val prefs = InMemorySharedPreferences()
        val controller = createJvmSafeController(prefs)

        assertTrue(controller.uiState.value.isAdBlockEnabled)
        controller.toggleAdBlock()
        assertFalse(controller.uiState.value.isAdBlockEnabled)

        controller.setAdBlockEnabled(true)
        assertTrue(controller.uiState.value.isAdBlockEnabled)

        controller.setAdBlockEnabled(false)
        val restored = createJvmSafeController(prefs)
        assertFalse(restored.uiState.value.isAdBlockEnabled)
    }

    @Test
    fun setSearchEngineRoutesLoadUrlOrSearchAndPersistsEngine() {
        val prefs = InMemorySharedPreferences()
        val controller = createJvmSafeController(prefs)

        controller.setSearchEngine(BrowserSearchEngine.DUCKDUCKGO)
        assertEquals(BrowserSearchEngine.DUCKDUCKGO, controller.uiState.value.searchEngine)
        assertTrue(controller.loadUrlOrSearch("fermata android auto"))
        assertEquals("https://duckduckgo.com/?q=fermata+android+auto", controller.uiState.value.currentUrl)

        controller.setSearchEngine(BrowserSearchEngine.BING)
        assertTrue(controller.loadUrlOrSearch("keel auto"))
        assertEquals("https://www.bing.com/search?q=keel+auto", controller.uiState.value.currentUrl)

        val restored = createJvmSafeController(prefs)
        assertEquals(BrowserSearchEngine.BING, restored.uiState.value.searchEngine)
        assertEquals("https://www.bing.com/search?q=keel+auto", restored.uiState.value.currentUrl)
    }

    @Test
    fun loadUrlRecordsUniqueCappedHistoryAndClearHistoryClearsStateAndStore() {
        val prefs = InMemorySharedPreferences()
        val controller = createJvmSafeController(prefs)

        for (i in 1..35) {
            assertTrue(controller.loadUrl("https://page-$i.example.org"))
        }
        assertEquals(BrowserUiState.MAX_HISTORY_ENTRIES, controller.uiState.value.history.size)
        assertEquals("https://page-35.example.org", controller.uiState.value.history.first().url)
        assertEquals("https://page-6.example.org", controller.uiState.value.history.last().url)

        // Revisiting deduplicates and moves to front
        assertTrue(controller.loadUrl("https://page-12.example.org"))
        assertEquals("https://page-12.example.org", controller.uiState.value.history.first().url)
        assertEquals(BrowserUiState.MAX_HISTORY_ENTRIES, controller.uiState.value.history.size)

        val restored = createJvmSafeController(prefs)
        assertEquals(controller.uiState.value.history, restored.uiState.value.history)

        restored.clearHistory()
        assertTrue(restored.uiState.value.history.isEmpty())
        assertTrue(createJvmSafeController(prefs).uiState.value.history.isEmpty())
    }

    @Test
    fun allPreferencesAndLastSessionUrlRestoreInControllerInit() {
        val prefs = InMemorySharedPreferences()
        val controller = createJvmSafeController(prefs)

        controller.setTextZoom(140)
        controller.setDesktopMode(true)
        controller.setAdBlockEnabled(false)
        controller.setSearchEngine(BrowserSearchEngine.DUCKDUCKGO)
        assertTrue(controller.loadUrl("https://pt.wikipedia.org/wiki/Android_Auto"))

        val restored = createJvmSafeController(prefs)
        val state = restored.uiState.value
        assertEquals(140, state.textZoom)
        assertTrue(state.isDesktopMode)
        assertFalse(state.isAdBlockEnabled)
        assertEquals(BrowserSearchEngine.DUCKDUCKGO, state.searchEngine)
        assertEquals("https://pt.wikipedia.org/wiki/Android_Auto", state.currentUrl)
        assertEquals(1, state.history.size)
    }

    private fun createJvmSafeController(prefs: SharedPreferences? = null): OffscreenBrowserController {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafeInstance = unsafeField.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val controller =
            allocateMethod.invoke(unsafeInstance, OffscreenBrowserController::class.java) as OffscreenBrowserController

        val context = createPureJvmContext(prefs)
        val store = BrowserBookmarksStore(context)
        val prefsStore = BrowserPreferencesStore(context)
        val loadedPrefs = prefsStore.loadPreferences()
        val uiStateFlow =
            MutableStateFlow(
                BrowserUiState(
                    currentUrl = loadedPrefs.lastUrl,
                    bookmarks = store.getBookmarks(),
                    textZoom = loadedPrefs.textZoom,
                    isDesktopMode = loadedPrefs.isDesktopMode,
                    isAdBlockEnabled = loadedPrefs.isAdBlockEnabled,
                    searchEngine = loadedPrefs.searchEngine,
                    history = loadedPrefs.history
                )
            )

        setField(controller, "appContext", context)
        setField(controller, "displayManager", null)
        setField(controller, "bookmarksStore", store)
        setField(controller, "preferencesStore", prefsStore)
        setField(controller, "lock", Any())
        setField(controller, "bookmarkLock", Any())
        setField(controller, "prefsLock", Any())
        setField(controller, "attachGeneration", AtomicLong(0L))
        setField(controller, "released", AtomicBoolean(false))
        setField(controller, "_uiState", uiStateFlow)
        setField(controller, "uiState", uiStateFlow.asStateFlow())
        setField(controller, "_displayWidth", OffscreenBrowserController.DEFAULT_WIDTH)
        setField(controller, "_displayHeight", OffscreenBrowserController.DEFAULT_HEIGHT)
        setField(controller, "presentation", null)
        return controller
    }

    @Suppress("UNCHECKED_CAST")
    private fun setUiState(controller: OffscreenBrowserController, next: BrowserUiState) {
        val field = OffscreenBrowserController::class.java.getDeclaredField("_uiState")
        field.isAccessible = true
        val flow = field.get(controller) as MutableStateFlow<BrowserUiState>
        flow.update { next }
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val field = target::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }

    private fun createPureJvmContext(prefs: SharedPreferences? = null): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences? = prefs

        override fun getSystemService(name: String): Any? = null
    }
}
