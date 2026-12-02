package com.keel.auto.core.input

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Pure helper routines for [MirrorAccessibilityService] gesture construction, foreground window
 * filtering, and global action mapping.
 */
internal object AccessibilityServiceSupport {
    const val MIN_LONG_PRESS_DURATION_MS = 550L
    const val MAX_GESTURE_DURATION_MS = 60_000L
    const val DEFAULT_PINCH_INNER_OFFSET_PX = 48f
    const val DEFAULT_PINCH_OUTER_OFFSET_PX = 180f
    private const val DISPLAY_SPAN_FRACTION = 0.35f

    private val IGNORED_SYSTEM_PACKAGES = setOf("android", "com.android.systemui")
    private val IGNORED_WINDOW_CLASS_PREFIXES = listOf(
        "android.widget.Toast",
        "android.inputmethodservice.SoftInputWindow",
        "android.inputmethodservice.InputMethodService",
        "android.widget.PopupWindow"
    )
    private val KNOWN_PROTECTED_PACKAGES = setOf(
        "com.netflix.mediaclient",
        "com.amazon.avod.thirdpartyclient",
        "com.disney.disneyplus",
        "com.hbo.hbonow",
        "com.wbd.stream",
        "com.apple.atve.androidtv.appletv",
        "com.apple.android.appletv",
        "com.skyshowtime.skyshowtime.google",
        "com.peacocktv.peacockandroid",
        "com.hulu.plus",
        "com.cbs.app"
    )

    fun isKnownProtectedApp(packageName: String?): Boolean {
        val normalized = packageName?.trim()?.lowercase() ?: return false
        return normalized in KNOWN_PROTECTED_PACKAGES
    }

    fun extractProtectedState(packageName: String?): Boolean = isKnownProtectedApp(packageName)

    fun filterForegroundPackage(eventType: Int, packageName: CharSequence?, className: CharSequence?): String? {
        val pkg =
            if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                packageName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        val cls = className?.toString()?.trim().orEmpty()
        val isIgnored =
            pkg == null ||
                pkg in IGNORED_SYSTEM_PACKAGES ||
                IGNORED_WINDOW_CLASS_PREFIXES.any { cls.startsWith(it) }
        return if (isIgnored) null else pkg
    }

    fun mapGlobalAction(action: GlobalInputAction): Int = when (action) {
        GlobalInputAction.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
        GlobalInputAction.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
        GlobalInputAction.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS
        GlobalInputAction.NOTIFICATIONS -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
    }

    fun buildPinchStrokes(pinch: InputGesture.Pinch, displaySize: Pair<Int, Int>?): Pair<SwipeSegment, SwipeSegment>? {
        if (!pinch.centerX.isFinite() || !pinch.centerY.isFinite()) return null
        val validBounds = displaySize?.takeIf { it.first > 0 && it.second > 0 }
        val outerOffset =
            if (validBounds != null) {
                val maxDisplayOffset = minOf(validBounds.first, validBounds.second) * DISPLAY_SPAN_FRACTION
                minOf(DEFAULT_PINCH_OUTER_OFFSET_PX, maxDisplayOffset)
            } else {
                DEFAULT_PINCH_OUTER_OFFSET_PX
            }
        val innerOffset = minOf(DEFAULT_PINCH_INNER_OFFSET_PX, outerOffset * DISPLAY_SPAN_FRACTION)
        val startOffset = if (pinch.zoomIn) innerOffset else outerOffset
        val endOffset = if (pinch.zoomIn) outerOffset else innerOffset

        val maxBounds = validBounds?.let { (it.first - 1).toFloat() to (it.second - 1).toFloat() }
        val f1Start = clampCoord(pinch.centerX - startOffset, pinch.centerY - startOffset, maxBounds)
        val f1End = clampCoord(pinch.centerX - endOffset, pinch.centerY - endOffset, maxBounds)
        val f2Start = clampCoord(pinch.centerX + startOffset, pinch.centerY + startOffset, maxBounds)
        val f2End = clampCoord(pinch.centerX + endOffset, pinch.centerY + endOffset, maxBounds)

        return SwipeSegment(f1Start.x, f1Start.y, f1End.x, f1End.y) to
            SwipeSegment(f2Start.x, f2Start.y, f2End.x, f2End.y)
    }

    fun buildGestureDescription(gesture: InputGesture, displaySize: Pair<Int, Int>?): Pair<GestureDescription, Long>? =
        when (gesture) {
            is InputGesture.Pinch -> buildPinchGesture(gesture, displaySize)
            is InputGesture.Tap,
            is InputGesture.LongPress,
            is InputGesture.Swipe -> buildSingleStrokeGesture(gesture)
        }

    private fun buildSingleStrokeGesture(gesture: InputGesture): Pair<GestureDescription, Long>? {
        val path =
            when (gesture) {
                is InputGesture.Tap -> buildSafePath(gesture.x, gesture.y, gesture.x, gesture.y)
                is InputGesture.LongPress -> buildSafePath(gesture.x, gesture.y, gesture.x, gesture.y)
                is InputGesture.Swipe ->
                    buildSafePath(gesture.startX, gesture.startY, gesture.endX, gesture.endY)
                is InputGesture.Pinch -> null
            } ?: return null
        val durationMs =
            when (gesture) {
                is InputGesture.Tap -> gesture.durationMs.coerceIn(1L, MAX_GESTURE_DURATION_MS)
                is InputGesture.LongPress ->
                    gesture.durationMs.coerceIn(MIN_LONG_PRESS_DURATION_MS, MAX_GESTURE_DURATION_MS)
                is InputGesture.Swipe -> gesture.durationMs.coerceIn(1L, MAX_GESTURE_DURATION_MS)
                is InputGesture.Pinch -> gesture.durationMs.coerceIn(1L, MAX_GESTURE_DURATION_MS)
            }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        return GestureDescription.Builder().addStroke(stroke).build() to durationMs
    }

    private fun buildPinchGesture(
        pinch: InputGesture.Pinch,
        displaySize: Pair<Int, Int>?
    ): Pair<GestureDescription, Long>? {
        val strokes = buildPinchStrokes(pinch, displaySize)
        val path1 = strokes?.first?.let { buildSafePath(it.startX, it.startY, it.endX, it.endY) }
        val path2 = strokes?.second?.let { buildSafePath(it.startX, it.startY, it.endX, it.endY) }
        return if (path1 != null && path2 != null) {
            val durationMs = pinch.durationMs.coerceIn(1L, MAX_GESTURE_DURATION_MS)
            val stroke1 = GestureDescription.StrokeDescription(path1, 0L, durationMs)
            val stroke2 = GestureDescription.StrokeDescription(path2, 0L, durationMs)
            GestureDescription.Builder()
                .addStroke(stroke1)
                .addStroke(stroke2)
                .build() to durationMs
        } else {
            null
        }
    }

    private fun clampCoord(x: Float, y: Float, maxBounds: Pair<Float, Float>?): PhonePoint = if (maxBounds != null) {
        PhonePoint(x.coerceIn(0f, maxBounds.first), y.coerceIn(0f, maxBounds.second))
    } else {
        PhonePoint(x.coerceAtLeast(0f), y.coerceAtLeast(0f))
    }

    private fun buildSafePath(startX: Float, startY: Float, endX: Float, endY: Float): Path? {
        val allValid = floatArrayOf(startX, startY, endX, endY).all { it.isFinite() && it >= 0f }
        return if (allValid) {
            Path().apply {
                moveTo(startX, startY)
                lineTo(endX, endY)
            }
        } else {
            null
        }
    }
}

internal fun recycleAccessibilityNodeCompat(node: AccessibilityNodeInfo?) {
    if (node != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        @Suppress("DEPRECATION")
        node.recycle()
    }
}
