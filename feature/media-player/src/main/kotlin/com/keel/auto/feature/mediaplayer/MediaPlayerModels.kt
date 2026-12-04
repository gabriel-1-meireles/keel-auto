package com.keel.auto.feature.mediaplayer

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

/** Top-level media source categories exposed to both the mobile UI and Android Auto MediaBrowser. */
enum class MediaCategory {
    FAVORITES,
    IPTV_STREAMS,
    LOCAL_MEDIA
}

/** External sidecar subtitle track attached to a [MediaSourceItem] (e.g. WebVTT/SRT from browser handoff). */
data class MediaSubtitleSource(
    val uri: String,
    val mimeType: String,
    val language: String = "",
    val label: String = "",
    val isDefault: Boolean = false
)

/** Immutable media item descriptor with zero inline Bitmap payloads (INV-MP-01). */
@Suppress("LongParameterList")
data class MediaSourceItem(
    val id: String,
    val title: String,
    val uri: String,
    val category: MediaCategory = MediaCategory.IPTV_STREAMS,
    val groupTitle: String = "",
    val playlistId: String? = null,
    val logoUrl: String = "",
    val userAgent: String = "",
    val referer: String = "",
    val tvgId: String = "",
    val origin: String = "",
    val clearKeyDrm: String = "",
    val cookie: String = "",
    val mimeType: String = "",
    val externalSubtitles: List<MediaSubtitleSource> = emptyList()
) {
    override fun toString(): String {
        val redactedCookie = if (cookie.isBlank()) "" else "<redacted>"
        return "MediaSourceItem(id=$id, title=$title, uri=$uri, category=$category, " +
            "groupTitle=$groupTitle, playlistId=$playlistId, logoUrl=$logoUrl, " +
            "userAgent=$userAgent, referer=$referer, tvgId=$tvgId, origin=$origin, " +
            "clearKeyDrm=${if (clearKeyDrm.isBlank()) "" else "<redacted>"}, cookie=$redactedCookie)"
    }
}

/** Playback lifecycle states emitted by [MediaPlayerController]. */
enum class MediaPlayerStatus {
    IDLE,
    BUFFERING,
    PLAYING,
    PAUSED,
    ERROR
}

/** Immutable audio or subtitle track option exposed for playback track selection. */
data class MediaTrackOption(val id: String, val label: String, val language: String, val selected: Boolean)

/** Persisted HTTP(S) M3U playlist subscription metadata with zero Bitmap payloads. */
data class M3uSubscription(val url: String, val lastUpdatedMs: Long, val itemCount: Int)

/** Immutable UI state snapshot published by [MediaPlayerController] via `StateFlow`. */
@Suppress("LongParameterList")
data class MediaPlayerUiState(
    val status: MediaPlayerStatus = MediaPlayerStatus.IDLE,
    val currentItem: MediaSourceItem? = null,
    val queue: List<MediaSourceItem> = emptyList(),
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val errorMessage: String? = null,
    val catalog: List<MediaSourceItem> = emptyList(),
    val playbackSpeed: Float = 1.0f,
    val audioTracks: List<MediaTrackOption> = emptyList(),
    val subtitleTracks: List<MediaTrackOption> = emptyList(),
    val m3uSubscriptions: List<M3uSubscription> = emptyList(),
    val playlists: List<IptvPlaylist> = emptyList(),
    val isRefreshingPlaylists: Boolean = false,
    val totalCatalogCount: Int = 0,
    val visibleGroups: List<String> = emptyList(),
    val preferSoftwareVideoDecoder: Boolean = false,
    val activeEngine: PlaybackEngineKind = PlaybackEngineKind.IPTV
)

/** Pure-JVM media tree node representing a browsable category or playable leaf item. */
data class MediaBrowseNode(
    val mediaId: String,
    val title: String,
    val isBrowsable: Boolean,
    val isPlayable: Boolean,
    val item: MediaSourceItem? = null
)

/**
 * Pure-JVM parser for `#EXTM3U` / `#EXTINF` playlists enforcing [INV-MP-01]:
 * only `http`, `https`, `content`, and `file` URI schemes are accepted; zero inline `Bitmap` payloads.
 */
object M3uPlaylistParser {
    private val GROUP_TITLE_REGEX = Regex("""group-title\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
    private val TVG_LOGO_REGEX = Regex("""tvg-logo\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
    private val TVG_ID_REGEX = Regex("""tvg-id\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
    private val EXTINF_UA_REGEX = Regex("""(?:http-)?user-agent\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
    private val EXTINF_REF_REGEX = Regex("""(?:http-)?referr?er\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
    private val EXTINF_ORIGIN_REGEX = Regex("""(?:http-)?origin\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
    private const val EXTINF_PREFIX = "#EXTINF:"
    private const val EXTGRP_PREFIX = "#EXTGRP:"
    private const val EXTVLCOPT_UA_PREFIX = "#EXTVLCOPT:http-user-agent="
    private const val EXTVLCOPT_REF_PREFIX = "#EXTVLCOPT:http-referrer="
    private const val EXTVLCOPT_REF_ALT_PREFIX = "#EXTVLCOPT:http-referer="
    private const val EXTVLCOPT_ORIGIN_PREFIX = "#EXTVLCOPT:http-origin="
    private const val KODIPROP_PREFIX = "#KODIPROP:"
    private const val FNV_OFFSET_BASIS = -3750763034362895579L
    private const val FNV_PRIME = 1099511628211L

    /** Returns `true` only when [rawUri] is a well-formed URI with `http`, `https`, `content`, or `file` scheme. */
    fun isValidMediaUri(rawUri: String): Boolean {
        val trimmed = rawUri.trim()
        val parsed =
            if (trimmed.isEmpty() || trimmed.any(Char::isWhitespace)) {
                null
            } else {
                try {
                    URI(trimmed)
                } catch (_: URISyntaxException) {
                    null
                }
            }
        val scheme = parsed?.scheme?.lowercase()
        return when (scheme) {
            "http", "https" -> !parsed.host.isNullOrBlank()
            "content" -> !parsed.authority.isNullOrBlank()
            "file" -> !parsed.path.isNullOrBlank()
            else -> false
        }
    }

    /** Returns [rawUrl] trimmed when it is a valid `http`/`https` URL, or blank otherwise. */
    fun sanitizeHttpUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        val lower = trimmed.lowercase()
        return if ((lower.startsWith("http://") || lower.startsWith("https://")) && isValidMediaUri(trimmed)) {
            trimmed
        } else {
            ""
        }
    }

    /** Parses M3U playlist text into validated [MediaSourceItem] entries, dropping unsafe or malformed lines. */
    fun parse(
        playlistContent: String,
        defaultCategory: MediaCategory = MediaCategory.IPTV_STREAMS,
        playlistId: String? = null,
        defaultHeaders: StreamHttpHeaders = StreamHttpHeaders()
    ): List<MediaSourceItem> {
        if (playlistContent.isBlank()) {
            return emptyList()
        }
        return parseLines(playlistContent.lineSequence(), defaultCategory, playlistId, defaultHeaders)
    }

    /** Parses a sequence of M3U lines in a streaming single pass without holding the whole text in memory. */
    internal fun parseLines(
        lines: Sequence<String>,
        defaultCategory: MediaCategory = MediaCategory.IPTV_STREAMS,
        playlistId: String? = null,
        defaultHeaders: StreamHttpHeaders = StreamHttpHeaders()
    ): List<MediaSourceItem> {
        val items = mutableListOf<MediaSourceItem>()
        val seenIds = HashSet<String>()
        var pending = PendingM3uEntry()

        for (rawLine in lines) {
            val line = rawLine.trimStart('\uFEFF').trim()
            when {
                line.isEmpty() || line.startsWith("#EXTM3U", ignoreCase = true) -> Unit
                line.startsWith(EXTINF_PREFIX, ignoreCase = true) -> pending = parseExtInf(line)
                line.startsWith("#") -> pending = applyDirectiveLine(line, pending)
                else -> {
                    val item =
                        buildParsedItem(
                            rawLine = line,
                            pending = pending,
                            defaultCategory = defaultCategory,
                            playlistId = playlistId,
                            defaultHeaders = defaultHeaders,
                            seenIds = seenIds,
                            itemIndex = items.size
                        )
                    if (item != null) items += item
                    pending = PendingM3uEntry()
                }
            }
        }
        return items
    }

    internal fun stableIdFor(uri: String): String {
        var hash = FNV_OFFSET_BASIS
        for (ch in uri) {
            hash = hash xor ch.code.toLong()
            hash *= FNV_PRIME
        }
        return "src_${java.lang.Long.toHexString(hash)}"
    }

    internal fun fallbackTitleFromUri(rawUri: String): String {
        val parsed = try {
            URI(rawUri)
        } catch (_: URISyntaxException) {
            null
        }
        val segment = parsed?.path?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        return segment ?: parsed?.host?.takeIf { it.isNotBlank() } ?: rawUri
    }

    internal fun splitPipeHeaders(rawLine: String): Pair<String, StreamHttpHeaders> {
        val pipeIndex = rawLine.indexOf('|')
        if (pipeIndex <= 0) {
            return rawLine to StreamHttpHeaders()
        }
        val uriPart = rawLine.substring(0, pipeIndex).trim()
        val headerPart = rawLine.substring(pipeIndex + 1).trim()
        var userAgent = ""
        var referer = ""
        var origin = ""
        headerPart.split('&').forEach { token ->
            val eqIdx = token.indexOf('=')
            val key = if (eqIdx > 0) token.substring(0, eqIdx).trim().lowercase() else ""
            val rawValue = if (eqIdx > 0) token.substring(eqIdx + 1).trim() else ""
            val value = decodePipeHeaderValue(rawValue)
            when {
                value.isEmpty() -> Unit
                key == "user-agent" || key == "user_agent" -> userAgent = value
                key == "referer" || key == "referrer" -> referer = value
                key == "origin" -> origin = value
            }
        }
        return uriPart to StreamHttpHeaders(userAgent = userAgent, referer = referer, origin = origin)
    }

    @Suppress("LongParameterList")
    private fun buildParsedItem(
        rawLine: String,
        pending: PendingM3uEntry,
        defaultCategory: MediaCategory,
        playlistId: String?,
        defaultHeaders: StreamHttpHeaders,
        seenIds: MutableSet<String>,
        itemIndex: Int
    ): MediaSourceItem? {
        val (cleanUri, pipeHeaders) = splitPipeHeaders(rawLine)
        if (!isValidMediaUri(cleanUri)) {
            return null
        }
        val idKey = if (playlistId.isNullOrBlank()) cleanUri else "$playlistId|$cleanUri"
        val baseId = stableIdFor(idKey)
        val uniqueId = if (seenIds.add(baseId)) baseId else "${baseId}_$itemIndex"
        val title = pending.title.ifBlank { fallbackTitleFromUri(cleanUri) }
        val resolvedUa = pipeHeaders.userAgent.ifBlank { pending.userAgent }.ifBlank { defaultHeaders.userAgent }
        val resolvedRef = pipeHeaders.referer.ifBlank { pending.referer }.ifBlank { defaultHeaders.referer }
        val resolvedOrigin = pipeHeaders.origin.ifBlank { pending.origin }.ifBlank { defaultHeaders.origin }
        return MediaSourceItem(
            id = uniqueId,
            title = title,
            uri = cleanUri,
            category = defaultCategory,
            groupTitle = pending.groupTitle,
            playlistId = playlistId,
            logoUrl = pending.logoUrl,
            userAgent = resolvedUa,
            referer = resolvedRef,
            tvgId = pending.tvgId,
            origin = resolvedOrigin,
            clearKeyDrm = pending.clearKeyDrm
        )
    }

    private fun applyDirectiveLine(line: String, pending: PendingM3uEntry): PendingM3uEntry = when {
        line.startsWith(EXTGRP_PREFIX, ignoreCase = true) && pending.groupTitle.isBlank() ->
            pending.copy(groupTitle = line.substring(EXTGRP_PREFIX.length).trim())
        line.startsWith(EXTVLCOPT_UA_PREFIX, ignoreCase = true) ->
            pending.copy(userAgent = sanitizeHeaderValue(line.substring(EXTVLCOPT_UA_PREFIX.length)))
        line.startsWith(EXTVLCOPT_REF_PREFIX, ignoreCase = true) ->
            pending.copy(referer = sanitizeHeaderValue(line.substring(EXTVLCOPT_REF_PREFIX.length)))
        line.startsWith(EXTVLCOPT_REF_ALT_PREFIX, ignoreCase = true) ->
            pending.copy(referer = sanitizeHeaderValue(line.substring(EXTVLCOPT_REF_ALT_PREFIX.length)))
        line.startsWith(EXTVLCOPT_ORIGIN_PREFIX, ignoreCase = true) ->
            pending.copy(origin = sanitizeHeaderValue(line.substring(EXTVLCOPT_ORIGIN_PREFIX.length)))
        line.startsWith(KODIPROP_PREFIX, ignoreCase = true) ->
            applyKodiProp(line.substring(KODIPROP_PREFIX.length), pending)
        else -> pending
    }

    private fun parseExtInf(line: String): PendingM3uEntry {
        val body = line.substring(EXTINF_PREFIX.length)
        val commaIndex = findUnquotedComma(body)
        val metadata = if (commaIndex >= 0) body.substring(0, commaIndex) else body
        val title = if (commaIndex >= 0) body.substring(commaIndex + 1).trim() else ""
        val group = GROUP_TITLE_REGEX.find(metadata)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val logo = sanitizeHttpUrl(TVG_LOGO_REGEX.find(metadata)?.groupValues?.getOrNull(1).orEmpty())
        val tvgId = TVG_ID_REGEX.find(metadata)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val userAgent = sanitizeHeaderValue(EXTINF_UA_REGEX.find(metadata)?.groupValues?.getOrNull(1).orEmpty())
        val referer = sanitizeHeaderValue(EXTINF_REF_REGEX.find(metadata)?.groupValues?.getOrNull(1).orEmpty())
        val origin = sanitizeHeaderValue(EXTINF_ORIGIN_REGEX.find(metadata)?.groupValues?.getOrNull(1).orEmpty())
        return PendingM3uEntry(
            title = title,
            groupTitle = group,
            logoUrl = logo,
            tvgId = tvgId,
            userAgent = userAgent,
            referer = referer,
            origin = origin
        )
    }

    internal data class PendingM3uEntry(
        val title: String = "",
        val groupTitle: String = "",
        val logoUrl: String = "",
        val tvgId: String = "",
        val userAgent: String = "",
        val referer: String = "",
        val origin: String = "",
        val pendingClearKeyType: Boolean = false,
        val clearKeyDrm: String = ""
    )
}

private fun findUnquotedComma(text: String): Int {
    var inQuotes = false
    for (index in text.indices) {
        when (text[index]) {
            '"' -> inQuotes = !inQuotes
            ',' -> if (!inQuotes) return index
        }
    }
    return -1
}

private fun applyKodiProp(
    rawProp: String,
    pending: M3uPlaylistParser.PendingM3uEntry
): M3uPlaylistParser.PendingM3uEntry {
    val eq = rawProp.indexOf('=')
    if (eq <= 0) return pending
    val key = rawProp.substring(0, eq).trim().lowercase()
    val value = rawProp.substring(eq + 1).trim()
    return when (key) {
        "inputstream.adaptive.drm_legacy" -> {
            val pipe = value.indexOf('|')
            val scheme = if (pipe > 0) value.substring(0, pipe).trim() else ""
            val payload = if (pipe > 0) value.substring(pipe + 1).trim() else ""
            if (isClearKeyScheme(scheme) && payload.isNotEmpty()) pending.copy(clearKeyDrm = payload) else pending
        }
        "inputstream.adaptive.license_type" -> pending.copy(pendingClearKeyType = isClearKeyScheme(value))
        "inputstream.adaptive.license_key" ->
            if (pending.pendingClearKeyType && value.isNotEmpty()) pending.copy(clearKeyDrm = value) else pending
        else -> pending
    }
}

private fun isClearKeyScheme(scheme: String): Boolean {
    val normalized = scheme.trim().lowercase()
    return normalized == "clearkey" ||
        normalized == "org.w3.clearkey" ||
        normalized == "e2719d58-a985-b3c9-781a-b030af78d30e" ||
        normalized == "e2719d58a985b3c9781ab030af78d30e"
}

private fun decodePipeHeaderValue(rawValue: String): String {
    val unquoted = stripSurroundingQuotes(rawValue)
    val decoded =
        if (!unquoted.contains('%')) {
            unquoted
        } else {
            // Preserve literal '+' characters while decoding RFC 3986 percent-encoded sequences (%20, %2F, %3A).
            val preservedPlus = unquoted.replace("+", "%2B")
            runCatching { URLDecoder.decode(preservedPlus, Charsets.UTF_8.name()) }.getOrDefault(unquoted)
        }
    return sanitizeHeaderValue(decoded)
}

internal fun sanitizeHeaderValue(raw: String): String =
    stripSurroundingQuotes(raw).filterNot { it == '\r' || it == '\n' || it.isISOControl() }.trim()

private fun stripSurroundingQuotes(raw: String): String =
    raw.trim().removeSurrounding("\"").removeSurrounding("'").trim()
