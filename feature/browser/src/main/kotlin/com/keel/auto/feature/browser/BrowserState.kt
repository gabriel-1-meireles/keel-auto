package com.keel.auto.feature.browser

import android.content.Context
import android.content.SharedPreferences
import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Saved web bookmark entry rendered in the car browser quick bar and Speed Dial. */
data class BrowserBookmark(val id: String, val title: String, val url: String)

/** Supported search engines for resolving non-URL address-bar queries. */
enum class BrowserSearchEngine(val displayName: String, val searchUrlPrefix: String) {
    GOOGLE("Google", "https://www.google.com/search?q="),
    DUCKDUCKGO("DuckDuckGo", "https://duckduckgo.com/?q="),
    BING("Bing", "https://www.bing.com/search?q=")
}

/** Recent visited web page entry recorded in [BrowserUiState.history]. */
data class BrowserHistoryEntry(val url: String, val title: String, val visitedAtMs: Long)

/** Active web text-input field request detected on tap in the offscreen browser. */
data class BrowserInputRequest(
    val requestId: Long,
    val initialText: String = "",
    val hint: String = "",
    val isPassword: Boolean = false,
    val submitOnDone: Boolean = true
)

/** Immutable UI state snapshot for the offscreen car web browser. */
@Suppress("LongParameterList")
data class BrowserUiState(
    val currentUrl: String = DEFAULT_HOME_URL,
    val pageTitle: String = "",
    val isLoading: Boolean = false,
    val loadProgress: Int = 100,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isSpeedDialVisible: Boolean = false,
    val errorMessage: String? = null,
    val bookmarks: List<BrowserBookmark> = DEFAULT_BOOKMARKS,
    val textZoom: Int = DEFAULT_TEXT_ZOOM,
    val activeInputRequest: BrowserInputRequest? = null,
    val isDesktopMode: Boolean = false,
    val isAdBlockEnabled: Boolean = true,
    val isCookieBannerBlockEnabled: Boolean = true,
    val isBackgroundAudioEnabled: Boolean = false,
    val isEcoModeEnabled: Boolean = false,
    val isPrivateMode: Boolean = false,
    val isCarDarkMode: Boolean = true,
    val blockedAdCount: Int = 0,
    val adBlockAllowlist: Set<String> = emptySet(),
    val siteOverrides: Map<String, BrowserSiteOverride> = emptyMap(),
    val searchEngine: BrowserSearchEngine = BrowserSearchEngine.GOOGLE,
    val history: List<BrowserHistoryEntry> = emptyList(),
    val tabs: List<BrowserTabSummary> = DEFAULT_TABS,
    val activeTabId: String = DEFAULT_TAB_ID,
    val detectedStream: BrowserDetectedStream? = null,
    val webMediaState: BrowserWebMediaState = BrowserWebMediaState()
) {
    /** Normalized lowercase host of [currentUrl], or `null` when on Speed Dial or invalid. */
    val currentHost: String?
        get() = if (isSpeedDialVisible) null else BrowserSiteSettingsResolver.extractHost(currentUrl)

    companion object {
        const val DEFAULT_HOME_URL = "https://www.google.com"
        const val DEFAULT_TEXT_ZOOM = 100
        const val MIN_TEXT_ZOOM = 75
        const val MAX_TEXT_ZOOM = 175
        const val MAX_HISTORY_ENTRIES = 30
        const val DEFAULT_TAB_ID = "tab-1"
        const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        val DEFAULT_TABS: List<BrowserTabSummary> =
            listOf(
                BrowserTabSummary(
                    id = DEFAULT_TAB_ID,
                    title = "",
                    url = DEFAULT_HOME_URL,
                    isActive = true,
                    isSpeedDial = false
                )
            )

        val DEFAULT_BOOKMARKS: List<BrowserBookmark> =
            listOf(
                BrowserBookmark(id = "google", title = "Google", url = "https://www.google.com"),
                BrowserBookmark(id = "youtube", title = "YouTube", url = "https://m.youtube.com"),
                BrowserBookmark(id = "duckduckgo", title = "DuckDuckGo", url = "https://duckduckgo.com"),
                BrowserBookmark(id = "wikipedia", title = "Wikipedia", url = "https://pt.wikipedia.org")
            )
    }
}

/**
 * Pure JVM-safe URL sanitizer permitting only `http://` and `https://` URLs.
 * Auto-prepends `https://` for bare valid hostnames and rejects `javascript:`,
 * `file://`, `content://`, `data:`, `about:`, and malformed inputs.
 */
object BrowserUrlValidator {
    private val allowedSchemes = setOf("http", "https")
    private val blockedSchemePrefixes =
        setOf(
            "javascript",
            "vbscript",
            "data",
            "file",
            "content",
            "about",
            "blob",
            "mailto",
            "tel",
            "sms",
            "intent",
            "market",
            "geo",
            "ftp",
            "ws",
            "wss"
        )
    private val dnsLabelRegex = Regex("^[a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?$")
    private val portPrefixRegex = Regex("^(\\d{1,5})([/?#].*)?$")

    /** Returns a normalized `http://` or `https://` URL, or `null` if invalid or unsafe. */
    fun sanitizeUrl(raw: String): String? {
        val trimmed = raw.trim()
        val hasUnsafeChars = trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it.isISOControl() }
        val candidate = if (hasUnsafeChars) null else normalizeCandidate(trimmed)
        return candidate?.let(::validateParsedUri)
    }

    /**
     * Resolves car keyboard input to a validated `http://`/`https://` URL when domain-like,
     * or a [searchEngine] `https://` URL for plain search phrases (rejecting blocked schemes/blank input).
     */
    @JvmOverloads
    fun resolveUrlOrSearch(rawInput: String, searchEngine: BrowserSearchEngine = BrowserSearchEngine.GOOGLE): String? {
        val trimmed = rawInput.trim()
        val hasControl = trimmed.any { it.isISOControl() }
        if (trimmed.isEmpty() || hasControl) {
            return null
        }
        val hasWhitespace = trimmed.any { it.isWhitespace() }
        val looksLikeUrlOrScheme =
            !hasWhitespace &&
                (
                    trimmed.contains("://") ||
                        trimmed.contains(':') ||
                        trimmed.contains('.') ||
                        trimmed.equals("localhost", ignoreCase = true)
                    )
        return when {
            looksLikeUrlOrScheme -> sanitizeUrl(trimmed)
            hasDisallowedColonPrefix(trimmed) -> null
            else -> {
                val encoded = URLEncoder.encode(trimmed, StandardCharsets.UTF_8.name())
                "${searchEngine.searchUrlPrefix}$encoded"
            }
        }
    }

    private fun hasDisallowedColonPrefix(trimmed: String): Boolean {
        val colonIndex = trimmed.indexOf(':')
        if (colonIndex <= 0) {
            return false
        }
        val prefix = trimmed.substring(0, colonIndex).lowercase()
        return prefix in blockedSchemePrefixes
    }

    private fun normalizeCandidate(trimmed: String): String? {
        val schemeSepIndex = trimmed.indexOf("://")
        return when {
            schemeSepIndex >= 0 -> {
                val scheme = trimmed.substring(0, schemeSepIndex).lowercase()
                if (scheme in allowedSchemes) scheme + trimmed.substring(schemeSepIndex) else null
            }
            hasDisallowedColonScheme(trimmed) -> null
            else -> "https://$trimmed"
        }
    }

    private fun hasDisallowedColonScheme(trimmed: String): Boolean {
        val colonIndex = trimmed.indexOf(':')
        val delimiterIndex = trimmed.indexOfAny(charArrayOf('/', '?', '#'))
        val hasEarlyColon = colonIndex >= 0 && (delimiterIndex < 0 || colonIndex < delimiterIndex)
        if (!hasEarlyColon) {
            return false
        }
        val prefix = trimmed.substring(0, colonIndex).lowercase()
        val suffix = trimmed.substring(colonIndex + 1)
        val port = portPrefixRegex.matchEntire(suffix)?.groupValues?.get(1)?.toIntOrNull()
        val isValidHostPort = port != null && port in MIN_PORT..MAX_PORT && isValidHostname(prefix)
        return prefix in blockedSchemePrefixes || !isValidHostPort
    }

    private fun validateParsedUri(candidate: String): String? {
        val uri =
            try {
                URI(candidate)
            } catch (_: URISyntaxException) {
                return null
            }
        val scheme = uri.scheme?.lowercase()
        val host = uri.host
        val portValid = uri.port == -1 || uri.port in MIN_PORT..MAX_PORT
        val hasValidHost = !host.isNullOrBlank() && isValidHostname(host)
        val valid = scheme in allowedSchemes && portValid && hasValidHost
        return if (valid) uri.toASCIIString() else null
    }

    private fun isValidHostname(host: String): Boolean = when {
        host.equals("localhost", ignoreCase = true) -> true
        host.startsWith("[") && host.endsWith("]") && host.length > 2 -> true
        isValidIpv4(host) -> true
        else -> isValidDnsDomain(host)
    }

    private fun isValidDnsDomain(host: String): Boolean {
        val labels = host.split('.')
        val validStructure = labels.size >= 2 && labels.all { dnsLabelRegex.matches(it) }
        val tld = labels.lastOrNull().orEmpty()
        val validTld = tld.length >= 2 && tld.any { it.isLetter() }
        return validStructure && validTld
    }

    private fun isValidIpv4(host: String): Boolean {
        val octets = host.split('.')
        return octets.size == IPV4_OCTET_COUNT &&
            octets.all { part ->
                val value = part.toIntOrNull()
                value != null && value in 0..MAX_IPV4_OCTET
            }
    }

    private const val MIN_PORT = 1
    private const val MAX_PORT = 65535
    private const val IPV4_OCTET_COUNT = 4
    private const val MAX_IPV4_OCTET = 255
}

/**
 * Persists non-sensitive browser bookmarks in `MODE_PRIVATE` [SharedPreferences] using the
 * pure-Kotlin [BrowserBookmarksCodec] (safe on pure JVM tests and Android runtimes).
 */
class BrowserBookmarksStore(context: Context) {
    private val preferences: SharedPreferences? by lazy {
        val appContext = context.applicationContext ?: context
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    /** Returns persisted bookmarks or [BrowserUiState.DEFAULT_BOOKMARKS] when none are saved. */
    fun getBookmarks(): List<BrowserBookmark> {
        val rawJson = preferences?.getString(KEY_BOOKMARKS_JSON, null)
        return if (rawJson.isNullOrBlank()) {
            BrowserUiState.DEFAULT_BOOKMARKS
        } else {
            BrowserBookmarksCodec.decode(rawJson) ?: BrowserUiState.DEFAULT_BOOKMARKS
        }
    }

    /** Persists [bookmarks] after filtering out entries with invalid or unsafe URLs. */
    fun saveBookmarks(bookmarks: List<BrowserBookmark>): List<BrowserBookmark> {
        val sanitized =
            bookmarks.mapNotNull { item ->
                val safeUrl = BrowserUrlValidator.sanitizeUrl(item.url)
                val safeId = item.id.trim()
                val safeTitle = item.title.trim()
                if (safeUrl == null || safeId.isEmpty() || safeTitle.isEmpty()) {
                    null
                } else {
                    item.copy(id = safeId, title = safeTitle, url = safeUrl)
                }
            }
        preferences?.edit()?.putString(KEY_BOOKMARKS_JSON, BrowserBookmarksCodec.encode(sanitized))?.apply()
        return sanitized
    }

    /** Adds or updates a bookmark if [url] passes [BrowserUrlValidator.sanitizeUrl]. */
    fun addBookmark(id: String, title: String, url: String): List<BrowserBookmark> {
        val safeUrl = BrowserUrlValidator.sanitizeUrl(url) ?: return getBookmarks()
        val entry = BrowserBookmark(id = id.trim(), title = title.trim().ifEmpty { safeUrl }, url = safeUrl)
        val updated = getBookmarks().filterNot { it.id == entry.id } + entry
        return saveBookmarks(updated)
    }

    /** Removes the bookmark matching [id] and persists the updated list. */
    fun removeBookmark(id: String): List<BrowserBookmark> {
        val updated = getBookmarks().filterNot { it.id == id }
        return saveBookmarks(updated)
    }

    private companion object {
        const val PREFS_NAME = "keel_browser_bookmarks"
        const val KEY_BOOKMARKS_JSON = "bookmarks_json"
    }
}

/**
 * Pure JVM-testable permission policy for WebView EME / protected media requests.
 * Grants only `RESOURCE_PROTECTED_MEDIA_ID` on validated `https://` origins; denies all
 * non-HTTPS origins and any non-DRM resources (e.g., camera, microphone, MIDI).
 */
object BrowserProtectedMediaPolicy {
    const val RESOURCE_PROTECTED_MEDIA_ID = "android.webkit.resource.PROTECTED_MEDIA_ID"

    /** Returns `true` only when [rawOrigin] explicitly uses `https://` and passes URL sanitization. */
    fun isTrustedHttpsOrigin(rawOrigin: String?): Boolean {
        val trimmed = rawOrigin?.trim().orEmpty()
        val hasExplicitHttps = trimmed.startsWith("https://", ignoreCase = true)
        val sanitized = if (hasExplicitHttps) BrowserUrlValidator.sanitizeUrl(trimmed) else null
        return sanitized != null && sanitized.startsWith("https://", ignoreCase = true)
    }

    /** Returns `true` only for HTTPS origins requesting exclusively [RESOURCE_PROTECTED_MEDIA_ID]. */
    fun shouldGrantProtectedMedia(rawOrigin: String?, resources: Array<String>?): Boolean =
        isTrustedHttpsOrigin(rawOrigin) &&
            !resources.isNullOrEmpty() &&
            resources.all { it == RESOURCE_PROTECTED_MEDIA_ID }
}
