package com.keel.auto.carbridge

import android.content.Context
import com.keel.auto.core.carbridge.MirrorSessionController
import com.keel.auto.core.carbridge.VideoSourceState
import com.keel.auto.core.mirroring.GlMirrorRenderer
import com.keel.auto.core.mirroring.MirroringConsentLauncher
import com.keel.auto.core.mirroring.MirroringRuntime
import com.keel.auto.core.mirroring.MirroringSessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Phase 2 [MirrorSessionController] bridging [MirroringRuntime.sessionState], hybrid
 * MediaProjection consent launching, and [GlMirrorRenderer] surface teardown.
 */
@Suppress("LongParameterList")
class Phase2MirrorSessionController(
    context: Context,
    private val renderer: GlMirrorRenderer,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    private val forceLandscapeToggler: ((Boolean) -> Boolean)? = null,
    private val onMirrorStopped: () -> Unit = {},
    private val onOverlayPermissionRequired: () -> Unit = {}
) : MirrorSessionController {
    private val appContext: Context = context.applicationContext

    override val state: StateFlow<VideoSourceState> =
        MirroringRuntime.sessionState
            .map { it.toVideoSourceState() }
            .stateIn(
                scope = scope,
                started = SharingStarted.Eagerly,
                initialValue = MirroringRuntime.sessionState.value.toVideoSourceState()
            )

    private val _isForceLandscape = MutableStateFlow(false)
    override val isForceLandscape: StateFlow<Boolean> = _isForceLandscape.asStateFlow()

    override fun requestConsentFromPhone() {
        MirroringConsentLauncher.launchOrNotify(appContext)
    }

    override fun stopSession() {
        if (forceLandscapeToggler != null) {
            _isForceLandscape.value = false
        }
        onMirrorStopped()
        MirroringRuntime.requestStop()
        renderer.detachSurface()
    }

    override fun toggleForceLandscape(): Boolean {
        val desired = !_isForceLandscape.value
        val active =
            when {
                forceLandscapeToggler == null -> desired
                desired -> {
                    val enabled = forceLandscapeToggler.invoke(true)
                    if (!enabled) {
                        onOverlayPermissionRequired()
                    }
                    enabled
                }
                else -> {
                    forceLandscapeToggler.invoke(false)
                    false
                }
            }
        _isForceLandscape.value = active
        return active
    }

    private fun MirroringSessionState.toVideoSourceState(): VideoSourceState = when (this) {
        is MirroringSessionState.Active -> VideoSourceState.Active
        MirroringSessionState.WaitingConsent,
        MirroringSessionState.Starting,
        is MirroringSessionState.Error -> VideoSourceState.WaitingPermission
    }
}
