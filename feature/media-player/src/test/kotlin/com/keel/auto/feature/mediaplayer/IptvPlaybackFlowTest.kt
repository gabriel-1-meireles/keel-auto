package com.keel.auto.feature.mediaplayer

import android.content.Context
import android.content.ContextWrapper
import android.net.TestJvmUri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.FlagSet
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.BehindLiveWindowException
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStreamReader
import java.lang.reflect.Proxy
import java.net.CookieHandler
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * End-to-end IPTV playlist import + Media3 HTTP DataSource + playback recovery simulation tests.
 *
 * @invariant INV-MP-01 M3uPlaylistParser parses #EXTINF/#EXTVLCOPT/Kodi pipe headers safely with http/https only.
 * @invariant INV-MP-03 MediaPlayerController publishes immutable StateFlow<MediaPlayerUiState> across recovery flows.
 */
@OptIn(UnstableApi::class)
class IptvPlaybackFlowTest {
    private var previousCookieHandler: CookieHandler? = null

    @Before
    fun setUp() {
        previousCookieHandler = CookieHandler.getDefault()
        CookieHandler.setDefault(null)
        IptvHardwareTuning.clearSessionCookies()
    }

    @After
    fun tearDown() {
        CookieHandler.setDefault(previousCookieHandler)
        IptvHardwareTuning.clearSessionCookies()
    }

    @Test
    fun endToEndIptvHttpDataSourceRespectsCustomHeadersNeutralDefaultUaAndCookies() {
        SimulatedIptvServer().use { server ->
            val baseUrl = server.baseUrl
            val items = IptvHttpFetcher.fetchAndParseM3uUrl("$baseUrl/playlist.m3u", playlistId = "pl_sim")
            assertEquals(4, items.size)

            val headerRegistry = StreamHeaderRegistry()
            val factory = MediaPlayerEngine.createHeaderAwareDataSourceFactory(createPureJvmContext(), headerRegistry)

            // 1. Custom #EXTVLCOPT User-Agent + Origin + single-r http-referer must NOT be overwritten.
            val vlcItem = items[0]
            assertEquals("CustomAgent/3.0", vlcItem.userAgent)
            assertEquals("https://portal.test/", vlcItem.referer)
            assertEquals("https://portal.test", vlcItem.origin)
            assertEquals(
                "f80351a117ba3f17a26e0e8cd4dc00c4:a2226def4bc8f249de2daf36b7c12b1e",
                vlcItem.clearKeyDrm
            )
            headerRegistry.registerItems(items, activeItem = vlcItem)
            val resolvedVlcSpec =
                MediaPlayerEngine.applyRequestHeaders(DataSpec(TestJvmUri.of(vlcItem.uri)), headerRegistry)
            assertEquals("https://portal.test", resolvedVlcSpec.httpRequestHeaders["Origin"])
            assertEquals("CustomAgent/3.0", resolvedVlcSpec.httpRequestHeaders["User-Agent"])
            assertEquals("https://portal.test/", resolvedVlcSpec.httpRequestHeaders["Referer"])
            assertTrue(readFromDataSource(factory, vlcItem.uri).contains("#EXTM3U"))
            assertEquals(
                vlcItem.clearKeyDrm,
                headerRegistry.resolveClearKeyForUri(vlcItem.uri)
            )
            // Non-DRM sibling items in the same queue must NOT inherit the active item's ClearKey DRM.
            assertNull(headerRegistry.resolveClearKeyForUri(items[1].uri))
            val clearKeyJson = IptvPlaybackSupport.buildClearKeyJson(vlcItem.clearKeyDrm)
            assertNotNull(clearKeyJson)
            assertTrue(clearKeyJson.orEmpty().contains("\"kty\":\"oct\""))
            assertTrue(clearKeyJson.orEmpty().contains("\"type\":\"temporary\""))

            // 2. URL-encoded Kodi pipe headers must be decoded before sending to the server.
            val pipeItem = items[1]
            assertEquals("PipePlayer/2.0 Mobile", pipeItem.userAgent)
            assertEquals("https://pipe.test/", pipeItem.referer)
            headerRegistry.registerItems(items, activeItem = pipeItem)
            assertTrue(readFromDataSource(factory, pipeItem.uri).contains("#EXTM3U"))

            // 3. Default UA must be neutral (never advertise "IPTV" or Dalvik, which CDNs block with 403).
            headerRegistry.registerItems(items, activeItem = items[2])
            assertTrue(readFromDataSource(factory, items[2].uri).contains("#EXTM3U"))

            // 4. Cookie set during 302 redirect must be sent on the redirected HLS playlist and follow-up TS segment.
            headerRegistry.registerItems(items, activeItem = items[3])
            assertTrue(readFromDataSource(factory, items[3].uri).contains("seg1.ts"))
            assertEquals("TSDATA", readFromDataSource(factory, "$baseUrl/hls/seg1.ts"))
        }
    }

    @Test
    fun openingLiveIptvChannelUsesTimeUnsetAndRecoversFromFormatAndLiveWindowSourceErrors() {
        val fakePlayer = FlowFakePlayer()
        val controller = createFlowController(fakePlayer)
        val ch1 = controller.catalogItems[0]

        // Fresh channel selection must pass C.TIME_UNSET so live HLS starts at the live edge, not 0ms.
        assertTrue(controller.selectItem(ch1.id))
        assertEquals(C.TIME_UNSET, fakePlayer.lastStartPositionMs)
        assertEquals(0L, controller.uiState.value.positionMs)

        // ProgressiveMediaSource failing with UnrecognizedInputFormatException auto-retries as HLS.
        val formatErr =
            TestPlaybackException(
                message = "Source error",
                cause = UnrecognizedInputFormatException("None of the available extractors", TestJvmUri.of(ch1.uri)),
                errorCode = PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
            )
        fakePlayer.listener?.onPlayerError(formatErr)
        assertEquals(MediaPlayerStatus.BUFFERING, controller.uiState.value.status)
        assertNull(controller.uiState.value.errorMessage)
        assertEquals(MimeTypes.APPLICATION_M3U8, fakePlayer.lastMediaItems.single().localConfiguration?.mimeType)

        // BehindLiveWindowException auto-recovers up to 2 retries then surfaces ERROR cleanly.
        val beforeSeekDefault = fakePlayer.seekToDefaultPositionCount
        val behindErr =
            TestPlaybackException(
                message = "Source error",
                cause = BehindLiveWindowException(),
                errorCode = PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
            )
        fakePlayer.listener?.onPlayerError(behindErr)
        assertEquals(beforeSeekDefault + 1, fakePlayer.seekToDefaultPositionCount)
        assertEquals(MediaPlayerStatus.BUFFERING, controller.uiState.value.status)
        assertNull(controller.uiState.value.errorMessage)

        fakePlayer.listener?.onPlayerError(behindErr)
        assertEquals(beforeSeekDefault + 2, fakePlayer.seekToDefaultPositionCount)
        assertEquals(MediaPlayerStatus.BUFFERING, controller.uiState.value.status)

        fakePlayer.listener?.onPlayerError(behindErr)
        assertEquals(beforeSeekDefault + 2, fakePlayer.seekToDefaultPositionCount)
        assertEquals(MediaPlayerStatus.ERROR, controller.uiState.value.status)
        controller.release()
    }

    @Test
    fun browserHandoffPlayUriForwardsHeadersAndScopesCookieToMatchingDomainOnly() {
        val registry = StreamHeaderRegistry()
        val handoffItem =
            MediaSourceItem(
                id = "browser_live",
                title = "TVI Direto",
                uri = "https://video-auth6.iol.pt/live_tvi/live_tvi/playlist.m3u8",
                userAgent = "Mozilla/5.0 Chrome/131.0.0.0",
                referer = "https://tviplayer.iol.pt/direto",
                origin = "https://tviplayer.iol.pt",
                cookie = "sid=abc123; wmsAuth=xyz\r\nX-Injected: bad"
            )
        registry.registerItems(listOf(handoffItem), activeItem = handoffItem)

        val exactSpec =
            MediaPlayerEngine.applyRequestHeaders(DataSpec(TestJvmUri.of(handoffItem.uri)), registry)
        assertEquals("Mozilla/5.0 Chrome/131.0.0.0", exactSpec.httpRequestHeaders["User-Agent"])
        assertEquals("https://tviplayer.iol.pt/direto", exactSpec.httpRequestHeaders["Referer"])
        assertEquals("https://tviplayer.iol.pt", exactSpec.httpRequestHeaders["Origin"])
        assertEquals("sid=abc123; wmsAuth=xyzX-Injected: bad", exactSpec.httpRequestHeaders["Cookie"])

        val subdomainSpec =
            MediaPlayerEngine.applyRequestHeaders(
                DataSpec(TestJvmUri.of("https://edge.video-auth6.iol.pt/live_tvi/seg01.ts")),
                registry
            )
        assertEquals("sid=abc123; wmsAuth=xyzX-Injected: bad", subdomainSpec.httpRequestHeaders["Cookie"])

        val crossDomainSpec =
            MediaPlayerEngine.applyRequestHeaders(
                DataSpec(TestJvmUri.of("https://thirdparty.example.net/redirect/seg01.ts")),
                registry
            )
        assertNull(crossDomainSpec.httpRequestHeaders["Cookie"])
        assertEquals("https://tviplayer.iol.pt/direto", crossDomainSpec.httpRequestHeaders["Referer"])

        // HTTPS -> HTTP downgrade must also suppress Secure browser cookies on the same host
        val downgradeSpec =
            MediaPlayerEngine.applyRequestHeaders(
                DataSpec(TestJvmUri.of("http://video-auth6.iol.pt/live_tvi/seg01.ts")),
                registry
            )
        assertNull(downgradeSpec.httpRequestHeaders["Cookie"])

        val fakePlayer = FlowFakePlayer()
        val controller = createFlowController(fakePlayer)
        assertTrue(
            controller.playUri(
                uri = handoffItem.uri,
                title = "TVI Direto",
                userAgent = handoffItem.userAgent,
                referer = handoffItem.referer,
                origin = handoffItem.origin,
                cookie = "sid=abc123"
            )
        )
        val current = controller.uiState.value.currentItem
        assertNotNull(current)
        assertEquals(handoffItem.referer, current!!.referer)
        assertEquals(handoffItem.origin, current.origin)
        assertEquals("sid=abc123", current.cookie)
        controller.release()
    }

    @Test
    fun redirectCookieScrubInterceptorStripsCrossHostAndDowngradeAndRedactsToString() {
        val registry = StreamHeaderRegistry()
        val handoffItem =
            MediaSourceItem(
                id = "browser_live",
                title = "TVI Direto",
                uri = "https://video-auth6.iol.pt/live_tvi/live_tvi/playlist.m3u8",
                cookie = "sid=abc123"
            )
        registry.registerItems(listOf(handoffItem), activeItem = handoffItem)

        assertTrue(!handoffItem.toString().contains("abc123"))
        assertTrue(handoffItem.toString().contains("<redacted>"))
        val resolvedHeaders = registry.resolveForUri(handoffItem.uri)
        assertNotNull(resolvedHeaders)
        assertTrue(!resolvedHeaders.toString().contains("abc123"))
        assertTrue(resolvedHeaders.toString().contains("<redacted>"))

        val interceptor = RedirectCookieScrubInterceptor(registry)
        val sameHostCaptured = runInterceptor(interceptor, "https://edge.video-auth6.iol.pt/seg.ts", "sid=abc123")
        assertEquals("sid=abc123", sameHostCaptured.header("Cookie"))
        val crossHostCaptured = runInterceptor(interceptor, "https://other-cdn.example.net/seg.ts", "sid=abc123")
        assertNull(crossHostCaptured.header("Cookie"))
        val httpDowngradeCaptured = runInterceptor(interceptor, "http://video-auth6.iol.pt/seg.ts", "sid=abc123")
        assertNull(httpDowngradeCaptured.header("Cookie"))
    }

    private fun runInterceptor(interceptor: Interceptor, url: String, cookie: String): Request {
        var proceeded: Request? = null
        val initial = Request.Builder().url(url).header("Cookie", cookie).build()
        val chain =
            Proxy.newProxyInstance(
                Interceptor.Chain::class.java.classLoader,
                arrayOf(Interceptor.Chain::class.java)
            ) { _, method, args ->
                when (method.name) {
                    "request" -> initial
                    "proceed" -> {
                        val req = args!![0] as Request
                        proceeded = req
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .build()
                    }
                    else -> null
                }
            } as Interceptor.Chain
        interceptor.intercept(chain)
        return checkNotNull(proceeded)
    }

    @Test
    fun queueTransitionUpdatesSegmentHeadersXtreamFallsBackToTsAndErrorsReportHttpStatus() {
        val fakePlayer = FlowFakePlayer()
        val controller = createFlowController(fakePlayer)
        val ch1 = controller.catalogItems[0]
        val ch2 = controller.catalogItems[1]

        // Queue track transition updates active fallback headers for HLS segments.
        assertTrue(controller.selectItem(ch1.id))
        fakePlayer.markPlaying(index = 1)
        assertEquals("ChannelTwoAgent", controller.resolveHeadersForUri("http://cdn.test/ch2/seg1.ts")?.userAgent)

        // Non-zero index channel (ch2) recovering via Xtream .m3u8 -> .ts keeps queue, currentItem & headers synced.
        assertTrue(controller.selectItem(ch2.id))
        fakePlayer.listener?.onPlayerError(httpStatusError(404, ch2.uri))
        assertEquals(MediaPlayerStatus.BUFFERING, controller.uiState.value.status)
        assertEquals(
            "http://iptv.test/live/user/pass/202.ts",
            fakePlayer.lastMediaItems.single().localConfiguration?.uri?.toString()
        )
        fakePlayer.markPlaying(index = 0)
        assertEquals(MediaPlayerStatus.PLAYING, controller.uiState.value.status)
        assertEquals(ch2.id, controller.uiState.value.currentItem?.id)
        assertEquals("http://iptv.test/live/user/pass/202.ts", controller.uiState.value.currentItem?.uri)
        assertEquals(1, controller.uiState.value.queue.size)
        assertEquals("ChannelTwoAgent", controller.resolveHeadersForUri("http://cdn.test/ch2/seg2.ts")?.userAgent)

        fakePlayer.listener?.onPlayerError(httpStatusError(403, "http://iptv.test/live/user/pass/202.ts"))
        assertEquals(MediaPlayerStatus.ERROR, controller.uiState.value.status)
        assertTrue(
            "Expected actionable HTTP 403 diagnostic, got: ${controller.uiState.value.errorMessage}",
            controller.uiState.value.errorMessage.orEmpty().contains("403")
        )
        controller.release()
    }

    @Test
    fun nonZeroQueueMimeFallbackManifestFallbackCrlfSanitizationAndCredentialRedaction() {
        val fakePlayer = FlowFakePlayer()
        val controller = createFlowController(fakePlayer)
        val ch2 = controller.catalogItems[1]

        // Non-zero index channel recovering via MIME override (manifest parse -> VIDEO_MP2T) stays synced on notifyEvents.
        assertTrue(controller.selectItem(ch2.id))
        val manifestErr =
            TestPlaybackException(
                message = "Source error",
                cause = IllegalStateException("Input does not start with #EXTM3U"),
                errorCode = PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED
            )
        fakePlayer.listener?.onPlayerError(manifestErr)
        assertEquals(MimeTypes.VIDEO_MP2T, fakePlayer.lastMediaItems.single().localConfiguration?.mimeType)
        fakePlayer.markPlaying(index = 0)
        assertEquals(MediaPlayerStatus.PLAYING, controller.uiState.value.status)
        assertEquals(ch2.id, controller.uiState.value.currentItem?.id)
        assertEquals(1, controller.uiState.value.queue.size)
        assertEquals("ChannelTwoAgent", controller.resolveHeadersForUri("http://cdn.test/ch2/seg3.ts")?.userAgent)

        // CRLF injection via %0D%0A in Kodi pipe headers must be stripped, and playUri forwards Origin.
        val (_, pipeHeaders) =
            M3uPlaylistParser.splitPipeHeaders(
                "https://cdn.test/ch.m3u8|User-Agent=Safe%0D%0AEvil:1&Referer=https%3A%2F%2Fok.test%2F%0AX"
            )
        assertEquals("SafeEvil:1", pipeHeaders.userAgent)
        assertEquals("https://ok.test/X", pipeHeaders.referer)
        val directUrl = "https://cdn.test/direct.m3u8|Origin=https://site.test&Referer=https://site.test/"
        assertTrue(controller.playUri(directUrl))
        assertEquals("https://site.test", controller.resolveHeadersForUri("https://cdn.test/direct.m3u8")?.origin)

        // Fallback error messages must redact Xtream path passwords, query passwords, and URL userinfo passwords.
        val leakyUrl =
            "Failed https://alice:TopSecret1@iptv.test/live/alice/TopSecret2/99.m3u8?password=TopSecret3&ok=1"
        val leakyErr =
            TestPlaybackException(
                "Source error",
                IllegalStateException(leakyUrl),
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED
            )
        val formatted = IptvPlaybackSupport.formatPlaybackError(leakyErr, fallback = "Erro")
        assertTrue(!formatted.contains("TopSecret1"))
        assertTrue(!formatted.contains("TopSecret2"))
        assertTrue(!formatted.contains("TopSecret3"))
        controller.release()
    }

    private fun createFlowController(fakePlayer: FlowFakePlayer): MediaPlayerController {
        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = { fakePlayer.asProxy() },
                mainDispatcher = { action -> action() }
            ).apply {
                mediaItemMapper = { item ->
                    MediaItem.Builder().setMediaId(item.id).setUri(TestJvmUri.of(item.uri)).build()
                }
            }
        val playlist =
            """
            #EXTM3U
            #EXTINF:-1 group-title="Portugal",Extensionless Channel
            http://iptv.test/live/user/pass/101
            #EXTINF:-1 group-title="Portugal",Xtream HLS Channel
            #EXTVLCOPT:http-user-agent=ChannelTwoAgent
            http://iptv.test/live/user/pass/202.m3u8
            """.trimIndent()
        assertEquals(2, controller.importM3uContent(playlist))
        return controller
    }

    private fun readFromDataSource(factory: androidx.media3.datasource.DataSource.Factory, url: String): String {
        val dataSource = factory.createDataSource()
        val output = ByteArrayOutputStream()
        try {
            dataSource.open(DataSpec(TestJvmUri.of(url)))
            val buffer = ByteArray(1024)
            while (true) {
                val read = dataSource.read(buffer, 0, buffer.size)
                if (read < 0) break
                output.write(buffer, 0, read)
            }
        } finally {
            dataSource.close()
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun httpStatusError(code: Int, url: String): PlaybackException {
        val cause =
            HttpDataSource.InvalidResponseCodeException(
                code,
                "HTTP $code",
                null,
                emptyMap(),
                DataSpec(TestJvmUri.of(url)),
                ByteArray(0)
            )
        return TestPlaybackException("Source error", cause, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
    }

    private fun createPureJvmContext(): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this

        override fun getSystemService(name: String): Any? = null
    }

    private class TestPlaybackException(message: String, cause: Throwable?, errorCode: Int) :
        PlaybackException(message, cause, errorCode, allocateStub(Bundle::class.java), 0L)

    private class SimulatedIptvServer : Closeable {
        private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val baseUrl: String = "http://127.0.0.1:${serverSocket.localPort}"

        @Volatile
        private var running = true
        private val thread =
            Thread({ serveLoop() }, "iptv-test-server").apply {
                isDaemon = true
                start()
            }

        private fun serveLoop() {
            while (running) {
                val client =
                    try {
                        serverSocket.accept()
                    } catch (_: SocketException) {
                        break
                    }
                client.use(::handleClient)
            }
        }

        private fun handleClient(socket: Socket) {
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val path = requestLine.split(' ').getOrNull(1).orEmpty()
            val headers = LinkedHashMap<String, String>()
            var line = reader.readLine()
            while (!line.isNullOrEmpty()) {
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
                line = reader.readLine()
            }
            val (status, extraHeaders, body) = route(path, headers)
            val bytes = body.toByteArray(Charsets.UTF_8)
            val head =
                buildString {
                    append("HTTP/1.1 $status\r\n")
                    extraHeaders.forEach { (k, v) -> append("$k: $v\r\n") }
                    append("Content-Length: ${bytes.size}\r\n")
                    append("Connection: close\r\n\r\n")
                }
            socket.getOutputStream().apply {
                write(head.toByteArray(Charsets.UTF_8))
                write(bytes)
                flush()
            }
        }

        private fun route(path: String, headers: Map<String, String>): Triple<String, Map<String, String>, String> {
            val ua = headers["user-agent"].orEmpty()
            val cookie = headers["cookie"].orEmpty()
            return when (path) {
                "/playlist.m3u" ->
                    if (isBlockedUa(ua)) {
                        Triple("403 Forbidden", emptyMap(), "Blocked UA: $ua")
                    } else {
                        Triple("200 OK", emptyMap(), samplePlaylist())
                    }
                "/stream/vlcopt.m3u8" ->
                    checkHeaders(
                        headers = headers,
                        expectedUa = "CustomAgent/3.0",
                        expectedRef = "https://portal.test/",
                        expectedOrigin = "https://portal.test"
                    )
                "/stream/pipe.m3u8" ->
                    checkHeaders(
                        headers = headers,
                        expectedUa = "PipePlayer/2.0 Mobile",
                        expectedRef = "https://pipe.test/"
                    )
                "/stream/cdn.m3u8" ->
                    if (isBlockedUa(ua)) {
                        Triple("403 Forbidden", emptyMap(), "WAF blocked UA: $ua")
                    } else {
                        Triple("200 OK", emptyMap(), "#EXTM3U\n#EXTINF:4,\nseg.ts\n")
                    }
                "/live/cookie-ch" ->
                    Triple(
                        "302 Found",
                        mapOf(
                            "Set-Cookie" to "iptv_tok=valid42; Path=/",
                            "Location" to "$baseUrl/hls/cookie-ch.m3u8"
                        ),
                        ""
                    )
                "/hls/cookie-ch.m3u8" ->
                    if (cookie.contains("iptv_tok=valid42")) {
                        Triple("200 OK", emptyMap(), "#EXTM3U\n#EXTINF:4,\nseg1.ts\n")
                    } else {
                        Triple("403 Forbidden", emptyMap(), "Missing session cookie")
                    }
                "/hls/seg1.ts" ->
                    if (cookie.contains("iptv_tok=valid42")) {
                        Triple("200 OK", emptyMap(), "TSDATA")
                    } else {
                        Triple("403 Forbidden", emptyMap(), "Missing segment cookie")
                    }
                else -> Triple("404 Not Found", emptyMap(), "Not found")
            }
        }

        private fun samplePlaylist(): String =
            """
            #EXTM3U
            #EXTINF:-1 group-title="PT",VLC Opt Channel
            #EXTVLCOPT:http-user-agent="CustomAgent/3.0"
            #EXTVLCOPT:http-origin=https://portal.test
            #EXTVLCOPT:http-referer=https://portal.test/
            #KODIPROP:inputstream.adaptive.drm_legacy=org.w3.clearkey|$CLEARKEY_HEX_SAMPLE
            $baseUrl/stream/vlcopt.m3u8
            #EXTINF:-1 group-title="PT",Pipe Encoded Channel
            $baseUrl/stream/pipe.m3u8|User-Agent=PipePlayer%2F2.0%20Mobile&Referer=https%3A%2F%2Fpipe.test%2F
            #EXTINF:-1 group-title="PT",CDN Channel
            $baseUrl/stream/cdn.m3u8
            #EXTINF:-1 group-title="PT",Cookie Redirect Channel
            $baseUrl/live/cookie-ch
            """.trimIndent()

        private fun checkHeaders(
            headers: Map<String, String>,
            expectedUa: String,
            expectedRef: String,
            expectedOrigin: String = ""
        ): Triple<String, Map<String, String>, String> {
            val ua = headers["user-agent"].orEmpty()
            val ref = headers["referer"].orEmpty()
            val origin = headers["origin"].orEmpty()
            val originMatches = expectedOrigin.isEmpty() || origin == expectedOrigin
            return if (ua == expectedUa && ref == expectedRef && originMatches) {
                Triple("200 OK", emptyMap(), "#EXTM3U\n#EXTINF:4,\nseg.ts\n")
            } else {
                Triple("403 Forbidden", emptyMap(), "Bad headers ua=$ua ref=$ref origin=$origin")
            }
        }

        private fun isBlockedUa(ua: String): Boolean =
            ua.isBlank() || ua.contains("IPTV", ignoreCase = true) || ua.contains("Dalvik", ignoreCase = true)

        override fun close() {
            running = false
            runCatching { serverSocket.close() }
            thread.join(1_000L)
        }
    }

    private class FlowFakePlayer {
        var playbackState: Int = Player.STATE_IDLE
        var isPlaying: Boolean = false
        var playWhenReady: Boolean = false
        var currentMediaItemIndex: Int = 0
        var lastStartPositionMs: Long = 0L
        var lastMediaItems: List<MediaItem> = emptyList()
        var seekToDefaultPositionCount: Int = 0
        var listener: Player.Listener? = null
        private var proxy: Player? = null

        fun markPlaying(index: Int) {
            currentMediaItemIndex = index
            playbackState = Player.STATE_READY
            isPlaying = true
            playWhenReady = true
            notifyEvents()
        }

        fun notifyEvents() {
            val active = proxy
            assertNotNull(active)
            listener?.onEvents(active!!, Player.Events(FlagSet.Builder().build()))
        }

        fun asProxy(): Player {
            proxy?.let { return it }
            val created =
                Proxy.newProxyInstance(
                    Player::class.java.classLoader,
                    arrayOf(Player::class.java)
                ) { _, method, args ->
                    handleGetter(method.name)
                        ?: handleAction(method.name, args)
                        ?: defaultReturn(method.returnType)
                } as Player
            proxy = created
            return created
        }

        private fun handleGetter(name: String): Any? = when (name) {
            "getPlaybackState" -> playbackState
            "isPlaying" -> isPlaying
            "getPlayWhenReady" -> playWhenReady
            "getDuration" -> C.TIME_UNSET
            "getCurrentPosition" -> 0L
            "getCurrentMediaItemIndex" -> currentMediaItemIndex
            "getMediaItemCount" -> lastMediaItems.size
            "isCurrentMediaItemLive" -> true
            "getPlayerError" -> null
            else -> null
        }

        @Suppress("UNCHECKED_CAST")
        private fun handleAction(name: String, args: Array<Any?>?): Any? = when (name) {
            "addListener" -> Unit.also { listener = args?.firstOrNull() as? Player.Listener }
            "removeListener" -> Unit.also { listener = null }
            "setMediaItems" -> Unit.also {
                lastMediaItems = (args?.getOrNull(0) as? List<MediaItem>).orEmpty()
                currentMediaItemIndex = args?.getOrNull(1) as? Int ?: 0
                lastStartPositionMs = args?.getOrNull(2) as? Long ?: 0L
            }
            "seekToDefaultPosition" -> Unit.also { seekToDefaultPositionCount++ }
            else -> null
        }

        private fun defaultReturn(type: Class<*>): Any? = when (type) {
            java.lang.Boolean.TYPE -> false
            java.lang.Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            java.lang.Float.TYPE -> 0f
            java.lang.Double.TYPE -> 0.0
            else -> null
        }
    }

    private companion object {
        const val CLEARKEY_HEX_SAMPLE =
            "f80351a117ba3f17a26e0e8cd4dc00c4:a2226def4bc8f249de2daf36b7c12b1e"

        @Suppress("UNCHECKED_CAST")
        fun <T> allocateStub(clazz: Class<T>): T {
            val unsafeClass = Class.forName("sun.misc.Unsafe")
            val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
            val unsafe = field.get(null)
            return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, clazz) as T
        }
    }
}
