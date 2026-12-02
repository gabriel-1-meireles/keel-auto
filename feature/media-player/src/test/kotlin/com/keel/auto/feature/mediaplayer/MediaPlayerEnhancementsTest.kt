package com.keel.auto.feature.mediaplayer

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for `:feature:media-player` enhancements:
 * playback speed control, audio/subtitle track selection, watch-history resume persistence,
 * M3U subscription persistence/refresh, and grouped browsing/search helpers.
 */
class MediaPlayerEnhancementsTest {
    @Test
    fun playbackSpeedClampsCyclesAndSyncsToExoPlayer() {
        val fakePlayer = MutableFakePlayer()
        val controller =
            MediaPlayerController(
                context = createInMemoryPrefsContext(),
                playerFactory = { fakePlayer.asProxy() },
                mainDispatcher = { action -> action() }
            )

        assertEquals(1.0f, controller.uiState.value.playbackSpeed, 0.001f)

        controller.setPlaybackSpeed(0.1f)
        assertEquals(0.5f, controller.uiState.value.playbackSpeed, 0.001f)

        controller.setPlaybackSpeed(3.5f)
        assertEquals(2.0f, controller.uiState.value.playbackSpeed, 0.001f)

        controller.setPlaybackSpeed(Float.NaN)
        assertEquals(1.0f, controller.uiState.value.playbackSpeed, 0.001f)

        // Create player after speed change: configured speed is applied on creation
        controller.setPlaybackSpeed(1.5f)
        controller.getOrCreatePlayer()
        assertEquals(1.5f, fakePlayer.playbackSpeed, 0.001f)

        // Cycle 1.5 -> 2.0 -> 1.0 -> 1.25 -> 1.5
        assertEquals(2.0f, controller.cyclePlaybackSpeed(), 0.001f)
        assertEquals(2.0f, fakePlayer.playbackSpeed, 0.001f)
        assertEquals(1.0f, controller.cyclePlaybackSpeed(), 0.001f)
        assertEquals(1.25f, controller.cyclePlaybackSpeed(), 0.001f)
        assertEquals(1.5f, controller.cyclePlaybackSpeed(), 0.001f)

        controller.release()
        controller.setPlaybackSpeed(1.75f)
        assertEquals(1.0f, controller.uiState.value.playbackSpeed, 0.001f)
    }

    @Test
    fun audioAndSubtitleTrackSelectionUsesTracksAndTrackSelectionParameters() {
        val fakePlayer = MutableFakePlayer()
        val controller =
            MediaPlayerController(
                context = createInMemoryPrefsContext(),
                playerFactory = { fakePlayer.asProxy() },
                mainDispatcher = { action -> action() }
            )

        assertFalse(controller.selectAudioTrack("audio:0:0"))
        assertFalse(controller.selectSubtitleTrack(null))

        controller.getOrCreatePlayer()
        val tracks = buildSampleTracks()
        fakePlayer.currentTracks = tracks
        fakePlayer.listener?.onTracksChanged(tracks)

        val audioTracks = controller.uiState.value.audioTracks
        val subtitleTracks = controller.uiState.value.subtitleTracks
        assertEquals(2, audioTracks.size)
        assertEquals("English", audioTracks[0].label)
        assertEquals("en", audioTracks[0].language)
        assertTrue(audioTracks[0].selected)
        assertEquals("Portuguese", audioTracks[1].label)
        assertFalse(audioTracks[1].selected)

        assertEquals(2, subtitleTracks.size)
        assertEquals("PT-BR", subtitleTracks[0].label)
        assertTrue(subtitleTracks[0].selected)
        assertEquals("es", subtitleTracks[1].label)
        assertFalse(subtitleTracks[1].selected)

        assertTrue(controller.selectAudioTrack(audioTracks[1].id))
        assertTrue(controller.uiState.value.audioTracks[1].selected)
        assertFalse(controller.uiState.value.audioTracks[0].selected)
        assertTrue(
            fakePlayer.trackSelectionParameters.overrides.containsKey(tracks.groups[0].mediaTrackGroup)
        )

        assertTrue(controller.selectSubtitleTrack(subtitleTracks[1].id))
        assertTrue(controller.uiState.value.subtitleTracks[1].selected)
        assertFalse(fakePlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT))
        assertTrue(
            fakePlayer.trackSelectionParameters.overrides.containsKey(tracks.groups[1].mediaTrackGroup)
        )

        assertTrue(controller.selectSubtitleTrack(null))
        assertTrue(controller.uiState.value.subtitleTracks.none { it.selected })
        assertTrue(fakePlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT))

        assertFalse(controller.selectAudioTrack("missing:0:99"))
        assertFalse(controller.selectSubtitleTrack("missing:1:99"))

        controller.release()
        assertFalse(controller.selectAudioTrack(audioTracks[0].id))
        assertFalse(controller.selectSubtitleTrack(null))
    }

    @Test
    fun resumePositionPersistsBoundedLruAndRestoresOnlyWhenEligible() {
        val prefs = InMemorySharedPreferences()
        val context = createInMemoryPrefsContext(prefs)
        val store = MediaCatalogStore(context)

        // Verify LRU eviction beyond MAX_RESUME_ENTRIES (50)
        for (index in 1..55) {
            store.saveResumePosition("item_$index", index * 1_000L)
        }
        assertEquals(0L, store.getResumePosition("item_1"))
        assertEquals(0L, store.getResumePosition("item_5"))
        assertEquals(6_000L, store.getResumePosition("item_6"))
        assertEquals(55_000L, store.getResumePosition("item_55"))

        // Re-reading / re-saving item_6 promotes it so item_7 is evicted next
        store.saveResumePosition("item_6", 6_500L)
        store.saveResumePosition("item_56", 56_000L)
        assertEquals(6_500L, store.getResumePosition("item_6"))
        assertEquals(0L, store.getResumePosition("item_7"))

        val fakePlayer = MutableFakePlayer()
        val controller =
            MediaPlayerController(
                context = context,
                playerFactory = { fakePlayer.asProxy() },
                mainDispatcher = { action -> action() }
            ).apply {
                mediaItemMapper = { item -> MediaItem.Builder().setMediaId(item.id).build() }
            }
        val vodItem = MediaSourceItem("vod1", "Movie", "https://example.com/movie.mp4")
        val liveItem = MediaSourceItem("live1", "Live TV", "https://example.com/live.m3u8")
        val nearEndItem = MediaSourceItem("vod2", "Short Clip", "https://example.com/short.mp4")
        controller.catalogItems = listOf(vodItem, liveItem, nearEndItem)

        // Saved position 30s restores on selectItem
        store.saveResumePosition("vod1", 30_000L)
        assertTrue(controller.selectItem("vod1"))
        assertEquals(30_000L, fakePlayer.lastStartPositionMs)
        assertEquals(30_000L, controller.uiState.value.positionMs)

        // Live stream does not persist resume position
        fakePlayer.playbackState = Player.STATE_READY
        fakePlayer.durationMs = 60_000L
        fakePlayer.currentPositionMs = 20_000L
        fakePlayer.isLive = true
        fakePlayer.currentMediaItemIndex = 1
        fakePlayer.notifyEvents()
        assertEquals(0L, store.getResumePosition("live1"))

        // Near-end (>= 95%) clears saved resume position on ready & on sync
        store.saveResumePosition("vod2", 97_000L)
        fakePlayer.isLive = false
        assertTrue(controller.selectItem("vod2"))
        fakePlayer.currentMediaItemIndex = 2
        fakePlayer.durationMs = 100_000L
        fakePlayer.currentPositionMs = 97_000L
        fakePlayer.playbackState = Player.STATE_READY
        fakePlayer.notifyEvents()
        assertEquals(0L, store.getResumePosition("vod2"))
        assertTrue(fakePlayer.seekPositions.contains(0L))
    }

    @Test
    fun m3uSubscriptionPersistsAcrossControllersAndRefreshesNewEntries() {
        val prefs = InMemorySharedPreferences()
        val context = createInMemoryPrefsContext(prefs)
        val subUrl = "https://iptv.example.com/list.m3u"
        var playlistVersion = 1
        val fetcher: (String) -> String = { url ->
            if (url != subUrl) throw IOException("Unexpected URL")
            sampleM3uForVersion(playlistVersion)
        }

        val firstController = createController(context, fetcher)
        val (importedCount, importError) = awaitAsyncResult { cb -> firstController.importM3uFromUrl(subUrl, cb) }
        assertEquals(1, importedCount)
        assertNull(importError)
        assertEquals(1, firstController.uiState.value.m3uSubscriptions.size)
        assertEquals(1, firstController.uiState.value.m3uSubscriptions.first().itemCount)
        firstController.release()

        playlistVersion = 2
        val secondController = createController(context, fetcher)
        assertEquals(1, secondController.uiState.value.m3uSubscriptions.size)
        assertEquals(subUrl, secondController.uiState.value.m3uSubscriptions.first().url)

        val (refreshedAdded, refreshError) = awaitAsyncResult { cb -> secondController.refreshM3uSubscriptions(cb) }
        assertEquals(1, refreshedAdded)
        assertNull(refreshError)
        assertEquals(2, secondController.catalogItems.size)
        assertEquals(2, secondController.uiState.value.m3uSubscriptions.first().itemCount)
        assertEquals(listOf("News", "Sports"), secondController.iptvGroupNames())
        assertEquals(1, secondController.searchCatalog("channel two").size)
        assertEquals(1, secondController.itemsByGroup("Sports").size)
        assertEquals(2, secondController.itemsByCategory(MediaCategory.IPTV_STREAMS).size)
        secondController.release()
    }

    @Test
    fun resumeThrottlerBatchesPeriodicTicksFlushesOnForceAndGuardsOrdering() {
        var nowMs = 1_000L
        val throttler = MediaResumeThrottler(nowMs = { nowMs })
        val durationMs = 100_000L

        // Below 5s threshold does not persist
        assertNull(throttler.evaluate("vod1", 4_000L, durationMs, isLive = false, force = false))

        // First eligible save triggers immediately; 1s ticks within <15s and <10s delta are throttled
        val first = throttler.evaluate("vod1", 6_000L, durationMs, isLive = false, force = false)
        assertNotNull(first)
        assertEquals(MediaResumeThrottler.Action.SAVE, first!!.action)
        throttler.markCompleted(first)

        nowMs += 5_000L
        assertNull(throttler.evaluate("vod1", 11_000L, durationMs, isLive = false, force = false))

        // Delta >= 10s triggers periodic persist
        nowMs += 1_000L
        val deltaOp = throttler.evaluate("vod1", 16_000L, durationMs, isLive = false, force = false)
        assertNotNull(deltaOp)
        assertFalse(throttler.isLatest(first))
        assertTrue(throttler.isLatest(deltaOp!!))
        throttler.markCompleted(deltaOp)

        // Elapsed >= 15s triggers periodic persist even for small position delta (e.g. 0.5x speed)
        nowMs += 15_000L
        val wallOp = throttler.evaluate("vod1", 18_000L, durationMs, isLive = false, force = false)
        assertNotNull(wallOp)

        // Forced flush runs even before completion when pending task hasn't completed yet
        val forcedFlush = throttler.evaluate("vod1", 18_000L, durationMs, isLive = false, force = true)
        assertNotNull(forcedFlush)
        assertFalse(throttler.isLatest(wallOp!!))
        throttler.markCompleted(forcedFlush!!)
        assertNull(throttler.evaluate("vod1", 18_000L, durationMs, isLive = false, force = true))

        // Near-end clears once per item and invalidates prior ops
        val clearOp = throttler.evaluate("vod1", 96_000L, durationMs, isLive = false, force = false)
        assertEquals(MediaResumeThrottler.Action.CLEAR, clearOp?.action)
        assertNull(throttler.evaluate("vod1", 97_000L, durationMs, isLive = false, force = false))
    }

    @Test
    fun mediaCatalogStoreCachesResumeMapAndClearsCleanly() {
        val prefs = InMemorySharedPreferences()
        val seedStore = MediaCatalogStore(createInMemoryPrefsContext(prefs))
        seedStore.saveResumePosition("m1", 12_000L)
        seedStore.saveResumePosition("m2", 24_000L)

        val cachedStore = MediaCatalogStore(createInMemoryPrefsContext(prefs))
        assertEquals(12_000L, cachedStore.getResumePosition("m1"))
        assertEquals(24_000L, cachedStore.getResumePosition("m2"))

        cachedStore.clearResumePosition("m1")
        assertEquals(0L, cachedStore.getResumePosition("m1"))
        assertEquals(24_000L, cachedStore.getResumePosition("m2"))

        cachedStore.clearResumePositions()
        assertEquals(0L, cachedStore.getResumePosition("m2"))
        assertEquals(0L, MediaCatalogStore(createInMemoryPrefsContext(prefs)).getResumePosition("m2"))
    }

    private fun createController(context: Context, fetcher: (String) -> String): MediaPlayerController =
        MediaPlayerController(
            context = context,
            playerFactory = { MutableFakePlayer().asProxy() },
            mainDispatcher = { action -> action() },
            httpTextFetcher = fetcher
        )

    private fun sampleM3uForVersion(version: Int): String = if (version == 1) {
        """
        #EXTM3U
        #EXTINF:-1 group-title="News",Channel One
        https://stream.example.com/ch1.m3u8
        """.trimIndent()
    } else {
        """
        #EXTM3U
        #EXTINF:-1 group-title="News",Channel One
        https://stream.example.com/ch1.m3u8
        #EXTINF:-1 group-title="Sports",Channel Two
        https://stream.example.com/ch2.m3u8
        """.trimIndent()
    }

    private fun awaitAsyncResult(block: ((Int, String?) -> Unit) -> Unit): Pair<Int, String?> {
        val latch = CountDownLatch(1)
        var resultCount = -1
        var resultError: String? = "unset"
        block { count, err ->
            resultCount = count
            resultError = err
            latch.countDown()
        }
        assertTrue(latch.await(3, TimeUnit.SECONDS))
        return resultCount to resultError
    }

    private fun buildSampleTracks(): Tracks {
        val audioGroup =
            buildPureJvmTrackGroup(
                id = "audio-group",
                type = C.TRACK_TYPE_AUDIO,
                buildPureJvmFormat(id = "a1", label = "English", language = "en"),
                buildPureJvmFormat(id = "a2", label = "Portuguese", language = "pt"),
                buildPureJvmFormat(id = "a3", label = "Unsupported", language = "xx")
            )
        val audioTracksGroup =
            Tracks.Group(
                audioGroup,
                false,
                intArrayOf(C.FORMAT_HANDLED, C.FORMAT_HANDLED, C.FORMAT_UNSUPPORTED_TYPE),
                booleanArrayOf(true, false, false)
            )
        val textGroup =
            buildPureJvmTrackGroup(
                id = "text-group",
                type = C.TRACK_TYPE_TEXT,
                buildPureJvmFormat(id = "t1", label = "PT-BR", language = "pt-BR"),
                buildPureJvmFormat(id = "t2", label = null, language = "es")
            )
        val textTracksGroup =
            Tracks.Group(
                textGroup,
                false,
                intArrayOf(C.FORMAT_HANDLED, C.FORMAT_HANDLED),
                booleanArrayOf(true, false)
            )
        return Tracks(listOf(audioTracksGroup, textTracksGroup))
    }

    private fun buildPureJvmTrackGroup(id: String, type: Int, vararg formats: Format): TrackGroup {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafeField = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = theUnsafeField.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val group = allocateInstance.invoke(unsafe, TrackGroup::class.java) as TrackGroup
        setField(group, "id", id)
        setField(group, "type", type)
        setField(group, "length", formats.size)
        setField(group, "formats", formats.toList().toTypedArray())
        setField(group, "hashCode", id.hashCode())
        return group
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val field = target.javaClass.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }

    private fun buildPureJvmFormat(id: String, label: String?, language: String?): Format {
        val format = Format.Builder().setId(id).setLabel(label).build()
        if (language != null) {
            val langField = Format::class.java.getDeclaredField("language")
            langField.isAccessible = true
            langField.set(format, language)
        }
        return format
    }

    private fun createInMemoryPrefsContext(prefs: SharedPreferences = InMemorySharedPreferences()): Context =
        object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this

            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs

            override fun getSystemService(name: String): Any? = null
        }

    private class MutableFakePlayer {
        var playbackState: Int = Player.STATE_IDLE
        var isPlaying: Boolean = false
        var playWhenReady: Boolean = false
        var durationMs: Long = C.TIME_UNSET
        var currentPositionMs: Long = 0L
        var currentMediaItemIndex: Int = 0
        var isLive: Boolean = false
        var playbackSpeed: Float = 1.0f
        var currentTracks: Tracks = Tracks.EMPTY
        var trackSelectionParameters: TrackSelectionParameters = TrackSelectionParameters.DEFAULT
        var listener: Player.Listener? = null
        var lastStartPositionMs: Long = 0L
        val seekPositions = mutableListOf<Long>()
        private var proxy: Player? = null

        fun notifyEvents() {
            val activeProxy = proxy
            assertNotNull(activeProxy)
            listener?.onEvents(activeProxy!!, Player.Events(androidx.media3.common.FlagSet.Builder().build()))
        }

        fun asProxy(): Player {
            proxy?.let { return it }
            val created =
                Proxy.newProxyInstance(
                    Player::class.java.classLoader,
                    arrayOf(Player::class.java)
                ) { _, method, args ->
                    handleGetter(method.name)
                        ?: handleSetterOrAction(method.name, args)
                        ?: defaultReturnValue(method.returnType)
                } as Player
            proxy = created
            return created
        }

        private fun handleGetter(methodName: String): Any? = when (methodName) {
            "getPlaybackState" -> playbackState
            "isPlaying" -> isPlaying
            "getPlayWhenReady" -> playWhenReady
            "getDuration" -> durationMs
            "getCurrentPosition" -> currentPositionMs
            "getCurrentMediaItemIndex" -> currentMediaItemIndex
            "isCurrentMediaItemLive" -> isLive
            "getCurrentTracks" -> currentTracks
            "getTrackSelectionParameters" -> trackSelectionParameters
            else -> null
        }

        private fun handleSetterOrAction(methodName: String, args: Array<Any?>?): Any? = when (methodName) {
            "addListener" -> {
                listener = args?.firstOrNull() as? Player.Listener
                Unit
            }
            "removeListener" -> {
                listener = null
                Unit
            }
            "setPlaybackSpeed" -> {
                playbackSpeed = args?.firstOrNull() as? Float ?: 1.0f
                Unit
            }
            "setTrackSelectionParameters" -> {
                trackSelectionParameters =
                    args?.firstOrNull() as? TrackSelectionParameters ?: TrackSelectionParameters.DEFAULT
                Unit
            }
            "setMediaItems" -> {
                lastStartPositionMs = args?.getOrNull(2) as? Long ?: 0L
                Unit
            }
            "seekTo" -> {
                val pos = args?.lastOrNull() as? Long ?: 0L
                seekPositions += pos
                currentPositionMs = pos
                Unit
            }
            else -> null
        }

        private fun defaultReturnValue(type: Class<*>): Any? = when (type) {
            java.lang.Boolean.TYPE -> false
            java.lang.Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            java.lang.Float.TYPE -> 0f
            java.lang.Double.TYPE -> 0.0
            else -> null
        }
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()

        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = values?.toSet()
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) removals += key
            }

            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                pending.forEach { (k, v) ->
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit
    }
}
