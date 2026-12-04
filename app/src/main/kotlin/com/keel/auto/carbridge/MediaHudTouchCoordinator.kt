package com.keel.auto.carbridge

import com.keel.auto.core.mirroring.GlMirrorRenderer
import com.keel.auto.core.mirroring.MediaControlsOverlayState
import com.keel.auto.core.mirroring.MediaHudHitResult
import com.keel.auto.feature.mediaplayer.MediaPlayerController
import com.keel.auto.feature.mediaplayer.MediaPlayerStatus
import com.keel.auto.feature.mediaplayer.MediaPlayerUiState
import kotlin.math.roundToLong

/**
 * Coordinates interactive Media Player HUD taps and horizontal scrub gestures on [GlMirrorRenderer],
 * keeping [CompositeCarVideoSource] focused on multi-source routing.
 */
internal object MediaHudTouchCoordinator {
    private const val HUD_SEEK_STEP_MS = 10_000L
    private const val SEEK_MS_PER_CAR_PX = 100f

    fun handleClick(renderer: GlMirrorRenderer, mediaController: MediaPlayerController, x: Float, y: Float) {
        if (!renderer.isMediaControlsVisible()) {
            renderer.showMediaControls(buildOverlayState(mediaController.uiState.value))
            return
        }
        val hit = renderer.hitTestMediaControls(x, y)
        if (hit == null) {
            renderer.hideMediaControls()
            return
        }
        when (hit) {
            MediaHudHitResult.PlayPause -> {
                mediaController.togglePlayPause()
                renderer.showMediaControls(buildOverlayState(mediaController.uiState.value))
            }
            MediaHudHitResult.Rewind -> applySeekBy(renderer, mediaController, -HUD_SEEK_STEP_MS)
            MediaHudHitResult.Forward -> applySeekBy(renderer, mediaController, HUD_SEEK_STEP_MS)
            is MediaHudHitResult.SeekToFraction -> applySeekFraction(renderer, mediaController, hit.fraction01)
            MediaHudHitResult.Subtitles -> handleSubtitlesTap(renderer, mediaController)
            MediaHudHitResult.Speed -> {
                val nextSpeed = mediaController.cyclePlaybackSpeed()
                val updated = mediaController.uiState.value.copy(playbackSpeed = nextSpeed)
                renderer.showMediaControls(buildOverlayState(updated))
            }
            MediaHudHitResult.PanelBackground -> {
                renderer.showMediaControls(buildOverlayState(mediaController.uiState.value))
            }
        }
    }

    fun handleScroll(renderer: GlMirrorRenderer, mediaController: MediaPlayerController, dx: Float) {
        if (!dx.isFinite() || dx == 0f) return
        val deltaMs = (dx * SEEK_MS_PER_CAR_PX).roundToLong()
        if (deltaMs != 0L) {
            applySeekBy(renderer, mediaController, deltaMs)
        }
    }

    fun buildOverlayState(state: MediaPlayerUiState, positionOverrideMs: Long? = null): MediaControlsOverlayState {
        val isPlaying = state.status == MediaPlayerStatus.PLAYING || state.status == MediaPlayerStatus.BUFFERING
        val subtitlesEnabled = state.subtitleTracks.any { it.selected }
        return MediaControlsOverlayState(
            visible = true,
            title = state.currentItem?.title.orEmpty(),
            isPlaying = isPlaying,
            positionMs = (positionOverrideMs ?: state.positionMs).coerceAtLeast(0L),
            durationMs = state.durationMs.coerceAtLeast(0L),
            playbackSpeed = state.playbackSpeed,
            hasSubtitles = state.subtitleTracks.isNotEmpty(),
            subtitlesEnabled = subtitlesEnabled
        )
    }

    private fun applySeekBy(renderer: GlMirrorRenderer, mediaController: MediaPlayerController, deltaMs: Long) {
        val before = mediaController.uiState.value
        mediaController.seekBy(deltaMs)
        val after = mediaController.uiState.value
        val duration = after.durationMs.takeIf { it > 0L } ?: before.durationMs
        val targetPos =
            (before.positionMs + deltaMs).coerceAtLeast(0L).let { pos ->
                if (duration > 0L) pos.coerceAtMost(duration) else pos
            }
        renderer.showMediaControls(buildOverlayState(after, positionOverrideMs = targetPos))
    }

    private fun applySeekFraction(
        renderer: GlMirrorRenderer,
        mediaController: MediaPlayerController,
        fraction01: Float
    ) {
        val state = mediaController.uiState.value
        val duration = state.durationMs
        if (duration <= 0L) {
            renderer.showMediaControls(buildOverlayState(state))
            return
        }
        val targetPos = (duration * fraction01.coerceIn(0f, 1f)).roundToLong()
        mediaController.seekTo(targetPos)
        renderer.showMediaControls(buildOverlayState(state, positionOverrideMs = targetPos))
    }

    private fun handleSubtitlesTap(renderer: GlMirrorRenderer, mediaController: MediaPlayerController) {
        val before = mediaController.uiState.value
        if (before.subtitleTracks.isEmpty()) {
            renderer.showOsd("Sem legendas disponíveis")
            renderer.showMediaControls(buildOverlayState(before))
            return
        }
        val nextTrack = mediaController.cycleSubtitleTrack()
        val label = nextTrack?.label?.takeIf { it.isNotBlank() }
        renderer.showOsd(if (label != null) "Legendas: $label" else "Legendas: Desativadas")
        renderer.showMediaControls(buildOverlayState(mediaController.uiState.value))
    }
}
