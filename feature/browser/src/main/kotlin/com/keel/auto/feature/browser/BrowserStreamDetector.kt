package com.keel.auto.feature.browser

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/** Direct playable media stream detected from sub-resource network requests inside the browser. */
data class BrowserDetectedStream(val url: String, val mimeHint: String, val pageTitle: String = "")

/**
 * Pure JVM-testable stream URL detector identifying HLS (`.m3u8`), DASH (`.mpd`), and
 * direct progressive video streams (`.mp4`, `.webm`) suitable for handoff to `:feature:media-player`.
 * Ignores ad/tracker hosts, non-HTTP(S) schemes, and tiny media segments (`.ts`, `.m4s`, `.vtt`).
 */
object BrowserStreamDetector {
    private val IGNORED_EXTENSIONS = listOf(".ts", ".m4s", ".vtt", ".srt", ".jpg", ".jpeg", ".png", ".webp", ".gif")

    /** Returns a sanitized [BrowserDetectedStream] when [rawUrl] points to a handoff-eligible stream. */
    fun detect(rawUrl: String?, pageTitle: String = ""): BrowserDetectedStream? {
        val safeUrl = rawUrl?.let(BrowserUrlValidator::sanitizeUrl)
        val uri = safeUrl?.let(::parseUriSafely)
        val host = uri?.host
        val eligible =
            safeUrl != null &&
                uri != null &&
                !host.isNullOrBlank() &&
                !BrowserAdBlocker.isBlockedHost(host)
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
        return mimeHint?.let { hint ->
            BrowserDetectedStream(
                url = safeUrl!!,
                mimeHint = hint,
                pageTitle = pageTitle.trim()
            )
        }
    }

    private fun parseUriSafely(safeUrl: String): URI? = try {
        URI(safeUrl)
    } catch (_: URISyntaxException) {
        null
    }

    private fun resolveMimeHint(pathLower: String, queryLower: String): String? = when {
        pathLower.endsWith(".m3u8") || queryLower.contains(".m3u8") -> "application/x-mpegURL"
        pathLower.endsWith(".mpd") || queryLower.contains(".mpd") -> "application/dash+xml"
        pathLower.endsWith(".mp4") -> "video/mp4"
        pathLower.endsWith(".webm") -> "video/webm"
        else -> null
    }
}
