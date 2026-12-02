package com.keel.auto.core.mirroring

import android.opengl.GLES20
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.roundToInt

internal data class InteractionPulse(val x: Float, val y: Float, val ageFraction: Float)

private data class RgbaColor(val r: Float, val g: Float, val b: Float, val a: Float)

/**
 * GLES 2.0 2D geometry renderer for the Keel dark-tech animated test pattern on KeelGLThread.
 */
internal class TestPatternGlProgram {
    private var programId = 0
    private var positionHandle = -1
    private var resolutionHandle = -1
    private var colorHandle = -1

    private val vertexBuffer: FloatBuffer =
        ByteBuffer
            .allocateDirect(MAX_VERTICES * FLOATS_PER_VERTEX * BYTES_PER_FLOAT)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

    fun ensureInitialized(): Boolean {
        if (programId != 0) {
            return true
        }
        val vertexShader = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        var linkedOk = false
        if (vertexShader != 0 && fragmentShader != 0) {
            linkedOk = linkProgram(vertexShader, fragmentShader)
        } else {
            if (vertexShader != 0) {
                GLES20.glDeleteShader(vertexShader)
            }
            if (fragmentShader != 0) {
                GLES20.glDeleteShader(fragmentShader)
            }
        }
        return linkedOk
    }

    fun drawFrame(snapshot: TransformSnapshot, phase: Float, pulse: InteractionPulse?) {
        val width = snapshot.carSurfaceWidth
        val height = snapshot.carSurfaceHeight
        if (ensureInitialized() && width > 0 && height > 0) {
            GLES20.glViewport(0, 0, width, height)
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glClearColor(BG_SUNKEN.r, BG_SUNKEN.g, BG_SUNKEN.b, BG_SUNKEN.a)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

            GLES20.glUseProgram(programId)
            GLES20.glUniform2f(resolutionHandle, width.toFloat(), height.toFloat())
            GLES20.glEnableVertexAttribArray(positionHandle)

            drawRectFill(snapshot.visibleRect, BG_CANVAS)
            drawClippedPattern(snapshot, phase)
            drawRectOutline(snapshot.visibleRect, VISIBLE_BORDER_PX, VISIBLE_BORDER_COLOR)
            if (pulse != null) {
                drawPulseMarker(pulse)
            }

            GLES20.glDisableVertexAttribArray(positionHandle)
        }
    }

    fun release() {
        if (programId != 0) {
            GLES20.glDeleteProgram(programId)
            programId = 0
        }
        positionHandle = -1
        resolutionHandle = -1
        colorHandle = -1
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
            resolutionHandle = GLES20.glGetUniformLocation(linked, "uResolution")
            colorHandle = GLES20.glGetUniformLocation(linked, "uColor")
        } else {
            Log.w(TAG, "Program link failed: ${GLES20.glGetProgramInfoLog(linked)}")
            GLES20.glDeleteProgram(linked)
        }
        return ok
    }

    private fun drawClippedPattern(snapshot: TransformSnapshot, phase: Float) {
        val visible = snapshot.visibleRect
        val scissorX = visible.left.roundToInt().coerceIn(0, snapshot.carSurfaceWidth)
        val scissorW = (visible.right - visible.left).roundToInt().coerceAtLeast(0)
        val scissorH = (visible.bottom - visible.top).roundToInt().coerceAtLeast(0)
        val scissorY = (snapshot.carSurfaceHeight - visible.bottom.roundToInt()).coerceIn(0, snapshot.carSurfaceHeight)

        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
        GLES20.glScissor(scissorX, scissorY, scissorW, scissorH)

        val drawn = snapshot.drawnRect
        drawRectFill(drawn, BG_SURFACE)
        drawGrid(drawn)
        drawCrosshairAndDiagonals(drawn)
        drawAnimatedSweep(drawn, phase)
        drawRectOutline(drawn, DRAWN_BORDER_PX, borderColorForMode(snapshot.scaleMode))

        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
    }

    private fun drawGrid(rect: ViewportRect) {
        val w = rect.width()
        val h = rect.height()
        if (w > 0f && h > 0f) {
            for (col in 1 until GRID_COLUMNS) {
                val x = rect.left + (w * col) / GRID_COLUMNS
                drawLine(x, rect.top, x, rect.bottom, GRID_LINE_COLOR)
            }
            for (row in 1 until GRID_ROWS) {
                val y = rect.top + (h * row) / GRID_ROWS
                drawLine(rect.left, y, rect.right, y, GRID_LINE_COLOR)
            }
        }
    }

    private fun drawCrosshairAndDiagonals(rect: ViewportRect) {
        val cx = (rect.left + rect.right) * HALF
        val cy = (rect.top + rect.bottom) * HALF
        drawLine(rect.left, cy, rect.right, cy, CENTER_AXIS_COLOR)
        drawLine(cx, rect.top, cx, rect.bottom, CENTER_AXIS_COLOR)
        drawLine(rect.left, rect.top, rect.right, rect.bottom, DIAGONAL_COLOR)
        drawLine(rect.right, rect.top, rect.left, rect.bottom, DIAGONAL_COLOR)
    }

    private fun drawAnimatedSweep(rect: ViewportRect, phase: Float) {
        val h = rect.height()
        val w = rect.width()
        if (h > 0f && w > 0f) {
            val y = rect.top + h * phase
            val barRect =
                ViewportRect(
                    left = rect.left,
                    top = y - SWEEP_HALF_THICKNESS_PX,
                    right = rect.right,
                    bottom = y + SWEEP_HALF_THICKNESS_PX
                )
            drawRectFill(barRect, ACCENT_CYAN_SOFT)

            val x = rect.left + w * phase
            val markerSize = CENTER_MARKER_RADIUS_PX
            val markerRect =
                ViewportRect(
                    left = x - markerSize,
                    top = y - markerSize,
                    right = x + markerSize,
                    bottom = y + markerSize
                )
            drawRectFill(markerRect, ACCENT_CYAN)
        }
    }

    private fun drawPulseMarker(pulse: InteractionPulse) {
        val alpha = (1f - pulse.ageFraction).coerceIn(0f, 1f)
        if (alpha > 0f) {
            val radius = PULSE_BASE_RADIUS_PX + PULSE_EXPAND_PX * pulse.ageFraction
            val pulseColor = RgbaColor(ACCENT_CYAN.r, ACCENT_CYAN.g, ACCENT_CYAN.b, alpha)
            val outerRect =
                ViewportRect(
                    left = pulse.x - radius,
                    top = pulse.y - radius,
                    right = pulse.x + radius,
                    bottom = pulse.y + radius
                )
            drawRectOutline(outerRect, PULSE_BORDER_PX, pulseColor)
            drawLine(pulse.x - radius, pulse.y, pulse.x + radius, pulse.y, pulseColor)
            drawLine(pulse.x, pulse.y - radius, pulse.x, pulse.y + radius, pulseColor)
        }
    }

    private fun drawRectOutline(rect: ViewportRect, thickness: Float, color: RgbaColor) {
        drawRectFill(ViewportRect(rect.left, rect.top, rect.right, rect.top + thickness), color)
        drawRectFill(ViewportRect(rect.left, rect.bottom - thickness, rect.right, rect.bottom), color)
        drawRectFill(ViewportRect(rect.left, rect.top, rect.left + thickness, rect.bottom), color)
        drawRectFill(ViewportRect(rect.right - thickness, rect.top, rect.right, rect.bottom), color)
    }

    private fun drawRectFill(rect: ViewportRect, color: RgbaColor) {
        vertexBuffer.clear()
        vertexBuffer.put(rect.left).put(rect.top)
        vertexBuffer.put(rect.right).put(rect.top)
        vertexBuffer.put(rect.left).put(rect.bottom)
        vertexBuffer.put(rect.right).put(rect.bottom)
        vertexBuffer.position(0)

        GLES20.glUniform4f(colorHandle, color.r, color.g, color.b, color.a)
        GLES20.glVertexAttribPointer(positionHandle, FLOATS_PER_VERTEX, GLES20.GL_FLOAT, false, 0, vertexBuffer)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)
    }

    private fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float, color: RgbaColor) {
        vertexBuffer.clear()
        vertexBuffer.put(x1).put(y1)
        vertexBuffer.put(x2).put(y2)
        vertexBuffer.position(0)

        GLES20.glUniform4f(colorHandle, color.r, color.g, color.b, color.a)
        GLES20.glVertexAttribPointer(positionHandle, FLOATS_PER_VERTEX, GLES20.GL_FLOAT, false, 0, vertexBuffer)
        GLES20.glDrawArrays(GLES20.GL_LINES, 0, LINE_VERTICES)
    }

    private fun borderColorForMode(scaleMode: ScaleMode): RgbaColor = when (scaleMode) {
        ScaleMode.FIT -> ACCENT_CYAN
        ScaleMode.FILL -> STATUS_EMERALD
        ScaleMode.CROP -> STATUS_AMBER
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        val ok = compiled[0] != 0
        if (!ok) {
            Log.w(TAG, "Shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}")
            GLES20.glDeleteShader(shader)
        }
        return if (ok) shader else 0
    }

    private companion object {
        private const val TAG = "TestPatternGlProgram"
        private const val FLOATS_PER_VERTEX = 2
        private const val BYTES_PER_FLOAT = 4
        private const val MAX_VERTICES = 4
        private const val QUAD_VERTICES = 4
        private const val LINE_VERTICES = 2
        private const val HALF = 0.5f

        private const val GRID_COLUMNS = 8
        private const val GRID_ROWS = 12
        private const val VISIBLE_BORDER_PX = 2.5f
        private const val DRAWN_BORDER_PX = 4.0f
        private const val SWEEP_HALF_THICKNESS_PX = 2.0f
        private const val CENTER_MARKER_RADIUS_PX = 6.0f
        private const val PULSE_BASE_RADIUS_PX = 16.0f
        private const val PULSE_EXPAND_PX = 36.0f
        private const val PULSE_BORDER_PX = 3.0f

        private val BG_SUNKEN = RgbaColor(0.071f, 0.082f, 0.106f, 1.0f)
        private val BG_CANVAS = RgbaColor(0.086f, 0.102f, 0.133f, 1.0f)
        private val BG_SURFACE = RgbaColor(0.118f, 0.141f, 0.188f, 1.0f)
        private val GRID_LINE_COLOR = RgbaColor(0.220f, 0.260f, 0.330f, 0.85f)
        private val CENTER_AXIS_COLOR = RgbaColor(0.350f, 0.430f, 0.540f, 0.90f)
        private val DIAGONAL_COLOR = RgbaColor(0.260f, 0.310f, 0.400f, 0.55f)
        private val VISIBLE_BORDER_COLOR = RgbaColor(0.750f, 0.820f, 0.900f, 0.90f)
        private val ACCENT_CYAN = RgbaColor(0.220f, 0.780f, 0.850f, 1.0f)
        private val ACCENT_CYAN_SOFT = RgbaColor(0.220f, 0.780f, 0.850f, 0.38f)
        private val STATUS_EMERALD = RgbaColor(0.180f, 0.620f, 0.420f, 1.0f)
        private val STATUS_AMBER = RgbaColor(0.830f, 0.590f, 0.210f, 1.0f)

        private const val VERTEX_SHADER =
            """
            attribute vec2 aPosition;
            uniform vec2 uResolution;
            void main() {
                vec2 zeroToTwo = (aPosition / uResolution) * 2.0;
                vec2 clipSpace = zeroToTwo - 1.0;
                gl_Position = vec4(clipSpace.x, -clipSpace.y, 0.0, 1.0);
            }
            """

        private const val FRAGMENT_SHADER =
            """
            precision mediump float;
            uniform vec4 uColor;
            void main() {
                gl_FragColor = uColor;
            }
            """
    }
}
