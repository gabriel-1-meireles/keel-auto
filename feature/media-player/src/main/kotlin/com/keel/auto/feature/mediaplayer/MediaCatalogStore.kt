package com.keel.auto.feature.mediaplayer

import android.content.Context
import android.content.SharedPreferences

/**
 * Persists non-sensitive [MediaSourceItem] catalog entries, bounded LRU watch-history resume positions,
 * and HTTP(S) [M3uSubscription] records in `MODE_PRIVATE` [SharedPreferences] as JSON with zero inline
 * `Bitmap` payloads and strict URI scheme validation (INV-MP-01).
 */
class MediaCatalogStore(context: Context) {
    private val appContext: Context = context.applicationContext ?: context
    private val storeLock = Any()
    private val fallbackResumePositions = LinkedHashMap<String, Long>()
    private var cachedResumePositions: LinkedHashMap<String, Long>? = null
    private var cachedResumeRawJson: String? = null
    private var hasHydratedResumeCache = false
    private var fallbackSubscriptions: List<M3uSubscription> = emptyList()
    private val preferences: SharedPreferences? by lazy {
        try {
            appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        } catch (_: RuntimeException) {
            null
        }
    }

    /** Returns persisted catalog entries filtered by [M3uPlaylistParser.isValidMediaUri], or empty if none. */
    fun getCatalog(): List<MediaSourceItem> {
        val rawJson = preferences?.getString(KEY_CATALOG_JSON, null)
        return if (rawJson.isNullOrBlank()) {
            emptyList()
        } else {
            MediaCatalogCodec.parseCatalogJson(rawJson)
        }
    }

    /** Sanitizes and persists [items] as JSON, returning the sanitized list stored on disk. */
    fun saveCatalog(items: List<MediaSourceItem>): List<MediaSourceItem> {
        val sanitized = MediaCatalogCodec.sanitizeCatalog(items)
        preferences?.edit()?.putString(KEY_CATALOG_JSON, MediaCatalogCodec.encodeCatalogJson(sanitized))?.apply()
        return sanitized
    }

    /** Clears all persisted catalog entries from [SharedPreferences]. */
    fun clearCatalog() {
        preferences?.edit()?.remove(KEY_CATALOG_JSON)?.apply()
    }

    /**
     * Persists [positionMs] for [itemId] in bounded LRU order (max [MAX_RESUME_ENTRIES] items).
     * Passing `positionMs <= 0L` clears any existing saved position for [itemId].
     */
    fun saveResumePosition(itemId: String, positionMs: Long) {
        val trimmedId = itemId.trim()
        if (trimmedId.isEmpty()) {
            return
        }
        synchronized(storeLock) {
            val map = loadResumeMapLocked()
            map.remove(trimmedId)
            if (positionMs > 0L) {
                map[trimmedId] = positionMs
                while (map.size > MAX_RESUME_ENTRIES) {
                    val eldestKey = map.entries.iterator().next().key
                    map.remove(eldestKey)
                }
            }
            persistResumeMapLocked(map)
        }
    }

    /** Returns the saved resume position in milliseconds for [itemId], or `0L` if none exists. */
    fun getResumePosition(itemId: String): Long {
        val trimmedId = itemId.trim()
        if (trimmedId.isEmpty()) {
            return 0L
        }
        return synchronized(storeLock) {
            loadResumeMapLocked()[trimmedId] ?: 0L
        }
    }

    /** Removes any persisted resume position for [itemId]. */
    fun clearResumePosition(itemId: String) {
        val trimmedId = itemId.trim()
        if (trimmedId.isEmpty()) {
            return
        }
        synchronized(storeLock) {
            val map = loadResumeMapLocked()
            if (map.remove(trimmedId) != null) {
                persistResumeMapLocked(map)
            }
        }
    }

    /** Clears all persisted resume positions. */
    fun clearResumePositions() {
        synchronized(storeLock) {
            fallbackResumePositions.clear()
            cachedResumePositions?.clear()
            cachedResumeRawJson = null
            hasHydratedResumeCache = preferences != null
            preferences?.edit()?.remove(KEY_RESUME_POSITIONS_JSON)?.apply()
        }
    }

    /** Returns persisted HTTP(S) M3U playlist subscriptions. */
    fun getM3uSubscriptions(): List<M3uSubscription> = synchronized(storeLock) {
        val prefs = preferences
        if (prefs == null) {
            fallbackSubscriptions
        } else {
            val rawJson = prefs.getString(KEY_SUBSCRIPTIONS_JSON, null)
            if (rawJson.isNullOrBlank()) emptyList() else MediaCatalogCodec.parseSubscriptionsJson(rawJson)
        }
    }

    /** Sanitizes and persists [subscriptions], returning the sanitized list. */
    fun saveM3uSubscriptions(subscriptions: List<M3uSubscription>): List<M3uSubscription> = synchronized(storeLock) {
        val sanitized = MediaCatalogCodec.sanitizeSubscriptions(subscriptions)
        val prefs = preferences
        if (prefs == null) {
            fallbackSubscriptions = sanitized
        } else {
            prefs.edit().putString(KEY_SUBSCRIPTIONS_JSON, MediaCatalogCodec.encodeSubscriptionsJson(sanitized)).apply()
        }
        sanitized
    }

    /** Inserts or updates [subscription] by HTTP(S) URL and returns the persisted subscription list. */
    fun upsertM3uSubscription(subscription: M3uSubscription): List<M3uSubscription> = synchronized(storeLock) {
        val current = getM3uSubscriptions().toMutableList()
        val trimmedUrl = subscription.url.trim()
        val existingIndex = current.indexOfFirst { it.url == trimmedUrl }
        if (existingIndex >= 0) {
            current[existingIndex] = subscription.copy(url = trimmedUrl)
        } else {
            current.add(subscription.copy(url = trimmedUrl))
        }
        saveM3uSubscriptions(current)
    }

    /** Removes any subscription matching [url] and returns the updated list. */
    fun removeM3uSubscription(url: String): List<M3uSubscription> = synchronized(storeLock) {
        val trimmedUrl = url.trim()
        val filtered = getM3uSubscriptions().filterNot { it.url == trimmedUrl }
        saveM3uSubscriptions(filtered)
    }

    private fun loadResumeMapLocked(): LinkedHashMap<String, Long> {
        val prefs = preferences ?: return fallbackResumePositions
        val rawJson = prefs.getString(KEY_RESUME_POSITIONS_JSON, null)
        val cached = cachedResumePositions
        return if (hasHydratedResumeCache && cached != null && rawJson == cachedResumeRawJson) {
            cached
        } else {
            val parsed =
                if (rawJson.isNullOrBlank()) {
                    LinkedHashMap()
                } else {
                    MediaCatalogCodec.parseResumePositionsJson(rawJson)
                }
            cachedResumePositions = parsed
            cachedResumeRawJson = rawJson
            hasHydratedResumeCache = true
            parsed
        }
    }

    private fun persistResumeMapLocked(map: LinkedHashMap<String, Long>) {
        if (preferences == null) {
            return
        }
        val encoded = MediaCatalogCodec.encodeResumePositionsJson(map)
        cachedResumePositions = map
        cachedResumeRawJson = encoded
        hasHydratedResumeCache = true
        preferences
            ?.edit()
            ?.putString(KEY_RESUME_POSITIONS_JSON, encoded)
            ?.apply()
    }

    companion object {
        const val MAX_RESUME_ENTRIES = 50
        private const val PREFS_NAME = "keel_media_catalog"
        private const val KEY_CATALOG_JSON = "catalog_json"
        private const val KEY_RESUME_POSITIONS_JSON = "resume_positions_json"
        private const val KEY_SUBSCRIPTIONS_JSON = "m3u_subscriptions_json"
    }
}
