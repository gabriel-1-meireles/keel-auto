package com.keel.auto.core.mirroring

import android.opengl.GLES20
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * GLES 2.0 overlay program that draws an anti-aliased expanding cyan ring at the normalized
 * touch position inside TransformSnapshot.drawnRect on KeelGLThread.
 */
internal class TapRippleGlProgram {
    private var programId = 0
    private var positionHandle = -1
    private var localCoordHandle = -1
    private var resolutionHandle = -1
    private var radiusPxHandle = -1
    private var alphaHandle = -1

    private val vertexBuffer: FloatBuffer =
        ByteBuffer
            .allocateDirect(QUAD_VERTICES * FLOATS_PER_VERTEX * BYTES_PER_FLOAT)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

    /** Draws an expanding cyan tap ripple over [snapshot] for [progress] in `0f..1f`. */
    fun draw(snapshot: TransformSnapshot, ripple: TapRippleState, progress: Float) {
        val width = snapshot.carSurfaceWidth
        val height = snapshot.carSurfaceHeight
        val drawn = snapshot.drawnRect
        val hasTarget = width > 0 && height > 0 && drawn.width() > 0f && drawn.height() > 0f
        val validProgress = progress.isFinite() && progress in 0f..1f
        if (!ripple.active || !hasTarget || !validProgress) {
            return
        }
        if (!ensureInitialized()) {
            return
        }

        val clampedProgress = progress.coerceIn(0f, 1f)
        val radiusPx = MIN_RADIUS_PX + (MAX_RADIUS_PX - MIN_RADIUS_PX) * clampedProgress
        val alpha = (1f - clampedProgress).coerceIn(0f, 1f)
        val cx = drawn.left + ripple.normX.coerceIn(0f, 1f) * drawn.width()
        val cy = drawn.top + ripple.normY.coerceIn(0f, 1f) * drawn.height()

        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glUseProgram(programId)
        GLES20.glUniform2f(resolutionHandle, width.toFloat(), height.toFloat())
        GLES20.glUniform1f(radiusPxHandle, radiusPx)
        GLES20.glUniform1f(alphaHandle, alpha)

        bindQuadVertices(cx, cy, radiusPx)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)

        GLES20.glDisableVertexAttribArray(positionHandle)
        GLES20.glDisableVertexAttribArray(localCoordHandle)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    /** Deletes the tap ripple GL program from the current GL context. */
    fun release() {
        if (programId != 0) {
            GLES20.glDeleteProgram(programId)
            programId = 0
        }
        positionHandle = -1
        localCoordHandle = -1
        resolutionHandle = -1
        radiusPxHandle = -1
        alphaHandle = -1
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

    private fun bindQuadVertices(cx: Float, cy: Float, radiusPx: Float) {
        vertexBuffer.clear()
        vertexBuffer.put(cx - radiusPx).put(cy - radiusPx).put(-1f).put(-1f)
        vertexBuffer.put(cx + radiusPx).put(cy - radiusPx).put(1f).put(-1f)
        vertexBuffer.put(cx - radiusPx).put(cy + radiusPx).put(-1f).put(1f)
        vertexBuffer.put(cx + radiusPx).put(cy + radiusPx).put(1f).put(1f)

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

        vertexBuffer.position(LOCAL_COORD_OFFSET)
        GLES20.glEnableVertexAttribArray(localCoordHandle)
        GLES20.glVertexAttribPointer(
            localCoordHandle,
            LOCAL_COORD_COMPONENTS,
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
            localCoordHandle = GLES20.glGetAttribLocation(linked, "aLocalCoord")
            resolutionHandle = GLES20.glGetUniformLocation(linked, "uResolution")
            radiusPxHandle = GLES20.glGetUniformLocation(linked, "uRadiusPx")
            alphaHandle = GLES20.glGetUniformLocation(linked, "uAlpha")
        } else {
            Log.w(TAG, "Tap ripple program link failed: ${GLES20.glGetProgramInfoLog(linked)}")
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
            Log.w(TAG, "Tap ripple shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}")
            GLES20.glDeleteShader(shader)
        }
        return if (ok) shader else 0
    }

    private companion object {
        private const val TAG = "TapRippleGlProgram"
        private const val POSITION_COMPONENTS = 2
        private const val LOCAL_COORD_COMPONENTS = 2
        private const val FLOATS_PER_VERTEX = POSITION_COMPONENTS + LOCAL_COORD_COMPONENTS
        private const val LOCAL_COORD_OFFSET = POSITION_COMPONENTS
        private const val BYTES_PER_FLOAT = 4
        private const val VERTEX_STRIDE_BYTES = FLOATS_PER_VERTEX * BYTES_PER_FLOAT
        private const val QUAD_VERTICES = 4
        private const val MIN_RADIUS_PX = 10f
        private const val MAX_RADIUS_PX = 44f

        private const val VERTEX_SHADER =
            """
            attribute vec2 aPosition;
            attribute vec2 aLocalCoord;
            uniform vec2 uResolution;
            varying vec2 vLocal;
            void main() {
                vec2 zeroToTwo = (aPosition / uResolution) * 2.0;
                vec2 clipSpace = zeroToTwo - 1.0;
                gl_Position = vec4(clipSpace.x, -clipSpace.y, 0.0, 1.0);
                vLocal = aLocalCoord;
            }
            """

        private const val FRAGMENT_SHADER =
            """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform float uRadiusPx;
            uniform float uAlpha;
            varying vec2 vLocal;
            void main() {
                float dist = length(vLocal);
                if (dist > 1.0) {
                    discard;
                }
                float aa = max(1.5 / max(uRadiusPx, 1.0), 0.02);
                float strokeWidth = max(3.2 / max(uRadiusPx, 1.0), 0.12);
                float inner = max(0.0, 1.0 - strokeWidth);
                float ring = smoothstep(inner - aa, inner + aa, dist) *
                             (1.0 - smoothstep(1.0 - aa, 1.0, dist));
                float fill = (1.0 - smoothstep(0.0, 1.0, dist)) * 0.14;
                float outAlpha = clamp((ring * 0.94 + fill) * uAlpha, 0.0, 1.0);
                if (outAlpha <= 0.01) {
                    discard;
                }
                vec3 cyan = vec3(0.18, 0.86, 0.96);
                gl_FragColor = vec4(cyan, outAlpha);
            }
            """
    }
}
