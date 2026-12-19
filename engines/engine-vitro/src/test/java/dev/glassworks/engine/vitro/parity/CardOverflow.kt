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
     * (8-connected, inside the gap, and on past the cell's corners), the antialiased end counted by how much of it the
     * ink covers ([side]). Ink that crosses the whole gap into another cell ([others]) belongs to the card it runs deeper
     * into: a neighbour's pill that reaches 2 px into this card is the neighbour's overflow, not this card's. With the
     * pixels of the ink it counts as the card's own ([Reach.owns]), which a crop then knows from a neighbour's coming in
     * ([NeighbourSpill.entering]).
     */
    fun measure(px: IntArray, w: Int, h: Int, cell: IntArray, others: List<IntArray>): Reach {
        val own = BitSet()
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
        fun agree(c: Int) = samples.count { NeighbourSpill.channelDiff(it, c) <= NeighbourSpill.EDGE_INK }
        val ref = samples.maxBy(::agree)
        if (agree(ref) < BG_MAJORITY) return raw
        return raw.map { e -> IntArray(2) { if (NeighbourSpill.channelDiff(e[it], ref) > NeighbourSpill.EDGE_INK) ref else e[it] } }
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
     * The ink is followed past the side's ends too, beside the cell's corners, as far as the sides round them reach: a
     * badge that leaves through a corner was left out of the crop as another card's, and measured by no side (#3078).
     *
     * Each connected shape is one piece, and which card owns it is decided row by row ([owner]): a shape can hold a
     * neighbour's pill and, touching it, the card's own bar. Its pixels go into [own] where they are this card's. The
     * background along the side runs between its [ends].
     *
     * What the search keeps is a bit per pixel it reaches, not an int: with no cell on a side it runs to the screen's
     * edge, so an overflow keeps its whole length, and under a steep gradient that read as ink, ints for every pixel
     * came to tens of MB a side.
     */
    private fun side(px: IntArray, w: Int, h: Int, cell: IntArray, others: List<IntArray>, side: Int, ends: IntArray, own: BitSet): Double {
        val (from, until) = span(cell, side)
        val along = if (side % 2 == 0) h else w
        // The sides round this side's two corners: top and bottom for left and right, left and right for top and bottom.
        val round = if (side % 2 == 0) 1 else 0
        val turn = if (side < 2) span(cell, round).first else span(cell, round).second - 1
        val lo = max(0, from - reach(w, h, cell, others, round, turn))
        val hi = min(along, until + reach(w, h, cell, others, round + 2, turn))
        val rows = hi - lo
        val first = max(from, lo) - lo
        val last = min(until, hi) - lo
        if (rows <= 0 || last <= first) return 0.0
        fun bg(p: Int): Int = mix(ends[0], ends[1], if (until - from <= 1) 0.0 else ((p - from).toDouble() / (until - from - 1)).coerceIn(0.0, 1.0))
        val room = room(w, h, cell, side)
        // How far out the nearest other cell on this side starts, at each row.
        val gaps = IntArray(rows) { r ->
            var gap = Int.MAX_VALUE
            for (o in others) distance(cell, o, side, lo + r).let { if (it >= 0) gap = min(gap, it) }
            gap
        }
        val caps = IntArray(rows) { min(gaps[it], room) }
        val depth = caps.max()
        if (depth <= 0) return 0.0
        fun diff(r: Int, k: Int): Int {
            val i = at(w, h, cell, side, lo + r, k)
            return if (i < 0) 0 else NeighbourSpill.channelDiff(px[i], bg(lo + r))
        }
        fun ink(r: Int, k: Int) = diff(r, k) > NeighbourSpill.EDGE_INK
        // How far the ink at row [r], px [edge], carries on into a cell from [start], a px at a time by [step] (into the
        // next cell: 1, into this one: -1): off the background, and its color within [NeighbourSpill.EDGE_INK] of the
        // ink's. A cell's own fill or border isn't the ink: a blue button card's fill read as ink ran the whole card and
        // took a pill that touched it, and the next card's border round a pill hidden under it read as the pill.
        fun run(r: Int, edge: Int, start: Int, step: Int): Int {
            val bg = bg(lo + r)
            val ref = px[at(w, h, cell, side, lo + r, edge)]
            var n = 0
            while (true) {
                val i = at(w, h, cell, side, lo + r, start + step * n)
                if (i < 0 || NeighbourSpill.channelDiff(px[i], bg) <= NeighbourSpill.EDGE_INK || NeighbourSpill.channelDiff(px[i], ref) > NeighbourSpill.EDGE_INK) return n
                n++
            }
        }
        val seen = BitSet()
        val shape = BitSet()
        val kept = BitSet()
        // Per row of the shape: whether it touches this card's cell (near) and the next cell (far), and how far into it.
        val near = BitSet()
        val far = BitSet()
        val into = IntArray(rows)
        var queue = IntArray(256)
        var peak = (first until last).maxOf { diff(it, -1) }
        for (r0 in first until last) {
            if (caps[r0] <= 0 || seen[r0 * depth] || !ink(r0, 0)) continue
            seen.set(r0 * depth)
            queue[0] = r0 * depth
            var head = 0
            var size = 1
            var low = r0
            var high = r0
            var ours = 0
            var theirs = -1
            while (size > 0) {
                val cur = queue[head]
                head = (head + 1) % queue.size
                size--
                shape.set(cur)
                val r = cur / depth; val k = cur % depth
                low = min(low, r); high = max(high, r)
                if (k == 0 && r in first until last) {
                    val n = run(r, 0, -1, -1)
                    if (n > 0) { near.set(r); ours = max(ours, n) }
                }
                if (k == caps[r] - 1 && caps[r] == gaps[r]) {
                    val n = run(r, k, gaps[r], 1)
                    if (n > 0) { far.set(r); into[r] = n; theirs = max(theirs, n) }
                }
                for (dr in -1..1) for (dk in -1..1) {
                    val nr = r + dr; val nk = k + dk
                    if (nr !in 0 until rows || nk < 0 || nk >= caps[nr]) continue
                    val i = nr * depth + nk
                    if (seen[i] || !ink(nr, nk)) continue
                    seen.set(i)
                    if (size == queue.size) {
                        // Full: unroll the ring into one twice the size.
                        queue = IntArray(queue.size * 2).also { for (q in 0 until size) it[q] = queue[(head + q) % queue.size] }
                        head = 0
                    }
                    queue[(head + size) % queue.size] = i
                    size++
                }
            }
            val theirsWins = theirs > ours
            var i = shape.nextSetBit(low * depth)
            while (i >= 0) {
                val r = i / depth; val k = i % depth
                if (owner(near, far, r, low, high, theirsWins)) {
                    kept.set(i)
                    own.set(at(w, h, cell, side, lo + r, k))
                    peak = max(peak, diff(r, k))
                }
                i = shape.nextSetBit(i + 1)
            }
            shape.clear(low * depth, (high + 1) * depth)
            near.clear(low, high + 1)
            far.clear(low, high + 1)
        }
        var most = 0.0
        var i = kept.nextSetBit(0)
        while (i >= 0) {
            val r = i / depth; val k = i % depth
            // Across the whole gap: as far as it runs into the next cell.
            if (k == caps[r] - 1 && into[r] > 0) most = max(most, (gaps[r] + into[r]).toDouble())
            val beyond = diff(r, k + 1)
            val end = k + min(1.0, diff(r, k).toDouble() / peak) + if (beyond <= NeighbourSpill.EDGE_INK) min(1.0, beyond.toDouble() / peak) else 0.0
            most = max(most, end)
            i = kept.nextSetBit(i + 1)
        }
        return most
    }

    /**
     * Whether a shape's pixels on row [r] are this card's. A row on which the shape crosses the whole gap, touching this
     * card's cell ([near]) and the next ([far]), goes to the card the shape runs deeper into ([theirsWins]), and so does
     * a row next to one, since a broken outline can stop a px short on one row and cross on the next. Of the rest, a row
     * that touches only this card's cell is this card's, one that touches only the next cell is that card's, and one that
     * touches neither goes with the shape. A neighbour's pill coming in over this card's own bar, touching it, once took
     * the bar with it: no gate measured the bar, and the crop left it out (#3078).
     */
    private fun owner(near: BitSet, far: BitSet, r: Int, low: Int, high: Int, theirsWins: Boolean): Boolean {
        for (q in max(low, r - 1)..min(high, r + 1)) if (near[q] && far[q]) return !theirsWins
        return when {
            near[r] -> true
            far[r] -> false
            else -> !theirsWins
        }
    }

    /** How far out from [cell]'s [side] the screen's edge lies, px. */
    private fun room(w: Int, h: Int, cell: IntArray, side: Int): Int = when (side) {
        0 -> cell[0]
        1 -> cell[1]
        2 -> w - cell[0] - cell[2]
        else -> h - cell[1] - cell[3]
    }

    /** How far out from [cell]'s [side] its ink can run at [p] along it: to the nearest of [others], or the screen's edge. */
    private fun reach(w: Int, h: Int, cell: IntArray, others: List<IntArray>, side: Int, p: Int): Int {
        var d = room(w, h, cell, side)
        for (o in others) distance(cell, o, side, p).let { if (it >= 0) d = min(d, it) }
        return max(0, d)
    }

    /**
     * How far out from [cell]'s [side] [o] starts at [p] along it, px, or -1 where it doesn't lie out there. Past the
     * side's ends, the rows stop where a cell round the corner starts ([reach]), so none covers them.
     */
    private fun distance(cell: IntArray, o: IntArray, side: Int, p: Int): Int {
        if (if (side % 2 == 0) p !in o[1] until o[1] + o[3] else p !in o[0] until o[0] + o[2]) return -1
        val d = when (side) {
            0 -> cell[0] - (o[0] + o[2])
            1 -> cell[1] - (o[1] + o[3])
            2 -> o[0] - (cell[0] + cell[2])
            else -> o[1] - (cell[1] + cell[3])
        }
        return if (d >= 0) d else -1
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
        val x = when (side) {
            0 -> cell[0] - 1 - k
            2 -> cell[0] + cell[2] + k
            else -> p
        }
        val y = when (side) {
            1 -> cell[1] - 1 - k
            3 -> cell[1] + cell[3] + k
            else -> p
        }
        return if (x in 0 until w && y in 0 until h) y * w + x else -1
    }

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
}
