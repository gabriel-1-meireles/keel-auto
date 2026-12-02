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

/** Immutable corner "Menu" pill state rendered on CarSurface while Android Auto bars are auto-hidden. */
internal data class MenuPillOverlayState(
    val visible: Boolean = false,
    val pillRect: ViewportRect = ViewportRect(0f, 0f, 0f, 0f),
    val hitRect: ViewportRect = ViewportRect(0f, 0f, 0f, 0f)
)

/** Geometry inputs for placing the CarSurface "Menu" pill across full-screen, safe-area, and Coolwalk split layouts. */
internal data class MenuPillLayoutInput(
    val surfaceWidth: Int,
    val surfaceHeight: Int,
    val viewportMode: MirrorViewportMode,
    val barsHidden: Boolean,
    val stableRect: ViewportRect?,
    val panelRect: ViewportRect? = null
)

/** Pure JVM-safe geometry and bar-visibility helper for the subtle CarSurface Menu pill. */
internal object MenuPillGeometry {
    private const val BAR_INSET_THRESHOLD_PX = 8f
    private const val PILL_WIDTH_PX = 108f
    private const val PILL_HEIGHT_PX = 42f
    private const val MAX_WIDTH_RATIO = 0.28f
    private const val MAX_HEIGHT_RATIO = 0.16f
    private const val EDGE_MARGIN_PX = 16f
    private const val HIT_PADDING_PX = 14f
    private const val MIN_SAFE_MARGIN_HEIGHT_PX = 48f
    private const val MIN_SAFE_MARGIN_WIDTH_PX = 96f
    private const val HALF = 0.5f

    /** Returns `true` when [rect] is inset from the full surface bounds on at least one edge. */
    fun isInsetFromSurface(rect: ViewportRect, surfaceWidth: Int, surfaceHeight: Int): Boolean {
        if (surfaceWidth <= 0 || surfaceHeight <= 0) return false
        return rect.left > BAR_INSET_THRESHOLD_PX ||
            rect.top > BAR_INSET_THRESHOLD_PX ||
            (surfaceWidth.toFloat() - rect.right) > BAR_INSET_THRESHOLD_PX ||
            (surfaceHeight.toFloat() - rect.bottom) > BAR_INSET_THRESHOLD_PX
    }

    /**
     * Detects whether Android Auto's hover bars have auto-hidden by checking if [hostVisibleRect]
     * expanded beyond [referenceInsetRect] (normally `stableArea`) on any edge.
     */
    fun areHostBarsHidden(
        surfaceWidth: Int,
        surfaceHeight: Int,
        hostVisibleRect: ViewportRect?,
        referenceInsetRect: ViewportRect?
    ): Boolean {
        val hasBounds = surfaceWidth > 0 && surfaceHeight > 0
        val hasRects = hasBounds && hostVisibleRect != null && referenceInsetRect != null
        val hasInsetRef =
            hasRects && isInsetFromSurface(checkNotNull(referenceInsetRect), surfaceWidth, surfaceHeight)
        return if (!hasInsetRef) {
            false
        } else {
            val visible = checkNotNull(hostVisibleRect)
            val reference = checkNotNull(referenceInsetRect)
            visible.left < reference.left - BAR_INSET_THRESHOLD_PX ||
                visible.top < reference.top - BAR_INSET_THRESHOLD_PX ||
                visible.right > reference.right + BAR_INSET_THRESHOLD_PX ||
                visible.bottom > reference.bottom + BAR_INSET_THRESHOLD_PX
        }
    }

    /**
     * Resolves the effective [MirrorViewportMode.FULL_SCREEN] viewport rectangle:
     * - Returns full surface bounds when host area insets are small hover bars (`< 22%`).
     * - Clamps to the active Coolwalk split-screen panel when any edge is structurally occluded (`>= 22%`),
     *   absorbing small hover-bar toggles along the split panel via [cachedSplitPanelRect].
     */
    fun resolveFullScreenPanelRect(
        surfaceWidth: Int,
        surfaceHeight: Int,
        hostVisibleRect: ViewportRect?,
        hostStableRect: ViewportRect?,
        cachedSplitPanelRect: ViewportRect?
    ): ViewportRect {
        val fullSurface = ViewportRect(0f, 0f, surfaceWidth.toFloat(), surfaceHeight.toFloat())
        val activeRect = hostVisibleRect ?: hostStableRect
        val rawSplit =
            if (activeRect != null && surfaceWidth > 0 && surfaceHeight > 0) {
                extractStructuralSplitPanel(activeRect, surfaceWidth, surfaceHeight)
            } else {
                null
            }
        return when {
            rawSplit == null -> fullSurface
            cachedSplitPanelRect != null &&
                isBarInsetInsidePanel(rawSplit, cachedSplitPanelRect, surfaceWidth, surfaceHeight) ->
                cachedSplitPanelRect
            else -> rawSplit
        }
    }

    /** Computes the visual pill rect and padded hit target from [input], preserving split-screen tile bounds. */
    fun computeState(input: MenuPillLayoutInput): MenuPillOverlayState {
        val pillRect =
            if (input.barsHidden && input.surfaceWidth > 0 && input.surfaceHeight > 0) {
                computePillRect(input)
            } else {
                null
            }
        return if (pillRect == null) {
            MenuPillOverlayState()
        } else {
            val hitRect = computeHitRect(pillRect, input.surfaceWidth, input.surfaceHeight)
            MenuPillOverlayState(visible = true, pillRect = pillRect, hitRect = hitRect)
        }
    }

    /** Convenience overload computing Menu pill state for full-surface bounds. */
    fun computeState(
        surfaceWidth: Int,
        surfaceHeight: Int,
        viewportMode: MirrorViewportMode,
        barsHidden: Boolean,
        stableRect: ViewportRect?
    ): MenuPillOverlayState = computeState(
        MenuPillLayoutInput(
            surfaceWidth = surfaceWidth,
            surfaceHeight = surfaceHeight,
            viewportMode = viewportMode,
            barsHidden = barsHidden,
            stableRect = stableRect
        )
    )

    internal fun computePillRect(input: MenuPillLayoutInput): ViewportRect? {
        val surfaceW = input.surfaceWidth.toFloat()
        val surfaceH = input.surfaceHeight.toFloat()
        val bounds = input.panelRect?.takeIf { it.width() > 0f && it.height() > 0f }
            ?: ViewportRect(0f, 0f, surfaceW, surfaceH)
        val pillW = minOf(PILL_WIDTH_PX, bounds.width() * MAX_WIDTH_RATIO).coerceAtLeast(1f)
        val pillH = minOf(PILL_HEIGHT_PX, bounds.height() * MAX_HEIGHT_RATIO).coerceAtLeast(1f)
        return when (input.viewportMode) {
            MirrorViewportMode.FULL_SCREEN -> computeFullScreenPillRect(bounds, pillW, pillH)
            MirrorViewportMode.SAFE_AREA ->
                computeSafeAreaMarginPillRect(surfaceW, surfaceH, pillW, pillH, input.stableRect)
        }
    }

    private fun computeFullScreenPillRect(bounds: ViewportRect, pillW: Float, pillH: Float): ViewportRect {
        val marginX = EDGE_MARGIN_PX.coerceAtMost((bounds.width() - pillW).coerceAtLeast(0f))
        val marginY = EDGE_MARGIN_PX.coerceAtMost((bounds.height() - pillH).coerceAtLeast(0f))
        val left = bounds.left + marginX
        val top = bounds.top + marginY
        return ViewportRect(
            left = left,
            top = top,
            right = (left + pillW).coerceAtMost(bounds.right),
            bottom = (top + pillH).coerceAtMost(bounds.bottom)
        )
    }

    private fun computeSafeAreaMarginPillRect(
        surfaceW: Float,
        surfaceH: Float,
        pillW: Float,
        pillH: Float,
        stableRect: ViewportRect?
    ): ViewportRect? {
        if (stableRect == null) return null
        val rightMargin = surfaceW - stableRect.right
        val bottomMargin = surfaceH - stableRect.bottom
        return when {
            stableRect.top >= MIN_SAFE_MARGIN_HEIGHT_PX -> {
                val top = ((stableRect.top - pillH) * HALF).coerceAtLeast(0f)
                val left = EDGE_MARGIN_PX.coerceAtMost((surfaceW - pillW).coerceAtLeast(0f))
                ViewportRect(
                    left = left,
                    top = top,
                    right = (left + pillW).coerceAtMost(surfaceW),
                    bottom = (top + pillH).coerceAtMost(stableRect.top)
                )
            }
            stableRect.left >= MIN_SAFE_MARGIN_WIDTH_PX -> {
                val boundedW = pillW.coerceAtMost(stableRect.left - EDGE_MARGIN_PX).coerceAtLeast(1f)
                val left = ((stableRect.left - boundedW) * HALF).coerceAtLeast(0f)
                val top = EDGE_MARGIN_PX.coerceAtMost((surfaceH - pillH).coerceAtLeast(0f))
                ViewportRect(
                    left = left,
                    top = top,
                    right = (left + boundedW).coerceAtMost(stableRect.left),
                    bottom = (top + pillH).coerceAtMost(surfaceH)
                )
            }
            rightMargin >= MIN_SAFE_MARGIN_WIDTH_PX -> {
                val boundedW = pillW.coerceAtMost(rightMargin - EDGE_MARGIN_PX).coerceAtLeast(1f)
                val left = stableRect.right + ((rightMargin - boundedW) * HALF).coerceAtLeast(0f)
                val top = EDGE_MARGIN_PX.coerceAtMost((surfaceH - pillH).coerceAtLeast(0f))
                ViewportRect(left, top, (left + boundedW).coerceAtMost(surfaceW), (top + pillH).coerceAtMost(surfaceH))
            }
            bottomMargin >= MIN_SAFE_MARGIN_HEIGHT_PX -> {
                val top = stableRect.bottom + ((bottomMargin - pillH) * HALF).coerceAtLeast(0f)
                val left = EDGE_MARGIN_PX.coerceAtMost((surfaceW - pillW).coerceAtLeast(0f))
                ViewportRect(left, top, (left + pillW).coerceAtMost(surfaceW), (top + pillH).coerceAtMost(surfaceH))
            }
            else -> null
        }
    }

    private fun computeHitRect(pillRect: ViewportRect, surfaceWidth: Int, surfaceHeight: Int): ViewportRect =
        ViewportRect(
            left = (pillRect.left - HIT_PADDING_PX).coerceAtLeast(0f),
            top = (pillRect.top - HIT_PADDING_PX).coerceAtLeast(0f),
            right = (pillRect.right + HIT_PADDING_PX).coerceAtMost(surfaceWidth.toFloat()),
            bottom = (pillRect.bottom + HIT_PADDING_PX).coerceAtMost(surfaceHeight.toFloat())
        )
}

private const val STRUCTURAL_SPLIT_INSET_RATIO = 0.22f
private const val STRUCTURAL_SPLIT_EPSILON_PX = 1f

private fun extractStructuralSplitPanel(rect: ViewportRect, surfaceWidth: Int, surfaceHeight: Int): ViewportRect? {
    val surfaceW = surfaceWidth.toFloat()
    val surfaceH = surfaceHeight.toFloat()
    val minWidthInset = surfaceW * STRUCTURAL_SPLIT_INSET_RATIO
    val minHeightInset = surfaceH * STRUCTURAL_SPLIT_INSET_RATIO
    val left = if (rect.left >= minWidthInset) rect.left else 0f
    val top = if (rect.top >= minHeightInset) rect.top else 0f
    val right = if ((surfaceW - rect.right) >= minWidthInset) rect.right else surfaceW
    val bottom = if ((surfaceH - rect.bottom) >= minHeightInset) rect.bottom else surfaceH
    val isSplit = left > 0f || top > 0f || right < surfaceW || bottom < surfaceH
    return if (isSplit && right > left && bottom > top) ViewportRect(left, top, right, bottom) else null
}

private fun isBarInsetInsidePanel(
    candidate: ViewportRect,
    cached: ViewportRect,
    surfaceWidth: Int,
    surfaceHeight: Int
): Boolean {
    val maxWidthDelta = surfaceWidth.toFloat() * STRUCTURAL_SPLIT_INSET_RATIO
    val maxHeightDelta = surfaceHeight.toFloat() * STRUCTURAL_SPLIT_INSET_RATIO
    val contained =
        candidate.left >= cached.left - STRUCTURAL_SPLIT_EPSILON_PX &&
            candidate.top >= cached.top - STRUCTURAL_SPLIT_EPSILON_PX &&
            candidate.right <= cached.right + STRUCTURAL_SPLIT_EPSILON_PX &&
            candidate.bottom <= cached.bottom + STRUCTURAL_SPLIT_EPSILON_PX
    val smallDeltas =
        (candidate.left - cached.left) < maxWidthDelta &&
            (cached.right - candidate.right) < maxWidthDelta &&
            (candidate.top - cached.top) < maxHeightDelta &&
            (cached.bottom - candidate.bottom) < maxHeightDelta
    return contained && smallDeltas
}

/**
 * Lightweight GLES 2.0 overlay program rendering a subtle dark-tech "Menu" pill handle on CarSurface
 * while Android Auto's hover bars are auto-hidden, letting drivers wake the menu without clicking content.
 */
@Suppress("TooManyFunctions")
internal class MenuPillOverlayGlProgram {
    private data class TextureKey(val widthPx: Int, val heightPx: Int)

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
            color = BORDER_ACCENT_COLOR
        }
    private val highlightPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = BORDER_STROKE_PX
            color = TOP_EDGE_HIGHLIGHT_COLOR
        }
    private val iconPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = ICON_COLOR
        }
    private val textPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT_PRIMARY_COLOR
            textSize = TEXT_SIZE_PX
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.LEFT
        }
    private val scratchRect = RectF()

    private val vertexBuffer: FloatBuffer =
        ByteBuffer
            .allocateDirect(QUAD_VERTICES * FLOATS_PER_VERTEX * BYTES_PER_FLOAT)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

    /** Draws the translucent Menu pill on CarSurface when [state].visible is true. */
    fun draw(surfaceWidth: Int, surfaceHeight: Int, state: MenuPillOverlayState) {
        if (!state.visible || surfaceWidth <= 0 || surfaceHeight <= 0) {
            return
        }
        val rect = state.pillRect
        val texW = rect.width().roundToInt()
        val texH = rect.height().roundToInt()
        if (texW <= 1 || texH <= 1 || !ensureInitialized()) {
            return
        }
        updateTextureIfNeeded(texW, texH)
        if (textureId != 0) {
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glUseProgram(programId)
            GLES20.glUniform2f(resolutionHandle, surfaceWidth.toFloat(), surfaceHeight.toFloat())
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glUniform1i(textureHandle, 0)

            bindQuadVertices(rect)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, QUAD_VERTICES)

            GLES20.glDisableVertexAttribArray(positionHandle)
            GLES20.glDisableVertexAttribArray(texCoordHandle)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            GLES20.glDisable(GLES20.GL_BLEND)
        }
    }

    /** Deletes the GL program, texture, and cached offscreen Bitmap from KeelGLThread. */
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

    private fun updateTextureIfNeeded(widthPx: Int, heightPx: Int) {
        val nextKey = TextureKey(widthPx, heightPx)
        if (nextKey == cachedKey && textureId != 0) {
            return
        }
        val bitmap = obtainBitmap(widthPx, heightPx)
        val canvas = cachedCanvas ?: Canvas(bitmap).also { cachedCanvas = it }
        drawPillToCanvas(canvas, bitmap.width.toFloat(), bitmap.height.toFloat())
        uploadBitmapToTexture(bitmap, resize = cachedKey != nextKey)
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

    private fun drawPillToCanvas(canvas: Canvas, width: Float, height: Float) {
        val inset = BORDER_STROKE_PX * 0.5f
        val radius = height * 0.5f
        scratchRect.set(inset, inset, width - inset, height - inset)
        canvas.drawRoundRect(scratchRect, radius, radius, bgPaint)
        canvas.drawRoundRect(scratchRect, radius, radius, borderPaint)

        val topY = inset + 1f
        canvas.drawLine(radius, topY, (width - radius).coerceAtLeast(radius), topY, highlightPaint)

        val iconLeft = HORIZONTAL_PADDING_PX
        val centerY = height * 0.5f
        val barH = MENU_BAR_HEIGHT_PX
        val barGap = MENU_BAR_GAP_PX
        val barRadius = barH * 0.5f
        val barOffsets = floatArrayOf(-(barH + barGap), 0f, barH + barGap)
        for (offset in barOffsets) {
            val yTop = centerY + offset - barH * 0.5f
            scratchRect.set(iconLeft, yTop, iconLeft + MENU_ICON_WIDTH_PX, yTop + barH)
            canvas.drawRoundRect(scratchRect, barRadius, barRadius, iconPaint)
        }

        val textX = iconLeft + MENU_ICON_WIDTH_PX + ICON_TEXT_GAP_PX
        if (textX + MIN_LABEL_SPACE_PX <= width) {
            val fm = textPaint.fontMetrics
            val textBaseline = centerY - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(MENU_LABEL, textX, textBaseline, textPaint)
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
            Log.w(TAG, "Menu pill program link failed: ${GLES20.glGetProgramInfoLog(linked)}")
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
            Log.w(TAG, "Menu pill shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}")
            GLES20.glDeleteShader(shader)
        }
        return if (ok) shader else 0
    }

    private companion object {
        private const val TAG = "MenuPillOverlayGlProgram"
        private const val MENU_LABEL = "Menu"
        private const val POSITION_COMPONENTS = 2
        private const val TEX_COORD_COMPONENTS = 2
        private const val FLOATS_PER_VERTEX = POSITION_COMPONENTS + TEX_COORD_COMPONENTS
        private const val TEX_COORD_OFFSET = POSITION_COMPONENTS
        private const val BYTES_PER_FLOAT = 4
        private const val VERTEX_STRIDE_BYTES = FLOATS_PER_VERTEX * BYTES_PER_FLOAT
        private const val QUAD_VERTICES = 4

        private const val BORDER_STROKE_PX = 1.5f
        private const val TEXT_SIZE_PX = 17f
        private const val HORIZONTAL_PADDING_PX = 16f
        private const val MENU_ICON_WIDTH_PX = 16f
        private const val MENU_BAR_HEIGHT_PX = 2.2f
        private const val MENU_BAR_GAP_PX = 3.2f
        private const val ICON_TEXT_GAP_PX = 10f
        private const val MIN_LABEL_SPACE_PX = 34f

        // DESIGN.md dark-tech OKLCH tokens converted to sRGB channels.
        private val BG_OVERLAY_COLOR = Color.argb(208, 18, 25, 30)
        private val BORDER_ACCENT_COLOR = Color.argb(180, 73, 192, 188)
        private val TOP_EDGE_HIGHLIGHT_COLOR = Color.argb(46, 237, 241, 244)
        private val ICON_COLOR = Color.argb(235, 73, 192, 188)
        private val TEXT_PRIMARY_COLOR = Color.argb(242, 237, 241, 244)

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
