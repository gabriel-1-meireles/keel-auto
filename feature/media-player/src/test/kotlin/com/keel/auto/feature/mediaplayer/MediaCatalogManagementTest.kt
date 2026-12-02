package com.keel.auto.feature.mediaplayer

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.media3.common.C
import androidx.media3.common.Player
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [MediaCatalogStore] sanitization and [MediaPlayerController] catalog operations:
 * `importM3uContent` deduplication, URI scheme filtering, `toggleFavorite`, `removeCatalogItem`,
 * `clearCatalog`, and `uiState.catalog` updates.
 *
 * @invariant INV-MP-01 Only http, https, content, and file URI schemes are persisted/imported.
 * @invariant INV-MP-03 MediaPlayerController publishes immutable StateFlow<MediaPlayerUiState>.
 */
class MediaCatalogManagementTest {
    @Test
    fun mediaCatalogStoreSanitizesValidSchemesDropsUnsafeSchemesAndClearsSafely() {
        val store = MediaCatalogStore(createPureJvmContext())
        assertTrue(store.getCatalog().isEmpty())

        val input =
            listOf(
                MediaSourceItem(" id1 ", " Stream 1 ", " https://example.com/1.m3u8 ", groupTitle = " News "),
                MediaSourceItem("id2", "Local", "content://media/external/video/2", MediaCategory.LOCAL_MEDIA),
                MediaSourceItem("id3", "File", "file:///sdcard/Movies/a.mp4", MediaCategory.FAVORITES),
                MediaSourceItem("bad1", "XSS", "javascript:alert(1)"),
                MediaSourceItem("bad2", "FTP", "ftp://example.com/v.mp4"),
                MediaSourceItem("bad3", "Data", "data:video/mp4;base64,AAAA"),
                MediaSourceItem("  ", "BlankId", "https://example.com/blank.m3u8"),
                MediaSourceItem("id4", "  ", "https://example.com/blank-title.m3u8")
            )

        val saved = store.saveCatalog(input)
        assertEquals(3, saved.size)
        assertEquals("id1", saved[0].id)
        assertEquals("Stream 1", saved[0].title)
        assertEquals("https://example.com/1.m3u8", saved[0].uri)
        assertEquals("News", saved[0].groupTitle)
        assertEquals("content://media/external/video/2", saved[1].uri)
        assertEquals("file:///sdcard/Movies/a.mp4", saved[2].uri)

        store.clearCatalog()
        assertTrue(store.getCatalog().isEmpty())
    }

    @Test
    fun controllerImportM3uContentDeduplicatesFiltersInvalidUrisAndUpdatesUiStateCatalog() {
        val controller = createController(createPureJvmContext())
        assertTrue(controller.uiState.value.catalog.isEmpty())

        val firstPlaylist =
            """
            #EXTM3U
            #EXTINF:-1 group-title="News",Preseeded Stream
            https://example.com/pre.m3u8
            #EXTINF:-1 group-title="Sports",Channel One
            http://example.com/ch1.m3u8
            #EXTINF:-1,Channel One Duplicate In Batch
            http://example.com/ch1.m3u8
            #EXTINF:-1,Unsafe Javascript
            javascript:alert(1)
            #EXTINF:-1,Unsafe Data
            data:video/mp4;base64,AAAA
            #EXTINF:-1,Local Clip
            content://media/external/video/99
            """.trimIndent()

        val importedFirst = controller.importM3uContent(firstPlaylist)
        assertEquals(3, importedFirst)
        assertEquals(3, controller.catalogItems.size)
        assertEquals(controller.catalogItems, controller.uiState.value.catalog)
        assertEquals(
            listOf(
                "https://example.com/pre.m3u8",
                "http://example.com/ch1.m3u8",
                "content://media/external/video/99"
            ),
            controller.uiState.value.catalog.map { it.uri }
        )

        // Subsequent import deduplicates against existing catalogItems and adds only unique valid URIs.
        val secondPlaylist =
            """
            #EXTM3U
            #EXTINF:-1,Preseeded Duplicate
            https://example.com/pre.m3u8
            #EXTINF:-1,Road Video
            file:///sdcard/Movies/road.mp4
            """.trimIndent()
        val importedSecond = controller.importM3uContent(secondPlaylist)
        assertEquals(1, importedSecond)
        assertEquals(4, controller.uiState.value.catalog.size)
        assertEquals("file:///sdcard/Movies/road.mp4", controller.uiState.value.catalog.last().uri)

        assertEquals(0, controller.importM3uContent("   "))
        assertEquals(0, controller.importM3uContent("https://example.com/pre.m3u8"))

        controller.release()
        assertEquals(0, controller.importM3uContent("https://example.com/new.m3u8"))
    }

    @Test
    fun toggleFavoriteUpdatesCatalogCurrentItemAndQueueAndRestoresDefaultCategories() {
        val controller = createController(createPureJvmContext())
        val playlist =
            """
            #EXTM3U
            #EXTINF:-1,Live TV
            https://example.com/live.m3u8
            #EXTINF:-1,Dashcam
            file:///sdcard/Movies/dash.mp4
            """.trimIndent()
        assertEquals(2, controller.importM3uContent(playlist))

        val liveId = controller.catalogItems[0].id
        val localId = controller.catalogItems[1].id
        assertTrue(controller.selectItem(liveId))
        assertEquals(MediaCategory.IPTV_STREAMS, controller.uiState.value.currentItem?.category)

        assertTrue(controller.toggleFavorite(liveId))
        assertEquals(MediaCategory.FAVORITES, controller.catalogItems[0].category)
        assertEquals(MediaCategory.FAVORITES, controller.uiState.value.catalog[0].category)
        assertEquals(MediaCategory.FAVORITES, controller.uiState.value.currentItem?.category)
        assertEquals(MediaCategory.FAVORITES, controller.uiState.value.queue[0].category)

        // Toggling off restores IPTV_STREAMS for https:// and LOCAL_MEDIA for file:///
        assertTrue(controller.toggleFavorite(liveId))
        assertEquals(MediaCategory.IPTV_STREAMS, controller.catalogItems[0].category)
        assertEquals(MediaCategory.IPTV_STREAMS, controller.uiState.value.currentItem?.category)

        assertTrue(controller.toggleFavorite(localId))
        assertEquals(MediaCategory.FAVORITES, controller.catalogItems[1].category)
        assertTrue(controller.toggleFavorite(localId))
        assertEquals(MediaCategory.LOCAL_MEDIA, controller.catalogItems[1].category)

        assertFalse(controller.toggleFavorite("missing-id"))
        assertFalse(controller.toggleFavorite("   "))

        controller.release()
        assertFalse(controller.toggleFavorite(liveId))
    }

    @Test
    fun removeCatalogItemAndClearCatalogSyncMemoryAndUiState() {
        val controller = createController(createPureJvmContext())
        val playlist =
            """
            #EXTM3U
            #EXTINF:-1,One
            https://example.com/1.m3u8
            #EXTINF:-1,Two
            https://example.com/2.m3u8
            """.trimIndent()
        assertEquals(2, controller.importM3uContent(playlist))
        val firstId = controller.catalogItems[0].id
        val secondId = controller.catalogItems[1].id

        assertFalse(controller.removeCatalogItem("nonexistent"))
        assertFalse(controller.removeCatalogItem("  "))
        assertTrue(controller.removeCatalogItem(firstId))

        assertEquals(listOf(secondId), controller.catalogItems.map { it.id })
        assertEquals(listOf(secondId), controller.uiState.value.catalog.map { it.id })

        controller.clearCatalog()
        assertTrue(controller.catalogItems.isEmpty())
        assertTrue(controller.uiState.value.catalog.isEmpty())

        controller.release()
        assertFalse(controller.removeCatalogItem(secondId))
    }

    @Test
    fun mediaCatalogStoreSanitizesM3uSubscriptionsAndClearsResumePositions() {
        val store = MediaCatalogStore(createPureJvmContext())
        assertTrue(store.getM3uSubscriptions().isEmpty())

        val saved =
            store.saveM3uSubscriptions(
                listOf(
                    M3uSubscription(" https://iptv.example.com/a.m3u ", 1_000L, 12),
                    M3uSubscription("https://iptv.example.com/a.m3u", 2_000L, 15),
                    M3uSubscription("http://iptv.example.com/b.m3u", -5L, -3),
                    M3uSubscription("file:///sdcard/list.m3u", 1_000L, 4),
                    M3uSubscription("javascript:alert(1)", 1_000L, 1),
                    M3uSubscription("   ", 1_000L, 1)
                )
            )
        assertEquals(2, saved.size)
        assertEquals("https://iptv.example.com/a.m3u", saved[0].url)
        assertEquals(15, saved[0].itemCount)
        assertEquals("http://iptv.example.com/b.m3u", saved[1].url)
        assertEquals(0L, saved[1].lastUpdatedMs)
        assertEquals(0, saved[1].itemCount)

        val removed = store.removeM3uSubscription("https://iptv.example.com/a.m3u")
        assertEquals(1, removed.size)
        assertEquals("http://iptv.example.com/b.m3u", removed[0].url)

        store.saveResumePosition("item1", 25_000L)
        assertEquals(25_000L, store.getResumePosition("item1"))
        store.saveResumePosition("item1", 0L)
        assertEquals(0L, store.getResumePosition("item1"))

        store.saveResumePosition("item2", 40_000L)
        store.clearResumePositions()
        assertEquals(0L, store.getResumePosition("item2"))
    }

    private fun createController(context: Context): MediaPlayerController = MediaPlayerController(
        context = context,
        playerFactory = { createFakePlayer() },
        mainDispatcher = { _ -> }
    )

    private fun createPureJvmContext(): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences? = null

        override fun getSystemService(name: String): Any? = null
    }

    private fun createFakePlayer(): Player = Proxy.newProxyInstance(
        Player::class.java.classLoader,
        arrayOf(Player::class.java)
    ) { _, method, _ ->
        when (method.name) {
            "getPlaybackState" -> Player.STATE_IDLE
            "getDuration" -> C.TIME_UNSET
            "getCurrentPosition" -> 0L
            "getCurrentMediaItemIndex", "getMediaItemCount" -> 0
            "isPlaying", "getPlayWhenReady", "hasNextMediaItem", "hasPreviousMediaItem" -> false
            else -> defaultReturnValue(method.returnType)
        }
    } as Player

    private fun defaultReturnValue(type: Class<*>): Any? = when (type) {
        java.lang.Boolean.TYPE -> false
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        else -> null
    }
}
