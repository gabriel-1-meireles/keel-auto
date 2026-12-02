package com.keel.auto.feature.browser

import android.content.Context
import android.util.Log
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/**
 * Pure-JVM host matcher blocking common ad-network and tracking sub-resources when enabled.
 * Supports loading an extended packaged domain list from `assets/adblock_hosts.txt`, per-site
 * allowlists, and never blocks main-frame document navigations.
 */
object BrowserAdBlocker {
    private const val TAG = "BrowserAdBlocker"
    private const val ASSET_FILE_NAME = "adblock_hosts.txt"

    val BLOCKED_DOMAINS: Set<String> =
        setOf(
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "adservice.google.com",
            "googletagservices.com",
            "google-analytics.com",
            "taboola.com",
            "outbrain.com",
            "criteo.com",
            "adsrvr.org",
            "adnxs.com",
            "advertising.com",
            "amazon-adsystem.com",
            "pubmatic.com",
            "rubiconproject.com",
            "openx.net",
            "casalemedia.com",
            "scorecardresearch.com",
            "quantserve.com",
            "moatads.com",
            "adsafeprotected.com",
            "adroll.com",
            "bidswitch.net",
            "demdex.net",
            "mediavine.com",
            "smartadserver.com",
            "teads.tv"
        )

    @Volatile
    private var activeDomains: Set<String> = BLOCKED_DOMAINS

    /** Loads the packaged curated domain list from Android `assets/adblock_hosts.txt` off the UI thread. */
    fun loadPackagedDomains(context: Context): Int {
        val parsed =
            try {
                context.assets?.open(ASSET_FILE_NAME)?.bufferedReader()?.use { reader ->
                    parseDomainList(reader.readText())
                }
            } catch (error: IOException) {
                Log.w(TAG, "Unable to read packaged adblock list; keeping built-in defaults", error)
                null
            } catch (error: IllegalStateException) {
                Log.w(TAG, "Unable to access assets for adblock list; keeping built-in defaults", error)
                null
            } catch (error: UnsupportedOperationException) {
                Log.w(TAG, "Assets unavailable in JVM runtime; keeping built-in defaults", error)
                null
            }
        if (!parsed.isNullOrEmpty()) {
            activeDomains = BLOCKED_DOMAINS + parsed
        }
        return activeDomains.size
    }

    /** Parses newline-separated domains (ignoring blank lines and `#` comments) into normalized lowercase hosts. */
    fun parseDomainList(rawText: String): Set<String> = rawText
        .lineSequence()
        .map { it.substringBefore('#').trim() }
        .mapNotNull(::normalizeHost)
        .filter { it.contains('.') }
        .toSet()

    /** Returns the count of currently loaded ad/tracker domains. */
    fun loadedDomainCount(): Int = activeDomains.size

    /** Returns true when [host] matches any blocked domain exactly or as a subdomain. */
    fun isBlockedHost(host: String?): Boolean {
        val normalized = normalizeHost(host) ?: return false
        val domains = activeDomains
        var matched = normalized in domains
        var dotIndex = if (matched) -1 else normalized.indexOf('.')
        while (!matched && dotIndex >= 0) {
            val parent = normalized.substring(dotIndex + 1)
            if (parent in domains) {
                matched = true
            } else {
                dotIndex = normalized.indexOf('.', dotIndex + 1)
            }
        }
        return matched
    }

    /** Returns true when [url] parses to a host matching loaded blocked domains. */
    fun isBlockedUrl(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return false
        }
        val host =
            try {
                URI(trimmed).host
            } catch (_: URISyntaxException) {
                null
            }
        return isBlockedHost(host)
    }

    /**
     * Returns true only when ad blocking is [enabled], the request is a sub-resource
     * (`!isForMainFrame`), [pageHost] is not allowlisted, and [host] matches a blocked ad/tracker host.
     */
    @JvmOverloads
    fun shouldBlockHost(
        host: String?,
        isForMainFrame: Boolean,
        enabled: Boolean,
        pageHost: String? = null,
        allowlist: Set<String> = emptySet()
    ): Boolean {
        val allowlisted = pageHost != null && BrowserSiteSettingsResolver.isHostAllowlisted(pageHost, allowlist)
        return enabled && !isForMainFrame && !allowlisted && isBlockedHost(host)
    }

    /**
     * Returns true only when ad blocking is [enabled], the request is a sub-resource
     * (`!isForMainFrame`), and [url] targets a blocked ad/tracker host.
     */
    @JvmOverloads
    fun shouldBlockRequest(
        url: String?,
        isForMainFrame: Boolean,
        enabled: Boolean,
        pageHost: String? = null,
        allowlist: Set<String> = emptySet()
    ): Boolean {
        val allowlisted = pageHost != null && BrowserSiteSettingsResolver.isHostAllowlisted(pageHost, allowlist)
        return enabled && !isForMainFrame && !allowlisted && isBlockedUrl(url)
    }

    private fun normalizeHost(host: String?): String? {
        val trimmed = host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT).orEmpty()
        return trimmed.takeIf { it.isNotEmpty() }
    }
}
