/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF

/** A picture covering its bounds (`object-fit: cover`, centered), cut to the corners [of] gives as it draws. */
internal class RoundedCoverDrawable(private val bitmap: android.graphics.Bitmap, private val dp: Float, private val of: () -> CssCorners) : android.graphics.drawable.Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        if (!bitmap.isRecycled) {
            shader = android.graphics.BitmapShader(bitmap, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
        }
    }
    private val matrix = android.graphics.Matrix()
    private val rect = RectF()

    /** [of]'s corners when they aren't one length. */
    private val cut = android.graphics.Path()

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        rect.set(bounds)
        if (bitmap.isRecycled) return
        val shader = paint.shader ?: return
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val scale = maxOf(w / bitmap.width, h / bitmap.height)
        matrix.setScale(scale, scale)
        matrix.postTranslate(bounds.left + (w - bitmap.width * scale) / 2f, bounds.top + (h - bitmap.height * scale) / 2f)
        shader.setLocalMatrix(matrix)
    }

    override fun draw(canvas: Canvas) {
        if (bitmap.isRecycled || paint.shader == null) return
        val corners = of()
        val radius = corners.even?.times(dp)
        when {
            radius == null -> canvas.drawPath(corners.path(rect, dp, cut), paint)
            radius <= 0f -> canvas.drawRect(rect, paint)
            else -> canvas.drawRoundRect(rect, radius, radius, paint)
        }
    }

    override fun getIntrinsicWidth() = if (bitmap.isRecycled) -1 else bitmap.width
    override fun getIntrinsicHeight() = if (bitmap.isRecycled) -1 else bitmap.height
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable API") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}
