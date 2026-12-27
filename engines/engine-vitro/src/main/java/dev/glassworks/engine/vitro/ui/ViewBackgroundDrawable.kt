/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import dev.glassworks.engine.vitro.theme.ViewImageBackground
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws a view's image background ([ViewImageBackground]) matching CSS `background-size`, `background-position`,
 * `background-repeat` and HA's `opacity` over the theme's base background color (#3360).
 *
 * Precomputes its transform matrix and shader in [onBoundsChange] so [draw] allocates nothing.
 */
internal class ViewBackgroundDrawable(
    val bitmap: Bitmap,
    val style: ViewImageBackground,
    internal val dp: Float,
    private val naturalWidth: Int = bitmap.width,
    private val naturalHeight: Int = bitmap.height,
) : Drawable() {
    private val baseFillPaint = Paint().apply {
        style = Paint.Style.FILL
        color = this@ViewBackgroundDrawable.style.fallbackColor
    }
    private val cssColorPaint = style.color?.let { c ->
        Paint().apply {
            style = Paint.Style.FILL
            color = c
            alpha = ((Color.alpha(c) / 255f) * this@ViewBackgroundDrawable.style.opacity * 255f).roundToInt().coerceIn(0, 255)
        }
    }
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        alpha = (this@ViewBackgroundDrawable.style.opacity * 255f).roundToInt().coerceIn(0, 255)
    }
    private val shader: BitmapShader? = if (!bitmap.isRecycled && (style.repeatX || style.repeatY)) {
        BitmapShader(
            bitmap,
            if (style.repeatX) Shader.TileMode.REPEAT else Shader.TileMode.CLAMP,
            if (style.repeatY) Shader.TileMode.REPEAT else Shader.TileMode.CLAMP,
        ).also { imagePaint.shader = it }
    } else {
        null
    }
    private val matrix = Matrix()
    private val drawClip = RectF()
    private var hasDrawRect = false

    /** Last computed image destination box in device px (relative to drawable bounds). Tests. */
    internal val drawnRectForTests = RectF()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        if (bitmap.isRecycled) {
            hasDrawRect = false
            drawnRectForTests.setEmpty()
            return
        }
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        if (w <= 0f || h <= 0f || bw <= 0f || bh <= 0f) {
            hasDrawRect = false
            drawnRectForTests.setEmpty()
            return
        }
        val natW = (if (naturalWidth > 0) naturalWidth.toFloat() else bw) * dp
        val natH = (if (naturalHeight > 0) naturalHeight.toFloat() else bh) * dp
        val box = style.place(w, h, natW, natH, dp)
        if (box == null) {
            hasDrawRect = false
            drawnRectForTests.setEmpty()
            return
        }
        val (ox, oy, drawW, drawH) = box

        val left = bounds.left + ox
        val top = bounds.top + oy
        drawnRectForTests.set(left, top, left + drawW, top + drawH)
        matrix.reset()
        matrix.setScale(drawW / bw, drawH / bh)
        matrix.postTranslate(left, top)
        shader?.setLocalMatrix(matrix)

        val clipL = if (style.repeatX) bounds.left.toFloat() else max(bounds.left.toFloat(), left)
        val clipT = if (style.repeatY) bounds.top.toFloat() else max(bounds.top.toFloat(), top)
        val clipR = if (style.repeatX) bounds.right.toFloat() else min(bounds.right.toFloat(), left + drawW)
        val clipB = if (style.repeatY) bounds.bottom.toFloat() else min(bounds.bottom.toFloat(), top + drawH)
        drawClip.set(clipL, clipT, clipR, clipB)
        hasDrawRect = clipR > clipL && clipB > clipT
    }

    override fun draw(canvas: Canvas) {
        if (Color.alpha(baseFillPaint.color) > 0) canvas.drawRect(bounds, baseFillPaint)
        cssColorPaint?.let { canvas.drawRect(bounds, it) }
        if (!hasDrawRect || bitmap.isRecycled) return
        if (shader != null) {
            canvas.drawRect(drawClip, imagePaint)
        } else {
            canvas.save()
            canvas.clipRect(bounds)
            canvas.drawBitmap(bitmap, matrix, imagePaint)
            canvas.restore()
        }
    }

    override fun setAlpha(alpha: Int) {
        imagePaint.alpha = ((alpha / 255f) * style.opacity * 255f).roundToInt().coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        imagePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
