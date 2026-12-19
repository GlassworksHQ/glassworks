/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Another card's content on a device screen, where it lands on the card being scored.
 *
 * The device run packs many cases on one screen, a section each (lib/batches.mjs), and a card at 150 px can paint past its
 * section: a layout-card's grid puts its second tile in a column at its min-content width, which runs into the next
 * section. What lands there depends on which case the run put next to it, and that changes with the run's selection (a
 * pull request draws only the cases it can affect, and packs those): the same card passed on one run and failed on
 * another with neither engine changed. The two engines also stack such a spill differently: HA paints the later section
 * over it, Vitro paints it into an island's page under the island's card ([dev.glassworks.engine.vitro.cards.IslandSpill])
 * or over a transparent card. So a card's score must not read another card's content, and only on a packed screen
 * ([packedNeighbours]: another section's card, another case the packing put there; on a whole view or a More Info screen
 * the neighbours are the dashboard under test, and a spill there is its layout's, a result the gates judge):
 *
 *  - [masks]: where another slot's text reaches into the card's crop, that slot's row band, from the crop's edge on its
 *    side to past the end of its text, is left out of the card's pixels, ink and shape on both sides. A slot that stays
 *    in its own cell never reaches a neighbour's crop (the crop is the cell and 8 CSS px; cells are 24 px apart), so
 *    every other card keeps every pixel. The report gives each card's covered share ([coveredShare]); past
 *    [MAX_COVERED], the card isn't judged ([unjudged]).
 *  - [entering]: ink that crosses the crop's outer edge comes from outside the card, and its rows are left out on both
 *    sides, to where it ends: a neighbour's overflow that brings no text into the crop decided a card's shape on
 *    #3035's run (#3043). The card that draws it answers for it ([CardOverflow]). The share it covers counts as
 *    [masks]' does ([leftOut]), and a text run under it isn't weighed. The card's own ink running out across that edge
 *    isn't another card's: it stays in the crop, judged, and the `overflow` gate judges how far it runs.
 *  - [onAnotherCard]: the card's own text that runs onto another slot's cell isn't weighed (its weight and width are read
 *    from the screen's pixels in its box, and there they hold the other card's too). Its text is still checked as text.
 *
 * Evidence: `x-layout-card-tile-plain-light`, `x-sections-tile-cardmod-light` and `x-layout-card-island-plain-glass`
 * (#1582's run, w150), `s-layout-layout-padding-4px-0px-4px-0px` (#1584) and a Mushroom title next to a layout-card
 * (#1573): each failed only on the pull request's packing, and passed on exp/vitro's.
 */
internal object NeighbourSpill {
    /** How far past another card's text its content can run on the text's line, CSS px: a tile's own padding. */
    const val PAD_CSS = 12.0

    /**
     * The parts of [crop] (screen px, x, y, w, h) other slots of [dump] paint into: for each slot but [slot] with a text
     * run reaching into the crop, the band of its row (its cell's top to bottom, [cells] by slot, screen px) from the
     * crop's edge on its side to [pad] px past its runs there; for a slot above or below, its runs' box [pad] px around.
     * Screen px, clamped to the crop. [toPx] reads a run's `box` as screen px. Only slots [neighbour] holds count
     * ([packedNeighbours]).
     */
    fun masks(dump: JSONObject, slot: Int, crop: IntArray, cells: List<IntArray>, toPx: (JSONObject) -> IntArray?, pad: Int, neighbour: (Int) -> Boolean): List<IntArray> {
        val texts = dump.optJSONArray("texts") ?: return emptyList()
        val reaching = LinkedHashMap<Int, MutableList<IntArray>>()
        for (i in 0 until texts.length()) {
            val t = texts.optJSONObject(i) ?: continue
            val j = t.optInt("slot", -1)
            if (j == slot || j !in cells.indices || !neighbour(j)) continue
            val box = t.optJSONObject("box")?.let(toPx) ?: continue
            if (overlaps(box, crop)) reaching.getOrPut(j) { ArrayList() } += box
        }
        val (cl, ct, cr, cb) = edges(crop)
        return reaching.mapNotNull { (j, boxes) ->
            val (sl, st, sr, sb) = edges(cells[j])
            val left = boxes.minOf { it[0] }
            val right = boxes.maxOf { it[0] + it[2] }
            val top = boxes.minOf { it[1] }
            val bottom = boxes.maxOf { it[1] + it[3] }
            val (x0, x1) = when {
                sr <= cl -> cl to right + pad
                sl >= cr -> left - pad to cr
                else -> left - pad to right + pad
            }
            val (y0, y1) = if (st < cb && sb > ct) st to sb else top - pad to bottom + pad
            val l = maxOf(x0, cl); val t = maxOf(y0, ct); val r = minOf(x1, cr); val b = minOf(y1, cb)
            if (l < r && t < b) intArrayOf(l, t, r - l, b - t) else null
        }
    }

    /**
     * Which of a screen's [slots] are another case's card for a card of [section] (each slot's `section`, as both dumps
     * give it): on a packed screen, a slot of another section, which the packing put there. On a whole view or a More
     * Info screen ([section] null), none: every card is the dashboard under test, and a card it spills over is a
     * layout to judge, not to mask. Nor a slot of the card's own section, the same case's other cards.
     */
    fun packedNeighbours(slots: List<JSONObject>, section: Int?): (Int) -> Boolean =
        { j -> section != null && j in slots.indices && slots[j].optInt("section", -1) != section }

    /**
     * Whether a run's [box] touches any of [bands] (both in one crop's px): its weight and width are read from the
     * screen's pixels in its box, and under a band those hold the neighbour's spill too, so it isn't weighed. Its text
     * is still checked as text.
     */
    fun underBand(box: IntArray?, bands: List<IntArray>): Boolean = box != null && bands.any { overlaps(box, it) }

    /**
     * The most of a card's crop [masks] may leave out and the card still be judged: half. A band runs the neighbour's
     * whole row from the crop's edge, so at 150 px one spilled tile can take most of a card, and the gates score what's
     * left as if it were the card (ink share and shape are means over the pixels they keep). Past half, the part left
     * out is larger than the part judged, and a match there says little about the card: such a card is unsettled, not
     * judged ([unjudged]), and keeps its `device-known.json` entry as it is.
     */
    const val MAX_COVERED = 0.5

    /** The share of a [w] x [h] crop that [masks] (crop px, x, y, w, h) cover together, each pixel once. */
    fun coveredShare(masks: List<IntArray>, w: Int, h: Int): Double {
        if (masks.isEmpty() || w <= 0 || h <= 0) return 0.0
        val hit = BooleanArray(w * h)
        for (r in masks) {
            for (y in maxOf(0, r[1]) until minOf(h, r[1] + r[3])) for (x in maxOf(0, r[0]) until minOf(w, r[0] + r[2])) hit[y * w + x] = true
        }
        return hit.count { it }.toDouble() / (w * h)
    }

    /** Why a card whose crop other cards' content covers [share] of can't be judged, or null when it can ([MAX_COVERED]). */
    fun unjudged(share: Double): String? =
        if (share > MAX_COVERED) "$UNJUDGED ${(share * 100).roundToInt()}% of its crop, past the ${(MAX_COVERED * 100).roundToInt()}% a card is judged with" else null

    /** How [unjudged]'s reason starts, for the report to find such cards. */
    const val UNJUDGED = "another card's content covers"

    /**
     * Whether [box] (screen px) lies on the cell of any slot [neighbour] holds but [slot] ([packedNeighbours]). A card's own run that does isn't weighed, but its
     * overflow is still judged: the text gates ([ParityGates.matchTexts]: `text-cut` when one side cuts it with an
     * ellipsis and the other runs it out of its box, `text-chars` when other characters show), the `size` gate when its
     * box differs, and ink and shape on its own pixels in its crop (only *other* slots' text masks anything).
     */
    fun onAnotherCard(box: IntArray?, slot: Int, cells: List<IntArray>, neighbour: (Int) -> Boolean): Boolean =
        box != null && cells.indices.any { it != slot && neighbour(it) && overlaps(box, cells[it]) }

    /**
     * Where ink comes into a [w] x [h] crop from outside it, on a [packed] screen (crop px, x, y, w, h). The crop is the
     * card's cell and [m] px round it, and its outer edge lies inside the gap between cells, where a card draws nothing
     * of its own: ink on that edge is another card's overflow running in, or the card's own running out, which the
     * `overflow` gate judges ([CardOverflow]). A w150 alarm panel's orange "Arming" pill ran past its cell into the
     * chips card packed to its right, with no text of its own in the crop, so no band of [masks] covered it; Vitro's
     * reached 2 px further, into the chips card's cell, and the chips card failed on shape with its own pixels matching
     * (#3043).
     *
     * For each side, the rows (or columns) where either image ([a], [b]) has ink on the crop's outer edge, [grow] px more
     * each way for the ink's antialiased rim, are left out on both sides from that edge to where the ink running in from
     * it ends, at least the margin, and [pad] px past it. Ink is off the background by more than [EDGE_INK] in a channel,
     * and the background along an edge runs between the edge's two ends, so a gradient behind the cards isn't ink. A
     * whole view or a More Info screen masks nothing: a spill there is the dashboard's own layout, to judge.
     *
     * Edge ink is left out only when another card provably owns it: [foreign], one per image, tells which crop px a
     * packed neighbour's reach holds ([CardOverflow.Reach.owns]), and [own] which px the card's own holds. Ink that both
     * hold, or neither (a detached icon with the background between it and its cell), stays in and is judged: a false
     * fail is far better than a false pass, and left out as another card's, a detached icon's 10 px move passed
     * everywhere (in-house review of #3078). How deep the mask runs is read on the rows it leaves out only, and stops
     * at the card's own px: the card's own bar in the grow window took the mask across the whole crop.
     */
    fun entering(
        a: IntArray, b: IntArray, w: Int, h: Int, m: Int, pad: Int, grow: Int, packed: Boolean,
        own: List<(Int, Int) -> Boolean>, foreign: List<(Int, Int) -> Boolean>,
    ): List<IntArray> {
        if (!packed || m <= 0 || w <= 2 * m || h <= 2 * m) return emptyList()
        val images = listOf(Edges(a, w, h), Edges(b, w, h))
        val out = ArrayList<IntArray>()
        for (side in 0 until 4) {
            val along = if (side % 2 == 0) h else w
            val across = if (side % 2 == 0) w else h
            // Whether image [i]'s ink on the edge at [p] is another card's: held by another card's reach, not this one's.
            fun theirs(i: Int, p: Int): Boolean {
                if (!images[i].ink(side, p, 0)) return false
                val at = images[i].at(side, p, 0)
                return foreign[i](at % w, at / w) && !own[i](at % w, at / w)
            }
            val hit = BooleanArray(along) { p -> images.indices.any { i -> theirs(i, p) } }
            for ((from, until) in runs(hit, grow)) {
                val reach = (from until until).maxOf { p -> images.indices.maxOf { i -> if (theirs(i, p)) images[i].reach(side, p, across, own[i]) else 0 } }
                val depth = minOf(across, maxOf(m, reach) + pad)
                out += when (side) {
                    0 -> intArrayOf(0, from, depth, until - from)
                    1 -> intArrayOf(from, 0, until - from, depth)
                    2 -> intArrayOf(w - depth, from, depth, until - from)
                    else -> intArrayOf(from, h - depth, until - from, depth)
                }
            }
        }
        return out
    }

    /** Which px of a crop another card's reach holds, one image's. */
    fun interface Owned {
        fun each(x0: Int, y0: Int, x1: Int, y1: Int, f: (Int, Int) -> Unit)
    }

    /** What the [reaches] of a screen's other cards hold, in a crop whose top-left is screen px ([x], [y]). */
    fun foreign(reaches: List<CardOverflow.Reach>, x: Int, y: Int): Owned = Owned { x0, y0, x1, y1, f ->
        for (r in reaches) r.eachOwned(x + x0, y + y0, x + x1, y + y1) { sx, sy -> f(sx - x, sy - y) }
    }

    /**
     * Stub for #3118's tests: the band rule before it, read from ownership at density 1.5 (margin 12, pad 18, grow 3):
     * the rows where another card's px lies on the crop's outer edge, out to where its px run from the edge ends (at
     * least the margin) and the pad past it, 3 rows more each way.
     */
    fun entering(w: Int, h: Int, packed: Boolean, own: List<(Int, Int) -> Boolean>, foreign: List<Owned>): List<IntArray> {
        if (!packed || w <= 24 || h <= 24) return emptyList()
        val held = BooleanArray(w * h)
        for (f in foreign) f.each(0, 0, w, h) { x, y -> if (own.none { it(x, y) }) held[y * w + x] = true }
        val out = ArrayList<IntArray>()
        for (side in 0 until 4) {
            val along = if (side % 2 == 0) h else w
            val across = if (side % 2 == 0) w else h
            fun at(p: Int, k: Int) = when (side) { 0 -> p * w + k; 1 -> k * w + p; 2 -> p * w + (w - 1 - k); else -> (h - 1 - k) * w + p }
            val hit = BooleanArray(along) { held[at(it, 0)] }
            var i = 0
            while (i < along) {
                if (!hit[i]) { i++; continue }
                var j = i
                while (j < along && hit[j]) j++
                val from = maxOf(0, i - 3); val until = minOf(along, j + 3)
                val reach = (i until j).maxOf { p -> var k = 0; while (k < across && held[at(p, k)]) k++; k }
                val depth = minOf(across, maxOf(12, reach) + 18)
                out += when (side) {
                    0 -> intArrayOf(0, from, depth, until - from)
                    1 -> intArrayOf(from, 0, until - from, depth)
                    2 -> intArrayOf(w - depth, from, depth, until - from)
                    else -> intArrayOf(from, h - depth, until - from, depth)
                }
                i = j
            }
        }
        return out
    }

    /** What other cards' content leaves out of a crop: [spill]'s bands and [entering]'s rows, and the share they cover. */
    class LeftOut(val masks: List<IntArray>, val covered: Double) {
        /**
         * Whether a run's [box] (crop px) touches any of [masks], a text band or incoming ink alike: its weight and width
         * would read the other card's pixels, so it isn't weighed ([underBand]).
         */
        fun under(box: IntArray?): Boolean = underBand(box, masks)
    }

    /** [spill] and [entering] together, and the share of the [w] x [h] crop they cover, each pixel once ([coveredShare]). */
    fun leftOut(spill: List<IntArray>, entering: List<IntArray>, w: Int, h: Int): LeftOut =
        (spill + entering).let { LeftOut(it, coveredShare(it, w, h)) }

    /**
     * A crop's edges, side by side ([entering]'s: left, top, right, bottom): pixel [k] px in from [side] at [p] along it,
     * the background there, and whether it's ink.
     */
    private class Edges(val img: IntArray, val w: Int, val h: Int) {
        fun at(side: Int, p: Int, k: Int): Int = when (side) {
            0 -> p * w + k
            1 -> k * w + p
            2 -> p * w + (w - 1 - k)
            else -> (h - 1 - k) * w + p
        }

        /** Each edge's two ends, the median of the 3 x 3 px at each corner: the background the edge runs between. */
        private val ends = Array(4) { side ->
            val n = if (side % 2 == 0) h else w
            intArrayOf(corner(side, 0, 1), corner(side, n - 1, -1))
        }

        private fun corner(side: Int, p: Int, step: Int): Int {
            val px = (0 until 3).flatMap { dp -> (0 until 3).map { k -> img[at(side, p + step * dp, k)] } }
            fun median(shift: Int) = px.map { (it shr shift) and 0xFF }.sorted()[px.size / 2]
            return (0xFF shl 24) or (median(16) shl 16) or (median(8) shl 8) or median(0)
        }

        fun background(side: Int, p: Int): Int {
            val n = if (side % 2 == 0) h else w
            val t = if (n <= 1) 0.0 else p.toDouble() / (n - 1)
            val (c0, c1) = ends[side].let { it[0] to it[1] }
            fun mix(shift: Int) = (((c0 shr shift) and 0xFF) * (1 - t) + ((c1 shr shift) and 0xFF) * t).roundToInt()
            return (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
        }

        fun ink(side: Int, p: Int, k: Int): Boolean = isInk(img[at(side, p, k)], background(side, p))

        /**
         * How far ink runs in from [side] at [p], px, up to [across]: the ink on the edge, carrying on within [EDGE_INK]
         * of its color, up to the card's own px ([mine]). The card's own border and fill aren't the ink coming in: read
         * as ink, an alert card's brown fill took the mask across its whole crop, under a w150 alarm panel's pill that
         * ran in at its edge (#3078).
         */
        fun reach(side: Int, p: Int, across: Int, mine: (Int, Int) -> Boolean): Int {
            val ref = img[at(side, p, 0)]
            var k = 0
            while (k < across && ink(side, p, k) && channelDiff(img[at(side, p, k)], ref) <= EDGE_INK && at(side, p, k).let { !mine(it % w, it / w) }) k++
            return k
        }
    }

    /** The runs of true in [hit], each [grow] more each way, merged where they meet: from, until. */
    private fun runs(hit: BooleanArray, grow: Int): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var i = 0
        while (i < hit.size) {
            if (!hit[i]) { i++; continue }
            var j = i
            while (j < hit.size && hit[j]) j++
            val from = maxOf(0, i - grow); val until = minOf(hit.size, j + grow)
            if (out.isNotEmpty() && from <= out.last().second) out[out.size - 1] = out.last().first to until else out += from to until
            i = j
        }
        return out
    }

    /** Whether [p] is ink on a background [bg]: off it by more than [EDGE_INK] in any channel. */
    private fun isInk(p: Int, bg: Int): Boolean = channelDiff(p, bg) > EDGE_INK

    /** How far apart two colors are: the most they differ by in a channel. */
    internal fun channelDiff(p: Int, q: Int): Int =
        maxOf(abs(((p shr 16) and 0xFF) - ((q shr 16) and 0xFF)), abs(((p shr 8) and 0xFF) - ((q shr 8) and 0xFF)), abs((p and 0xFF) - (q and 0xFF)))

    /**
     * How far off the background a channel must be for a pixel on the crop's edge to be ink: a faint shadow isn't. And
     * how close to the ink beside it a pixel must be to be that ink carrying on into a card ([Edges.reach],
     * [CardOverflow]): a card's own border and fill aren't the ink. Twice this, a w150 alarm panel's grey pill, hidden
     * under the alert card packed beside it, read as running 28 px into the alert from one antialiased row (a #565656
     * px against the alert's #614e16 fill), on #3078's run.
     */
    const val EDGE_INK = 32


    private fun edges(r: IntArray) = listOf(r[0], r[1], r[0] + r[2], r[1] + r[3])

    private fun overlaps(a: IntArray, b: IntArray): Boolean =
        a[0] < b[0] + b[2] && b[0] < a[0] + a[2] && a[1] < b[1] + b[3] && b[1] < a[1] + a[3]
}
