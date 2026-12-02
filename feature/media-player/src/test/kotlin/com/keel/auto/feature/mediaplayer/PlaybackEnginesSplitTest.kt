package com.keel.auto.feature.mediaplayer

import android.content.Context
import android.content.ContextWrapper
import android.net.TestJvmUri
import android.os.Bundle
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.FlagSet
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.BehindLiveWindowException
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import com.keel.auto.core.mirroring.MirrorInputSurfaceSink
import java.io.FileNotFoundException
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Isolated unit tests for [IptvPlaybackEngine], [LocalMediaPlaybackEngine], [PlaybackEngineRouter],
 * and unified [MediaPlayerController] engine switching.
 *
 * @invariant INV-MP-02 Both playback engines share MediaPlayerEngine.buildExoPlayer with USAGE_MEDIA audio focus.
 * @invariant INV-MP-03 MediaPlayerController routes IPTV and local media transparently over one MirrorInputSurfaceSink
 *     and notifies MediaLibrarySession whenever the active engine replaces the underlying Player.
 */
@OptIn(UnstableApi::class)
class PlaybackEnginesSplitTest {
    private class StubSink(private val surface: Surface) : MirrorInputSurfaceSink {
        override fun prepareInputSurface(width: Int, height: Int): Surface = surface

        override fun updateSourceSize(width: Int, height: Int) = Unit

        override fun clearInputSurface() = Unit
    }

    @Test
    fun routerSelectsEngineByUriSchemeEvenWhenItemIsFavorited() {
        val iptvItem = MediaSourceItem("ch1", "News", "https://cdn.test/live/1.m3u8", MediaCategory.IPTV_STREAMS)
        val favIptv = iptvItem.copy(category = MediaCategory.FAVORITES)
        val localContent = MediaSourceItem("loc1", "Trip", "content://media/video/42", MediaCategory.LOCAL_MEDIA)
        val favLocal = localContent.copy(category = MediaCategory.FAVORITES)
        val localFile = MediaSourceItem("loc2", "Clip", "file:///storage/emulated/0/Movies/clip.mp4")

        assertEquals(PlaybackEngineKind.IPTV, PlaybackEngineRouter.resolveKind(iptvItem))
        assertEquals(PlaybackEngineKind.IPTV, PlaybackEngineRouter.resolveKind(favIptv))
        assertEquals(PlaybackEngineKind.LOCAL_MEDIA, PlaybackEngineRouter.resolveKind(localContent))
        assertEquals(PlaybackEngineKind.LOCAL_MEDIA, PlaybackEngineRouter.resolveKind(favLocal))
        assertEquals(PlaybackEngineKind.LOCAL_MEDIA, PlaybackEngineRouter.resolveKind(localFile))
    }

    @Test
    fun iptvEngineHandlesHeadersLiveWindowMimeAndXtreamRecoveryIndependently() {
        val engine = IptvPlaybackEngine()
        assertEquals(PlaybackEngineKind.IPTV, engine.kind)
        assertEquals(5_000L, engine.videoStallFallbackTimeoutMs)

        val channel =
            MediaSourceItem(
                id = "xt1",
                title = "Sports HD",
                uri = "http://iptv.test/live/alice/secret/101.m3u8",
                userAgent = "IptvAgent/1.0",
                referer = "https://portal.test/"
            )
        engine.prepareQueue(listOf(channel), activeItem = channel)
        assertEquals("IptvAgent/1.0", engine.resolveHeadersForUri(channel.uri)?.userAgent)

        val liveWindowErr =
            enginePlaybackException(
                PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
                BehindLiveWindowException()
            )
        assertEquals(PlaybackErrorRecovery.SeekToLiveEdge, engine.resolveErrorRecovery(liveWindowErr, channel))
        assertEquals(PlaybackErrorRecovery.SeekToLiveEdge, engine.resolveErrorRecovery(liveWindowErr, channel))
        assertEquals(PlaybackErrorRecovery.None, engine.resolveErrorRecovery(liveWindowErr, channel))

        val containerErr =
            enginePlaybackException(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                UnrecognizedInputFormatException("No extractor", TestJvmUri.of(channel.uri))
            )
        val mimeRecovery = engine.resolveErrorRecovery(containerErr, channel)
        assertTrue(mimeRecovery is PlaybackErrorRecovery.RetryWithMimeOverride)
        assertEquals(MimeTypes.APPLICATION_M3U8, (mimeRecovery as PlaybackErrorRecovery.RetryWithMimeOverride).mimeType)

        // Second unrecognized-container error falls through to Xtream .m3u8 -> .ts alternate.
        val xtreamRecovery = engine.resolveErrorRecovery(containerErr, channel)
        assertTrue(xtreamRecovery is PlaybackErrorRecovery.RetryWithAlternateItem)
        assertEquals(
            "http://iptv.test/live/alice/secret/101.ts",
            (xtreamRecovery as PlaybackErrorRecovery.RetryWithAlternateItem).alternateItem.uri
        )

        // Exhausted retries return None.
        assertEquals(PlaybackErrorRecovery.None, engine.resolveErrorRecovery(containerErr, channel))

        val httpErr =
            enginePlaybackException(
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                HttpDataSource.InvalidResponseCodeException(
                    403,
                    "Forbidden",
                    null,
                    emptyMap(),
                    DataSpec(TestJvmUri.of(channel.uri)),
                    ByteArray(0)
                )
            )
        assertTrue(engine.formatPlaybackError(httpErr, "Erro").contains("403"))

        engine.release()
        assertNull(engine.resolveHeadersForUri(channel.uri))
    }

    @Test
    fun localMediaEngineUsesVodTuningNeverRunsIptvRetriesAndFormatsLocalDiagnostics() {
        val engine = LocalMediaPlaybackEngine()
        assertEquals(PlaybackEngineKind.LOCAL_MEDIA, engine.kind)
        assertNull(engine.videoStallFallbackTimeoutMs)

        // Local tuning has distinct buffer profile from IPTV live zapping.
        assertNotEquals(IptvHardwareTuning.MIN_BUFFER_MS, LocalMediaTuning.MIN_BUFFER_MS)
        assertNotEquals(IptvHardwareTuning.MAX_BUFFER_MS, LocalMediaTuning.MAX_BUFFER_MS)
        assertTrue(LocalMediaTuning.BACK_BUFFER_MS > IptvHardwareTuning.BACK_BUFFER_MS)
        assertNotNull(LocalMediaTuning.createLocalLoadControl())

        val localItem =
            MediaSourceItem(
                id = "loc1",
                title = "Roadtrip.mp4",
                uri = "content://com.android.providers.media/video/10",
                category = MediaCategory.LOCAL_MEDIA
            )
        engine.prepareQueue(listOf(localItem), activeItem = localItem)

        val containerErr =
            enginePlaybackException(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                UnrecognizedInputFormatException("No extractor", TestJvmUri.of(localItem.uri))
            )
        val liveErr =
            enginePlaybackException(
                PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
                BehindLiveWindowException()
            )
        assertEquals(PlaybackErrorRecovery.None, engine.resolveErrorRecovery(containerErr, localItem))
        assertEquals(PlaybackErrorRecovery.None, engine.resolveErrorRecovery(liveErr, localItem))

        val notFoundErr =
            enginePlaybackException(
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                FileNotFoundException("missing.mp4")
            )
        val permErr =
            enginePlaybackException(
                PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
                SecurityException("denied")
            )
        val decoderErr =
            enginePlaybackException(
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                IllegalStateException("codec failed")
            )
        assertEquals("Local file not found or moved", engine.formatPlaybackError(notFoundErr, "Error"))
        assertEquals("No permission to read local file", engine.formatPlaybackError(permErr, "Error"))
        assertEquals("Unsupported local file format", engine.formatPlaybackError(containerErr, "Error"))
        assertEquals("Failed to decode local video", engine.formatPlaybackError(decoderErr, "Error"))
    }

    @Test
    fun controllerSwitchesEnginesSeamlesslyNotifiesSessionAndAppliesEngineSpecificRules() {
        val surface = allocateStub(Surface::class.java)
        val iptvPlayers = mutableListOf<SplitFakePlayer>()
        val localPlayers = mutableListOf<SplitFakePlayer>()
        val replacedPlayers = mutableListOf<Player>()
        val watchdogDelays = mutableListOf<Long>()
        val controller = createDualEngineController(iptvPlayers, localPlayers, replacedPlayers, watchdogDelays)

        assertTrue(controller.attachToSink(StubSink(surface), width = 1280, height = 720))

        val iptvItem = MediaSourceItem("ch1", "Live 1", "https://cdn.test/live/1.m3u8")
        assertTrue(controller.setQueueAndPlay(listOf(iptvItem)))
        assertEquals(PlaybackEngineKind.IPTV, controller.activeEngineKind)
        assertEquals(PlaybackEngineKind.IPTV, controller.uiState.value.activeEngine)
        assertEquals(1, iptvPlayers.size)
        assertEquals(0, localPlayers.size)
        assertEquals(surface, iptvPlayers.single().attachedSurface)
        iptvPlayers.single().listener?.onTracksChanged(buildVideoTracks())
        assertEquals(listOf(5_000L), watchdogDelays)

        val localItem = MediaSourceItem("loc1", "Movie.mp4", "content://media/video/99", MediaCategory.LOCAL_MEDIA)
        assertTrue(controller.setQueueAndPlay(listOf(localItem)))
        assertEquals(PlaybackEngineKind.LOCAL_MEDIA, controller.activeEngineKind)
        assertEquals(PlaybackEngineKind.LOCAL_MEDIA, controller.uiState.value.activeEngine)
        assertEquals(1, iptvPlayers.single().releaseCount)
        assertEquals(1, localPlayers.size)
        assertEquals(surface, localPlayers.single().attachedSurface)
        assertEquals(listOf(localPlayers.single().proxy), replacedPlayers)

        localPlayers.single().listener?.onTracksChanged(buildVideoTracks())
        assertEquals("Local media must not schedule IPTV stall watchdog", 1, watchdogDelays.size)

        val containerErr =
            enginePlaybackException(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                UnrecognizedInputFormatException("No extractor", TestJvmUri.of(localItem.uri))
            )
        localPlayers.single().listener?.onPlayerError(containerErr)
        assertEquals(MediaPlayerStatus.ERROR, controller.uiState.value.status)
        assertEquals("Unsupported local file format", controller.uiState.value.errorMessage)
        assertEquals(1, localPlayers.single().setMediaItemsCount)

        assertTrue(controller.setQueueAndPlay(listOf(iptvItem)))
        assertEquals(PlaybackEngineKind.IPTV, controller.activeEngineKind)
        assertEquals(1, localPlayers.single().releaseCount)
        assertEquals(2, iptvPlayers.size)
        assertEquals(listOf(localPlayers.single().proxy, iptvPlayers[1].proxy), replacedPlayers)
        controller.release()
    }

    private fun createDualEngineController(
        iptvPlayers: MutableList<SplitFakePlayer>,
        localPlayers: MutableList<SplitFakePlayer>,
        replacedPlayers: MutableList<Player>,
        watchdogDelays: MutableList<Long>
    ): MediaPlayerController = MediaPlayerController(
        context = createJvmContext(),
        mainDispatcher = { action -> action() },
        watchdogScheduler = { delayMs, _ ->
            watchdogDelays += delayMs
            {}
        }
    ).apply {
        iptvEngine =
            IptvPlaybackEngine(
                customPlayerFactory = { _, _ -> SplitFakePlayer().also { iptvPlayers += it }.proxy }
            )
        localEngine =
            LocalMediaPlaybackEngine(
                customPlayerFactory = { _, _ -> SplitFakePlayer().also { localPlayers += it }.proxy }
            )
        mediaItemMapper = { item -> MediaItem.Builder().setMediaId(item.id).build() }
        setOnPlayerReplacedListener { newPlayer -> replacedPlayers += newPlayer }
    }

    @Test
    fun mixedQueueTransitionAutomaticallyHandsOffBetweenIptvAndLocalEngines() {
        val iptvPlayers = mutableListOf<SplitFakePlayer>()
        val localPlayers = mutableListOf<SplitFakePlayer>()
        val replacedPlayers = mutableListOf<Player>()

        val controller =
            MediaPlayerController(
                context = createJvmContext(),
                mainDispatcher = { action -> action() }
            ).apply {
                iptvEngine =
                    IptvPlaybackEngine(
                        customPlayerFactory = { _, _ -> SplitFakePlayer().also { iptvPlayers += it }.proxy }
                    )
                localEngine =
                    LocalMediaPlaybackEngine(
                        customPlayerFactory = { _, _ -> SplitFakePlayer().also { localPlayers += it }.proxy }
                    )
                mediaItemMapper = { item -> MediaItem.Builder().setMediaId(item.id).build() }
                setOnPlayerReplacedListener { newPlayer -> replacedPlayers += newPlayer }
            }

        val mixedQueue =
            listOf(
                MediaSourceItem("fav_iptv", "Channel", "https://cdn.test/1.m3u8", MediaCategory.FAVORITES),
                MediaSourceItem("fav_local", "Clip", "content://media/video/7", MediaCategory.FAVORITES)
            )
        assertTrue(controller.setQueueAndPlay(mixedQueue, startIndex = 0))
        assertEquals(PlaybackEngineKind.IPTV, controller.activeEngineKind)
        assertEquals(1, iptvPlayers.size)
        assertEquals(0, localPlayers.size)

        // Simulate queue advancing from item 0 (IPTV) to item 1 (LOCAL_MEDIA).
        iptvPlayers.single().currentIndex = 1
        iptvPlayers.single().playbackState = Player.STATE_READY
        iptvPlayers.single().isPlaying = true
        iptvPlayers.single().listener?.onEvents(iptvPlayers.single().proxy, Player.Events(FlagSet.Builder().build()))

        assertEquals(PlaybackEngineKind.LOCAL_MEDIA, controller.activeEngineKind)
        assertEquals("fav_local", controller.uiState.value.currentItem?.id)
        assertEquals(1, iptvPlayers.single().releaseCount)
        assertEquals(1, localPlayers.size)
        assertEquals(listOf(localPlayers.single().proxy), replacedPlayers)

        controller.release()
    }

    private inner class SplitFakePlayer {
        var listener: Player.Listener? = null
        var attachedSurface: Surface? = null
        var playbackState: Int = Player.STATE_BUFFERING
        var isPlaying: Boolean = false
        var currentIndex: Int = 0
        var setMediaItemsCount: Int = 0
        var releaseCount: Int = 0

        val proxy: Player =
            Proxy.newProxyInstance(
                Player::class.java.classLoader,
                arrayOf(Player::class.java)
            ) { _, method, args ->
                when (method.name) {
                    "equals" -> proxy === args?.firstOrNull()
                    "hashCode" -> System.identityHashCode(this)
                    "addListener" -> {
                        listener = args?.firstOrNull() as? Player.Listener
                        Unit
                    }
                    "removeListener" -> {
                        if (listener === args?.firstOrNull()) listener = null
                        Unit
                    }
                    "setVideoSurface" -> {
                        attachedSurface = args?.firstOrNull() as? Surface
                        Unit
                    }
                    "setMediaItems" -> {
                        setMediaItemsCount++
                        Unit
                    }
                    "release" -> {
                        releaseCount++
                        Unit
                    }
                    "getPlaybackState" -> playbackState
                    "isPlaying" -> isPlaying
                    "getPlayWhenReady" -> true
                    "getCurrentMediaItemIndex" -> currentIndex
                    "getDuration" -> C.TIME_UNSET
                    "getCurrentPosition" -> 0L
                    "isCurrentMediaItemLive" -> false
                    else -> defaultReturn(method.returnType)
                }
            } as Player
    }

    private fun buildVideoTracks(): Tracks {
        val format = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build()
        val group = TrackGroup("video", format)
        val trackGroup = Tracks.Group(group, false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))
        return Tracks(listOf(trackGroup))
    }

    private fun enginePlaybackException(errorCode: Int, cause: Throwable): PlaybackException =
        object : PlaybackException("Source error", cause, errorCode, Bundle.EMPTY, 0L) {}

    private fun createJvmContext(): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateStub(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocate.invoke(unsafe, clazz) as T
    }

    private fun defaultReturn(returnType: Class<*>): Any? = when (returnType) {
        Boolean::class.javaPrimitiveType -> false
        Int::class.javaPrimitiveType -> 0
        Long::class.javaPrimitiveType -> 0L
        Float::class.javaPrimitiveType -> 0f
        Double::class.javaPrimitiveType -> 0.0
        else -> null
    }
}
