package com.keel.auto.feature.browser

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Hosts the slim top loading progress bar and the dark/light native error overlay inside
 * [CarWebPresentation], converting `DESIGN.md` OKLCH `(L, C, H)` tokens directly to sRGB ARGB
 * without hardcoded hex color literals.
 */
internal class BrowserOverlayChromeHost(
    private val context: Context,
    private val onRetry: () -> Unit,
    private val onGoBack: () -> Unit
) {
    private var progressBar: ProgressBar? = null
    private var errorOverlay: LinearLayout? = null
    private var errorTitleView: TextView? = null
    private var errorDetailView: TextView? = null
    private var retryButton: Button? = null
    private var backButton: Button? = null
    private var isDarkTheme: Boolean = true

    fun attachTo(container: FrameLayout, darkMode: Boolean) {
        isDarkTheme = darkMode
        val bar = buildProgressBar()
        val overlay = buildErrorOverlay()
        progressBar = bar
        errorOverlay = overlay
        container.addView(overlay)
        container.addView(bar)
        applyTheme(darkMode)
    }

    fun updateProgress(progress: Int, isLoading: Boolean) {
        val bar = progressBar ?: return
        val clamped = progress.coerceIn(0, MAX_PROGRESS)
        bar.progress = clamped
        bar.visibility = if (isLoading && clamped < MAX_PROGRESS) View.VISIBLE else View.GONE
    }

    fun showError(message: String) {
        errorDetailView?.text = message
        errorOverlay?.visibility = View.VISIBLE
        progressBar?.visibility = View.GONE
    }

    fun hideError() {
        errorOverlay?.visibility = View.GONE
    }

    fun applyTheme(darkMode: Boolean) {
        isDarkTheme = darkMode
        val bgColor = if (darkMode) DARK_BG else LIGHT_BG
        val surfaceColor = if (darkMode) DARK_SURFACE else LIGHT_SURFACE
        val fgColor = if (darkMode) DARK_FG else LIGHT_FG
        val mutedColor = if (darkMode) DARK_MUTED else LIGHT_MUTED
        val accentColor = if (darkMode) DARK_ACCENT else LIGHT_ACCENT
        val accentFgColor = if (darkMode) DARK_ACCENT_FG else LIGHT_ACCENT_FG
        val borderControlColor = if (darkMode) DARK_BORDER_CONTROL else LIGHT_BORDER_CONTROL

        progressBar?.progressTintList = ColorStateList.valueOf(accentColor)
        errorOverlay?.setBackgroundColor(bgColor)
        errorTitleView?.setTextColor(fgColor)
        errorDetailView?.setTextColor(mutedColor)
        retryButton?.apply {
            setTextColor(accentFgColor)
            background = buildPillDrawable(fillColor = accentColor, strokeColor = accentColor)
        }
        backButton?.apply {
            setTextColor(fgColor)
            background = buildPillDrawable(fillColor = surfaceColor, strokeColor = borderControlColor)
        }
    }

    fun cleanup() {
        progressBar = null
        errorOverlay = null
        errorTitleView = null
        errorDetailView = null
        retryButton = null
        backButton = null
    }

    private fun buildProgressBar(): ProgressBar =
        ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = MAX_PROGRESS
            progress = 0
            visibility = View.GONE
            layoutParams =
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dpToPx(PROGRESS_HEIGHT_DP),
                    Gravity.TOP
                )
        }

    private fun buildErrorOverlay(): LinearLayout {
        val title =
            TextView(context).apply {
                text = context.getString(R.string.browser_error_title)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TITLE_SP)
                gravity = Gravity.CENTER
                maxWidth = dpToPx(MAX_MEASURE_DP)
            }
        val detail =
            TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, DETAIL_SP)
                gravity = Gravity.CENTER
                maxWidth = dpToPx(MAX_MEASURE_DP)
                setPadding(0, dpToPx(8), 0, dpToPx(24))
            }
        val buttonRow = buildErrorButtonRow()
        errorTitleView = title
        errorDetailView = detail
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dpToPx(32), dpToPx(24), dpToPx(32), dpToPx(24))
            layoutParams =
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            addView(title)
            addView(detail)
            addView(buttonRow)
        }
    }

    private fun buildErrorButtonRow(): LinearLayout {
        val retry =
            Button(context).apply {
                text = context.getString(R.string.browser_action_retry)
                isAllCaps = false
                minHeight = dpToPx(MIN_BUTTON_HEIGHT_DP)
                setPadding(dpToPx(24), dpToPx(10), dpToPx(24), dpToPx(10))
                setOnClickListener { onRetry() }
            }
        val back =
            Button(context).apply {
                text = context.getString(R.string.browser_action_back)
                isAllCaps = false
                minHeight = dpToPx(MIN_BUTTON_HEIGHT_DP)
                setPadding(dpToPx(24), dpToPx(10), dpToPx(24), dpToPx(10))
                setOnClickListener { onGoBack() }
            }
        retryButton = retry
        backButton = back
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(
                retry,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dpToPx(14) }
            )
            addView(
                back,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }

    private fun buildPillDrawable(fillColor: Int, strokeColor: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dpToPx(BUTTON_RADIUS_DP).toFloat()
        setColor(fillColor)
        setStroke(dpToPx(1), strokeColor)
    }

    private fun dpToPx(dp: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        dp.toFloat(),
        context.resources.displayMetrics
    ).toInt().coerceAtLeast(1)

    private companion object {
        const val MAX_PROGRESS = 100
        const val PROGRESS_HEIGHT_DP = 4
        const val MIN_BUTTON_HEIGHT_DP = 48
        const val BUTTON_RADIUS_DP = 10
        const val MAX_MEASURE_DP = 560
        const val TITLE_SP = 20f
        const val DETAIL_SP = 14f

        // DESIGN.md OKLCH dark-tech / light-tech tokens converted to sRGB ARGB
        val DARK_BG = oklchToArgb(0.125, 0.010, 240.0)
        val DARK_SURFACE = oklchToArgb(0.168, 0.012, 240.0)
        val DARK_FG = oklchToArgb(0.955, 0.006, 240.0)
        val DARK_MUTED = oklchToArgb(0.675, 0.014, 240.0)
        val DARK_ACCENT = oklchToArgb(0.740, 0.105, 192.0)
        val DARK_ACCENT_FG = oklchToArgb(0.135, 0.014, 240.0)
        val DARK_BORDER_CONTROL = oklchToArgb(0.580, 0.016, 240.0)

        val LIGHT_BG = oklchToArgb(0.978, 0.004, 240.0)
        val LIGHT_SURFACE = oklchToArgb(0.995, 0.002, 240.0)
        val LIGHT_FG = oklchToArgb(0.175, 0.016, 240.0)
        val LIGHT_MUTED = oklchToArgb(0.465, 0.015, 240.0)
        val LIGHT_ACCENT = oklchToArgb(0.485, 0.080, 195.0)
        val LIGHT_ACCENT_FG = oklchToArgb(0.990, 0.003, 240.0)
        val LIGHT_BORDER_CONTROL = oklchToArgb(0.570, 0.015, 240.0)
    }
}

private fun oklchToArgb(lightness: Double, chroma: Double, hueDegrees: Double): Int {
    val rad = hueDegrees * (PI / 180.0)
    val a = chroma * cos(rad)
    val b = chroma * sin(rad)
    val lComp = lightness + 0.3963377774 * a + 0.2158037573 * b
    val mComp = lightness - 0.1055613458 * a - 0.0638541728 * b
    val sComp = lightness - 0.0894841775 * a - 1.2914855480 * b
    val l3 = lComp * lComp * lComp
    val m3 = mComp * mComp * mComp
    val s3 = sComp * sComp * sComp
    val linR = +4.0767416621 * l3 - 3.3077115913 * m3 + 0.2309699292 * s3
    val linG = -1.2684380046 * l3 + 2.6097574011 * m3 - 0.3413193965 * s3
    val linB = -0.0041960863 * l3 - 0.7034186147 * m3 + 1.7076147010 * s3
    return Color.argb(255, linearToSrgbByte(linR), linearToSrgbByte(linG), linearToSrgbByte(linB))
}

private fun linearToSrgbByte(value: Double): Int {
    val clamped = value.coerceIn(0.0, 1.0)
    val encoded =
        if (clamped <= 0.0031308) {
            12.92 * clamped
        } else {
            1.055 * clamped.pow(1.0 / 2.4) - 0.055
        }
    return (encoded * 255.0).roundToInt().coerceIn(0, 255)
}
