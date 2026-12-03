package com.keel.auto.feature.browser

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/** Direct playable media stream detected from sub-resource network requests inside the browser. */
@Suppress("LongParameterList")
data class BrowserDetectedStream(
    val url: String,
    val mimeHint: String,
    val pageTitle: String = "",
    val userAgent: String = "",
    val referer: String = "",
    val origin: String = "",
    val cookie: String = "",
    val isMasterPlaylist: Boolean = false
) {
    override fun toString(): String {
        val redactedCookie = if (cookie.isBlank()) "" else "<redacted>"
        return "BrowserDetectedStream(url=$url, mimeHint=$mimeHint, pageTitle=$pageTitle, " +
            "userAgent=$userAgent, referer=$referer, origin=$origin, cookie=$redactedCookie, " +
            "isMasterPlaylist=$isMasterPlaylist)"
    }
}

/**
 * Pure JVM-testable stream URL detector identifying HLS (`.m3u8`), DASH (`.mpd`), and
 * direct progressive video streams (`.mp4`, `.webm`) suitable for handoff to `:feature:media-player`.
 * Ignores ad/tracker hosts, non-HTTP(S) schemes, and tiny media segments (`.ts`, `.m4s`, `.vtt`).
 */
object BrowserStreamDetector {
    private const val HLS_MIME = "application/x-mpegURL"
    private const val DASH_MIME = "application/dash+xml"
    private const val MP4_MIME = "video/mp4"
    private const val WEBM_MIME = "video/webm"
    private const val GENERIC_VIDEO_MIME = "video/*"
    private const val MAX_SNIFFER_URL_LENGTH = 4096
    private val IGNORED_EXTENSIONS = listOf(".ts", ".m4s", ".vtt", ".srt", ".jpg", ".jpeg", ".png", ".webp", ".gif")
    private val SNIFFER_IGNORED_EXTENSIONS = listOf(".ts", ".m4s", ".vtt", ".srt")
    private val STREAM_HINTS =
        listOf(".m3u8", "%2em3u8", ".mpd", "%2empd", ".mp4", "%2emp4", ".webm", "%2ewebm")
    private val SUB_PLAYLIST_MARKERS =
        listOf(
            "chunklist",
            "chunks",
            "tracks-",
            "media_",
            "media-",
            "level_",
            "level-",
            "variant",
            "subplaylist",
            "fraglist"
        )
    private val SUB_PLAYLIST_REGEX =
        Regex("""(?:^|[/_-])(?:(?:144|240|360|480|576|720|1080|1440|2160)p?|mono)\.m3u8$""")

    /** Fast pre-URI substring check that filters out >99% of non-stream sub-resource requests. */
    fun hasStreamCandidateHint(rawUrl: String?): Boolean {
        val candidate = rawUrl?.takeIf { it.isNotBlank() } ?: return false
        return STREAM_HINTS.any { hint -> candidate.contains(hint, ignoreCase = true) }
    }

    /** Returns a sanitized [BrowserDetectedStream] when [rawUrl] points to a handoff-eligible stream. */
    @Suppress("LongParameterList")
    fun detect(
        rawUrl: String?,
        pageTitle: String = "",
        userAgent: String = "",
        referer: String = "",
        origin: String = "",
        cookie: String = "",
        skipAdBlockCheck: Boolean = false
    ): BrowserDetectedStream? {
        val safeUrl = if (hasStreamCandidateHint(rawUrl)) rawUrl?.let(BrowserUrlValidator::sanitizeUrl) else null
        val uri = safeUrl?.let(::parseUriSafely)
        val host = uri?.host
        val eligible =
            safeUrl != null &&
                uri != null &&
                !host.isNullOrBlank() &&
                (skipAdBlockCheck || !BrowserAdBlocker.isBlockedHost(host))
        if (!eligible) {
            return null
        }
        val pathLower = uri!!.path.orEmpty().lowercase(Locale.ROOT)
        val queryLower = uri.rawQuery.orEmpty().lowercase(Locale.ROOT)
        val mimeHint =
            if (IGNORED_EXTENSIONS.any { ext -> pathLower.endsWith(ext) }) {
                null
            } else {
                resolveMimeHint(pathLower, queryLower)
            }
        val resolvedReferer = referer.trim()
        val resolvedOrigin = origin.trim().ifBlank { deriveOrigin(resolvedReferer) }
        return mimeHint?.let { hint ->
            BrowserDetectedStream(
                url = safeUrl!!,
                mimeHint = hint,
                pageTitle = pageTitle.trim(),
                userAgent = userAgent.trim(),
                referer = resolvedReferer,
                origin = resolvedOrigin,
                cookie = cookie.trim(),
                isMasterPlaylist = isMasterPlaylist(hint, pathLower)
            )
        }
    }

    /**
     * Validates a stream URL discovered by the in-page `fetch`/`XHR` content sniffer (e.g.
     * proxied HLS/DASH manifests whose URL omits `.m3u8`/`.mpd`). Strictly enforces `http(s)`
     * via [BrowserUrlValidator], rejects ad-blocked hosts and static segments, and allowlists MIME.
     */
    @Suppress("LongParameterList")
    fun detectFromContentSniffer(
        rawUrl: String?,
        contentType: String?,
        isMasterPlaylist: Boolean,
        pageTitle: String = "",
        userAgent: String = "",
        referer: String = "",
        origin: String = "",
        cookie: String = "",
        cookieProvider: ((String) -> String)? = null
    ): BrowserDetectedStream? {
        val candidate = rawUrl?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_SNIFFER_URL_LENGTH }
        val safeUrl = candidate?.let(BrowserUrlValidator::sanitizeUrl)
        val uri = safeUrl?.let(::parseUriSafely)
        val host = uri?.host
        val pathLower = uri?.path.orEmpty().lowercase(Locale.ROOT)
        val normalizedMime = normalizeSnifferMime(contentType)
        val eligible =
            safeUrl != null &&
                !host.isNullOrBlank() &&
                normalizedMime != null &&
                !BrowserAdBlocker.isBlockedHost(host) &&
                SNIFFER_IGNORED_EXTENSIONS.none { ext -> pathLower.endsWith(ext) }
        val resolvedReferer = referer.trim()
        val resolvedOrigin = origin.trim().ifBlank { deriveOrigin(resolvedReferer) }
        return if (eligible) {
            val resolvedCookie = cookie.trim().ifBlank { cookieProvider?.invoke(safeUrl!!)?.trim().orEmpty() }
            BrowserDetectedStream(
                url = safeUrl!!,
                mimeHint = normalizedMime!!,
                pageTitle = pageTitle.trim(),
                userAgent = userAgent.trim(),
                referer = resolvedReferer,
                origin = resolvedOrigin,
                cookie = resolvedCookie,
                isMasterPlaylist = isMasterPlaylist
            )
        } else {
            null
        }
    }

    /**
     * Returns `true` when [candidate] should replace [current] in browser state.
     * Deduplicates identical live manifest refreshes and prevents variant sub-playlists
     * (e.g. `chunklist_*.m3u8`) from overwriting a master playlist on the same host.
     */
    fun shouldReplace(current: BrowserDetectedStream?, candidate: BrowserDetectedStream): Boolean = when {
        current == null -> true
        current.url == candidate.url ->
            (current.referer.isBlank() && candidate.referer.isNotBlank()) ||
                (current.cookie.isBlank() && candidate.cookie.isNotBlank())
        current.isMasterPlaylist && !candidate.isMasterPlaylist && sameHost(current.url, candidate.url) -> false
        else -> true
    }

    /** Derives an `Origin` (`scheme://host[:port]`) from [refererUrl], or blank when invalid. */
    fun deriveOrigin(refererUrl: String?): String {
        val uri = refererUrl?.trim()?.takeIf { it.isNotEmpty() }?.let(::parseUriSafely)
        val scheme = uri?.scheme?.lowercase(Locale.ROOT)?.takeIf { it == "http" || it == "https" }
        val host = uri?.host?.takeIf { it.isNotBlank() }
        return if (uri != null && scheme != null && host != null) {
            val isDefaultPort = (scheme == "http" && uri.port == 80) || (scheme == "https" && uri.port == 443)
            val portSuffix = if (uri.port > 0 && !isDefaultPort) ":${uri.port}" else ""
            "$scheme://$host$portSuffix"
        } else {
            ""
        }
    }

    private fun isMasterPlaylist(mimeHint: String, pathLower: String): Boolean = when (mimeHint) {
        DASH_MIME -> true
        HLS_MIME -> {
            val fileName = pathLower.substringAfterLast('/')
            val isSubPlaylist =
                SUB_PLAYLIST_MARKERS.any { marker -> fileName.contains(marker) } ||
                    SUB_PLAYLIST_REGEX.containsMatchIn(fileName)
            !isSubPlaylist
        }
        else -> false
    }

    private fun sameHost(urlA: String, urlB: String): Boolean {
        val hostA = parseUriSafely(urlA)?.host?.lowercase(Locale.ROOT)
        val hostB = parseUriSafely(urlB)?.host?.lowercase(Locale.ROOT)
        return !hostA.isNullOrBlank() && hostA == hostB
    }

    private fun parseUriSafely(safeUrl: String): URI? = try {
        URI(safeUrl)
    } catch (_: URISyntaxException) {
        null
    }

    private fun normalizeSnifferMime(contentType: String?): String? {
        val lower = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when {
            lower.contains("mpegurl") || lower == "hls" -> HLS_MIME
            lower.contains("dash+xml") || lower == "dash" -> DASH_MIME
            lower == MP4_MIME -> MP4_MIME
            lower == WEBM_MIME -> WEBM_MIME
            lower == GENERIC_VIDEO_MIME -> GENERIC_VIDEO_MIME
            else -> null
        }
    }

    private fun resolveMimeHint(pathLower: String, queryLower: String): String? = when {
        pathLower.endsWith(".m3u8") || queryLower.contains(".m3u8") || queryLower.contains("%2em3u8") -> HLS_MIME
        pathLower.endsWith(".mpd") || queryLower.contains(".mpd") || queryLower.contains("%2empd") -> DASH_MIME
        pathLower.endsWith(".mp4") -> MP4_MIME
        pathLower.endsWith(".webm") -> WEBM_MIME
        else -> null
    }
}
