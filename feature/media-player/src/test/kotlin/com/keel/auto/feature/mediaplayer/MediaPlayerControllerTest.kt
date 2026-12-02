package com.keel.auto.feature.mediaplayer

import android.content.Context
import android.content.ContextWrapper
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.FlagSet
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import com.keel.auto.core.mirroring.MirrorInputSurfaceSink
import java.io.File
import java.lang.reflect.Proxy
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.w3c.dom.Element

/**
 * Unit tests for [MediaPlayerController] state transitions, [MediaPlayerRuntime] isolation,
 * and `INV-MP-02`/`INV-MP-03` contracts on pure JVM.
 *
 * @invariant INV-MP-02 KeelMediaLibraryService uses ExoPlayer with USAGE_MEDIA (handleAudioFocus = true,
 *     setHandleAudioBecomingNoisy = true), foregroundServiceType="mediaPlayback", and deterministic release.
 * @invariant INV-MP-03 MediaPlayerController attaches video playback to MirrorInputSurfaceSink.prepareInputSurface
 *     and publishes immutable StateFlow<MediaPlayerUiState>.
 */
class MediaPlayerControllerTest {
    private class RecordingSink(private val surfaceToPrepare: Surface? = null) : MirrorInputSurfaceSink {
        val preparedSizes = mutableListOf<Pair<Int, Int>>()
        val updatedSourceSizes = mutableListOf<Pair<Int, Int>>()
        val updatedSourceAspects = mutableListOf<Pair<Int, Int>>()
        var clearCount = 0

        override fun prepareInputSurface(width: Int, height: Int): Surface? {
            preparedSizes += width to height
            return surfaceToPrepare
        }

        override fun updateSourceSize(width: Int, height: Int) {
            updatedSourceSizes += width to height
        }

        override fun updateSourceAspect(width: Int, height: Int) {
            updatedSourceAspects += width to height
        }

        override fun clearInputSurface() {
            clearCount++
        }
    }

    @Before
    fun setUp() {
        MediaPlayerRuntime.registerController(null)
    }

    @After
    fun tearDown() {
        MediaPlayerRuntime.registerController(null)
    }

    @Test
    fun uiStateTransitionsAcrossIdleBufferingAndError() {
        val dispatchedActions = mutableListOf<() -> Unit>()
        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = { createFakePlayer() },
                mainDispatcher = { action -> dispatchedActions += action }
            )

        assertEquals(MediaPlayerStatus.IDLE, controller.uiState.value.status)
        assertNull(controller.uiState.value.currentItem)
        assertTrue(controller.uiState.value.queue.isEmpty())

        assertFalse(controller.playUri("javascript:alert(1)"))
        assertEquals(MediaPlayerStatus.ERROR, controller.uiState.value.status)
        assertNotNull(controller.uiState.value.errorMessage)

        val validQueue =
            listOf(
                MediaSourceItem("id1", "Stream 1", "https://example.com/1.m3u8"),
                MediaSourceItem("id2", "Stream 2", "http://example.com/2.m3u8")
            )
        assertTrue(controller.setQueueAndPlay(validQueue, startIndex = 1))
        assertEquals(MediaPlayerStatus.BUFFERING, controller.uiState.value.status)
        assertEquals(validQueue[1], controller.uiState.value.currentItem)
        assertEquals(validQueue, controller.uiState.value.queue)
        assertNull(controller.uiState.value.errorMessage)
        assertEquals(1, dispatchedActions.size)

        controller.getOrCreatePlayer()
        controller.pause()
        assertEquals(MediaPlayerStatus.PAUSED, controller.uiState.value.status)

        controller.stop()
        assertEquals(MediaPlayerStatus.IDLE, controller.uiState.value.status)
        assertEquals(0L, controller.uiState.value.positionMs)

        assertFalse(controller.setQueueAndPlay(emptyList()))
        assertEquals(MediaPlayerStatus.IDLE, controller.uiState.value.status)

        val badOnly = listOf(MediaSourceItem("bad", "Bad", "data:text/plain,bad"))
        assertFalse(controller.setQueueAndPlay(badOnly))
        assertEquals(MediaPlayerStatus.ERROR, controller.uiState.value.status)

        controller.release()
        assertEquals(MediaPlayerStatus.IDLE, controller.uiState.value.status)
        assertFalse(controller.setQueueAndPlay(validQueue))
    }

    @Test
    fun mapPlaybackStatusCoversBufferingPlayingPausedAndIdle() {
        assertEquals(
            MediaPlayerStatus.BUFFERING,
            MediaPlayerEngine.mapPlaybackStatus(Player.STATE_BUFFERING, isPlaying = false, playWhenReady = false)
        )
        assertEquals(
            MediaPlayerStatus.PLAYING,
            MediaPlayerEngine.mapPlaybackStatus(Player.STATE_READY, isPlaying = true, playWhenReady = true)
        )
        assertEquals(
            MediaPlayerStatus.PAUSED,
            MediaPlayerEngine.mapPlaybackStatus(Player.STATE_READY, isPlaying = false, playWhenReady = false)
        )
        assertEquals(
            MediaPlayerStatus.IDLE,
            MediaPlayerEngine.mapPlaybackStatus(Player.STATE_ENDED, isPlaying = false, playWhenReady = false)
        )
    }

    @Test
    fun playerListenerSyncsPlayingPausedAndVideoSizeToSink() {
        val sink = RecordingSink()
        var currentState = MediaPlayerUiState()
        val playingPlayer =
            createFakePlayer(
                playbackState = Player.STATE_READY,
                isPlaying = true,
                playWhenReady = true,
                durationMs = 90_000L,
                positionMs = 12_500L
            )
        val pausedPlayer =
            createFakePlayer(
                playbackState = Player.STATE_READY,
                isPlaying = false,
                playWhenReady = false,
                durationMs = 90_000L,
                positionMs = 15_000L
            )
        val listener =
            MediaPlayerEngine.createPlayerListener(
                onStateSync = { player ->
                    val status =
                        MediaPlayerEngine.mapPlaybackStatus(
                            player.playbackState,
                            player.isPlaying,
                            player.playWhenReady
                        )
                    currentState =
                        currentState.copy(
                            status = status,
                            positionMs = player.currentPosition,
                            durationMs = player.duration,
                            errorMessage = null
                        )
                },
                onError = { err ->
                    currentState = currentState.copy(status = MediaPlayerStatus.ERROR, errorMessage = err.message)
                },
                onVideoSize = { size ->
                    if (size.width > 0 && size.height > 0) {
                        sink.updateSourceSize(size.width, size.height)
                    }
                }
            )

        listener.onVideoSizeChanged(VideoSize(1920, 1080))
        assertEquals(listOf(1920 to 1080), sink.updatedSourceSizes)

        val emptyEvents = Player.Events(FlagSet.Builder().build())
        listener.onEvents(playingPlayer, emptyEvents)
        assertEquals(MediaPlayerStatus.PLAYING, currentState.status)
        assertEquals(12_500L, currentState.positionMs)
        assertEquals(90_000L, currentState.durationMs)

        listener.onEvents(pausedPlayer, emptyEvents)
        assertEquals(MediaPlayerStatus.PAUSED, currentState.status)
        assertEquals(15_000L, currentState.positionMs)
    }

    @Test
    fun attachToSinkRejectsInvalidDimensionsAndDetachesCleanly() {
        val sink = RecordingSink()
        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = { createFakePlayer() },
                mainDispatcher = { action -> action() }
            )

        assertFalse(controller.attachToSink(sink, width = 0, height = 720))
        assertFalse(controller.attachToSink(sink, width = 1280, height = -1))
        assertTrue(sink.preparedSizes.isEmpty())

        assertFalse(controller.attachToSink(sink, width = 1280, height = 720))
        assertEquals(listOf(1280 to 720), sink.preparedSizes)

        controller.detachFromSink()
        controller.release()
        controller.release()
        assertFalse(controller.attachToSink(sink, width = 1280, height = 720))
    }

    @Test
    fun mediaPlayerRuntimeRegistrationAndReleaseIsolationOnJvm() {
        assertNull(MediaPlayerRuntime.getController())

        val first =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = { createFakePlayer() },
                mainDispatcher = { action -> action() }
            )
        val second =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = { createFakePlayer() },
                mainDispatcher = { action -> action() }
            )

        MediaPlayerRuntime.registerController(first)
        assertSame(first, MediaPlayerRuntime.getController())

        MediaPlayerRuntime.registerController(second)
        assertSame(second, MediaPlayerRuntime.getController())

        first.release()
        assertSame(second, MediaPlayerRuntime.getController())

        second.release()
        assertNull(MediaPlayerRuntime.getController())
    }

    @Test
    fun mediaLibraryServiceManifestAndExoPlayerAudioFocusContractsHold() {
        val manifestFile = resolveMediaPlayerFile("src/main/AndroidManifest.xml")
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        val document = factory.newDocumentBuilder().parse(manifestFile)

        val permissions = elementsNamed(document.documentElement, "uses-permission")
        assertTrue(permissions.any { androidAttr(it, "name") == "android.permission.INTERNET" })
        assertTrue(permissions.any { androidAttr(it, "name") == "android.permission.WAKE_LOCK" })
        assertTrue(permissions.any { androidAttr(it, "name") == "android.permission.FOREGROUND_SERVICE" })
        assertTrue(
            permissions.any {
                androidAttr(it, "name") == "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"
            }
        )

        val services = elementsNamed(document.documentElement, "service")
        val libraryService = services.firstOrNull { androidAttr(it, "name") == ".KeelMediaLibraryService" }
        assertNotNull("Expected .KeelMediaLibraryService declaration", libraryService)
        assertEquals("mediaPlayback", androidAttr(libraryService!!, "foregroundServiceType"))

        val enginePath = "src/main/kotlin/com/keel/auto/feature/mediaplayer/MediaPlayerEngine.kt"
        val engineSource = resolveMediaPlayerFile(enginePath).readText()
        assertTrue(engineSource.contains("setUsage(C.USAGE_MEDIA)"))
        assertTrue(engineSource.contains("setAudioAttributes(audioAttributes, true)"))
        assertTrue(engineSource.contains("setHandleAudioBecomingNoisy(true)"))

        val servicePath = "src/main/kotlin/com/keel/auto/feature/mediaplayer/KeelMediaLibraryService.kt"
        val serviceSource = resolveMediaPlayerFile(servicePath).readText()
        assertTrue(serviceSource.contains("onDestroy()"))
        assertTrue(serviceSource.contains("activeController?.release()"))
    }

    @Test
    fun detachFromSinkClearsSinkSynchronouslyBeforeDeferredPlayerDetachAndProviderContractExists() {
        val sink = RecordingSink()
        val pendingActions = mutableListOf<() -> Unit>()
        val surfaceArgs = mutableListOf<Any?>()
        val fakePlayer =
            Proxy.newProxyInstance(
                Player::class.java.classLoader,
                arrayOf(Player::class.java)
            ) { _, method, args ->
                if (method.name == "setVideoSurface") {
                    surfaceArgs += args?.firstOrNull()
                }
                defaultReturnValue(method.returnType)
            } as Player
        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = { fakePlayer },
                mainDispatcher = { action -> pendingActions += action }
            )

        controller.getOrCreatePlayer()
        val attachedSinkField = MediaPlayerController::class.java.getDeclaredField("attachedSink")
        attachedSinkField.isAccessible = true
        attachedSinkField.set(controller, sink)

        controller.detachFromSink()
        assertEquals(1, sink.clearCount)
        assertTrue(surfaceArgs.isEmpty())
        assertEquals(1, pendingActions.size)

        pendingActions.removeAt(0).invoke()
        assertEquals(listOf<Any?>(null), surfaceArgs)
        assertEquals(1, sink.clearCount)

        assertTrue(MediaPlayerControllerProvider::class.java.isInterface)
        val servicePath = "src/main/kotlin/com/keel/auto/feature/mediaplayer/KeelMediaLibraryService.kt"
        val serviceSource = resolveMediaPlayerFile(servicePath).readText()
        assertTrue(serviceSource.contains("MediaPlayerControllerProvider"))
        assertTrue(serviceSource.contains("provideMediaPlayerController()"))
    }

    @Test
    fun availableCatalogItemsReturnsValidCatalogOrFallsBackToValidQueueItems() {
        val dispatchedActions = mutableListOf<() -> Unit>()
        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = { createFakePlayer() },
                mainDispatcher = { action -> dispatchedActions += action }
            )

        assertTrue(controller.availableCatalogItems().isEmpty())

        val queueItems =
            listOf(
                MediaSourceItem("q1", "Queue 1", "https://example.com/q1.m3u8"),
                MediaSourceItem("q2", "Queue 2", "http://example.com/q2.m3u8")
            )
        assertTrue(controller.setQueueAndPlay(queueItems, startIndex = 0))
        assertEquals(1, dispatchedActions.size)

        val validCatalogItem1 = MediaSourceItem("c1", "Catalog 1", "https://example.com/c1.m3u8")
        val validCatalogItem2 = MediaSourceItem("c2", "Catalog 2", "file:///sdcard/video.mp4")
        val invalidCatalogItem = MediaSourceItem("bad", "Bad", "javascript:alert(1)")
        val blankCatalogItem = MediaSourceItem("blank", "Blank", "   ")
        controller.catalogItems = listOf(validCatalogItem1, invalidCatalogItem, validCatalogItem2, blankCatalogItem)

        assertEquals(listOf(validCatalogItem1, validCatalogItem2), controller.availableCatalogItems())

        controller.catalogItems = emptyList()
        assertEquals(queueItems, controller.availableCatalogItems())
    }

    @Test
    fun selectItemStartsPlaybackPreservesQueueAndRejectsMissingOrReleased() {
        val dispatchedActions = mutableListOf<() -> Unit>()
        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = { createFakePlayer() },
                mainDispatcher = { action -> dispatchedActions += action }
            )

        val item1 = MediaSourceItem("id1", "Channel 1", "https://example.com/1.m3u8")
        val item2 = MediaSourceItem("id2", "Channel 2", "https://example.com/2.m3u8")
        val item3 = MediaSourceItem("id3", "Channel 3", "content://media/external/video/3")
        val invalidItem = MediaSourceItem("bad", "Blocked", "data:text/plain,bad")
        val originalCatalog = listOf(item1, invalidItem, item2, item3)
        val validItems = listOf(item1, item2, item3)
        controller.catalogItems = originalCatalog

        assertFalse(controller.selectItem("missing"))
        assertFalse(controller.selectItem("bad"))
        assertEquals(MediaPlayerStatus.IDLE, controller.uiState.value.status)

        assertTrue(controller.selectItem("id2"))
        assertEquals(MediaPlayerStatus.BUFFERING, controller.uiState.value.status)
        assertEquals(item2, controller.uiState.value.currentItem)
        assertEquals(validItems, controller.uiState.value.queue)
        assertEquals(originalCatalog, controller.catalogItems)

        // Fallback to queue when catalogItems is cleared
        controller.catalogItems = emptyList()
        assertTrue(controller.selectItem("id1"))
        assertEquals(MediaPlayerStatus.BUFFERING, controller.uiState.value.status)
        assertEquals(item1, controller.uiState.value.currentItem)
        assertEquals(validItems, controller.uiState.value.queue)

        controller.release()
        assertFalse(controller.selectItem("id1"))
        assertEquals(MediaPlayerStatus.IDLE, controller.uiState.value.status)
    }

    @Test
    fun dashAndSmoothStreamingMediaSourceFactoriesArePackagedOnClasspath() {
        val classLoader = MediaPlayerController::class.java.classLoader
        assertNotNull(Class.forName("androidx.media3.exoplayer.dash.DashMediaSource\$Factory", false, classLoader))
        assertNotNull(
            Class.forName("androidx.media3.exoplayer.smoothstreaming.SsMediaSource\$Factory", false, classLoader)
        )
    }

    @Test
    fun setQueueAndPlayFallsBackToSelectedItemAndReportsErrorInsteadOfCrashing() {
        var preparedCount = 0
        var playCount = 0
        val queuedSizes = mutableListOf<Int>()
        val selectivePlayer =
            createQueueSetupFakePlayer(
                queuedSizes = queuedSizes,
                failWhenQueueExceedsOne = true,
                onPrepare = { preparedCount++ },
                onPlay = { playCount++ }
            )
        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = { selectivePlayer },
                mainDispatcher = { action -> action() }
            ).apply {
                mediaItemMapper = { item -> MediaItem.Builder().setMediaId(item.id).build() }
            }
        val hlsItem = MediaSourceItem("hls1", "Channel HLS", "https://example.com/live.m3u8")
        val mpdItem = MediaSourceItem("mpd1", "Channel DASH", "https://example.com/live.mpd")
        assertTrue(controller.setQueueAndPlay(listOf(hlsItem, mpdItem), startIndex = 0))
        assertEquals(listOf(2, 1), queuedSizes)
        assertEquals(1, preparedCount)
        assertEquals(1, playCount)
        assertEquals(MediaPlayerStatus.BUFFERING, controller.uiState.value.status)
        assertEquals(hlsItem, controller.uiState.value.currentItem)
        assertEquals(listOf(hlsItem), controller.uiState.value.queue)
        assertNull(controller.uiState.value.errorMessage)

        val alwaysFailingPlayer =
            createQueueSetupFakePlayer(queuedSizes = mutableListOf(), alwaysFail = true)
        val failingController =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = { alwaysFailingPlayer },
                mainDispatcher = { action -> action() }
            ).apply {
                mediaItemMapper = { item -> MediaItem.Builder().setMediaId(item.id).build() }
            }
        assertTrue(failingController.setQueueAndPlay(listOf(mpdItem), startIndex = 0))
        assertEquals(MediaPlayerStatus.ERROR, failingController.uiState.value.status)
        assertEquals("Unsupported IPTV stream factory", failingController.uiState.value.errorMessage)
    }

    @Test
    fun onVideoSizeChangedInvokesUpdateSourceAspectWithoutUpdateSourceSize() {
        val sink = RecordingSink(surfaceToPrepare = allocateStub(Surface::class.java))
        var capturedListener: Player.Listener? = null
        val fakePlayer = createListenerCapturingPlayer { capturedListener = it }
        val controller =
            MediaPlayerController(
                context = createPureJvmContext(),
                playerFactory = { fakePlayer },
                mainDispatcher = { action -> action() }
            )
        assertTrue(controller.attachToSink(sink, width = 1280, height = 720))
        controller.getOrCreatePlayer()

        capturedListener?.onVideoSizeChanged(VideoSize(0, 720))
        capturedListener?.onVideoSizeChanged(VideoSize(1920, 1080))

        assertEquals(listOf(1920 to 1080), sink.updatedSourceAspects)
        assertTrue(sink.updatedSourceSizes.isEmpty())
        controller.release()
    }

    private fun createQueueSetupFakePlayer(
        queuedSizes: MutableList<Int>,
        failWhenQueueExceedsOne: Boolean = false,
        alwaysFail: Boolean = false,
        onPrepare: () -> Unit = {},
        onPlay: () -> Unit = {}
    ): Player = Proxy.newProxyInstance(
        Player::class.java.classLoader,
        arrayOf(Player::class.java)
    ) { _, method, args ->
        when (method.name) {
            "setMediaItems" -> handleFakeSetMediaItems(args, queuedSizes, failWhenQueueExceedsOne, alwaysFail)
            "prepare" -> onPrepare().let { Unit }
            "play" -> onPlay().let { Unit }
            "getPlaybackState" -> Player.STATE_IDLE
            "getCurrentMediaItemIndex" -> 0
            "getMediaItemCount" -> 0
            "getPlayerError" -> null
            else -> defaultReturnValue(method.returnType)
        }
    } as Player

    private fun handleFakeSetMediaItems(
        args: Array<Any?>?,
        queuedSizes: MutableList<Int>,
        failWhenQueueExceedsOne: Boolean,
        alwaysFail: Boolean
    ) {
        if (alwaysFail) {
            error("Unsupported IPTV stream factory")
        }
        val items = args?.firstOrNull() as? List<*>
        val count = items?.size ?: 0
        queuedSizes += count
        if (failWhenQueueExceedsOne && count > 1) {
            throw IllegalStateException(
                ClassNotFoundException("androidx.media3.exoplayer.dash.DashMediaSource\$Factory")
            )
        }
    }

    private fun createPureJvmContext(): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this

        override fun getSystemService(name: String): Any? = null
    }

    private fun createListenerCapturingPlayer(onListener: (Player.Listener) -> Unit): Player = Proxy.newProxyInstance(
        Player::class.java.classLoader,
        arrayOf(Player::class.java)
    ) { _, method, args ->
        when (method.name) {
            "addListener" -> (args?.firstOrNull() as? Player.Listener)?.let(onListener)
            "getPlaybackState" -> Player.STATE_IDLE
            "getPlayerError" -> null
            else -> defaultReturnValue(method.returnType)
        }
    } as Player

    private fun createFakePlayer(
        playbackState: Int = Player.STATE_IDLE,
        isPlaying: Boolean = false,
        playWhenReady: Boolean = false,
        durationMs: Long = C.TIME_UNSET,
        positionMs: Long = 0L
    ): Player = Proxy.newProxyInstance(
        Player::class.java.classLoader,
        arrayOf(Player::class.java)
    ) { _, method, _ ->
        when (method.name) {
            "getPlaybackState" -> playbackState
            "isPlaying" -> isPlaying
            "getPlayWhenReady" -> playWhenReady
            "getDuration" -> durationMs
            "getCurrentPosition" -> positionMs
            "getCurrentMediaItemIndex" -> 0
            "getMediaItemCount" -> 0
            "hasNextMediaItem", "hasPreviousMediaItem" -> false
            "getPlayerError" -> null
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

    private fun resolveMediaPlayerFile(relativeFromModule: String): File {
        val resolved =
            listOf(
                File(relativeFromModule),
                File("feature/media-player/$relativeFromModule")
            ).firstOrNull { it.isFile }
        return checkNotNull(resolved) {
            "Expected file at $relativeFromModule or feature/media-player/$relativeFromModule"
        }
    }

    private fun elementsNamed(root: Element, tagName: String): List<Element> {
        val nodes = root.getElementsByTagName(tagName)
        return (0 until nodes.length).mapNotNull { index -> nodes.item(index) as? Element }
    }

    private fun androidAttr(element: Element, localName: String): String? = element
        .getAttributeNS("http://schemas.android.com/apk/res/android", localName)
        .takeIf { it.isNotEmpty() }
        ?: element.getAttribute("android:$localName").takeIf { it.isNotEmpty() }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateStub(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, clazz) as T
    }
}
