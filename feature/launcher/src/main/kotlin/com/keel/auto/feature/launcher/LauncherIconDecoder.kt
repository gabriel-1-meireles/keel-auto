package com.keel.auto.feature.launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

internal object LauncherIconDecoder {
    private const val MAX_ICON_SIZE_PX = 96

    fun drawableToImageBitmap(drawable: Drawable): ImageBitmap? {
        val (targetWidth, targetHeight) =
            computeBoundedIconSize(drawable.intrinsicWidth, drawable.intrinsicHeight, MAX_ICON_SIZE_PX)
        return try {
            val bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val previousBounds = drawable.copyBounds()
            drawable.setBounds(0, 0, targetWidth, targetHeight)
            drawable.draw(canvas)
            drawable.bounds = previousBounds
            bitmap.asImageBitmap()
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun computeBoundedIconSize(intrinsicWidth: Int, intrinsicHeight: Int, maxSizePx: Int): Pair<Int, Int> =
        when {
            intrinsicWidth <= 0 || intrinsicHeight <= 0 -> maxSizePx to maxSizePx
            intrinsicWidth <= maxSizePx && intrinsicHeight <= maxSizePx -> intrinsicWidth to intrinsicHeight
            else -> {
                val scale = minOf(maxSizePx.toFloat() / intrinsicWidth, maxSizePx.toFloat() / intrinsicHeight)
                val width = (intrinsicWidth * scale).toInt().coerceIn(1, maxSizePx)
                val height = (intrinsicHeight * scale).toInt().coerceIn(1, maxSizePx)
                width to height
            }
        }
}
