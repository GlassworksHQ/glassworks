/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import dev.glassworks.ui.Bakery
import dev.glassworks.ui.Dither
import dev.glassworks.ui.Glass
import dev.glassworks.ui.SetupLight

/**
 * The night behind setup (#1878): a glow at the top left and one at the bottom right, in the two lights of
 * [SetupLight]. A new light comes in over the old one ([mix]).
 *
 * Baked once for a size and a light, off the main thread, with the backdrop's dither ([BackdropMath]): a gradient this
 * dark and wide shows rings in 8 bits. One dot of the bake is two of the screen's each way, which nobody can tell and
 * takes a quarter of the memory and time (about 1 MB on the S1). Until it's there, gradients of the same glows are drawn.
 */
class SetupSky(private val dp: Float) : Drawable() {
    private class Glows(val light: SetupLight) {
        val top = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true }
        val bottom = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true }
        val picture = Paint().apply { isFilterBitmap = false } // on from Android 10: it would blur the dither away
        var baked: Bitmap? = null
    }

    private val night = Paint().apply { color = Glass.BG }
    private var from: Glows? = null
    private var to = Glows(SetupLight.BRAND)

    /** The light it's in, or turning to. */
    val light: SetupLight get() = to.light

    /** How far the new light has come in, 0 to 1. The old one's picture goes with it. */
    var mix = 1f
        set(v) { field = v; if (v >= 1f) from = null; invalidateSelf() }

    /** How much of the sky there is: it goes as the dashboard comes. */
    var shown = 1f
        set(v) { field = v; invalidateSelf() }

    fun turnTo(light: SetupLight) {
        if (light == to.light) return
        from = to
        to = Glows(light)
        mix = 0f
    }

    /** Setup is off the screen: back to the brand's light, and no picture kept. The next one is made when it's drawn. */
    fun rest() {
        to = Glows(SetupLight.BRAND)
        mix = 1f
        shown = 1f
    }

    /** How many pictures it holds. Tests. */
    val pictures: Int get() = listOfNotNull(from, to).count { it.baked != null }

    override fun onBoundsChange(bounds: Rect) {
        for (g in listOfNotNull(from, to)) { g.top.shader = null; g.baked = null }
    }

    /** Made when it's first drawn: a panel that is set up never draws it, and makes nothing. */
    private fun shade(g: Glows, b: Rect) {
        if (g.top.shader != null || b.isEmpty) return
        val glows = glows(g.light, b.width(), b.height())
        g.top.shader = glow(b, glows[0], g.light.a)
        g.bottom.shader = glow(b, glows[1], g.light.b)
        val w = (b.width() + 1) / 2
        val h = (b.height() + 1) / 2
        Bakery.bake("setup sky ${w}x$h", { bake(glows, w, h) }) { made ->
            // Another size since, or a light that was turned from again: only the last one asked for is kept.
            if ((g === to || g === from) && g.top.shader != null && (bounds.width() + 1) / 2 == made.width && (bounds.height() + 1) / 2 == made.height) {
                g.baked = made
                invalidateSelf()
            }
        }
    }

    private fun glow(b: Rect, g: BackdropMath.Glow, color: Int): Shader {
        val stops = BackdropMath.FALLBACK_STOPS
        val colors = IntArray(stops.size) { i -> SetupLight.fade(color, g.alpha * BackdropMath.halfSoft(stops[i])) }
        return RadialGradient(b.left + g.cx * b.width(), b.top + g.cy * b.height(), (g.radius * b.width()).coerceAtLeast(dp), colors, stops, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        if (shown <= 0f) return
        shade(to, bounds)
        from?.let { shade(it, bounds) }
        val new = to.baked
        val old = from
        // Pictures are opaque: the new one comes in over the old one at full strength, so there's no dip on the way.
        // Without pictures the glows are see-through: the night, and each at its share.
        if (new != null) {
            if (old != null && mix < 1f) under(canvas, old)
            picture(canvas, to, new, mix)
        } else {
            night.alpha = part(1f)
            canvas.drawRect(bounds, night)
            if (old != null && mix < 1f) old.baked?.let { picture(canvas, old, it, 1f - mix) } ?: glows(canvas, old, 1f - mix)
            glows(canvas, to, mix)
        }
    }

    private fun under(canvas: Canvas, g: Glows) {
        val b = g.baked
        if (b != null) return picture(canvas, g, b, 1f)
        night.alpha = part(1f)
        canvas.drawRect(bounds, night)
        glows(canvas, g, 1f)
    }

    private fun picture(canvas: Canvas, g: Glows, b: Bitmap, k: Float) {
        g.picture.alpha = part(k)
        canvas.drawBitmap(b, null, bounds, g.picture)
    }

    private fun glows(canvas: Canvas, g: Glows, k: Float) {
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

    companion object {
        /** [light]'s two glows for a screen of this size. Public for tests. */
        fun glows(light: SetupLight, w: Int, h: Int): List<BackdropMath.Glow> {
            // The prototype's glows, 420 and 460 of its 720 across, on whichever side is the longer.
            val long = maxOf(w, h).toFloat() / w
            fun of(cx: Float, cy: Float, radius: Float, alpha: Float, c: Int) =
                BackdropMath.Glow(cx, cy, radius, alpha, Color.red(c).toFloat(), Color.green(c).toFloat(), Color.blue(c).toFloat())
            return listOf(of(0f, 0f, long * 0.56f, 0.26f, light.a), of(1f, 1.05f, long * 0.62f, 0.25f, light.b))
        }

        private fun bake(glows: List<BackdropMath.Glow>, w: Int, h: Int): Bitmap {
            val px = IntArray(w * h)
            val row = IntArray(w)
            val d = Dither(0x2545F491)
            for (y in 0 until h) {
                BackdropMath.row(y, w, h, d, row, glows, half = true)
                System.arraycopy(row, 0, px, y * w, w)
            }
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(px, 0, w, 0, 0, w, h); setHasAlpha(false) }
        }
    }
}
