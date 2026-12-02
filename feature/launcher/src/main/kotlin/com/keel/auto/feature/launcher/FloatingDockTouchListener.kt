package com.keel.auto.feature.launcher

import android.content.Context
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.keel.auto.core.input.GlobalInputAction
import com.keel.auto.core.input.InputRuntime
import kotlin.math.hypot
import kotlin.math.roundToInt

internal const val TAG_DOCK_TOGGLE = "keel_dock_toggle"

internal fun applyDockCollapsedUi(
    appContext: Context,
    container: LinearLayout,
    collapsed: Boolean,
    windowManager: WindowManager?,
    params: WindowManager.LayoutParams?
) {
    val toggle = container.findViewWithTag<TextView>(TAG_DOCK_TOGGLE)
    val toggleLabel =
        appContext.getString(
            if (collapsed) R.string.overlay_dock_expand else R.string.overlay_dock_collapse
        )
    toggle?.text = toggleLabel
    toggle?.contentDescription = toggleLabel
    for (index in 0 until container.childCount) {
        val child = container.getChildAt(index)
        if (child.tag != TAG_DOCK_TOGGLE) {
            child.visibility = if (collapsed) View.GONE else View.VISIBLE
        }
    }
    if (windowManager != null && params != null && container.isAttachedToWindow) {
        runCatching { windowManager.updateViewLayout(container, params) }
    }
}

internal data class DockScreenBounds(
    val dockWidth: Int,
    val dockHeight: Int,
    val displayWidth: Int,
    val displayHeight: Int,
    val edgeMarginPx: Int
)

internal data class DockEdgeSnapResult(val anchoredRight: Boolean, val gravity: Int, val x: Int, val y: Int)

internal fun resolveSnappedDockEdge(currentX: Int, currentY: Int, bounds: DockScreenBounds): DockEdgeSnapResult {
    val safeWidth = bounds.dockWidth.coerceAtLeast(0)
    val safeHeight = bounds.dockHeight.coerceAtLeast(0)
    val maxY = (bounds.displayHeight - safeHeight).coerceAtLeast(0)
    val clampedY = currentY.coerceIn(0, maxY)
    val centerX = currentX + safeWidth / 2f
    val snapRight = centerX >= bounds.displayWidth / 2f
    val horizontalGravity = if (snapRight) Gravity.END else Gravity.START
    return DockEdgeSnapResult(
        anchoredRight = snapRight,
        gravity = Gravity.TOP or horizontalGravity,
        x = bounds.edgeMarginPx.coerceAtLeast(0),
        y = clampedY
    )
}

/**
 * Handles vertical/horizontal dragging of the floating edge dock and snaps to the nearest
 * left/right screen edge on release, distinguishing drags from button taps via [touchSlop].
 */
internal class FloatingDockTouchListener(
    private val touchSlop: Int,
    private val edgeMarginPx: Int,
    private val displayMetricsProvider: () -> DisplayMetrics,
    private val dockStateProvider: () -> Pair<View, WindowManager.LayoutParams>?,
    private val updateLayout: (View, WindowManager.LayoutParams) -> Unit
) : View.OnTouchListener {
    private var downRawX = 0f
    private var downRawY = 0f
    private var startX = 0
    private var startY = 0
    private var isDragging = false
    private var anchoredRight = true

    override fun onTouch(view: View, event: MotionEvent): Boolean {
        val (dockView, params) = dockStateProvider() ?: return false
        val metrics = displayMetricsProvider()
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> handleDown(view, dockView, params, metrics, event)
            MotionEvent.ACTION_MOVE -> handleMove(view, dockView, params, metrics, event)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> handleRelease(view, dockView, params, metrics)
            else -> false
        }
    }

    private fun handleDown(
        view: View,
        dockView: View,
        params: WindowManager.LayoutParams,
        metrics: DisplayMetrics,
        event: MotionEvent
    ): Boolean {
        downRawX = event.rawX
        downRawY = event.rawY
        isDragging = false
        startX =
            if (anchoredRight) {
                (metrics.widthPixels - dockView.width - edgeMarginPx).coerceAtLeast(edgeMarginPx)
            } else {
                params.x
            }
        startY = params.y
        return view === dockView
    }

    private fun handleMove(
        view: View,
        dockView: View,
        params: WindowManager.LayoutParams,
        metrics: DisplayMetrics,
        event: MotionEvent
    ): Boolean {
        val dx = event.rawX - downRawX
        val dy = event.rawY - downRawY
        if (!isDragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
            isDragging = true
            view.isPressed = false
            view.cancelLongPress()
        }
        if (!isDragging) {
            return false
        }
        val maxX = (metrics.widthPixels - dockView.width).coerceAtLeast(0)
        val maxY = (metrics.heightPixels - dockView.height).coerceAtLeast(0)
        params.gravity = Gravity.TOP or Gravity.START
        params.x = (startX + dx.roundToInt()).coerceIn(0, maxX)
        params.y = (startY + dy.roundToInt()).coerceIn(0, maxY)
        updateLayout(dockView, params)
        return true
    }

    private fun handleRelease(
        view: View,
        dockView: View,
        params: WindowManager.LayoutParams,
        metrics: DisplayMetrics
    ): Boolean {
        if (!isDragging) {
            return false
        }
        val bounds =
            DockScreenBounds(
                dockWidth = dockView.width,
                dockHeight = dockView.height,
                displayWidth = metrics.widthPixels,
                displayHeight = metrics.heightPixels,
                edgeMarginPx = edgeMarginPx
            )
        val snapped = resolveSnappedDockEdge(currentX = params.x, currentY = params.y, bounds = bounds)
        anchoredRight = snapped.anchoredRight
        params.gravity = snapped.gravity
        params.x = snapped.x
        params.y = snapped.y
        updateLayout(dockView, params)
        view.isPressed = false
        isDragging = false
        return true
    }
}

internal fun buildDockActionEntries(
    onOpenLauncher: () -> Unit,
    onRotate: () -> Unit,
    onToggleCursor: (() -> Unit)?,
    onToggleDimScreen: (() -> Unit)?,
    onStopMirroring: () -> Unit
): List<Pair<Int, () -> Unit>> = listOfNotNull(
    R.string.overlay_dock_back to {
        InputRuntime.performGlobalAction(GlobalInputAction.BACK)
        Unit
    },
    R.string.overlay_dock_recents to {
        InputRuntime.performGlobalAction(GlobalInputAction.RECENTS)
        Unit
    },
    R.string.overlay_dock_launcher to onOpenLauncher,
    R.string.overlay_dock_rotate to onRotate,
    onToggleCursor?.let { cb -> R.string.overlay_dock_cursor to cb },
    onToggleDimScreen?.let { cb -> R.string.overlay_dock_dim to cb },
    R.string.overlay_dock_stop to onStopMirroring
)
