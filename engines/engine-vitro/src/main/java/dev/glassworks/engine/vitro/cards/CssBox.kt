/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * A `background-color` with a [border] px border in [edgeColor] over it and round corners, as CSS paints them: the fill
 * goes on under the border. A GradientDrawable with a stroke stops its fill halfway into it, so a transparent border makes
 * the shape a pixel smaller, and a translucent one is too bright.
 */
internal class CssBox(fillColor: Int, private val radius: Float, private val border: Int, edgeColor: Int) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fillColor }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = edgeColor
        style = Paint.Style.STROKE
        strokeWidth = border.toFloat()
    }
    private val box = RectF()

    override fun draw(canvas: Canvas) {
        box.set(bounds)
        val r = minOf(radius, box.height() / 2, box.width() / 2)
        canvas.drawRoundRect(box, r, r, fill)
        if (border == 0 || Color.alpha(edge.color) == 0) return
        val half = border / 2f
        box.inset(half, half)
        canvas.drawRoundRect(box, r - half, r - half, edge)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
