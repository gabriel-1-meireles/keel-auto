package com.keel.auto.carbridge

import android.util.Log
import com.keel.auto.core.carbridge.CarInputSink

/**
 * Phase 1 [CarInputSink] that logs car navigation actions until Phase 3 wires AccessibilityService.
 */
class LoggingCarInputSink : CarInputSink {
    override fun performBack() {
        Log.i(TAG, "performBack (Phase 1 stub)")
    }

    override fun performHome() {
        Log.i(TAG, "performHome (Phase 1 stub)")
    }

    override fun performRecents() {
        Log.i(TAG, "performRecents (Phase 1 stub)")
    }

    private companion object {
        private const val TAG = "LoggingCarInputSink"
    }
}
