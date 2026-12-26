/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A fill in a color the other side doesn't have there: a calendar's bar magenta where HA's is green.
 *
 * It takes each [SQUARE] px square that's one flat color on one side, and asks how far the nearest color is on the other
 * side within [NEAR] px of it; both ways, so a fill only one side draws counts too. The answer is the worst of them, in
 * the color distance of [ParityDiff.yiq] (0 to 1), and where it is. A text cut a letter earlier, a card a few px lower
 * and a corner the PC doesn't clip all have their colors nearby, so they don't count, and a small dot isn't averaged with
 * what's round it, as [PixelDiff.region]'s 16 px squares do.
 *
 * What it doesn't see: two close colors (amber for orange is 0.11 at its largest, amber for yellow 0.14), two fills
 * swapped within [NEAR] px, and lines thinner than [SQUARE] px.
 */
object StrayColor {
    /**
     * The worst fill: how far its [color] is from the [nearest] one the other side has near it, where it is ([at], null when
     * nothing is further off than what counts as the same), what the other side [has] at that place, and whether the fill is
     * the first picture's.
     */
    data class Found(val delta: Double, val at: Rect? = null, val color: Int = 0, val nearest: Int = 0, val has: Int = nearest, val ofFirst: Boolean = true)

    /** The most a color may lie from its nearest on the other side ([ColorCheck] on the host, the `stray` check in the app). */
    const val LIMIT = 0.10

    /** The side of a flat square, CSS px. One fits in a 4 px bar and in an 8 px dot. */
    const val SQUARE = 3

    /** How far away the other side's color may be, CSS px. */
    const val NEAR = 12

    /** The most a flat square's samples may differ, per channel. */
    private const val FLAT = 8

    /** Under this distance two colors are the same here, and the square needs no look at what's round it. */
    private const val SAME = 0.03

    /** The same in one channel: with no channel further apart than this, no two colors are [SAME] apart. */
    private const val CLOSE = 5

    /** The places [NEAR] px each way, from the square's own outwards: what moved a little is found at once. */
    private val NEARBY = IntArray(2 * NEAR + 1) { if (it % 2 == 0) it / 2 else -(it + 1) / 2 }

    /** [a] and [b]: both sides at one sample per CSS px, [w] x [h] ([ParityDiff.downsample]). Squares in a mask are left out. */
    fun worst(a: IntArray, b: IntArray, w: Int, h: Int, masked: List<Rect> = emptyList()): Found {
        if (w < SQUARE || h < SQUARE) return Found(0.0)
        val meanA = means(a, w, h)
        val meanB = means(b, w, h)
        val hidden = BooleanArray(meanA.size)
        val across = w - SQUARE + 1
        val down = h - SQUARE + 1
        for (m in masked) for (y in max(0, m.top - SQUARE + 1) until min(down, m.bottom)) for (x in max(0, m.left - SQUARE + 1) until min(across, m.right)) hidden[y * across + x] = true
        val one = side(a, b, w, meanA, meanB, across, down, hidden, 0.0)
        val other = side(b, a, w, meanB, meanA, across, down, hidden, one.delta)
        return if (other.at != null) other.copy(ofFirst = false) else one
    }

    /** The worst flat square of [px] past [floor], against the squares of the other side; null when none is. */
    private fun side(px: IntArray, otherPx: IntArray, w: Int, own: IntArray, other: IntArray, across: Int, down: Int, hidden: BooleanArray, floor: Double): Found {
        var worst = max(floor, SAME).let { it * it }
        var at: Rect? = null
        for (y in 0 until down) for (x in 0 until across) {
            val i = y * across + x
            if (close(own[i], other[i]) || hidden[i] || ParityDiff.yiq(own[i], other[i]) <= worst || !flat(px, w, x, y)) continue
            val best = nearest(own[i], otherPx, w, other, across, down, hidden, x, y, worst)
            if (best > worst) {
                worst = best
                at = Rect(x, y, x + SQUARE, y + SQUARE)
            }
        }
        val r = at ?: return Found(floor)
        val color = own[r.top * across + r.left]
        return Found(sqrt(worst), r, color, nearestColor(color, otherPx, w, other, across, down, hidden, r.left, r.top), other[r.top * across + r.left])
    }

    /**
     * The smallest squared distance from [color] to [other]'s squares within [NEAR] of ([x], [y]), and to the one px in the
     * middle of each: a shape 3 or 4 px thick that sits half a px off has no square of its own color, but a px of it. Stops
     * at one within [enough].
     */
    private fun nearest(color: Int, px: IntArray, w: Int, other: IntArray, across: Int, down: Int, hidden: BooleanArray, x: Int, y: Int, enough: Double): Double {
        var best = Double.MAX_VALUE
        for (dy in NEARBY) {
            val yy = y + dy
            if (yy < 0 || yy >= down) continue
            for (dx in NEARBY) {
                val xx = x + dx
                // Masked pixels never excuse a color.
                if (xx < 0 || xx >= across || hidden[yy * across + xx]) continue
                best = min(best, ParityDiff.yiq(color, other[yy * across + xx]))
                if (best > enough) best = min(best, ParityDiff.yiq(color, px[(yy + SQUARE / 2) * w + xx + SQUARE / 2]))
                if (best <= enough) return best
            }
        }
        return if (best == Double.MAX_VALUE) 0.0 else best
    }

    /** The color [nearest] measured to, for the report. */
    private fun nearestColor(color: Int, px: IntArray, w: Int, other: IntArray, across: Int, down: Int, hidden: BooleanArray, x: Int, y: Int): Int {
        val near = ArrayList<Int>()
        for (yy in max(0, y - NEAR)..min(down - 1, y + NEAR)) for (xx in max(0, x - NEAR)..min(across - 1, x + NEAR)) {
            if (hidden[yy * across + xx]) continue
            near += other[yy * across + xx]
            near += px[(yy + SQUARE / 2) * w + xx + SQUARE / 2]
        }
        return near.minByOrNull { ParityDiff.yiq(color, it) } ?: color
    }

    private fun close(a: Int, b: Int): Boolean = a == b ||
        abs((a shr 16 and 0xFF) - (b shr 16 and 0xFF)) <= CLOSE && abs((a shr 8 and 0xFF) - (b shr 8 and 0xFF)) <= CLOSE && abs((a and 0xFF) - (b and 0xFF)) <= CLOSE

    private fun flat(px: IntArray, w: Int, x: Int, y: Int): Boolean {
        var lowR = 255; var lowG = 255; var lowB = 255
        var highR = 0; var highG = 0; var highB = 0
        for (yy in y until y + SQUARE) for (xx in x until x + SQUARE) {
            val p = px[yy * w + xx]
            val r = Color.red(p); val g = Color.green(p); val b = Color.blue(p)
            lowR = min(lowR, r); highR = max(highR, r)
            lowG = min(lowG, g); highG = max(highG, g)
            lowB = min(lowB, b); highB = max(highB, b)
        }
        return highR - lowR <= FLAT && highG - lowG <= FLAT && highB - lowB <= FLAT
    }

    /** The mean color of the [SQUARE] px square at each px, from running sums: along each row, then down each column. */
    private fun means(px: IntArray, w: Int, h: Int): IntArray {
        val across = w - SQUARE + 1
        val out = IntArray(across * (h - SQUARE + 1))
        val area = SQUARE * SQUARE
        // The sums of the last SQUARE rows' runs that start at each column, by row and in all.
        val rows = Array(SQUARE) { IntArray(across * 3) }
        val sum = IntArray(across * 3)
        for (y in 0 until h) {
            val row = rows[y % SQUARE]
            var r = 0; var g = 0; var b = 0
            for (x in 0 until w) {
                val p = px[y * w + x]
                r += p shr 16 and 0xFF; g += p shr 8 and 0xFF; b += p and 0xFF
                if (x >= SQUARE) {
                    val gone = px[y * w + x - SQUARE]
                    r -= gone shr 16 and 0xFF; g -= gone shr 8 and 0xFF; b -= gone and 0xFF
                }
                val i = (x - SQUARE + 1) * 3
                if (i < 0) continue
                sum[i] += r - row[i]; sum[i + 1] += g - row[i + 1]; sum[i + 2] += b - row[i + 2]
                row[i] = r; row[i + 1] = g; row[i + 2] = b
                if (y >= SQUARE - 1) out[(y - SQUARE + 1) * across + i / 3] = Color.rgb(sum[i] / area, sum[i + 1] / area, sum[i + 2] / area)
            }
        }
        return out
    }
}
