package com.keel.auto.core.input

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** System-wide navigation actions forwarded from car ActionStrip controls. */
enum class GlobalInputAction {
    BACK,
    HOME,
    RECENTS,
    NOTIFICATIONS
}

/** Bridge implemented by MirrorAccessibilityService to execute gestures, text injection, and global actions. */
interface InputBridge {
    fun currentDisplaySize(): Pair<Int, Int>?

    fun dispatchTap(phoneX: Float, phoneY: Float)

    fun dispatchLongPress(
        phoneX: Float,
        phoneY: Float,
        durationMs: Long = InputGesture.DEFAULT_LONG_PRESS_DURATION_MS
    ) = Unit

    fun dispatchSwipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long)

    fun dispatchPinchZoom(
        centerX: Float,
        centerY: Float,
        zoomIn: Boolean,
        durationMs: Long = InputGesture.DEFAULT_PINCH_DURATION_MS
    ) = Unit

    fun injectText(text: String): Boolean = false

    fun performGlobalAction(action: GlobalInputAction): Boolean
}

/**
 * In-process runtime hub decoupling :app CarInputSink / touch dispatchers from the active
 * MirrorAccessibilityService lifecycle.
 */
@Suppress("TooManyFunctions")
object InputRuntime {
    private val _isEnabled = MutableStateFlow(false)
    val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()

    private val _foregroundPackage = MutableStateFlow<String?>(null)
    val foregroundPackage: StateFlow<String?> = _foregroundPackage.asStateFlow()

    private val _isProtectedContentActive = MutableStateFlow(false)
    val isProtectedContentActive: StateFlow<Boolean> = _isProtectedContentActive.asStateFlow()

    @Volatile
    private var activeBridge: InputBridge? = null

    fun registerBridge(bridge: InputBridge?) {
        activeBridge = bridge
        _isEnabled.value = bridge != null
        if (bridge == null) {
            _foregroundPackage.value = null
            _isProtectedContentActive.value = false
        }
    }

    /** Updates the currently observed foreground app package name (or null when cleared). */
    fun updateForegroundPackage(packageName: String?) {
        _foregroundPackage.value = packageName?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Updates whether a DRM / FLAG_SECURE protected app is currently in foreground. */
    fun updateProtectedContentActive(active: Boolean) {
        _isProtectedContentActive.value = active
    }

    fun currentDisplaySize(): Pair<Int, Int>? = activeBridge?.currentDisplaySize()

    fun dispatchTap(phoneX: Float, phoneY: Float): Boolean {
        val bridge = activeBridge ?: return false
        bridge.dispatchTap(phoneX, phoneY)
        return true
    }

    fun dispatchLongPress(
        phoneX: Float,
        phoneY: Float,
        durationMs: Long = InputGesture.DEFAULT_LONG_PRESS_DURATION_MS
    ): Boolean {
        val bridge = activeBridge ?: return false
        bridge.dispatchLongPress(phoneX, phoneY, durationMs)
        return true
    }

    fun dispatchSwipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long): Boolean {
        val bridge = activeBridge ?: return false
        bridge.dispatchSwipe(startX, startY, endX, endY, durationMs)
        return true
    }

    fun dispatchPinchZoom(
        centerX: Float,
        centerY: Float,
        zoomIn: Boolean,
        durationMs: Long = InputGesture.DEFAULT_PINCH_DURATION_MS
    ): Boolean {
        val bridge = activeBridge ?: return false
        bridge.dispatchPinchZoom(centerX, centerY, zoomIn, durationMs)
        return true
    }

    fun injectTextIntoFocusedField(text: String): Boolean {
        val bridge = activeBridge ?: return false
        return bridge.injectText(text)
    }

    fun performGlobalAction(action: GlobalInputAction): Boolean {
        val bridge = activeBridge ?: return false
        return bridge.performGlobalAction(action)
    }

    fun resetForTest() {
        activeBridge = null
        _isEnabled.value = false
        _foregroundPackage.value = null
        _isProtectedContentActive.value = false
    }
}
