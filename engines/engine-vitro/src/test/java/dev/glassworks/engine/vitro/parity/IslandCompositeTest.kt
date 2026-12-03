/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.engine.vitro.device.IslandComposite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The device run's test for an island composited only down to a line (#1442): a CI capture of
 * `w498/x-census-apexcharts-card-offset-states` drew the card's title and the top of its chart, then pure black to its
 * bottom, while HA's dark card is #1c1c1c.
 */
class IslandCompositeTest {
    private val card = 0xFF1C1C1C.toInt()
    private val page = 0xFF18181B.toInt()

    /** A [w] x [h] screenshot of [card] with its rows from [blackFrom] down pure black. */
    private fun shot(w: Int, h: Int, blackFrom: Int, fill: Int = card) =
        IntArray(w * h) { i -> if (i / w >= blackFrom) IslandComposite.BLACK else fill }

    @Test
    fun anIslandBlackFromALineToItsBottomIsOnlyPartlyComposited() {
        val px = shot(120, 200, blackFrom = 60)
        assertEquals(140, IslandComposite.blackRowsAtBottom(px, 120, 200, 0, 0, 120, 200))
        assertTrue(IslandComposite.partlyComposited(px, 120, 200, 0, 0, 120, 200, minRows = 21))
    }

    @Test
    fun aDrawnCardIsNot() {
        val px = shot(120, 200, blackFrom = 200)
        assertEquals(0, IslandComposite.blackRowsAtBottom(px, 120, 200, 0, 0, 120, 200))
        assertFalse(IslandComposite.partlyComposited(px, 120, 200, 0, 0, 120, 200, minRows = 21))
    }

    @Test
    fun nearBlackIsNotBlack() {
        // A dark page or card a level or two above black (#18181b, #010101) is drawn: only opaque #000000 counts.
        for (c in listOf(page, 0xFF010101.toInt(), 0x00000000)) {
            val px = IntArray(120 * 200) { c }
            assertFalse(Integer.toHexString(c), IslandComposite.partlyComposited(px, 120, 200, 0, 0, 120, 200, minRows = 21))
        }
    }

    @Test
    fun aThinBlackLineAtTheBottomOrABandThatStopsShortOfItIsDrawn() {
        // A card's own black line at its foot (a border, an axis) is a few rows: under the 8 dp the run asks for.
        assertFalse(IslandComposite.partlyComposited(shot(120, 200, blackFrom = 196), 120, 200, 0, 0, 120, 200, minRows = 21))
        // Black in the middle with drawn rows under it: not an uncomposited bottom.
        val px = shot(120, 200, blackFrom = 60).also { a -> for (y in 180 until 200) for (x in 0 until 120) a[y * 120 + x] = card }
        assertFalse(IslandComposite.partlyComposited(px, 120, 200, 0, 0, 120, 200, minRows = 21))
    }

    @Test
    fun aBandThatDoesNotReachAcrossTheIslandIsDrawn() {
        // A black picture in one corner of the card: the row isn't black all the way across.
        val px = shot(120, 200, blackFrom = 60).also { a -> for (y in 60 until 200) for (x in 90 until 120) a[y * 120 + x] = card }
        assertEquals(0, IslandComposite.blackRowsAtBottom(px, 120, 200, 0, 0, 120, 200))
    }

    @Test
    fun onlyTheIslandsOwnRectCounts() {
        // A screenshot 300 px wide, the island at x 100..219, y 20..219, black from y 120; the rest of the screen drawn.
        val w = 300; val h = 260
        val px = IntArray(w * h) { page }
        for (y in 20 until 220) for (x in 100 until 220) px[y * w + x] = if (y >= 120) IslandComposite.BLACK else card
        assertEquals(100, IslandComposite.blackRowsAtBottom(px, w, h, 100, 20, 120, 200))
        // A rect past the screen's edges is clamped to it, never read out of bounds: here it takes in the drawn page below.
        assertEquals(0, IslandComposite.blackRowsAtBottom(px, w, h, 100, 20, 120, 400))
        assertEquals(0, IslandComposite.blackRowsAtBottom(px, w, h, -50, -50, 0, 0))
    }
}
