/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.animation.DecelerateInterpolator

/**
 * The glass setup's lists and tiles are made of (#1878): a little brighter at its lower left, where the lamp's light comes
 * from, with a touch of the light's own color in it ([SetupLight.now]). A tile that's on is filled with that light ([lit]).
 */
internal class LitGlass(private val dp: Float, private val radius: Float, private val look: Look = Look.TILE) : Drawable() {
    /** How much of the light's color is in it, and how white it is at its lit corner and away from it. */
    enum class Look(val tint: Float, val near: Float, val far: Float, val edge: Float) { LIST(.11f, .085f, .050f, .063f), TILE(.08f, .070f, .042f, .059f) }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp }
    private var light = SetupLight.now.a
    private var on = 0f
    private var coming: ValueAnimator? = null

    /** On, or not: its light comes up, and goes. At once unless [moves]. */
    fun lit(yes: Boolean, moves: Boolean = false) {
        val to = if (yes) 1f else 0f
        coming?.cancel()
        coming = null
        if (!moves || on == to) { on = to; invalidateSelf(); return }
        coming = ValueAnimator.ofFloat(on, to).apply {
            duration = if (yes) COMES_MS else GOES_MS
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { on = it.animatedValue as Float; invalidateSelf() }
            start()
        }
    }

    /** Takes the light there is now. */
    fun relight() {
        if (light == SetupLight.now.a) return
        light = SetupLight.now.a
        shade(bounds)
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) = shade(bounds)

    private fun shade(b: Rect) {
        if (b.isEmpty) return
        val tint = tint(light)
        fill.shader = across(b, blend(tint, look.tint, look.near), white(look.far), .62f)
        glow.shader = across(b, SetupLight.fade(tint, .25f), SetupLight.fade(tint, .14f), 1f)
    }

    /** From the lower left, a little steeper than a diagonal. */
    private fun across(b: Rect, from: Int, to: Int, until: Float): Shader {
        val half = (b.width() * DX + b.height() * DY) / 2
        val x = b.exactCenterX(); val y = b.exactCenterY()
        return LinearGradient(x - DX * half, y + DY * half, x + DX * half, y - DY * half, intArrayOf(from, to), floatArrayOf(0f, until), Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val r = radius * dp
        val l = b.left.toFloat(); val t = b.top.toFloat(); val rr = b.right.toFloat(); val bb = b.bottom.toFloat()
        canvas.drawRoundRect(l, t, rr, bb, r, r, fill)
        if (on > 0f) { glow.alpha = (on * 255f + .5f).toInt(); canvas.drawRoundRect(l, t, rr, bb, r, r, glow) }
        val h = dp / 2
        edge.color = SetupLight.mix(white(look.edge), SetupLight.fade(light, .48f), on)
        canvas.drawRoundRect(l + h, t + h, rr - h, bb - h, r - h, r - h, edge)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        private const val DX = .407f
        private const val DY = .914f
        private const val COMES_MS = 220L
        private const val GOES_MS = 160L

        private fun white(a: Float) = SetupLight.fade(Color.WHITE, a)

        /** [part] of [c], solid, and white at [a] for the rest. */
        private fun blend(c: Int, part: Float, a: Float): Int {
            val all = part + (1 - part) * a
            return SetupLight.fade(SetupLight.mix(Color.WHITE, c, part / all), all)
        }

        /**
         * [c] as a color in glass: no brighter than words can stand on. A home may be yellow or nearly white.
         */
        fun tint(c: Int): Int {
            var k = 1f
            fun at(shift: Int) = ((c ushr shift and 0xFF) * k + .5f).toInt()
            while (luminance(Color.rgb(at(16), at(8), at(0))) > BRIGHTEST && k > 0f) k *= .97f
            return Color.rgb(at(16), at(8), at(0))
        }

        fun luminance(c: Int): Float {
            fun part(v: Int): Double = (v / 255.0).let { if (it <= .04045) it / 12.92 else Math.pow((it + .055) / 1.055, 2.4) }
            return (.2126 * part(Color.red(c)) + .7152 * part(Color.green(c)) + .0722 * part(Color.blue(c))).toFloat()
        }

        private const val BRIGHTEST = .30f

        /** How well [a] reads on [b], 1 to 21. */
        fun contrast(a: Int, b: Int): Float { val x = luminance(a); val y = luminance(b); return (maxOf(x, y) + .05f) / (minOf(x, y) + .05f) }
    }
}
