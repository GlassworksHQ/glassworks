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
 *    sides: a neighbour's overflow that brings no text into the crop decided a card's shape on #3035's run (#3043).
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
     * of its own: ink on that edge is another card's overflow running in (or the card's own overflow past [m], which the
     * text and `size` gates judge). A w150 alarm panel's orange "Arming" pill ran past its cell into the chips card packed
     * to its right, with no text of its own in the crop, so no band of [masks] covered it; Vitro's reached 2 px further,
     * into the chips card's cell, and the chips card failed on shape with its own pixels matching (#3043).
     *
     * For each side, the rows (or columns) where either image ([a], [b]) has ink on the crop's outer edge, [grow] px more
     * each way for the overflow's antialiased rim, are left out from that edge through the margin and [pad] px into the
     * cell, on both sides. Only ink that crosses the edge counts, so the verdict doesn't change with what the packing puts
     * beside the card, and the card's own overflow that stays in its margin is still judged. A whole view or a More
     * Info screen masks nothing: a spill there is the dashboard's own layout, to judge.
     */
    fun entering(a: IntArray, b: IntArray, w: Int, h: Int, m: Int, pad: Int, grow: Int, packed: Boolean): List<IntArray> {
        if (!packed || m <= 0 || w <= 2 * m || h <= 2 * m) return emptyList()
        val bgA = background(a, w, h); val bgB = background(b, w, h)
        fun ink(at: Int) = isInk(a[at], bgA) || isInk(b[at], bgB)
        val depth = m + pad
        val out = ArrayList<IntArray>()
        for ((y0, y1) in runs(BooleanArray(h) { ink(it * w) }, grow)) out += intArrayOf(0, y0, depth, y1 - y0)
        for ((y0, y1) in runs(BooleanArray(h) { ink(it * w + w - 1) }, grow)) out += intArrayOf(w - depth, y0, depth, y1 - y0)
        for ((x0, x1) in runs(BooleanArray(w) { ink(it) }, grow)) out += intArrayOf(x0, 0, x1 - x0, depth)
        for ((x0, x1) in runs(BooleanArray(w) { ink((h - 1) * w + it) }, grow)) out += intArrayOf(x0, h - depth, x1 - x0, depth)
        return out
    }

    /** What other cards' content leaves out of a crop: [spill]'s bands and [entering]'s rows. Not yet counted whole. */
    class LeftOut(val masks: List<IntArray>, val covered: Double)

    fun leftOut(spill: List<IntArray>, entering: List<IntArray>, w: Int, h: Int): LeftOut = LeftOut(spill + entering, coveredShare(spill, w, h))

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

    /** Whether [p] is ink on a crop whose background is [bg]: off it by more than [EDGE_INK] in any channel. */
    private fun isInk(p: Int, bg: Int): Boolean =
        maxOf(abs(((p shr 16) and 0xFF) - ((bg shr 16) and 0xFF)), abs(((p shr 8) and 0xFF) - ((bg shr 8) and 0xFF)), abs((p and 0xFF) - (bg and 0xFF))) > EDGE_INK

    /** A crop's background: the commonest color of its outer frame, which lies in the gap between cells. */
    private fun background(img: IntArray, w: Int, h: Int): Int {
        val counts = HashMap<Int, Int>()
        for (x in 0 until w) { counts.merge(img[x], 1, Int::plus); counts.merge(img[(h - 1) * w + x], 1, Int::plus) }
        for (y in 0 until h) { counts.merge(img[y * w], 1, Int::plus); counts.merge(img[y * w + w - 1], 1, Int::plus) }
        return counts.maxByOrNull { it.value }?.key ?: 0
    }

    /** How far off the background a channel must be for a pixel on the crop's edge to be ink: a faint shadow isn't. */
    const val EDGE_INK = 32

    private fun edges(r: IntArray) = listOf(r[0], r[1], r[0] + r[2], r[1] + r[3])

    private fun overlaps(a: IntArray, b: IntArray): Boolean =
        a[0] < b[0] + b[2] && b[0] < a[0] + a[2] && a[1] < b[1] + b[3] && b[1] < a[1] + a[3]
}
