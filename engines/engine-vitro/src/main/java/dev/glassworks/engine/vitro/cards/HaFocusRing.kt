/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import kotlin.math.ceil

/**
 * Web Awesome's `.button:focus-visible` outline (`--wa-focus-ring`: 2 px solid `--ha-color-focus`,
 * `--wa-focus-ring-offset`: 2 px, `wa.globals.ts` @ 20261125.7). Shared by [ConfirmView] (which draws it on
 * initial autofocus too) and quiet brand [HaButton]s (which draw it in an ancestor overlay only when focused
 * outside touch mode).
 */
internal object HaFocusRing {
    const val WIDTH_CSS = 2f
    const val OFFSET_CSS = 2f

    fun paint(dp: Float, color: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = WIDTH_CSS * dp
        this.color = color
    }

    /** Draws the pill outline around [button] in its parent's coordinates (shifted by [dx], [dy]). */
    fun drawAround(canvas: Canvas, button: View, dp: Float, paint: Paint, dx: Float = 0f, dy: Float = 0f) {
        val expand = OFFSET_CSS * dp + paint.strokeWidth / 2f
        val radius = button.height / 2f + expand
        val x = button.left + button.translationX + dx
        val y = button.top + button.translationY + dy
        canvas.drawRoundRect(
            x - expand,
            y - expand,
            x + button.width + expand,
            y + button.height + expand,
            radius,
            radius,
            paint,
        )
    }

    /**
     * Picks the nearest ancestor [ViewGroup] (without crossing a scroll view) whose bounds fit the outer ring
     * around [button], falling back to the immediate parent when no ancestor has extra room.
     */
    fun overlayHost(button: View, dp: Float): ViewGroup? {
        val first = button.parent as? ViewGroup ?: return null
        val outer = ceil(((OFFSET_CSS + WIDTH_CSS) * dp).toDouble()).toInt()
        var host = first
        var dx = 0f
        var dy = 0f
        var steps = 0
        while (steps < 3) {
            val l = button.left + button.translationX + dx
            val t = button.top + button.translationY + dy
            val fits = l >= outer && t >= outer &&
                l + button.width + outer <= host.width &&
                t + button.height + outer <= host.height
            if (fits || host is ScrollView || host is HorizontalScrollView) break
            val next = host.parent as? ViewGroup ?: break
            dx += host.left + host.translationX - host.scrollX
            dy += host.top + host.translationY - host.scrollY
            host = next
            steps++
        }
        return host
    }

    /** Offset of [button]'s immediate parent inside [host] (zero when [host] is the immediate parent). */
    private fun offsetIn(button: View, host: ViewGroup): Pair<Float, Float> {
        var dx = 0f
        var dy = 0f
        var p = button.parent
        while (p is ViewGroup && p !== host) {
            dx += p.left + p.translationX - p.scrollX
            dy += p.top + p.translationY - p.scrollY
            p = p.parent
        }
        return dx to dy
    }

    /** Overlay drawable that paints [drawAround] on [host]'s [ViewGroup.getOverlay] without clipping by the pill. */
    class OverlayDrawable(
        private val button: View,
        var host: ViewGroup,
        private val dp: Float,
        color: Int,
    ) : Drawable() {
        val paint = paint(dp, color)

        fun updateBounds() {
            val (dx, dy) = offsetIn(button, host)
            val outer = ceil(((OFFSET_CSS + WIDTH_CSS) * dp).toDouble()).toInt() + 1
            val x = (button.left + button.translationX + dx).toInt()
            val y = (button.top + button.translationY + dy).toInt()
            setBounds(x - outer, y - outer, x + button.width + outer, y + button.height + outer)
        }

        override fun draw(canvas: Canvas) {
            if (button.width <= 0 || button.height <= 0) return
            val (dx, dy) = offsetIn(button, host)
            drawAround(canvas, button, dp, paint, dx, dy)
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Drawable API")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
