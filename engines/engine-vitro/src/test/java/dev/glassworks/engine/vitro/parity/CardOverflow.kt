/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * How far a card's own ink runs past its cell on a packed device screen, so the card that draws an overflow answers for
 * it (#3043).
 *
 * A crop judges a card's cell and [NeighbourSpill]'s margin round it, and leaves out ink that comes in across the crop's
 * outer edge ([NeighbourSpill.entering]). So an overflow longer than the margin is judged in neither crop: not in its
 * owner's, where it crosses the edge, nor in its neighbour's, where it comes in. A w150 alarm panel's "Arming" pill ran
 * further past its card in Vitro than in HA (#3042), and only the chips card packed beside it failed.
 *
 * [extents] measures, on the full screen image, how far ink runs out from each side of a card's cell, and [worst]
 * compares HA's and Vitro's past the margin: the `overflow` gate fails the owner when they differ by at least
 * [ParityGates.MAX_OVERFLOW_PX].
 */
internal object CardOverflow {
    /** The sides, in [extents]' order. */
    val SIDES = listOf("left", "top", "right", "bottom")

    /**
     * How far the card's ink runs past each side of [cell] (screen px, x, y, w, h) on a [w] x [h] screen [px]: device
     * px, left, top, right, bottom. Along each side, the most of its rows (or columns): the run of ink from the cell's
     * edge outwards, each pixel counted by how much of it the ink covers. A run that crosses the whole gap into another
     * cell ([others]) belongs to the card it runs deeper into: a neighbour's pill that reaches 2 px into this card is the
     * neighbour's overflow, not this card's.
     */
    fun extents(px: IntArray, w: Int, h: Int, cell: IntArray, others: List<IntArray>): DoubleArray {
        return DoubleArray(4) { side ->
            val (from, until) = if (side % 2 == 0) cell[1] to cell[1] + cell[3] else cell[0] to cell[0] + cell[2]
            val ends = corner(px, w, h, cell, side, from - 1 - RING) to corner(px, w, h, cell, side, until + RING)
            fun bg(p: Int): Int = mix(ends.first, ends.second, if (until - from <= 1) 0.0 else (p - from).toDouble() / (until - from - 1))
            var most = 0.0
            for (p in max(0, from) until min(if (side % 2 == 0) h else w, until)) most = max(most, run(px, w, h, cell, others, bg(p), side, p))
            most
        }
    }

    /**
     * The worst difference between [web]'s and [vitro]'s [extents] past the margin ([m] px, which the crops judge), device
     * px, and its side.
     */
    fun worst(web: DoubleArray, vitro: DoubleArray, m: Int): Pair<Double, String> {
        var worst = 0.0
        var side = SIDES[0]
        for (s in 0 until 4) {
            val d = abs(max(0.0, vitro[s] - m) - max(0.0, web[s] - m))
            if (d > worst) { worst = d; side = SIDES[s] }
        }
        return worst to side
    }

    /** Pixel [k] px out from [cell]'s [side] at [p] along it (a negative [k] is inside, -1 the cell's edge pixel), or -1. */
    private fun at(w: Int, h: Int, cell: IntArray, side: Int, p: Int, k: Int): Int {
        val (x, y) = when (side) {
            0 -> cell[0] - 1 - k to p
            1 -> p to cell[1] - 1 - k
            2 -> cell[0] + cell[2] + k to p
            else -> p to cell[1] + cell[3] + k
        }
        return if (x in 0 until w && y in 0 until h) y * w + x else -1
    }

    /** How far out from [side] another cell starts at [p], px, or none. */
    private fun gap(cell: IntArray, others: List<IntArray>, side: Int, p: Int): Int = others.mapNotNull { r ->
        when (side) {
            0 -> (cell[0] - (r[0] + r[2])).takeIf { p in r[1] until r[1] + r[3] && it >= 0 }
            1 -> (cell[1] - (r[1] + r[3])).takeIf { p in r[0] until r[0] + r[2] && it >= 0 }
            2 -> (r[0] - (cell[0] + cell[2])).takeIf { p in r[1] until r[1] + r[3] && it >= 0 }
            else -> (r[1] - (cell[1] + cell[3])).takeIf { p in r[0] until r[0] + r[2] && it >= 0 }
        }
    }.minOrNull() ?: Int.MAX_VALUE

    private fun run(px: IntArray, w: Int, h: Int, cell: IntArray, others: List<IntArray>, bg: Int, side: Int, p: Int): Double {
        fun diff(i: Int) = if (i < 0) 0 else channelDiff(px[i], bg)
        val cap = gap(cell, others, side, p)
        // Each pixel of the run counts by how much of it the ink covers: its distance from the background over the
        // run's strongest. A half-covered end adds half a px, as it does to where GeckoView's antialiased edge falls.
        var peak = diff(at(w, h, cell, side, p, -1))
        var k = 0
        while (k < cap) {
            val d = diff(at(w, h, cell, side, p, k))
            if (d <= NeighbourSpill.EDGE_INK) break
            peak = max(peak, d)
            k++
        }
        if (k < cap) {
            if (peak <= 0) return 0.0
            var covered = 0.0
            for (i in 0..k) covered += min(1.0, diff(at(w, h, cell, side, p, i)).toDouble() / peak)
            return covered
        }
        // Across the whole gap: the card it runs deeper into owns it.
        fun depth(step: Int, start: Int): Int {
            var n = 0
            while (n < MAX_DEPTH && diff(at(w, h, cell, side, p, start + step * n)) > NeighbourSpill.EDGE_INK) n++
            return n
        }
        val theirs = depth(1, cap)
        val ours = depth(-1, -1)
        return if (theirs > ours) 0.0 else (cap + theirs).toDouble()
    }

    /** How deep into a cell [run] follows a run that crosses the gap, px: past a pill's length, short of a card's. */
    private const val MAX_DEPTH = 400

    /**
     * The background at [p] along [side], [RING] px out: the median of the 3 x 3 px there, diagonal to the cell's corner
     * when [p] is just past its ends, where no overflow of the card's side runs. Along a side, the background runs
     * between its two corners ([mix]), so a gradient behind the cards isn't ink.
     */
    private fun corner(px: IntArray, w: Int, h: Int, cell: IntArray, side: Int, p: Int): Int {
        val near = (-1..1).flatMap { dp -> (-1..1).mapNotNull { dk -> at(w, h, cell, side, p + dp, RING + dk).takeIf { it >= 0 }?.let { px[it] } } }
        if (near.isEmpty()) return 0
        fun median(shift: Int) = near.map { (it shr shift) and 0xFF }.sorted()[near.size / 2]
        return (0xFF shl 24) or (median(16) shl 16) or (median(8) shl 8) or median(0)
    }

    private fun mix(c0: Int, c1: Int, t: Double): Int {
        fun ch(shift: Int) = Math.round(((c0 shr shift) and 0xFF) * (1 - t) + ((c1 shr shift) and 0xFF) * t).toInt()
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private const val RING = 4

    private fun channelDiff(p: Int, bg: Int): Int =
        max(abs(((p shr 16) and 0xFF) - ((bg shr 16) and 0xFF)), max(abs(((p shr 8) and 0xFF) - ((bg shr 8) and 0xFF)), abs((p and 0xFF) - (bg and 0xFF))))
}
