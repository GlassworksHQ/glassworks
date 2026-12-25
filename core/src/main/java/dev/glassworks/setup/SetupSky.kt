/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import dev.glassworks.ui.Glass
import dev.glassworks.ui.SetupLight

/**
 * The night behind setup (#1878): a glow at the top left and one at the bottom right, in the two lights of
 * [SetupLight]. A new light comes in over the old one ([mix]). Its shaders are made for a size and a light, never for a
 * frame.
 */
class SetupSky(private val dp: Float) : Drawable() {
    private class Glows(val light: SetupLight) {
        val top = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true }
        val bottom = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true }
    }

    private val night = Paint().apply { color = Glass.BG }
    private var from: Glows? = null
    private var to = Glows(SetupLight.BRAND)

    /** The light it's in, or turning to. */
    val light: SetupLight get() = to.light

    /** How far the new light has come in, 0 to 1. */
    var mix = 1f
        set(v) { field = v; invalidateSelf() }

    /** How much of the sky there is: it goes as the dashboard comes. */
    var shown = 1f
        set(v) { field = v; invalidateSelf() }

    fun turnTo(light: SetupLight) {
        if (light == to.light) return
        from = to
        to = Glows(light)
        shade(to, bounds)
        mix = 0f
    }

    override fun onBoundsChange(bounds: Rect) {
        shade(to, bounds)
        from?.let { shade(it, bounds) }
    }

    private fun shade(g: Glows, b: Rect) {
        if (b.isEmpty) return
        // The prototype's glows, 420 and 460 of its 720 across, on whichever side is the longer.
        val long = maxOf(b.width(), b.height()).toFloat()
        g.top.shader = glow(b.left.toFloat(), b.top.toFloat(), long * 0.56f, g.light.a, 0.26f)
        g.bottom.shader = glow(b.right.toFloat(), b.bottom + b.height() * 0.05f, long * 0.62f, g.light.b, 0.25f)
    }

    private fun glow(x: Float, y: Float, radius: Float, color: Int, alpha: Float): Shader {
        val stops = BackdropMath.FALLBACK_STOPS
        // Between the prototype's straight ramp and a soft one: no ring where it ends.
        val colors = IntArray(stops.size) { i -> SetupLight.fade(color, alpha * ((1f - stops[i]) + BackdropMath.falloff(stops[i])) / 2f) }
        return RadialGradient(x, y, radius.coerceAtLeast(dp), colors, stops, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (shown <= 0f) return
        night.alpha = part(1f)
        canvas.drawRect(b, night)
        if (mix < 1f) from?.let { paint(canvas, it, 1f - mix) }
        paint(canvas, to, mix)
    }

    private fun paint(canvas: Canvas, g: Glows, k: Float) {
        val a = part(k)
        if (a == 0) return
        g.top.alpha = a
        g.bottom.alpha = a
        canvas.drawRect(bounds, g.top)
        canvas.drawRect(bounds, g.bottom)
    }

    private fun part(k: Float) = (k * shown * 255f + 0.5f).toInt().coerceIn(0, 255)

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = if (shown >= 1f) PixelFormat.OPAQUE else PixelFormat.TRANSLUCENT
}
