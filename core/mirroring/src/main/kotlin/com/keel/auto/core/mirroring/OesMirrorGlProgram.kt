package com.keel.auto.core.mirroring

import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.roundToInt

/**
 * GLES 2.0 external OES texture renderer that draws SurfaceTexture frames into
 * TransformSnapshot.drawnRect clipped to TransformSnapshot.visibleRect on KeelGLThread,
 * with configurable quality mode, UV crop/rotation, night filter, ambient pillarbox,
 * privacy curtain, virtual cursor reticle, tap ripple, and OSD overlays.
 */
@Suppress("TooManyFunctions")
internal class OesMirrorGlProgram {
    private class ShaderHandles(val programId: Int) {
        val positionHandle = GLES20.glGetAttribLocation(programId, "aPosition")
        val texCoordHandle = GLES20.glGetAttribLocation(programId, "aTexCoord")
        val resolutionHandle = GLES20.glGetUniformLocation(programId, "uResolution")
        val sourceSizeHandle = GLES20.glGetUniformLocation(programId, "uSourceSize")
        val drawnSizeHandle = GLES20.glGetUniformLocation(programId, "uDrawnSize")
        val texMatrixHandle = GLES20.glGetUniformLocation(programId, "uTexMatrix")
        val textureHandle = GLES20.glGetUniformLocation(programId, "uTexture")
        val nightFilterHandle = GLES20.glGetUniformLocation(programId, "uNightFilter")
        val ambientModeHandle = GLES20.glGetUniformLocation(programId, "uAmbientMode")
        val brightnessBoostHandle = GLES20.glGetUniformLocation(programId, "uBrightnessBoost")
    }

    private data class VertexBufferKey(
        val drawn: ViewportRect,
        val cropInsets: MirrorCropInsets,
        val rotation: MirrorRotation
    )

    private class QuadDrawParams(
        val handles: ShaderHandles,
        val snapshot: TransformSnapshot,
        val quadRect: ViewportRect,
        val texMatrix: FloatArray,
        val visualConfig: MirrorVisualConfig,
        val ambientMode: Float
    )

    private var balancedHandles: ShaderHandles? = null
    private var sharpHandles: ShaderHandles? = null
    private var oesTextureId = 0
    private var cachedVertexKey: VertexBufferKey? = null
    private val cursorProgram = CursorOverlayGlProgram()
    private val tapRippleProgram = TapRippleGlProgram()
    private val osdProgram = OsdOverlayGlProgram()
    private val menuPillProgram = MenuPillOverlayGlProgram()
    private val subtitleProgram = SubtitleOverlayGlProgram()
    private val mediaControlsProgram = MediaControlsOverlayGlProgram()

    private val vertexBuffer: FloatBuffer =
        ByteBuffer
            .allocateDirect(QUAD_VERTICES * FLOATS_PER_VERTEX * BYTES_PER_FLOAT)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

    /** Ensures the OES shader program for [quality] and external texture exist on the current GL context. */
    fun ensureInitialized(quality: MirrorRenderQuality = MirrorRenderQuality.BALANCED): Int {
        val handles = ensureProgram(quality) ?: return 0
        if (oesTextureId == 0) {
            oesTextureId = createOesTexture()
        }
        return if (handles.programId != 0) oesTextureId else 0
    }

    /**
     * Clears the surface if needed, renders the OES quad (or privacy curtain) with [quality] and [visualConfig],
     * and overlays [cursorOverlay], [tapRipple], and [osdOverlay].
     */
    @Suppress("LongParameterList")
    fun drawFrame(
        snapshot: TransformSnapshot,
        texMatrix: FloatArray,
        quality: MirrorRenderQuality = MirrorRenderQuality.BALANCED,
        cursorOverlay: CursorOverlayState = CursorOverlayState(),
        osdOverlay: OsdOverlayState = OsdOverlayState(),
        visualConfig: MirrorVisualConfig = MirrorVisualConfig(),
        tapRipple: TapRippleState = TapRippleState(),
        rippleProgress: Float? = null,
        menuPillOverlay: MenuPillOverlayState = MenuPillOverlayState(),
        subtitleOverlay: SubtitleOverlayState = SubtitleOverlayState(),
        mediaControlsOverlay: MediaControlsOverlayState = MediaControlsOverlayState()
    ) {
        val width = snapshot.carSurfaceWidth
        val height = snapshot.carSurfaceHeight
        if (width <= 0 || height <= 0) {
            return
        }
        if (visualConfig.privacyCurtainActive) {
            drawPrivacyCurtain(snapshot, osdOverlay, menuPillOverlay)
        } else {
            val handles = resolveDrawHandles(texMatrix, quality) ?: return
            GLES20.glViewport(0, 0, width, height)
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            GLES20.glDisable(GLES20.GL_BLEND)
            val fullCoverage = coversFullSurface(snapshot)
            if (!fullCoverage) {
                GLES20.glClearColor(CLEAR_RED, CLEAR_GREEN, CLEAR_BLUE, CLEAR_ALPHA)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            }
            if (applyVisibleScissor(snapshot)) {
                drawMirrorContent(handles, snapshot, texMatrix, visualConfig, fullCoverage)
                drawOverlays(
                    snapshot = snapshot,
                    cursorOverlay = cursorOverlay,
                    tapRipple = tapRipple,
                    rippleProgress = rippleProgress,
                    osdOverlay = osdOverlay,
                    subtitleOverlay = subtitleOverlay,
                    mediaControlsOverlay = mediaControlsOverlay
                )
                GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            }
            if (menuPillOverlay.visible) {
                menuPillProgram.draw(width, height, menuPillOverlay)
            }
        }
    }

    /** Deletes the GLES programs, overlay programs, and OES texture from the current GL context. */
    fun release() {
        if (oesTextureId != 0) {
            val textures = intArrayOf(oesTextureId)
            GLES20.glDeleteTextures(1, textures, 0)
            oesTextureId = 0
        }
        balancedHandles?.let { GLES20.glDeleteProgram(it.programId) }
        balancedHandles = null
        sharpHandles?.let { GLES20.glDeleteProgram(it.programId) }
        sharpHandles = null
        cachedVertexKey = null
        cursorProgram.release()
        tapRippleProgram.release()
        osdProgram.release()
        menuPillProgram.release()
        subtitleProgram.release()
        mediaControlsProgram.release()
    }

    private fun resolveDrawHandles(texMatrix: FloatArray, quality: MirrorRenderQuality): ShaderHandles? =
        if (texMatrix.size >= MATRIX_SIZE && ensureInitialized(quality) != 0) {
            if (quality == MirrorRenderQuality.HIGH_SHARPNESS) sharpHandles else balancedHandles
        } else {
            null
        }

    private fun drawPrivacyCurtain(
        snapshot: TransformSnapshot,
        osdOverlay: OsdOverlayState,
        menuPillOverlay: MenuPillOverlayState
    ) {
        GLES20.glViewport(0, 0, snapshot.carSurfaceWidth, snapshot.carSurfaceHeight)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glClearColor(CLEAR_RED, CLEAR_GREEN, CLEAR_BLUE, CLEAR_ALPHA)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        if (applyVisibleScissor(snapshot)) {
            val effectiveOsd =
                if (osdOverlay.visible) {
                    osdOverlay
                } else {
                    OsdOverlayState(visible = true, text = PRIVACY_CURTAIN_OSD_TEXT)
                }
            osdProgram.draw(snapshot, effectiveOsd)
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        }
        if (menuPillOverlay.visible) {
            menuPillProgram.draw(snapshot.carSurfaceWidth, snapshot.carSurfaceHeight, menuPillOverlay)
        }
    }

    private fun drawMirrorContent(
        handles: ShaderHandles,
        snapshot: TransformSnapshot,
        texMatrix: FloatArray,
        visualConfig: MirrorVisualConfig,
        fullCoverage: Boolean
    ) {
        if (visualConfig.ambientPillarboxEnabled && !fullCoverage) {
            drawAmbientPillarbox(snapshot, texMatrix, visualConfig)
        }
        bindAndDrawOesQuad(
            QuadDrawParams(handles, snapshot, snapshot.drawnRect, texMatrix, visualConfig, 0f)
        )
    }

    private fun drawAmbientPillarbox(
        snapshot: TransformSnapshot,
        texMatrix: FloatArray,
        visualConfig: MirrorVisualConfig
    ) {
        val strips = computePillarboxStrips(snapshot.visibleRect, snapshot.drawnRect)
        val ambientHandles = if (strips.isNotEmpty()) ensureProgram(MirrorRenderQuality.BALANCED) else null
        if (ambientHandles == null) {
            return
        }
        for (strip in strips) {
            if (applyRectScissor(strip, snapshot.carSurfaceWidth, snapshot.carSurfaceHeight)) {
                bindAndDrawOesQuad(
                    QuadDrawParams(ambientHandles, snapshot, snapshot.visibleRect, texMatrix, visualConfig, 1f)
                )
            }
        }
        applyVisibleScissor(snapshot)
    }

    @Suppress("LongParameterList")
    private fun drawOverlays(
        snapshot: TransformSnapshot,
        cursorOverlay: CursorOverlayState,
        tapRipple: TapRippleState,
        rippleProgress: Float?,
        osdOverlay: OsdOverlayState,
        subtitleOverlay: SubtitleOverlayState,
        mediaControlsOverlay: MediaControlsOverlayState
    ) {
        if (cursorOverlay.enabled) {
            cursorProgram.draw(snapshot, cursorOverlay)
        }
        if (rippleProgress != null) {
            tapRippleProgram.draw(snapshot, tapRipple, rippleProgress)
        }
        if (subtitleOverlay.visible) {
            subtitleProgram.draw(snapshot, subtitleOverlay, hudVisible = mediaControlsOverlay.visible)
        }
        if (mediaControlsOverlay.visible) {
            mediaControlsProgram.draw(snapshot, mediaControlsOverlay)
        }
        if (osdOverlay.visible) {
            osdProgram.draw(snapshot, osdOverlay, hudVisible = mediaControlsOverlay.visible)
        }
    }

    private fun resolveCropInsets(snapshot: TransformSnapshot, visualConfig: MirrorVisualConfig): MirrorCropInsets {
        val snapshotCrop =
            MirrorCropInsets(
                topFraction = snapshot.cropTopFraction,
                bottomFraction = snapshot.cropBottomFraction,
                leftFraction = snapshot.cropLeftFraction,
                rightFraction = snapshot.cropRightFraction
            ).sanitized()
        return if (!snapshotCrop.isZero()) snapshotCrop else visualConfig.effectiveCropInsets()
    }

    private fun resolveRotation(snapshot: TransformSnapshot, visualConfig: MirrorVisualConfig): MirrorRotation =
        if (snapshot.rotationDegrees != 0) {
            MirrorRotation.fromDegrees(snapshot.rotationDegrees)
        } else {
            visualConfig.rotation
        }

    private fun bindAndDrawOesQuad(params: QuadDrawParams) {
        val handles = params.handles
        val snapshot = params.snapshot
        GLES20.glUseProgram(handles.programId)
        GLES20.glUniform2f(
            handles.resolutionHandle,
            snapshot.carSurfaceWidth.toFloat(),
            snapshot.carSurfaceHeight.toFloat()
        )
        if (handles.sourceSizeHandle >= 0) {
            val sourceW = snapshot.phoneWidth.coerceAtLeast(1).toFloat()
            val sourceH = snapshot.phoneHeight.coerceAtLeast(1).toFloat()
            GLES20.glUniform2f(handles.sourceSizeHandle, sourceW, sourceH)
        }
        if (handles.drawnSizeHandle >= 0) {
            val drawnW = params.quadRect.width().coerceAtLeast(1f)
            val drawnH = params.quadRect.height().coerceAtLeast(1f)
            GLES20.glUniform2f(handles.drawnSizeHandle, drawnW, drawnH)
        }
        if (handles.nightFilterHandle >= 0) {
            GLES20.glUniform1f(handles.nightFilterHandle, params.visualConfig.effectiveNightFilterStrength())
        }
        if (handles.brightnessBoostHandle >= 0) {
            val boost = params.visualConfig.brightnessBoost
            GLES20.glUniform2f(handles.brightnessBoostHandle, boost.gammaInv, boost.gain)
        }
        if (handles.ambientModeHandle >= 0) {
            GLES20.glUniform1f(handles.ambientModeHandle, params.ambientMode)
        }
        GLES20.glUniformMatrix4fv(handles.texMatrixHandle, 1, false, params.texMatrix, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glUniform1i(handles.textureHandle, 0)

        val cropInsets = resolveCropInsets(snapshot, params.visualConfig)
        val rotation = resolveRotation(snapshot, params.visualConfig)
        bindQuadVertices(handles, params.quadRect, cropInsets, rotation)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)

        GLES20.glDisableVertexAttribArray(handles.positionHandle)
        GLES20.glDisableVertexAttribArray(handles.texCoordHandle)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    private fun ensureProgram(quality: MirrorRenderQuality): ShaderHandles? {
        var handles = if (quality == MirrorRenderQuality.HIGH_SHARPNESS) sharpHandles else balancedHandles
        if (handles == null) {
            val vertexSource =
                if (quality == MirrorRenderQuality.HIGH_SHARPNESS) SHARP_VERTEX_SHADER else BALANCED_VERTEX_SHADER
            val fragmentSource =
                if (quality == MirrorRenderQuality.HIGH_SHARPNESS) SHARP_FRAGMENT_SHADER else BALANCED_FRAGMENT_SHADER
            handles = buildProgram(vertexSource, fragmentSource)
            if (handles != null) {
                when (quality) {
                    MirrorRenderQuality.BALANCED -> balancedHandles = handles
                    MirrorRenderQuality.HIGH_SHARPNESS -> sharpHandles = handles
                }
            }
        }
        return handles
    }

    private fun coversFullSurface(snapshot: TransformSnapshot): Boolean {
        val width = snapshot.carSurfaceWidth
        val height = snapshot.carSurfaceHeight
        val visible = snapshot.visibleRect
        val drawn = snapshot.drawnRect
        val visibleCovers =
            visible.left <= FULL_COVERAGE_EPSILON &&
                visible.top <= FULL_COVERAGE_EPSILON &&
                visible.right >= width - FULL_COVERAGE_EPSILON &&
                visible.bottom >= height - FULL_COVERAGE_EPSILON
        val drawnCovers =
            drawn.left <= FULL_COVERAGE_EPSILON &&
                drawn.top <= FULL_COVERAGE_EPSILON &&
                drawn.right >= width - FULL_COVERAGE_EPSILON &&
                drawn.bottom >= height - FULL_COVERAGE_EPSILON
        return visibleCovers && drawnCovers
    }

    private fun applyVisibleScissor(snapshot: TransformSnapshot): Boolean =
        applyRectScissor(snapshot.visibleRect, snapshot.carSurfaceWidth, snapshot.carSurfaceHeight)

    private fun applyRectScissor(rect: ViewportRect, surfaceWidth: Int, surfaceHeight: Int): Boolean {
        val leftPx = rect.left.roundToInt().coerceIn(0, surfaceWidth)
        val rightPx = rect.right.roundToInt().coerceIn(leftPx, surfaceWidth)
        val topPx = rect.top.roundToInt().coerceIn(0, surfaceHeight)
        val bottomPx = rect.bottom.roundToInt().coerceIn(topPx, surfaceHeight)
        val scissorW = rightPx - leftPx
        val scissorH = bottomPx - topPx
        val scissorY = surfaceHeight - bottomPx
        if (scissorW <= 0 || scissorH <= 0) {
            return false
        }
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
        GLES20.glScissor(leftPx, scissorY, scissorW, scissorH)
        return true
    }

    internal fun updateVertexBufferIfNeeded(
        drawn: ViewportRect,
        cropInsets: MirrorCropInsets = MirrorCropInsets.NONE,
        rotation: MirrorRotation = MirrorRotation.DEG_0
    ): Boolean {
        val safeCrop = cropInsets.sanitized()
        val key = VertexBufferKey(drawn, safeCrop, rotation)
        if (cachedVertexKey == key) {
            return false
        }
        val uMin = safeCrop.leftFraction
        val uMax = 1f - safeCrop.rightFraction
        val vTop = 1f - safeCrop.topFraction
        val vBottom = safeCrop.bottomFraction
        val uv = computeRotatedTexCoords(uMin, uMax, vTop, vBottom, rotation)

        vertexBuffer.clear()
        vertexBuffer.put(drawn.left).put(drawn.top).put(uv[0]).put(uv[1])
        vertexBuffer.put(drawn.right).put(drawn.top).put(uv[2]).put(uv[3])
        vertexBuffer.put(drawn.left).put(drawn.bottom).put(uv[4]).put(uv[5])
        vertexBuffer.put(drawn.right).put(drawn.bottom).put(uv[6]).put(uv[7])
        cachedVertexKey = key
        return true
    }

    private fun computeRotatedTexCoords(
        uMin: Float,
        uMax: Float,
        vTop: Float,
        vBottom: Float,
        rotation: MirrorRotation
    ): FloatArray = when (rotation) {
        MirrorRotation.DEG_0 -> floatArrayOf(uMin, vTop, uMax, vTop, uMin, vBottom, uMax, vBottom)
        MirrorRotation.DEG_90 -> floatArrayOf(uMin, vBottom, uMin, vTop, uMax, vBottom, uMax, vTop)
        MirrorRotation.DEG_180 -> floatArrayOf(uMax, vBottom, uMin, vBottom, uMax, vTop, uMin, vTop)
        MirrorRotation.DEG_270 -> floatArrayOf(uMax, vTop, uMax, vBottom, uMin, vTop, uMin, vBottom)
    }

    private fun bindQuadVertices(
        handles: ShaderHandles,
        drawn: ViewportRect,
        cropInsets: MirrorCropInsets,
        rotation: MirrorRotation
    ) {
        updateVertexBufferIfNeeded(drawn, cropInsets, rotation)

        vertexBuffer.position(0)
        GLES20.glEnableVertexAttribArray(handles.positionHandle)
        GLES20.glVertexAttribPointer(
            handles.positionHandle,
            POSITION_COMPONENTS,
            GLES20.GL_FLOAT,
            false,
            VERTEX_STRIDE_BYTES,
            vertexBuffer
        )

        vertexBuffer.position(TEX_COORD_OFFSET)
        GLES20.glEnableVertexAttribArray(handles.texCoordHandle)
        GLES20.glVertexAttribPointer(
            handles.texCoordHandle,
            TEX_COORD_COMPONENTS,
            GLES20.GL_FLOAT,
            false,
            VERTEX_STRIDE_BYTES,
            vertexBuffer
        )
    }

    private fun createOesTexture(): Int {
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        val texId = textures[0]
        if (texId != 0) {
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MIN_FILTER,
                GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MAG_FILTER,
                GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_S,
                GLES20.GL_CLAMP_TO_EDGE
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_T,
                GLES20.GL_CLAMP_TO_EDGE
            )
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
        }
        return texId
    }

    private fun buildProgram(vertexSource: String, fragmentSource: String): ShaderHandles? {
        val vertexShader = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        if (vertexShader == 0 || fragmentShader == 0) {
            if (vertexShader != 0) {
                GLES20.glDeleteShader(vertexShader)
            }
            if (fragmentShader != 0) {
                GLES20.glDeleteShader(fragmentShader)
            }
            return null
        }
        return linkProgram(vertexShader, fragmentShader)
    }

    private fun linkProgram(vertexShader: Int, fragmentShader: Int): ShaderHandles? {
        val linked = GLES20.glCreateProgram()
        GLES20.glAttachShader(linked, vertexShader)
        GLES20.glAttachShader(linked, fragmentShader)
        GLES20.glLinkProgram(linked)
        GLES20.glDeleteShader(vertexShader)
        GLES20.glDeleteShader(fragmentShader)

        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(linked, GLES20.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            Log.w(TAG, "Program link failed: ${GLES20.glGetProgramInfoLog(linked)}")
            GLES20.glDeleteProgram(linked)
            return null
        }
        return ShaderHandles(programId = linked)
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

    internal companion object {
        private const val TAG = "OesMirrorGlProgram"
        private const val POSITION_COMPONENTS = 2
        private const val TEX_COORD_COMPONENTS = 2
        private const val FLOATS_PER_VERTEX = POSITION_COMPONENTS + TEX_COORD_COMPONENTS
        private const val TEX_COORD_OFFSET = POSITION_COMPONENTS
        private const val BYTES_PER_FLOAT = 4
        private const val VERTEX_STRIDE_BYTES = FLOATS_PER_VERTEX * BYTES_PER_FLOAT
        private const val QUAD_VERTICES = 4
        private const val MATRIX_SIZE = 16

        private const val CLEAR_RED = 0.04f
        private const val CLEAR_GREEN = 0.05f
        private const val CLEAR_BLUE = 0.07f
        private const val CLEAR_ALPHA = 1.0f
        private const val FULL_COVERAGE_EPSILON = 0.01f
        private const val STRIP_EPSILON = 0.5f
        internal const val PRIVACY_CURTAIN_OSD_TEXT = "Privacidade ativa — imagem oculta"

        /** Computes non-overlapping exposed pillarbox/letterbox strips around [drawn] inside [visible]. */
        internal fun computePillarboxStrips(visible: ViewportRect, drawn: ViewportRect): List<ViewportRect> {
            if (visible.width() <= STRIP_EPSILON || visible.height() <= STRIP_EPSILON) {
                return emptyList()
            }
            val clampedLeft = drawn.left.coerceIn(visible.left, visible.right)
            val clampedRight = drawn.right.coerceIn(clampedLeft, visible.right)
            val clampedTop = drawn.top.coerceIn(visible.top, visible.bottom)
            val clampedBottom = drawn.bottom.coerceIn(clampedTop, visible.bottom)
            val strips = ArrayList<ViewportRect>(QUAD_VERTICES)
            if (clampedLeft - visible.left > STRIP_EPSILON) {
                strips.add(ViewportRect(visible.left, visible.top, clampedLeft, visible.bottom))
            }
            if (visible.right - clampedRight > STRIP_EPSILON) {
                strips.add(ViewportRect(clampedRight, visible.top, visible.right, visible.bottom))
            }
            val centerWidth = clampedRight - clampedLeft
            if (centerWidth > STRIP_EPSILON) {
                if (clampedTop - visible.top > STRIP_EPSILON) {
                    strips.add(ViewportRect(clampedLeft, visible.top, clampedRight, clampedTop))
                }
                if (visible.bottom - clampedBottom > STRIP_EPSILON) {
                    strips.add(ViewportRect(clampedLeft, clampedBottom, clampedRight, visible.bottom))
                }
            }
            return strips
        }

        private const val BALANCED_VERTEX_SHADER =
            """
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            uniform vec2 uResolution;
            uniform mat4 uTexMatrix;
            varying vec2 vTexCoord;
            void main() {
                vec2 zeroToTwo = (aPosition / uResolution) * 2.0;
                vec2 clipSpace = zeroToTwo - 1.0;
                gl_Position = vec4(clipSpace.x, -clipSpace.y, 0.0, 1.0);
                vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
            """

        internal const val BALANCED_FRAGMENT_SHADER =
            """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uTexture;
            uniform float uNightFilter;
            uniform float uAmbientMode;
            uniform vec2 uBrightnessBoost;
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            varying highp vec2 vTexCoord;
            #else
            varying vec2 vTexCoord;
            #endif
            void main() {
                vec3 color;
                if (uAmbientMode > 0.5) {
                    vec2 offset = vec2(0.018, 0.018);
                    vec3 s1 = texture2D(uTexture, vTexCoord + vec2(offset.x, offset.y)).rgb;
                    vec3 s2 = texture2D(uTexture, vTexCoord + vec2(-offset.x, offset.y)).rgb;
                    vec3 s3 = texture2D(uTexture, vTexCoord + vec2(offset.x, -offset.y)).rgb;
                    vec3 s4 = texture2D(uTexture, vTexCoord + vec2(-offset.x, -offset.y)).rgb;
                    color = (s1 + s2 + s3 + s4) * 0.25 * 0.18;
                } else {
                    color = texture2D(uTexture, vTexCoord).rgb;
                }
                if (uAmbientMode < 0.5 && (uBrightnessBoost.x < 0.999 || uBrightnessBoost.y > 1.001)) {
                    vec3 lifted = pow(max(color, vec3(0.0001)), vec3(uBrightnessBoost.x)) * uBrightnessBoost.y;
                    color = clamp(lifted * min(color * 255.0, vec3(1.0)), 0.0, 1.0);
                }
                if (uNightFilter > 0.5) {
                    color = color * 0.80 * vec3(1.0, 0.92, 0.80);
                }
                gl_FragColor = vec4(color, 1.0);
            }
            """

        private const val SHARP_VERTEX_SHADER =
            """
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            uniform vec2 uResolution;
            uniform vec2 uSourceSize;
            uniform vec2 uDrawnSize;
            uniform mat4 uTexMatrix;
            varying vec2 vTexCoord;
            varying vec2 vDstStepX;
            varying vec2 vDstStepY;
            varying vec2 vSrcStepX;
            varying vec2 vSrcStepY;
            varying float vMinScale;
            void main() {
                vec2 zeroToTwo = (aPosition / uResolution) * 2.0;
                vec2 clipSpace = zeroToTwo - 1.0;
                gl_Position = vec4(clipSpace.x, -clipSpace.y, 0.0, 1.0);
                vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
                vec2 safeSource = max(uSourceSize, vec2(1.0));
                vec2 scaleRatio = uDrawnSize / safeSource;
                vMinScale = min(scaleRatio.x, scaleRatio.y);
                vec2 invDrawn = 1.0 / max(uDrawnSize, vec2(1.0));
                vec2 invSource = 1.0 / safeSource;
                vDstStepX = (uTexMatrix * vec4(invDrawn.x, 0.0, 0.0, 0.0)).xy;
                vDstStepY = (uTexMatrix * vec4(0.0, invDrawn.y, 0.0, 0.0)).xy;
                vSrcStepX = (uTexMatrix * vec4(invSource.x, 0.0, 0.0, 0.0)).xy;
                vSrcStepY = (uTexMatrix * vec4(0.0, invSource.y, 0.0, 0.0)).xy;
            }
            """

        internal const val SHARP_FRAGMENT_SHADER =
            """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uTexture;
            uniform float uNightFilter;
            uniform vec2 uBrightnessBoost;
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            varying highp vec2 vTexCoord;
            varying highp vec2 vDstStepX;
            varying highp vec2 vDstStepY;
            varying highp vec2 vSrcStepX;
            varying highp vec2 vSrcStepY;
            #else
            varying vec2 vTexCoord;
            varying vec2 vDstStepX;
            varying vec2 vDstStepY;
            varying vec2 vSrcStepX;
            varying vec2 vSrcStepY;
            #endif
            varying float vMinScale;
            const vec3 LUMA_WEIGHTS = vec3(0.299, 0.587, 0.114);
            void main() {
                vec3 color;
                if (vMinScale < 0.85) {
                    vec3 center = texture2D(uTexture, vTexCoord).rgb;
                    vec2 o1 = vDstStepX * 0.5 + vDstStepY * 0.25;
                    vec2 o2 = vDstStepX * -0.25 + vDstStepY * 0.5;
                    vec3 s1 = texture2D(uTexture, vTexCoord + o1).rgb;
                    vec3 s2 = texture2D(uTexture, vTexCoord - o1).rgb;
                    vec3 s3 = texture2D(uTexture, vTexCoord + o2).rgb;
                    vec3 s4 = texture2D(uTexture, vTexCoord - o2).rgb;
                    vec3 surround = (s1 + s2 + s3 + s4) * 0.25;
                    float lCenter = dot(center, LUMA_WEIGHTS);
                    float l1 = dot(s1, LUMA_WEIGHTS);
                    float l2 = dot(s2, LUMA_WEIGHTS);
                    float l3 = dot(s3, LUMA_WEIGHTS);
                    float l4 = dot(s4, LUMA_WEIGHTS);
                    float lMin = min(lCenter, min(min(l1, l2), min(l3, l4)));
                    float lMax = max(lCenter, max(max(l1, l2), max(l3, l4)));
                    float contrast = smoothstep(0.02, 0.18, lMax - lMin);
                    vec3 base = mix(center, surround, 0.25);
                    color = clamp(base + (0.42 * contrast) * (center - surround), 0.0, 1.0);
                } else {
                    vec3 center = texture2D(uTexture, vTexCoord).rgb;
                    vec2 sx = vSrcStepX * 0.75;
                    vec2 sy = vSrcStepY * 0.75;
                    vec3 n = texture2D(uTexture, vTexCoord + sy).rgb;
                    vec3 s = texture2D(uTexture, vTexCoord - sy).rgb;
                    vec3 e = texture2D(uTexture, vTexCoord + sx).rgb;
                    vec3 w = texture2D(uTexture, vTexCoord - sx).rgb;
                    vec3 crossAvg = (n + s + e + w) * 0.25;
                    color = clamp(center + 0.12 * (center - crossAvg), 0.0, 1.0);
                }
                if (uBrightnessBoost.x < 0.999 || uBrightnessBoost.y > 1.001) {
                    vec3 lifted = pow(max(color, vec3(0.0001)), vec3(uBrightnessBoost.x)) * uBrightnessBoost.y;
                    color = clamp(lifted * min(color * 255.0, vec3(1.0)), 0.0, 1.0);
                }
                if (uNightFilter > 0.5) {
                    color = color * 0.80 * vec3(1.0, 0.92, 0.80);
                }
                gl_FragColor = vec4(color, 1.0);
            }
            """
    }
}
