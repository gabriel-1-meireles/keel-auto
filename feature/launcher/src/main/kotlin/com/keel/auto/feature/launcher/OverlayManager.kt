package com.keel.auto.feature.launcher

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.toArgb
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Application-level provider for sharing a single [OverlayManager] across activities and services. */
interface OverlayManagerProvider {
    fun provideOverlayManager(): OverlayManager
}

/**
 * Manages `SYSTEM_ALERT_WINDOW` overlays:
 * 1. A 1x1 invisible view forcing `SCREEN_ORIENTATION_LANDSCAPE`.
 * 2. An optional compact vertical floating dock on the screen edge.
 * 3. A 1x1 invisible global phone screen dimmer overlay (`screenBrightness = 0.01f`).
 */
class OverlayManager(
    private val context: Context,
    private val onStopMirroring: () -> Unit = {},
    private val onOpenLauncher: () -> Unit = {},
    private val onToggleCursor: (() -> Unit)? = null,
    private val onToggleDimScreen: (() -> Unit)? = null
) {
    private val appContext: Context = context.applicationContext ?: context
    private val windowManager: WindowManager? by lazy {
        appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    }
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val lock = Any()

    private val _isForceLandscapeActive = MutableStateFlow(false)
    val isForceLandscapeActive: StateFlow<Boolean> = _isForceLandscapeActive.asStateFlow()

    private val _isFloatingDockActive = MutableStateFlow(false)
    val isFloatingDockActive: StateFlow<Boolean> = _isFloatingDockActive.asStateFlow()

    private val _isGlobalDimmerActive = MutableStateFlow(false)
    val isGlobalDimmerActive: StateFlow<Boolean> = _isGlobalDimmerActive.asStateFlow()

    private val _isDockCollapsed = MutableStateFlow(false)
    val isDockCollapsed: StateFlow<Boolean> = _isDockCollapsed.asStateFlow()

    private val landscapeSlot =
        OverlaySlot(
            state = _isForceLandscapeActive,
            createView = { View(appContext).apply { alpha = 0f } },
            createParams = { createOverlayParams(OverlayKind.LANDSCAPE) }
        )

    private val dockSlot =
        OverlaySlot(
            state = _isFloatingDockActive,
            createView = { buildDockView() },
            createParams = { createOverlayParams(OverlayKind.DOCK) }
        )

    private val dimmerSlot =
        OverlaySlot(
            state = _isGlobalDimmerActive,
            createView = { View(appContext).apply { alpha = 0f } },
            createParams = { createOverlayParams(OverlayKind.DIMMER) }
        )

    /** Returns whether the app currently holds `SYSTEM_ALERT_WINDOW` permission. */
    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(appContext)

    /**
     * Attaches or detaches the 1x1 invisible force-landscape overlay.
     * Returns `false` without throwing when [enabled] is true and overlay permission is missing.
     */
    fun setForceLandscape(enabled: Boolean): Boolean = setSlotEnabled(landscapeSlot, enabled)

    /**
     * Attaches or detaches the compact vertical floating dock on the screen edge.
     * Returns `false` without throwing when [enabled] is true and overlay permission is missing.
     */
    fun setFloatingDockEnabled(enabled: Boolean): Boolean = setSlotEnabled(dockSlot, enabled)

    /**
     * Attaches or detaches the 1x1 invisible global phone-screen dimmer overlay.
     * Returns `false` without throwing when [enabled] is true and overlay permission is missing.
     */
    fun setGlobalDimmerEnabled(enabled: Boolean): Boolean = setSlotEnabled(dimmerSlot, enabled)

    /** Collapses or expands the floating dock into a compact edge pill. */
    fun setDockCollapsed(collapsed: Boolean) {
        _isDockCollapsed.value = collapsed
        val container = synchronized(lock) { dockSlot.view as? LinearLayout } ?: return
        val params = synchronized(lock) { dockSlot.params }
        val updateUi = { applyDockCollapsedUi(appContext, container, collapsed, windowManager, params) }
        if (Looper.myLooper() == Looper.getMainLooper()) updateUi() else mainHandler.post(updateUi)
    }

    /** Idempotently detaches all overlay views and resets all active state flows to `false`. */
    fun release() {
        disableSlots(listOf(landscapeSlot, dockSlot, dimmerSlot))
        _isDockCollapsed.value = false
    }

    private fun setSlotEnabled(slot: OverlaySlot, enabled: Boolean): Boolean = when {
        !enabled -> {
            disableSlots(listOf(slot))
            true
        }
        !canDrawOverlays() -> false
        else -> {
            val manager = windowManager
            if (manager == null) {
                false
            } else {
                val alreadyAttached =
                    synchronized(lock) {
                        slot.wanted = true
                        val hasView = slot.view != null
                        if (hasView) {
                            slot.state.value = true
                        }
                        hasView
                    }
                when {
                    alreadyAttached -> true
                    Looper.myLooper() == Looper.getMainLooper() -> attachSlotView(manager, slot)
                    else -> {
                        mainHandler.post { attachSlotView(manager, slot) }
                        true
                    }
                }
            }
        }
    }

    private fun disableSlots(slots: List<OverlaySlot>) {
        val manager = windowManager
        val viewsToRemove =
            synchronized(lock) {
                slots.mapNotNull { slot ->
                    slot.wanted = false
                    slot.state.value = false
                    slot.params = null
                    val existing = slot.view
                    slot.view = null
                    existing
                }
            }
        if (manager != null && viewsToRemove.isNotEmpty()) {
            val detachAll = { viewsToRemove.forEach { view -> detachSlotView(manager, view) } }
            if (Looper.myLooper() == Looper.getMainLooper()) detachAll() else mainHandler.post(detachAll)
        }
    }

    private fun attachSlotView(manager: WindowManager, slot: OverlaySlot): Boolean {
        val candidate =
            synchronized(lock) {
                if (!slot.wanted || slot.view != null) {
                    return slot.view != null
                }
                slot.createView()
            }
        val params = slot.createParams()
        val attached =
            try {
                manager.addView(candidate, params)
                true
            } catch (_: WindowManager.BadTokenException) {
                false
            } catch (_: SecurityException) {
                false
            } catch (_: IllegalStateException) {
                false
            }
        synchronized(lock) {
            if (attached && slot.wanted) {
                slot.view = candidate
                slot.params = params
                slot.state.value = true
            } else {
                if (attached) {
                    detachSlotView(manager, candidate)
                }
                slot.params = null
                slot.state.value = false
            }
        }
        return attached
    }

    private fun detachSlotView(manager: WindowManager, view: View) {
        try {
            manager.removeView(view)
        } catch (_: IllegalArgumentException) {
            // Already detached.
        } catch (_: IllegalStateException) {
            // Window manager no longer attached.
        }
    }

    private fun buildDockView(): LinearLayout {
        val paddingPx = dpToPx(DOCK_PADDING_DP)
        val matchParent = LinearLayout.LayoutParams.MATCH_PARENT
        val wrapContent = LinearLayout.LayoutParams.WRAP_CONTENT
        val touchListener =
            FloatingDockTouchListener(
                touchSlop = ViewConfiguration.get(appContext).scaledTouchSlop,
                edgeMarginPx = dpToPx(DOCK_EDGE_MARGIN_DP),
                displayMetricsProvider = { appContext.resources.displayMetrics },
                dockStateProvider = {
                    synchronized(lock) { dockSlot.view?.let { v -> dockSlot.params?.let { v to it } } }
                },
                updateLayout = { v, p -> windowManager?.let { m -> runCatching { m.updateViewLayout(v, p) } } }
            )
        val container =
            LinearLayout(appContext).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(paddingPx, paddingPx, paddingPx, paddingPx)
                background =
                    GradientDrawable().apply {
                        cornerRadius = dpToPx(DOCK_CORNER_DP).toFloat()
                        setColor(DockSurfaceColor)
                        setStroke(dpToPx(1), DockBorderColor)
                    }
                setOnTouchListener(touchListener)
            }
        val collapsed = _isDockCollapsed.value
        val toggleRes = if (collapsed) R.string.overlay_dock_expand else R.string.overlay_dock_collapse
        val toggleButton =
            createDockButton(label = appContext.getString(toggleRes), color = DockToggleColor) {
                setDockCollapsed(!_isDockCollapsed.value)
            }.apply {
                tag = TAG_DOCK_TOGGLE
                setOnTouchListener(touchListener)
            }
        container.addView(toggleButton, LinearLayout.LayoutParams(matchParent, wrapContent))
        val actions =
            buildDockActionEntries(
                onOpenLauncher = onOpenLauncher,
                onRotate = { setForceLandscape(!_isForceLandscapeActive.value) },
                onToggleCursor = onToggleCursor,
                onToggleDimScreen = {
                    onToggleDimScreen?.invoke() ?: setGlobalDimmerEnabled(!_isGlobalDimmerActive.value)
                },
                onStopMirroring = onStopMirroring
            )
        actions.forEach { (labelRes, onClick) ->
            val btn =
                createDockButton(label = appContext.getString(labelRes), onClick = onClick).apply {
                    visibility = if (collapsed) View.GONE else View.VISIBLE
                    setOnTouchListener(touchListener)
                }
            val lp = LinearLayout.LayoutParams(matchParent, wrapContent).apply { topMargin = dpToPx(DOCK_SPACING_DP) }
            container.addView(btn, lp)
        }
        return container
    }

    private fun createDockButton(label: String, color: Int = DockItemColor, onClick: () -> Unit): TextView {
        val horizontalPadding = dpToPx(DOCK_ITEM_HORIZONTAL_PADDING_DP)
        val minTouchPx = dpToPx(MIN_TOUCH_TARGET_DP)
        return TextView(appContext).apply {
            text = label
            contentDescription = label
            gravity = Gravity.CENTER
            minWidth = minTouchPx
            minHeight = minTouchPx
            isClickable = true
            isFocusable = false
            setTextColor(DockTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, DOCK_TEXT_SIZE_SP)
            setPadding(horizontalPadding, 0, horizontalPadding, 0)
            background =
                GradientDrawable().apply {
                    cornerRadius = dpToPx(DOCK_ITEM_CORNER_DP).toFloat()
                    setColor(color)
                }
            setOnClickListener { onClick() }
        }
    }

    private fun createOverlayParams(kind: OverlayKind): WindowManager.LayoutParams = when (kind) {
        OverlayKind.DOCK -> WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dpToPx(DOCK_EDGE_MARGIN_DP)
            y = (appContext.resources.displayMetrics.heightPixels / DOCK_INITIAL_Y_DIVISOR)
                .coerceAtLeast(dpToPx(DOCK_EDGE_MARGIN_DP))
        }
        OverlayKind.LANDSCAPE -> WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            screenOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        OverlayKind.DIMMER -> WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            screenBrightness = GLOBAL_DIMMER_BRIGHTNESS
        }
    }

    private fun dpToPx(dp: Int): Int = (dp * appContext.resources.displayMetrics.density).roundToInt()

    private enum class OverlayKind {
        LANDSCAPE,
        DOCK,
        DIMMER
    }

    private class OverlaySlot(
        val state: MutableStateFlow<Boolean>,
        val createView: () -> View,
        val createParams: () -> WindowManager.LayoutParams
    ) {
        var wanted: Boolean = false
        var view: View? = null
        var params: WindowManager.LayoutParams? = null
    }

    private companion object {
        const val MIN_TOUCH_TARGET_DP = 48
        const val DOCK_PADDING_DP = 6
        const val DOCK_SPACING_DP = 6
        const val DOCK_CORNER_DP = 12
        const val DOCK_ITEM_CORNER_DP = 8
        const val DOCK_ITEM_HORIZONTAL_PADDING_DP = 10
        const val DOCK_EDGE_MARGIN_DP = 8
        const val DOCK_INITIAL_Y_DIVISOR = 4
        const val DOCK_TEXT_SIZE_SP = 12f
        const val GLOBAL_DIMMER_BRIGHTNESS = 0.01f
        val DockSurfaceColor = oklchToArgb(0.245f, 0.015f, 240.0f, alpha = 0.92f)
        val DockToggleColor = oklchToArgb(0.212f, 0.014f, 240.0f)
        val DockItemColor = oklchToArgb(0.168f, 0.012f, 240.0f)
        val DockBorderColor = oklchToArgb(0.255f, 0.014f, 240.0f)
        val DockTextColor = oklchToArgb(0.955f, 0.006f, 240.0f)
    }
}

private const val DEGREES_HALF_CIRCLE = 180.0

private fun oklchToArgb(lightness: Float, chroma: Float, hueDegrees: Float, alpha: Float = 1f): Int {
    val radians = hueDegrees * (PI / DEGREES_HALF_CIRCLE)
    val a = (chroma * cos(radians)).toFloat()
    val b = (chroma * sin(radians)).toFloat()
    return Color(
        red = lightness,
        green = a,
        blue = b,
        alpha = alpha,
        colorSpace = ColorSpaces.Oklab
    ).toArgb()
}
