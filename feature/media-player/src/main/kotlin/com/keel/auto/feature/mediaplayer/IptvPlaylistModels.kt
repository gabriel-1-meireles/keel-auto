package com.keel.auto.feature.mediaplayer

/** Origin type for a managed IPTV playlist. */
enum class PlaylistSourceType {
    M3U_URL,
    XTREAM_CODES,
    LOCAL_FILE,
    RAW_TEXT
}

/** Optional account metadata returned by Xtream Codes `player_api.php`. */
data class XtreamAccountInfo(
    val status: String = "",
    val expiresAtEpochSec: Long? = null,
    val activeConnections: Int = 0,
    val maxConnections: Int = 0,
    val serverProtocol: String = "",
    val preferredOutputFormat: String = "m3u8"
)

/** Managed IPTV playlist descriptor exposed to phone UI and Android Auto (zero plaintext secrets or Bitmaps). */
@Suppress("LongParameterList")
data class IptvPlaylist(
    val id: String,
    val name: String,
    val sourceType: PlaylistSourceType,
    val sourceUrl: String = "",
    val xtreamUsername: String = "",
    val hasXtreamPassword: Boolean = false,
    val enabled: Boolean = true,
    val autoRefreshIntervalHours: Int = 0,
    val userAgent: String = "",
    val referer: String = "",
    val hiddenGroups: Set<String> = emptySet(),
    val itemCount: Int = 0,
    val lastUpdatedMs: Long = 0L,
    val lastError: String? = null,
    val isRefreshing: Boolean = false,
    val xtreamAccountInfo: XtreamAccountInfo? = null
)

/** Per-request HTTP headers resolved for playlist fetching and ExoPlayer playback. */
data class StreamHttpHeaders(
    val userAgent: String = "",
    val referer: String = "",
    val origin: String = "",
    val cookie: String = "",
    val cookieDomain: String = "",
    val cookieSecureOnly: Boolean = false
) {
    fun isEmpty(): Boolean = userAgent.isBlank() && referer.isBlank() && origin.isBlank() && cookie.isBlank()

    override fun toString(): String {
        val redactedCookie = if (cookie.isBlank()) "" else "<redacted>"
        return "StreamHttpHeaders(userAgent=$userAgent, referer=$referer, origin=$origin, " +
            "cookie=$redactedCookie, cookieDomain=$cookieDomain, cookieSecureOnly=$cookieSecureOnly)"
    }
}

/** Group visibility summary for a managed playlist. */
data class PlaylistGroupCount(val groupTitle: String, val itemCount: Int, val hidden: Boolean)

/** Indexed catalog query filter for large IPTV libraries. */
data class CatalogQueryFilter(
    val searchQuery: String = "",
    val category: MediaCategory? = null,
    val playlistId: String? = null,
    val groupTitle: String? = null,
    val limit: Int = DEFAULT_CATALOG_PAGE_SIZE,
    val offset: Int = 0
) {
    companion object {
        const val DEFAULT_CATALOG_PAGE_SIZE = 200
    }
}

/** Request payload for creating a new managed IPTV playlist. */
@Suppress("LongParameterList")
data class PlaylistCreateRequest(
    val name: String,
    val sourceType: PlaylistSourceType,
    val sourceUrl: String = "",
    val rawContent: String = "",
    val xtreamUsername: String = "",
    val xtreamPassword: String = "",
    val userAgent: String = "",
    val referer: String = "",
    val autoRefreshIntervalHours: Int = 0
)

/** Request payload for updating an existing managed IPTV playlist's metadata or credentials. */
@Suppress("LongParameterList")
data class PlaylistUpdateRequest(
    val playlistId: String,
    val name: String,
    val sourceUrl: String = "",
    val xtreamUsername: String = "",
    val xtreamPassword: String? = null,
    val userAgent: String = "",
    val referer: String = "",
    val autoRefreshIntervalHours: Int = 0
)

/** Outcome of creating, importing, or refreshing an IPTV playlist. */
data class PlaylistOperationResult(
    val playlistId: String? = null,
    val itemCount: Int = 0,
    val addedCount: Int = 0,
    val errorMessage: String? = null
)
