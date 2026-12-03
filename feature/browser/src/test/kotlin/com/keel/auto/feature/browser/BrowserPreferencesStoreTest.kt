package com.keel.auto.feature.browser

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM persistence tests for [BrowserPreferencesStore] and [BrowserHistoryCodec].
 */
class BrowserPreferencesStoreTest {
    @Test
    fun storePersistsAndRestoresAllPreferencesAndLastSessionUrl() {
        val prefs = InMemorySharedPreferences()
        val store = BrowserPreferencesStore(createPrefsContext(prefs))

        val initial = store.loadPreferences()
        assertEquals(BrowserUiState.DEFAULT_TEXT_ZOOM, initial.textZoom)
        assertFalse(initial.isDesktopMode)
        assertTrue(initial.isAdBlockEnabled)
        assertFalse(initial.isEcoModeEnabled)
        assertEquals(BrowserSearchEngine.GOOGLE, initial.searchEngine)
        assertEquals(BrowserUiState.DEFAULT_HOME_URL, initial.lastUrl)
        assertTrue(initial.history.isEmpty())

        assertEquals(175, store.saveTextZoom(300))
        store.saveDesktopMode(true)
        store.saveAdBlockEnabled(false)
        store.saveEcoModeEnabled(true)
        store.saveSearchEngine(BrowserSearchEngine.DUCKDUCKGO)
        assertEquals("https://m.youtube.com/watch?v=1", store.saveLastUrl("m.youtube.com/watch?v=1"))
        assertNull(store.saveLastUrl("javascript:alert(1)"))

        val reloaded = BrowserPreferencesStore(createPrefsContext(prefs)).loadPreferences()
        assertEquals(175, reloaded.textZoom)
        assertTrue(reloaded.isDesktopMode)
        assertFalse(reloaded.isAdBlockEnabled)
        assertTrue(reloaded.isEcoModeEnabled)
        assertEquals(BrowserSearchEngine.DUCKDUCKGO, reloaded.searchEngine)
        assertEquals("https://m.youtube.com/watch?v=1", reloaded.lastUrl)
    }

    @Test
    fun storeSanitizesCorruptedLastUrlSearchEngineAndHistoryJson() {
        val prefs = InMemorySharedPreferences()
        prefs.edit()
            .putInt("text_zoom", 10)
            .putString("search_engine", "UNKNOWN_ENGINE")
            .putString("last_url", "file:///etc/passwd")
            .putString("history_json", "{corrupted-json")
            .apply()

        val loaded = BrowserPreferencesStore(createPrefsContext(prefs)).loadPreferences()
        assertEquals(BrowserUiState.MIN_TEXT_ZOOM, loaded.textZoom)
        assertEquals(BrowserSearchEngine.GOOGLE, loaded.searchEngine)
        assertEquals(BrowserUiState.DEFAULT_HOME_URL, loaded.lastUrl)
        assertTrue(loaded.history.isEmpty())
    }

    @Test
    fun recordVisitDeduplicatesByUrlCapsAt30AndPersistsEscapedTitles() {
        val prefs = InMemorySharedPreferences()
        val store = BrowserPreferencesStore(createPrefsContext(prefs))

        var history = emptyList<BrowserHistoryEntry>()
        for (i in 1..35) {
            history =
                store.recordVisit(
                    currentHistory = history,
                    url = "https://site-$i.example.org/path",
                    title = "Title \"$i\"\nLine2",
                    visitedAtMs = 1000L + i
                )
        }

        assertEquals(BrowserUiState.MAX_HISTORY_ENTRIES, history.size)
        assertEquals("https://site-35.example.org/path", history.first().url)
        assertEquals("Title \"35\"\nLine2", history.first().title)
        assertEquals("https://site-6.example.org/path", history.last().url)

        // Revisiting site-10 moves it to the top without creating a duplicate entry
        history =
            store.recordVisit(
                currentHistory = history,
                url = "https://site-10.example.org/path",
                title = "Updated 10",
                visitedAtMs = 9999L
            )
        assertEquals(BrowserUiState.MAX_HISTORY_ENTRIES, history.size)
        assertEquals("https://site-10.example.org/path", history.first().url)
        assertEquals("Updated 10", history.first().title)
        assertEquals(1, history.count { it.url == "https://site-10.example.org/path" })

        val reloaded = BrowserPreferencesStore(createPrefsContext(prefs)).loadPreferences()
        assertEquals(history, reloaded.history)

        store.clearHistory()
        assertTrue(BrowserPreferencesStore(createPrefsContext(prefs)).loadPreferences().history.isEmpty())
    }

    @Test
    fun historyCodecRejectsUnsafeUrlsAndMalformedPayloads() {
        assertNull(BrowserHistoryCodec.decode("not json"))
        assertNull(BrowserHistoryCodec.decode("[{\"url\":\"https://a.com\""))
        assertEquals(emptyList<BrowserHistoryEntry>(), BrowserHistoryCodec.decode("[]"))

        val mixed =
            BrowserHistoryCodec.encode(
                listOf(
                    BrowserHistoryEntry("https://valid.example.com", "Valid", 10L),
                    BrowserHistoryEntry("javascript:alert(1)", "XSS", 20L)
                )
            )
        val decoded = BrowserHistoryCodec.decode(mixed)
        assertEquals(listOf(BrowserHistoryEntry("https://valid.example.com", "Valid", 10L)), decoded)
    }
}

internal fun createPrefsContext(prefs: SharedPreferences?): Context = object : ContextWrapper(null) {
    override fun getApplicationContext(): Context = this

    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences? = prefs

    override fun getSystemService(name: String): Any? = null
}

@Suppress("TooManyFunctions")
internal class InMemorySharedPreferences : SharedPreferences {
    private val data = linkedMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = data.toMutableMap()

    override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (data[key] as? Set<String>)?.toMutableSet() ?: defValues

    override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue

    override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue

    override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue

    override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue

    override fun contains(key: String?): Boolean = data.containsKey(key)

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pending = linkedMapOf<String, Any?>()
        private var clearAll = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = values?.toSet()
        }

        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun remove(key: String?): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = REMOVE_SENTINEL
        }

        override fun clear(): SharedPreferences.Editor = apply {
            clearAll = true
        }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            if (clearAll) {
                data.clear()
            }
            for ((k, v) in pending) {
                if (v === REMOVE_SENTINEL) data.remove(k) else data[k] = v
            }
        }
    }

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) = Unit

    private companion object {
        val REMOVE_SENTINEL = Any()
    }
}
