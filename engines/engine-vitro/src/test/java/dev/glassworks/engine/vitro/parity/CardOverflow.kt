/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import java.util.BitSet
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

    /** What [measure] finds on one screen. Stub before the #3078 review fix: owns nothing. */
    class Reach(val extents: DoubleArray, private val own: BitSet, private val w: Int, private val h: Int) {
        fun owns(x: Int, y: Int): Boolean = x in 0 until w && y in 0 until h && own[y * w + x]
    }

    fun measure(px: IntArray, w: Int, h: Int, cell: IntArray, others: List<IntArray>): Reach = Reach(extents(px, w, h, cell, others), BitSet(), w, h)

    /**
     * How far the card's ink runs past each side of [cell] (screen px, x, y, w, h) on a [w] x [h] screen [px]: device
     * px, left, top, right, bottom: the farthest pixel of the ink connected to the cell's edge (8-connected, inside the
     * gap), the antialiased end counted by how much of it the ink covers ([reach]). A run that crosses the whole gap into
     * another cell ([others]) belongs to the card it runs deeper into: a neighbour's pill that reaches 2 px into this card
     * is the neighbour's overflow, not this card's.
     */
    fun extents(px: IntArray, w: Int, h: Int, cell: IntArray, others: List<IntArray>): DoubleArray {
        return DoubleArray(4) { side ->
            val (from, until) = if (side % 2 == 0) cell[1] to cell[1] + cell[3] else cell[0] to cell[0] + cell[2]
            val ends = corner(px, w, h, cell, side, from - 1 - RING) to corner(px, w, h, cell, side, until + RING)
            fun bg(p: Int): Int = mix(ends.first, ends.second, if (until - from <= 1) 0.0 else (p - from).toDouble() / (until - from - 1))
            val lo = max(0, from)
            val hi = min(if (side % 2 == 0) h else w, until)
            var most = 0.0
            // A row whose run crosses the gap into a neighbour that it runs deeper into is the neighbour's: [reach]
            // leaves it out, so the victim never owns the neighbour's pill.
            val theirs = BooleanArray(max(0, hi - lo))
            for (p in lo until hi) {
                val a = across(px, w, h, cell, others, bg(p), side, p)
                if (a < 0) theirs[p - lo] = true else most = max(most, a)
            }
            max(most, reach(px, w, h, cell, others, ::bg, side, lo, hi, theirs))
        }
    }

    /**
     * How far the ink connected to [cell]'s [side] runs out into the gap, px: its farthest pixel, plus that pixel's share
     * and the next one's of the ink ([lo] until [hi] along the side, never into another cell). Not one row's run: which
     * raster row a curve's stroke breaks on differs between the engines, and the longest single row hung on it (#3078: a
     * w150 clock-weather card's ring past its right edge read 14.2 px against 12.8, drawn to the same point). A solid
     * pill measures as a row's run does.
     */
    private fun reach(
        px: IntArray, w: Int, h: Int, cell: IntArray, others: List<IntArray>, bg: (Int) -> Int, side: Int, lo: Int, hi: Int, theirs: BooleanArray,
    ): Double {
        if (hi <= lo) return 0.0
        val caps = IntArray(hi - lo) { if (theirs[it]) 0 else min(MAX_DEPTH, gap(cell, others, side, lo + it)) }
        fun diff(p: Int, k: Int): Int {
            val i = at(w, h, cell, side, p, k)
            return if (i < 0) 0 else channelDiff(px[i], bg(p))
        }
        val depth = caps.max()
        if (depth <= 0) return 0.0
        val rows = hi - lo
        val seen = BooleanArray(rows * depth)
        val queue = IntArray(rows * depth)
        var tail = 0
        var peak = 0
        for (r in 0 until rows) {
            peak = max(peak, diff(lo + r, -1))
            if (caps[r] > 0 && diff(lo + r, 0) > NeighbourSpill.EDGE_INK) { seen[r * depth] = true; queue[tail++] = r * depth }
        }
        if (tail == 0) return 0.0
        var head = 0
        while (head < tail) {
            val at = queue[head++]
            val r = at / depth; val k = at % depth
            peak = max(peak, diff(lo + r, k))
            for (dr in -1..1) for (dk in -1..1) {
                val nr = r + dr; val nk = k + dk
                if (nr !in 0 until rows || nk < 0 || nk >= caps[nr]) continue
                val n = nr * depth + nk
                if (seen[n] || diff(lo + nr, nk) <= NeighbourSpill.EDGE_INK) continue
                seen[n] = true
                queue[tail++] = n
            }
        }
        var best = 0.0
        for (i in 0 until tail) {
            val r = queue[i] / depth; val k = queue[i] % depth
            val next = diff(lo + r, k + 1)
            val end = k + min(1.0, diff(lo + r, k).toDouble() / peak) + if (next <= NeighbourSpill.EDGE_INK) min(1.0, next.toDouble() / peak) else 0.0
            best = max(best, end)
        }
        return best
    }

    /**
     * The worst difference between [web]'s and [vitro]'s [extents] past the margin ([m] px, which the crops judge), device
     * px to a thousandth, and its side. The extents add antialiased shares, so a whole px between them comes out a hair
     * over or under in floating point (1.0000000000000018 for #3082's tile icons), and the gate compares at a px.
     */
    fun worst(web: DoubleArray, vitro: DoubleArray, m: Int): Pair<Double, String> {
        var worst = 0.0
        var side = SIDES[0]
        for (s in 0 until 4) {
            val d = Math.round(abs(max(0.0, vitro[s] - m) - max(0.0, web[s] - m)) * 1000) / 1000.0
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

    /**
     * A run of ink from [cell]'s [side] at [p] that crosses the whole gap into another cell: its length into that cell's
     * edge and as far as it goes in, when it runs no deeper there than into this card; -1 when it runs deeper there (the
     * neighbour's); 0 for a run that ends in the gap ([reach] measures those).
     */
    private fun across(px: IntArray, w: Int, h: Int, cell: IntArray, others: List<IntArray>, bg: Int, side: Int, p: Int): Double {
        fun diff(i: Int) = if (i < 0) 0 else channelDiff(px[i], bg)
        val cap = gap(cell, others, side, p)
        if (cap == Int.MAX_VALUE) return 0.0
        for (k in 0 until cap) if (diff(at(w, h, cell, side, p, k)) <= NeighbourSpill.EDGE_INK) return 0.0
        // Across the whole gap: the card it runs deeper into owns it.
        fun depth(step: Int, start: Int): Int {
            var n = 0
            while (n < MAX_DEPTH && diff(at(w, h, cell, side, p, start + step * n)) > NeighbourSpill.EDGE_INK) n++
            return n
        }
        val theirs = depth(1, cap)
        val ours = depth(-1, -1)
        return if (theirs > ours) -1.0 else (cap + theirs).toDouble()
    }

    /** How deep into a cell [across] follows a run that crosses the gap, and how far [reach] looks out, px: past a pill's length, short of a card's. */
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
