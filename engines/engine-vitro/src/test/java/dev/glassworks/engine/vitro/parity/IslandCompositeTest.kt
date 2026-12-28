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

    /**
     * #1945: an island whose page's view reaches past it (its overflow, `reach`: Vitro island 71 px, its page's view 73)
     * drew its card, and its view's last columns were still pure black, a surface not composited there yet: CI captured
     * a black line beside the card (w150/x-grid-island-cardmod-light, run 48808851125). A screenshot 40 x 30 px, an
     * island at x 0..19 whose page's view reaches 2 px past it (x 20 and 21); HA's light page around it.
     */
    private val light = 0xFFFAFAFA.toInt()

    private fun reachShot(black: (x: Int, y: Int) -> Boolean) = IntArray(40 * 30) { i -> if (black(i % 40, i / 40)) IslandComposite.BLACK else light }

    private fun seam(px: IntArray, island: IntArray = intArrayOf(0, 0, 20, 30), reach: Int = 2, inset: Int = 4) =
        IslandComposite.reachSeam(40, 30, island, reach, inset) { x, y, w, h -> IntArray(w * h) { i -> px[(y + i / w) * 40 + x + i % w] } }

    @Test
    fun aBlackColumnWhereTheIslandsPageReachesPastItIsASurfaceNotComposited() {
        assertTrue("in the reach", seam(reachShot { x, _ -> x == 21 }))
        assertTrue("its first column", seam(reachShot { x, _ -> x == 20 }))
    }

    /**
     * Looked at inside the island's top and bottom [inset] rows, as every island check is: a reach column black all the
     * way down but for those rows (the page's own edge drawn there) is a seam all the same.
     */
    @Test
    fun theReachIsLookedAtInsideTheInsetRows() {
        assertTrue(seam(reachShot { x, y -> x == 21 && y in 4 until 26 }))
        // And one light pixel inside them is enough to make it drawn.
        assertFalse(seam(reachShot { x, y -> x == 21 && y in 4 until 26 && y != 15 }))
    }

    /** VitroDump's slot: each shown island's rect with its own view's reach, in the order of its ids (#1945). */
    @Test
    fun aSlotsIslandsPairEachRectWithItsOwnReach() {
        val slot = org.json.JSONObject(
            """{"x": 0, "y": 0, "w": 200, "h": 80, "islandIds": ["s1", "s2", "s3"],
               "islandRects": [[0, 0, 71, 80], [79, 0, 71, 80], [158, 0, 40, 80]],
               "islandViews": [{"w": 71, "page": 73, "reach": 1}, {"w": 71, "page": 71, "reach": 0}]}""",
        )
        val islands = IslandComposite.islands(slot)
        assertEquals(listOf(0, 79, 158), islands.map { it.rect[0] })
        assertEquals("each its own reach; none in the dump is none", listOf(1, 0, 0), islands.map { it.reach })
        assertEquals(listOf(71, 71, 40), islands.map { it.rect[2] })
        assertEquals(emptyList<IslandComposite.Island>(), IslandComposite.islands(org.json.JSONObject("{}")))
    }

    /**
     * A card's own black border on the island's last column is the card, drawn: only the reach, where the card never
     * draws, can hold a seam (Codacy on #1969). Else such a card held the wait to its deadline.
     */
    @Test
    fun aCardsBlackBorderOnTheIslandsOwnEdgeIsNoSeam() {
        assertFalse(seam(reachShot { x, _ -> x == 19 }))
        assertFalse("its last two columns", seam(reachShot { x, _ -> x == 18 || x == 19 }))
    }

    /**
     * An island all but off the screen leaves a few rows of it on the capture: too few to tell a seam from a black
     * pixel, so not looked at (Codacy on #1969). The least is [inset] rows, the 8 dp the run looks inside an island.
     */
    @Test
    fun aFewRowsOfAnIslandAreTooFewToCallASeam() {
        // The island from y 20 down past the screen's 30 rows: inside its 8-row inset, rows 28 and 29 on it.
        assertFalse(seam(reachShot { x, _ -> x == 21 }, island = intArrayOf(0, 20, 20, 30), inset = 8))
        // One row on it.
        assertFalse(seam(reachShot { x, y -> x == 21 && y == 29 }, island = intArrayOf(0, 25, 20, 30), inset = 4))
        // Enough rows on it: looked at.
        assertTrue(seam(reachShot { x, _ -> x == 21 }, island = intArrayOf(0, -10, 20, 30), inset = 8))
    }

    @Test
    fun aDrawnReachOrAShortBlackMarkIsNot() {
        assertFalse("drawn", seam(reachShot { _, _ -> false }))
        // Black only part of the way down (a card's own dark mark), inside the inset rows: drawn.
        assertFalse("part of the height", seam(reachShot { x, y -> x == 21 && y in 4..12 }))
        // Black beyond the page's view (the next card's own edge): not this island's.
        assertFalse("past the page's view", seam(reachShot { x, _ -> x == 25 }))
        // A near-black column, as a dark theme draws: only opaque #000000 counts.
        val px = IntArray(40 * 30) { i -> if (i % 40 == 21) 0xFF010101.toInt() else light }
        assertFalse("near black", seam(px))
    }

    @Test
    fun anIslandWhosePageDoesNotReachPastItHasNoSeam() {
        assertFalse(seam(reachShot { x, _ -> x == 21 }, reach = 0))
        // The dump's reach bounds it: a black column past it is the next card's, not this island's.
        assertFalse("past its reach of 1", seam(reachShot { x, _ -> x == 21 }, reach = 1))
        assertFalse("wholly off the screen", seam(reachShot { x, _ -> x == 21 }, island = intArrayOf(60, 0, 20, 30)))
    }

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

    /**
     * #1599, run 47717062438's first attempt, shard 3, screen `b171`: `x-census-horizontal-stack-button-card-template-name-state`
     * at w498 is one slot, 1008 x 240 px, holding two island button-cards side by side. Both were captured pure black,
     * with the stack's gap between them in the page's #111111. The slot as a whole is neither one flat fill nor black
     * all the way across, so it counted as drawn and was graded a regression at every width. Each island's own rect is
     * pure black to its bottom: the card wasn't drawn, and couldn't be compared.
     */
    private val pageGrey = 0xFF111111.toInt()
    private val stackW = 1100
    private val stackH = 300
    private val slot = intArrayOf(40, 20, 1008, 240)
    private val left = intArrayOf(40, 20, 486, 240)
    private val right = intArrayOf(562, 20, 486, 240)

    /** The screen: the page's grey, with [fills] painted over each rect in order. */
    private fun stackShot(vararg fills: Pair<IntArray, Int>): IntArray {
        val px = IntArray(stackW * stackH) { pageGrey }
        for ((r, c) in fills) for (y in r[1] until r[1] + r[3]) for (x in r[0] until r[0] + r[2]) px[y * stackW + x] = c
        return px
    }

    private fun crop(px: IntArray): (Int, Int, Int, Int) -> IntArray = { x, y, w, h ->
        IntArray(w * h) { i -> px[(y + i / w) * stackW + x + i % w] }
    }

    private fun partial(px: IntArray, islands: List<IntArray> = listOf(left, right)) =
        IslandComposite.slotPartlyComposited(stackW, stackH, slot, islands, inset = 12, pixels = crop(px))

    @Test
    fun aStackOfTwoBlackIslandsIsUndrawnThoughItsGapIsNot() {
        val px = stackShot(left to IslandComposite.BLACK, right to IslandComposite.BLACK)
        // The slot alone isn't black all the way across: the gap between the islands is the page's grey.
        assertFalse(IslandComposite.partlyComposited(crop(px)(52, 32, 984, 216), 984, 216, 0, 0, 984, 216, 12))
        assertTrue(partial(px))
    }

    @Test
    fun oneBlackIslandOfTwoIsUndrawnToo() {
        assertTrue(partial(stackShot(left to card, right to IslandComposite.BLACK)))
        assertTrue(partial(stackShot(left to IslandComposite.BLACK, right to card)))
    }

    @Test
    fun anIslandIsLookedAtInsideItsEdges() {
        // Uncomposited inside, with a 2 px outline at its edges (the card's border, its rounded corners' antialiasing):
        // the run looks 8 dp inside each island, as inside a slot, so the outline doesn't make it drawn.
        val px = stackShot(left to card, right to card)
        for (r in listOf(left, right)) for (y in r[1] + 2 until r[1] + r[3] - 2) for (x in r[0] + 2 until r[0] + r[2] - 2) px[y * stackW + x] = IslandComposite.BLACK
        assertTrue(partial(px))
    }

    @Test
    fun aStackOfDrawnIslandsIsDrawn() {
        assertFalse(partial(stackShot(left to card, right to card)))
        // A dark card a level above black is drawn, as for a slot.
        assertFalse(partial(stackShot(left to 0xFF010101.toInt(), right to pageGrey)))
        // Without its islands' rects (a slot with no island page), only the slot counts, as before.
        assertFalse(partial(stackShot(left to IslandComposite.BLACK, right to IslandComposite.BLACK), islands = emptyList()))
    }

    @Test
    fun aSlotBlackAllAcrossIsUndrawnWithoutItsIslands() {
        assertTrue(partial(stackShot(slot to IslandComposite.BLACK), islands = emptyList()))
    }

    @Test
    fun anIslandPastTheScreenIsClampedNeverReadOutOfBounds() {
        val off = intArrayOf(stackW - 100, stackH - 100, 400, 400)
        assertFalse(partial(stackShot(left to card, right to card), islands = listOf(off)))
        assertFalse(partial(stackShot(), islands = listOf(intArrayOf(-500, -500, 10, 10))))
    }

    @Test
    fun anIslandWhollyOffTheScreenIsNotLookedAt() {
        // A swipe-card's next page: its island is shown, but past the screen's right edge. Nothing of it is on the
        // capture, so the screen's own edge (black here, all down its last columns) never stands in for it.
        val px = stackShot(left to card, right to card, intArrayOf(stackW - 4, 0, 4, stackH) to IslandComposite.BLACK)
        assertFalse(partial(px, islands = listOf(left, right, intArrayOf(stackW + 40, 20, 486, 240))))
        assertFalse(partial(px, islands = listOf(intArrayOf(-600, 20, 486, 240))))
        assertFalse(partial(px, islands = listOf(intArrayOf(40, stackH + 30, 486, 240))))
    }

    /**
     * #4840: a vertical-stack slot holding a drawn native tile above a blank web island (#111111, not pure black).
     * Checking the whole slot saw the tile's pixels and called the slot drawn; checking each island's own rect sees
     * that the island itself is still one flat fill.
     */
    @Test
    fun aDrawnNativeSiblingDoesNotHideABlankIsland() {
        val vSlot = intArrayOf(40, 20, 486, 260)
        val nativeTile = intArrayOf(40, 20, 486, 84)
        val island = intArrayOf(40, 112, 486, 168)
        val px = stackShot(nativeTile to card, island to pageGrey)
        // Text ink inside the native tile makes the whole slot non-flat.
        for (y in 44..60) for (x in 80..260) px[y * stackW + x] = light
        assertFalse("whole slot looks drawn because of the native sibling",
            IslandComposite.slotFlat(stackW, stackH, vSlot, emptyList(), inset = 12, pixels = crop(px)))
        assertTrue("island's own rect is still one flat fill",
            IslandComposite.slotFlat(stackW, stackH, vSlot, listOf(island), inset = 12, pixels = crop(px)))
        // Once the island draws pixels of its own, it is no longer flat.
        for (y in 150..180) for (x in 80..260) px[y * stackW + x] = light
        assertFalse(IslandComposite.slotFlat(stackW, stackH, vSlot, listOf(island), inset = 12, pixels = crop(px)))
    }

    @Test
    fun slotFlatChecksEachIslandAndFallsBackToSlotOnlyWhenAbsent() {
        val px = stackShot(left to card, right to pageGrey)
        for (y in 80..120) for (x in 80..220) px[y * stackW + x] = light
        assertTrue("one flat island of two is still flat",
            IslandComposite.slotFlat(stackW, stackH, slot, listOf(left, right), inset = 12, pixels = crop(px)))
        // Both islands drawn: neither is flat.
        for (y in 80..120) for (x in 600..740) px[y * stackW + x] = light
        assertFalse(IslandComposite.slotFlat(stackW, stackH, slot, listOf(left, right), inset = 12, pixels = crop(px)))
        // Without islandRects, falls back to the slot rect.
        assertFalse("drawn slot without islandRects",
            IslandComposite.slotFlat(stackW, stackH, slot, emptyList(), inset = 12, pixels = crop(px)))
        val flatSlotPx = stackShot(slot to pageGrey)
        assertTrue("flat slot without islandRects",
            IslandComposite.slotFlat(stackW, stackH, slot, emptyList(), inset = 12, pixels = crop(flatSlotPx)))
        // Wholly off-screen island (a swipe-card's next page) or sliver thinner than 2 * inset is not looked at.
        assertFalse(IslandComposite.slotFlat(stackW, stackH, slot, listOf(left, right, intArrayOf(stackW + 40, 20, 486, 240)), inset = 12, pixels = crop(px)))
        assertFalse(IslandComposite.slotFlat(stackW, stackH, slot, listOf(left, right, intArrayOf(40, 20, 486, 20)), inset = 12, pixels = crop(px)))
    }
}
