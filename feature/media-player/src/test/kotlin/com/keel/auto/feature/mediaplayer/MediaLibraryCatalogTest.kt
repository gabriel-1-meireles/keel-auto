package com.keel.auto.feature.mediaplayer

import android.graphics.Bitmap
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [M3uPlaylistParser], [MediaLibraryCatalog], and `:feature:media-player` module boundaries.
 *
 * @invariant INV-MP-01 M3uPlaylistParser and MediaLibraryCatalog parse #EXTINF playlists safely, allow
 *     only http/https/content/file media URIs, and group library items under FLAG_BROWSABLE categories
 *     with zero inline Bitmap payloads.
 * @invariant INV-MP-04 :feature:media-player never imports :core:car-bridge, MediaProjection,
 *     or AccessibilityService.
 */
class MediaLibraryCatalogTest {
    @Test
    fun m3uParserParsesExtInfExtGrpQuotedCommasAndDeduplicatesIds() {
        val playlist =
            """
            #EXTM3U
            #EXTINF:-1 tvg-id="ch1" tvg-name="News, HD" group-title="News",Live News 24/7
            https://stream.example.com/live/news.m3u8
            #EXTINF:120
            #EXTGRP:Sports
            http://cdn.example.org/sports/match.m3u8
            # random comment
            content://com.android.providers.media/external/video/media/42
            file:///storage/emulated/0/Movies/drive.mp4
            https://stream.example.com/live/news.m3u8
            """.trimIndent()

        val items = M3uPlaylistParser.parse(playlist)
        assertEquals(5, items.size)

        assertEquals("Live News 24/7", items[0].title)
        assertEquals("News", items[0].groupTitle)
        assertEquals("https://stream.example.com/live/news.m3u8", items[0].uri)
        assertEquals(MediaCategory.IPTV_STREAMS, items[0].category)

        assertEquals("match.m3u8", items[1].title)
        assertEquals("Sports", items[1].groupTitle)

        assertEquals("42", items[2].title)
        assertEquals("drive.mp4", items[3].title)

        assertEquals(items[0].uri, items[4].uri)
        assertNotEquals(items[0].id, items[4].id)
        assertTrue(items[4].id.startsWith(items[0].id))
    }

    @Test
    fun m3uParserEnforcesSchemeWhitelistAndRejectsUnsafeSchemesWithoutMetadataBleed() {
        val allowed =
            listOf(
                "http://example.com/stream.m3u8",
                "HTTPS://example.com:8443/live.mp4",
                "content://media/external/video/10",
                "file:///sdcard/Movies/clip.mp4"
            )
        for (uri in allowed) {
            assertTrue("Expected allowed URI: $uri", M3uPlaylistParser.isValidMediaUri(uri))
        }

        val rejected =
            listOf(
                "",
                "   ",
                "javascript:alert(1)",
                "JAVASCRIPT:void(0)",
                "data:text/html,<script>alert(1)</script>",
                "ftp://example.com/video.mp4",
                "about:blank",
                "http://",
                "https:///missing-host",
                "content:///missing-authority",
                "file://",
                "https://example.com/has space.m3u8"
            )
        for (uri in rejected) {
            assertFalse("Expected rejected URI: $uri", M3uPlaylistParser.isValidMediaUri(uri))
        }

        val playlistWithUnsafeLine =
            """
            #EXTM3U
            #EXTINF:-1 group-title="Unsafe",XSS Stream
            javascript:alert(1)
            #EXTINF:-1 group-title="Unsafe2",Inline Data
            data:video/mp4;base64,AAAA
            https://example.com/clean.m3u8
            """.trimIndent()

        val parsed = M3uPlaylistParser.parse(playlistWithUnsafeLine)
        assertEquals(1, parsed.size)
        assertEquals("clean.m3u8", parsed[0].title)
        assertEquals("", parsed[0].groupTitle)
    }

    @Test
    fun catalogBuildsGroupedBrowsableTreeWithZeroBitmapsAndFiltersInvalidUris() {
        val favItem =
            MediaSourceItem(
                id = "fav1",
                title = "Favorite Stream",
                uri = "https://example.com/fav.m3u8",
                category = MediaCategory.FAVORITES
            )
        val iptvItem =
            MediaSourceItem(
                id = "tv1",
                title = "News Channel",
                uri = "http://example.com/news.m3u8",
                category = MediaCategory.IPTV_STREAMS
            )
        val localItem =
            MediaSourceItem(
                id = "loc1",
                title = "Roadtrip",
                uri = "file:///sdcard/Movies/roadtrip.mp4",
                category = MediaCategory.LOCAL_MEDIA
            )
        val unsafeItem =
            MediaSourceItem(
                id = "bad1",
                title = "Malicious",
                uri = "javascript:alert(1)",
                category = MediaCategory.IPTV_STREAMS
            )
        val allItems = listOf(favItem, iptvItem, localItem, unsafeItem)

        val rootChildren = MediaLibraryCatalog.childrenOf(MediaLibraryCatalog.ROOT_ID, allItems)
        assertEquals(3, rootChildren.size)
        assertTrue(rootChildren.all { it.isBrowsable && !it.isPlayable && it.item == null })
        assertEquals(
            listOf(
                MediaLibraryCatalog.CATEGORY_FAVORITES_ID,
                MediaLibraryCatalog.CATEGORY_IPTV_ID,
                MediaLibraryCatalog.CATEGORY_LOCAL_ID
            ),
            rootChildren.map { it.mediaId }
        )

        val iptvChildren = MediaLibraryCatalog.childrenOf(MediaLibraryCatalog.CATEGORY_IPTV_ID, allItems)
        assertEquals(1, iptvChildren.size)
        assertFalse(iptvChildren[0].isBrowsable)
        assertTrue(iptvChildren[0].isPlayable)
        assertEquals(MediaLibraryCatalog.itemMediaId("tv1"), iptvChildren[0].mediaId)
        assertEquals(iptvItem, iptvChildren[0].item)

        assertTrue(MediaLibraryCatalog.childrenOf("unknown:category", allItems).isEmpty())
        assertNotNull(MediaLibraryCatalog.findItem("item:loc1", allItems))
        assertNotNull(MediaLibraryCatalog.findItem("loc1", allItems))
        assertNull(MediaLibraryCatalog.findItem("item:bad1", allItems))
    }

    @Test
    fun catalogModelsContainZeroBitmapFields() {
        val modelClasses =
            listOf(
                MediaSourceItem::class.java,
                MediaBrowseNode::class.java,
                MediaTrackOption::class.java,
                M3uSubscription::class.java,
                MediaPlayerUiState::class.java
            )
        for (modelClass in modelClasses) {
            val bitmapField = modelClass.declaredFields.firstOrNull { it.type == Bitmap::class.java }
            assertNull("Unexpected Bitmap field on ${modelClass.simpleName}", bitmapField)
        }
    }

    @Test
    fun catalogHelpersListIptvGroupsFilterByCategoryOrGroupAndSearchCaseInsensitively() {
        val items =
            listOf(
                MediaSourceItem(
                    "tv1",
                    "CNN Brasil",
                    "https://example.com/cnn.m3u8",
                    MediaCategory.IPTV_STREAMS,
                    "News"
                ),
                MediaSourceItem(
                    "tv2",
                    "ESPN HD",
                    "https://example.com/espn.m3u8",
                    MediaCategory.IPTV_STREAMS,
                    "Sports"
                ),
                MediaSourceItem(
                    "tv3",
                    "BBC World",
                    "https://example.com/bbc.m3u8",
                    MediaCategory.IPTV_STREAMS,
                    " News "
                ),
                MediaSourceItem("tv4", "No Group", "https://example.com/ng.m3u8", MediaCategory.IPTV_STREAMS, "  "),
                MediaSourceItem(
                    "fav1",
                    "Fav News",
                    "https://example.com/fav.m3u8",
                    MediaCategory.FAVORITES,
                    "Favorites"
                ),
                MediaSourceItem("loc1", "Roadtrip", "file:///sdcard/road.mp4", MediaCategory.LOCAL_MEDIA, "Clips"),
                MediaSourceItem("bad1", "Evil News", "javascript:alert(1)", MediaCategory.IPTV_STREAMS, "Evil")
            )

        assertEquals(listOf("News", "Sports"), MediaLibraryCatalog.groupNames(items))
        assertEquals(
            listOf("News", "Sports", "Favorites", "Clips"),
            MediaLibraryCatalog.groupNames(items, category = null)
        )

        val iptvIds = MediaLibraryCatalog.itemsByCategory(items, MediaCategory.IPTV_STREAMS).map { it.id }
        assertEquals(listOf("tv1", "tv2", "tv3", "tv4"), iptvIds)
        assertEquals(listOf("fav1"), MediaLibraryCatalog.itemsByCategory(items, MediaCategory.FAVORITES).map { it.id })

        assertEquals(listOf("tv1", "tv3"), MediaLibraryCatalog.itemsByGroup(items, "news").map { it.id })
        val sportsIds = MediaLibraryCatalog.itemsByGroup(items, "SPORTS", MediaCategory.IPTV_STREAMS).map { it.id }
        assertEquals(listOf("tv2"), sportsIds)

        assertEquals(
            listOf("tv1", "tv3", "fav1"),
            MediaLibraryCatalog.searchCatalog(items, "nEwS").map { it.id }
        )
        assertEquals(listOf("tv2"), MediaLibraryCatalog.searchCatalog(items, "espn").map { it.id })
        assertEquals(6, MediaLibraryCatalog.searchCatalog(items, "   ").size)
    }

    @Test
    fun mediaPlayerMainSourcesNeverImportCarBridgeMediaProjectionOrAccessibilityService() {
        val mainDir =
            listOf(
                File("src/main/kotlin"),
                File("feature/media-player/src/main/kotlin")
            ).firstOrNull { it.isDirectory }
        checkNotNull(mainDir) { "Expected :feature:media-player main source directory to exist" }

        val ktFiles = mainDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("Expected Kotlin source files in $mainDir", ktFiles.isNotEmpty())

        val forbiddenTokens =
            listOf(
                "com.keel.auto.core.carbridge",
                "android.media.projection",
                "MediaProjection",
                "AccessibilityService"
            )
        for (file in ktFiles) {
            val importLines = file.readLines().filter { it.trim().startsWith("import ") }
            for (line in importLines) {
                for (token in forbiddenTokens) {
                    assertFalse("Forbidden import in ${file.name}: $line", line.contains(token))
                }
            }
        }

        val gradleFile =
            listOf(
                File("build.gradle.kts"),
                File("feature/media-player/build.gradle.kts")
            ).firstOrNull { it.isFile }
        checkNotNull(gradleFile) { "Expected :feature:media-player build.gradle.kts to exist" }
        assertFalse(gradleFile.readText().contains(":core:car-bridge"))
    }
}
