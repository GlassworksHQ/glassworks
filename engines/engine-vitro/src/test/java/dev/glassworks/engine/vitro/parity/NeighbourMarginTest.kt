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

    /**
     * [NeighbourSpill.entering] on a crop alone: none of its px are the card's own, and the neighbour's reach holds its
     * pill's px in each image ([a], [b]), as [CardOverflow] gives them on a whole screen.
     */
    private fun entering(a: IntArray, b: IntArray, packed: Boolean = true, color: Int = pill) =
        NeighbourSpill.entering(w, h, packed, own = CardOverflowTest.NOBODY,
            foreign = CardOverflowTest.ownedWhere(listOf(a, b).map { img -> { x: Int, y: Int -> img[y * w + x] == color } }))

    @Test
    fun aNeighboursOverflowComingIntoTheCropDoesNotDecideTheCard() {
        // HA's pill ends 6 px into the crop, Vitro's 15 px, 3 px into the card's cell, as on the run.
        val web = pixels(pillEnd = 6)
        val vitro = pixels(pillEnd = 15)
        // Before: the pill's ends failed the card's shape and ink.
        assertTrue(ParityGates.worstSsim(web, vitro, w, h, density).ssim < ParityGates.MIN_SSIM)
        assertTrue(ink(web, vitro, emptyList()) > ParityGates.MAX_INK_SHARE)
        // The pill's px, in either image, left out of both: the card passes.
        val masks = entering(web, vitro)
        assertEquals(listOf(listOf(0, 30, 15, 36)), masks.map { it.toList() })
        assertTrue(ParityGates.worstSsim(web, vitro, w, h, density, masks).ssim >= ParityGates.MIN_SSIM)
        assertEquals(0.0, ink(web, vitro, masks), 0.0)
    }

    @Test
    fun anOverflowFromTheRightComesInFromTheRightEdge() {
        val web = pixels(pillEnd = 6, pillFromRight = true)
        val vitro = pixels(pillEnd = 15, pillFromRight = true)
        assertEquals(listOf(listOf(w - 15, 30, 15, 36)), entering(web, vitro).map { it.toList() })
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
    fun anOverflowFarIntoTheCellIsMaskedToItsEnd() {
        // Vitro's pill comes 50 px in, 38 px into the cell: the mask follows it to its end, so none of it decides the card.
        val web = pixels(pillEnd = 6)
        val vitro = pixels(pillEnd = 50)
        val masks = entering(web, vitro)
        assertEquals(listOf(listOf(0, 30, 50, 36)), masks.map { it.toList() })
        assertTrue(ParityGates.worstSsim(web, vitro, w, h, density, masks).ssim >= ParityGates.MIN_SSIM)
    }

    @Test
    fun aLabelUnderIncomingInkIsNotWeighed() {
        // The neighbour's pill comes in over a label of the card's, with no text of the neighbour's in the crop, so no
        // text band covers it (CodeRabbit on #3078): the label's weight and width would read the pill's pixels.
        val outside = NeighbourSpill.leftOut(emptyList(), entering(pixels(pillEnd = 6), pixels(pillEnd = 15)), w, h)
        assertTrue(outside.under(intArrayOf(4, 34, 40, 14)))
        // A label below the pill's rows is weighed.
        assertFalse(outside.under(intArrayOf(20, 80, 40, 14)))
    }

    /**
     * What [NeighbourSpill.entering] leaves out of the owner's crop on [CardOverflowTest.touching]'s screens, the
     * owner's bar starting at [barStart]: px the owner's reach holds are its own, px the victim's holds are another
     * card's, each card measured on both screens ([CardOverflow.measurePair]). Screen px, [x], [y], to the crop's.
     */
    private fun ownerMasks(barStart: Int): List<IntArray> {
        val owner = intArrayOf(30, 40, 225, 90)
        val victim = intArrayOf(291, 40, 225, 90)
        val sw = 600
        val sh = 200
        val screens = listOf(265, 275).map { CardOverflowTest.touching(sw, sh, owner, victim, it, barStart) }
        fun reaches(cell: IntArray, other: IntArray) =
            CardOverflow.measurePair(CardOverflow.Screen(screens[0], sw, sh, cell, listOf(other)), CardOverflow.Screen(screens[1], sw, sh, cell, listOf(other))).toList()
        val own = reaches(owner, victim).map { r -> { x: Int, y: Int -> r.owns(owner[0] - m + x, owner[1] - m + y) } }
        val foreign = reaches(victim, owner).map { NeighbourSpill.foreign(listOf(it), owner[0] - m, owner[1] - m) }
        return NeighbourSpill.entering(w, h, packed = true, own = own, foreign = foreign)
    }

    /** Whether any of [masks] covers the owner's screen px ([x], [y]), the owner at (30, 40). */
    private fun covers(masks: List<IntArray>, x: Int, y: Int): Boolean {
        val cx = x - (30 - m); val cy = y - (40 - m)
        return masks.any { r -> cx in r[0] until r[0] + r[2] && cy in r[1] until r[1] + r[3] }
    }

    /**
     * The in-house review's case on #3078 ([CardOverflowTest.touching]), the owner's crop: the victim's pill comes in on
     * its right edge (rows 60 to 70), and right under it the card's own bar runs out across that edge in Vitro (rows 71
     * to 100). Only the pill's px and its rim are left out. The bar is the card's own, and stays in.
     */
    @Test
    fun theCardsOwnBarUnderANeighboursPillStaysInTheCrop() {
        val masks = ownerMasks(barStart = 250)
        assertTrue(covers(masks, 260, 65))
        assertTrue(covers(masks, 251, 65))
        assertFalse(covers(masks, 260, 71))
        assertFalse(covers(masks, 260, 80))
        // Nothing past the pill and its rim: rows 59 to 71, from x 249.
        assertTrue(masks.all { r -> r[1] >= 59 - (40 - m) && r[1] + r[3] <= 72 - (40 - m) && r[0] >= 249 - (30 - m) })
        // A label on the bar's rows is weighed.
        assertFalse(NeighbourSpill.leftOut(emptyList(), masks, w, h).under(intArrayOf(w - 40, 50, 30, 14)))
    }

    /**
     * The same with the owner's bar starting at x 30, across its whole cell (in-house review of 8fc40d5). The mask is the
     * pill's px only: the bar's rows in the grow window reached 237 px, and the mask ran across the whole crop.
     */
    @Test
    fun theCardsOwnRowsDontSetHowDeepTheMaskRuns() {
        val masks = ownerMasks(barStart = 30)
        assertTrue(covers(masks, 260, 65))
        assertFalse(covers(masks, 200, 72))
        assertTrue(masks.all { r -> r[0] >= 249 - (30 - m) })
    }

    /**
     * The card is a brown alert card, and a neighbour's grey pill runs in at its left edge and on under it (a w150 alarm
     * panel beside an alert card, on #3078's run). The mask is the pill's px only, which [CardOverflow] tells from the
     * card's own fill ([CardOverflowTest.theNextCardsBorderOverAPillIsNotThePill]). Read as ink, the fill took the mask
     * across the whole crop.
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
        assertEquals(listOf(listOf(0, 30, m, 36)), entering(px, px, color = 0xFF9E9E9E.toInt()).map { it.toList() })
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
