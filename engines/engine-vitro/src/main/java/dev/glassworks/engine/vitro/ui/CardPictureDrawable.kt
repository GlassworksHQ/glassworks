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
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import dev.glassworks.engine.vitro.theme.ViewImageBackground
import kotlin.math.max
import kotlin.math.min

/**
 * A card's `background-image: url()` over its [fill], under its border: placed in the padding box ([border]: left, top,
 * right, bottom, px), painted in the border box where it repeats, and cut to the card's corners. Paths and the shader are
 * made once per size, so drawing is two fills.
 */
internal class CardPictureDrawable(
    private val source: Shrunk,
    private val style: ViewImageBackground,
    private val dp: Float,
    fill: Int,
    private val border: IntArray,
    private var cornerRadiusPx: Float,
) : Drawable() {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill }
    private val picturePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    /** A picture, and its halves as they're asked for. */
    class Shrunk(val full: Bitmap) {
        private var last = full

        /** The smallest half of a half of [full] that is still [w] by [h] px: filtering alone skips pixels past 2 to 1. */
        fun noSmallerThan(w: Float, h: Float): Bitmap {
            if (last.width < w && last !== full || last.height < h && last !== full) last = full
            while (last.width >= 2 * w && last.height >= 2 * h && min(last.width, last.height) >= 2) {
                last = Bitmap.createScaledBitmap(last, last.width / 2, last.height / 2, true)
            }
            return last
        }
    }

    private var bitmap = source.full
    private val card = Path()
    private val picture = Path()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        card.reset()
        picture.reset()
        val w = (bounds.width() - border[0] - border[2]).toFloat()
        val h = (bounds.height() - border[1] - border[3]).toFloat()
        if (w <= 0f || h <= 0f) return
        val box = RectF(bounds)
        val radius = min(cornerRadiusPx, min(box.width(), box.height()) / 2f)
        card.addRoundRect(box, radius, radius, Path.Direction.CW)
        val (natW, natH) = source.full.let { VitroImageCache.naturalSize(it) ?: (it.width to it.height) }
        val (x, y, drawW, drawH) = style.place(w, h, natW * dp, natH * dp, dp) ?: return
        val left = box.left + border[0] + x
        val top = box.top + border[1] + y
        val shown = RectF(
            if (style.repeatX) box.left else max(box.left, left),
            if (style.repeatY) box.top else max(box.top, top),
            if (style.repeatX) box.right else min(box.right, left + drawW),
            if (style.repeatY) box.bottom else min(box.bottom, top + drawH),
        )
        if (shown.isEmpty) return
        // Where one picture covers it all, its edges don't take color from the far side, as they do between two.
        bitmap = source.noSmallerThan(drawW, drawH)
        fun mode(repeats: Boolean) = if (repeats) Shader.TileMode.REPEAT else Shader.TileMode.CLAMP
        val shader = BitmapShader(bitmap, mode(shown.left < left || shown.right > left + drawW), mode(shown.top < top || shown.bottom > top + drawH))
        picturePaint.shader = shader
        shader.setLocalMatrix(Matrix().apply { setScale(drawW / bitmap.width, drawH / bitmap.height); postTranslate(left, top) })
        picture.addRect(shown, Path.Direction.CW)
        picture.op(card, Path.Op.INTERSECT)
    }

    override fun draw(canvas: Canvas) {
        if (Color.alpha(fillPaint.color) > 0) canvas.drawPath(card, fillPaint)
        if (!bitmap.isRecycled) canvas.drawPath(picture, picturePaint)
    }

    /** Square corners, for a card in a stack-in-card that takes them off. */
    fun clearCornerRadius() {
        cornerRadiusPx = 0f
        onBoundsChange(bounds)
        invalidateSelf()
    }

    override fun getOutline(outline: Outline) = outline.setRoundRect(bounds, cornerRadiusPx)

    override fun setAlpha(alpha: Int) {
        picturePaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        picturePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
