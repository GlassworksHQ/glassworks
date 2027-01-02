/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.widget.TextView

/**
 * Takes the focus of a keyboard or a remote, and shows it: a line inside its edge in [ink], with corners of [radiusDp] at most. A
 * finger gives no view the focus, so by touch this never shows.
 */
fun View.focusRing(ink: Int, radiusDp: Float = 999f) = ring(radiusDp) { ink }

/** The same in the color of its words, whatever that is by then. */
fun TextView.focusRing(radiusDp: Float = 999f) = ring(radiusDp) { currentTextColor }

private fun View.ring(radiusDp: Float, ink: () -> Int) {
    isFocusable = true
    val dp = resources.displayMetrics.density
    foreground = StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), Ring(dp, radiusDp * dp, ink)) }
}

private class Ring(private val dp: Float, private val radius: Float, private val ink: () -> Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * dp }
    private val box = RectF()

    override fun draw(c: Canvas) {
        box.set(bounds)
        box.inset(3 * dp, 3 * dp)
        val r = minOf(radius, box.height() / 2, box.width() / 2)
        paint.color = ink()
        c.drawRoundRect(box, r, r, paint)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
