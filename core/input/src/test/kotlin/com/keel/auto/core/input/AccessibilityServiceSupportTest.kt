package com.keel.auto.core.input

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for [AccessibilityServiceSupport]: foreground package filtering,
 * [GlobalInputAction.NOTIFICATIONS] mapping, and symmetric bounded two-finger pinch strokes.
 */
class AccessibilityServiceSupportTest {
    @Test
    fun filterForegroundPackageAcceptsWindowStateChangesForApps() {
        assertEquals(
            "com.google.android.apps.maps",
            AccessibilityServiceSupport.filterForegroundPackage(
                eventType = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                packageName = " com.google.android.apps.maps ",
                className = "com.google.android.maps.MapsActivity"
            )
        )
        assertEquals(
            "com.android.settings",
            AccessibilityServiceSupport.filterForegroundPackage(
                eventType = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                packageName = "com.android.settings",
                className = "com.android.settings.Settings"
            )
        )
        assertNull(
            AccessibilityServiceSupport.filterForegroundPackage(
                eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                packageName = "com.spotify.music",
                className = "android.widget.FrameLayout"
            )
        )
        assertNull(
            AccessibilityServiceSupport.filterForegroundPackage(
                eventType = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                packageName = "   ",
                className = "MainActivity"
            )
        )
    }

    @Test
    fun filterForegroundPackageIgnoresSystemImeToastAndPopupWindows() {
        assertNull(
            AccessibilityServiceSupport.filterForegroundPackage(
                eventType = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                packageName = "com.android.systemui",
                className = "com.android.systemui.shade.NotificationShadeWindowView"
            )
        )
        assertNull(
            AccessibilityServiceSupport.filterForegroundPackage(
                eventType = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                packageName = "android",
                className = "com.android.internal.app.ResolverActivity"
            )
        )
        assertNull(
            AccessibilityServiceSupport.filterForegroundPackage(
                eventType = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                packageName = "com.google.android.inputmethod.latin",
                className = "android.inputmethodservice.SoftInputWindow"
            )
        )
        assertNull(
            AccessibilityServiceSupport.filterForegroundPackage(
                eventType = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                packageName = "com.example.app",
                className = "android.widget.Toast\$TN"
            )
        )
        assertNull(
            AccessibilityServiceSupport.filterForegroundPackage(
                eventType = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                packageName = "com.example.app",
                className = "android.widget.PopupWindow\$PopupDecorView"
            )
        )
    }

    @Test
    fun mapGlobalActionMapsAllSupportedActionsIncludingNotifications() {
        assertEquals(
            AccessibilityService.GLOBAL_ACTION_BACK,
            AccessibilityServiceSupport.mapGlobalAction(GlobalInputAction.BACK)
        )
        assertEquals(
            AccessibilityService.GLOBAL_ACTION_HOME,
            AccessibilityServiceSupport.mapGlobalAction(GlobalInputAction.HOME)
        )
        assertEquals(
            AccessibilityService.GLOBAL_ACTION_RECENTS,
            AccessibilityServiceSupport.mapGlobalAction(GlobalInputAction.RECENTS)
        )
        assertEquals(
            AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS,
            AccessibilityServiceSupport.mapGlobalAction(GlobalInputAction.NOTIFICATIONS)
        )
    }

    @Test
    fun buildPinchStrokesProducesSymmetricOutwardAndInwardPathsClampedToDisplay() {
        val display = 1080 to 2400
        val zoomIn = AccessibilityServiceSupport.buildPinchStrokes(
            InputGesture.Pinch(centerX = 540f, centerY = 1200f, zoomIn = true),
            display
        )
        assertNotNull(zoomIn)
        val (in1, in2) = zoomIn!!
        val inStartSpan = hypot(in2.startX - in1.startX, in2.startY - in1.startY)
        val inEndSpan = hypot(in2.endX - in1.endX, in2.endY - in1.endY)
        assertTrue(inEndSpan > inStartSpan)
        assertEquals(540f, (in1.startX + in2.startX) / 2f, EPSILON)
        assertEquals(1200f, (in1.startY + in2.startY) / 2f, EPSILON)
        assertEquals(540f, (in1.endX + in2.endX) / 2f, EPSILON)
        assertEquals(1200f, (in1.endY + in2.endY) / 2f, EPSILON)

        val zoomOut = AccessibilityServiceSupport.buildPinchStrokes(
            InputGesture.Pinch(centerX = 540f, centerY = 1200f, zoomIn = false),
            display
        )
        assertNotNull(zoomOut)
        val (out1, out2) = zoomOut!!
        val outStartSpan = hypot(out2.startX - out1.startX, out2.startY - out1.startY)
        val outEndSpan = hypot(out2.endX - out1.endX, out2.endY - out1.endY)
        assertTrue(outEndSpan < outStartSpan)

        // Corner clamping preserves bounds [0, 1079] x [0, 2399]
        val cornerPinch = AccessibilityServiceSupport.buildPinchStrokes(
            InputGesture.Pinch(centerX = 10f, centerY = 2395f, zoomIn = true),
            display
        )
        assertNotNull(cornerPinch)
        val (c1, c2) = cornerPinch!!
        listOf(c1.startX, c1.endX, c2.startX, c2.endX).forEach { x ->
            assertTrue("x=$x out of display bounds", x in 0f..1079f)
        }
        listOf(c1.startY, c1.endY, c2.startY, c2.endY).forEach { y ->
            assertTrue("y=$y out of display bounds", y in 0f..2399f)
        }

        // Small display shrinks offsets cleanly
        val tinyDisplay = AccessibilityServiceSupport.buildPinchStrokes(
            InputGesture.Pinch(centerX = 50f, centerY = 50f, zoomIn = true),
            100 to 100
        )
        assertNotNull(tinyDisplay)
        val (t1, t2) = tinyDisplay!!
        assertTrue(t1.endX in 0f..99f && t2.endX in 0f..99f)
        assertTrue(t2.endX - t1.endX > t2.startX - t1.startX)

        // Non-finite center rejected
        assertNull(
            AccessibilityServiceSupport.buildPinchStrokes(
                InputGesture.Pinch(centerX = Float.NaN, centerY = 100f, zoomIn = true),
                display
            )
        )
    }

    private companion object {
        const val EPSILON = 0.001f
    }
}
