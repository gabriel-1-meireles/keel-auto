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
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.roundToInt

/** Immutable active subtitle cue lines rendered inside TransformSnapshot.drawnRect. */
data class SubtitleOverlayState(val lines: List<String> = emptyList()) {
    val visible: Boolean
        get() = lines.isNotEmpty()
}

/** Pure JVM-safe geometry helper keeping subtitles legible and clear of the Media HUD. */
internal object SubtitleGeometry {
    private const val WIDTH_RATIO = 0.88f
    private const val MAX_WIDTH_PX = 960f
    private const val LINE_HEIGHT_PX = 36f
    private const val VERTICAL_PADDING_PX = 20f
    private const val MAX_LINES = 3
    private const val MAX_HEIGHT_RATIO = 0.30f
    private const val BOTTOM_MARGIN_RATIO = 0.06f
    private const val MIN_MARGIN_PX = 16f
    private const val MAX_MARGIN_PX = 42f
    private const val HUD_CLEARANCE_GAP_PX = 12f
    private const val HALF = 0.5f

    fun computeBannerRect(drawnRect: ViewportRect, lineCount: Int, hudVisible: Boolean): ViewportRect {
        val drawnW = drawnRect.width()
        val drawnH = drawnRect.height()
        if (drawnW <= 0f || drawnH <= 0f || lineCount <= 0) {
            return ViewportRect(drawnRect.left, drawnRect.top, drawnRect.left, drawnRect.top)
        }
        val clampedLines = lineCount.coerceIn(1, MAX_LINES)
        val boxW = minOf(drawnW * WIDTH_RATIO, MAX_WIDTH_PX).coerceIn(1f, drawnW)
        val targetH = clampedLines * LINE_HEIGHT_PX + VERTICAL_PADDING_PX
        val boxH = minOf(targetH, drawnH * MAX_HEIGHT_RATIO).coerceIn(1f, drawnH)
        val baseMargin = (drawnH * BOTTOM_MARGIN_RATIO).coerceIn(MIN_MARGIN_PX, MAX_MARGIN_PX)
        val bottom =
            if (hudVisible) {
                val hudTop = MediaHudGeometry.computePanelRect(drawnRect).top
                (hudTop - HUD_CLEARANCE_GAP_PX).coerceIn(drawnRect.top + boxH, drawnRect.bottom)
            } else {
                val available = (drawnH - boxH).coerceAtLeast(0f)
                drawnRect.bottom - baseMargin.coerceAtMost(available)
            }
        val left = drawnRect.left + (drawnW - boxW) * HALF
        return ViewportRect(
            left = left,
            top = (bottom - boxH).coerceAtLeast(drawnRect.top),
            right = left + boxW,
            bottom = bottom
        )
    }

    fun normalizeLines(rawLines: List<String>): List<String> = rawLines
        .flatMap { it.split('\n') }
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .take(MAX_LINES)
}

/**
 * Lightweight GLES 2.0 overlay rendering cinema-style closed captions inside
 * TransformSnapshot.drawnRect on KeelGLThread with cached Canvas-backed GL_TEXTURE_2D.
 */
@Suppress("TooManyFunctions")
internal class SubtitleOverlayGlProgram {
    private data class TextureKey(val joinedText: String, val widthPx: Int, val heightPx: Int)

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
            color = BG_COLOR
        }
    private val textPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT_COLOR
            textSize = TEXT_SIZE_PX
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            setShadowLayer(SHADOW_RADIUS_PX, 0f, SHADOW_DY_PX, SHADOW_COLOR)
        }
    private val scratchRect = RectF()

    private val vertexBuffer: FloatBuffer =
        ByteBuffer
            .allocateDirect(QUAD_VERTICES * FLOATS_PER_VERTEX * BYTES_PER_FLOAT)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

    /** Draws active subtitle cues inside [snapshot].drawnRect, shifting above the Media HUD if visible. */
    fun draw(snapshot: TransformSnapshot, state: SubtitleOverlayState, hudVisible: Boolean) {
        val surfaceW = snapshot.carSurfaceWidth
        val surfaceH = snapshot.carSurfaceHeight
        val lines = SubtitleGeometry.normalizeLines(state.lines)
        val drawnW = snapshot.drawnRect.width()
        val hasViewport = surfaceW > 0 && surfaceH > 0 && drawnW > 0f
        if (lines.isEmpty() || !hasViewport) {
            return
        }
        val estimatedBoxW = minOf(drawnW * BOX_WIDTH_RATIO, MAX_BOX_WIDTH_PX).coerceIn(1f, drawnW)
        val wrapped = wrapLines(lines, (estimatedBoxW - HORIZONTAL_PADDING_PX * 2f).coerceAtLeast(1f))
        val bannerRect = SubtitleGeometry.computeBannerRect(snapshot.drawnRect, wrapped.size, hudVisible)
        val texW = bannerRect.width().roundToInt()
        val texH = bannerRect.height().roundToInt()
        if (texW <= 1 || texH <= 1 || !ensureInitialized()) {
            return
        }
        updateTextureIfNeeded(wrapped, texW, texH)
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

    private fun updateTextureIfNeeded(wrapped: List<String>, widthPx: Int, heightPx: Int) {
        val joined = wrapped.joinToString("\n")
        val key = TextureKey(joinedText = joined, widthPx = widthPx, heightPx = heightPx)
        if (cachedKey == key && textureId != 0) {
            return
        }
        val bitmap = obtainBitmap(widthPx, heightPx)
        val canvas = cachedCanvas ?: Canvas(bitmap).also { cachedCanvas = it }
        bitmap.eraseColor(Color.TRANSPARENT)

        val fontMetrics = textPaint.fontMetrics
        val lineHeight = (fontMetrics.descent - fontMetrics.ascent) + LINE_SPACING_PX
        val maxTextW = wrapped.maxOfOrNull { textPaint.measureText(it) } ?: 0f
        val pillW = (maxTextW + HORIZONTAL_PADDING_PX * 2f).coerceAtMost(widthPx.toFloat())
        val pillH = (wrapped.size * lineHeight + VERTICAL_PAD_INNER_PX).coerceAtMost(heightPx.toFloat())
        val left = (widthPx - pillW) * HALF
        val top = (heightPx - pillH) * HALF

        scratchRect.set(left, top, left + pillW, top + pillH)
        canvas.drawRoundRect(scratchRect, CORNER_RADIUS_PX, CORNER_RADIUS_PX, bgPaint)

        val blockTop = top + (pillH - wrapped.size * lineHeight) * HALF - fontMetrics.ascent
        wrapped.forEachIndexed { index, line ->
            canvas.drawText(line, widthPx * HALF, blockTop + index * lineHeight, textPaint)
        }

        uploadTexture(bitmap)
        cachedKey = key
    }

    private fun wrapLines(lines: List<String>, maxWidthPx: Float): List<String> {
        val result = mutableListOf<String>()
        for (line in lines) {
            appendWrappedLine(line, maxWidthPx, result)
        }
        return result.ifEmpty { listOf(lines.first()) }
    }

    private fun appendWrappedLine(line: String, maxWidthPx: Float, out: MutableList<String>) {
        var start = 0
        while (start < line.length && out.size < MAX_DISPLAY_LINES) {
            val count = textPaint.breakText(line, start, line.length, true, maxWidthPx, null)
            if (count <= 0) break
            val end = resolveWrapBreak(line, start, start + count)
            out += line.substring(start, end).trim()
            start = if (end < line.length && line[end] == ' ') end + 1 else end
        }
    }

    private fun resolveWrapBreak(line: String, start: Int, rawEnd: Int): Int {
        if (rawEnd >= line.length) return rawEnd
        val lastSpace = line.lastIndexOf(' ', rawEnd - 1)
        return if (lastSpace > start) lastSpace else rawEnd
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
            Log.e(TAG, "Subtitle GL program link failed: ${GLES20.glGetProgramInfoLog(program)}")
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
                Log.e(TAG, "Subtitle shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}")
                GLES20.glDeleteShader(shader)
            } else {
                result = shader
            }
        }
        return result
    }

    private companion object {
        private const val TAG = "SubtitleOverlayGl"
        private const val QUAD_VERTICES = 4
        private const val POSITION_COMPONENTS = 2
        private const val TEXCOORD_COMPONENTS = 2
        private const val FLOATS_PER_VERTEX = POSITION_COMPONENTS + TEXCOORD_COMPONENTS
        private const val BYTES_PER_FLOAT = 4
        private const val STRIDE_BYTES = FLOATS_PER_VERTEX * BYTES_PER_FLOAT
        private const val HALF = 0.5f
        private const val BOX_WIDTH_RATIO = 0.88f
        private const val MAX_BOX_WIDTH_PX = 960f
        private const val MAX_DISPLAY_LINES = 3
        private const val TEXT_SIZE_PX = 25f
        private const val LINE_SPACING_PX = 4f
        private const val HORIZONTAL_PADDING_PX = 18f
        private const val VERTICAL_PAD_INNER_PX = 14f
        private const val CORNER_RADIUS_PX = 10f
        private const val SHADOW_RADIUS_PX = 3f
        private const val SHADOW_DY_PX = 1.5f

        private val BG_COLOR = Color.argb(208, 10, 14, 22)
        private val TEXT_COLOR = Color.argb(255, 247, 249, 252)
        private val SHADOW_COLOR = Color.argb(220, 0, 0, 0)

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
