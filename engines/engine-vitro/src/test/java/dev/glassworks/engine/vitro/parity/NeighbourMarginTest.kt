/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A neighbour's overflow that comes into a card's crop doesn't decide the card ([NeighbourSpill.entering], #3043). On
 * #3035's run, a w150 alarm panel's orange "Arming" pill ran past its cell into the chips card packed to its right. Its
 * text stayed out of the crop, so no band masked it. Vitro's pill reached a little further, past the crop's margin into
 * the chips card's cell, and the chips card failed on shape (SSIM 0.31) with its own pixels matching.
 *
 * The crop here, device px at density 1.5: the card's cell is 225 x 90 (150 CSS px wide), and the crop adds 12 px
 * (8 CSS px) round it, 249 x 114.
 */
class NeighbourMarginTest {
    private val density = 1.5f
    private val m = (8 * density).toInt()
    private val pad = (NeighbourSpill.PAD_CSS * density).toInt()
    private val grow = (2 * density).toInt()
    private val w = 225 + 2 * m
    private val h = 90 + 2 * m

    private val bg = 0xFF111111.toInt()
    private val card = 0xFF1C1C1C.toInt()
    private val pill = 0xFFFF9800.toInt()
    private val icon = 0xFFFFC107.toInt()

    /**
     * The card and its own icon, the neighbour's pill coming in from the crop's left edge to [pillEnd], and the card's
     * own badge running [ownOverflow] px past its right edge, inside the margin.
     */
    private fun pixels(pillEnd: Int, ownIcon: Boolean = true, ownOverflow: Int = 0, pillFromRight: Boolean = false) = IntArray(w * h) { i ->
        val x = i % w; val y = i / w
        val inPill = y in 30 until 66 && if (pillFromRight) x >= w - pillEnd else x < pillEnd
        when {
            inPill -> pill
            ownOverflow > 0 && x in w - m - 20 until w - m + ownOverflow && y in 40 until 60 -> icon
            ownIcon && x in 100 until 124 && y in 50 until 74 -> icon
            x in m until w - m && y in m until h - m -> card
            else -> bg
        }
    }

    private fun differs(a: IntArray, b: IntArray) = BooleanArray(a.size) { a[it] != b[it] }

    private fun ink(a: IntArray, b: IntArray, masks: List<IntArray>) =
        ParityGates.inkShare(a, b, differs(a, b), ParityGates.boxMask(masks, w, h, 1.0, 1.0)).share

    /** [NeighbourSpill.entering] on a crop alone: none of its px are the card's own, and edge ink is another card's. */
    private fun entering(a: IntArray, b: IntArray, packed: Boolean = true) =
        NeighbourSpill.entering(a, b, w, h, m, pad, grow, packed, own = CardOverflowTest.NOBODY, foreign = CardOverflowTest.ANYONE)

    @Test
    fun aNeighboursOverflowComingIntoTheCropDoesNotDecideTheCard() {
        // HA's pill ends 6 px into the crop, Vitro's 15 px, 3 px into the card's cell, as on the run.
        val web = pixels(pillEnd = 6)
        val vitro = pixels(pillEnd = 15)
        // Before: the pill's ends failed the card's shape and ink.
        assertTrue(ParityGates.worstSsim(web, vitro, w, h, density).ssim < ParityGates.MIN_SSIM)
        assertTrue(ink(web, vitro, emptyList()) > ParityGates.MAX_INK_SHARE)
        // The rows the pill comes in on, from the crop's edge to the pill's end and a pad past it, left out: the card
        // passes.
        val masks = entering(web, vitro)
        assertEquals(listOf(listOf(0, 30 - grow, 15 + pad, 36 + 2 * grow)), masks.map { it.toList() })
        assertTrue(ParityGates.worstSsim(web, vitro, w, h, density, masks).ssim >= ParityGates.MIN_SSIM)
        assertEquals(0.0, ink(web, vitro, masks), 0.0)
    }

    @Test
    fun anOverflowFromTheRightComesInFromTheRightEdge() {
        val web = pixels(pillEnd = 6, pillFromRight = true)
        val vitro = pixels(pillEnd = 15, pillFromRight = true)
        assertEquals(listOf(listOf(w - 15 - pad, 30 - grow, 15 + pad, 36 + 2 * grow)), entering(web, vitro).map { it.toList() })
    }

    @Test
    fun theCardsOwnOverflowInItsMarginIsStillJudged() {
        // Vitro's own badge runs 8 px past the card's right edge, inside the margin; HA's doesn't. Nothing crosses the
        // crop's edge, so nothing is masked, and the card fails.
        val web = pixels(pillEnd = 0)
        val vitro = pixels(pillEnd = 0, ownOverflow = 8)
        val masks = entering(web, vitro)
        assertEquals(emptyList<List<Int>>(), masks.map { it.toList() })
        assertTrue(ParityGates.worstSsim(web, vitro, w, h, density, masks).ssim < ParityGates.MIN_SSIM)
    }

    @Test
    fun theCardsOwnContentIsStillJudged() {
        // Vitro without the card's own icon, beside the incoming pill: the mask leaves the icon in, and the card fails.
        val web = pixels(pillEnd = 6)
        val vitro = pixels(pillEnd = 15, ownIcon = false)
        assertTrue(ParityGates.worstSsim(web, vitro, w, h, density, entering(web, vitro)).ssim < ParityGates.MIN_SSIM)
    }

    @Test
    fun aWholeViewMasksNothing() {
        // A whole view or a More Info screen: every card is the dashboard under test, and what runs into a card's crop
        // is its layout's, to judge.
        val web = pixels(pillEnd = 6)
        val vitro = pixels(pillEnd = 15)
        assertEquals(emptyList<List<Int>>(), entering(web, vitro, packed = false).map { it.toList() })
    }

    @Test
    fun aGradientBackgroundIsNotInk() {
        // The glass theme's background is a gradient: down the crop's left edge it runs from #101010 to #707070, with
        // nothing coming in. Against one color for the whole frame, most of that edge read as ink and was masked.
        fun gradient() = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val v = 0x10 + 0x60 * y / (h - 1)
            if (x in m until w - m && y in m until h - m) card else (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        assertEquals(emptyList<List<Int>>(), entering(gradient(), gradient()).map { it.toList() })
    }

    @Test
    fun anOverflowReachingPastThePadIsMaskedToItsEnd() {
        // Vitro's pill comes 50 px in, 38 px into the cell, past the pad: the mask follows it to its end and past it by
        // the pad, so none of it decides the card.
        val web = pixels(pillEnd = 6)
        val vitro = pixels(pillEnd = 50)
        val masks = entering(web, vitro)
        assertEquals(listOf(listOf(0, 30 - grow, 50 + pad, 36 + 2 * grow)), masks.map { it.toList() })
        assertTrue(ParityGates.worstSsim(web, vitro, w, h, density, masks).ssim >= ParityGates.MIN_SSIM)
    }

    @Test
    fun aLabelUnderIncomingInkIsNotWeighed() {
        // The neighbour's pill comes in over a label of the card's, with no text of the neighbour's in the crop, so no
        // text band covers it (CodeRabbit on #3078): the label's weight and width would read the pill's pixels.
        val outside = NeighbourSpill.leftOut(emptyList(), entering(pixels(pillEnd = 6), pixels(pillEnd = 15)), w, h)
        assertTrue(outside.under(intArrayOf(20, 34, 40, 14)))
        // A label below the pill's rows is weighed.
        assertFalse(outside.under(intArrayOf(20, 80, 40, 14)))
    }

    /**
     * What [NeighbourSpill.entering] leaves out of the owner's crop on [CardOverflowTest.touching]'s screens, the
     * owner's bar starting at [barStart]: px the owner's reach holds are its own, px the victim's holds are another
     * card's.
     */
    private fun ownerMasks(barStart: Int): List<List<Int>> {
        val owner = intArrayOf(30, 40, 225, 90)
        val victim = intArrayOf(291, 40, 225, 90)
        val sw = 600
        val sh = 200
        val screens = listOf(265, 275).map { CardOverflowTest.touching(sw, sh, owner, victim, it, barStart) }
        fun reaches(cell: IntArray, other: IntArray) = screens.map { px ->
            CardOverflow.measure(px, sw, sh, cell, listOf(other)).let { reach -> { x: Int, y: Int -> reach.owns(owner[0] - m + x, owner[1] - m + y) } }
        }
        val (web, vitro) = screens.map { px -> IntArray(w * h) { i -> px[(owner[1] - m + i / w) * sw + owner[0] - m + i % w] } }
        return NeighbourSpill.entering(web, vitro, w, h, m, pad, grow, packed = true, own = reaches(owner, victim), foreign = reaches(victim, owner))
            .map { it.toList() }
    }

    /**
     * The in-house review's case on #3078 ([CardOverflowTest.touching]), the owner's crop: the victim's pill comes in on
     * its right edge (rows 60 to 70), and right under it the card's own bar runs out across that edge in Vitro (rows 71
     * to 100). Only the pill's rows are left out, out to where the pill ends and the pad past it. The bar's rows are the
     * card's own, and stay in.
     */
    @Test
    fun theCardsOwnBarUnderANeighboursPillStaysInTheCrop() {
        val masks = ownerMasks(barStart = 250)
        // Screen rows 60 to 70 are the crop's 32 to 42; the pill reaches 17 px in from the edge.
        assertEquals(listOf(listOf(w - 17 - pad, 32 - grow, 17 + pad, 11 + 2 * grow)), masks)
        // A label on the bar's rows is weighed.
        assertFalse(NeighbourSpill.leftOut(emptyList(), masks.map { it.toIntArray() }, w, h).under(intArrayOf(w - 40, 50, 30, 14)))
    }

    /**
     * The same with the owner's bar starting at x 30, across its whole cell (in-house review of 8fc40d5). How deep the
     * mask runs comes from the pill's rows only, and stops at the card's own px: the bar's rows in the grow window
     * reached 237 px, and the mask ran across the whole crop, over the card's own icon there.
     */
    @Test
    fun theCardsOwnRowsDontSetHowDeepTheMaskRuns() {
        assertEquals(listOf(listOf(w - 17 - pad, 32 - grow, 17 + pad, 11 + 2 * grow)), ownerMasks(barStart = 30))
    }

    /**
     * The card is a brown alert card, and a neighbour's grey pill runs in at its left edge and on under it (a w150 alarm
     * panel beside an alert card, on #3078's run). The card's own fill isn't the pill: the mask stops where the pill
     * does, the margin and the pad. Read as ink, the fill took the mask across the whole crop.
     */
    @Test
    fun theCardsOwnFillIsNotIncomingInk() {
        val brown = 0xFF614E16.toInt()
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                x in m until w - m && y in m until h - m -> brown
                y in 30 until 66 && x < m -> 0xFF9E9E9E.toInt()
                else -> bg
            }
        }
        assertEquals(listOf(listOf(0, 30 - grow, m + pad, 36 + 2 * grow)), entering(px, px).map { it.toList() })
    }

    @Test
    fun incomingInkCountsTowardWhatTheCardIsJudgedWithout() {
        // A neighbour's tile comes in over most of the card's rows and far into it: what's left can't stand for the
        // card, so it isn't judged, as with a text band ([NeighbourSpill.MAX_COVERED]).
        val web = IntArray(w * h) { i -> val x = i % w; val y = i / w; if (x < 180 && y in 4 until h - 4) pill else if (x in m until w - m && y in m until h - m) card else bg }
        val left = NeighbourSpill.leftOut(emptyList(), entering(web, web), w, h)
        assertTrue("covered ${left.covered}", left.covered > NeighbourSpill.MAX_COVERED)
        assertTrue(NeighbourSpill.unjudged(left.covered) != null)
    }
}
