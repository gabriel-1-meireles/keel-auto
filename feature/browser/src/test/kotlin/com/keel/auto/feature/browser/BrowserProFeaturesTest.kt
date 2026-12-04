package com.keel.auto.feature.browser

import android.view.MotionEvent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests covering Wave 1-4 pure-JVM browser components: UA normalization, same-tab bridge,
 * cookie-banner CSS, HTML5 media bridge, stream detector, Speed Dial HTML, multi-tab manager,
 * per-site settings/allowlist codecs, bookmarks JSON codec, packaged AdBlock asset, and
 * CarWebPresentation resilience contracts.
 *
 * @invariant INV-BRW-01 BrowserUrlValidator permits only http:// and https:// URLs.
 * @invariant INV-BRW-03 CarWebPresentation disables file/content access and multiple windows.
 */
class BrowserProFeaturesTest {
    @Test
    fun mobileUserAgentNormalizerStripsWebViewMarkersWithoutBreakingChromeVersion() {
        val raw =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/UQ1A; wv) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.0.0 Mobile Safari/537.36"
        val normalized = BrowserUserAgentPolicy.normalizeMobileUserAgent(raw)
        assertNotNull(normalized)
        assertFalse(normalized!!.contains("; wv"))
        assertFalse(normalized.contains("Version/4.0"))
        assertTrue(normalized.contains("Chrome/131.0.0.0"))
        assertTrue(normalized.contains("Mobile Safari/537.36"))
        assertNull(BrowserUserAgentPolicy.normalizeMobileUserAgent("   "))
    }

    @Test
    fun pageScriptsAndCookieBannerCssExposeSafePayloads() {
        assertTrue(BrowserPageScripts.SAME_TAB_LINK_BRIDGE_JS.contains("_blank"))
        assertTrue(BrowserPageScripts.SAME_TAB_LINK_BRIDGE_JS.contains("window.open"))
        assertTrue(BrowserPageScripts.SAME_TAB_LINK_BRIDGE_JS.contains("'https:'"))
        assertTrue(BrowserCookieBannerCss.CSS_RULES.contains("#onetrust-consent-sdk"))
        assertFalse(BrowserCookieBannerCss.CSS_RULES.contains("overflow:auto!important"))
        assertFalse(BrowserCookieBannerCss.CSS_RULES.contains("position:static!important"))
        assertTrue(BrowserCookieBannerCss.INJECT_JS.contains("__keel_cookie_banner_crusher"))
        assertTrue(BrowserCookieBannerCss.INJECT_JS.contains("document.querySelector"))
        assertTrue(BrowserCookieBannerCss.INJECT_JS.contains("__keel_cookie_scroll_unlock"))
        assertTrue(BrowserCookieBannerCss.INJECT_JS.contains("position==='fixed'"))
        assertTrue(BrowserCookieBannerCss.REMOVE_JS.contains("__keel_cookie_banner_crusher"))
        assertTrue(BrowserCookieBannerCss.REMOVE_JS.contains("__keel_cookie_scroll_unlock"))
    }

    @Test
    fun continuousScrollGestureMachineEmitsUninterruptedMoveStreamWithoutCancel() {
        val machine = ContinuousScrollGestureMachine()
        assertFalse(machine.isActive())

        val first =
            machine.onScrollDelta(
                anchorX = 240f,
                anchorY = 400f,
                deltaX = 0f,
                deltaY = -45f,
                viewportWidth = 1280f,
                viewportHeight = 720f,
                nowMs = 1000L
            )
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE), first.map { it.action })
        assertEquals(240f, first[0].x, 0.01f)
        assertEquals(400f, first[0].y, 0.01f)
        assertEquals(355f, first[1].y, 0.01f)
        assertTrue(machine.isActive())

        val second =
            machine.onScrollDelta(
                anchorX = 240f,
                anchorY = 400f,
                deltaX = 0f,
                deltaY = -50f,
                viewportWidth = 1280f,
                viewportHeight = 720f,
                nowMs = 1020L
            )
        assertEquals(listOf(MotionEvent.ACTION_MOVE), second.map { it.action })
        assertEquals(1000L, second.single().downTime)
        assertEquals(305f, second.single().y, 0.01f)
        assertTrue(second.none { it.action == MotionEvent.ACTION_CANCEL })

        // Approaching top edge (<= 24px) re-anchors cleanly via ACTION_UP -> ACTION_DOWN -> ACTION_MOVE.
        val edgeReanchor =
            machine.onScrollDelta(
                anchorX = 240f,
                anchorY = 400f,
                deltaX = 0f,
                deltaY = -290f,
                viewportWidth = 1280f,
                viewportHeight = 720f,
                nowMs = 1050L
            )
        assertEquals(
            listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE),
            edgeReanchor.map { it.action }
        )
        assertEquals(1050L, edgeReanchor[1].downTime)
        assertEquals(110f, edgeReanchor[2].y, 0.01f)
        assertTrue(edgeReanchor.none { it.action == MotionEvent.ACTION_CANCEL })

        val finished = machine.finishGesture(nowMs = 1200L, cancel = false)
        assertNotNull(finished)
        assertEquals(MotionEvent.ACTION_UP, finished!!.action)
        assertFalse(machine.isActive())
    }

    @Test
    fun resolveDensityDpiAdaptsMobileAndDesktopAcrossScreenWidths() {
        // Mobile mode (isDesktopMode = false) scales DPI up on 16:9 and ultrawide displays.
        assertEquals(160, OffscreenBrowserController.resolveDensityDpi(width = 800, isDesktopMode = false))
        assertEquals(240, OffscreenBrowserController.resolveDensityDpi(width = 1280, isDesktopMode = false))
        assertEquals(320, OffscreenBrowserController.resolveDensityDpi(width = 1816, isDesktopMode = false))

        // Desktop mode (isDesktopMode = true) always restores 160 dpi for full desktop CSS width.
        assertEquals(160, OffscreenBrowserController.resolveDensityDpi(width = 800, isDesktopMode = true))
        assertEquals(160, OffscreenBrowserController.resolveDensityDpi(width = 1280, isDesktopMode = true))
        assertEquals(160, OffscreenBrowserController.resolveDensityDpi(width = 1816, isDesktopMode = true))
    }

    @Test
    fun webMediaBridgeBuildsTransportScriptsAndParsesMediaStateJson() {
        assertTrue(WebMediaBridge.buildCommandScript(BrowserMediaCommand.Play).contains("m.play()"))
        assertTrue(WebMediaBridge.buildCommandScript(BrowserMediaCommand.Pause).contains("el.pause()"))
        assertTrue(WebMediaBridge.buildCommandScript(BrowserMediaCommand.TogglePlayPause).contains("m.paused"))
        assertTrue(WebMediaBridge.buildCommandScript(BrowserMediaCommand.SeekBySeconds(15)).contains("15"))
        assertTrue(WebMediaBridge.buildCommandScript(BrowserMediaCommand.SeekBySeconds(9999)).contains("300"))
        assertTrue(WebMediaBridge.buildCommandScript(BrowserMediaCommand.SetVolume(0.25f)).contains("0.25"))
        assertTrue(WebMediaBridge.buildCommandScript(BrowserMediaCommand.SetVolume(5f)).contains("1.00"))
        assertTrue(WebMediaBridge.buildCommandScript(BrowserMediaCommand.Next).contains(".ytp-next-button"))
        assertTrue(WebMediaBridge.buildCommandScript(BrowserMediaCommand.Previous).contains(".ytp-prev-button"))
        val fullscreenJs = WebMediaBridge.buildCommandScript(BrowserMediaCommand.EnterFullscreen)
        assertTrue(fullscreenJs.contains("requestFullscreen"))
        assertTrue(fullscreenJs.contains("webkitEnterFullscreen"))
        assertTrue(fullscreenJs.contains("__keel_cinema_video"))
        assertTrue(fullscreenJs.contains("VIDEO"))

        val parsed =
            WebMediaBridge.parseMediaStateResult(
                "{\"hasMedia\":true,\"isPlaying\":true,\"title\":\"Live Mix\"," +
                    "\"durationMs\":180000,\"positionMs\":42000}"
            )
        assertEquals(BrowserWebMediaState(true, true, "Live Mix", 180_000L, 42_000L), parsed)

        val quoted =
            WebMediaBridge.parseMediaStateResult(
                "\"{\\\"hasMedia\\\":true,\\\"isPlaying\\\":false,\\\"title\\\":\\\"Clip\\\"," +
                    "\\\"durationMs\\\":-1,\\\"positionMs\\\":0}\""
            )
        assertEquals(BrowserWebMediaState(true, false, "Clip", -1L, 0L), quoted)
        assertNull(WebMediaBridge.parseMediaStateResult("null"))
        assertNull(WebMediaBridge.parseMediaStateResult("invalid"))
    }

    @Test
    fun streamDetectorIdentifiesHlsDashMp4AndRejectsSegmentsAdsAndUnsafeSchemes() {
        val hls = BrowserStreamDetector.detect("https://cdn.example.com/live/master.m3u8?token=abc", "Canal 1")
        assertNotNull(hls)
        assertEquals("application/x-mpegURL", hls!!.mimeHint)
        assertEquals("Canal 1", hls.pageTitle)

        val dash = BrowserStreamDetector.detect("https://video.example.org/stream/manifest.mpd")
        assertEquals("application/dash+xml", dash?.mimeHint)

        val mp4 = BrowserStreamDetector.detect("https://media.example.org/movie.mp4")
        assertEquals("video/mp4", mp4?.mimeHint)

        assertNull(BrowserStreamDetector.detect("https://cdn.example.com/chunk01.ts"))
        assertNull(BrowserStreamDetector.detect("https://cdn.example.com/seg02.m4s"))
        assertNull(BrowserStreamDetector.detect("https://ads.doubleclick.net/video.mp4"))
        assertNull(BrowserStreamDetector.detect("javascript:alert(1)"))
        assertNull(BrowserStreamDetector.detect("file:///sdcard/video.mp4"))

        // Fast-path filters out static assets and segments without allocating URI
        assertFalse(BrowserStreamDetector.hasStreamCandidateHint("https://tviplayer.iol.pt/app.js"))
        assertFalse(BrowserStreamDetector.hasStreamCandidateHint("https://video-auth6.iol.pt/seg01.ts"))
        assertTrue(BrowserStreamDetector.hasStreamCandidateHint("https://video-auth6.iol.pt/live_tvi/playlist.m3u8"))

        // Header/cookie enrichment + origin derivation + master vs sub-playlist priority
        val master =
            BrowserStreamDetector.detect(
                rawUrl = "https://video-auth6.iol.pt/live_tvi/playlist.m3u8?wmsAuthSign=tok",
                pageTitle = "TVI Direto",
                userAgent = "Mozilla/5.0 Chrome/131.0.0.0",
                referer = "https://tviplayer.iol.pt/direto",
                cookie = "sid=1",
                skipAdBlockCheck = true
            )
        assertNotNull(master)
        assertTrue(master!!.isMasterPlaylist)
        assertEquals("https://tviplayer.iol.pt", master.origin)
        assertEquals("sid=1", master.cookie)
        assertFalse(master.toString().contains("sid=1"))
        assertTrue(master.toString().contains("<redacted>"))

        val subPlaylist =
            BrowserStreamDetector.detect(
                rawUrl = "https://video-auth6.iol.pt/live_tvi/chunklist_b1200000.m3u8",
                pageTitle = "TVI Direto",
                referer = "https://tviplayer.iol.pt/direto",
                skipAdBlockCheck = true
            )
        assertNotNull(subPlaylist)
        assertFalse(subPlaylist!!.isMasterPlaylist)
        assertFalse(BrowserStreamDetector.shouldReplace(master, subPlaylist))
        assertFalse(BrowserStreamDetector.shouldReplace(master, master.copy()))
        assertTrue(BrowserStreamDetector.shouldReplace(subPlaylist, master))

        val nimbleSub =
            BrowserStreamDetector.detect(
                rawUrl = "https://video-auth6.iol.pt/live_tvi/edge_servers/tvi-480p/chunks.m3u8?wmsAuthSign=tok",
                pageTitle = "TVI Direto",
                referer = "https://tviplayer.iol.pt/direto",
                skipAdBlockCheck = true
            )
        assertNotNull(nimbleSub)
        assertFalse(nimbleSub!!.isMasterPlaylist)
        assertFalse(BrowserStreamDetector.shouldReplace(master, nimbleSub))
    }

    @Test
    fun speedDialHtmlAppliesDesignOklchTokensEscapesXssAndDeduplicatesRecents() {
        val bookmarks =
            listOf(
                BrowserBookmark("yt", "YouTube <script>alert(1)</script>", "https://m.youtube.com"),
                BrowserBookmark("bad", "Bad", "javascript:alert(1)")
            )
        val history =
            listOf(
                BrowserHistoryEntry("https://m.youtube.com/", "YouTube", 10L),
                BrowserHistoryEntry("https://example.org/news", "News & Weather", 20L)
            )
        val darkHtml =
            BrowserSpeedDialHtml.buildHtml(bookmarks, history, BrowserSearchEngine.DUCKDUCKGO, isDarkMode = true)
        assertTrue(darkHtml.contains("oklch(0.125 0.010 240)"))
        assertTrue(darkHtml.contains("--border-control:"))
        assertTrue(darkHtml.contains(":focus-visible"))
        assertTrue(darkHtml.contains("'IBM Plex Sans'"))
        assertTrue(darkHtml.contains("KEEL_BLOCKED_SCHEME"))
        assertTrue(darkHtml.contains("u.protocol==='http:'||u.protocol==='https:'"))
        assertTrue(darkHtml.contains("https://duckduckgo.com/?q="))
        assertTrue(darkHtml.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertFalse(darkHtml.contains("<script>alert(1)</script>"))
        assertFalse(darkHtml.contains("javascript:alert(1)"))
        assertTrue(darkHtml.contains("News &amp; Weather"))

        val lightHtml =
            BrowserSpeedDialHtml.buildHtml(bookmarks, emptyList(), BrowserSearchEngine.GOOGLE, isDarkMode = false)
        assertTrue(lightHtml.contains("oklch(0.978 0.004 240)"))
    }

    @Test
    fun tabManagerCapsAtFourTabsSwitchesCleanlyAndResetsLastClosedTabToSpeedDial() {
        val manager = BrowserTabManager("https://www.google.com")
        assertEquals(1, manager.tabCount())

        val tab2 = manager.createTab("https://m.youtube.com")
        val tab3 = manager.createTab()
        val tab4 = manager.createTab("https://pt.wikipedia.org")
        assertNotNull(tab2)
        assertNotNull(tab3)
        assertNotNull(tab4)
        assertTrue(tab3!!.isSpeedDial)
        assertEquals(4, manager.tabCount())
        assertNull(manager.createTab("https://example.org"))

        assertEquals(tab2!!.id, manager.switchTab(tab2.id)?.id)
        assertTrue(manager.summaries().first { it.id == tab2.id }.isActive)

        manager.closeTab(tab2.id)
        manager.closeTab(tab3.id)
        manager.closeTab(tab4!!.id)
        assertEquals(1, manager.tabCount())

        val lastId = manager.activeTabId()
        val closedLast = manager.closeTab(lastId)
        assertNotNull(closedLast)
        assertEquals(1, manager.tabCount())
        assertTrue(manager.activeTab().isSpeedDial)
    }

    @Test
    fun siteSettingsResolverAndCodecsMergeOverridesAndAllowlist() {
        val overrides =
            mapOf(
                "app.plex.tv" to
                    BrowserSiteOverride("app.plex.tv", desktopMode = true, textZoom = 120, adBlockEnabled = true)
            )
        val encodedOverrides = BrowserSiteSettingsCodec.encodeOverrides(overrides)
        assertEquals(overrides, BrowserSiteSettingsCodec.decodeOverrides(encodedOverrides))

        val allowlist = setOf("news.example.com")
        val encodedAllowlist = BrowserSiteSettingsCodec.encodeHostSet(allowlist)
        assertEquals(allowlist, BrowserSiteSettingsCodec.decodeHostSet(encodedAllowlist))

        val effectivePlex =
            BrowserSiteSettingsResolver.resolve(
                url = "https://app.plex.tv/desktop",
                globalDesktopMode = false,
                globalTextZoom = 100,
                globalAdBlockEnabled = true,
                globalCookieBannerBlockEnabled = true,
                overrides = overrides,
                adBlockAllowlist = allowlist
            )
        assertTrue(effectivePlex.isDesktopMode)
        assertEquals(120, effectivePlex.textZoom)
        assertTrue(effectivePlex.hasOverride)

        val effectiveAllowlisted =
            BrowserSiteSettingsResolver.resolve(
                url = "https://sub.news.example.com/article",
                globalDesktopMode = false,
                globalTextZoom = 100,
                globalAdBlockEnabled = true,
                globalCookieBannerBlockEnabled = true,
                overrides = emptyMap(),
                adBlockAllowlist = allowlist
            )
        assertFalse(effectiveAllowlisted.isAdBlockEnabled)
        assertFalse(effectiveAllowlisted.isCookieBannerBlockEnabled)

        assertFalse(
            BrowserAdBlocker.shouldBlockHost(
                host = "ads.doubleclick.net",
                isForMainFrame = false,
                enabled = true,
                pageHost = "sub.news.example.com",
                allowlist = allowlist
            )
        )
        assertTrue(
            BrowserAdBlocker.shouldBlockHost(
                host = "ads.doubleclick.net",
                isForMainFrame = false,
                enabled = true,
                pageHost = "other.example.org",
                allowlist = allowlist
            )
        )
    }

    @Test
    fun bookmarksCodecSanitizesUnsafeSchemesAndRejectsMalformedJson() {
        val rawBookmarksJson =
            """[{"id":"a","title":"YouTube","url":"https://m.youtube.com"},""" +
                """{"id":"x","title":"XSS","url":"javascript:alert(1)"},""" +
                """{"id":"f","title":"File","url":"file:///etc/passwd"}]"""
        val decoded = BrowserBookmarksCodec.decode(rawBookmarksJson)
        assertEquals(listOf(BrowserBookmark("a", "YouTube", "https://m.youtube.com")), decoded)
        assertNull(BrowserBookmarksCodec.decode("{invalid}"))

        val hugeJson =
            (1..250).joinToString(prefix = "[", postfix = "]") { idx ->
                """{"id":"b$idx","title":"Site $idx","url":"https://site$idx.example.org"}"""
            }
        assertEquals(BrowserBookmarksCodec.MAX_BOOKMARKS, BrowserBookmarksCodec.decode(hugeJson)?.size)

        assertFalse(BrowserProtectedMediaPolicy.isTrustedHttpsOrigin("example.com"))
        assertTrue(BrowserProtectedMediaPolicy.isTrustedHttpsOrigin("https://example.com"))

        val redactedPass =
            WebInputBridge.parseInputRequestResult(
                """{"text":"supersecret","hint":"Password","isPassword":true,"submitOnDone":true}""",
                requestId = 99L
            )
        assertEquals("", redactedPass?.initialText)
        assertTrue(redactedPass?.isPassword == true)
    }

    @Test
    fun packagedAdBlockAssetContainsCuratedDomainsAndPresentationPreservesResilienceContracts() {
        val assetFile = resolveBrowserFile("src/main/assets/adblock_hosts.txt")
        val parsed = BrowserAdBlocker.parseDomainList(assetFile.readText())
        assertTrue("Expected curated adblock asset with >= 200 domains, got ${parsed.size}", parsed.size >= 200)
        assertTrue(parsed.contains("doubleclick.net"))
        assertTrue(parsed.contains("outbrain.com"))
        assertTrue(parsed.contains("adsterra.com"))
        assertTrue(parsed.contains("coinhive.com"))
        assertTrue(parsed.contains("clarity.ms"))
        assertFalse(parsed.contains("youtube.com"))
        assertFalse(parsed.contains("jwpcdn.com"))
        assertFalse(parsed.contains("iol.pt"))
        assertFalse(parsed.contains("tviplayer.iol.pt"))
        assertFalse(parsed.contains("akamaihd.net"))
        assertFalse(parsed.contains("cloudfront.net"))
        assertFalse(parsed.contains("fastly.net"))

        val presentationSrc =
            resolveBrowserFile("src/main/kotlin/com/keel/auto/feature/browser/CarWebPresentation.kt").readText()
        assertTrue(presentationSrc.contains("onRenderProcessGone"))
        assertTrue(presentationSrc.contains("onJsAlert"))
        assertTrue(presentationSrc.contains("onJsConfirm"))
        assertTrue(presentationSrc.contains("onJsPrompt"))
        assertTrue(presentationSrc.contains("onReceivedSslError"))
        assertTrue(presentationSrc.contains("onProgressChanged"))
        assertTrue(presentationSrc.contains("customViewHost.isActive()"))
        assertTrue(presentationSrc.contains("dismissPreservingSession"))
        assertTrue(presentationSrc.contains("fun dispatchFling("))
        assertTrue(presentationSrc.contains("fun dispatchScale("))
        assertTrue(presentationSrc.contains("zoomBy("))
        assertTrue(presentationSrc.contains("previousView.onPause()"))
        assertTrue(presentationSrc.contains("pauseTimers()"))
        assertTrue(presentationSrc.contains("resumeTimers()"))
        assertTrue(presentationSrc.contains("pauseActiveMediaForHandoff()"))
        assertTrue(presentationSrc.contains("hasStreamCandidateHint"))
        assertTrue(presentationSrc.contains("WebStreamSnifferBridge.INSTALL_SNIFFER_JS"))
    }

    @Test
    fun streamDetectorSupportsEncodedProxyUrlsAndDisguisedPlaylists() {
        val encodedProxyUrl = "https://proxy.example.com/v2?url=https%3A%2F%2Fcdn.example.net%2Fmaster%2Em3u8"
        assertTrue(BrowserStreamDetector.hasStreamCandidateHint(encodedProxyUrl))
        val detectedProxy = BrowserStreamDetector.detect(encodedProxyUrl, pageTitle = "Movie")
        assertNotNull(detectedProxy)
        assertEquals("application/x-mpegURL", detectedProxy?.mimeHint)

        val sniffedMaster =
            BrowserStreamDetector.detectFromContentSniffer(
                rawUrl = "https://proxy.watched.example/v2/stream/9f8a7b6c",
                contentType = "application/vnd.apple.mpegurl; charset=utf-8",
                isMasterPlaylist = true,
                pageTitle = "Interstellar",
                referer = "https://watched.example/movie/157336",
                cookie = "sid=secret"
            )
        assertNotNull(sniffedMaster)
        assertEquals("application/x-mpegURL", sniffedMaster?.mimeHint)
        assertTrue(sniffedMaster?.isMasterPlaylist == true)
        assertEquals("https://watched.example", sniffedMaster?.origin)
        assertFalse(sniffedMaster.toString().contains("sid=secret"))

        val sniffedVariant =
            BrowserStreamDetector.detectFromContentSniffer(
                rawUrl = "https://proxy.watched.example/v2/stream/variant-1080",
                contentType = "application/x-mpegURL",
                isMasterPlaylist = false
            )
        assertNotNull(sniffedVariant)
        assertFalse(BrowserStreamDetector.shouldReplace(sniffedMaster, sniffedVariant!!))

        val disguisedJpgPlaylist =
            BrowserStreamDetector.detectFromContentSniffer(
                rawUrl = "https://cdn.example.surf/m/5ea0f671.jpg?grant=token",
                contentType = "application/x-mpegURL",
                isMasterPlaylist = true,
                pageTitle = "Interstellar"
            )
        assertNotNull(disguisedJpgPlaylist)
        assertEquals("application/x-mpegURL", disguisedJpgPlaylist?.mimeHint)
    }

    @Test
    fun streamDetectorContentSnifferRejectsUnsafeUrlsAndSegments() {
        assertNull(
            BrowserStreamDetector.detectFromContentSniffer(
                rawUrl = "https://cdn.example.surf/m/seg001.ts",
                contentType = "application/x-mpegURL",
                isMasterPlaylist = false
            )
        )
        var cookieLookupCalled = false
        assertNull(
            BrowserStreamDetector.detectFromContentSniffer(
                rawUrl = "javascript:alert(1)",
                contentType = "application/x-mpegURL",
                isMasterPlaylist = true,
                cookieProvider = {
                    cookieLookupCalled = true
                    "sid=should-not-run"
                }
            )
        )
        assertFalse(cookieLookupCalled)
        assertNull(
            BrowserStreamDetector.detectFromContentSniffer(
                rawUrl = "https://ads.doubleclick.net/proxy/stream",
                contentType = "application/x-mpegURL",
                isMasterPlaylist = true
            )
        )
        assertNull(
            BrowserStreamDetector.detectFromContentSniffer(
                rawUrl = "https://proxy.watched.example/v2/stream/1",
                contentType = "text/html",
                isMasterPlaylist = false
            )
        )
        assertTrue(WebStreamSnifferBridge.INSTALL_SNIFFER_JS.contains("#EXTM3U"))
        assertTrue(WebStreamSnifferBridge.INSTALL_SNIFFER_JS.contains("#EXT-X-STREAM-INF"))
        assertTrue(WebStreamSnifferBridge.INSTALL_SNIFFER_JS.contains("getReader"))
        assertTrue(WebStreamSnifferBridge.INSTALL_SNIFFER_JS.contains("reader.cancel()"))
        assertTrue(WebStreamSnifferBridge.INSTALL_SNIFFER_JS.contains(WebStreamSnifferBridge.JS_BRIDGE_NAME))
    }

    private fun resolveBrowserFile(relativeFromModule: String): File {
        val resolved =
            listOf(
                File(relativeFromModule),
                File("feature/browser/$relativeFromModule")
            ).firstOrNull { it.isFile }
        return checkNotNull(resolved) { "Expected file at $relativeFromModule or feature/browser/$relativeFromModule" }
    }
}
