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

    /**
     * What [measure] finds on one screen: [extents], which pixels past the cell are the card's own ink ([owns]), which of
     * them it holds provably ([eachOwned]), and what it decided row by row ([hints]), for [measurePair] to agree on
     * across both screens. [ink]: how much ink the card has on each side at each px out from its cell, in whole px.
     */
    class Reach(
        val extents: DoubleArray, private val own: BitSet, private val held: BitSet, private val w: Int, private val h: Int, val hints: Hints,
        private val ink: List<DoubleArray>,
    ) {
        /** How much ink the card has on [side] [m] px out and farther, in whole px. */
        fun inkPast(side: Int, m: Int): Double = ink[side].let { (m until it.size).sumOf { k -> it[k] } }

        /** Whether screen pixel ([x], [y]) is ink of the card's own that [extents] followed out of its cell. */
        fun owns(x: Int, y: Int): Boolean = x in 0 until w && y in 0 until h && own[y * w + x]

        /**
         * Each pixel the card holds provably in screen px [x0] until [x1], [y0] until [y1], row by row: its own ink on rows
         * that touch its cell and no other, or that cross into another by its clear lead, and their rim. Not a row that
         * touches neither cell, nor one both cards own: a badge of another card's hanging off this card's pill isn't this
         * card's to leave out of the other's crop (in-house review of #3139).
         */
        fun eachOwned(x0: Int, y0: Int, x1: Int, y1: Int, f: (Int, Int) -> Unit) {
            val l = max(0, x0); val r = min(w, x1)
            if (l >= r) return
            for (y in max(0, y0) until min(h, y1)) {
                var i = held.nextSetBit(y * w + l)
                while (i >= 0 && i < y * w + r) {
                    f(i - y * w, y)
                    i = held.nextSetBit(i + 1)
                }
            }
        }
    }

    /**
     * Per side, left, top, right, bottom, keyed by a row's place along the side from the cell's start ([side]'s `p -
     * from`): whose each row that crosses the whole gap is ([lead]), and which rows to check for a matching tip ([seeded]).
     */
    class Hints(
        val lead: List<HashMap<Int, Byte>> = List(4) { HashMap() },
        val seeded: List<HashSet<Int>> = List(4) { HashSet() },
    ) {
        val tips: List<MutableList<Tip>> = List(4) { mutableListOf() }
    }

    // A separate component just outside BAND. Its rows are those within PEER_BAND, relative to
    // the start of the cell. Its [ink], in full px, distinguishes an outline from a single bar of the same width: compared in
    // rows over one length for both, since an antialiased column more in one engine isn't less ink per column.
    class Tip(
        val first: Int, val last: Int, val start: Int, val length: Int,
        val color: Int, val rows: List<Int>, val ink: Double,
    ) {
        fun matches(other: Tip): Boolean =
            // A single fading cap can move one end an extra row. The other end must still align.
            abs((last - first) - (other.last - other.first)) <= 1 &&
                min(abs(first - other.first), abs(last - other.last)) <= 1 &&
                abs(ink - other.ink) / max(length, other.length) <= ROW_SLACK &&
                abs(start - other.start) <= 1 && abs(length - other.length) <= 1 &&
                NeighbourSpill.channelDiff(color, other.color) <= NeighbourSpill.EDGE_INK
    }

    /** One screen of a pair ([measurePair]): its pixels, size, the card's cell and the other cells. */
    class Screen(val px: IntArray, val w: Int, val h: Int, val cell: IntArray, val others: List<IntArray>)

    /** [measure]'s extents alone. */
    fun extents(px: IntArray, w: Int, h: Int, cell: IntArray, others: List<IntArray>): DoubleArray = measure(px, w, h, cell, others).extents

    /**
     * The card measured on both screens, HA's and Vitro's, with what they decide agreed between them ([agree]): a row
     * that crosses the gap is one card's only where both screens give it to that card, and both cards' otherwise; and a
     * row whose ink touches the cell on either screen is followed on both. Decided on each screen alone, ownership
     * stepped: a run of 21 px into the neighbour against 10 into the card was both cards', 22 the neighbour's, and the
     * card's extent dropped from 36 px to 0, a false fail of the whole gap; a tip ending 1 px out was followed and one
     * ending 2 px out wasn't (#3118).
     */
    fun measurePair(a: Screen, b: Screen): Pair<Reach, Reach> {
        val x = measure(a.px, a.w, a.h, a.cell, a.others).hints
        val y = measure(b.px, b.w, b.h, b.cell, b.others).hints
        val agreed = agree(x, y)
        // Only the side with a matching tip gets to follow it one row away. Never propagate
        // the added rows back into the original seeds or use them to admit another shape.
        fun follow(screen: Screen, own: Hints, peer: Hints): Reach {
            val seeds = List(4) { side ->
                val direct = agreed.seeded[side]
                if (own.tips[side].isEmpty() || peer.tips[side].isEmpty()) return@List direct
                val allowed = HashSet(direct)
                for (tip in own.tips[side]) {
                    if (tip.rows.any { it in direct }) continue
                    for (other in peer.tips[side]) {
                        if (!tip.matches(other)) continue
                        val row = other.rows.firstOrNull { it in direct && (it - 1 in tip.rows || it + 1 in tip.rows) } ?: continue
                        allowed.add(if (row - 1 in tip.rows) row - 1 else row + 1)
                        break
                    }
                }
                allowed
            }
            return measure(screen.px, screen.w, screen.h, screen.cell, screen.others, Hints(agreed.lead, seeds))
        }
        return follow(a, x, y) to follow(b, y, x)
    }

    /**
     * What two screens' [Hints] agree on: a row's owner where they give the same, both cards where they don't. A row
     * reads the rows next to it on both screens too, since the engines can place a cell a px apart: a row one screen
     * gives the neighbour and the other, a px away, gives both is both cards' (in-house review of #3139). A row that
     * crosses on one screen only keeps that screen's owner, and the other screen decides its own row alone: made both
     * cards', #3043's pill would decide the card it runs into again ([CardOverflowTest]).
     */
    private fun agree(x: Hints, y: Hints): Hints = Hints(
        lead = List(4) { s ->
            HashMap<Int, Byte>().apply {
                for (key in x.lead[s].keys + y.lead[s].keys) {
                    val near = (key - 1..key + 1).flatMap { listOfNotNull(x.lead[s][it], y.lead[s][it]) }.distinct()
                    put(key, near.singleOrNull() ?: BOTH)
                }
            }
        },
        seeded = List(4) { s -> HashSet(x.seeded[s]).apply { addAll(y.seeded[s]) } },
    )

    /**
     * How far the card's ink runs past each side of [cell] (screen px, x, y, w, h) on a [w] x [h] screen [px]: device
     * px, left, top, right, bottom ([Reach.extents]): the farthest pixel of the ink connected to the cell's edge
     * (8-connected, inside the gap, and on past the cell's corners), the antialiased end counted by how much of it the
     * ink covers ([side]). A row of ink that crosses the whole gap into another cell ([others]) belongs to the card it
     * runs into by a clear lead, and to both otherwise: a neighbour's pill that reaches 2 px into this card is the
     * neighbour's overflow, not this card's. With the pixels of the ink it counts as the card's own ([Reach.owns]): a
     * crop leaves out only what another card's reach holds and its own doesn't ([NeighbourSpill.entering]).
     */
    fun measure(px: IntArray, w: Int, h: Int, cell: IntArray, others: List<IntArray>, agreed: Hints? = null): Reach {
        val own = BitSet()
        val held = BitSet()
        val ends = ends(px, w, h, cell)
        val hints = Hints()
        val ink = List(4) { DoubleArray(max(0, room(w, h, cell, it))) }
        return Reach(DoubleArray(4) { side(px, w, h, cell, others, it, ends[it], own, held, hints, agreed, ink[it]) }, own, held, w, h, hints, ink)
    }

    /** [side]'s span along [cell]: from, until. */
    private fun span(cell: IntArray, side: Int): Pair<Int, Int> = if (side % 2 == 0) cell[1] to cell[1] + cell[3] else cell[0] to cell[0] + cell[2]

    /**
     * The background at each side's two ends ([corner]), left, top, right, bottom. A corner read on another card's ink
     * isn't the background: a neighbour's pill just past a card's corner made the page itself look like ink along two
     * sides (run 50466191484). So the four corners and the four sides' middles, [RING] px out, are read, and when most of
     * them ([BG_MAJORITY]) agree within [NeighbourSpill.EDGE_INK], a corner that doesn't is read as that. Without such a
     * majority (a steep gradient behind the cards) each corner stands.
     *
     * So does a corner most of the four agree with ([USUAL_CORNERS]): no neighbour covers that many. The middles of the sides
     * can lie on the card's own glow, and a glow faint enough agrees with the corners on one side of it and with more glow on
     * the other. It was the majority's color then, the clean corners were read as glow, and the page itself as ink, out to the
     * screen's edge: a theme's glow at 35 levels in HA's picture and 29 in Vitro's failed by 554 px (run of #5710).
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
        fun usual(c: Int) = samples.take(4).count { NeighbourSpill.channelDiff(it, c) <= NeighbourSpill.EDGE_INK } >= USUAL_CORNERS
        return raw.map { e -> IntArray(2) { if (NeighbourSpill.channelDiff(e[it], ref) > NeighbourSpill.EDGE_INK && !usual(e[it])) ref else e[it] } }
    }

    /** How many of [ends]' 8 reads must agree for a corner that doesn't to be left out: most of them. */
    private const val BG_MAJORITY = 5

    /** How many of the four corners, itself included, must agree for one to be the background whatever the sides' middles say. */
    private const val USUAL_CORNERS = 3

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
     * The search starts from ink in the first [BAND] px out. Which card owns each row of a connected shape is decided
     * row by row ([rowOwner]): a shape can hold a neighbour's pill and, touching it, the card's own bar. Its pixels go
     * into [own] where they are this card's. Ink with the background between it and the cell isn't followed: no card
     * owns it, so no crop leaves it out. The background along the side runs between its [ends].
     *
     * What the search keeps is a bit per pixel it reaches, not an int: with no cell on a side it runs to the screen's
     * edge, so an overflow keeps its whole length, and under a steep gradient that read as ink, ints for every pixel
     * came to tens of MB a side.
     */
    private fun side(
        px: IntArray, w: Int, h: Int, cell: IntArray, others: List<IntArray>, side: Int, ends: IntArray, own: BitSet, held: BitSet,
        hints: Hints, agreed: Hints?, inkAt: DoubleArray,
    ): Double {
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
        // A rounded stroke can thin to just under EDGE_INK for one diagonal step (run 52396354697).
        // Follow the diagonal to ink of the same color on the far side. Leave the faint pixel
        // as rim, so it cannot seed a shape or extend a stroke on its own.
        fun acrossCorner(r: Int, k: Int, dr: Int, dk: Int, contrast: Int): Int {
            if (dr == 0 || dk == 0 || contrast <= NeighbourSpill.EDGE_INK - RIM) return -1
            val rr = r + 2 * dr
            val kk = k + 2 * dk
            if (rr !in 0 until rows || kk !in 0 until caps[rr] || !ink(rr, kk)) return -1
            val corner = px[at(w, h, cell, side, lo + r + dr, k + dk)]
            fun matches(row: Int, offset: Int) =
                NeighbourSpill.channelDiff(corner, px[at(w, h, cell, side, lo + row, offset)]) <= NeighbourSpill.EDGE_INK
            return if (matches(r, k) && matches(rr, kk)) rr * depth + kk else -1
        }
        // The card's own px at row [r], [k] px out, and its antialiased rim: the px round it in the gap, off the background
        // but under ink, which a neighbour's crop then leaves out with it ([NeighbourSpill.entering]); into [held] too
        // when the card holds the row provably. Not in a cell: a dark card's fill (#1c1c1c is 11 off #111111) beside
        // a neighbour's pill read as the pill's rim (in-house review of #3139).
        fun keep(r: Int, k: Int, provably: Boolean) {
            val at = at(w, h, cell, side, lo + r, k)
            own.set(at)
            if (provably) held.set(at)
            for (dr in -1..1) for (dk in -1..1) {
                val nr = r + dr; val nk = k + dk
                if (nr !in 0 until rows || nk !in 0 until caps[nr]) continue
                if (diff(nr, nk) in RIM + 1..NeighbourSpill.EDGE_INK) at(w, h, cell, side, lo + nr, nk).let { own.set(it); if (provably) held.set(it) }
            }
        }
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
        // Whether the run's far end at row [r], [k] px out (in the next cell) borders the other card's own surface there: a
        // step at the far end to a region a little off the run's color, past [RIM] and within [NeighbourSpill.EDGE_INK]
        // (a tile's #1c1c1c fill under its #343434 border), that runs on, 8-connected in the next cell and off the
        // background past [RIM], to a row more than [BAND] outside [low] to [high], the rows of the shape that crosses
        // the gap, at least as deep as [k] (round the tile's corner, or down its straight edge, #3205). The step keeps a
        // pill of this card's that runs on into a tile of its own color this card's: nothing at its far end says where
        // the pill ends and the tile starts. A card's fill under a pill of another color isn't a step, a pill ends
        // within the rows it crosses on, and one that ends over a surface reaching past it on its own row ends there.
        fun runsOnPast(r: Int, k: Int, low: Int, high: Int): Boolean {
            val end = at(w, h, cell, side, lo + r, k).takeIf { it >= 0 }?.let { px[it] } ?: return false
            fun inNext(rr: Int, kk: Int) = rr in 0 until rows && gaps[rr] != Int.MAX_VALUE && kk >= gaps[rr] && diff(rr, kk) > RIM
            // Past the far end on its own row, a step to another surface: the run ended on top of it (a grey pill over a
            // dark tile that reaches deeper), so where it ends is the run's own, and the row stays this card's.
            if (inNext(r, k + 1) && NeighbourSpill.channelDiff(px[at(w, h, cell, side, lo + r, k + 1)], end) > RIM) return false
            val visited = HashSet<Long>()
            val todo = ArrayDeque<Long>()
            var surface = 0
            for (dr in -1..1) for (dk in -1..1) {
                val rr = r + dr; val kk = k + dk
                if (!inNext(rr, kk)) continue
                val c = px[at(w, h, cell, side, lo + rr, kk)]
                val step = NeighbourSpill.channelDiff(c, end)
                if (step <= RIM || step > NeighbourSpill.EDGE_INK) continue
                surface = c
                if (visited.add(rr.toLong() shl 32 or kk.toLong())) todo.addLast(rr.toLong() shl 32 or kk.toLong())
            }
            if (todo.isEmpty()) return false
            fun push(rr: Int, kk: Int) {
                if (!inNext(rr, kk)) return
                if (NeighbourSpill.channelDiff(px[at(w, h, cell, side, lo + rr, kk)], surface) > NeighbourSpill.EDGE_INK) return
                val key = rr.toLong() shl 32 or kk.toLong()
                if (visited.add(key)) todo.addLast(key)
            }
            while (todo.isNotEmpty() && visited.size <= RUN_ON_LIMIT) {
                val key = todo.removeFirst()
                val rr = (key shr 32).toInt(); val kk = key.toInt()
                if ((rr < low - BAND || rr > high + BAND) && kk >= k) return true
                for (dr in -1..1) for (dk in -1..1) if (dr != 0 || dk != 0) push(rr + dr, kk + dk)
            }
            return false
        }
        val seen = BitSet()
        val shape = BitSet()
        val kept = BitSet()
        // Per row of the shape: its least and most k and how many px it has there, and whose the row is ([rowOwner]).
        val minK = IntArray(rows) { Int.MAX_VALUE }
        val maxK = IntArray(rows) { -1 }
        val count = IntArray(rows)
        val whose = ByteArray(rows)
        fun clearShape(low: Int, high: Int) {
            shape.clear(low * depth, (high + 1) * depth)
            minK.fill(Int.MAX_VALUE, low, high + 1)
            maxK.fill(-1, low, high + 1)
            count.fill(0, low, high + 1)
        }
        // Keep the strongest stroke color rather than sampling an antialiased corner.
        fun recordTip(low: Int, high: Int) {
            val near = (low..high).filter { it in first until last && minK[it] < PEER_BAND }
            val start = near.minOf { minK[it] }
            val end = (low..high).maxOf { maxK[it] }
            // Count equivalent full px above the same ink floor that formed this component.
            // A rounded cap covers only part of a row even when its middle is quite bright.
            var mass = 0.0
            var peak = 0
            var color = 0
            var i = shape.nextSetBit(low * depth)
            while (i >= 0) {
                val ink = diff(i / depth, i % depth) - NeighbourSpill.EDGE_INK
                mass += ink
                if (ink > peak) {
                    peak = ink
                    color = px[at(w, h, cell, side, lo + i / depth, i % depth)]
                }
                i = shape.nextSetBit(i + 1)
            }
            val length = end - start + 1
            hints.tips[side] += Tip(low - first, high - first, start, length, color, near.map { it - first }, mass / peak)
        }
        var queue = IntArray(256)
        var peak = (first until last).maxOf { diff(it, -1) }
        var most = 0.0
        for (r0 in first until last) {
            val key = lo + r0 - from
            // Discover possible counterparts in the first pass, count them only on agreed rows in the second.
            val peer = agreed == null || key in agreed.seeded[side]
            for (k0 in 0 until min(if (peer) PEER_BAND else BAND, caps[r0])) {
                if (!ink(r0, k0)) continue
                if (k0 < BAND) hints.seeded[side] += key
                if (seen[r0 * depth + k0]) continue
                seen.set(r0 * depth + k0)
                queue[0] = r0 * depth + k0
                var head = 0
                var size = 1
                var low = r0
                var high = r0
                while (size > 0) {
                    val cur = queue[head]
                    head = (head + 1) % queue.size
                    size--
                    shape.set(cur)
                    val r = cur / depth; val k = cur % depth
                    low = min(low, r); high = max(high, r)
                    minK[r] = min(minK[r], k); maxK[r] = max(maxK[r], k); count[r]++
                    for (dr in -1..1) for (dk in -1..1) {
                        val nr = r + dr; val nk = k + dk
                        if (nr !in 0 until rows || nk < 0 || nk >= caps[nr]) continue
                        var i = nr * depth + nk
                        if (seen[i]) continue
                        val contrast = diff(nr, nk)
                        if (contrast <= NeighbourSpill.EDGE_INK) {
                            i = acrossCorner(r, k, dr, dk, contrast)
                            if (i < 0 || seen[i]) continue
                        }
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
                if (k0 >= BAND && (low..high).none { it in first until last && minK[it] < BAND }) {
                    // A shape that reaches the opposite cell is judged by rowOwner, not as detached ink.
                    if ((low..high).none { caps[it] == gaps[it] && maxK[it] >= caps[it] - BAND }) recordTip(low, high)
                    if (agreed == null) {
                        clearShape(low, high)
                        continue
                    }
                }
                for (r in low..high) {
                    if (count[r] == 0) continue
                    val near = minK[r] < BAND && r in first until last
                    val far = caps[r] == gaps[r] && maxK[r] >= caps[r] - BAND
                    val ours = if (near) run(r, minK[r], -1, -1) else 0
                    val theirs = if (far) run(r, maxK[r], gaps[r], 1) else 0
                    // A row that crosses with a break in it, or with something of another shape between, isn't one run of
                    // ink across the gap: it can be a badge touching a neighbour's pill. Both cards own it.
                    val whole = count[r] == maxK[r] - minK[r] + 1
                    whose[r] = rowOwner(near, far, ours, theirs, whole)
                    // Its far end in the next cell is that card's shape, which runs on down (or along) its cell past the rows
                    // this one crosses the gap on: a neighbour's tile edge run into the card's border of the same color. Both
                    // cards own the row then, each to the gap (#3205).
                    if (whose[r] == OURS && far && theirs > 0 && runsOnPast(r, gaps[r] + theirs - 1, low, high)) whose[r] = BOTH
                    if (near && far) {
                        val rowKey = lo + r - from
                        hints.lead[side][rowKey] = whose[r]
                        agreed?.lead?.get(side)?.get(rowKey)?.let { whose[r] = it }
                    }
                    if (whose[r] == OURS && far) {
                        // Across the whole gap, this card's: as far as it runs into the next cell, which px are its own too.
                        most = max(most, (gaps[r] + theirs).toDouble())
                        for (j in 0 until theirs) keep(r, gaps[r] + j, provably = true)
                    }
                }
                var i = shape.nextSetBit(low * depth)
                while (i >= 0) {
                    val r = i / depth; val k = i % depth
                    if (whose[r] != THEIRS) {
                        kept.set(i)
                        keep(r, k, provably = whose[r] == OURS)
                        peak = max(peak, diff(r, k))
                    }
                    i = shape.nextSetBit(i + 1)
                }
                clearShape(low, high)
            }
        }
        var i = kept.nextSetBit(0)
        while (i >= 0) {
            val r = i / depth; val k = i % depth
            inkAt[k] += min(1.0, diff(r, k).toDouble() / peak)
            val beyond = diff(r, k + 1)
            val end = k + min(1.0, diff(r, k).toDouble() / peak) + if (beyond <= NeighbourSpill.EDGE_INK) min(1.0, beyond.toDouble() / peak) else 0.0
            most = max(most, end)
            i = kept.nextSetBit(i + 1)
        }
        return most
    }

    /**
     * Whose a shape's row is, from whether it touches this card's cell ([near]) and the next ([far]), within [BAND] px,
     * and how far it runs on into each ([ours], [theirs]). A row that touches one cell only is that card's. A row that
     * crosses the whole gap in one run ([whole]) is the card it runs into by a clear lead ([lead]), and both cards'
     * otherwise: each measures it to the gap, and neither crop leaves it out. One that touches neither cell is nobody's
     * provably, so this card keeps it ([NEITHER] isn't [THEIRS]): an icon of the card's own touching a neighbour's pill
     * only at a corner went with the pill, and was left out of the card's crop (#3118).
     *
     * The rule is that ink is left out of a card's crop only when another card provably owns it ([NeighbourSpill.entering]).
     * Decided over the whole shape, a neighbour's pill that touched the card's own bar took the bar along, or the bar took
     * the pill; a row next to a crossing one went to the deeper card; and a near tie flipped the owner, so the extent
     * jumped by the whole gap over a 1 px end (in-house reviews of #3078).
     */
    private fun rowOwner(near: Boolean, far: Boolean, ours: Int, theirs: Int, whole: Boolean): Byte = when {
        near && far -> when {
            !whole -> BOTH
            lead(theirs, ours) -> THEIRS
            lead(ours, theirs) -> OURS
            else -> BOTH
        }
        near -> OURS
        far -> THEIRS
        else -> NEITHER
    }

    /** Whether a run of [a] px leads one of [b] clearly: at least twice as deep, and [LEAD_PX] px more. */
    private fun lead(a: Int, b: Int): Boolean = a >= 2 * b + LEAD_PX

    private const val LEAD_PX = 2

    /** How far off the background, in a channel, a px beside the card's ink must be to be its antialiased rim. */
    private const val RIM = NeighbourSpill.EDGE_INK / 4
    private const val NEITHER: Byte = 0
    private const val OURS: Byte = 1
    private const val THEIRS: Byte = 2
    private const val BOTH: Byte = 3

    /**
     * How far out from a cell's edge ink still touches it, px: an antialiased first px, just under ink in one engine,
     * would otherwise decide whether a ring past the card is followed at all (in-house review of 8fc40d5).
     */
    private const val BAND = 2

    /**
     * How far out ink is followed on a row whose ink touches the cell on the other screen ([measurePair]): [BAND] and
     * 2 px more, an antialiased tip a px or two apart between the engines. Followed out to the first ink at any depth,
     * such a row reached a layout-card's tile 14 px further out on one screen only (#3118's replay).
     */
    private const val PEER_BAND = BAND + 2

    // The b003 switch differs by at most 0.61 full rows when a cap fades. An extra row
    // across the stroke at that same cap gray adds 0.70 rows.
    private const val ROW_SLACK = 2.0 / 3

    /** How many px of the next cell's ink [side]'s `runsOnPast` follows from a crossing row's far end before it stops. */
    private const val RUN_ON_LIMIT = 4096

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


    // Two independently seeded strokes can end at the same depth without being counterparts.
    // Compare an unmatched stroke against empty space when both sides have separate ink there.
    fun worst(web: Reach, vitro: Reach, m: Int): Pair<Double, String> {
        var result = worst(web.extents, vitro.extents, m)
        for (side in SIDES.indices) {
            val a = web.hints.tips[side]
            val b = vitro.hints.tips[side]
            if (a.isEmpty() || b.isEmpty()) continue
            fun check(tips: List<Tip>, others: List<Tip>) {
                for (tip in tips) {
                    val end = tip.start + tip.length
                    if (end - m <= result.first || others.none { abs(it.start + it.length - end) <= 1 }) continue
                    if (others.none { tip.matches(it) }) result = (end - m).toDouble() to SIDES[side]
                }
            }
            check(a, b)
            check(b, a)
        }
        // Two shapes can end at the same depth and still be different ones: a bar in the place of a switch's outline (#3442).
        for (side in SIDES.indices) {
            val end = max(web.extents[side], vitro.extents[side]) - m
            if (end <= result.first || min(web.extents[side], vitro.extents[side]) <= m + CLEAR_OF_MARGIN) continue
            val a = web.inkPast(side, m)
            val b = vitro.inkPast(side, m)
            if (max(a, b) >= MUCH_MORE * min(a, b) && abs(a - b) > LEAST_INK) result = Math.round(end * 1000) / 1000.0 to SIDES[side]
        }
        return result
    }

    /** One screen has this many times the other's ink past the margin: that's something else, or a part of it is missing. */
    private const val MUCH_MORE = 2.0

    /**
     * How far past the margin both have to run, px: a curve that ends right behind it has a column more or less there for a
     * fraction of a px, which can be twice the ink (w150/clock-weather-card-de-fahrenheit, run 51681603168).
     */
    private const val CLEAR_OF_MARGIN = 2

    /** How many whole px of ink more it takes: a hair's tip past the margin is a px or two in one engine and none in the other. */
    private const val LEAST_INK = 4.0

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
