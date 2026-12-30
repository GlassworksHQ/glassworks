/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * How HA draws an event whose calendar says it's tentative (`status: tentative`): its bar a quarter strong with diagonal
 * stripes of the text's color in a border of its own, its dot striped in the color that contrasts with it
 * (ha-full-calendar.ts, `.tentative`).
 */
internal object TentativeEvent {
    /** A confirmed event's dot: a disc of its color. */
    fun disc(color: Int): Drawable = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }

    /** `.tentative > .ha-fc-dot`: 80% stripes of the contrasting color, 1.5 px wide every 4, 2 px in. */
    fun dot(ctx: VitroCardContext, color: Int): Drawable =
        Stripes(color, alpha(CalendarCardView.contrast(ctx, color), 0.8f), 4f * ctx.dp, 0.1875f, 2f * ctx.dp, null, null)

    /**
     * `.ha-fc-row-event.tentative`: 25% of its [color] under 12% stripes of the text's, 2.8 px wide every 14, and a 1 px
     * border of the color, open and square on a side the event goes on past ([left], [right]: the ends it has).
     */
    fun bar(ctx: VitroCardContext, color: Int, left: Boolean, right: Boolean): Drawable =
        Stripes(alpha(color, 0.25f), alpha(ctx.theme.primaryTextColor, 0.12f), 14f * ctx.dp, 0.1f, 0f, Border(color, CardSurface.borderPx(1f, ctx.dp).toFloat(), 4f * ctx.dp, left, right), null)

    /** [color] with its own alpha times [a]: `color-mix(in srgb, color a, transparent)`. */
    private fun alpha(color: Int, a: Float): Int = Color.argb((Color.alpha(color) * a).roundToInt(), Color.red(color), Color.green(color), Color.blue(color))

    private class Border(val color: Int, val width: Float, val radius: Float, val left: Boolean, val right: Boolean)

    /**
     * A [fill] with stripes from the top left to the bottom right every [period] px across, each [half] of a period to
     * either side of its middle, the first through a point [offset] px into the box. A disc, or a box with [border].
     */
    private class Stripes(
        private val fill: Int, private val stripe: Int, private val period: Float, private val half: Float, private val offset: Float,
        private val border: Border?, private var filter: ColorFilter?,
    ) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shape = Path()
        private val edge = Path()
        private var shader: Shader? = null
        private var strength = 255

        override fun onBoundsChange(bounds: android.graphics.Rect) {
            val box = RectF(bounds)
            shape.rewind()
            edge.rewind()
            if (border == null) shape.addOval(box, Path.Direction.CW) else {
                fun radii(r: Float) = floatArrayOf(border.left.r(r), border.left.r(r), border.right.r(r), border.right.r(r), border.right.r(r), border.right.r(r), border.left.r(r), border.left.r(r))
                shape.addRoundRect(box, radii(border.radius), Path.Direction.CW)
                val inside = RectF(box.left + border.left.r(border.width), box.top + border.width, box.right - border.right.r(border.width), box.bottom - border.width)
                edge.fillType = Path.FillType.EVEN_ODD
                edge.addPath(shape)
                edge.addRoundRect(inside, radii(max(0f, border.radius - border.width)), Path.Direction.CW)
            }
            // CSS tiles the gradient from the padding box's corner. Its 45 degree line crosses a stripe every period along
            // x less y, so one gradient that repeats draws them all.
            val x = box.left + (border?.left?.r(border.width) ?: 0f) + offset
            val y = box.top + (border?.width ?: 0f)
            shader = LinearGradient(
                x, y, x + period / 2f, y - period / 2f,
                intArrayOf(stripe, stripe, CLEAR, CLEAR, stripe, stripe), floatArrayOf(0f, half, half, 1f - half, 1f - half, 1f), Shader.TileMode.REPEAT,
            )
        }

        private fun Boolean.r(v: Float) = if (this) v else 0f

        override fun draw(canvas: Canvas) {
            fun fill(path: Path, color: Int) {
                paint.color = color
                paint.alpha = Color.alpha(color) * strength / 255
                canvas.drawPath(path, paint)
            }
            paint.colorFilter = filter
            fill(shape, fill)
            paint.shader = shader
            fill(shape, Color.BLACK)
            paint.shader = null
            if (border != null) fill(edge, border.color)
        }

        override fun setAlpha(alpha: Int) {
            strength = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            filter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private const val CLEAR = 0
}
