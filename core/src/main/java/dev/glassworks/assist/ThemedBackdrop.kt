/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable
import dev.glassworks.setup.BackdropMath
import dev.glassworks.theme.Themes
import kotlin.math.roundToInt

/**
 * The voice overlay's scrim in a theme (#691): the theme's ground, lit by its light a at the top left and light b at
 * the bottom right, where the onboarding backdrop ([dev.glassworks.setup.Backdrop]) has sky and violet. The same
 * centres, radii and falloff, as dithered gradients (the backdrop's own fallback); a light ground gets stronger glows
 * to show on it. Glassworks dark keeps the onboarding backdrop itself.
 */
class ThemedBackdrop(private val palette: Themes.Palette) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private var alpha = 255

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val w = b.width().toFloat(); val h = b.height().toFloat()
        paint.shader = null
        paint.color = palette.ground
        paint.alpha = alpha
        canvas.drawRect(b, paint)
        paint.color = Color.BLACK
        paint.alpha = alpha
        val stops = BackdropMath.FALLBACK_STOPS
        for ((g, colour) in BackdropMath.GLOWS.zip(listOf(palette.a, palette.b))) {
            val peak = peak(g, palette)
            val colors = IntArray(stops.size) { i ->
                Color.argb((peak * BackdropMath.falloff(stops[i]) * 255f).roundToInt(), Color.red(colour), Color.green(colour), Color.blue(colour))
            }
            paint.shader = RadialGradient(b.left + g.cx * w, b.top + g.cy * h, g.radius * w, colors, stops, Shader.TileMode.CLAMP)
            canvas.drawRect(b, paint)
        }
    }

    override fun setAlpha(alpha: Int) {
        this.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = if (alpha == 255) PixelFormat.OPAQUE else PixelFormat.TRANSLUCENT

    companion object {
        /** A light's strength at its brightest: stronger on a light ground, to show on it. */
        private fun peak(g: BackdropMath.Glow, p: Themes.Palette) = (g.alpha * if (p.darkGround) 1f else 4.5f).coerceAtMost(0.6f)

        /**
         * The ground as the lights color it, from none of a light to [reach] of its strength. Every step counts, not just
         * the brightest: red fading into green is darkest partway. The two lights don't overlap to speak of.
         */
        private fun lit(p: Themes.Palette, reach: Float) = BackdropMath.GLOWS.zip(listOf(p.a, p.b)).flatMap { (g, light) ->
            (0..STEPS).map { Themes.mix(p.ground, light, peak(g, p) * reach * it / STEPS) }
        }

        /** Whether the ground's text ([Themes.Palette.ink]) still reads, 4.5:1, all over the lights: not on some custom grounds. */
        fun textReads(p: Themes.Palette): Boolean = lit(p, 1f).all { Themes.contrast(p.ink, it) >= 4.5 }

        /**
         * [color], mixed toward the ground's text until it reads, 4.5:1, over the lights: all of them, or where they are
         * at most [reach] of their strength. On the plain ground where [textReads] gives the lights up.
         */
        fun readable(color: Int, p: Themes.Palette, reach: Float = 1f): Int {
            val grounds = if (textReads(p)) lit(p, reach) else listOf(p.ground)
            return (0..20).map { Themes.mix(color, p.ink, it / 20f) }.firstOrNull { c -> grounds.all { Themes.contrast(c, it) >= 4.5 } } ?: p.ink
        }

        private const val STEPS = 16
    }
}
