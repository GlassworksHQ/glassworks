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
    private val shader: BitmapShader? = if (style.repeatX || style.repeatY) {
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
        val aspect = natW / natH

        val (drawW, drawH) = when (val s = style.size) {
            ViewImageBackground.Size.Cover -> {
                val scale = max(w / natW, h / natH)
                natW * scale to natH * scale
            }
            ViewImageBackground.Size.Contain -> {
                val scale = min(w / natW, h / natH)
                natW * scale to natH * scale
            }
            ViewImageBackground.Size.Auto -> natW to natH
            is ViewImageBackground.Size.Explicit -> {
                val rw = resolveLength(s.width, w)
                val rh = resolveLength(s.height, h)
                when {
                    rw != null && rh != null -> rw to rh
                    rw != null -> rw to (rw / aspect)
                    rh != null -> (rh * aspect) to rh
                    else -> natW to natH
                }
            }
        }
        if (drawW <= 0f || drawH <= 0f) {
            hasDrawRect = false
            drawnRectForTests.setEmpty()
            return
        }
        val ox = when (val ax = style.alignX) {
            is ViewImageBackground.Align.Fraction -> (w - drawW) * ax.fraction
            is ViewImageBackground.Align.Px -> ax.cssPx * dp
        }
        val oy = when (val ay = style.alignY) {
            is ViewImageBackground.Align.Fraction -> (h - drawH) * ay.fraction
            is ViewImageBackground.Align.Px -> ay.cssPx * dp
        }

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

    private fun resolveLength(len: ViewImageBackground.Length?, totalPx: Float): Float? = when (len) {
        is ViewImageBackground.Length.Px -> len.cssPx * dp
        is ViewImageBackground.Length.Percent -> totalPx * len.fraction
        null -> null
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
