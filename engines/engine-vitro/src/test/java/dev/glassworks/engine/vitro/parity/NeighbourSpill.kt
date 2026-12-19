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
 *  - [entering]: ink a packed neighbour provably owns, running into the crop, is left out on both sides, px by px: a
 *    neighbour's overflow that brings no text into the crop decided a card's shape on #3035's run (#3043). The card
 *    that draws it answers for it ([CardOverflow]). The share it covers counts as [masks]' does ([leftOut]), and a text
 *    run under it isn't weighed. The card's own ink, and ink no card provably owns, stay in the crop, judged, and the
 *    `overflow` gate judges how far the card's own runs.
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

    /** Which px of a crop another card's reach holds, one image's: each of them in crop px [x0] until [x1], [y0] until [y1]. */
    fun interface Owned {
        fun each(x0: Int, y0: Int, x1: Int, y1: Int, f: (Int, Int) -> Unit)
    }

    /**
     * Which of the web's [web] slots goes with which of Vitro's [vitro]: the same section's (a slot with no `section` is
     * section 0, as the report's units read it), in order, as many as both sides have. The report measures each pair
     * together ([CardOverflow.measurePair]).
     */
    fun pairSlots(web: List<JSONObject>, vitro: List<JSONObject>): Map<Int, Int> {
        val out = LinkedHashMap<Int, Int>()
        for (sec in web.map { it.optInt("section") }.distinct()) {
            web.indices.filter { web[it].optInt("section") == sec }.zip(vitro.indices.filter { vitro[it].optInt("section") == sec }).forEach { (a, b) -> out[a] = b }
        }
        return out
    }

    /**
     * What the [reaches] of a screen's other cards hold, in a crop whose top-left is screen px ([x], [y]): the cards the
     * report passes are the packed neighbours ([packedNeighbours]), so the same case's other cards, and every card on a
     * whole view, never count as another card here.
     */
    fun foreign(reaches: List<CardOverflow.Reach>, x: Int, y: Int): Owned = Owned { x0, y0, x1, y1, f ->
        for (r in reaches) r.eachOwned(x + x0, y + y0, x + x1, y + y1) { sx, sy -> f(sx - x, sy - y) }
    }

    /**
     * Where another card's ink lies in a [w] x [h] crop, on a [packed] screen (crop px, x, y, w, h). A w150 alarm panel's
     * orange "Arming" pill ran past its cell into the chips card packed to its right, with no text of its own in the
     * crop, so no band of [masks] covered it; Vitro's reached 2 px further, into the chips card's cell, and the chips
     * card failed on shape with its own pixels matching (#3043). The card that draws such ink answers for it
     * ([CardOverflow]).
     *
     * A px is left out only when another card provably owns it: [foreign], one per image, gives the crop px a packed
     * neighbour's reach holds ([CardOverflow.Reach.eachOwned]: its ink across the gap and on into this card, with its
     * antialiased rim), and [own] which px this card's holds. The mask is those px less every px this card's own reach
     * holds, on both images: a px either image's neighbour holds is left out of both. Ink that
     * both cards hold, or neither (a detached icon with the background between it and its cell), stays in and is
     * judged: a false fail is far better than a false pass. Left out as a band of rows from the crop's edge, past the
     * ink's end by a pad, a detached icon on the pill's rows moved 10 px and passed, as did the card's own overflow
     * growing inside the band (#3118). A whole view or a More Info screen masks nothing: a spill there is the
     * dashboard's own layout, to judge.
     */
    fun entering(w: Int, h: Int, packed: Boolean, own: List<(Int, Int) -> Boolean>, foreign: List<Owned>): List<IntArray> {
        if (!packed || w <= 0 || h <= 0) return emptyList()
        val hit = BooleanArray(w * h)
        for (f in foreign) f.each(0, 0, w, h) { x, y -> if (own.none { it(x, y) }) hit[y * w + x] = true }
        // Each row's runs, a rect per run, the same run on the rows below it made one taller rect.
        val out = ArrayList<IntArray>()
        val open = HashMap<Long, IntArray>()
        for (y in 0 until h) {
            val seen = HashSet<Long>()
            var x = 0
            while (x < w) {
                if (!hit[y * w + x]) { x++; continue }
                val start = x
                while (x < w && hit[y * w + x]) x++
                val key = start.toLong() shl 32 or x.toLong()
                seen += key
                val r = open[key]
                if (r != null && r[1] + r[3] == y) r[3]++ else IntArray(4).also { n -> n[0] = start; n[1] = y; n[2] = x - start; n[3] = 1; open[key] = n; out += n }
            }
            open.keys.retainAll(seen)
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

    /** How far apart two colors are: the most they differ by in a channel. */
    internal fun channelDiff(p: Int, q: Int): Int =
        maxOf(abs(((p shr 16) and 0xFF) - ((q shr 16) and 0xFF)), abs(((p shr 8) and 0xFF) - ((q shr 8) and 0xFF)), abs((p and 0xFF) - (q and 0xFF)))

    /**
     * How far off the background a channel must be for a pixel past a card's cell to be ink: a faint shadow isn't. And
     * how close to the ink beside it a pixel must be to be that ink carrying on into a card ([CardOverflow]): a card's
     * own border and fill aren't the ink. Twice this, a w150 alarm panel's grey pill, hidden
     * under the alert card packed beside it, read as running 28 px into the alert from one antialiased row (a #565656
     * px against the alert's #614e16 fill), on #3078's run.
     */
    const val EDGE_INK = 32


    private fun edges(r: IntArray) = listOf(r[0], r[1], r[0] + r[2], r[1] + r[3])

    private fun overlaps(a: IntArray, b: IntArray): Boolean =
        a[0] < b[0] + b[2] && b[0] < a[0] + a[2] && a[1] < b[1] + b[3] && b[1] < a[1] + a[3]
}
