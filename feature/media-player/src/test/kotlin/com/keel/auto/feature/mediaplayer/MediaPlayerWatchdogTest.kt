package com.keel.auto.feature.mediaplayer

import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.FlagSet
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import com.keel.auto.core.mirroring.MirrorInputSurfaceSink
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavioral JVM unit tests for silent video-stall watchdog scheduling, cancellation on first rendered frame,
 * concurrent release/detach leak safety, `MediaLibrarySession` player replacement hook, and HW decode scoping.
 *
 * @invariant INV-MP-03 MediaPlayerController attaches video playback to MirrorInputSurfaceSink and recovers safely.
 */
class MediaPlayerWatchdogTest {
    private class SurfaceSink(private val surface: Surface) : MirrorInputSurfaceSink {
        override fun prepareInputSurface(width: Int, height: Int): Surface = surface

        override fun updateSourceSize(width: Int, height: Int) = Unit

        override fun clearInputSurface() = Unit
    }

    @Test
    fun watchdogFiresOnceWithoutStarvationAcrossRepeatedOnEventsAndNotifiesReplacedPlayer() {
        val sink = SurfaceSink(allocateStub(Surface::class.java))
        val players = mutableListOf<WatchdogFakePlayer>()
        val replacedPlayers = mutableListOf<Player>()
        val scheduledCallbacks = mutableListOf<() -> Unit>()
        var cancelCount = 0

        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = {
                    WatchdogFakePlayer(
                        playbackState = Player.STATE_READY,
                        isPlaying = true,
                        playWhenReady = true
                    ).also { players += it }.proxy
                },
                mainDispatcher = { action -> action() },
                watchdogScheduler = { delayMs, onTimeout ->
                    assertEquals(5_000L, delayMs)
                    scheduledCallbacks += onTimeout
                    { cancelCount++ }
                }
            ).apply {
                mediaItemMapper = { item -> MediaItem.Builder().setMediaId(item.id).build() }
                setOnPlayerReplacedListener { newPlayer -> replacedPlayers += newPlayer }
            }

        assertTrue(controller.attachToSink(sink, width = 1280, height = 720))
        val item = MediaSourceItem("ch1", "Live Channel", "https://example.com/live/ch1.m3u8")
        assertTrue(controller.setQueueAndPlay(listOf(item)))
        assertEquals(1, players.size)

        val firstPlayer = players[0]
        firstPlayer.listener?.onTracksChanged(buildVideoSelectedTracks())
        assertEquals(1, scheduledCallbacks.size)
        assertEquals(0, cancelCount)

        val emptyEvents = Player.Events(FlagSet.Builder().build())
        repeat(4) {
            firstPlayer.listener?.onEvents(firstPlayer.proxy, emptyEvents)
        }
        assertEquals("Repeated onEvents must not starve the 5s watchdog", 1, scheduledCallbacks.size)
        assertEquals(0, cancelCount)

        scheduledCallbacks.single().invoke()
        assertEquals(1, firstPlayer.releaseCount)
        assertEquals(2, players.size)
        assertTrue(controller.preferSoftwareVideoDecoder)
        val rebuiltPlayer = players[1]
        assertEquals(listOf(rebuiltPlayer.proxy), replacedPlayers)
        assertEquals(1, rebuiltPlayer.prepareCount)
        assertEquals(1, rebuiltPlayer.playCount)
        assertEquals(1, rebuiltPlayer.setMediaItemsCount)

        controller.release()
    }

    @Test
    fun onRenderedFirstFrameCancelsPendingWatchdogAndPreventsRebuilding() {
        val sink = SurfaceSink(allocateStub(Surface::class.java))
        val players = mutableListOf<WatchdogFakePlayer>()
        val scheduledCallbacks = mutableListOf<() -> Unit>()
        var cancelCount = 0

        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = {
                    WatchdogFakePlayer(
                        playbackState = Player.STATE_READY,
                        isPlaying = true,
                        playWhenReady = true
                    ).also { players += it }.proxy
                },
                mainDispatcher = { action -> action() },
                watchdogScheduler = { _, onTimeout ->
                    scheduledCallbacks += onTimeout
                    { cancelCount++ }
                }
            ).apply {
                mediaItemMapper = { item -> MediaItem.Builder().setMediaId(item.id).build() }
            }

        assertTrue(controller.attachToSink(sink, width = 1280, height = 720))
        assertTrue(controller.setQueueAndPlay(listOf(MediaSourceItem("ch1", "Channel", "https://example.com/1.m3u8"))))
        val firstPlayer = players.single()

        firstPlayer.listener?.onTracksChanged(buildVideoSelectedTracks())
        assertEquals(1, scheduledCallbacks.size)
        assertEquals(0, cancelCount)

        firstPlayer.listener?.onRenderedFirstFrame()
        assertEquals(1, cancelCount)

        firstPlayer.listener?.onEvents(firstPlayer.proxy, Player.Events(FlagSet.Builder().build()))
        assertEquals(1, scheduledCallbacks.size)

        scheduledCallbacks.single().invoke()
        assertEquals(0, firstPlayer.releaseCount)
        assertEquals(1, players.size)
        assertFalse(controller.preferSoftwareVideoDecoder)

        controller.release()
    }

    @Test
    fun watchdogRebuildAbortsWithoutLeakWhenReleasedOrDetachedConcurrently() {
        listOf(true, false).forEach { simulateRelease ->
            val sink = SurfaceSink(allocateStub(Surface::class.java))
            val players = mutableListOf<WatchdogFakePlayer>()
            val replacedPlayers = mutableListOf<Player>()
            val scheduledCallbacks = mutableListOf<() -> Unit>()
            lateinit var controller: MediaPlayerController

            controller =
                MediaPlayerController(
                    context = createPureJvmContext(),
                    playerFactory = {
                        WatchdogFakePlayer(
                            playbackState = Player.STATE_READY,
                            isPlaying = true,
                            playWhenReady = true,
                            onRelease = {
                                if (players.size == 1) {
                                    if (simulateRelease) controller.release() else controller.detachFromSink()
                                }
                            }
                        ).also { players += it }.proxy
                    },
                    mainDispatcher = { action -> action() },
                    watchdogScheduler = { _, onTimeout ->
                        scheduledCallbacks += onTimeout
                        {}
                    }
                ).apply {
                    mediaItemMapper = { item -> MediaItem.Builder().setMediaId(item.id).build() }
                    setOnPlayerReplacedListener { replacedPlayers += it }
                }

            assertTrue(controller.attachToSink(sink, width = 1280, height = 720))
            assertTrue(controller.setQueueAndPlay(listOf(MediaSourceItem("ch1", "Ch", "https://example.com/1.m3u8"))))
            players.single().listener?.onTracksChanged(buildVideoSelectedTracks())
            assertEquals(1, scheduledCallbacks.size)

            scheduledCallbacks.single().invoke()
            assertEquals(1, players.size)
            assertTrue(replacedPlayers.isEmpty())
            controller.release()
        }
    }

    @Test
    fun watchdogRebuildReportsRedactedErrorWhenQueueStartFails() {
        val sink = SurfaceSink(allocateStub(Surface::class.java))
        val players = mutableListOf<WatchdogFakePlayer>()
        val scheduledCallbacks = mutableListOf<() -> Unit>()

        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = {
                    val isRebuilt = players.size == 1
                    WatchdogFakePlayer(
                        playbackState = Player.STATE_READY,
                        isPlaying = true,
                        playWhenReady = true,
                        failSetMediaItemsMessage =
                        if (isRebuilt) {
                            "Failed opening https://user:secretPass@cdn.example.com/live/u/p/10.ts?password=abc"
                        } else {
                            null
                        }
                    ).also { players += it }.proxy
                },
                mainDispatcher = { action -> action() },
                watchdogScheduler = { _, onTimeout ->
                    scheduledCallbacks += onTimeout
                    {}
                }
            ).apply {
                mediaItemMapper = { item -> MediaItem.Builder().setMediaId(item.id).build() }
            }

        assertTrue(controller.attachToSink(sink, width = 1280, height = 720))
        assertTrue(controller.setQueueAndPlay(listOf(MediaSourceItem("ch1", "Ch", "https://example.com/1.m3u8"))))
        players[0].listener?.onTracksChanged(buildVideoSelectedTracks())
        scheduledCallbacks.single().invoke()

        assertEquals(2, players.size)
        assertEquals(MediaPlayerStatus.ERROR, controller.uiState.value.status)
        assertEquals(
            "Failed opening https://user:***@cdn.example.com/live/u/***/10.ts?password=***",
            controller.uiState.value.errorMessage
        )
        controller.release()
    }

    @Test
    fun bufferingStallResetsSoftwareFallbackOnDistinctChannelWhilePlayingStallStaysSticky() {
        val sink = SurfaceSink(allocateStub(Surface::class.java))
        val players = mutableListOf<WatchdogFakePlayer>()
        val replacedPlayers = mutableListOf<Player>()
        val scheduledCallbacks = mutableListOf<() -> Unit>()

        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = {
                    WatchdogFakePlayer(
                        playbackState = Player.STATE_BUFFERING,
                        isPlaying = false,
                        playWhenReady = true
                    ).also { players += it }.proxy
                },
                mainDispatcher = { action -> action() },
                watchdogScheduler = { _, onTimeout ->
                    scheduledCallbacks += onTimeout
                    {}
                }
            ).apply {
                mediaItemMapper = { item -> MediaItem.Builder().setMediaId(item.id).build() }
                setOnPlayerReplacedListener { replacedPlayers += it }
            }

        assertTrue(controller.attachToSink(sink, width = 1280, height = 720))
        assertTrue(controller.setQueueAndPlay(listOf(MediaSourceItem("ch1", "Slow", "https://example.com/slow.m3u8"))))
        players[0].listener?.onTracksChanged(buildVideoSelectedTracks())
        scheduledCallbacks[0].invoke()
        assertTrue(controller.preferSoftwareVideoDecoder)
        assertEquals(2, players.size)

        assertTrue(controller.setQueueAndPlay(listOf(MediaSourceItem("ch2", "Fast", "https://example.com/fast.m3u8"))))
        assertFalse(controller.preferSoftwareVideoDecoder)
        assertEquals(3, players.size)
        assertEquals(listOf(players[1].proxy, players[2].proxy), replacedPlayers)

        val playingPlayer = players[2]
        playingPlayer.playbackState = Player.STATE_READY
        playingPlayer.isPlaying = true
        playingPlayer.listener?.onEvents(playingPlayer.proxy, Player.Events(FlagSet.Builder().build()))
        playingPlayer.listener?.onTracksChanged(buildVideoSelectedTracks())
        scheduledCallbacks[1].invoke()
        assertTrue(controller.preferSoftwareVideoDecoder)

        assertTrue(controller.setQueueAndPlay(listOf(MediaSourceItem("ch3", "Next", "https://example.com/next.m3u8"))))
        assertTrue(controller.preferSoftwareVideoDecoder)
        controller.release()
    }

    @Test
    fun dispatchQueuePlaybackAfterReleaseDoesNotCreatePlayerOrMutateResetUiState() {
        val pendingMainActions = mutableListOf<() -> Unit>()
        var playerCreateCount = 0
        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = {
                    playerCreateCount++
                    WatchdogFakePlayer().proxy
                },
                mainDispatcher = { action -> pendingMainActions += action }
            ).apply {
                mediaItemMapper = { item -> MediaItem.Builder().setMediaId(item.id).build() }
            }

        assertTrue(controller.setQueueAndPlay(listOf(MediaSourceItem("ch1", "Ch", "https://example.com/1.m3u8"))))
        assertEquals(1, pendingMainActions.size)
        assertEquals(0, playerCreateCount)

        controller.release()
        assertEquals(MediaPlayerUiState(), controller.uiState.value)

        pendingMainActions.single().invoke()
        assertEquals(0, playerCreateCount)
        assertEquals(MediaPlayerUiState(), controller.uiState.value)
    }

    @OptIn(UnstableApi::class)
    @Test
    fun postReleasePlayerCallbacksDoNotMutateResetUiState() {
        val fakePlayer =
            WatchdogFakePlayer(
                playbackState = Player.STATE_READY,
                isPlaying = true,
                playWhenReady = true
            )
        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = { fakePlayer.proxy },
                mainDispatcher = { action -> action() }
            ).apply {
                mediaItemMapper = { item -> MediaItem.Builder().setMediaId(item.id).build() }
            }

        assertTrue(controller.setQueueAndPlay(listOf(MediaSourceItem("ch1", "Ch", "https://example.com/1.m3u8"))))
        val listener = fakePlayer.listener!!
        controller.release()
        assertEquals(MediaPlayerUiState(), controller.uiState.value)

        listener.onEvents(fakePlayer.proxy, Player.Events(FlagSet.Builder().build()))
        listener.onTracksChanged(buildVideoSelectedTracks())
        val error =
            object : PlaybackException(
                "boom",
                null,
                ERROR_CODE_IO_UNSPECIFIED,
                allocateStub(Bundle::class.java),
                0L
            ) {}
        listener.onPlayerError(error)
        assertEquals(MediaPlayerUiState(), controller.uiState.value)
    }

    @Test
    fun synchronousWatchdogSchedulerRebuildsWithoutDeadlockOrSpuriousCancel() {
        val sink = SurfaceSink(allocateStub(Surface::class.java))
        val players = mutableListOf<WatchdogFakePlayer>()
        var cancelInvoked = 0
        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = {
                    WatchdogFakePlayer(
                        playbackState = Player.STATE_READY,
                        isPlaying = true,
                        playWhenReady = true
                    ).also { players += it }.proxy
                },
                mainDispatcher = { action -> action() },
                watchdogScheduler = { _, onTimeout ->
                    onTimeout()
                    val cancel: () -> Unit = { cancelInvoked++ }
                    cancel
                }
            ).apply {
                mediaItemMapper = { item -> MediaItem.Builder().setMediaId(item.id).build() }
            }

        assertTrue(controller.attachToSink(sink, width = 1280, height = 720))
        assertTrue(controller.setQueueAndPlay(listOf(MediaSourceItem("ch1", "Ch", "https://example.com/1.m3u8"))))
        players[0].listener?.onTracksChanged(buildVideoSelectedTracks())
        assertEquals(2, players.size)
        assertEquals(0, cancelInvoked)
        controller.release()
    }

    @Test
    fun concurrentDetachDuringWatchdogScheduleCancelsOutsideLockAndBlocksTimeout() {
        val sink = SurfaceSink(allocateStub(Surface::class.java))
        val racePlayers = mutableListOf<WatchdogFakePlayer>()
        var raceCancelInvoked = 0
        var capturedTimeout: (() -> Unit)? = null
        lateinit var raceController: MediaPlayerController
        raceController =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = {
                    WatchdogFakePlayer(
                        playbackState = Player.STATE_READY,
                        isPlaying = true,
                        playWhenReady = true
                    ).also { racePlayers += it }.proxy
                },
                mainDispatcher = { action -> action() },
                watchdogScheduler = { _, onTimeout ->
                    capturedTimeout = onTimeout
                    raceController.detachFromSink()
                    val cancel: () -> Unit = { raceCancelInvoked++ }
                    cancel
                }
            ).apply {
                mediaItemMapper = { item -> MediaItem.Builder().setMediaId(item.id).build() }
            }

        assertTrue(raceController.attachToSink(sink, width = 1280, height = 720))
        assertTrue(raceController.setQueueAndPlay(listOf(MediaSourceItem("ch2", "Ch2", "https://example.com/2.m3u8"))))
        racePlayers.single().listener?.onTracksChanged(buildVideoSelectedTracks())
        assertEquals(1, raceCancelInvoked)
        capturedTimeout?.invoke()
        assertEquals(1, racePlayers.size)
        raceController.release()
    }

    @Test
    fun explicitSoftwareCompatibilityModePersistsAcrossChannelsAndRebuildsLive() {
        val sink = SurfaceSink(allocateStub(Surface::class.java))
        val players = mutableListOf<WatchdogFakePlayer>()
        val replacedPlayers = mutableListOf<Player>()
        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = {
                    WatchdogFakePlayer(
                        playbackState = Player.STATE_READY,
                        isPlaying = true,
                        playWhenReady = true
                    ).also { players += it }.proxy
                },
                mainDispatcher = { action -> action() }
            ).apply {
                mediaItemMapper = { item -> MediaItem.Builder().setMediaId(item.id).build() }
                setOnPlayerReplacedListener { replacedPlayers += it }
            }

        assertTrue(controller.attachToSink(sink, width = 1280, height = 720))
        assertTrue(controller.setQueueAndPlay(listOf(MediaSourceItem("ch1", "Sport TV 1", "https://ex.com/s1.m3u8"))))
        assertEquals(1, players.size)
        assertFalse(controller.uiState.value.preferSoftwareVideoDecoder)

        controller.setPreferSoftwareVideoDecoder(true)
        assertTrue(controller.preferSoftwareVideoDecoder)
        assertTrue(controller.uiState.value.preferSoftwareVideoDecoder)
        assertEquals(1, players[0].releaseCount)
        assertEquals(2, players.size)
        assertEquals(listOf(players[1].proxy), replacedPlayers)
        assertEquals(1, players[1].prepareCount)

        // Switching to another channel keeps explicit compatibility mode enabled.
        assertTrue(controller.setQueueAndPlay(listOf(MediaSourceItem("ch2", "Sport TV 2", "https://ex.com/s2.m3u8"))))
        assertTrue(controller.preferSoftwareVideoDecoder)
        assertTrue(controller.uiState.value.preferSoftwareVideoDecoder)

        controller.setPreferSoftwareVideoDecoder(false)
        assertFalse(controller.preferSoftwareVideoDecoder)
        assertFalse(controller.uiState.value.preferSoftwareVideoDecoder)
        assertEquals(1, players[1].releaseCount)
        assertEquals(3, players.size)

        controller.release()
    }

    private fun createPureJvmContext(): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getSystemService(name: String): Any? = null
    }

    private fun buildVideoSelectedTracks(): Tracks {
        val format = Format.Builder().setId("v1").setSampleMimeType("video/avc").setWidth(1280).setHeight(720).build()
        val group = allocateStub(TrackGroup::class.java)
        setTrackGroupField(group, "id", "video-group")
        setTrackGroupField(group, "type", C.TRACK_TYPE_VIDEO)
        setTrackGroupField(group, "length", 1)
        setTrackGroupField(group, "formats", arrayOf(format))
        setTrackGroupField(group, "hashCode", "video-group".hashCode())
        val tracksGroup = Tracks.Group(group, false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))
        return Tracks(listOf(tracksGroup))
    }

    private fun setTrackGroupField(target: TrackGroup, name: String, value: Any?) {
        val field = TrackGroup::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateStub(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, clazz) as T
    }

    private class WatchdogFakePlayer(
        var playbackState: Int = Player.STATE_IDLE,
        var isPlaying: Boolean = false,
        var playWhenReady: Boolean = false,
        private val failSetMediaItemsMessage: String? = null,
        private val onRelease: () -> Unit = {}
    ) {
        var listener: Player.Listener? = null
        var releaseCount = 0
        var prepareCount = 0
        var playCount = 0
        var setMediaItemsCount = 0

        val proxy: Player =
            Proxy.newProxyInstance(
                Player::class.java.classLoader,
                arrayOf(Player::class.java)
            ) { instance, method, args ->
                when (method.name) {
                    "equals" -> args?.firstOrNull() === instance
                    "hashCode" -> System.identityHashCode(instance)
                    "toString" -> "WatchdogFakePlayer@${System.identityHashCode(instance)}"
                    "addListener" -> Unit.also { listener = args?.firstOrNull() as? Player.Listener }
                    "removeListener" -> Unit.also { listener = null }
                    "setMediaItems" -> handleSetMediaItems()
                    "prepare" -> Unit.also { prepareCount++ }
                    "play" -> Unit.also { playCount++ }
                    "release" -> handleRelease()
                    "getPlaybackState" -> playbackState
                    "isPlaying" -> isPlaying
                    "getPlayWhenReady" -> playWhenReady
                    "getDuration", "getCurrentPosition" -> 0L
                    "getCurrentMediaItemIndex", "getMediaItemCount" -> 0
                    "getPlayerError" -> null
                    else -> defaultReturn(method.returnType)
                }
            } as Player

        private fun handleSetMediaItems() {
            setMediaItemsCount++
            if (failSetMediaItemsMessage != null) {
                error(failSetMediaItemsMessage)
            }
        }

        private fun handleRelease() {
            releaseCount++
            onRelease()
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
}
