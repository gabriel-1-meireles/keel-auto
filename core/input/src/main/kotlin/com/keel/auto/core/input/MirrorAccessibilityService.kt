package com.keel.auto.core.input

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicBoolean

/**
 * AccessibilityService bridging Android Auto touch/scroll/navigation inputs to physical phone
 * gesture injection and global actions via [InputRuntime] and [InputActionQueue].
 */
class MirrorAccessibilityService :
    AccessibilityService(),
    InputBridge {
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var actionQueue: InputActionQueue? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        actionQueue?.clear()
        actionQueue = InputActionQueue(executor = ::executeGesture)
        InputRuntime.registerBridge(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val currentEvent = event ?: return
        val pkg = AccessibilityServiceSupport.filterForegroundPackage(
            eventType = currentEvent.eventType,
            packageName = currentEvent.packageName,
            className = currentEvent.className
        ) ?: return
        InputRuntime.updateForegroundPackage(pkg)
        InputRuntime.updateProtectedContentActive(AccessibilityServiceSupport.isKnownProtectedApp(pkg))
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        teardownBridge()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardownBridge()
        super.onDestroy()
    }

    override fun currentDisplaySize(): Pair<Int, Int>? {
        val windowBounds =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val windowManager = getSystemService(WindowManager::class.java)
                windowManager?.maximumWindowMetrics?.bounds?.takeIf { it.width() > 0 && it.height() > 0 }
                    ?: windowManager?.currentWindowMetrics?.bounds
            } else {
                null
            }
        if (windowBounds != null && windowBounds.width() > 0 && windowBounds.height() > 0) {
            return windowBounds.width() to windowBounds.height()
        }
        val defaultDisplay = getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        val metrics = DisplayMetrics()
        if (defaultDisplay != null) {
            @Suppress("DEPRECATION")
            defaultDisplay.getRealMetrics(metrics)
        }
        return if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
            metrics.widthPixels to metrics.heightPixels
        } else {
            null
        }
    }

    override fun dispatchTap(phoneX: Float, phoneY: Float) {
        actionQueue?.enqueue(
            InputGesture.Tap(
                x = phoneX,
                y = phoneY,
                durationMs = TAP_DURATION_MS
            )
        )
    }

    override fun dispatchLongPress(phoneX: Float, phoneY: Float, durationMs: Long) {
        val requestedDurationMs =
            if (durationMs > 0L) {
                durationMs
            } else {
                InputGesture.DEFAULT_LONG_PRESS_DURATION_MS
            }
        val clampedDurationMs = requestedDurationMs.coerceIn(
            AccessibilityServiceSupport.MIN_LONG_PRESS_DURATION_MS,
            AccessibilityServiceSupport.MAX_GESTURE_DURATION_MS
        )
        actionQueue?.enqueue(
            InputGesture.LongPress(
                x = phoneX,
                y = phoneY,
                durationMs = clampedDurationMs
            )
        )
    }

    override fun dispatchSwipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) {
        val safeDurationMs =
            if (durationMs > 0L) {
                durationMs.coerceAtMost(AccessibilityServiceSupport.MAX_GESTURE_DURATION_MS)
            } else {
                SWIPE_DURATION_MS
            }
        actionQueue?.enqueue(
            InputGesture.Swipe(
                startX = startX,
                startY = startY,
                endX = endX,
                endY = endY,
                durationMs = safeDurationMs
            )
        )
    }

    override fun dispatchPinchZoom(centerX: Float, centerY: Float, zoomIn: Boolean, durationMs: Long) {
        val safeDurationMs =
            if (durationMs > 0L) {
                durationMs.coerceIn(1L, AccessibilityServiceSupport.MAX_GESTURE_DURATION_MS)
            } else {
                InputGesture.DEFAULT_PINCH_DURATION_MS
            }
        actionQueue?.enqueue(
            InputGesture.Pinch(
                centerX = centerX,
                centerY = centerY,
                zoomIn = zoomIn,
                durationMs = safeDurationMs
            )
        )
    }

    override fun injectText(text: String): Boolean {
        if (text.isEmpty()) {
            return false
        }
        var root: AccessibilityNodeInfo? = null
        var node: AccessibilityNodeInfo? = null
        return try {
            node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: run {
                root = rootInActiveWindow
                root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            }
            if (node == null) {
                false
            } else {
                val arguments = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
            }
        } catch (e: IllegalStateException) {
            Log.w(TAG, "AccessibilityService failed to inject text", e)
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException injecting text into focused node", e)
            false
        } finally {
            recycleAccessibilityNodeCompat(node)
            if (root !== node) {
                recycleAccessibilityNodeCompat(root)
            }
        }
    }

    override fun performGlobalAction(action: GlobalInputAction): Boolean {
        val systemAction = AccessibilityServiceSupport.mapGlobalAction(action)
        return super.performGlobalAction(systemAction)
    }

    private fun executeGesture(gesture: InputGesture, onFinished: () -> Unit): Boolean {
        val (description, durationMs) =
            AccessibilityServiceSupport.buildGestureDescription(gesture, currentDisplaySize()) ?: return false
        val completed = AtomicBoolean(false)
        val timeoutRunnable =
            Runnable {
                if (completed.compareAndSet(false, true)) {
                    Log.w(TAG, "Gesture callback timed out; releasing action queue")
                    onFinished()
                }
            }
        val finishOnce = {
            if (completed.compareAndSet(false, true)) {
                mainHandler.removeCallbacks(timeoutRunnable)
                onFinished()
            }
        }
        val callback =
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    finishOnce()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    finishOnce()
                }
            }
        mainHandler.postDelayed(timeoutRunnable, durationMs + CALLBACK_TIMEOUT_MARGIN_MS)
        val dispatched =
            try {
                dispatchGesture(description, callback, mainHandler)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "AccessibilityService failed to dispatch gesture", e)
                false
            } catch (e: SecurityException) {
                Log.w(TAG, "SecurityException dispatching accessibility gesture", e)
                false
            }
        if (!dispatched) {
            mainHandler.removeCallbacks(timeoutRunnable)
        }
        return dispatched
    }

    private fun teardownBridge() {
        InputRuntime.updateForegroundPackage(null)
        InputRuntime.registerBridge(null)
        actionQueue?.clear()
        actionQueue = null
        mainHandler.removeCallbacksAndMessages(null)
    }

    private companion object {
        private const val TAG = "MirrorAccessibilitySvc"
        private const val TAP_DURATION_MS = InputGesture.FAST_TAP_DURATION_MS
        private const val SWIPE_DURATION_MS = InputGesture.FAST_SWIPE_DURATION_MS
        private const val CALLBACK_TIMEOUT_MARGIN_MS = 500L
    }
}
