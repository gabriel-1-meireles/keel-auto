package com.keel.auto.feature.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [BrowserAdBlocker] domain matching and sub-resource interception rules.
 */
class BrowserAdBlockerTest {
    @Test
    fun isBlockedHostMatchesExactKnownDomainsAndSubdomainsCaseInsensitively() {
        val blockedHosts =
            listOf(
                "doubleclick.net",
                "ad.doubleclick.net",
                "stats.g.doubleclick.net",
                "DOUBLECLICK.NET.",
                "pagead2.googlesyndication.com",
                "www.googleadservices.com",
                "adservice.google.com",
                "cdn.taboola.com",
                "widgets.outbrain.com",
                "static.criteo.net".let { "bidder.criteo.com" },
                "match.adsrvr.org",
                "ib.adnxs.com",
                "www.google-analytics.com"
            )
        for (host in blockedHosts) {
            assertTrue("Expected blocked host '$host'", BrowserAdBlocker.isBlockedHost(host))
        }
    }

    @Test
    fun isBlockedHostDoesNotMatchLookalikeSuffixesOrMainContentDomains() {
        val allowedHosts =
            listOf(
                null,
                "",
                "   ",
                "google.com",
                "www.google.com",
                "m.youtube.com",
                "duckduckgo.com",
                "pt.wikipedia.org",
                "notdoubleclick.net",
                "doubleclick.net.evil.org",
                "mygooglesyndication.com",
                "criteo.com.example.org"
            )
        for (host in allowedHosts) {
            assertFalse("Expected allowed host '$host'", BrowserAdBlocker.isBlockedHost(host))
        }
    }

    @Test
    fun shouldBlockRequestRespectsEnabledFlagAndNeverBlocksMainFrame() {
        val adUrl = "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js"
        val contentUrl = "https://www.wikipedia.org/static/index.js"

        // Sub-resource to ad domain blocked when enabled
        assertTrue(BrowserAdBlocker.shouldBlockRequest(adUrl, isForMainFrame = false, enabled = true))

        // Main-frame navigation is NEVER blocked, even for a matching domain
        assertFalse(BrowserAdBlocker.shouldBlockRequest(adUrl, isForMainFrame = true, enabled = true))

        // Toggle off disables blocking
        assertFalse(BrowserAdBlocker.shouldBlockRequest(adUrl, isForMainFrame = false, enabled = false))

        // Non-ad URLs and malformed URLs pass through
        assertFalse(BrowserAdBlocker.shouldBlockRequest(contentUrl, isForMainFrame = false, enabled = true))
        assertFalse(BrowserAdBlocker.shouldBlockRequest("not a valid url", isForMainFrame = false, enabled = true))
        assertFalse(BrowserAdBlocker.shouldBlockRequest(null, isForMainFrame = false, enabled = true))
    }

    @Test
    fun shouldBlockHostMatchesDirectlyWithoutUrlParsingAndRespectsMainFrameAndEnabledFlags() {
        assertTrue(BrowserAdBlocker.shouldBlockHost("pagead2.googlesyndication.com", false, true))
        assertTrue(BrowserAdBlocker.shouldBlockHost("AD.DOUBLECLICK.NET.", false, true))

        assertFalse(BrowserAdBlocker.shouldBlockHost("pagead2.googlesyndication.com", true, true))
        assertFalse(BrowserAdBlocker.shouldBlockHost("pagead2.googlesyndication.com", false, false))
        assertFalse(BrowserAdBlocker.shouldBlockHost("www.wikipedia.org", false, true))
        assertFalse(BrowserAdBlocker.shouldBlockHost("", false, true))
        assertFalse(BrowserAdBlocker.shouldBlockHost(null, false, true))
    }
}
