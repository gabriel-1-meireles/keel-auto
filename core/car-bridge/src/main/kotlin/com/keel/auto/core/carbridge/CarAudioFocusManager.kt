package com.keel.auto.core.carbridge

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Audio focus states observed by the car media session and mirroring bridge. */
enum class CarAudioFocusState {
    NONE,
    GAINED,
    DUCKED,
    LOSS_TRANSIENT,
    LOST
}

/**
 * Manages Android Auto audio focus using [AudioManager] and [AudioFocusRequest]
 * with [AudioAttributes.USAGE_MEDIA] and [AudioManager.AUDIOFOCUS_GAIN].
 */
class CarAudioFocusManager(context: Context, private val onFocusChanged: (CarAudioFocusState) -> Unit = {}) {
    private val audioManager: AudioManager? =
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val _focusState = MutableStateFlow(CarAudioFocusState.NONE)
    val focusState: StateFlow<CarAudioFocusState> = _focusState.asStateFlow()

    private val audioAttributes: AudioAttributes =
        AudioAttributes
            .Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
            .build()

    private val focusChangeListener =
        AudioManager.OnAudioFocusChangeListener { focusChange ->
            onAudioFocusChange(focusChange)
        }

    private val focusRequest: AudioFocusRequest =
        AudioFocusRequest
            .Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(audioAttributes)
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener(focusChangeListener)
            .build()

    /** Requests media audio focus for the active car session. */
    fun requestFocus(): Boolean {
        val manager = audioManager ?: return false
        val granted = manager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) {
            updateFocusState(CarAudioFocusState.GAINED)
        }
        return granted
    }

    /** Abandons previously requested audio focus and resets state to [CarAudioFocusState.NONE]. */
    fun abandonFocus() {
        audioManager?.abandonAudioFocusRequest(focusRequest)
        updateFocusState(CarAudioFocusState.NONE)
    }

    /** Handles platform audio focus callbacks explicitly for gain, ducking, transient, and permanent loss. */
    fun onAudioFocusChange(focusChange: Int) {
        val next =
            when (focusChange) {
                AudioManager.AUDIOFOCUS_GAIN -> CarAudioFocusState.GAINED
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> CarAudioFocusState.DUCKED
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> CarAudioFocusState.LOSS_TRANSIENT
                AudioManager.AUDIOFOCUS_LOSS -> CarAudioFocusState.LOST
                else -> return
            }
        updateFocusState(next)
    }

    private fun updateFocusState(state: CarAudioFocusState) {
        _focusState.value = state
        onFocusChanged(state)
    }
}
