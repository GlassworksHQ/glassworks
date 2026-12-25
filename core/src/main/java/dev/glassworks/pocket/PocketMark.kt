/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View
import dev.glassworks.ui.Glass
import kotlin.math.exp
import kotlin.math.abs

/**
 * The pocket of Glassworks Pocket's icon, without the plate that stands in it: a frame of glass with the plate's light
 * shining through. It's the icon's own drawing, in the mark's box of 120 units, which is the view's size. Change it
 * together with branding/boot/pocket_icon.py, which also says how the light gets its soft edges without a blur.
 */
internal class PocketMark(context: Context) : View(context) {
    /** How far the plate behind it is from its place in the icon, in units: its light goes with it. */
    var light = 0f
        set(v) { if (field != v) { field = v; invalidate() } }

    private val edge = Path().apply {
        moveTo(29f, 58f); quadTo(60f, 70f, 91f, 58f); quadTo(97f, 56f, 97f, 64f); lineTo(97f, 82f)
        quadTo(97f, 108f, 71f, 108f); lineTo(49f, 108f); quadTo(23f, 108f, 23f, 82f); lineTo(23f, 64f); quadTo(23f, 56f, 29f, 58f)
        close()
    }
    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GLASS }
    private val glow = paint(gradient(X, Y, 1f / (2 * W), 1f / (2 * H), intArrayOf(through(Glass.SKY), through(Glass.INDIGO), through(Glass.VIOLET)), floatArrayOf(0f, 0.55f, 1f)))
    private val sides: Paint
    private val end: Paint
    private val shade = paint(LinearGradient(0f, TOP, 0f, BOTTOM, intArrayOf(white(0.16f), white(0.02f), white(0.02f)), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP))
    private val frame = paint(LinearGradient(0f, TOP, 0f, BOTTOM, Color.WHITE, (Glass.TX and 0xFFFFFF) or (0x80 shl 24), Shader.TileMode.CLAMP)).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
        strokeJoin = Paint.Join.ROUND
    }

    init {
        // How a blurred edge falls off, three blur radii to each side of it.
        val steps = List(13) { (it - 6) / 2f }
        val far = 3 * BLUR
        val across = W + 2 * far
        sides = paint(LinearGradient(X - far, 0f, X + W + far, 0f,
            (steps.map { cover(1f - gone(it)) } + steps.map { cover(gone(it)) }).toIntArray(),
            (steps.map { (it * BLUR + far) / across } + steps.map { (W + it * BLUR + far) / across }).toFloatArray(), Shader.TileMode.CLAMP))
        end = paint(LinearGradient(0f, Y + H - far, 0f, Y + H + far, steps.map { cover(gone(it)) }.toIntArray(), null, Shader.TileMode.CLAMP))
    }

    override fun onDraw(canvas: Canvas) {
        val unit = width / 120f
        canvas.save()
        canvas.scale(unit, unit)
        canvas.drawPath(edge, body)
        if (light > -(Y + H - TOP + 3 * BLUR)) {
            canvas.save()
            canvas.clipPath(edge)
            canvas.translate(0f, light)
            canvas.drawPaint(glow)
            canvas.drawPaint(sides)
            canvas.drawPaint(end)
            canvas.restore()
        }
        canvas.drawPath(edge, shade)
        canvas.drawPath(edge, frame)
        canvas.restore()
    }

    companion object {
        /** The plate as it stands in the pocket, in units, and its corners. */
        const val X = 35f
        const val Y = 12f
        const val W = 50f
        const val H = 74f
        const val CORNER = 11f

        private const val TOP = 57.4f
        private const val BOTTOM = 108f
        private const val BLUR = 4.5f
        private const val GLASS = 0xFF14161E.toInt()

        private fun paint(s: Shader) = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = s; isDither = true }

        /** From [x], [y], where it's 0, growing by [gx] and [gy] with each unit. */
        private fun gradient(x: Float, y: Float, gx: Float, gy: Float, colors: IntArray, at: FloatArray): Shader =
            (gx * gx + gy * gy).let { n -> LinearGradient(x, y, x + gx / n, y + gy / n, colors, at, Shader.TileMode.CLAMP) }

        private fun white(a: Float) = 0xFFFFFF or ((a * 255 + 0.5f).toInt() shl 24)
        private fun cover(a: Float) = (GLASS and 0xFFFFFF) or ((a * 255 + 0.5f).toInt() shl 24)

        /** [color] as it's seen through the glass: three quarters of it. */
        private fun through(color: Int): Int {
            fun part(shift: Int) = (((color shr shift) and 0xFF) * 0.75f + ((GLASS shr shift) and 0xFF) * 0.25f + 0.5f).toInt() shl shift
            return (0xFF shl 24) or part(16) or part(8) or part(0)
        }

        /** How much of a blurred edge is gone [z] blur radii past it: the normal distribution (Abramowitz and Stegun 26.2.17). */
        internal fun gone(z: Float): Float {
            val x = abs(z)
            val t = 1 / (1 + 0.2316419f * x)
            val tail = 0.3989423f * exp(-x * x / 2) * t * (0.3193815f + t * (-0.3565638f + t * (1.7814779f + t * (-1.8212560f + t * 1.3302744f))))
            return if (z < 0) tail else 1 - tail
        }
    }
}
