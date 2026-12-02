package com.keel.auto.core.carbridge

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState

/** Callback hooks invoked by Android Auto steering-wheel and head-unit media buttons. */
data class MediaSessionActions(
    val onPlay: () -> Unit = {},
    val onPause: () -> Unit = {},
    val onNext: () -> Unit = {},
    val onPrevious: () -> Unit = {},
    val onStop: () -> Unit = {},
    val onSeekTo: (Long) -> Unit = {}
)

internal interface PlatformMediaSession {
    fun setCallback(actions: MediaSessionActions)

    fun setActive(active: Boolean)

    fun setMetadata(title: String, subtitle: String, durationMs: Long)

    fun setPlaybackState(state: Int, playbackSpeed: Float, supportedActions: Long)

    fun release()
}

private class AndroidPlatformMediaSession(context: Context, tag: String) : PlatformMediaSession {
    private val mediaSession: MediaSession = MediaSession(context, tag)

    override fun setCallback(actions: MediaSessionActions) {
        mediaSession.setCallback(
            object : MediaSession.Callback() {
                override fun onPlay() = actions.onPlay()

                override fun onPause() = actions.onPause()

                override fun onSkipToNext() = actions.onNext()

                override fun onSkipToPrevious() = actions.onPrevious()

                override fun onStop() = actions.onStop()

                override fun onSeekTo(pos: Long) = actions.onSeekTo(pos)
            }
        )
    }

    override fun setActive(active: Boolean) {
        mediaSession.isActive = active
    }

    override fun setMetadata(title: String, subtitle: String, durationMs: Long) {
        val builder =
            MediaMetadata
                .Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
        if (subtitle.isNotBlank()) {
            builder.putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle)
            builder.putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, subtitle)
        }
        if (durationMs > 0L) {
            builder.putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
        }
        mediaSession.setMetadata(builder.build())
    }

    override fun setPlaybackState(state: Int, playbackSpeed: Float, supportedActions: Long) {
        val playbackState =
            PlaybackState
                .Builder()
                .setActions(supportedActions)
                .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, playbackSpeed)
                .build()
        mediaSession.setPlaybackState(playbackState)
    }

    override fun release() {
        mediaSession.release()
    }
}

/**
 * Wraps platform [MediaSession] (API 29+) to expose mirroring playback state
 * to the Android Auto host and synchronize with audio focus transitions.
 */
class KeelMediaSession internal constructor(
    private val platformSession: PlatformMediaSession,
    private val actions: MediaSessionActions = MediaSessionActions()
) {
    constructor(
        context: Context,
        tag: String = SESSION_TAG,
        actions: MediaSessionActions = MediaSessionActions()
    ) : this(
        platformSession = AndroidPlatformMediaSession(context, tag),
        actions = actions
    )

    private var isReleased: Boolean = false
    private var lastFocusState: CarAudioFocusState = CarAudioFocusState.NONE
    private var lastVideoState: VideoSourceState = VideoSourceState.Idle

    /** Activates the platform [MediaSession] with initial metadata and playback state. */
    fun start() {
        if (isReleased) return
        platformSession.setCallback(actions)
        updateMetadata(DEFAULT_TITLE)
        platformSession.setActive(true)
        syncPlaybackState()
    }

    /** Updates the platform [MediaMetadata] exposed to the Android Auto head unit. */
    fun updateMetadata(title: String, subtitle: String = "", durationMs: Long = -1L) {
        if (isReleased) return
        val resolvedTitle = title.ifBlank { DEFAULT_TITLE }
        platformSession.setMetadata(resolvedTitle, subtitle, durationMs)
    }

    /** Updates playback state when audio focus changes. */
    fun onAudioFocusChanged(focusState: CarAudioFocusState) {
        lastFocusState = focusState
        syncPlaybackState()
    }

    /** Updates playback state when the mirroring session state changes. */
    fun onVideoStateChanged(videoState: VideoSourceState) {
        lastVideoState = videoState
        syncPlaybackState()
    }

    /** Explicitly sets the underlying [PlaybackState] on the platform [MediaSession]. */
    fun updatePlaybackState(state: Int, playbackSpeed: Float = defaultSpeedFor(state)) {
        if (isReleased) return
        platformSession.setPlaybackState(state, playbackSpeed, SUPPORTED_ACTIONS)
    }

    /** Deactivates and releases the underlying [MediaSession]. */
    fun release() {
        if (isReleased) return
        isReleased = true
        platformSession.setActive(false)
        platformSession.release()
    }

    private fun syncPlaybackState() {
        val targetState =
            when {
                lastFocusState == CarAudioFocusState.LOST -> PlaybackState.STATE_STOPPED
                lastFocusState == CarAudioFocusState.LOSS_TRANSIENT -> PlaybackState.STATE_PAUSED
                lastVideoState == VideoSourceState.Active &&
                    (
                        lastFocusState == CarAudioFocusState.GAINED ||
                            lastFocusState == CarAudioFocusState.DUCKED
                        ) -> PlaybackState.STATE_PLAYING
                lastVideoState == VideoSourceState.Paused ||
                    lastVideoState == VideoSourceState.WaitingPermission -> PlaybackState.STATE_PAUSED
                else -> PlaybackState.STATE_NONE
            }
        updatePlaybackState(targetState)
    }

    private fun defaultSpeedFor(state: Int): Float = if (state == PlaybackState.STATE_PLAYING) 1.0f else 0.0f

    companion object {
        private const val SESSION_TAG = "KeelAutoMediaSession"
        private const val DEFAULT_TITLE = "Keel Auto"
        private const val SUPPORTED_ACTIONS =
            PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_SKIP_TO_NEXT or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                PlaybackState.ACTION_SEEK_TO
    }
}
