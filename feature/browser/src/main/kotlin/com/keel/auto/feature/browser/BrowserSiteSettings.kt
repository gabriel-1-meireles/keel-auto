package com.keel.auto.feature.browser

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/** Per-host persisted overrides for desktop user-agent, text zoom, and ad-blocking. */
data class BrowserSiteOverride(
    val host: String,
    val desktopMode: Boolean? = null,
    val textZoom: Int? = null,
    val adBlockEnabled: Boolean? = null
) {
    /** Returns `true` when at least one site-specific setting is overridden. */
    fun hasAnyOverride(): Boolean = desktopMode != null || textZoom != null || adBlockEnabled != null
}

/** Resolved effective settings for a given URL after applying global defaults and per-site overrides. */
data class EffectiveSiteSettings(
    val host: String?,
    val isDesktopMode: Boolean,
    val textZoom: Int,
    val isAdBlockEnabled: Boolean,
    val isCookieBannerBlockEnabled: Boolean,
    val hasOverride: Boolean
)

/** Pure JVM-testable resolver merging global browser preferences with per-host overrides and allowlist. */
object BrowserSiteSettingsResolver {
    /** Extracts a normalized lowercase host (without trailing dot) from [rawUrl], or `null` when invalid. */
    fun extractHost(rawUrl: String?): String? {
        val safeUrl = rawUrl?.let(BrowserUrlValidator::sanitizeUrl) ?: return null
        val host =
            try {
                URI(safeUrl).host
            } catch (_: URISyntaxException) {
                null
            }
        return normalizeHost(host)
    }

    /** Normalizes a raw host string (lowercase, trimmed, stripping leading `www.` optionally preserved). */
    fun normalizeHost(rawHost: String?): String? {
        val trimmed = rawHost?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT).orEmpty()
        return trimmed.takeIf { it.isNotEmpty() && !it.any { ch -> ch.isWhitespace() || ch.isISOControl() } }
    }

    /** Resolves effective settings for [url] by overlaying matching per-site overrides and allowlist. */
    @Suppress("LongParameterList")
    fun resolve(
        url: String?,
        globalDesktopMode: Boolean,
        globalTextZoom: Int,
        globalAdBlockEnabled: Boolean,
        globalCookieBannerBlockEnabled: Boolean,
        overrides: Map<String, BrowserSiteOverride>,
        adBlockAllowlist: Set<String>
    ): EffectiveSiteSettings {
        val host = extractHost(url)
        val override = host?.let { overrides[it] }
        val allowlisted = host != null && isHostAllowlisted(host, adBlockAllowlist)
        val effectiveAdBlock =
            when {
                allowlisted -> false
                override?.adBlockEnabled != null -> override.adBlockEnabled
                else -> globalAdBlockEnabled
            }
        val effectiveCookieBlock = globalCookieBannerBlockEnabled && !allowlisted
        val effectiveZoom =
            (override?.textZoom ?: globalTextZoom)
                .coerceIn(BrowserUiState.MIN_TEXT_ZOOM, BrowserUiState.MAX_TEXT_ZOOM)
        return EffectiveSiteSettings(
            host = host,
            isDesktopMode = override?.desktopMode ?: globalDesktopMode,
            textZoom = effectiveZoom,
            isAdBlockEnabled = effectiveAdBlock,
            isCookieBannerBlockEnabled = effectiveCookieBlock,
            hasOverride = override?.hasAnyOverride() == true
        )
    }

    /** Returns `true` when [host] matches an allowlisted domain exactly or as a subdomain. */
    fun isHostAllowlisted(host: String?, allowlist: Set<String>): Boolean {
        val normalized = normalizeHost(host)
        if (normalized == null || allowlist.isEmpty()) return false
        var matched = normalized in allowlist
        var dotIndex = if (matched) -1 else normalized.indexOf('.')
        while (!matched && dotIndex >= 0) {
            val parent = normalized.substring(dotIndex + 1)
            if (parent in allowlist) {
                matched = true
            } else {
                dotIndex = normalized.indexOf('.', dotIndex + 1)
            }
        }
        return matched
    }
}
