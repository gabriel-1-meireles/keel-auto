package com.keel.auto.core.mirroring

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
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
import kotlin.math.roundToInt

/** Immutable on-screen display banner state rendered inside TransformSnapshot.drawnRect. */
internal data class OsdOverlayState(
    val visible: Boolean = false,
    val text: String = "",
    val progress01: Float? = null,
    val expiresAtNs: Long = 0L,
    val version: Long = 0L
)

/** Pure JVM-safe geometry helper keeping the OSD pill strictly inside TransformSnapshot.drawnRect. */
internal object OsdGeometry {
    private const val WIDTH_RATIO = 0.88f
    private const val MAX_PILL_WIDTH_PX = 520f
    private const val HEIGHT_TEXT_ONLY_PX = 48f
    private const val HEIGHT_WITH_PROGRESS_PX = 64f
    private const val MAX_HEIGHT_RATIO = 0.35f
    private const val BOTTOM_MARGIN_RATIO = 0.05f
    private const val MIN_MARGIN_PX = 12f
    private const val MAX_MARGIN_PX = 36f
    private const val HUD_CLEARANCE_GAP_PX = 12f
    private const val HALF = 0.5f

    fun computeBannerRect(drawnRect: ViewportRect, hasProgress: Boolean, hudVisible: Boolean = false): ViewportRect {
        val drawnW = drawnRect.width()
        val drawnH = drawnRect.height()
        if (drawnW <= 0f || drawnH <= 0f) {
            return ViewportRect(drawnRect.left, drawnRect.top, drawnRect.left, drawnRect.top)
        }
        val pillW = minOf(drawnW * WIDTH_RATIO, MAX_PILL_WIDTH_PX).coerceIn(1f, drawnW)
        val targetH = if (hasProgress) HEIGHT_WITH_PROGRESS_PX else HEIGHT_TEXT_ONLY_PX
        val pillH = minOf(targetH, drawnH * MAX_HEIGHT_RATIO).coerceIn(1f, drawnH)
        val availableMargin = (drawnH - pillH).coerceAtLeast(0f)
        val marginBottom =
            (drawnH * BOTTOM_MARGIN_RATIO)
                .coerceIn(MIN_MARGIN_PX, MAX_MARGIN_PX)
                .coerceAtMost(availableMargin)
        val left = drawnRect.left + (drawnW - pillW) * HALF
        val bottom =
            if (hudVisible) {
                val hudTop = MediaHudGeometry.computePanelRect(drawnRect).top
                (hudTop - HUD_CLEARANCE_GAP_PX).coerceIn(drawnRect.top + pillH, drawnRect.bottom)
            } else {
                drawnRect.bottom - marginBottom
            }
        return ViewportRect(
            left = left,
            top = (bottom - pillH).coerceAtLeast(drawnRect.top),
            right = left + pillW,
            bottom = bottom
        )
    }
}

/**
 * Lightweight GLES 2.0 overlay program rendering a crisp dark-tech OSD pill (with optional progress bar)
 * via an offscreen Canvas-backed GL_TEXTURE_2D inside TransformSnapshot.drawnRect on KeelGLThread.
 */
@Suppress("TooManyFunctions")
internal class OsdOverlayGlProgram {
    private data class TextureKey(val text: String, val progressPercent: Int, val widthPx: Int, val heightPx: Int)

    private var programId = 0
    private var positionHandle = -1
    private var texCoordHandle = -1
    private var resolutionHandle = -1
    private var textureHandle = -1
    private var textureId = 0

    private var cachedKey: TextureKey? = null
    private var cachedBitmap: Bitmap? = null
    private var cachedCanvas: Canvas? = null

    private val bgPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = BG_OVERLAY_COLOR
        }
    private val borderPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = BORDER_STROKE_PX
            color = BORDER_HAIRLINE_COLOR
        }
    private val highlightPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = BORDER_STROKE_PX
            color = TOP_EDGE_HIGHLIGHT_COLOR
        }
    private val textPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT_PRIMARY_COLOR
            textSize = TEXT_SIZE_PX
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
    private val trackPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = PROGRESS_TRACK_COLOR
        }
    private val fillPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = PROGRESS_FILL_COLOR
        }
    private val scratchRect = RectF()

    private val vertexBuffer: FloatBuffer =
        ByteBuffer
            .allocateDirect(QUAD_VERTICES * FLOATS_PER_VERTEX * BYTES_PER_FLOAT)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

    /** Draws the OSD pill banner inside [snapshot].drawnRect when [osd].visible is true. */
    fun draw(snapshot: TransformSnapshot, osd: OsdOverlayState, hudVisible: Boolean = false) {
        val surfaceW = snapshot.carSurfaceWidth
        val surfaceH = snapshot.carSurfaceHeight
        if (!osd.visible || surfaceW <= 0 || surfaceH <= 0) {
            return
        }
        val bannerRect = OsdGeometry.computeBannerRect(snapshot.drawnRect, osd.progress01 != null, hudVisible)
        val texW = bannerRect.width().roundToInt()
        val texH = bannerRect.height().roundToInt()
        if (texW <= 1 || texH <= 1 || !ensureInitialized()) {
            return
        }
        updateTextureIfNeeded(osd, texW, texH)
        if (textureId != 0) {
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glUseProgram(programId)
            GLES20.glUniform2f(resolutionHandle, surfaceW.toFloat(), surfaceH.toFloat())
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glUniform1i(textureHandle, 0)

            bindQuadVertices(bannerRect)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)

            GLES20.glDisableVertexAttribArray(positionHandle)
            GLES20.glDisableVertexAttribArray(texCoordHandle)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            GLES20.glDisable(GLES20.GL_BLEND)
        }
    }

    /** Deletes the OSD GL program, texture, and cached offscreen Bitmap from KeelGLThread. */
    fun release() {
        if (textureId != 0) {
            val textures = intArrayOf(textureId)
            GLES20.glDeleteTextures(1, textures, 0)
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

    private fun updateTextureIfNeeded(osd: OsdOverlayState, widthPx: Int, heightPx: Int) {
        val progressPercent = osd.progress01?.let { (it.coerceIn(0f, 1f) * PROGRESS_QUANT_STEPS).roundToInt() } ?: -1
        val nextKey = TextureKey(osd.text, progressPercent, widthPx, heightPx)
        if (nextKey == cachedKey && textureId != 0) {
            return
        }
        val bitmap = obtainBitmap(widthPx, heightPx)
        val canvas = cachedCanvas ?: Canvas(bitmap).also { cachedCanvas = it }
        drawPillToCanvas(canvas, bitmap.width.toFloat(), bitmap.height.toFloat(), osd.text, osd.progress01)
        uploadBitmapToTexture(bitmap, resize = cachedKey?.widthPx != widthPx || cachedKey?.heightPx != heightPx)
        cachedKey = nextKey
    }

    private fun obtainBitmap(widthPx: Int, heightPx: Int): Bitmap {
        val existing = cachedBitmap?.takeIf { !it.isRecycled }
        if (existing != null && existing.width == widthPx && existing.height == heightPx) {
            existing.eraseColor(Color.TRANSPARENT)
            return existing
        }
        existing?.recycle()
        val created = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        cachedBitmap = created
        cachedCanvas = Canvas(created)
        return created
    }

    private fun drawPillToCanvas(canvas: Canvas, width: Float, height: Float, text: String, progress01: Float?) {
        val inset = BORDER_STROKE_PX * 0.5f
        val radius = minOf(height * 0.5f, PILL_CORNER_RADIUS_PX)
        scratchRect.set(inset, inset, width - inset, height - inset)
        canvas.drawRoundRect(scratchRect, radius, radius, bgPaint)
        canvas.drawRoundRect(scratchRect, radius, radius, borderPaint)

        val topY = inset + 1f
        canvas.drawLine(radius, topY, (width - radius).coerceAtLeast(radius), topY, highlightPaint)

        val availTextW = (width - HORIZONTAL_PADDING_PX * 2f).coerceAtLeast(1f)
        val fittedText = TextUtils.ellipsize(text, textPaint, availTextW, TextUtils.TruncateAt.END).toString()
        val textCenterX = width * 0.5f
        val fm = textPaint.fontMetrics
        val textHeightOffset = -(fm.ascent + fm.descent) * 0.5f
        if (progress01 == null) {
            canvas.drawText(fittedText, textCenterX, height * 0.5f + textHeightOffset, textPaint)
        } else {
            val textY = height * TEXT_WITH_BAR_CENTER_Y + textHeightOffset
            canvas.drawText(fittedText, textCenterX, textY, textPaint)
            drawProgressBar(canvas, width, height, progress01)
        }
    }

    private fun drawProgressBar(canvas: Canvas, width: Float, height: Float, progress01: Float) {
        val barLeft = HORIZONTAL_PADDING_PX
        val barRight = (width - HORIZONTAL_PADDING_PX).coerceAtLeast(barLeft + 1f)
        val barTop = height - PROGRESS_BOTTOM_OFFSET_PX - PROGRESS_BAR_HEIGHT_PX
        val barBottom = barTop + PROGRESS_BAR_HEIGHT_PX
        val barRadius = PROGRESS_BAR_HEIGHT_PX * 0.5f
        scratchRect.set(barLeft, barTop, barRight, barBottom)
        canvas.drawRoundRect(scratchRect, barRadius, barRadius, trackPaint)

        val fillW = (barRight - barLeft) * progress01.coerceIn(0f, 1f)
        if (fillW > 0.5f) {
            scratchRect.set(barLeft, barTop, barLeft + fillW, barBottom)
            canvas.drawRoundRect(scratchRect, barRadius, barRadius, fillPaint)
        }
    }

    private fun uploadBitmapToTexture(bitmap: Bitmap, resize: Boolean) {
        val isNewTexture = textureId == 0
        if (isNewTexture) {
            textureId = createTexture2d()
        }
        if (textureId == 0) {
            return
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        if (isNewTexture || resize) {
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        } else {
            GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    private fun createTexture2d(): Int {
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        val texId = textures[0]
        if (texId != 0) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        }
        return texId
    }

    private fun ensureInitialized(): Boolean {
        var ready = programId != 0
        if (!ready) {
            val vertexShader = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
            val fragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
            if (vertexShader != 0 && fragmentShader != 0) {
                ready = linkProgram(vertexShader, fragmentShader)
            } else {
                if (vertexShader != 0) {
                    GLES20.glDeleteShader(vertexShader)
                }
                if (fragmentShader != 0) {
                    GLES20.glDeleteShader(fragmentShader)
                }
            }
        }
        return ready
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
            VERTEX_STRIDE_BYTES,
            vertexBuffer
        )

        vertexBuffer.position(TEX_COORD_OFFSET)
        GLES20.glEnableVertexAttribArray(texCoordHandle)
        GLES20.glVertexAttribPointer(
            texCoordHandle,
            TEX_COORD_COMPONENTS,
            GLES20.GL_FLOAT,
            false,
            VERTEX_STRIDE_BYTES,
            vertexBuffer
        )
    }

    private fun linkProgram(vertexShader: Int, fragmentShader: Int): Boolean {
        val linked = GLES20.glCreateProgram()
        GLES20.glAttachShader(linked, vertexShader)
        GLES20.glAttachShader(linked, fragmentShader)
        GLES20.glLinkProgram(linked)
        GLES20.glDeleteShader(vertexShader)
        GLES20.glDeleteShader(fragmentShader)

        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(linked, GLES20.GL_LINK_STATUS, linkStatus, 0)
        val ok = linkStatus[0] != 0
        if (ok) {
            programId = linked
            positionHandle = GLES20.glGetAttribLocation(linked, "aPosition")
            texCoordHandle = GLES20.glGetAttribLocation(linked, "aTexCoord")
            resolutionHandle = GLES20.glGetUniformLocation(linked, "uResolution")
            textureHandle = GLES20.glGetUniformLocation(linked, "uTexture")
        } else {
            Log.w(TAG, "OSD program link failed: ${GLES20.glGetProgramInfoLog(linked)}")
            GLES20.glDeleteProgram(linked)
        }
        return ok
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        val ok = compiled[0] != 0
        if (!ok) {
            Log.w(TAG, "OSD shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}")
            GLES20.glDeleteShader(shader)
        }
        return if (ok) shader else 0
    }

    private companion object {
        private const val TAG = "OsdOverlayGlProgram"
        private const val POSITION_COMPONENTS = 2
        private const val TEX_COORD_COMPONENTS = 2
        private const val FLOATS_PER_VERTEX = POSITION_COMPONENTS + TEX_COORD_COMPONENTS
        private const val TEX_COORD_OFFSET = POSITION_COMPONENTS
        private const val BYTES_PER_FLOAT = 4
        private const val VERTEX_STRIDE_BYTES = FLOATS_PER_VERTEX * BYTES_PER_FLOAT
        private const val QUAD_VERTICES = 4
        private const val PROGRESS_QUANT_STEPS = 200

        private const val PILL_CORNER_RADIUS_PX = 20f
        private const val BORDER_STROKE_PX = 1.5f
        private const val TEXT_SIZE_PX = 20f
        private const val HORIZONTAL_PADDING_PX = 20f
        private const val TEXT_WITH_BAR_CENTER_Y = 0.36f
        private const val PROGRESS_BOTTOM_OFFSET_PX = 12f
        private const val PROGRESS_BAR_HEIGHT_PX = 6f

        // DESIGN.md dark-tech OKLCH tokens converted to sRGB channels.
        private val BG_OVERLAY_COLOR = Color.argb(232, 26, 34, 39)
        private val BORDER_HAIRLINE_COLOR = Color.argb(255, 29, 36, 41)
        private val TOP_EDGE_HIGHLIGHT_COLOR = Color.argb(46, 237, 241, 244)
        private val TEXT_PRIMARY_COLOR = Color.argb(255, 237, 241, 244)
        private val PROGRESS_TRACK_COLOR = Color.argb(220, 10, 16, 20)
        private val PROGRESS_FILL_COLOR = Color.argb(255, 73, 192, 188)

        private const val VERTEX_SHADER =
            """
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            uniform vec2 uResolution;
            varying vec2 vTexCoord;
            void main() {
                vec2 zeroToTwo = (aPosition / uResolution) * 2.0;
                vec2 clipSpace = zeroToTwo - 1.0;
                gl_Position = vec4(clipSpace.x, -clipSpace.y, 0.0, 1.0);
                vTexCoord = aTexCoord;
            }
            """

        private const val FRAGMENT_SHADER =
            """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform sampler2D uTexture;
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
            """
    }
}
