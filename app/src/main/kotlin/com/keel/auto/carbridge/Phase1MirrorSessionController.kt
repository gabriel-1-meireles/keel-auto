package com.keel.auto.carbridge

import com.keel.auto.core.carbridge.MirrorSessionController
import com.keel.auto.core.carbridge.VideoSourceState
import com.keel.auto.core.mirroring.GlTestPatternRenderer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet

/**
 * Phase 1 [MirrorSessionController] starting in [VideoSourceState.Active] so the DHU
 * renders the test pattern immediately without MediaProjection consent.
 */
class Phase1MirrorSessionController(private val renderer: GlTestPatternRenderer) : MirrorSessionController {
    private val _state = MutableStateFlow<VideoSourceState>(VideoSourceState.Active)
    override val state: StateFlow<VideoSourceState> = _state.asStateFlow()

    private val _isForceLandscape = MutableStateFlow(false)
    override val isForceLandscape: StateFlow<Boolean> = _isForceLandscape.asStateFlow()

    override fun requestConsentFromPhone() {
        _state.value = VideoSourceState.Active
    }

    override fun stopSession() {
        _state.value = VideoSourceState.WaitingPermission
        renderer.detachSurface()
    }

    override fun toggleForceLandscape(): Boolean = _isForceLandscape.updateAndGet { !it }
}
