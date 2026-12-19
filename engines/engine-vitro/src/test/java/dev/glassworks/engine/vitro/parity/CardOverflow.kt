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
 * compares HA's and Vitro's past the margin: the `overflow` gate fails the owner when they differ by more than
 * [ParityGates.MAX_OVERFLOW_PX].
 */
internal object CardOverflow {
    /** The sides, in [extents]' order. */
    val SIDES = listOf("left", "top", "right", "bottom")

    /** What [measure] finds on one screen: [extents], and which pixels past the cell are the card's own ink ([owns]). */
    class Reach(val extents: DoubleArray, private val own: BitSet, private val w: Int, private val h: Int) {
        /** Whether screen pixel ([x], [y]) is ink of the card's own that [extents] followed out of its cell. */
        fun owns(x: Int, y: Int): Boolean = x in 0 until w && y in 0 until h && own[y * w + x]
    }

    /** [measure]'s extents alone. */
    fun extents(px: IntArray, w: Int, h: Int, cell: IntArray, others: List<IntArray>): DoubleArray = measure(px, w, h, cell, others).extents

    /**
     * How far the card's ink runs past each side of [cell] (screen px, x, y, w, h) on a [w] x [h] screen [px]: device
     * px, left, top, right, bottom ([Reach.extents]): the farthest pixel of the ink connected to the cell's edge
     * (8-connected, inside the gap), the antialiased end counted by how much of it the ink covers ([side]). Ink that
     * crosses the whole gap into another cell ([others]) belongs to the card it runs deeper into: a neighbour's pill that
     * reaches 2 px into this card is the neighbour's overflow, not this card's. With the pixels of the ink it counts as
     * the card's own ([Reach.owns]), which a crop then knows from a neighbour's coming in ([NeighbourSpill.entering]).
     */
    fun measure(px: IntArray, w: Int, h: Int, cell: IntArray, others: List<IntArray>): Reach {
        val own = BitSet(w * h)
        val ends = ends(px, w, h, cell)
        return Reach(DoubleArray(4) { side(px, w, h, cell, others, it, ends[it], own) }, own, w, h)
    }

    /** [side]'s span along [cell]: from, until. */
    private fun span(cell: IntArray, side: Int): Pair<Int, Int> = if (side % 2 == 0) cell[1] to cell[1] + cell[3] else cell[0] to cell[0] + cell[2]

    /**
     * The background at each side's two ends ([corner]), left, top, right, bottom. A corner read on another card's ink
     * isn't the background: a neighbour's pill just past a card's corner made the page itself look like ink along two
     * sides (run 50466191484). So the four corners and the four sides' middles, [RING] px out, are read, and when most of
     * them ([BG_MAJORITY]) agree within [NeighbourSpill.EDGE_INK], a corner that doesn't is read as that. Without such a
     * majority (a steep gradient behind the cards) each corner stands.
     */
    private fun ends(px: IntArray, w: Int, h: Int, cell: IntArray): List<IntArray> {
        val raw = List(4) { side ->
            val (from, until) = span(cell, side)
            intArrayOf(corner(px, w, h, cell, side, from - 1 - RING), corner(px, w, h, cell, side, until + RING))
        }
        val samples = listOf(raw[0][0], raw[0][1], raw[2][0], raw[2][1]) +
            List(4) { side -> span(cell, side).let { (from, until) -> corner(px, w, h, cell, side, (from + until) / 2) } }
        fun agree(c: Int) = samples.count { channelDiff(it, c) <= NeighbourSpill.EDGE_INK }
        val ref = samples.maxBy(::agree)
        if (agree(ref) < BG_MAJORITY) return raw
        return raw.map { e -> IntArray(2) { if (channelDiff(e[it], ref) > NeighbourSpill.EDGE_INK) ref else e[it] } }
    }

    /** How many of [ends]' 8 reads must agree for a corner that doesn't to be left out: most of them. */
    private const val BG_MAJORITY = 5

    /**
     * How far the ink connected to [cell]'s [side] runs out into the gap, px: its farthest pixel, plus that pixel's share
     * and the next one's of the ink, out to the next cell or the screen's edge, whichever is nearer. Not one row's run:
     * which raster row a curve's stroke breaks on differs between the engines, and the longest single row hung on it
     * (#3078: a w150 clock-weather card's ring past its right edge read 14.2 px against 12.8, drawn to the same point). A
     * solid pill measures as a row's run does.
     *
     * Each connected shape is one piece, and the card that owns it is decided for the whole of it: one that crosses the
     * whole gap into another cell is that cell's when it runs deeper into that cell, along a row, than into this one. A
     * neighbour's outline broken on some rows (still 8-connected) is the neighbour's as its unbroken pill is. Its pixels
     * go into [own] when it is this card's. The background along the side runs between its [ends].
     */
    private fun side(px: IntArray, w: Int, h: Int, cell: IntArray, others: List<IntArray>, side: Int, ends: IntArray, own: BitSet): Double {
        val (from, until) = span(cell, side)
        fun bg(p: Int): Int = mix(ends[0], ends[1], if (until - from <= 1) 0.0 else (p - from).toDouble() / (until - from - 1))
        val lo = max(0, from)
        val rows = min(if (side % 2 == 0) h else w, until) - lo
        if (rows <= 0) return 0.0
        // Out to the screen's edge where no cell lies on this side: an overflow past any fixed depth keeps its length.
        val room = when (side) {
            0 -> cell[0]
            1 -> cell[1]
            2 -> w - cell[0] - cell[2]
            else -> h - cell[1] - cell[3]
        }
        val gaps = IntArray(rows) { gap(cell, others, side, lo + it) }
        val caps = IntArray(rows) { min(gaps[it], room) }
        fun diff(r: Int, k: Int): Int {
            val i = at(w, h, cell, side, lo + r, k)
            return if (i < 0) 0 else channelDiff(px[i], bg(lo + r))
        }
        fun ink(r: Int, k: Int) = diff(r, k) > NeighbourSpill.EDGE_INK
        // How far ink runs along row [r] from [start], a px at a time by [step] (out: 1, into the cell: -1).
        fun run(r: Int, start: Int, step: Int): Int {
            var n = 0
            while (ink(r, start + step * n)) n++
            return n
        }
        val depth = caps.max()
        if (depth <= 0) return 0.0
        val seen = BitSet(rows * depth)
        var peak = (0 until rows).maxOf { diff(it, -1) }
        var most = 0.0
        val kept = ArrayList<IntArray>()
        for (r0 in 0 until rows) {
            if (caps[r0] <= 0 || seen[r0 * depth] || !ink(r0, 0)) continue
            seen.set(r0 * depth)
            var shape = IntArray(64)
            shape[0] = r0 * depth
            var n = 1
            var head = 0
            while (head < n) {
                val at = shape[head++]
                val r = at / depth; val k = at % depth
                for (dr in -1..1) for (dk in -1..1) {
                    val nr = r + dr; val nk = k + dk
                    if (nr !in 0 until rows || nk < 0 || nk >= caps[nr]) continue
                    val i = nr * depth + nk
                    if (seen[i] || !ink(nr, nk)) continue
                    seen.set(i)
                    if (n == shape.size) shape = shape.copyOf(n * 2)
                    shape[n++] = i
                }
            }
            // Across the whole gap: the card it runs deeper into owns it.
            var theirs = -1
            var ours = 0
            var across = 0.0
            for (i in 0 until n) {
                val r = shape[i] / depth; val k = shape[i] % depth
                if (k == 0) ours = max(ours, run(r, -1, -1))
                if (k == caps[r] - 1 && caps[r] == gaps[r] && ink(r, k + 1)) {
                    val into = run(r, gaps[r], 1)
                    theirs = max(theirs, into)
                    across = max(across, (gaps[r] + into).toDouble())
                }
            }
            if (theirs > ours) continue
            most = max(most, across)
            for (i in 0 until n) {
                val r = shape[i] / depth; val k = shape[i] % depth
                peak = max(peak, diff(r, k))
                own.set(at(w, h, cell, side, lo + r, k))
            }
            kept += shape.copyOf(n)
        }
        for (shape in kept) for (at in shape) {
            val r = at / depth; val k = at % depth
            val next = diff(r, k + 1)
            val end = k + min(1.0, diff(r, k).toDouble() / peak) + if (next <= NeighbourSpill.EDGE_INK) min(1.0, next.toDouble() / peak) else 0.0
            most = max(most, end)
        }
        return most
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
