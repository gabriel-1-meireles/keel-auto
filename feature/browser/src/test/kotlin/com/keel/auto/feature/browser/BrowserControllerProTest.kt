package com.keel.auto.feature.browser

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM controller tests for Wave 1-4 capabilities in [OffscreenBrowserController]:
 * multi-tab lifecycle, Speed Dial, private mode, per-site overrides, allowlist,
 * cookie-banner/background-audio preferences, bookmark edit/reorder/JSON transfer, and data clearing.
 */
class BrowserControllerProTest {
    @Test
    fun tabsSpeedDialAndPrivateModeWorkWithoutPersistingPrivateHistory() {
        val prefs = InMemorySharedPreferences()
        val controller = createJvmController(prefs)

        controller.setPrivateMode(true)
        assertTrue(controller.uiState.value.isPrivateMode)
        assertTrue(controller.loadUrl("https://private.example.org/page"))
        assertTrue(controller.uiState.value.history.isEmpty())
        assertNull(prefs.getString("last_url", null))

        controller.setPrivateMode(false)
        assertTrue(controller.loadUrl("https://public.example.org/home"))
        assertEquals(1, controller.uiState.value.history.size)
        assertEquals("https://public.example.org/home", prefs.getString("last_url", null))

        val tab2 = controller.createTab()
        assertNotNull(tab2)
        assertTrue(controller.uiState.value.isSpeedDialVisible)
        assertEquals(2, controller.uiState.value.tabs.size)

        controller.openSpeedDial()
        assertTrue(controller.uiState.value.isSpeedDialVisible)

        assertTrue(controller.switchTab("tab-1"))
        assertFalse(controller.uiState.value.isSpeedDialVisible)
        assertEquals("https://public.example.org/home", controller.uiState.value.currentUrl)

        assertTrue(controller.closeTab(tab2!!))
        assertEquals(1, controller.uiState.value.tabs.size)
    }

    @Test
    fun siteOverridesAllowlistAndExtendedPreferencesPersistCleanly() {
        val prefs = InMemorySharedPreferences()
        val controller = createJvmController(prefs)

        controller.loadUrl("https://dashboard.example.org/panel")
        controller.setDesktopMode(true)
        controller.setTextZoom(120)
        controller.toggleCookieBannerBlock()
        controller.toggleBackgroundAudio()
        assertFalse(controller.uiState.value.isCookieBannerBlockEnabled)
        assertTrue(controller.uiState.value.isBackgroundAudioEnabled)

        assertTrue(controller.saveSiteOverrideForCurrentPage())
        assertTrue("dashboard.example.org" in controller.uiState.value.siteOverrides)

        assertTrue(controller.toggleHostAdBlockAllowlist())
        assertTrue("dashboard.example.org" in controller.uiState.value.adBlockAllowlist)

        val restored = BrowserPreferencesStore(createJvmContext(prefs)).loadPreferences()
        assertFalse(restored.isCookieBannerBlockEnabled)
        assertTrue(restored.isBackgroundAudioEnabled)
        assertTrue("dashboard.example.org" in restored.adBlockAllowlist)
        assertEquals(120, restored.siteOverrides["dashboard.example.org"]?.textZoom)
        assertEquals(true, restored.siteOverrides["dashboard.example.org"]?.desktopMode)

        assertTrue(controller.removeSiteOverride("dashboard.example.org"))
        assertFalse("dashboard.example.org" in controller.uiState.value.siteOverrides)
    }

    @Test
    fun bookmarkEditReorderExportImportAndClearBrowsingDataWorkSafely() {
        val prefs = InMemorySharedPreferences()
        val controller = createJvmController(prefs)

        val firstId = controller.uiState.value.bookmarks.first().id
        assertTrue(controller.updateBookmark(firstId, "Google PT", "https://www.google.pt"))
        assertEquals("Google PT", controller.uiState.value.bookmarks.first().title)
        assertEquals("https://www.google.pt", controller.uiState.value.bookmarks.first().url)

        assertTrue(controller.moveBookmark(firstId, +1))
        assertEquals(firstId, controller.uiState.value.bookmarks[1].id)
        assertTrue(controller.moveBookmark(firstId, -1))
        assertEquals(firstId, controller.uiState.value.bookmarks[0].id)

        val exported = controller.exportBookmarksJson()
        assertTrue(exported.contains("Google PT"))

        val imported =
            controller.importBookmarksJson(
                """[{"id":"n1","title":"Plex","url":"https://app.plex.tv"},""" +
                    """{"id":"bad","title":"Bad","url":"javascript:alert(1)"}]"""
            )
        assertEquals(1, imported)
        assertTrue(controller.uiState.value.bookmarks.any { it.url == "https://app.plex.tv" })
        assertEquals(-1, controller.importBookmarksJson("not-json"))

        controller.loadUrl("https://example.org/a")
        assertTrue(controller.uiState.value.history.isNotEmpty())
        controller.clearBrowsingData(BrowserClearTarget.ALL)
        assertTrue(controller.uiState.value.history.isEmpty())
    }

    private fun createJvmController(prefs: SharedPreferences): OffscreenBrowserController {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafeField = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafeInstance = theUnsafeField.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val controller =
            allocateMethod.invoke(unsafeInstance, OffscreenBrowserController::class.java) as OffscreenBrowserController

        val context = createJvmContext(prefs)
        val store = BrowserBookmarksStore(context)
        val prefsStore = BrowserPreferencesStore(context)
        val uiStateFlow = MutableStateFlow(BrowserUiState(bookmarks = store.getBookmarks()))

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

    private fun setField(target: Any, name: String, value: Any?) {
        val field = target::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }

    private fun createJvmContext(prefs: SharedPreferences): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs

        override fun getSystemService(name: String): Any? = null
    }
}
