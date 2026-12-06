/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A card's verdict can't read another card's content ([NeighbourSpill]). On #1582's run, a w150 layout-card's second
 * tile ran into the next section, a transparent tile card (`x-sections-tile-cardmod-light`): Vitro drew the spill over it,
 * HA's page didn't, and the card failed ink and shape (57.0%, SSIM 0.00), where exp/vitro's run, which packed another
 * case next to it, passed it.
 *
 * The screen here, device px at density 1.5: the card's cell at (300, 100), 225 x 90 (150 CSS px wide), its crop the cell
 * and 12 px (8 CSS px) round it; the left neighbour's cell at (39, 100), 24 CSS px away. Vitro's side draws the
 * neighbour's spilled tile (its fill, its icon and its text) over the card's left part; HA's doesn't.
 */
class NeighbourSpillTest {
    private val density = 1.5f
    private val pad = (NeighbourSpill.PAD_CSS * density).toInt()
    private val crop = intArrayOf(288, 88, 249, 114)
    private val w = crop[2]
    private val h = crop[3]
    private val own = intArrayOf(300, 100, 225, 90)
    private val left = intArrayOf(39, 100, 225, 90)
    private val right = intArrayOf(561, 100, 225, 90)
    private val cells = listOf(own, left, right)

    /** A packed screen: the card in section 0, its neighbours in sections 1 and 2, other cases the packing put there. */
    private val slots = listOf(0, 1, 2).map { JSONObject().put("section", it) }
    private val packed = NeighbourSpill.packedNeighbours(slots, 0)

    private val bg = 0xFF111111.toInt()
    private val card = 0xFF1C1C1C.toInt()
    private val tile = 0xFF2A2A2A.toInt()
    private val icon = 0xFFFFC107.toInt()
    private val ink = 0xFFE1E1E1.toInt()

    /** The card's own label (a run both dumps read, so masked as text) and its icon, a shape the gates judge. */
    private val label = intArrayOf(130, 30, 80, 14)

    private fun pixels(spill: Boolean, ownIcon: Boolean = true) = IntArray(w * h) { i ->
        val x = i % w; val y = i / w
        val inCard = x in 12 until 237 && y in 12 until 102
        when {
            // The neighbour's spilled tile: in its row's band, from the crop's left edge to just past its text.
            spill && x in 0 until 72 && y in 14 until 98 -> when {
                x in 8 until 32 && y in 40 until 64 -> icon
                x in 40 until 68 && y in 30 until 44 && (x / 2) % 2 == 0 -> ink
                x in 40 until 60 && y in 48 until 58 && (x / 2) % 2 == 0 -> ink
                else -> tile
            }
            y in label[1] until label[1] + label[3] && x in label[0] until label[0] + label[2] && (x / 3) % 2 == 0 -> ink
            ownIcon && x in 100 until 124 && y in 50 until 74 -> icon
            inCard -> card
            else -> bg
        }
    }

    /** Vitro's dump: the card's label (slot 0) and the neighbour's spilled "Patio Heater" and "On" (slot 1), screen px. */
    private val vitroDump = JSONObject().put(
        "texts",
        JSONArray()
            .put(text(0, crop[0] + label[0], crop[1] + label[1], label[2], label[3]))
            .put(text(1, crop[0] + 40, crop[1] + 30, 28, 14))
            .put(text(1, crop[0] + 40, crop[1] + 48, 20, 10)),
    )

    private fun text(slot: Int, x: Int, y: Int, bw: Int, bh: Int) =
        JSONObject().put("slot", slot).put("box", JSONObject().put("x", x).put("y", y).put("w", bw).put("h", bh))

    private val px = { o: JSONObject -> intArrayOf(o.getInt("x"), o.getInt("y"), o.getInt("w"), o.getInt("h")) }

    /** [NeighbourSpill.masks] in the crop's own px, as the report hands them to the gates. */
    private fun masksInCrop(dump: JSONObject) = NeighbourSpill.masks(dump, 0, crop, cells, px, pad, packed).map {
        intArrayOf(it[0] - crop[0], it[1] - crop[1], it[2], it[3])
    }

    @Test
    fun aNeighboursSpillDoesNotDecideTheCardsShape() {
        val web = pixels(spill = false)
        val vitro = pixels(spill = true)
        // Before: with the card's own text masked, the spill Vitro draws and HA doesn't failed the card.
        val before = ParityGates.worstSsim(web, vitro, w, h, density, listOf(label)).ssim
        assertTrue("before: $before", before < ParityGates.MIN_SSIM)
        // The spill's band left out: the card passes.
        val masks = masksInCrop(vitroDump)
        assertEquals("one band, from the crop's left edge to past the neighbour's text, in its row", listOf(listOf(0, 12, 40 + 28 + pad, 90)), masks.map { it.toList() })
        val after = ParityGates.worstSsim(web, vitro, w, h, density, listOf(label) + masks).ssim
        assertTrue("after: $after", after >= ParityGates.MIN_SSIM)
    }

    @Test
    fun theCardsOwnContentIsStillJudged() {
        // Vitro without the card's own icon, beside the spill: the band leaves the icon in, and the card fails.
        val web = pixels(spill = false)
        val vitro = pixels(spill = true, ownIcon = false)
        val masks = masksInCrop(vitroDump)
        assertTrue(ParityGates.worstSsim(web, vitro, w, h, density, listOf(label) + masks).ssim < ParityGates.MIN_SSIM)
    }

    @Test
    fun aNeighbourInItsOwnCellMasksNothing() {
        // The neighbour's text inside its own cell never reaches the card's crop.
        val dump = JSONObject().put("texts", JSONArray().put(text(1, 150, 130, 100, 14)).put(text(0, 420, 118, 80, 14)))
        assertEquals(emptyList<List<Int>>(), NeighbourSpill.masks(dump, 0, crop, cells, px, pad, packed).map { it.toList() })
        assertEquals(emptyList<List<Int>>(), NeighbourSpill.masks(JSONObject(), 0, crop, cells, px, pad, packed).map { it.toList() })
    }

    @Test
    fun aRightNeighboursSpillIsMaskedFromTheRightEdge() {
        // A neighbour to the right whose text reaches back into the crop: the band runs from before its text to the edge.
        val dump = JSONObject().put("texts", JSONArray().put(text(2, 500, 120, 30, 14)))
        assertEquals(listOf(listOf(500 - pad, 100, crop[0] + crop[2] - (500 - pad), 90)), NeighbourSpill.masks(dump, 0, crop, cells, px, pad, packed).map { it.toList() })
    }

    @Test
    fun aBandOverMostOfTheCropLeavesTheCardUnjudged() {
        // The tile above: its band is 86 x 90 of the 249 x 114 crop, 27%, and the card is judged on the rest.
        val small = masksInCrop(vitroDump)
        assertEquals(86.0 * 90 / (w * h), NeighbourSpill.coveredShare(small, w, h), 1e-9)
        assertEquals(null, NeighbourSpill.unjudged(NeighbourSpill.coveredShare(small, w, h)))
        // A neighbour whose text runs 140 px into the crop: its band is 198 px of the crop's 249, 63% of it. The gates would
        // score the card's last 51 px as the card, so it isn't judged, and the reason gives the number.
        val far = JSONObject().put("texts", JSONArray().put(text(1, crop[0] + 40, crop[1] + 30, 140, 14)))
        val big = masksInCrop(far)
        assertEquals(listOf(listOf(0, 12, 40 + 140 + pad, 90)), big.map { it.toList() })
        val share = NeighbourSpill.coveredShare(big, w, h)
        assertEquals(198.0 * 90 / (w * h), share, 1e-9)
        assertEquals("another card's content covers 63% of its crop, past the 50% a card is judged with", NeighbourSpill.unjudged(share))
        // Half exactly is still judged; just past it isn't.
        assertEquals(null, NeighbourSpill.unjudged(NeighbourSpill.MAX_COVERED))
        assertTrue(NeighbourSpill.unjudged(NeighbourSpill.MAX_COVERED + 0.001) != null)
    }

    @Test
    fun bandsThatOverlapCoverTheirPixelsOnce() {
        // Each side's band over the same place (both dumps read the spill): the share counts each pixel once.
        val band = intArrayOf(0, 12, 86, 90)
        assertEquals(86.0 * 90 / (w * h), NeighbourSpill.coveredShare(listOf(band, band.copyOf()), w, h), 1e-9)
        // A band partly outside the crop counts only its part inside.
        assertEquals(10.0 * 90 / (w * h), NeighbourSpill.coveredShare(listOf(intArrayOf(-20, 12, 30, 90)), w, h), 1e-9)
        assertEquals(0.0, NeighbourSpill.coveredShare(emptyList(), w, h), 0.0)
    }

    @Test
    fun aWholeViewKeepsEveryPixel() {
        // A whole view (or a More Info screen): no batch sections, every card the dashboard under test. Its slot 1
        // spilling over the card is the view's own layout, to judge, not to mask: no band, no covered share, its runs
        // weighed.
        val whole = NeighbourSpill.packedNeighbours(listOf(-1, -1, -1).map { JSONObject().put("section", it) }, null)
        assertEquals(emptyList<List<Int>>(), NeighbourSpill.masks(vitroDump, 0, crop, cells, px, pad, whole).map { it.toList() })
        assertFalse(NeighbourSpill.onAnotherCard(intArrayOf(480, 130, 90, 14), 0, cells, whole))
        val web = pixels(spill = false)
        val vitro = pixels(spill = true)
        // The spill stays in the score, and the card fails as it should.
        assertTrue(ParityGates.worstSsim(web, vitro, w, h, density, listOf(label)).ssim < ParityGates.MIN_SSIM)
        // On a packed screen, a slot of the card's own section is the same case's card: not masked either. Another
        // section's is.
        val sameCase = NeighbourSpill.packedNeighbours(listOf(0, 0, 2).map { JSONObject().put("section", it) }, 0)
        assertEquals(emptyList<List<Int>>(), NeighbourSpill.masks(vitroDump, 0, crop, cells, px, pad, sameCase).map { it.toList() })
        assertFalse(NeighbourSpill.onAnotherCard(intArrayOf(10, 130, 90, 14), 0, cells, sameCase))
        assertTrue(NeighbourSpill.onAnotherCard(intArrayOf(480, 130, 90, 14), 0, cells, sameCase))
    }

    @Test
    fun aRunUnderAnIncomingBandIsNotWeighed() {
        // The card's own run, inside its own cell, under the left neighbour's band (crop px 0..86): its weight and width
        // would be read over the neighbour's same-colored text there, so it isn't weighed. One clear of the band is.
        val band = masksInCrop(vitroDump)
        assertTrue(NeighbourSpill.underBand(intArrayOf(60, 30, 50, 14), band))
        assertFalse(NeighbourSpill.underBand(intArrayOf(label[0], label[1], label[2], label[3]), band))
        assertFalse(NeighbourSpill.underBand(intArrayOf(86, 30, 40, 14), band))
        assertFalse(NeighbourSpill.underBand(null, band))
        assertFalse(NeighbourSpill.underBand(intArrayOf(60, 30, 50, 14), emptyList()))
    }

    @Test
    fun theCardsOwnTextOnAnotherCardIsNotWeighed() {
        // The card's run that ends inside the right neighbour's cell (#1582: "Patio Heater", weighed over the next card's
        // pixels at +159%) isn't weighed; one in its own cell, or in the gap, is.
        assertTrue(NeighbourSpill.onAnotherCard(intArrayOf(480, 130, 90, 14), 0, cells, packed))
        assertFalse(NeighbourSpill.onAnotherCard(intArrayOf(420, 130, 90, 14), 0, cells, packed))
        assertFalse(NeighbourSpill.onAnotherCard(intArrayOf(500, 130, 40, 14), 0, cells, packed))
        assertFalse(NeighbourSpill.onAnotherCard(null, 0, cells, packed))
    }
}
