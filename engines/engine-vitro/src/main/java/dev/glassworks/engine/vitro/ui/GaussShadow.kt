/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The blurred shadow of a round-cornered box as GeckoView draws it, for the bitmap [BoxShadows] keeps of it. A software canvas
 * can't: Skia puts three box blurs there in place of a Gauss one, each of whole px. At a deviation of 9 px that's as narrow as
 * 8.5, 3 of 255 levels stronger at the card and 4 fainter where it ends (#4418).
 *
 * Nothing is blurred here. A row of the box, blurred along the row, is a difference of two Gauss sums at its ends, and so is its share
 * of each row above and below. The box's straight part is one row, and its round corners a few dozen thin ones, so the time goes
 * by the bitmap's size and not by how wide the blur is.
 */
internal object GaussShadow {
    /** Paints the shadow of [shape] with [radii] (x and y of each corner, clockwise from the top left) and a blur of [sigma], without what's under [card]. */
    fun draw(canvas: Canvas, shape: RectF, radii: FloatArray, sigma: Float, color: Int, card: Outline?) {
        val (w, h) = canvas.width to canvas.height
        val alphas = alphas(w, h, shape, radii, asGecko(sigma), Color.alpha(color) / 255f, card)
        // A few rows at a time takes no room to speak of. As alphas, colored as they're drawn: Android 10 rounds colors of their own up to 3 levels off.
        val strip = Bitmap.createBitmap(w, ROWS, Bitmap.Config.ALPHA_8)
        val colors = IntArray(w * ROWS)
        val paint = Paint().apply { this.color = color or (0xFF shl 24) }
        for (y in 0 until h step ROWS) {
            for (i in colors.indices) colors[i] = alphas.getOrElse(y * w + i) { 0 }.toInt() shl 24
            strip.setPixels(colors, 0, w, 0, 0, w, ROWS)
            canvas.drawBitmap(strip, 0f, y.toFloat(), paint)
        }
        strip.recycle()
    }

    /**
     * The deviation GeckoView's picture has for one of [sigma]: it halves the box until the blur is at most 4 px (WebRender's
     * MAX_BLUR_STD_DEVIATION) and draws the blurred one large again. Both spread it a little: 9 px come out as 9.2.
     */
    internal fun asGecko(sigma: Float): Float {
        var by = 1f
        while (sigma / by > 4f) by *= 2f
        return sqrt(sigma * sigma + if (by == 1f) 1f / 12f else by * by / 4f)
    }

    /** A [w] x [h] px picture's alphas, row by row. */
    internal fun alphas(w: Int, h: Int, shape: RectF, radii: FloatArray, sigma: Float, strength: Float, card: Outline? = null): ByteArray {
        val out = ByteArray(w * h)
        val outline = Outline(shape, radii)
        // Most are as wide on the left as on the right: half of each row is enough.
        val half = if (outline.mirrored && shape.left + shape.right == w.toFloat()) (w + 1) / 2 else w
        val bands = bands(half, outline, sigma)
        val sum = FloatArray(w)
        for (y in 0 until h) {
            sum.fill(0f)
            for (b in bands) {
                val share = upTo((b.to - y - 0.5f) / sigma) - upTo((b.from - y - 0.5f) / sigma)
                if (share < LEAST) continue
                val row = b.row
                for (x in 0 until half) sum[x] += share * row[x]
            }
            for (x in half until w) sum[x] = sum[w - 1 - x]
            card?.cutFrom(sum, y)
            for (x in 0 until w) out[y * w + x] = (sum[x] * strength * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
        return out
    }

    private fun bands(w: Int, shape: Outline, sigma: Float): List<Band> {
        val box = shape.box
        val bands = ArrayList<Band>()
        fun band(from: Float, to: Float) {
            val left = shape.left(from, to)
            val right = shape.right(from, to)
            if (to > from && right > left) bands += Band(from, to, FloatArray(w) { upTo((right - it - 0.5f) / sigma) - upTo((left - it - 0.5f) / sigma) })
        }
        // As long along the curve as half the deviation: thin where it's flat, so that it's a stair too fine to show.
        fun curved(edge: Float, size: Float, inward: Int) {
            val n = ceil(Math.PI.toFloat() / 2 * max(size, shape.widest) / (sigma / 2f)).toInt()
            fun at(i: Int) = edge + inward * size * (1f - cos(Math.PI.toFloat() / 2 * i / n))
            if (size > 0f) for (i in 0 until n) band(min(at(i), at(i + 1)), max(at(i), at(i + 1)))
        }
        val above = min(shape.above, box.height())
        val below = min(shape.below, box.height() - above)
        curved(box.top, above, 1)
        band(box.top + above, box.bottom - below)
        curved(box.bottom, below, -1)
        return bands
    }

    /** The box from y [from] to [to], as one rectangle, blurred along its rows. */
    private class Band(val from: Float, val to: Float, val row: FloatArray)

    /** A [box] with round corners of [radii], and where its sides are. */
    internal class Outline(val box: RectF, radii: FloatArray) {
        private val fit = fit(box, radii)
        private val topLeft = Corner(radii[0] * fit, radii[1] * fit)
        private val topRight = Corner(radii[2] * fit, radii[3] * fit)
        private val bottomRight = Corner(radii[4] * fit, radii[5] * fit)
        private val bottomLeft = Corner(radii[6] * fit, radii[7] * fit)

        val mirrored = topLeft == topRight && bottomLeft == bottomRight

        /** How much of its height has a round corner, at the top and at the bottom. */
        val above = max(topLeft.ry, topRight.ry)
        val below = max(bottomLeft.ry, bottomRight.ry)

        val widest = maxOf(topLeft.rx, topRight.rx, max(bottomLeft.rx, bottomRight.rx))

        /** Its left side on average, from y [from] to [to], both in the box. */
        fun left(from: Float, to: Float) = box.left + max(topLeft.inset(from - box.top, to - box.top), bottomLeft.inset(box.bottom - to, box.bottom - from))

        fun right(from: Float, to: Float) = box.right - max(topRight.inset(from - box.top, to - box.top), bottomRight.inset(box.bottom - to, box.bottom - from))

        /**
         * Takes what this covers of each px out of [row], the px row at [y]. Worked out, as a clip has steps along the corners on a
         * hardware canvas, and Skia only counts 16 points of each px of a path this small.
         */
        fun cutFrom(row: FloatArray, y: Int) {
            if (y + 1 <= box.top || y >= box.bottom) return
            val covered = FloatArray(row.size)
            val straight = y >= box.top + above && y + 1 <= box.bottom - below
            val n = if (straight) 1 else 8
            for (i in 0 until n) {
                val from = max(y + i / n.toFloat(), box.top)
                val to = min(y + (i + 1) / n.toFloat(), box.bottom)
                if (to <= from) continue
                val left = left(from, to)
                val right = right(from, to)
                for (x in max(0, left.toInt())..min(row.size - 1, right.toInt())) covered[x] += (to - from) * (min(x + 1f, right) - max(x.toFloat(), left)).coerceAtLeast(0f)
            }
            for (x in row.indices) row[x] *= (1f - covered[x]).coerceAtLeast(0f)
        }
    }

    private data class Corner(val rx: Float, val ry: Float) {
        /** How far the curve is from the side on average, from [from] to [to] px past the box's edge. */
        fun inset(from: Float, to: Float): Float {
            if (rx <= 0f || from >= ry) return 0f
            val end = min(to, ry)
            val wide = area(1f - from / ry) - area(1f - end / ry)
            return rx * ((end - from) - wide * ry) / (to - from)
        }

        /** The area under a quarter circle of radius 1, up to [t]. */
        private fun area(t: Float): Float = (t * sqrt(max(0f, 1f - t * t)) + asin(min(1f, t))) / 2f
    }

    /** How much smaller corners are that don't fit beside each other (CSS Backgrounds 3, §4.5), as a path's are. */
    private fun fit(box: RectF, r: FloatArray): Float {
        fun of(size: Float, a: Float, b: Float) = if (a + b > size) size / (a + b) else 1f
        return minOf(of(box.width(), r[0], r[2]), of(box.height(), r[3], r[5]), minOf(of(box.width(), r[4], r[6]), of(box.height(), r[7], r[1])))
    }

    private const val ROWS = 16

    /** A share of a row too small to show: all that's left out together is a tenth of a level. */
    private const val LEAST = 2e-5f
    private const val FARTHEST = 5f
    private const val PER_DEVIATION = 256

    /** The share of a Gauss curve up to each 256th of a deviation, from -[FARTHEST] to [FARTHEST]. */
    private val curve = FloatArray((2 * FARTHEST * PER_DEVIATION).toInt() + 2).also { c ->
        fun at(i: Double) = (i / PER_DEVIATION - FARTHEST).let { exp(-it * it / 2) } / sqrt(2 * Math.PI)
        var sum = 0.0
        for (i in 1 until c.size) {
            sum += (at(i - 1.0) + 4 * at(i - 0.5) + at(i.toDouble())) / 6 / PER_DEVIATION
            c[i] = min(1.0, sum).toFloat()
        }
    }

    /** The share of a Gauss curve up to [x] deviations. */
    private fun upTo(x: Float): Float {
        if (x <= -FARTHEST) return 0f
        if (x >= FARTHEST) return 1f
        val at = (x + FARTHEST) * PER_DEVIATION
        val i = at.toInt()
        return curve[i] + (curve[i + 1] - curve[i]) * (at - i)
    }
}
