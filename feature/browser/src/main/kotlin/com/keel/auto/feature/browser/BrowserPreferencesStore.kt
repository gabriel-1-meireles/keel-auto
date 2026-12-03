package com.keel.auto.feature.browser

import android.content.Context
import android.content.SharedPreferences

/** Snapshot of persisted browser preferences, per-site overrides, allowlist, and recent history. */
@Suppress("LongParameterList")
data class BrowserPreferences(
    val textZoom: Int = BrowserUiState.DEFAULT_TEXT_ZOOM,
    val isDesktopMode: Boolean = false,
    val isAdBlockEnabled: Boolean = true,
    val isCookieBannerBlockEnabled: Boolean = true,
    val isBackgroundAudioEnabled: Boolean = false,
    val isEcoModeEnabled: Boolean = false,
    val adBlockAllowlist: Set<String> = emptySet(),
    val siteOverrides: Map<String, BrowserSiteOverride> = emptyMap(),
    val searchEngine: BrowserSearchEngine = BrowserSearchEngine.GOOGLE,
    val lastUrl: String = BrowserUiState.DEFAULT_HOME_URL,
    val history: List<BrowserHistoryEntry> = emptyList()
)

/**
 * Persists non-sensitive browser settings, per-site overrides, ad-block allowlist, last session URL,
 * and recent history in `MODE_PRIVATE` [SharedPreferences].
 */
@Suppress("TooManyFunctions")
class BrowserPreferencesStore(context: Context) {
    private val preferences: SharedPreferences? by lazy {
        val appContext = context.applicationContext ?: context
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    /** Loads all persisted browser preferences, falling back safely to defaults on missing/invalid entries. */
    fun loadPreferences(): BrowserPreferences {
        val prefs = preferences ?: return BrowserPreferences()
        val textZoom =
            prefs.getInt(KEY_TEXT_ZOOM, BrowserUiState.DEFAULT_TEXT_ZOOM)
                .coerceIn(BrowserUiState.MIN_TEXT_ZOOM, BrowserUiState.MAX_TEXT_ZOOM)
        val isDesktopMode = prefs.getBoolean(KEY_DESKTOP_MODE, false)
        val isAdBlockEnabled = prefs.getBoolean(KEY_AD_BLOCK_ENABLED, true)
        val isCookieBannerBlockEnabled = prefs.getBoolean(KEY_COOKIE_BANNER_BLOCK_ENABLED, true)
        val isBackgroundAudioEnabled = prefs.getBoolean(KEY_BACKGROUND_AUDIO_ENABLED, false)
        val isEcoModeEnabled = prefs.getBoolean(KEY_ECO_MODE_ENABLED, false)
        val adBlockAllowlist =
            prefs.getString(KEY_AD_BLOCK_ALLOWLIST_JSON, null)
                ?.takeIf { it.isNotBlank() }
                ?.let(BrowserSiteSettingsCodec::decodeHostSet)
                ?: emptySet()
        val siteOverrides =
            prefs.getString(KEY_SITE_OVERRIDES_JSON, null)
                ?.takeIf { it.isNotBlank() }
                ?.let(BrowserSiteSettingsCodec::decodeOverrides)
                ?: emptyMap()
        val searchEngine = parseSearchEngine(prefs.getString(KEY_SEARCH_ENGINE, null))
        val lastUrl =
            prefs.getString(KEY_LAST_URL, null)
                ?.let(BrowserUrlValidator::sanitizeUrl)
                ?: BrowserUiState.DEFAULT_HOME_URL
        val history =
            prefs.getString(KEY_HISTORY_JSON, null)
                ?.takeIf { it.isNotBlank() }
                ?.let(BrowserHistoryCodec::decode)
                ?.let(::sanitizeHistory)
                ?: emptyList()
        return BrowserPreferences(
            textZoom = textZoom,
            isDesktopMode = isDesktopMode,
            isAdBlockEnabled = isAdBlockEnabled,
            isCookieBannerBlockEnabled = isCookieBannerBlockEnabled,
            isBackgroundAudioEnabled = isBackgroundAudioEnabled,
            isEcoModeEnabled = isEcoModeEnabled,
            adBlockAllowlist = adBlockAllowlist,
            siteOverrides = siteOverrides,
            searchEngine = searchEngine,
            lastUrl = lastUrl,
            history = history
        )
    }

    /** Persists clamped [percent] (`75..175`) and returns the clamped value. */
    fun saveTextZoom(percent: Int): Int {
        val clamped = percent.coerceIn(BrowserUiState.MIN_TEXT_ZOOM, BrowserUiState.MAX_TEXT_ZOOM)
        preferences?.edit()?.putInt(KEY_TEXT_ZOOM, clamped)?.apply()
        return clamped
    }

    /** Persists desktop vs mobile user-agent preference. */
    fun saveDesktopMode(enabled: Boolean) {
        preferences?.edit()?.putBoolean(KEY_DESKTOP_MODE, enabled)?.apply()
    }

    /** Persists lightweight ad/tracker blocker preference. */
    fun saveAdBlockEnabled(enabled: Boolean) {
        preferences?.edit()?.putBoolean(KEY_AD_BLOCK_ENABLED, enabled)?.apply()
    }

    /** Persists GDPR/cookie-banner CSS blocker preference. */
    fun saveCookieBannerBlockEnabled(enabled: Boolean) {
        preferences?.edit()?.putBoolean(KEY_COOKIE_BANNER_BLOCK_ENABLED, enabled)?.apply()
    }

    /** Persists optional web background-audio preference across mode switches. */
    fun saveBackgroundAudioEnabled(enabled: Boolean) {
        preferences?.edit()?.putBoolean(KEY_BACKGROUND_AUDIO_ENABLED, enabled)?.apply()
    }

    /** Persists opt-in Browser Eco Mode (720p viewport + 30 fps GL pacing) preference. */
    fun saveEcoModeEnabled(enabled: Boolean) {
        preferences?.edit()?.putBoolean(KEY_ECO_MODE_ENABLED, enabled)?.apply()
    }

    /** Persists normalized per-domain ad-block allowlist hosts. */
    fun saveAdBlockAllowlist(hosts: Set<String>): Set<String> {
        val normalized = hosts.mapNotNull(BrowserSiteSettingsResolver::normalizeHost).toSet()
        preferences?.edit()?.putString(
            KEY_AD_BLOCK_ALLOWLIST_JSON,
            BrowserSiteSettingsCodec.encodeHostSet(normalized)
        )?.apply()
        return normalized
    }

    /** Persists normalized per-host settings overrides. */
    fun saveSiteOverrides(overrides: Map<String, BrowserSiteOverride>): Map<String, BrowserSiteOverride> {
        val sanitized =
            overrides.values
                .mapNotNull { entry ->
                    val host = BrowserSiteSettingsResolver.normalizeHost(entry.host)
                    if (host != null && entry.hasAnyOverride()) entry.copy(host = host) else null
                }
                .associateBy { it.host }
        preferences?.edit()?.putString(
            KEY_SITE_OVERRIDES_JSON,
            BrowserSiteSettingsCodec.encodeOverrides(sanitized)
        )?.apply()
        return sanitized
    }

    /** Persists active search engine selection. */
    fun saveSearchEngine(engine: BrowserSearchEngine) {
        preferences?.edit()?.putString(KEY_SEARCH_ENGINE, engine.name)?.apply()
    }

    /** Sanitizes and persists [url] as the last session URL when valid. */
    fun saveLastUrl(url: String): String? {
        val safeUrl = BrowserUrlValidator.sanitizeUrl(url) ?: return null
        preferences?.edit()?.putString(KEY_LAST_URL, safeUrl)?.apply()
        return safeUrl
    }

    /** Sanitizes, deduplicates by URL, caps at [BrowserUiState.MAX_HISTORY_ENTRIES], and persists [history]. */
    fun saveHistory(history: List<BrowserHistoryEntry>): List<BrowserHistoryEntry> {
        val normalized = sanitizeHistory(history)
        preferences?.edit()?.putString(KEY_HISTORY_JSON, BrowserHistoryCodec.encode(normalized))?.apply()
        return normalized
    }

    /** Prepends/updates [url] in [currentHistory] (unique by URL, capped) and persists the result. */
    fun recordVisit(
        currentHistory: List<BrowserHistoryEntry>,
        url: String,
        title: String,
        visitedAtMs: Long
    ): List<BrowserHistoryEntry> {
        val safeUrl = BrowserUrlValidator.sanitizeUrl(url) ?: return currentHistory
        val cleanTitle = title.trim()
        val updated =
            buildList {
                add(BrowserHistoryEntry(url = safeUrl, title = cleanTitle, visitedAtMs = visitedAtMs))
                addAll(currentHistory.filterNot { it.url == safeUrl })
            }
        return saveHistory(updated)
    }

    /** Clears all persisted recent history entries. */
    fun clearHistory() {
        preferences?.edit()?.remove(KEY_HISTORY_JSON)?.apply()
    }

    private fun parseSearchEngine(raw: String?): BrowserSearchEngine {
        val name = raw?.trim().orEmpty()
        return BrowserSearchEngine.entries.firstOrNull { it.name == name } ?: BrowserSearchEngine.GOOGLE
    }

    private fun sanitizeHistory(entries: List<BrowserHistoryEntry>): List<BrowserHistoryEntry> = entries
        .asSequence()
        .mapNotNull { entry ->
            BrowserUrlValidator.sanitizeUrl(entry.url)?.let { safeUrl ->
                entry.copy(url = safeUrl, title = entry.title.trim())
            }
        }
        .distinctBy { it.url }
        .take(BrowserUiState.MAX_HISTORY_ENTRIES)
        .toList()

    private companion object {
        const val PREFS_NAME = "keel_browser_preferences"
        const val KEY_TEXT_ZOOM = "text_zoom"
        const val KEY_DESKTOP_MODE = "desktop_mode"
        const val KEY_AD_BLOCK_ENABLED = "ad_block_enabled"
        const val KEY_COOKIE_BANNER_BLOCK_ENABLED = "cookie_banner_block_enabled"
        const val KEY_BACKGROUND_AUDIO_ENABLED = "background_audio_enabled"
        const val KEY_ECO_MODE_ENABLED = "eco_mode_enabled"
        const val KEY_AD_BLOCK_ALLOWLIST_JSON = "ad_block_allowlist_json"
        const val KEY_SITE_OVERRIDES_JSON = "site_overrides_json"
        const val KEY_SEARCH_ENGINE = "search_engine"
        const val KEY_LAST_URL = "last_url"
        const val KEY_HISTORY_JSON = "history_json"
    }
}
