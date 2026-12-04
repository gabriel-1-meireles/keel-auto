package com.keel.auto.core.mirroring

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Locale
import kotlin.math.roundToInt

/** Immutable on-screen Media Player HUD state rendered inside TransformSnapshot.drawnRect. */
data class MediaControlsOverlayState(
    val visible: Boolean = false,
    val title: String = "",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val hasSubtitles: Boolean = false,
    val subtitlesEnabled: Boolean = false,
    val expiresAtNs: Long = 0L,
    val version: Long = 0L
) {
    val isSeekable: Boolean
        get() = durationMs > 0L

    val progress01: Float
        get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
}

/** Hit-test result for taps on the on-screen Media Player HUD. */
sealed interface MediaHudHitResult {
    data object Rewind : MediaHudHitResult

    data object PlayPause : MediaHudHitResult

    data object Forward : MediaHudHitResult

    data object Subtitles : MediaHudHitResult

    data object Speed : MediaHudHitResult

    data class SeekToFraction(val fraction01: Float) : MediaHudHitResult

    data object PanelBackground : MediaHudHitResult
}

/** Computed screen-space geometry for the Media Player HUD panel and its interactive targets. */
internal data class MediaHudLayout(
    val panelRect: ViewportRect,
    val seekBarRect: ViewportRect,
    val seekHitRect: ViewportRect,
    val rewindRect: ViewportRect,
    val playPauseRect: ViewportRect,
    val forwardRect: ViewportRect,
    val subtitleRect: ViewportRect,
    val speedRect: ViewportRect
)

/** Pure JVM-safe layout, hit-testing, and timestamp formatter for the car Media Player HUD. */
internal object MediaHudGeometry {
    private const val WIDTH_RATIO = 0.90f
    private const val MAX_PANEL_WIDTH_PX = 860f
    private const val TARGET_PANEL_HEIGHT_PX = 136f
    private const val MAX_HEIGHT_RATIO = 0.36f
    private const val BOTTOM_MARGIN_RATIO = 0.035f
    private const val MIN_BOTTOM_MARGIN_PX = 10f
    private const val MAX_BOTTOM_MARGIN_PX = 28f
    private const val SIDE_PAD_PX = 22f
    private const val SEEK_TRACK_HEIGHT_PX = 6f
    private const val SEEK_HIT_HALF_HEIGHT_PX = 18f
    private const val SEEK_Y_RATIO = 0.40f
    private const val BUTTON_ROW_Y_RATIO = 0.74f
    private const val BUTTON_HEIGHT_PX = 42f
    private const val PLAY_BUTTON_WIDTH_PX = 68f
    private const val SIDE_BUTTON_WIDTH_PX = 64f
    private const val BUTTON_GAP_PX = 14f
    private const val BUTTON_HIT_PAD_PX = 6f
    private const val SECONDS_PER_MINUTE = 60L
    private const val SECONDS_PER_HOUR = 3600L
    private const val MS_PER_SECOND = 1000L
    private const val HALF = 0.5f

    fun computePanelRect(drawnRect: ViewportRect): ViewportRect {
        val drawnW = drawnRect.width()
        val drawnH = drawnRect.height()
        if (drawnW <= 0f || drawnH <= 0f) {
            return ViewportRect(drawnRect.left, drawnRect.top, drawnRect.left, drawnRect.top)
        }
        val panelW = minOf(drawnW * WIDTH_RATIO, MAX_PANEL_WIDTH_PX).coerceIn(1f, drawnW)
        val panelH = minOf(TARGET_PANEL_HEIGHT_PX, drawnH * MAX_HEIGHT_RATIO).coerceIn(1f, drawnH)
        val marginBottom =
            (drawnH * BOTTOM_MARGIN_RATIO)
                .coerceIn(MIN_BOTTOM_MARGIN_PX, MAX_BOTTOM_MARGIN_PX)
                .coerceAtMost((drawnH - panelH).coerceAtLeast(0f))
        val left = drawnRect.left + (drawnW - panelW) * HALF
        val bottom = drawnRect.bottom - marginBottom
        return ViewportRect(left = left, top = bottom - panelH, right = left + panelW, bottom = bottom)
    }

    fun computeLayout(drawnRect: ViewportRect): MediaHudLayout {
        val panel = computePanelRect(drawnRect)
        val panelW = panel.width()
        val panelH = panel.height()
        val seekLeft = (panel.left + SIDE_PAD_PX).coerceAtMost(panel.right)
        val seekRight = (panel.right - SIDE_PAD_PX).coerceAtLeast(seekLeft)
        val seekCenterY = panel.top + panelH * SEEK_Y_RATIO
        val seekBarRect =
            ViewportRect(
                left = seekLeft,
                top = seekCenterY - SEEK_TRACK_HEIGHT_PX * HALF,
                right = seekRight,
                bottom = seekCenterY + SEEK_TRACK_HEIGHT_PX * HALF
            )
        val seekHitRect =
            ViewportRect(
                left = seekLeft,
                top = (seekCenterY - SEEK_HIT_HALF_HEIGHT_PX).coerceAtLeast(panel.top),
                right = seekRight,
                bottom = (seekCenterY + SEEK_HIT_HALF_HEIGHT_PX).coerceAtMost(panel.bottom)
            )
        val btnCenterY = panel.top + panelH * BUTTON_ROW_Y_RATIO
        val btnH = minOf(BUTTON_HEIGHT_PX, panelH * 0.34f).coerceAtLeast(18f)
        val maxBtnScale = ((panelW - SIDE_PAD_PX * 2f) / 380f).coerceIn(0.6f, 1f)
        val playW = PLAY_BUTTON_WIDTH_PX * maxBtnScale
        val sideW = SIDE_BUTTON_WIDTH_PX * maxBtnScale
        val gap = BUTTON_GAP_PX * maxBtnScale
        val centerX = panel.left + panelW * HALF

        val playRect = centeredRect(centerX, btnCenterY, playW, btnH)
        val rewindRect = centeredRect(playRect.left - gap - sideW * HALF, btnCenterY, sideW, btnH)
        val forwardRect = centeredRect(playRect.right + gap + sideW * HALF, btnCenterY, sideW, btnH)
        val subtitleRect = centeredRect(rewindRect.left - gap - sideW * HALF, btnCenterY, sideW, btnH)
        val speedRect = centeredRect(forwardRect.right + gap + sideW * HALF, btnCenterY, sideW, btnH)

        return MediaHudLayout(
            panelRect = panel,
            seekBarRect = seekBarRect,
            seekHitRect = seekHitRect,
            rewindRect = rewindRect,
            playPauseRect = playRect,
            forwardRect = forwardRect,
            subtitleRect = subtitleRect,
            speedRect = speedRect
        )
    }

    fun hitTest(
        drawnRect: ViewportRect,
        state: MediaControlsOverlayState,
        carX: Float,
        carY: Float
    ): MediaHudHitResult? {
        val layout =
            if (state.visible && drawnRect.width() > 0f && drawnRect.height() > 0f) {
                computeLayout(drawnRect)
            } else {
                null
            }
        return if (layout == null || !layout.panelRect.contains(carX, carY)) {
            null
        } else {
            resolveHitInPanel(layout, state, carX, carY)
        }
    }

    private fun resolveHitInPanel(
        layout: MediaHudLayout,
        state: MediaControlsOverlayState,
        carX: Float,
        carY: Float
    ): MediaHudHitResult = when {
        state.isSeekable && layout.seekHitRect.contains(carX, carY) -> {
            val trackW = layout.seekBarRect.width().coerceAtLeast(1f)
            val fraction = ((carX - layout.seekBarRect.left) / trackW).coerceIn(0f, 1f)
            MediaHudHitResult.SeekToFraction(fraction)
        }
        expand(layout.playPauseRect, BUTTON_HIT_PAD_PX).contains(carX, carY) -> MediaHudHitResult.PlayPause
        expand(layout.rewindRect, BUTTON_HIT_PAD_PX).contains(carX, carY) -> MediaHudHitResult.Rewind
        expand(layout.forwardRect, BUTTON_HIT_PAD_PX).contains(carX, carY) -> MediaHudHitResult.Forward
        expand(layout.subtitleRect, BUTTON_HIT_PAD_PX).contains(carX, carY) -> MediaHudHitResult.Subtitles
        expand(layout.speedRect, BUTTON_HIT_PAD_PX).contains(carX, carY) -> MediaHudHitResult.Speed
        else -> MediaHudHitResult.PanelBackground
    }

    fun formatTimestamp(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L) / MS_PER_SECOND)
        val hours = totalSeconds / SECONDS_PER_HOUR
        val minutes = (totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
        val seconds = totalSeconds % SECONDS_PER_MINUTE
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatSpeedLabel(speed: Float): String {
        val rounded = (speed * 100f).roundToInt() / 100f
        return if (rounded == rounded.toInt().toFloat()) {
            "${rounded.toInt()}x"
        } else {
            "${rounded}x"
        }
    }

    private fun centeredRect(cx: Float, cy: Float, width: Float, height: Float): ViewportRect = ViewportRect(
        left = cx - width * HALF,
        top = cy - height * HALF,
        right = cx + width * HALF,
        bottom = cy + height * HALF
    )

    private fun expand(rect: ViewportRect, pad: Float): ViewportRect = ViewportRect(
        left = rect.left - pad,
        top = rect.top - pad,
        right = rect.right + pad,
        bottom = rect.bottom + pad
    )
}

/**
 * Lightweight GLES 2.0 overlay rendering the interactive Media Player HUD (title, time, seekbar,
 * and transport/subtitle/speed buttons) inside TransformSnapshot.drawnRect on KeelGLThread.
 */
@Suppress("TooManyFunctions")
internal class MediaControlsOverlayGlProgram {
    private data class TextureKey(
        val title: String,
        val isPlaying: Boolean,
        val positionSec: Long,
        val durationSec: Long,
        val progressPermille: Int,
        val speedLabel: String,
        val hasSubtitles: Boolean,
        val subtitlesEnabled: Boolean,
        val widthPx: Int,
        val heightPx: Int
    )

    private var programId = 0
    private var positionHandle = -1
    private var texCoordHandle = -1
    private var resolutionHandle = -1
    private var textureHandle = -1
    private var textureId = 0

    private var cachedKey: TextureKey? = null
    private var cachedBitmap: Bitmap? = null
    private var cachedCanvas: Canvas? = null

    private val panelBgPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = PANEL_BG_COLOR
        }
    private val panelBorderPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
            color = PANEL_BORDER_COLOR
        }
    private val titlePaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT_PRIMARY_COLOR
            textSize = 18f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.LEFT
        }
    private val timePaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT_SECONDARY_COLOR
            textSize = 16f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }
    private val trackPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = TRACK_BG_COLOR
        }
    private val fillPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = ACCENT_COLOR
        }
    private val thumbPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = TEXT_PRIMARY_COLOR
        }
    private val buttonBgPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = BUTTON_BG_COLOR
        }
    private val buttonActiveBgPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = ACCENT_COLOR
        }
    private val buttonTextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT_PRIMARY_COLOR
            textSize = 15f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
    private val iconFillPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = ICON_ON_ACCENT_COLOR
        }
    private val scratchRect = RectF()
    private val scratchPath = Path()

    private val vertexBuffer: FloatBuffer =
        ByteBuffer
            .allocateDirect(QUAD_VERTICES * FLOATS_PER_VERTEX * BYTES_PER_FLOAT)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

    /** Draws the interactive Media Player HUD inside [snapshot].drawnRect when [state].visible is true. */
    fun draw(snapshot: TransformSnapshot, state: MediaControlsOverlayState) {
        val surfaceW = snapshot.carSurfaceWidth
        val surfaceH = snapshot.carSurfaceHeight
        if (!state.visible || surfaceW <= 0 || surfaceH <= 0) {
            return
        }
        val layout = MediaHudGeometry.computeLayout(snapshot.drawnRect)
        val texW = layout.panelRect.width().roundToInt()
        val texH = layout.panelRect.height().roundToInt()
        if (texW <= 1 || texH <= 1 || !ensureInitialized()) {
            return
        }
        updateTextureIfNeeded(state, layout, texW, texH)
        if (textureId != 0) {
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glUseProgram(programId)
            GLES20.glUniform2f(resolutionHandle, surfaceW.toFloat(), surfaceH.toFloat())
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glUniform1i(textureHandle, 0)

            bindQuadVertices(layout.panelRect)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)

            GLES20.glDisableVertexAttribArray(positionHandle)
            GLES20.glDisableVertexAttribArray(texCoordHandle)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            GLES20.glDisable(GLES20.GL_BLEND)
        }
    }

    /** Deletes GL resources and cached bitmap on KeelGLThread. */
    fun release() {
        if (textureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            textureId = 0
        }
        if (programId != 0) {
            GLES20.glDeleteProgram(programId)
            programId = 0
        }
        positionHandle = -1
        texCoordHandle = -1
        resolutionHandle = -1
        textureHandle = -1
        cachedKey = null
        cachedCanvas = null
        cachedBitmap?.recycle()
        cachedBitmap = null
    }

    private fun updateTextureIfNeeded(
        state: MediaControlsOverlayState,
        layout: MediaHudLayout,
        widthPx: Int,
        heightPx: Int
    ) {
        val speedLabel = MediaHudGeometry.formatSpeedLabel(state.playbackSpeed)
        val key =
            TextureKey(
                title = state.title,
                isPlaying = state.isPlaying,
                positionSec = state.positionMs / MS_PER_SECOND,
                durationSec = state.durationMs / MS_PER_SECOND,
                progressPermille = (state.progress01 * PERMILLE).roundToInt(),
                speedLabel = speedLabel,
                hasSubtitles = state.hasSubtitles,
                subtitlesEnabled = state.subtitlesEnabled,
                widthPx = widthPx,
                heightPx = heightPx
            )
        if (cachedKey == key && textureId != 0) {
            return
        }
        val bitmap = obtainBitmap(widthPx, heightPx)
        val canvas = cachedCanvas ?: Canvas(bitmap).also { cachedCanvas = it }
        bitmap.eraseColor(Color.TRANSPARENT)

        drawPanelSurface(canvas, widthPx.toFloat(), heightPx.toFloat())
        drawHeaderRow(canvas, state, widthPx.toFloat(), heightPx.toFloat())
        drawSeekBar(canvas, state, layout)
        drawControlButtons(canvas, state, layout, speedLabel)

        uploadTexture(bitmap)
        cachedKey = key
    }

    private fun drawPanelSurface(canvas: Canvas, width: Float, height: Float) {
        scratchRect.set(1f, 1f, width - 1f, height - 1f)
        canvas.drawRoundRect(scratchRect, PANEL_RADIUS_PX, PANEL_RADIUS_PX, panelBgPaint)
        canvas.drawRoundRect(scratchRect, PANEL_RADIUS_PX, PANEL_RADIUS_PX, panelBorderPaint)
    }

    private fun drawHeaderRow(canvas: Canvas, state: MediaControlsOverlayState, width: Float, height: Float) {
        val baselineY = height * 0.23f
        val timeText =
            if (state.isSeekable) {
                val pos = MediaHudGeometry.formatTimestamp(state.positionMs)
                val dur = MediaHudGeometry.formatTimestamp(state.durationMs)
                "$pos / $dur"
            } else {
                LIVE_BADGE_TEXT
            }
        timePaint.color = if (state.isSeekable) TEXT_SECONDARY_COLOR else ACCENT_COLOR
        canvas.drawText(timeText, width - HEADER_SIDE_PAD_PX, baselineY, timePaint)

        val timeWidth = timePaint.measureText(timeText)
        val maxTitleW = (width - HEADER_SIDE_PAD_PX * 2f - timeWidth - 16f).coerceAtLeast(1f)
        val displayTitle = state.title.ifBlank { DEFAULT_TITLE }
        val ellipsized = TextUtils.ellipsize(displayTitle, titlePaint, maxTitleW, TextUtils.TruncateAt.END)
        canvas.drawText(ellipsized, 0, ellipsized.length, HEADER_SIDE_PAD_PX, baselineY, titlePaint)
    }

    private fun drawSeekBar(canvas: Canvas, state: MediaControlsOverlayState, layout: MediaHudLayout) {
        val originX = layout.panelRect.left
        val originY = layout.panelRect.top
        val left = layout.seekBarRect.left - originX
        val top = layout.seekBarRect.top - originY
        val right = layout.seekBarRect.right - originX
        val bottom = layout.seekBarRect.bottom - originY
        val radius = (bottom - top) * HALF

        scratchRect.set(left, top, right, bottom)
        canvas.drawRoundRect(scratchRect, radius, radius, trackPaint)
        if (!state.isSeekable) {
            return
        }
        val fillRight = left + (right - left) * state.progress01
        if (fillRight > left) {
            scratchRect.set(left, top, fillRight, bottom)
            canvas.drawRoundRect(scratchRect, radius, radius, fillPaint)
        }
        val centerY = (top + bottom) * HALF
        canvas.drawCircle(fillRight, centerY, THUMB_RADIUS_PX, thumbPaint)
    }

    private fun drawControlButtons(
        canvas: Canvas,
        state: MediaControlsOverlayState,
        layout: MediaHudLayout,
        speedLabel: String
    ) {
        val ox = layout.panelRect.left
        val oy = layout.panelRect.top
        val ccTextColor =
            when {
                state.subtitlesEnabled -> ICON_ON_ACCENT_COLOR
                state.hasSubtitles -> TEXT_PRIMARY_COLOR
                else -> TEXT_MUTED_COLOR
            }
        val speedActive = state.playbackSpeed != 1.0f
        val speedTextColor = if (speedActive) ICON_ON_ACCENT_COLOR else TEXT_PRIMARY_COLOR
        drawTextButton(canvas, layout.subtitleRect, ox, oy, "CC", state.subtitlesEnabled, ccTextColor)
        drawTextButton(canvas, layout.rewindRect, ox, oy, "-10s", false, TEXT_PRIMARY_COLOR)
        drawPlayPauseButton(canvas, layout.playPauseRect, ox, oy, state.isPlaying)
        drawTextButton(canvas, layout.forwardRect, ox, oy, "+10s", false, TEXT_PRIMARY_COLOR)
        drawTextButton(canvas, layout.speedRect, ox, oy, speedLabel, speedActive, speedTextColor)
    }

    @Suppress("LongParameterList")
    private fun drawTextButton(
        canvas: Canvas,
        rect: ViewportRect,
        originX: Float,
        originY: Float,
        label: String,
        active: Boolean,
        textColor: Int
    ) {
        val left = rect.left - originX
        val top = rect.top - originY
        val right = rect.right - originX
        val bottom = rect.bottom - originY
        scratchRect.set(left, top, right, bottom)
        val radius = (bottom - top) * HALF
        canvas.drawRoundRect(scratchRect, radius, radius, if (active) buttonActiveBgPaint else buttonBgPaint)
        buttonTextPaint.color = textColor
        val fm = buttonTextPaint.fontMetrics
        val baseline = (top + bottom) * HALF - (fm.ascent + fm.descent) * HALF
        canvas.drawText(label, (left + right) * HALF, baseline, buttonTextPaint)
    }

    private fun drawPlayPauseButton(
        canvas: Canvas,
        rect: ViewportRect,
        originX: Float,
        originY: Float,
        isPlaying: Boolean
    ) {
        val left = rect.left - originX
        val top = rect.top - originY
        val right = rect.right - originX
        val bottom = rect.bottom - originY
        scratchRect.set(left, top, right, bottom)
        val radius = (bottom - top) * HALF
        canvas.drawRoundRect(scratchRect, radius, radius, buttonActiveBgPaint)

        val cx = (left + right) * HALF
        val cy = (top + bottom) * HALF
        val iconHalf = (bottom - top) * 0.24f
        if (isPlaying) {
            val barW = iconHalf * 0.55f
            val gap = iconHalf * 0.45f
            scratchRect.set(cx - gap - barW, cy - iconHalf, cx - gap, cy + iconHalf)
            canvas.drawRoundRect(scratchRect, 2f, 2f, iconFillPaint)
            scratchRect.set(cx + gap, cy - iconHalf, cx + gap + barW, cy + iconHalf)
            canvas.drawRoundRect(scratchRect, 2f, 2f, iconFillPaint)
        } else {
            scratchPath.reset()
            scratchPath.moveTo(cx - iconHalf * 0.65f, cy - iconHalf)
            scratchPath.lineTo(cx + iconHalf * 0.95f, cy)
            scratchPath.lineTo(cx - iconHalf * 0.65f, cy + iconHalf)
            scratchPath.close()
            canvas.drawPath(scratchPath, iconFillPaint)
        }
    }

    private fun obtainBitmap(widthPx: Int, heightPx: Int): Bitmap {
        val current = cachedBitmap
        val matched =
            if (current != null && !current.isRecycled) {
                current.takeIf { it.width == widthPx && it.height == heightPx }
            } else {
                null
            }
        return matched ?: run {
            current?.recycle()
            Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888).also { fresh ->
                cachedBitmap = fresh
                cachedCanvas = Canvas(fresh)
            }
        }
    }

    private fun uploadTexture(bitmap: Bitmap) {
        if (textureId == 0) {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            textureId = ids[0]
        }
        if (textureId == 0) return
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    private fun bindQuadVertices(rect: ViewportRect) {
        vertexBuffer.clear()
        vertexBuffer.put(rect.left).put(rect.top).put(0f).put(0f)
        vertexBuffer.put(rect.right).put(rect.top).put(1f).put(0f)
        vertexBuffer.put(rect.left).put(rect.bottom).put(0f).put(1f)
        vertexBuffer.put(rect.right).put(rect.bottom).put(1f).put(1f)
        vertexBuffer.position(0)
        GLES20.glEnableVertexAttribArray(positionHandle)
        GLES20.glVertexAttribPointer(
            positionHandle,
            POSITION_COMPONENTS,
            GLES20.GL_FLOAT,
            false,
            STRIDE_BYTES,
            vertexBuffer
        )
        vertexBuffer.position(POSITION_COMPONENTS)
        GLES20.glEnableVertexAttribArray(texCoordHandle)
        GLES20.glVertexAttribPointer(
            texCoordHandle,
            TEXCOORD_COMPONENTS,
            GLES20.GL_FLOAT,
            false,
            STRIDE_BYTES,
            vertexBuffer
        )
    }

    private fun ensureInitialized(): Boolean {
        if (programId != 0) return true
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        val linkedProgram = if (vs != 0 && fs != 0) linkProgram(vs, fs) else 0
        if (vs != 0) GLES20.glDeleteShader(vs)
        if (fs != 0) GLES20.glDeleteShader(fs)
        if (linkedProgram != 0) {
            programId = linkedProgram
            positionHandle = GLES20.glGetAttribLocation(linkedProgram, "aPosition")
            texCoordHandle = GLES20.glGetAttribLocation(linkedProgram, "aTexCoord")
            resolutionHandle = GLES20.glGetUniformLocation(linkedProgram, "uResolution")
            textureHandle = GLES20.glGetUniformLocation(linkedProgram, "uTexture")
        }
        return programId != 0
    }

    private fun linkProgram(vertexShader: Int, fragmentShader: Int): Int {
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertexShader)
        GLES20.glAttachShader(program, fragmentShader)
        GLES20.glLinkProgram(program)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
        return if (linkStatus[0] == 0) {
            Log.e(TAG, "MediaHud GL program link failed: ${GLES20.glGetProgramInfoLog(program)}")
            GLES20.glDeleteProgram(program)
            0
        } else {
            program
        }
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        var result = 0
        if (shader != 0) {
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val compiled = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
            if (compiled[0] == 0) {
                Log.e(TAG, "MediaHud shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}")
                GLES20.glDeleteShader(shader)
            } else {
                result = shader
            }
        }
        return result
    }

    private companion object {
        private const val TAG = "MediaHudOverlayGl"
        private const val QUAD_VERTICES = 4
        private const val POSITION_COMPONENTS = 2
        private const val TEXCOORD_COMPONENTS = 2
        private const val FLOATS_PER_VERTEX = POSITION_COMPONENTS + TEXCOORD_COMPONENTS
        private const val BYTES_PER_FLOAT = 4
        private const val STRIDE_BYTES = FLOATS_PER_VERTEX * BYTES_PER_FLOAT
        private const val HALF = 0.5f
        private const val MS_PER_SECOND = 1000L
        private const val PERMILLE = 1000f
        private const val PANEL_RADIUS_PX = 18f
        private const val HEADER_SIDE_PAD_PX = 22f
        private const val THUMB_RADIUS_PX = 8f
        private const val DEFAULT_TITLE = "Media Player"
        private const val LIVE_BADGE_TEXT = "AO VIVO"

        private val PANEL_BG_COLOR = Color.argb(226, 13, 18, 28)
        private val PANEL_BORDER_COLOR = Color.argb(72, 148, 175, 210)
        private val TEXT_PRIMARY_COLOR = Color.argb(255, 244, 247, 252)
        private val TEXT_SECONDARY_COLOR = Color.argb(255, 180, 195, 216)
        private val TEXT_MUTED_COLOR = Color.argb(255, 148, 163, 184)
        private val TRACK_BG_COLOR = Color.argb(110, 148, 168, 196)
        private val BUTTON_BG_COLOR = Color.argb(185, 30, 41, 59)
        private val ACCENT_COLOR = Color.argb(255, 73, 192, 188)
        private val ICON_ON_ACCENT_COLOR = Color.argb(255, 10, 16, 26)

        private const val VERTEX_SHADER =
            """
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            uniform vec2 uResolution;
            varying vec2 vTexCoord;
            void main() {
                vec2 ndc = (aPosition / uResolution) * 2.0 - 1.0;
                gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);
                vTexCoord = aTexCoord;
            }
            """

        private const val FRAGMENT_SHADER =
            """
            precision mediump float;
            uniform sampler2D uTexture;
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
            """
    }
}
