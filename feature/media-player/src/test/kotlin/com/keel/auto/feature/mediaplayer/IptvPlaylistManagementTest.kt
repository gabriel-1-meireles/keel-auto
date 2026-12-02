package com.keel.auto.feature.mediaplayer

import android.content.Context
import android.content.ContextWrapper
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IptvPlaylistManagementTest {
    @Test
    fun m3uParserExtractsLogosTvgIdVlcOptAndPipeHeadersAndSanitizesUnsafeUrls() {
        // @invariant INV-MP-01
        val playlist =
            """
            #EXTM3U
            #EXTINF:-1 tvg-id="rtp1.pt" tvg-logo="https://cdn.example.com/rtp1.png" group-title="Portugal",RTP 1
            #EXTVLCOPT:http-user-agent=KeelTV/2.0
            #EXTVLCOPT:http-referrer=https://origin.example.com/
            https://streams.example.com/rtp1.m3u8
            #EXTINF:-1 tvg-logo="javascript:alert(1)" group-title="News",News HD
            https://streams.example.com/news.m3u8|User-Agent=PipeAgent/1.0&Referer=https://pipe.example.com/
            #EXTINF:-1 group-title="Blocked",Unsafe
            javascript:evil()
            """.trimIndent()

        val parsed =
            M3uPlaylistParser.parse(
                playlistContent = playlist,
                playlistId = "pl_demo",
                defaultHeaders = StreamHttpHeaders(userAgent = "FallbackUA/1.0", referer = "https://fallback.test/")
            )

        assertEquals(2, parsed.size)
        val first = parsed[0]
        assertEquals("RTP 1", first.title)
        assertEquals("Portugal", first.groupTitle)
        assertEquals("pl_demo", first.playlistId)
        assertEquals("https://cdn.example.com/rtp1.png", first.logoUrl)
        assertEquals("rtp1.pt", first.tvgId)
        assertEquals("KeelTV/2.0", first.userAgent)
        assertEquals("https://origin.example.com/", first.referer)

        val second = parsed[1]
        assertEquals("News HD", second.title)
        assertEquals("https://streams.example.com/news.m3u8", second.uri)
        assertEquals("", second.logoUrl)
        assertEquals("PipeAgent/1.0", second.userAgent)
        assertEquals("https://pipe.example.com/", second.referer)
    }

    @Test
    fun streamingM3uParserHandlesLargeStreamsAndEnforcesByteLimit() {
        // @invariant INV-MP-01
        val content =
            buildString {
                appendLine("#EXTM3U")
                repeat(200) { idx ->
                    appendLine("#EXTINF:-1 group-title=\"Group ${idx % 5}\",Channel $idx")
                    appendLine("https://stream.example.com/ch$idx.m3u8")
                }
            }
        val items =
            IptvHttpFetcher.parseM3uFromStream(
                inputStream = ByteArrayInputStream(content.toByteArray(Charsets.UTF_8)),
                playlistId = "pl_stream",
                defaultHeaders = StreamHttpHeaders(userAgent = "StreamUA/1.0"),
                maxBytes = 1024 * 1024
            )
        assertEquals(200, items.size)
        assertEquals("StreamUA/1.0", items.first().userAgent)

        var limitExceeded = false
        try {
            IptvHttpFetcher.parseM3uFromStream(
                inputStream = ByteArrayInputStream(content.toByteArray(Charsets.UTF_8)),
                maxBytes = 128
            )
        } catch (_: IOException) {
            limitExceeded = true
        }
        assertTrue(limitExceeded)
    }

    @Test
    fun xtreamClientParsesAccountMetadataCategoriesLiveStreamsAndRedactsSecrets() {
        val server = "https://xtream.example.com:8080"
        val user = "demoUser"
        val pass = "SuperSecretPass99"
        val responses =
            mapOf(
                "$server/player_api.php?username=$user&password=$pass" to
                    """
                    {
                      "user_info": {
                        "auth": 1,
                        "status": "Active",
                        "exp_date": "1893456000",
                        "active_cons": "1",
                        "max_connections": "3",
                        "allowed_output_formats": ["m3u8", "ts"]
                      },
                      "server_info": { "server_protocol": "https" }
                    }
                    """.trimIndent(),
                "$server/player_api.php?username=$user&password=$pass&action=get_live_categories" to
                    """[{"category_id":"10","category_name":"Desporto"},""" +
                    """{"category_id":"20","category_name":"Noticias"}]""",
                "$server/player_api.php?username=$user&password=$pass&action=get_live_streams" to
                    """
                    [
                      {"stream_id": 101, "name": "Sport TV 1", "category_id": "10",
                       "stream_icon": "https://img.example.com/s1.png", "epg_channel_id": "sport1"},
                      {"stream_id": 102, "name": "CNN PT", "category_id": "20",
                       "stream_icon": "file:///etc/passwd", "epg_channel_id": "cnnpt"}
                    ]
                    """.trimIndent()
            )
        val client = XtreamCodesClient { url, _ -> responses[url] ?: throw IOException("404 for $url") }
        val result =
            client.fetchLiveCatalog(
                rawServerUrl = "$server/player_api.php",
                username = user,
                password = pass,
                playlistId = "pl_xt",
                headers = StreamHttpHeaders(userAgent = "KeelXtream/1.0")
            )

        assertEquals("Active", result.accountInfo.status)
        assertEquals(1893456000L, result.accountInfo.expiresAtEpochSec)
        assertEquals(1, result.accountInfo.activeConnections)
        assertEquals(3, result.accountInfo.maxConnections)
        assertEquals(2, result.items.size)
        assertEquals("Desporto", result.items[0].groupTitle)
        assertEquals("https://img.example.com/s1.png", result.items[0].logoUrl)
        assertEquals("$server/live/$user/$pass/101.m3u8", result.items[0].uri)
        assertEquals("KeelXtream/1.0", result.items[0].userAgent)
        assertEquals("", result.items[1].logoUrl)
    }

    @Test
    fun xtreamClientRedactsPasswordFromErrors() {
        val pass = "SuperSecretPass99"
        val failingClient = XtreamCodesClient { url, _ -> throw IOException("Failed calling $url") }
        var caughtMessage = ""
        try {
            failingClient.fetchLiveCatalog("https://xtream.example.com:8080", "demoUser", pass, "pl_xt")
        } catch (error: IOException) {
            caughtMessage = error.message.orEmpty()
        }
        assertFalse(caughtMessage.contains(pass))
        assertTrue(caughtMessage.contains("***"))
    }

    @Test
    fun managedPlaylistSmartSyncPreservesFavoritesFiltersHiddenGroupsAndDeletesCleanly() {
        var version = 1
        val url = "https://iptv.example.com/pt.m3u"
        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                mainDispatcher = { action -> action() },
                httpTextFetcher = { target ->
                    if (target != url) throw IOException("Unexpected $target")
                    sampleSyncM3u(version)
                }
            )
        val created =
            awaitOp { cb ->
                controller.createPlaylist(
                    PlaylistCreateRequest(
                        "Minha Lista PT",
                        PlaylistSourceType.M3U_URL,
                        url,
                        autoRefreshIntervalHours = 24
                    ),
                    cb
                )
            }
        val playlistId = created.playlistId.orEmpty()
        assertNotNull(created.playlistId)
        assertNull(created.errorMessage)
        assertEquals(2, created.itemCount)

        val sport1Id = controller.uiState.value.catalog.first { it.title == "Sport 1" }.id
        assertTrue(controller.toggleFavorite(sport1Id))

        version = 2
        val refreshed = awaitOp { cb -> controller.refreshPlaylist(playlistId, cb) }
        assertNull(refreshed.errorMessage)
        assertEquals(2, refreshed.itemCount)
        assertEquals(1, refreshed.addedCount)
        val sport1After = controller.uiState.value.catalog.first { it.uri == "https://cdn.example.com/sport1.m3u8" }
        assertEquals("Sport 1 HD", sport1After.title)
        assertEquals(MediaCategory.FAVORITES, sport1After.category)
        assertTrue(controller.uiState.value.catalog.none { it.title == "Cartoons" })

        assertTrue(controller.setPlaylistHiddenGroupsSync(playlistId, setOf("News")))
        assertEquals(1, controller.uiState.value.totalCatalogCount)
        assertEquals(listOf("Sports"), controller.uiState.value.visibleGroups)
        assertTrue(controller.queryCatalog(CatalogQueryFilter(searchQuery = "News")).isEmpty())

        var groupCounts: List<PlaylistGroupCount> = emptyList()
        controller.loadPlaylistGroups(playlistId) { groupCounts = it }
        assertEquals(2, groupCounts.size)
        assertTrue(groupCounts.first { it.groupTitle == "News" }.hidden)

        controller.setPlaylistEnabled(playlistId, false)
        assertEquals(0, controller.uiState.value.totalCatalogCount)
        controller.setPlaylistEnabled(playlistId, true)
        assertEquals(1, controller.uiState.value.totalCatalogCount)

        controller.deletePlaylist(playlistId)
        assertTrue(controller.uiState.value.playlists.isEmpty())
        assertEquals(0, controller.uiState.value.totalCatalogCount)
        controller.release()
    }

    private fun sampleSyncM3u(version: Int): String = if (version == 1) {
        """
        #EXTM3U
        #EXTINF:-1 group-title="Sports",Sport 1
        https://cdn.example.com/sport1.m3u8
        #EXTINF:-1 group-title="Kids",Cartoons
        https://cdn.example.com/kids.m3u8
        """.trimIndent()
    } else {
        """
        #EXTM3U
        #EXTINF:-1 group-title="Sports",Sport 1 HD
        https://cdn.example.com/sport1.m3u8
        #EXTINF:-1 group-title="News",News 24
        https://cdn.example.com/news24.m3u8
        """.trimIndent()
    }

    @Test
    fun streamHeaderRegistryStoresAndClearsPerUriHeaders() {
        val headerRegistry = StreamHeaderRegistry()
        val (cleanUri, pipeHeaders) =
            M3uPlaylistParser.splitPipeHeaders(
                "https://cdn.example.com/pipe.m3u8|User-Agent=CustomUA&Referer=https://r.test"
            )
        headerRegistry.registerItems(
            listOf(
                MediaSourceItem(
                    id = "pipe1",
                    title = "Pipe",
                    uri = cleanUri,
                    userAgent = pipeHeaders.userAgent,
                    referer = pipeHeaders.referer
                )
            )
        )
        assertEquals("CustomUA", headerRegistry.resolveForUri("https://cdn.example.com/pipe.m3u8")?.userAgent)
        assertEquals("https://r.test", headerRegistry.resolveForUri("https://cdn.example.com/pipe.m3u8")?.referer)
        headerRegistry.clear()
        assertNull(headerRegistry.resolveForUri("https://cdn.example.com/pipe.m3u8"))
    }

    @Test
    fun iptvDatabasePermitsSynchronousUiLookupsAndSelectItemBoundsExoPlayerQueue() {
        // @invariant INV-MP-03
        val dbSource =
            java.io.File(
                "src/main/kotlin/com/keel/auto/feature/mediaplayer/db/IptvDatabase.kt"
            ).readText()
        assertTrue(
            "IptvDatabase must allow synchronous main-thread Room lookups or guard UI playback calls",
            dbSource.contains("allowMainThreadQueries()")
        )

        val largeCatalog =
            (1..250).map { idx ->
                MediaSourceItem(
                    id = "ch_$idx",
                    title = "Channel $idx",
                    uri = "http://iptv.example.com/live/u/p/$idx.m3u8",
                    groupTitle = "Portugal"
                )
            }
        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                mainDispatcher = { /* inspect queued state without Android ExoPlayer */ }
            )
        controller.catalogItems = largeCatalog

        assertTrue(controller.selectItem("ch_120"))
        assertEquals("ch_120", controller.uiState.value.currentItem?.id)
        val queueSize = controller.uiState.value.queue.size
        assertTrue(
            "Active ExoPlayer queue should be bounded for large IPTV lists (was $queueSize)",
            queueSize <= 50
        )
        assertTrue(controller.uiState.value.queue.any { it.id == "ch_120" })
        controller.release()
    }

    private fun MediaPlayerController.setPlaylistHiddenGroupsSync(
        playlistId: String,
        hiddenGroups: Set<String>
    ): Boolean {
        var result = false
        setPlaylistHiddenGroups(playlistId, hiddenGroups) { result = it }
        return result
    }

    private fun awaitOp(block: ((PlaylistOperationResult) -> Unit) -> Unit): PlaylistOperationResult {
        val latch = CountDownLatch(1)
        val ref = AtomicReference<PlaylistOperationResult>()
        block { result ->
            ref.set(result)
            latch.countDown()
        }
        assertTrue(latch.await(3, TimeUnit.SECONDS))
        return ref.get()
    }

    private fun createPureJvmContext(): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
    }
}
