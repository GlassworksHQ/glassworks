/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import dev.glassworks.engine.vitro.ui.BoxShadow
import dev.glassworks.engine.vitro.ui.BoxShadows
import dev.glassworks.engine.vitro.ui.GaussShadow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sqrt

/** Whether the px at [x], [y] is one that [box]'s edge with corners of [r] goes through or passes: Skia looks at 16 points in those of a small path. */
internal fun atRoundEdge(x: Int, y: Int, box: RectF, r: Float): Boolean {
    val dx = abs(x + 0.5f - box.centerX()) - (box.width() / 2 - r)
    val dy = abs(y + 0.5f - box.centerY()) - (box.height() / 2 - r)
    return abs(hypot(maxOf(dx, 0f), maxOf(dy, 0f)) + minOf(maxOf(dx, dy), 0f) - r) < 1.3f
}

/** The blur of a kept shadow is the browser's, and its edge at the card is smooth (#4418). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GaussShadowTest {
    private val scales = listOf(1f, 1.33f, 1.5f, 2f, 2.625f)

    @After fun cleanUp() = BoxShadows.tiles.clear()

    /** [css] kept and copied round a [w] x [h] px box at [pad], [pad], alone. */
    private fun kept(css: String, dp: Float, r: Float, w: Int, h: Int, pad: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w + 2 * pad, h + 2 * pad, Bitmap.Config.ARGB_8888)
        BoxShadows(BoxShadows.parse(css, Color.BLACK)!!, dp, r).draw(Canvas(bmp), RectF(pad.toFloat(), pad.toFloat(), (pad + w).toFloat(), (pad + h).toFloat()), FloatArray(8) { r })
        assertTrue("$css is kept", BoxShadows.tiles.isNotEmpty())
        return bmp
    }

    /**
     * The glow of `bubble-card-theme-border` under, over and beside the card in Home Assistant's own picture at 1.5x, levels off
     * the page (run 53129640699's b048). Three box blurs were 4 off in the tail.
     */
    @Test fun aGlowIsAsStrongAsInHomeAssistant() {
        val below = listOf(213, 208, 202, 196, 190, 183, 173, 164, 155, 145, 135, 124, 114, 103, 95, 84, 75, 66, 58, 50, 42, 36, 31, 26, 21, 17, 14, 12, 9, 7)
        val above = listOf(57, 49, 42, 36, 31, 25, 21, 17, 14, 11, 9, 7, 6, 4, 3, 3, 2, 1, 1, 0)
        val bmp = kept("0 6px 12px 2px #ff5722", 1.5f, 57f, 700, 400, 60)
        fun glow(y: Int) = Color.alpha(bmp.getPixel(410, y)) * 238 / 255.0
        val off = below.mapIndexed { k, v -> glow(460 + k) - v } + above.mapIndexed { k, v -> glow(59 - k) - v }
        assertTrue("at most ${off.maxOf { abs(it) }}: $off", off.all { abs(it) <= 2.5 })
        assertEquals("on average", 0.0, off.sumOf { abs(it) } / off.size, 0.8)
    }

    /** A plain two-way Gauss blur of the shape, worked out 3 times as fine as the px, whose middles it gives: on px alone it depends on where in one an edge is. */
    private fun blurred(w: Int, h: Int, shape: RectF, radii: FloatArray, sigma: Float): Array<DoubleArray> {
        /** How far the curve of corner [c] is from the side at [y]. */
        fun inset(c: Int, y: Double): Double {
            val (rx, ry) = radii[2 * c] to radii[2 * c + 1]
            val over = if (c < 2) shape.top + ry - y else y - (shape.bottom - ry)
            return if (over <= 0 || rx == 0f) 0.0 else rx * (1 - sqrt(1 - (over / ry) * (over / ry)))
        }
        val mask = Array(3 * h) { DoubleArray(3 * w) }
        for (line in 0 until 48 * h) {
            val y = (line + 0.5) / 48
            if (y <= shape.top || y >= shape.bottom) continue
            val left = 3 * (shape.left + maxOf(inset(0, y), inset(3, y)))
            val right = 3 * (shape.right - maxOf(inset(1, y), inset(2, y)))
            for (x in 0 until 3 * w) mask[line / 16][x] += (minOf(x + 1.0, right) - maxOf(x.toDouble(), left)).coerceAtLeast(0.0) * 255 / 16
        }
        val n = ceil(3 * 4.5f * sigma).toInt()
        val k = DoubleArray(2 * n + 1) { exp(-((it - n) * (it - n)) / (18.0 * sigma * sigma)) }.let { k -> k.sum().let { all -> DoubleArray(k.size) { k[it] / all } } }
        fun along(at: Int, size: Int, of: (Int) -> Double): Double {
            var sum = 0.0
            for (i in maxOf(0, at - n)..minOf(size - 1, at + n)) sum += k[i - at + n] * of(i)
            return sum
        }
        val across = Array(3 * h) { y -> DoubleArray(w) { x -> along(3 * x + 1, 3 * w) { mask[y][it] } } }
        return Array(h) { y -> DoubleArray(w) { x -> along(3 * y + 1, 3 * h) { across[it][x] } } }
    }

    private fun worst(w: Int, h: Int, shape: RectF, radii: FloatArray, sigma: Float, drawn: FloatArray = radii): Double {
        val want = blurred(w, h, shape, drawn, sigma)
        val got = GaussShadow.alphas(w, h, shape, radii, sigma, 1f)
        return (0 until w * h).maxOf { abs((got[it].toInt() and 255) - want[it / w][it % w]) }
    }

    @Test fun everyPixelIsTheBlurOfTheShape() {
        for (dp in scales) for ((blur, r) in listOf(4f to 12f, 9f to 38f, 12f to 0f, 16f to 24f)) {
            val sigma = blur * dp / 2
            val at = ceil(3 * sigma)
            val shape = RectF(at + 0.25f, at, at + ceil(90 * dp), at + ceil(80 * dp) - 0.375f)
            val worst = worst((shape.right + at).toInt(), ceil(shape.bottom + at).toInt(), shape, FloatArray(8) { r * dp }, sigma)
            assertTrue("$blur px, corners of $r at $dp: $worst of 255 off", worst <= 1.0)
        }
    }

    /** Corners of their own, and ones that don't fit beside each other: smaller, all by as much, as a path's. */
    @Test fun unevenAndOversizedCornersAreAPathsOwn() {
        val shape = RectF(30f, 30f, 190f, 150f)
        val uneven = worst(220, 180, shape, floatArrayOf(40f, 20f, 0f, 0f, 30f, 60f, 10f, 10f), 4f)
        assertTrue("$uneven of 255 off", uneven <= 1.0)
        val oversized = worst(220, 180, shape, FloatArray(8) { 90f }, 4f, drawn = FloatArray(8) { 60f })
        assertTrue("$oversized of 255 off", oversized <= 1.0)
    }

    /** Along a round corner each px has as much of the glow as the card leaves of it: none of a stair. */
    @Test fun theCardIsCutOutSmoothly() {
        for (dp in scales) for (css in listOf("0 6px 12px 2px #ff5722", "0 0 10px 4px #ff5722", "4px -3px 6px 3px #ff5722, 0 0 20px 6px #ff5722", "0 8px 6px -2px #ff5722")) {
            BoxShadows.tiles.clear()
            val r = ceil(30 * dp)
            val size = (120 * dp).toInt()
            val pad = (48 * dp).toInt()
            val cut = kept(css, dp, r, size, size, pad)
            var partly = 0
            for (y in pad + size - r.toInt() until pad + size) for (x in pad until pad + r.toInt()) {
                // How much of the px the card covers goes by how far its curve is from the middle.
                val (cx, cy) = pad + r - x - 0.5 to pad + size - r - y - 0.5
                val covered = r - hypot(cx, cy) + 0.5
                if (covered >= 1.3) assertEquals("$css at $dp: nothing under the card at $x, $y", 0, Color.alpha(cut.getPixel(x, y)))
                if (covered <= 0.1 || covered >= 0.9) continue
                // The px next to it straight out from the corner's center is all glow.
                val out = hypot(cx, cy).let { d -> Color.alpha(cut.getPixel(x - (1.6 * cx / d).toInt(), y - (1.6 * cy / d).toInt())) }
                val here = Color.alpha(cut.getPixel(x, y)) / 255.0
                if (out > 40) { partly++; assertEquals("$css at $dp: $x, $y, $covered covered", (1 - covered) * out / 255, here, 0.16) }
            }
            assertTrue("$css at $dp has an edge: $partly", partly > 8)
        }
    }

    /** A see-through card, a player's button and a wide one at every scale: the copies are what the blur of the whole box is. */
    @Test fun theCopiesAreTheWholeBoxesBlur() {
        for (dp in scales) for ((css, r) in listOf("0 2px 6px rgba(0,0,0,0.4)" to 25f, "0 6px 12px 2px #ff5722" to 38f, "0 14px 38px rgba(0,0,0,0.34)" to 16f, "10px 10px 10px -10px rgba(0,0,0,0.5)" to 12f)) {
            BoxShadows.tiles.clear()
            val l: BoxShadow = BoxShadows.parse(css, Color.BLACK)!!.single()
            val pad = (80 * dp).toInt()
            val w = (300 * dp).toInt()
            val h = (160 * dp).toInt()
            val radius = r * dp
            val bmp = kept(css, dp, radius, w, h, pad)
            val shape = RectF(pad - l.spread * dp + l.dx * dp, pad - l.spread * dp + l.dy * dp, pad + w + l.spread * dp + l.dx * dp, pad + h + l.spread * dp + l.dy * dp)
            val rs = if (l.spread < 0) (radius + l.spread * dp).coerceAtLeast(0f) else radius + l.spread * dp
            val whole = GaussShadow.alphas(bmp.width, bmp.height, shape, FloatArray(8) { rs }, GaussShadow.asGecko(l.blur * dp / 2), Color.alpha(l.color) / 255f)
            var worst = 0
            for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
                if (x in pad - 1..pad + w && y in pad - 1..pad + h) continue // the card, and the px it covers in part
                worst = maxOf(worst, abs(Color.alpha(bmp.getPixel(x, y)) - (whole[y * bmp.width + x].toInt() and 255)))
            }
            assertTrue("$css at $dp: $worst of 255 off", worst <= 2)
        }
    }
}
