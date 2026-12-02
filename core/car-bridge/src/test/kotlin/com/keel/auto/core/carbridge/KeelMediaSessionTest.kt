package com.keel.auto.core.carbridge

import android.media.session.PlaybackState
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [KeelMediaSession], [MediaSessionActions], steering-wheel action routing,
 * and `updateMetadata(...)` / `SUPPORTED_ACTIONS` contracts.
 *
 * @invariant INV-CB-05
 */
class KeelMediaSessionTest {
    @Test
    fun mediaSessionActionsInvokeAllSixSteeringWheelCallbacks() {
        val events = mutableListOf<String>()
        val actions =
            MediaSessionActions(
                onPlay = { events += "play" },
                onPause = { events += "pause" },
                onNext = { events += "next" },
                onPrevious = { events += "previous" },
                onStop = { events += "stop" },
                onSeekTo = { pos -> events += "seek:$pos" }
            )

        actions.onPlay()
        actions.onPause()
        actions.onNext()
        actions.onPrevious()
        actions.onStop()
        actions.onSeekTo(42_500L)

        assertEquals(
            listOf("play", "pause", "next", "previous", "stop", "seek:42500"),
            events
        )

        val defaults = MediaSessionActions()
        defaults.onPlay()
        defaults.onPause()
        defaults.onNext()
        defaults.onPrevious()
        defaults.onStop()
        defaults.onSeekTo(0L)
    }

    @Test
    fun keelCarSessionMediaActionsRoutePlayPauseNextPreviousStopAndSeekToController() {
        val item1 = CarMediaEntry(id = "m1", title = "Stream 1", subtitle = "News")
        val item2 = CarMediaEntry(id = "m2", title = "Stream 2", subtitle = "Music")
        val controller =
            RecordingCarMediaController(
                CarMediaState(
                    status = CarMediaPlaybackStatus.IDLE,
                    currentItem = null,
                    items = listOf(item1, item2),
                    positionMs = 10_000L
                )
            )
        val switcher = MutableSourceSwitcher(CarVideoSourceMode.MEDIA_PLAYER)
        val base = createRecordingDependencies(VideoSourceState.Active)
        val deps = base.dependencies.copy(sourceSwitcher = switcher, mediaController = controller)

        val actions = invokeBuildCarMediaSessionActions(deps)

        // When IDLE with no currentItem, onPlay selects the first catalog item.
        actions.onPlay()
        assertEquals(listOf("m1"), controller.selectedIds)
        assertEquals(0, controller.toggleCount)

        // When PAUSED with currentItem, onPlay toggles playback; while PLAYING, onPause toggles pause.
        controller.setState(
            controller.state.value.copy(
                status = CarMediaPlaybackStatus.PAUSED,
                currentItem = item1
            )
        )
        actions.onPlay()
        assertEquals(1, controller.toggleCount)

        controller.setState(
            controller.state.value.copy(
                status = CarMediaPlaybackStatus.PLAYING,
                currentItem = item1,
                positionMs = 15_000L
            )
        )
        actions.onPause()
        assertEquals(2, controller.toggleCount)

        actions.onNext()
        actions.onPrevious()
        actions.onSeekTo(25_000L)
        actions.onStop()

        assertEquals(1, controller.nextCount)
        assertEquals(1, controller.previousCount)
        assertEquals(listOf(10_000L), controller.seekDeltas)
        assertEquals(1, controller.stopCount)
    }

    @Test
    fun keelCarSessionMediaActionsIgnoreWhenBrowserModeIsActiveAndMediaIsIdle() {
        val controller = RecordingCarMediaController(CarMediaState(status = CarMediaPlaybackStatus.IDLE))
        val switcher = MutableSourceSwitcher(CarVideoSourceMode.WEB_BROWSER)
        val base = createRecordingDependencies(VideoSourceState.Active)
        val deps = base.dependencies.copy(sourceSwitcher = switcher, mediaController = controller)

        val actions = invokeBuildCarMediaSessionActions(deps)
        actions.onPlay()
        actions.onPause()
        actions.onNext()
        actions.onPrevious()
        actions.onStop()
        actions.onSeekTo(5_000L)

        assertTrue(controller.selectedIds.isEmpty())
        assertEquals(0, controller.toggleCount)
        assertEquals(0, controller.nextCount)
        assertEquals(0, controller.previousCount)
        assertEquals(0, controller.stopCount)
        assertTrue(controller.seekDeltas.isEmpty())
    }

    @Test
    fun keelMediaSessionBindsCallbackActionsAndMetadataContract() {
        val events = mutableListOf<String>()
        val actions =
            MediaSessionActions(
                onPlay = { events += "play" },
                onPause = { events += "pause" },
                onNext = { events += "next" },
                onPrevious = { events += "previous" },
                onStop = { events += "stop" },
                onSeekTo = { pos -> events += "seek:$pos" }
            )
        val session = KeelMediaSession(context = createStubContext(), actions = actions)
        assertNotNull(session)

        // Verify supported actions bitmask includes all steering-wheel transport actions.
        val supportedActionsField =
            KeelMediaSession::class.java.getDeclaredField("SUPPORTED_ACTIONS").apply { isAccessible = true }
        val supportedActions = supportedActionsField.getLong(null)
        val requiredFlags =
            listOf(
                PlaybackState.ACTION_PLAY,
                PlaybackState.ACTION_PAUSE,
                PlaybackState.ACTION_STOP,
                PlaybackState.ACTION_SKIP_TO_NEXT,
                PlaybackState.ACTION_SKIP_TO_PREVIOUS,
                PlaybackState.ACTION_SEEK_TO
            )
        requiredFlags.forEach { flag ->
            assertTrue("Expected SUPPORTED_ACTIONS to include flag $flag", (supportedActions and flag) != 0L)
        }

        // Verify source wires MediaSession.Callback and updateMetadata(...) cleanly.
        val source = resolveCarBridgeMainFile("KeelMediaSession.kt").readText()
        assertTrue(source.contains("override fun onPlay() = actions.onPlay()"))
        assertTrue(source.contains("override fun onPause() = actions.onPause()"))
        assertTrue(source.contains("override fun onSkipToNext() = actions.onNext()"))
        assertTrue(source.contains("override fun onSkipToPrevious() = actions.onPrevious()"))
        assertTrue(source.contains("override fun onStop() = actions.onStop()"))
        assertTrue(source.contains("override fun onSeekTo(pos: Long) = actions.onSeekTo(pos)"))
        val expectedMetadataSig =
            "fun updateMetadata(title: String, subtitle: String = \"\", durationMs: Long = -1L)"
        assertTrue(source.contains(expectedMetadataSig))
        assertTrue(source.contains("MediaMetadata.METADATA_KEY_TITLE"))
        assertTrue(source.contains("MediaMetadata.METADATA_KEY_ARTIST"))
        assertTrue(source.contains("MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE"))
        assertTrue(source.contains("MediaMetadata.METADATA_KEY_DURATION"))

        // Release guard prevents further metadata/playback mutations safely without touching Android stubs.
        val actionsField = KeelMediaSession::class.java.getDeclaredField("actions").apply { isAccessible = true }
        assertEquals(actions, actionsField.get(session))
        val isReleasedField = KeelMediaSession::class.java.getDeclaredField("isReleased").apply { isAccessible = true }
        isReleasedField.setBoolean(session, true)
        session.updateMetadata("Ignored Title", "Ignored Subtitle", 10_000L)
        session.updatePlaybackState(PlaybackState.STATE_PLAYING)
        session.start()
        session.release()
        assertTrue(events.isEmpty())
    }

    private fun invokeBuildCarMediaSessionActions(deps: CarBridgeDependencies): MediaSessionActions {
        val clazz = Class.forName("com.keel.auto.core.carbridge.KeelCarSessionKt")
        val method = clazz.getDeclaredMethod("buildCarMediaSessionActions", CarBridgeDependencies::class.java)
        method.isAccessible = true
        return method.invoke(null, deps) as MediaSessionActions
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

    private class MutableSourceSwitcher(initial: CarVideoSourceMode) : CarVideoSourceSwitcher {
        private val mutableMode = MutableStateFlow(initial)
        override val activeMode: StateFlow<CarVideoSourceMode> = mutableMode.asStateFlow()

        override fun selectMode(mode: CarVideoSourceMode) {
            mutableMode.value = mode
        }

        override fun cycleMode(): CarVideoSourceMode = mutableMode.value
    }

    private class RecordingCarMediaController(initialState: CarMediaState) : CarMediaController {
        private val mutableState = MutableStateFlow(initialState)
        override val state: StateFlow<CarMediaState> = mutableState.asStateFlow()

        var toggleCount = 0
        var nextCount = 0
        var previousCount = 0
        var stopCount = 0
        val seekDeltas = mutableListOf<Long>()
        val selectedIds = mutableListOf<String>()

        fun setState(next: CarMediaState) {
            mutableState.value = next
        }

        override fun togglePlayPause() {
            toggleCount += 1
        }

        override fun next() {
            nextCount += 1
        }

        override fun previous() {
            previousCount += 1
        }

        override fun seekBy(deltaMs: Long) {
            seekDeltas += deltaMs
        }

        override fun selectItem(itemId: String): Boolean {
            selectedIds += itemId
            return mutableState.value.items.any { it.id == itemId }
        }

        override fun stop() {
            stopCount += 1
        }
    }
}
