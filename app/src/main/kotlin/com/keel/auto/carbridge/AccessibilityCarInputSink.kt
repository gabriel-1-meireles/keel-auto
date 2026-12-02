package com.keel.auto.carbridge

import android.util.Log
import com.keel.auto.core.carbridge.CarInputSink
import com.keel.auto.core.input.GlobalInputAction
import com.keel.auto.core.input.InputGesture
import com.keel.auto.core.input.InputRuntime

/**
 * Phase 3 [CarInputSink] forwarding car navigation actions (Back, Home, Recents, Notifications)
 * and pinch zoom gestures to [InputRuntime] when `MirrorAccessibilityService` is active.
 */
class AccessibilityCarInputSink(
    private val globalActionExecutor: (GlobalInputAction) -> Boolean = InputRuntime::performGlobalAction,
    private val onServiceDisabled: (GlobalInputAction) -> Unit = { action ->
        runCatching { Log.i(TAG, "Ignoring $action: accessibility service disabled") }
    },
    private val onLaunchCarLauncher: () -> Boolean = { false },
    private val displaySizeProvider: () -> Pair<Int, Int>? = { InputRuntime.currentDisplaySize() },
    private val pinchZoomDispatcher: (Float, Float, Boolean, Long) -> Boolean = { cx, cy, zoomIn, durationMs ->
        InputRuntime.dispatchPinchZoom(cx, cy, zoomIn, durationMs)
    }
) : CarInputSink {
    override fun performBack() {
        dispatch(GlobalInputAction.BACK)
    }

    override fun performHome() {
        if (!onLaunchCarLauncher()) {
            dispatch(GlobalInputAction.HOME)
        }
    }

    override fun performRecents() {
        dispatch(GlobalInputAction.RECENTS)
    }

    override fun performNotifications(): Boolean = dispatch(GlobalInputAction.NOTIFICATIONS)

    override fun dispatchPinchZoom(zoomIn: Boolean): Boolean {
        val size = displaySizeProvider()
        return if (size != null && size.first > 0 && size.second > 0) {
            pinchZoomDispatcher(
                size.first / 2f,
                size.second / 2f,
                zoomIn,
                InputGesture.DEFAULT_PINCH_DURATION_MS
            )
        } else {
            false
        }
    }

    private fun dispatch(action: GlobalInputAction): Boolean {
        val handled = globalActionExecutor(action)
        if (!handled) {
            onServiceDisabled(action)
        }
        return handled
    }

    private companion object {
        private const val TAG = "AccessibilityCarInputSink"
    }
}
