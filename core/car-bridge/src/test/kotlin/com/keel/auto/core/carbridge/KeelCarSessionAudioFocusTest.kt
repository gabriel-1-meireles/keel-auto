package com.keel.auto.core.carbridge

import android.media.session.PlaybackState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying [KeelCarSession] lazy [CarAudioFocusManager] acquisition and abandonment
 * across `PreconditionScreen` (`Idle`/`WaitingPermission`), `VideoSourceState.Active`, and destroy.
 *
 * @invariant INV-CB-05 KeelCarSession requests audio focus lazily when media/video becomes active
 *     and abandons focus on returning to WaitingPermission/Idle or session teardown.
 */
class KeelCarSessionAudioFocusTest {
    @Test
    fun syncAudioFocusRemainsIdleOnPreconditionStatesAndAcquiresLazilyOnActive() {
        val focusEvents = mutableListOf<CarAudioFocusState>()
        val focusManager = createJvmSafeAudioFocusManager(focusEvents)
        val session = createJvmSafeCarSession(focusManager)

        assertFalse(readBooleanField(session, "hasRequestedAudioFocus"))

        // Staying idle or waiting permission on PreconditionScreen must NOT acquire audio focus.
        invokeSyncAudioFocusForState(session, VideoSourceState.Idle)
        assertFalse(readBooleanField(session, "hasRequestedAudioFocus"))
        assertTrue(focusEvents.isEmpty())

        invokeSyncAudioFocusForState(session, VideoSourceState.WaitingPermission)
        assertFalse(readBooleanField(session, "hasRequestedAudioFocus"))
        assertTrue(focusEvents.isEmpty())

        // Transitioning to Active lazily acquires audio focus once.
        invokeSyncAudioFocusForState(session, VideoSourceState.Active)
        assertTrue(readBooleanField(session, "hasRequestedAudioFocus"))

        // Repeated Active or Paused keeps focus without re-requesting or abandoning.
        invokeSyncAudioFocusForState(session, VideoSourceState.Active)
        invokeSyncAudioFocusForState(session, VideoSourceState.Paused)
        assertTrue(readBooleanField(session, "hasRequestedAudioFocus"))
        assertTrue(focusEvents.isEmpty())

        // Returning to WaitingPermission abandons audio focus.
        invokeSyncAudioFocusForState(session, VideoSourceState.WaitingPermission)
        assertFalse(readBooleanField(session, "hasRequestedAudioFocus"))
        assertEquals(listOf(CarAudioFocusState.NONE), focusEvents)

        // Acquiring again and returning to Idle abandons audio focus.
        invokeSyncAudioFocusForState(session, VideoSourceState.Active)
        assertTrue(readBooleanField(session, "hasRequestedAudioFocus"))
        invokeSyncAudioFocusForState(session, VideoSourceState.Idle)
        assertFalse(readBooleanField(session, "hasRequestedAudioFocus"))
        assertEquals(listOf(CarAudioFocusState.NONE, CarAudioFocusState.NONE), focusEvents)
    }

    @Test
    fun releaseBridgeAbandonsHeldAudioFocusAndClearsFocusManager() {
        val focusEvents = mutableListOf<CarAudioFocusState>()
        val focusManager = createJvmSafeAudioFocusManager(focusEvents)
        val session = createJvmSafeCarSession(focusManager)

        invokeSyncAudioFocusForState(session, VideoSourceState.Active)
        assertTrue(readBooleanField(session, "hasRequestedAudioFocus"))

        val releaseMethod = KeelCarSession::class.java.getDeclaredMethod("releaseBridge")
        releaseMethod.isAccessible = true
        releaseMethod.invoke(session)

        assertFalse(readBooleanField(session, "hasRequestedAudioFocus"))
        assertEquals(listOf(CarAudioFocusState.NONE), focusEvents)
        assertNull(readNullableField(session, "audioFocusManager"))
        assertNull(readNullableField(session, "mediaSession"))
    }

    @Test
    fun keelCarSessionSourceEnforcesLazyAudioFocusWithoutEagerRequestInEnsureBridgeStarted() {
        val source = resolveCarBridgeMainFile("KeelCarSession.kt").readText()
        val ensureBlock =
            source
                .substringAfter("private fun ensureBridgeStarted()")
                .substringBefore("private fun startObservers()")

        assertFalse(ensureBlock.contains("requestFocus("))
        assertFalse(ensureBlock.contains("ensureAudioFocusRequested("))

        val onCreateBlock =
            source
                .substringAfter("override fun onCreateScreen(")
                .substringBefore("override fun onCarConfigurationChanged(")
        assertTrue(onCreateBlock.contains("syncAudioFocusForState(initialState)"))

        val syncBlock =
            source
                .substringAfter("private fun syncAudioFocusForState(")
                .substringBefore("private fun ensureAudioFocusRequested(")
        assertTrue(syncBlock.contains("VideoSourceState.Active -> ensureAudioFocusRequested()"))
        assertTrue(syncBlock.contains("VideoSourceState.Idle, VideoSourceState.WaitingPermission ->"))
        assertTrue(syncBlock.contains("abandonAudioFocusIfHeld()"))
    }

    @Test
    fun syncAudioFocusYieldsToExoPlayerWhenMediaPlayerModeIsActive() {
        val focusEvents = mutableListOf<CarAudioFocusState>()
        val focusManager = createJvmSafeAudioFocusManager(focusEvents)
        val activeModeFlow = MutableStateFlow(CarVideoSourceMode.SCREEN_MIRROR)
        val switcher =
            object : CarVideoSourceSwitcher {
                override val activeMode = activeModeFlow
                override fun selectMode(mode: CarVideoSourceMode) {
                    activeModeFlow.value = mode
                }
                override fun cycleMode(): CarVideoSourceMode = activeModeFlow.value
            }
        val session =
            createJvmSafeCarSession(
                focusManager = focusManager,
                dependencies = NoOpCarBridgeDependencies.create().copy(sourceSwitcher = switcher)
            )

        // SCREEN_MIRROR acquires CarAudioFocusManager focus normally.
        invokeSyncAudioFocusForState(session, VideoSourceState.Active)
        assertTrue(readBooleanField(session, "hasRequestedAudioFocus"))

        // Switching to MEDIA_PLAYER abandons CarAudioFocusManager focus so ExoPlayer owns USAGE_MEDIA without fighting.
        activeModeFlow.value = CarVideoSourceMode.MEDIA_PLAYER
        invokeSyncAudioFocusForState(session, VideoSourceState.Active)
        assertFalse(
            "KeelCarSession must yield CarAudioFocusManager focus while ExoPlayer manages MEDIA_PLAYER audio focus",
            readBooleanField(session, "hasRequestedAudioFocus")
        )
        assertEquals(listOf(CarAudioFocusState.NONE), focusEvents)
    }

    @Test
    fun mediaPlayerModePreservesPlayingAndPausedPlaybackStateWithoutStateNoneOverwrite() {
        val fakePlatform = FakePlatformMediaSession()
        val mediaSession = KeelMediaSession(platformSession = fakePlatform).apply { start() }
        val activeModeFlow = MutableStateFlow(CarVideoSourceMode.MEDIA_PLAYER)
        val mediaStateFlow =
            MutableStateFlow(
                CarMediaState(
                    status = CarMediaPlaybackStatus.PLAYING,
                    currentItem = CarMediaEntry(id = "ch1", title = "RTP 1", subtitle = "Live")
                )
            )
        val deps =
            NoOpCarBridgeDependencies.create().copy(
                sourceSwitcher = createMutableSwitcher(activeModeFlow),
                mediaController = createStubMediaController(mediaStateFlow)
            )

        fakePlatform.playbackStates.clear()

        // Calls matching onCreateScreen() and routeToState() must NOT overwrite to STATE_NONE.
        syncMediaSessionForVideoState(deps, mediaSession, VideoSourceState.Active)
        assertEquals(listOf(PlaybackState.STATE_PLAYING), fakePlatform.playbackStates)

        mediaStateFlow.value = mediaStateFlow.value.copy(status = CarMediaPlaybackStatus.PAUSED)
        syncMediaSessionForVideoState(deps, mediaSession, VideoSourceState.Active)
        assertEquals(
            listOf(PlaybackState.STATE_PLAYING, PlaybackState.STATE_PAUSED),
            fakePlatform.playbackStates
        )
        assertFalse(fakePlatform.playbackStates.contains(PlaybackState.STATE_NONE))

        // Switching back to SCREEN_MIRROR with IDLE media restores video-state + audio-focus driven MediaSession.
        mediaStateFlow.value = CarMediaState(status = CarMediaPlaybackStatus.IDLE)
        activeModeFlow.value = CarVideoSourceMode.SCREEN_MIRROR
        assertFalse(isMediaPlayerManagingAudioFocus(deps))
        syncMediaSessionForVideoState(deps, mediaSession, VideoSourceState.Active)
        mediaSession.onAudioFocusChanged(CarAudioFocusState.GAINED)
        assertEquals(PlaybackState.STATE_PLAYING, fakePlatform.playbackStates.last())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun observeMediaControllerYieldsAudioFocusAndSyncsMediaSessionWhenPlaybackStarts() {
        val focusEvents = mutableListOf<CarAudioFocusState>()
        val focusManager = createJvmSafeAudioFocusManager(focusEvents)
        val fakePlatform = FakePlatformMediaSession()
        val mediaSession = KeelMediaSession(platformSession = fakePlatform).apply { start() }
        val activeModeFlow = MutableStateFlow(CarVideoSourceMode.SCREEN_MIRROR)
        val mediaStateFlow = MutableStateFlow(CarMediaState(status = CarMediaPlaybackStatus.IDLE))
        val deps =
            NoOpCarBridgeDependencies.create().copy(
                sourceSwitcher = createMutableSwitcher(activeModeFlow),
                mediaController = createStubMediaController(mediaStateFlow)
            )
        val session = createJvmSafeCarSession(focusManager = focusManager, dependencies = deps)
        setField(session, "mediaSession", mediaSession)

        // SCREEN_MIRROR starts with CarAudioFocusManager focus held.
        invokeSyncAudioFocusForState(session, VideoSourceState.Active)
        assertTrue(readBooleanField(session, "hasRequestedAudioFocus"))
        fakePlatform.playbackStates.clear()

        val testScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
        try {
            session.observeMediaController(scope = testScope, notifyUi = false, defaultTitle = "Keel Auto")

            // Starting ExoPlayer playback even before activeMode switches yields CarAudioFocusManager focus.
            mediaStateFlow.value =
                CarMediaState(
                    status = CarMediaPlaybackStatus.BUFFERING,
                    currentItem = CarMediaEntry(id = "ch1", title = "RTP 1", subtitle = "HD")
                )
            assertTrue(isMediaPlayerManagingAudioFocus(deps))
            assertFalse(readBooleanField(session, "hasRequestedAudioFocus"))
            assertEquals(listOf(CarAudioFocusState.NONE), focusEvents)
            assertEquals(PlaybackState.STATE_PLAYING, fakePlatform.playbackStates.last())
            assertEquals("RTP 1", fakePlatform.metadataTitles.last())

            mediaStateFlow.value = mediaStateFlow.value.copy(status = CarMediaPlaybackStatus.PLAYING)
            syncMediaSessionForVideoState(deps, mediaSession, VideoSourceState.Active)
            assertEquals(PlaybackState.STATE_PLAYING, fakePlatform.playbackStates.last())
            assertFalse(fakePlatform.playbackStates.contains(PlaybackState.STATE_NONE))
        } finally {
            testScope.cancel()
        }
    }

    private fun createMutableSwitcher(activeModeFlow: MutableStateFlow<CarVideoSourceMode>): CarVideoSourceSwitcher =
        object : CarVideoSourceSwitcher {
            override val activeMode = activeModeFlow

            override fun selectMode(mode: CarVideoSourceMode) {
                activeModeFlow.value = mode
            }

            override fun cycleMode(): CarVideoSourceMode = activeModeFlow.value
        }

    private fun createStubMediaController(stateFlow: MutableStateFlow<CarMediaState>): CarMediaController =
        object : CarMediaController {
            override val state: StateFlow<CarMediaState> = stateFlow.asStateFlow()

            override fun togglePlayPause() = Unit

            override fun next() = Unit

            override fun previous() = Unit

            override fun seekBy(deltaMs: Long) = Unit

            override fun selectItem(itemId: String): Boolean = false

            override fun stop() = Unit
        }

    private class FakePlatformMediaSession : PlatformMediaSession {
        val playbackStates = mutableListOf<Int>()
        val metadataTitles = mutableListOf<String>()

        override fun setCallback(actions: MediaSessionActions) = Unit

        override fun setActive(active: Boolean) = Unit

        override fun setMetadata(title: String, subtitle: String, durationMs: Long) {
            metadataTitles += title
        }

        override fun setPlaybackState(state: Int, playbackSpeed: Float, supportedActions: Long) {
            playbackStates += state
        }

        override fun release() = Unit
    }

    private fun invokeSyncAudioFocusForState(session: KeelCarSession, state: VideoSourceState) {
        val method =
            KeelCarSession::class.java.getDeclaredMethod("syncAudioFocusForState", VideoSourceState::class.java)
        method.isAccessible = true
        method.invoke(session, state)
    }

    private fun createJvmSafeAudioFocusManager(events: MutableList<CarAudioFocusState>): CarAudioFocusManager {
        val manager = allocateWithoutConstructor(CarAudioFocusManager::class.java)
        setField(manager, "audioManager", null)
        setField(manager, "_focusState", MutableStateFlow(CarAudioFocusState.NONE))
        setField(manager, "onFocusChanged", { state: CarAudioFocusState -> events += state })
        return manager
    }

    private fun createJvmSafeCarSession(
        focusManager: CarAudioFocusManager,
        dependencies: CarBridgeDependencies = NoOpCarBridgeDependencies.create()
    ): KeelCarSession {
        val session = allocateWithoutConstructor(KeelCarSession::class.java)
        setField(session, "dependencies", dependencies)
        setField(session, "audioFocusManager", focusManager)
        setField(session, "mediaSession", null)
        setField(session, "observerJobs", mutableListOf<kotlinx.coroutines.Job>())
        setField(session, "lastRoutedState", null)
        setField(session, "isLifecycleObserverRegistered", false)
        setField(session, "hasRequestedAudioFocus", false)
        return session
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafeInstance = unsafeField.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateMethod.invoke(unsafeInstance, clazz) as T
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val field = target::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }

    private fun readBooleanField(target: Any, name: String): Boolean {
        val field = target::class.java.getDeclaredField(name)
        field.isAccessible = true
        return field.getBoolean(target)
    }

    private fun readNullableField(target: Any, name: String): Any? {
        val field = target::class.java.getDeclaredField(name)
        field.isAccessible = true
        return field.get(target)
    }

    private fun resolveCarBridgeMainFile(fileName: String): File {
        val relative = "com/keel/auto/core/carbridge/$fileName"
        val resolved =
            listOf(
                File("src/main/kotlin/$relative"),
                File("core/car-bridge/src/main/kotlin/$relative")
            ).firstOrNull { it.isFile }
        return checkNotNull(resolved) { "Expected :core:car-bridge source file $fileName" }
    }
}
