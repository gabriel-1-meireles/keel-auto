package com.keel.auto.e2e

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject

/**
 * Debug-only full-screen color pattern and touch/scroll target activity used by E2E tests
 * to verify live OpenGL ES mirroring (`#00E676` green canvas + `#FF1744` red tap target)
 * and inverse touch/scroll forwarding from the Android Auto DHU via AccessibilityService.
 */
class E2eTouchTargetActivity : Activity() {
    private var tapCount = 0
    private var lastScrollY = 0
    private lateinit var counterView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val density = resources.displayMetrics.density
        val screenHeight = resources.displayMetrics.heightPixels

        val scrollView = ScrollView(this).apply {
            setBackgroundColor(COLOR_CANVAS_GREEN)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                val dy = scrollY - oldScrollY
                if (dy != 0 && scrollY != lastScrollY) {
                    lastScrollY = scrollY
                    logTouchEvent("scroll", dy = dy, scrollY = scrollY)
                }
            }
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(COLOR_CANVAS_GREEN)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Top spacer so the red tap target sits right at the vertical center of the initial viewport
        val targetSizePx = (TARGET_SIZE_DP * density).toInt()
        val topSpacerPx = ((screenHeight - targetSizePx) / 2).coerceAtLeast(0)
        content.addView(
            View(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    topSpacerPx
                )
            }
        )

        val tapTarget = FrameLayout(this).apply {
            setBackgroundColor(COLOR_TARGET_RED)
            layoutParams = LinearLayout.LayoutParams(targetSizePx, targetSizePx)
            isClickable = true
            setOnTouchListener { v, event ->
                if (event.action == MotionEvent.ACTION_UP) {
                    tapCount += 1
                    counterView.text = "TAPS: $tapCount"
                    logTouchEvent(
                        event = "tap",
                        count = tapCount,
                        x = event.rawX.toInt(),
                        y = event.rawY.toInt()
                    )
                    v.performClick()
                }
                true
            }
        }

        counterView = TextView(this).apply {
            text = "TAPS: 0"
            setTextColor(Color.WHITE)
            textSize = COUNTER_TEXT_SP
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        tapTarget.addView(counterView)
        content.addView(tapTarget)

        // Tall scrollable green area below the target so swipe gestures always produce scroll events
        content.addView(
            View(this).apply {
                setBackgroundColor(COLOR_CANVAS_GREEN)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    screenHeight * SCROLL_MULTIPLIER
                )
            }
        )

        scrollView.addView(content)
        setContentView(scrollView)
        Log.i(TAG, JSONObject().put("event", "activity_ready").toString())
    }

    private fun logTouchEvent(
        event: String,
        count: Int? = null,
        x: Int? = null,
        y: Int? = null,
        dy: Int? = null,
        scrollY: Int? = null
    ) {
        val json = JSONObject().put("event", event)
        if (count != null) json.put("count", count)
        if (x != null) json.put("x", x)
        if (y != null) json.put("y", y)
        if (dy != null) json.put("dy", dy)
        if (scrollY != null) json.put("scrollY", scrollY)
        Log.i(TAG, json.toString())
    }

    companion object {
        const val TAG = "KeelE2eTouch"
        private const val COLOR_CANVAS_GREEN = 0xFF00E676.toInt()
        private const val COLOR_TARGET_RED = 0xFFFF1744.toInt()
        private const val TARGET_SIZE_DP = 240
        private const val COUNTER_TEXT_SP = 24f
        private const val SCROLL_MULTIPLIER = 3
    }
}
