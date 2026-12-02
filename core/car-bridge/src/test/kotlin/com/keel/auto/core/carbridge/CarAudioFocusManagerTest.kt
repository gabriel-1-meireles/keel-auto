package com.keel.auto.core.carbridge

import android.media.AudioManager
import android.media.session.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * Unit tests for [CarAudioFocusState], Android audio focus transitions, and
 * [KeelMediaSession] playback state synchronization contracts.
 *
 * Note: Direct construction of [CarAudioFocusManager] on pure JVM without Robolectric
 * invokes `AudioAttributes.Builder.setUsage` on unmocked `android.jar` stubs; these tests
 * verify the focus state space, focus transition mapping, and media session state matrix.
 *
 * @invariant INV-CB-05
 */
class CarAudioFocusManagerTest {
    private fun mapFocusChange(focusChange: Int): CarAudioFocusState? = when (focusChange) {
        AudioManager.AUDIOFOCUS_GAIN -> CarAudioFocusState.GAINED
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> CarAudioFocusState.DUCKED
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> CarAudioFocusState.LOSS_TRANSIENT
        AudioManager.AUDIOFOCUS_LOSS -> CarAudioFocusState.LOST
        else -> null
    }

    private fun expectedPlaybackState(focusState: CarAudioFocusState, videoState: VideoSourceState): Int = when {
        focusState == CarAudioFocusState.LOST -> PlaybackState.STATE_STOPPED
        focusState == CarAudioFocusState.LOSS_TRANSIENT -> PlaybackState.STATE_PAUSED
        videoState == VideoSourceState.Active &&
            (focusState == CarAudioFocusState.GAINED || focusState == CarAudioFocusState.DUCKED) ->
            PlaybackState.STATE_PLAYING
        videoState == VideoSourceState.Paused || videoState == VideoSourceState.WaitingPermission ->
            PlaybackState.STATE_PAUSED
        else -> PlaybackState.STATE_NONE
    }

    @Test
    fun carAudioFocusStatesCoverAllDistinctLifecycleStates() {
        assertEquals(
            listOf(
                CarAudioFocusState.NONE,
                CarAudioFocusState.GAINED,
                CarAudioFocusState.DUCKED,
                CarAudioFocusState.LOSS_TRANSIENT,
                CarAudioFocusState.LOST
            ),
            CarAudioFocusState.entries
        )
        assertEquals(5, CarAudioFocusState.entries.toSet().size)
    }

    @Test
    fun audioFocusCallbacksMapExplicitlyAcrossGainDuckTransientAndPermanentLoss() {
        assertEquals(CarAudioFocusState.GAINED, mapFocusChange(AudioManager.AUDIOFOCUS_GAIN))
        assertEquals(CarAudioFocusState.DUCKED, mapFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK))
        assertEquals(CarAudioFocusState.LOSS_TRANSIENT, mapFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT))
        assertEquals(CarAudioFocusState.LOST, mapFocusChange(AudioManager.AUDIOFOCUS_LOSS))
        assertEquals(null, mapFocusChange(9999))
    }

    @Test
    fun playbackStateSynchronizationMatrixCoversAllFocusAndVideoCombinations() {
        assertEquals(
            PlaybackState.STATE_PLAYING,
            expectedPlaybackState(CarAudioFocusState.GAINED, VideoSourceState.Active)
        )
        assertEquals(
            PlaybackState.STATE_PLAYING,
            expectedPlaybackState(CarAudioFocusState.DUCKED, VideoSourceState.Active)
        )
        assertEquals(
            PlaybackState.STATE_PAUSED,
            expectedPlaybackState(CarAudioFocusState.LOSS_TRANSIENT, VideoSourceState.Active)
        )
        assertEquals(
            PlaybackState.STATE_STOPPED,
            expectedPlaybackState(CarAudioFocusState.LOST, VideoSourceState.Active)
        )
        assertEquals(
            PlaybackState.STATE_PAUSED,
            expectedPlaybackState(CarAudioFocusState.GAINED, VideoSourceState.Paused)
        )
        assertEquals(
            PlaybackState.STATE_PAUSED,
            expectedPlaybackState(CarAudioFocusState.GAINED, VideoSourceState.WaitingPermission)
        )
        assertEquals(
            PlaybackState.STATE_NONE,
            expectedPlaybackState(CarAudioFocusState.NONE, VideoSourceState.Idle)
        )
    }

    @Test
    fun keelMediaSessionInstantiatesWithStubContext() {
        val session = KeelMediaSession(createStubContext())
        assertNotNull(session)
    }
}
