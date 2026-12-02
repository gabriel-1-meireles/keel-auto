package com.keel.auto.core.mirroring

import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Lifecycle state of the MediaProjection + VirtualDisplay mirroring pipeline. */
sealed interface MirroringSessionState {
    data object WaitingConsent : MirroringSessionState

    data object Starting : MirroringSessionState

    data class Active(val captureWidth: Int, val captureHeight: Int) : MirroringSessionState

    data class Error(val message: String) : MirroringSessionState
}

/** Contract implemented by GlMirrorRenderer to receive SurfaceTexture input from VirtualDisplay. */
interface MirrorInputSurfaceSink {
    fun prepareInputSurface(width: Int, height: Int): Surface?

    fun updateSourceSize(width: Int, height: Int)

    /** Updates video aspect dimensions without mutating SurfaceTexture default buffer size mid-decode. */
    fun updateSourceAspect(width: Int, height: Int) {
        updateSourceSize(width, height)
    }

    fun clearInputSurface()

    fun targetOutputDimensions(): Pair<Int, Int>? = null

    fun updateCaptureDimensions(width: Int, height: Int) {}
}

/** Hooks active VirtualDisplay capture output to pause/resume when another sink takes over. */
data class MirrorCaptureBinding(val onPause: () -> Unit, val onResume: () -> Unit)

/**
 * In-process runtime hub coordinating MediaProjection consent, MirroringForegroundService,
 * privacy curtain, thermal throttling, lock state, and the active MirrorInputSurfaceSink.
 */
@Suppress("TooManyFunctions")
object MirroringRuntime {
    private val stateLock = Any()

    private val _sessionState = MutableStateFlow<MirroringSessionState>(MirroringSessionState.WaitingConsent)
    val sessionState: StateFlow<MirroringSessionState> = _sessionState.asStateFlow()

    private val _capturePaused = MutableStateFlow(false)
    val capturePaused: StateFlow<Boolean> = _capturePaused.asStateFlow()

    private val _preferredCaptureMode = MutableStateFlow(MirrorCaptureMode.FULL_SCREEN)
    val preferredCaptureMode: StateFlow<MirrorCaptureMode> = _preferredCaptureMode.asStateFlow()

    private val _privacyCurtainActive = MutableStateFlow(false)
    val privacyCurtainActive: StateFlow<Boolean> = _privacyCurtainActive.asStateFlow()

    private val _capturedContentVisible = MutableStateFlow(true)
    val capturedContentVisible: StateFlow<Boolean> = _capturedContentVisible.asStateFlow()

    private val _thermalThrottled = MutableStateFlow(false)
    val thermalThrottled: StateFlow<Boolean> = _thermalThrottled.asStateFlow()

    private val _deviceLocked = MutableStateFlow(false)
    val deviceLocked: StateFlow<Boolean> = _deviceLocked.asStateFlow()

    @Volatile
    private var inputSurfaceSink: MirrorInputSurfaceSink? = null

    @Volatile
    private var stopHandler: (() -> Unit)? = null

    @Volatile
    private var dimmerToggleHandler: (() -> Unit)? = null

    @Volatile
    var captureBinding: MirrorCaptureBinding? = null

    fun registerInputSink(sink: MirrorInputSurfaceSink?) {
        inputSurfaceSink = sink
    }

    fun getInputSink(): MirrorInputSurfaceSink? = inputSurfaceSink

    fun registerStopHandler(handler: (() -> Unit)?) {
        stopHandler = handler
    }

    fun registerDimmerToggleHandler(handler: (() -> Unit)?) {
        dimmerToggleHandler = handler
    }

    /** Updates Android 14+ capture mode preference (`FULL_SCREEN` vs `SINGLE_APP`). */
    fun setPreferredCaptureMode(mode: MirrorCaptureMode) {
        _preferredCaptureMode.value = mode
    }

    /** Toggles the GL privacy curtain without tearing down the single-use MediaProjection token. */
    fun togglePrivacyCurtain(): Boolean {
        val next = !_privacyCurtainActive.value
        _privacyCurtainActive.value = next
        return next
    }

    fun setPrivacyCurtainActive(active: Boolean) {
        _privacyCurtainActive.value = active
    }

    fun setCapturedContentVisible(visible: Boolean) {
        _capturedContentVisible.value = visible
    }

    fun setThermalThrottled(throttled: Boolean) {
        _thermalThrottled.value = throttled
    }

    fun setDeviceLocked(locked: Boolean) {
        _deviceLocked.value = locked
    }

    fun requestDimmerToggle() {
        dimmerToggleHandler?.invoke()
    }

    /** Pauses or resumes active MediaProjection VirtualDisplay surface binding without stopping projection. */
    fun setCapturePaused(paused: Boolean) {
        val binding = captureBinding ?: return
        if (paused) {
            _capturePaused.value = true
            binding.onPause()
        } else {
            _capturePaused.value = false
            binding.onResume()
        }
    }

    fun markStarting() {
        synchronized(stateLock) {
            _capturePaused.value = false
            _capturedContentVisible.value = true
            _sessionState.value = MirroringSessionState.Starting
        }
    }

    fun markActive(width: Int, height: Int) {
        synchronized(stateLock) {
            _capturePaused.value = false
            _sessionState.value = MirroringSessionState.Active(width, height)
        }
    }

    fun markWaitingConsent() {
        synchronized(stateLock) {
            _capturePaused.value = false
            _privacyCurtainActive.value = false
            _capturedContentVisible.value = true
            _thermalThrottled.value = false
            _deviceLocked.value = false
            _sessionState.value = MirroringSessionState.WaitingConsent
        }
    }

    fun markError(message: String) {
        synchronized(stateLock) {
            _capturePaused.value = false
            _sessionState.value = MirroringSessionState.Error(message)
        }
    }

    fun requestStop() {
        val handler = stopHandler
        if (handler != null) {
            handler()
        } else {
            markWaitingConsent()
        }
    }

    fun resetForTest() {
        synchronized(stateLock) {
            inputSurfaceSink = null
            stopHandler = null
            dimmerToggleHandler = null
            captureBinding = null
            _capturePaused.value = false
            _preferredCaptureMode.value = MirrorCaptureMode.FULL_SCREEN
            _privacyCurtainActive.value = false
            _capturedContentVisible.value = true
            _thermalThrottled.value = false
            _deviceLocked.value = false
            _sessionState.value = MirroringSessionState.WaitingConsent
        }
    }
}
