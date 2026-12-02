package com.keel.auto

import com.keel.auto.feature.browser.BrowserUrlValidator

/**
 * Pure JVM-testable extractor pulling the first safe `http://` or `https://` URL from
 * Android `ACTION_SEND` (`text/plain`) or `ACTION_VIEW` intents while rejecting dangerous schemes.
 */
object SharedLinkExtractor {
    private val httpUrlRegex = Regex("https?://[^\\s<>\"'\\])]+", RegexOption.IGNORE_CASE)

    /** Extracts a validated `http://`/`https://` URL from [action], [dataUri], and [sharedText]. */
    fun extractFromIntentData(action: String?, dataUri: String?, sharedText: String?): String? = when (action) {
        "android.intent.action.VIEW" -> dataUri?.let(::sanitizeExtractedCandidate)
        "android.intent.action.SEND" -> extractFromText(sharedText) ?: dataUri?.let(::sanitizeExtractedCandidate)
        else -> null
    }

    /** Finds and validates the first `http://` or `https://` URL inside free-form shared [text]. */
    fun extractFromText(text: String?): String? {
        val raw = text?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val match = httpUrlRegex.find(raw)?.value
        val candidate = match ?: raw
        return sanitizeExtractedCandidate(candidate)
    }

    private const val TRAILING_PUNCTUATION = ".,;:!?)"

    private fun sanitizeExtractedCandidate(candidate: String): String? {
        val cleaned = candidate.trim().trimEnd { it in TRAILING_PUNCTUATION }
        val isHttpLike =
            cleaned.startsWith("http://", ignoreCase = true) ||
                cleaned.startsWith("https://", ignoreCase = true)
        return if (isHttpLike) BrowserUrlValidator.sanitizeUrl(cleaned) else null
    }
}
