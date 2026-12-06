/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.json.JSONObject

/**
 * Another card's content on a device screen, where it lands on the card being scored.
 *
 * The device run packs many cases on one screen, a section each (lib/batches.mjs), and a card at 150 px can paint past its
 * section: a layout-card's grid puts its second tile in a column at its min-content width, which runs into the next
 * section. What lands there depends on which case the run put next to it, and that changes with the run's selection (a
 * pull request draws only the cases it can affect, and packs those): the same card passed on one run and failed on
 * another with neither engine changed. The two engines also stack such a spill differently: HA paints the later section
 * over it, Vitro paints it into an island's page under the island's card ([dev.glassworks.engine.vitro.cards.IslandSpill])
 * or over a transparent card. So a card's score must not read another card's content:
 *
 *  - [masks]: where another slot's text reaches into the card's crop, that slot's row band, from the crop's edge on its
 *    side to past the end of its text, is left out of the card's pixels, ink and shape on both sides. A slot that stays
 *    in its own cell never reaches a neighbour's crop (the crop is the cell and 8 CSS px; cells are 24 px apart), so
 *    every other card keeps every pixel.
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
     * Screen px, clamped to the crop. [toPx] reads a run's `box` as screen px.
     */
    fun masks(dump: JSONObject, slot: Int, crop: IntArray, cells: List<IntArray>, toPx: (JSONObject) -> IntArray?, pad: Int): List<IntArray> {
        val texts = dump.optJSONArray("texts") ?: return emptyList()
        val reaching = LinkedHashMap<Int, MutableList<IntArray>>()
        for (i in 0 until texts.length()) {
            val t = texts.optJSONObject(i) ?: continue
            val j = t.optInt("slot", -1)
            if (j == slot || j !in cells.indices) continue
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

    /** Whether [box] (screen px) lies on any of [cells] but [slot]'s. */
    fun onAnotherCard(box: IntArray?, slot: Int, cells: List<IntArray>): Boolean =
        box != null && cells.indices.any { it != slot && overlaps(box, cells[it]) }

    private fun edges(r: IntArray) = listOf(r[0], r[1], r[0] + r[2], r[1] + r[3])

    private fun overlaps(a: IntArray, b: IntArray): Boolean =
        a[0] < b[0] + b[2] && b[0] < a[0] + a[2] && a[1] < b[1] + b[3] && b[1] < a[1] + a[3]
}
