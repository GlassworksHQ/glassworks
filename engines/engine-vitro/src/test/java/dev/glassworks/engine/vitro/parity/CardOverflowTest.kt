/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The card that draws an overflow answers for it ([CardOverflow], #3043). A packed screen at density 1.5: two 150 CSS px
 * cards side by side, 24 CSS px (36 px) apart, each crop 8 CSS px (12 px) round its cell. The owner's orange pill starts
 * inside it and runs out of its right side, toward the victim.
 */
class CardOverflowTest {
    private val w = 600
    private val h = 200
    private val m = 12
    private val owner = intArrayOf(30, 40, 225, 90)
    private val victim = intArrayOf(291, 40, 225, 90)

    private val bg = 0xFF111111.toInt()
    private val card = 0xFF1C1C1C.toInt()
    private val pill = 0xFFFF9800.toInt()
    private val half = 0xFF885511.toInt()

    // Run 52396354697, b320. At the rounded corner a single pixel connects the cap to the upright.
    // The two engines draw it 32 and 35 levels off the same background.
    private fun outline(corner: Int, shift: Int = 0): CardOverflow.Screen {
        val right = owner[0] + owner[2] + 26 + shift
        val px = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val contrast = when {
                y == 60 && x in owner[0] + 20..right - 3 -> 43
                y == 61 && x == right - 2 -> corner
                y == 62 && x == right - 1 -> 33
                y in 63..98 && x == right -> 46
                else -> 0
            }
            bg + contrast * 0x010101
        }
        return CardOverflow.Screen(px, w, h, owner, listOf(victim))
    }

    @Test fun aFaintCornerDoesNotCutOffTheRestOfTheOutline() {
        for ((a, b) in listOf(32 to 35, 35 to 32)) {
            val (web, vitro) = CardOverflow.measurePair(outline(a), outline(b))
            assertEquals(27.0, web.extents[2], 0.001)
            assertEquals(27.0, vitro.extents[2], 0.001)
            assertEquals(0.0, CardOverflow.worst(web, vitro, m).first, 0.001)
        }
    }

    @Test fun aRealShiftOfTheOutlineStillFailsInEitherDirection() {
        for (shift in listOf(-3, -2, 2, 3)) {
            val (web, vitro) = CardOverflow.measurePair(outline(32), outline(35, shift))
            val (delta, side) = CardOverflow.worst(web, vitro, m)
            assertEquals("right", side)
            assertTrue("shift $shift measured $delta", delta > ParityGates.MAX_OVERFLOW_PX)
            assertEquals(kotlin.math.abs(shift).toDouble(), delta, 0.001)
        }
    }

    /**
     * Two cards with the same orange glow, 24 CSS px apart, one over the other: #5710's run, b048, w498 under w672 of
     * `bubble-card-theme-border`. How far each px out from a card's [top], [bottom] and sides ([side]) is off the page, as each
     * engine drew it. Where two glows meet, they add up. [longer]: the glow starts that many px further out.
     */
    private class Glow(val top: List<Int>, val bottom: List<Int>, val side: List<Int>) {
        fun screen(longer: Int = 0): CardOverflow.Screen {
            val w = 440
            val h = 360
            val cells = listOf(intArrayOf(60, 60, 320, 100), intArrayOf(60, 196, 320, 100))
            fun List<Int>.at(k: Int) = getOrElse(maxOf(0, k - longer)) { 0 }
            val px = IntArray(w * h) { i ->
                val x = i % w
                val y = i / w
                if (cells.any { c -> x in c[0] until c[0] + c[2] && y in c[1] until c[1] + c[3] }) return@IntArray 0xFF1C1C1C.toInt()
                val off = cells.sumOf { c ->
                    val dx = maxOf(c[0] - 1 - x, x - c[0] - c[2])
                    val above = c[1] - 1 - y
                    val below = y - c[1] - c[3]
                    val along = if (above >= 0) top.at(above) else if (below >= 0) bottom.at(below) else null
                    // Round a corner both fade: to 23 levels at the bottom ones, 4 at the top right and none at the top left.
                    if (along == null) side.at(dx) else if (dx < 0) along else if (above >= 0 && x < c[0]) 0 else along * side.at(dx) / 500
                }.coerceAtMost(238)
                (0xFF shl 24) or ((17 + off) shl 16) or ((17 + off * 70 / 238) shl 8) or (17 + off * 17 / 238)
            }
            return CardOverflow.Screen(px, w, h, cells[1], listOf(cells[0]))
        }
    }

    private val haGlow = Glow(
        top = listOf(57, 49, 42, 36, 31, 25, 21, 17, 14, 11, 9, 7, 6, 4, 3, 3, 2, 1, 1),
        bottom = listOf(213, 208, 202, 196, 190, 183, 173, 164, 155, 145, 135, 124, 114, 103, 95, 84, 75, 66, 58, 50, 42, 36, 31, 26, 21, 17, 14, 12, 9, 7, 5, 4, 3, 2, 1),
        side = listOf(96, 87, 79, 70, 62, 55, 48, 42, 35, 30, 26, 23, 18, 15, 12, 9, 7, 5, 4, 3, 2, 1),
    )
    private val vitroGlow = Glow(
        top = listOf(55, 47, 39, 33, 27, 22, 18, 14, 10, 8, 6, 4, 3, 2, 1, 1),
        bottom = listOf(216, 211, 205, 199, 191, 183, 175, 165, 155, 145, 134, 124, 114, 104, 93, 83, 73, 63, 55, 47, 39, 33, 27, 22, 18, 14, 10, 8, 6, 4, 2, 1),
        side = listOf(95, 86, 77, 68, 60, 52, 45, 38, 33, 27, 22, 18, 14, 11, 9, 6, 4, 3, 2, 1),
    )

    @Test fun thePageBesideAFaintGlowIsNotInk() {
        for ((a, b) in listOf(haGlow to vitroGlow, vitroGlow to haGlow, haGlow to haGlow)) {
            val (web, vitro) = CardOverflow.measurePair(a.screen(), b.screen())
            for (reach in listOf(web, vitro)) for (side in 0..3) {
                assertTrue("${CardOverflow.SIDES[side]} ${reach.extents[side]}", reach.extents[side] < 24)
            }
            assertTrue("${CardOverflow.worst(web, vitro, m)}", CardOverflow.worst(web, vitro, m).first <= ParityGates.MAX_OVERFLOW_PX)
        }
    }

    /**
     * 3 px further fails, though not by 3 px: the background is read [CardOverflow]'s 4 px off the corners, where a longer glow is
     * too, so the reader sees less of it.
     */
    @Test fun aGlowThatRunsFurtherStillFails() {
        for ((a, b) in listOf(haGlow.screen() to vitroGlow.screen(longer = 3), haGlow.screen(longer = 3) to vitroGlow.screen())) {
            val (web, vitro) = CardOverflow.measurePair(a, b)
            val (delta, side) = CardOverflow.worst(web, vitro, m)
            assertTrue("$side $delta", delta > ParityGates.MAX_OVERFLOW_PX)
        }
    }

    @Test fun aGapAtTheCornerDoesNotPickUpASeparateStroke() {
        val right = owner[0] + owner[2] + 26
        val twoFaint = outline(32).apply { px[62 * w + right - 1] = bg + 0x202020 }
        val otherColor = outline(32).apply { px[62 * w + right - 1] = pill }
        for (broken in listOf(outline(0), twoFaint, otherColor)) {
            val (web, vitro) = CardOverflow.measurePair(broken, outline(35))
            assertFalse(web.owns(right, 80))
            assertTrue(CardOverflow.worst(web, vitro, m).first > ParityGates.MAX_OVERFLOW_PX)
        }
    }

    /** The screen, with the owner's pill ending [reach] px past its cell, and a half-covered pixel after it with [rim]. */
    private fun screen(reach: Int, rim: Boolean = false) = IntArray(w * h) { i ->
        val x = i % w; val y = i / w
        val end = owner[0] + owner[2] + reach
        when {
            y in 60 until 96 && x in 200 until end -> pill
            rim && y in 60 until 96 && x == end -> half
            listOf(owner, victim).any { c -> x in c[0] until c[0] + c[2] && y in c[1] until c[1] + c[3] } -> card
            else -> bg
        }
    }

    /** [CardOverflowTest]'s screen with the in-house review's case on #3078 ([theOwnersBarTouchingTheNeighboursDeeperPillIsStillTheOwners]). */
    private fun touching(barEnd: Int, barStart: Int = 250, barRows: IntRange = 71..100) = touching(w, h, owner, victim, barEnd, barStart, barRows)

    /** [cell] measured on both screens, beside [other], as the report measures a card ([CardOverflow.measurePair]). */
    private fun pair(web: IntArray, vitro: IntArray, cell: IntArray, other: IntArray) =
        CardOverflow.measurePair(CardOverflow.Screen(web, w, h, cell, listOf(other)), CardOverflow.Screen(vitro, w, h, cell, listOf(other)))

    /**
     * What [NeighbourSpill.entering] leaves out of [cell]'s crop on the two screens, beside [other]: the px [cell]'s own
     * reach holds are its own, the px [other]'s holds are another card's.
     */
    private fun masksIn(web: IntArray, vitro: IntArray, cell: IntArray, other: IntArray): List<List<Int>> {
        val own = pair(web, vitro, cell, other).toList().map { r -> { x: Int, y: Int -> r.owns(cell[0] - m + x, cell[1] - m + y) } }
        val foreign = pair(web, vitro, other, cell).toList().map { NeighbourSpill.foreign(listOf(it), cell[0] - m, cell[1] - m) }
        return NeighbourSpill.entering(cell[2] + 2 * m, cell[3] + 2 * m, packed = true, own = own, foreign = foreign).map { it.toList() }
    }

    /** Whether any of [masks] (crop px) covers screen px ([x], [y]) of [cell]'s crop. */
    private fun covers(masks: List<List<Int>>, cell: IntArray, x: Int, y: Int): Boolean {
        val cx = x - (cell[0] - m); val cy = y - (cell[1] - m)
        return masks.any { r -> cx in r[0] until r[0] + r[2] && cy in r[1] until r[1] + r[3] }
    }

    private fun extents(px: IntArray, cell: IntArray) = CardOverflow.extents(px, w, h, cell, listOf(owner, victim).filter { it !== cell })

    /**
     * #3205 (w324 s-layout-layout-margin-0px-4px-0px-4px): the owner's tile overflows under the victim, and its top and
     * bottom borders (#343434) run on, through the gap, into the victim's own tile border of the same color, in one run.
     * The tile starts [tileLeft] in the owner's cell, where its left border runs down the owner's cell. The engines place
     * that corner 2 px apart.
     */
    private fun tileUnder(tileLeft: Int) = IntArray(w * h) { i ->
        val x = i % w; val y = i / w
        val border = 0xFF343434.toInt()
        val ramp = intArrayOf(0xFF161616.toInt(), 0xFF212121.toInt(), 0xFF282828.toInt(), 0xFF2E2E2E.toInt(), 0xFF323232.toInt())
        when {
            // The tile's top border, antialiased where its corner starts, run on into the victim's own border.
            y == 50 && x in tileLeft until tileLeft + ramp.size -> ramp[x - tileLeft]
            y == 50 && x in tileLeft + ramp.size..480 -> border
            // Its fill below, down the owner's cell, under the ink threshold as a dark tile's is.
            y in 51..110 && x in tileLeft..480 -> card
            cells(owner, victim)(x, y) -> card
            else -> bg
        }
    }

    /**
     * The victim's left overflow doesn't follow the owner's tile edge into the owner's cell: the run's far end there is
     * the owner's shape, whose left border goes on down its cell past the rows that cross the gap. Each screen measures
     * the victim to the gap, so a 2 px difference in where the owner's corner sits isn't the victim's overflow (#3205).
     * Claimed as the victim's by the row's lead (189 px in its cell, 60 in the owner's), it measured 2 px apart.
     */
    @Test
    fun aNeighboursTileEdgeRunningIntoTheCardsBorderIsntTheCardsOverflow() {
        val (web, vitro) = pair(tileUnder(190), tileUnder(192), victim, owner)
        assertEquals("the same overflow on both screens", 0.0, CardOverflow.worst(web.extents, vitro.extents, m).first, 1e-9)
        assertTrue("measured to the gap, not into the owner's cell (${web.extents[0]})", web.extents[0] <= victim[0] - (owner[0] + owner[2]) + 1)
    }

    /**
     * The same, with a square-cornered tile (Codacy on #3212): its top border meets its straight left border at the run's
     * far end, which goes on down the owner's cell no deeper than it. Both screens measure the victim to the gap.
     */
    @Test
    fun aNeighboursSquareTileEdgeIsntTheCardsOverflowEither() {
        fun square(tileLeft: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val border = 0xFF343434.toInt()
            when {
                y == 50 && x in tileLeft..480 -> border
                y in 51..110 && x == tileLeft -> border
                y in 51..110 && x in tileLeft + 1..480 -> card
                // Round the tile, the owner's cell shows the page, as a layout-card's gap between its tiles does.
                cells(victim)(x, y) -> card
                else -> bg
            }
        }
        val (web, vitro) = pair(square(190), square(192), victim, owner)
        assertEquals("the same overflow on both screens", 0.0, CardOverflow.worst(web.extents, vitro.extents, m).first, 1e-9)
        assertTrue("measured to the gap (${web.extents[0]})", web.extents[0] <= victim[0] - (owner[0] + owner[2]) + 1)
    }

    /**
     * The victim's pill runs left into the owner's cell and on into a tile of the owner's of the pill's own color, which
     * reaches deeper above and below the pill (Codacy on #3212). On the other screen it stops 6 px short of the tile.
     * Nothing at the pill's far end tells it from the tile, so its run there is the victim's, and the 6 px still fail.
     */
    @Test
    fun aPillRunningOnIntoATileOfItsColorStillFailsByItsLength() {
        fun screen(end: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && x in end..480 -> pill
                // The owner's tile, the pill's color: x 200 to 230 on the pill's rows, from 196 above and below them.
                y in 50..90 && x in (if (y in 58..72) 200 else 196)..230 -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        val (web, vitro) = pair(screen(231), screen(237), victim, owner)
        assertTrue(CardOverflow.worst(web.extents, vitro.extents, m).first > ParityGates.MAX_OVERFLOW_PX)
    }

    /**
     * The victim's pill runs on into a tile of the owner's of its own color on both screens, and the tile reaches deeper
     * above and below it; its edge is 2 px apart on the two screens. With no step at the run's far end, the pill can't be
     * told from the tile: the run stays the victim's, and the 2 px fail, as Codacy asked on #3212.
     */
    @Test
    fun aPillMergingIntoATileOfItsColorIsntDiscounted() {
        fun screen(tile: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && x in 231..480 -> pill
                y in 50..90 && x in (if (y in 58..72) tile + 4 else tile)..230 -> pill
                // Round the tile, the owner's cell shows the page.
                cells(victim)(x, y) -> card
                else -> bg
            }
        }
        val (web, vitro) = pair(screen(196), screen(198), victim, owner)
        assertTrue(CardOverflow.worst(web.extents, vitro.extents, m).first > ParityGates.MAX_OVERFLOW_PX)
    }

    /**
     * The victim's 2 px grey pill (#343434) runs into the owner's cell, 6 px further on one screen, over a dark box of the
     * owner's (#1c1c1c, 24 off it) that ends a px short of the pill's end on each screen and runs on down the owner's
     * cell; the owner's orange bar touches the box below, deeper than the pill. The box is no deeper than the pill's end,
     * and the bar isn't the box's color: the pill stays the victim's, and the 6 px fail (Codacy on #3212).
     */
    @Test
    fun aGreyPillPastANeighboursShallowerBoxStillFailsByItsLength() {
        val grey = 0xFF343434.toInt()
        fun screen(end: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..61 && x in end..480 -> grey
                y in 40..100 && x in end + 1..250 -> card
                y in 80..100 && x in 150..end -> pill
                cells(victim)(x, y) -> card
                else -> bg
            }
        }
        val (web, vitro) = pair(screen(195), screen(189), victim, owner)
        assertTrue(CardOverflow.worst(web.extents, vitro.extents, m).first > ParityGates.MAX_OVERFLOW_PX)
    }

    /**
     * The victim's 2 px grey pill with its antialiased rim (#222222) a row above and below it, a px deeper at its end, runs
     * into the owner's cell, 6 px further on one screen. The rim is within [BAND] of the rows the pill crosses on: it's
     * the pill's own edge, not a surface of the owner's running on, and the 6 px fail.
     */
    @Test
    fun aGreyPillsRimIsntANeighboursSurface() {
        val grey = 0xFF343434.toInt()
        val rim = 0xFF222222.toInt()
        fun screen(end: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..61 && x in end..480 -> grey
                (y == 59 || y == 62) && x in end - 1..480 -> rim
                cells(victim)(x, y) -> card
                else -> bg
            }
        }
        val (web, vitro) = pair(screen(230), screen(224), victim, owner)
        assertTrue(CardOverflow.worst(web.extents, vitro.extents, m).first > ParityGates.MAX_OVERFLOW_PX)
    }

    /**
     * The victim's 2 px grey pill runs into the owner's cell over a dark tile of the owner's that reaches deeper than the
     * pill, on the pill's rows too, and it ends 6 px further on one screen (Codacy on #3212). Past its end on its own rows
     * is the tile: the pill ended on top of it, where it ends is its own, and the 6 px fail.
     */
    @Test
    fun aGreyPillEndingOverADeeperNeighbourTileStillFailsByItsLength() {
        val grey = 0xFF343434.toInt()
        fun screen(end: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..61 && x in end..480 -> grey
                y in 40..100 && x in 150..250 -> card
                cells(victim)(x, y) -> card
                else -> bg
            }
        }
        val (web, vitro) = pair(screen(195), screen(189), victim, owner)
        assertTrue(CardOverflow.worst(web.extents, vitro.extents, m).first > ParityGates.MAX_OVERFLOW_PX)
    }

    /**
     * The victim's own pill runs left out of it, through the gap and into the owner's cell, 6 px further on one screen. Its
     * far end is the pill's own: the rows it crosses the gap on are all it has, so it stays the victim's overflow, and the
     * 6 px fail (#3205 keeps #3078's check).
     */
    @Test
    fun aPillOfTheCardsRunningIntoTheNeighboursCellStillFailsByItsLength() {
        fun screen(end: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && x in end..360 -> pill
                // Its antialiased tip: a px deeper, a row below the rows it crosses the gap on. Within those rows' [BAND]
                // of them, it's still the pill's end, not a surface of the owner's running on.
                y == 71 && x == end - 1 -> 0xFFE08800.toInt()
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        val (web, vitro) = pair(screen(230), screen(224), victim, owner)
        val (d, side) = CardOverflow.worst(web.extents, vitro.extents, m)
        assertEquals("left", side)
        assertEquals(6.0, d, 0.5)
        assertTrue(d > ParityGates.MAX_OVERFLOW_PX)
    }

    @Test
    fun vitrosOwnOverflowGrowingPastTheMarginFailsTheOwner() {
        // HA's pill ends 20 px past the card, Vitro's 30: 8 and 18 px past the margin, which no crop judges.
        val web = extents(screen(20), owner)
        val vitro = extents(screen(30), owner)
        assertEquals(20.0, web[2], 1e-9)
        assertEquals(30.0, vitro[2], 1e-9)
        val (d, side) = CardOverflow.worst(web, vitro, m)
        assertEquals(10.0, d, 1e-9)
        assertEquals("right", side)
        assertTrue(DeviceParityReportTest.Gates(0.0, 0.0, 0.0, 1.0, null, null, null, null, emptyList(), 0.0, overflow = d, overflowSide = side)
            .checks().contains("overflow"))
    }

    /**
     * A card wider than its cell (the energy distribution's 210 px in a 150 px column): measured from the cell on both
     * sides, it passes when HA's runs out as far, and fails when only Vitro's does. From the card's own edge on Vitro's side,
     * as the dump had it, the first failed too ([dev.glassworks.engine.vitro.device.VitroDump.slotWidth]).
     */
    @Test
    fun aCardWiderThanItsCellIsMeasuredFromTheCellOnBothSides() {
        fun outlined(right: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val inside = x in owner[0]..right && y in owner[1] until owner[1] + owner[3]
            val edge = inside && (x == owner[0] || x == right || y == owner[1] || y == owner[1] + owner[3] - 1)
            if (edge) 0xFF343434.toInt() else if (inside) card else bg
        }
        val cellEnd = owner[0] + owner[2] - 1
        val wide = outlined(cellEnd + 30)
        fun at(px: IntArray, cell: IntArray) = CardOverflow.extents(px, w, h, cell, emptyList())
        val own = intArrayOf(owner[0], owner[1], owner[2] + 30, owner[3])
        fun fails(web: DoubleArray, vitro: DoubleArray) = CardOverflow.worst(web, vitro, m).first > ParityGates.MAX_OVERFLOW_PX
        assertFalse("both run out as far", fails(at(wide, owner), at(wide, owner)))
        assertTrue("only Vitro's does", fails(at(outlined(cellEnd), owner), at(wide, owner)))
        assertTrue("only HA's does", fails(at(wide, owner), at(outlined(cellEnd), owner)))
        assertTrue("from the card's own edge, the same card fails", fails(at(wide, owner), at(wide, own)))
    }

    @Test
    fun aNeighboursOverflowComingIntoTheCropLeavesTheVictimPassing() {
        // Vitro's pill crosses the whole gap and runs 3 px into the victim's cell; HA's stops in the gap. The victim
        // draws nothing past its own cell on either side: its gate passes. The pill is the owner's, which runs deeper
        // into it, and the owner answers for it.
        val web = screen(20)
        val vitro = screen(39)
        assertEquals(0.0, CardOverflow.worst(extents(web, victim), extents(vitro, victim), m).first, 1e-9)
        assertEquals(39.0, extents(vitro, owner)[2], 1e-9)
        assertTrue(CardOverflow.worst(extents(web, owner), extents(vitro, owner), m).first > ParityGates.MAX_OVERFLOW_PX)
    }

    @Test
    fun anOverflowInsideTheMarginIsTheCropsToJudge() {
        // 4 px against 10: both inside the margin, where the crop's gates see them.
        assertEquals(0.0, CardOverflow.worst(extents(screen(4), owner), extents(screen(10), owner), m).first, 1e-9)
    }

    @Test
    fun anAntialiasedEndCountsByItsShare() {
        // A half-covered last pixel adds about half a px: under the gate, as sub-px rounding is.
        val web = extents(screen(20), owner)
        val vitro = extents(screen(20, rim = true), owner)
        assertEquals(20.5, vitro[2], 0.1)
        assertFalse(CardOverflow.worst(web, vitro, m).first > ParityGates.MAX_OVERFLOW_PX)
        val gates = DeviceParityReportTest.Gates(0.0, 0.0, 0.0, 1.0, null, null, null, null, emptyList(), 0.0, overflow = 0.5, overflowSide = "right")
        assertFalse(gates.checks().contains("overflow"))
        // One device px is two engines rounding the same half-pixel edge (#3082): it passes, also when the shares it adds
        // up to land a hair over in floating point. Two fail.
        val sums = CardOverflow.worst(doubleArrayOf(0.0, 0.0, 15.21, 0.0), doubleArrayOf(0.0, 0.0, 16.210000000000004, 0.0), m)
        assertEquals(1.0, sums.first, 0.0)
        assertFalse(gates.copy(overflow = sums.first).checks().contains("overflow"))
        assertFalse(gates.copy(overflow = ParityGates.MAX_OVERFLOW_PX).checks().contains("overflow"))
        assertTrue(gates.copy(overflow = 2.0).checks().contains("overflow"))
    }

    /**
     * A ring past the owner's right side, drawn to the same point in both engines (#3078: a w150 clock-weather card's
     * daily strip). A curve's stroke breaks on whichever raster rows its antialiasing leaves thin, and they differ between
     * the engines: in Vitro no single row runs from the card to the ring's end, so the longest row read 6 px against 26.
     * The ring's ink is still one connected shape out to the same pixel, and that's where both reach.
     */
    @Test
    fun aRingWhoseStrokeBreaksOnOtherRowsReachesAsFarInBoth() {
        /** A 2 px outline from the owner's edge to 25 px past it, rows 60 to 80; [broken]: its top and bottom strokes break. */
        fun ring(broken: Boolean) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val k = x - (owner[0] + owner[2])
            val stroke = k in 0..25 && y in 60..80 && (y <= 61 || y >= 79 || k <= 1 || k >= 24)
            // Staggered one-pixel breaks: each stroke row breaks at another column, so the shape stays 8-connected.
            val gap = broken && ((y == 60 || y == 79) && k == 5 || (y == 61 || y == 80) && k == 6)
            when {
                stroke && !gap -> pill
                listOf(owner, victim).any { c -> x in c[0] until c[0] + c[2] && y in c[1] until c[1] + c[3] } -> card
                else -> bg
            }
        }
        val web = extents(ring(false), owner)
        val vitro = extents(ring(true), owner)
        assertEquals(26.0, web[2], 1e-9)
        assertEquals(26.0, vitro[2], 1e-9)
        assertEquals(0.0, CardOverflow.worst(web, vitro, m).first, 1e-9)
    }

    /**
     * #3042's "Arming" pill with its white text in it, running 10 px further past the owner in Vitro: the pill is one shape
     * with its text, and the owner still fails.
     */
    @Test
    fun aPillWithTextThatRunsFurtherStillFailsTheOwner() {
        fun withText(reach: Int) = screen(reach).also { px ->
            for (y in 70 until 86) for (x in 210 until 270 step 3) px[y * w + x] = 0xFFFFFFFF.toInt()
        }
        val web = extents(withText(20), owner)
        val vitro = extents(withText(30), owner)
        assertEquals(20.0, web[2], 1e-9)
        assertEquals(30.0, vitro[2], 1e-9)
        val (d, side) = CardOverflow.worst(web, vitro, m)
        assertEquals(10.0, d, 1e-9)
        assertEquals("right", side)
    }

    private fun cells(vararg c: IntArray): (Int, Int) -> Boolean = { x, y -> c.any { r -> x in r[0] until r[0] + r[2] && y in r[1] until r[1] + r[3] } }

    /**
     * The neighbour's 2 px outline, from 15 px inside the owner across the 36 px gap to 5 px into the victim, rows 60 to
     * 80 (CodeRabbit on #3078). Unbroken, its top and bottom strokes cross the gap in one run: they are the owner's, and
     * the victim draws nothing past its cell. Broken at staggered columns in Vitro, no row runs across in one piece, and
     * a broken row could be a badge touching a pill: both cards own it (#3118). Measured together, the two screens agree
     * on that for both, so neither card fails over a break of a px.
     */
    @Test
    fun aBrokenOutlineFromTheOwnerIsStillTheOwners() {
        fun outline(broken: Boolean) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val stroke = x in 240..295 && y in 60..80 && (y <= 61 || y >= 79 || x <= 241 || x >= 294)
            val gap = broken && ((y == 60 || y == 79) && x == 260 || (y == 61 || y == 80) && x == 261)
            when {
                stroke && !gap -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        assertEquals(0.0, extents(outline(false), victim)[0], 1e-9)
        assertEquals(41.0, extents(outline(false), owner)[2], 1e-9)
        val (webVictim, vitroVictim) = pair(outline(false), outline(true), victim, owner)
        assertEquals(webVictim.extents[0], vitroVictim.extents[0], 1e-9)
        val (webOwner, vitroOwner) = pair(outline(false), outline(true), owner, victim)
        assertEquals(webOwner.extents[2], vitroOwner.extents[2], 1e-9)
        // Broken at the gap's far end instead: the top stroke's first row stops a px short of the owner, within the 2 px
        // that still touch it, and the next row breaks a px further in. Against the unbroken outline, neither card fails.
        val farEnd = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val stroke = x in 240..295 && y in 60..80 && (y <= 61 || y >= 79 || x <= 241 || x >= 294)
            when {
                stroke && !(y == 60 && x == 255 || y == 61 && x == 256) -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        val (webFar, vitroFar) = pair(outline(false), farEnd, victim, owner)
        assertFalse(CardOverflow.worst(webFar.extents, vitroFar.extents, m).first > ParityGates.MAX_OVERFLOW_PX)
        val (webFarOwner, vitroFarOwner) = pair(outline(false), farEnd, owner, victim)
        assertFalse(CardOverflow.worst(webFarOwner.extents, vitroFarOwner.extents, m).first > ParityGates.MAX_OVERFLOW_PX)
    }

    /**
     * The in-house review's case on #3078: the victim's grey pill comes across the gap 5 px into the owner (rows 60 to 70),
     * and right under it the owner's own bar runs out of its right side (rows 71 to 100), 10 px in HA and 20 in Vitro.
     * The two touch, so they are one 8-connected shape, which runs deeper into the victim. The pill is the victim's, but
     * the bar's rows touch only the owner, and the owner answers for them: it fails. Handing the whole shape to the
     * victim read both of the owner's extents as 0.
     */
    @Test
    fun theOwnersBarTouchingTheNeighboursDeeperPillIsStillTheOwners() {
        val web = touching(barEnd = 265)
        val vitro = touching(barEnd = 275)
        assertEquals(10.0, extents(web, owner)[2], 1e-9)
        assertEquals(20.0, extents(vitro, owner)[2], 1e-9)
        assertTrue(CardOverflow.worst(extents(web, owner), extents(vitro, owner), m).first > ParityGates.MAX_OVERFLOW_PX)
        // The pill is the victim's, the same in both, and the owner's bar isn't the victim's.
        assertEquals(36.0 + 5, extents(web, victim)[0], 1e-9)
        assertEquals(36.0 + 5, extents(vitro, victim)[0], 1e-9)
        val reach = CardOverflow.measure(vitro, w, h, victim, listOf(owner))
        assertFalse(reach.owns(260, 80))
        assertTrue(reach.owns(260, 65))
    }

    /**
     * The victim is a blue button card (#03a9f4). The owner's pill runs from inside the owner across the gap, 3 px into
     * the victim in HA and 13 in Vitro. The victim's fill isn't ink: read as ink, the pill ran 225 px into the victim,
     * further than into the owner, and went to the victim, where the blue hid how far it ran.
     */
    @Test
    fun aNeighboursOwnFillDoesNotDecideWhoseInkItIs() {
        val blue = 0xFF03A9F4.toInt()
        fun screen(into: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60 until 96 && x in 200 until victim[0] + into -> pill
                cells(victim)(x, y) -> blue
                cells(owner)(x, y) -> card
                else -> bg
            }
        }
        val web = screen(3)
        val vitro = screen(13)
        assertEquals(36.0 + 3, extents(web, owner)[2], 1e-9)
        assertEquals(36.0 + 13, extents(vitro, owner)[2], 1e-9)
        assertTrue(CardOverflow.worst(extents(web, owner), extents(vitro, owner), m).first > ParityGates.MAX_OVERFLOW_PX)
        assertEquals(0.0, extents(web, victim)[0], 1e-9)
        assertEquals(0.0, extents(vitro, victim)[0], 1e-9)
    }

    /**
     * The owner's grey pill crosses the gap and runs on under the victim, a brown alert card with a 1 px border, painted
     * over it (a w150 alarm panel beside an alert card, on #3078's run). The victim's border and fill aren't the pill,
     * also beside the pill's antialiased top row (#565656, within 64 of the fill): the pill reaches the victim. Only
     * where the victim's rounded corner lets it show does it come through, antialiased by each engine in its own way:
     * 9e 9d 36 32 in HA, 9e 7d 43 in Vitro, 2 px and 1 px. That's under the gate.
     */
    @Test
    fun theNextCardsBorderOverAPillIsNotThePill() {
        val brown = 0xFF614E16.toInt()
        fun grey(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        fun screen(corner: List<Int>) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y == 95 && x - victim[0] in corner.indices -> grey(corner[x - victim[0]])
                x == victim[0] && cells(victim)(x, y) -> grey(0x34)
                cells(victim)(x, y) -> brown
                y == 60 && x in 200..400 -> grey(0x56)
                y in 61..95 && x in 200..400 -> grey(0x9E)
                cells(owner)(x, y) -> card
                else -> bg
            }
        }
        val web = extents(screen(listOf(0x9E, 0x9D, 0x36, 0x32)), owner)
        val vitro = extents(screen(listOf(0x9E, 0x7D, 0x43)), owner)
        assertEquals(36.0 + 2, web[2], 1e-9)
        assertEquals(36.0 + 1, vitro[2], 1e-9)
        assertFalse(CardOverflow.worst(web, vitro, m).first > ParityGates.MAX_OVERFLOW_PX)
    }

    /**
     * The in-house review of #3139: the victim's pill runs from x 270 into its cell, rows 60 to 70, stopping in the gap.
     * The owner's badge, x 260 to 269, touches it only at a corner and hangs below it, rows 71 to 80 in HA and 71 to 85
     * in Vitro. The badge's rows touch neither cell: no card holds them provably, so the owner's crop doesn't leave them
     * out, and the badge's growth is judged there. Held by the victim with its pill, it was left out, and nothing failed.
     */
    @Test
    fun aBadgeHangingOffTheNeighboursPillIsntTheNeighboursToMask() {
        fun screen(last: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && x in 270..330 -> 0xFF9E9E9E.toInt()
                y in 71..last && x in 260..269 -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        val masks = masksIn(screen(80), screen(85), owner, victim)
        assertFalse(covers(masks, owner, 265, 75))
        assertFalse(covers(masks, owner, 265, 83))
    }

    /**
     * The owner is a dark card (#1c1c1c, 11 off the page's #111111), and the victim's pill runs 5 px into it. The owner's
     * fill beside the pill isn't the pill's rim: its crop keeps it. Read as the rim, a px of the owner's fill was left out
     * on each of the pill's rows (in-house review of #3139).
     */
    @Test
    fun aDarkCardsFillBesideTheNeighboursPillIsntItsRim() {
        val masks = masksIn(touching(barEnd = 250), touching(barEnd = 250), owner, victim)
        assertTrue(covers(masks, owner, 252, 65))
        assertFalse(covers(masks, owner, 249, 65))
        assertFalse(covers(masks, owner, 252, 72))
    }

    /**
     * The victim's orange pill runs 5 px into the owner, where the owner's own blue block sits flush against it (x 240 to
     * 249). The pill's run into the owner stops at the block, which isn't the pill: it stays in the owner's crop. A block
     * within 32 of the pill's color in every channel can't be told from it; a change of its length would still show as
     * the victim's overflow (in-house review of #3139).
     */
    @Test
    fun theCardsOwnBlockFlushAgainstTheNeighboursPillStaysIn() {
        val blue = 0xFF03A9F4.toInt()
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && x in 250..330 -> pill
                y in 60..70 && x in 240..249 -> blue
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        val masks = masksIn(px, px, owner, victim)
        assertTrue(covers(masks, owner, 252, 65))
        assertFalse(covers(masks, owner, 245, 65))
    }

    /**
     * The engines place the cells a px apart: the owner and the victim at y 40 in HA and 41 in Vitro, the bar on rows 60
     * to 70 on both, 10 px into the owner and 21 px into the victim in HA, 22 in Vitro. The rows the screens disagree on
     * are a px apart in each cell's own rows; read with the rows next to them, they are both cards' throughout, so the
     * owner's crop leaves none of the bar out (in-house review of #3139).
     */
    @Test
    fun cellsAPxApartStillAgreeOnEachRow() {
        fun bar(into: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && x in owner[0] + owner[2] - 10 until victim[0] + into -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        val ownerV = intArrayOf(owner[0], owner[1] + 1, owner[2], owner[3])
        val victimV = intArrayOf(victim[0], victim[1] + 1, victim[2], victim[3])
        val (web, vitro) = bar(21) to bar(22)
        fun pairOf(a: IntArray, b: IntArray, c: IntArray, d: IntArray) =
            CardOverflow.measurePair(CardOverflow.Screen(web, w, h, a, listOf(b)), CardOverflow.Screen(vitro, w, h, c, listOf(d)))
        val own = pairOf(owner, victim, ownerV, victimV).toList()
        val theirs = pairOf(victim, owner, victimV, ownerV).toList()
        val origins = listOf(owner, ownerV)
        val masks = NeighbourSpill.entering(owner[2] + 2 * m, owner[3] + 2 * m, packed = true,
            own = own.mapIndexed { i, r -> { x: Int, y: Int -> r.owns(origins[i][0] - m + x, origins[i][1] - m + y) } },
            foreign = theirs.mapIndexed { i, r -> NeighbourSpill.foreign(listOf(r), origins[i][0] - m, origins[i][1] - m) })
        assertEquals(emptyList<List<Int>>(), masks.map { it.toList() })
    }

    /**
     * An alert card (the owner here: brown, its 1 px border #343434 on its right edge) over the victim's grey pill, which
     * runs out of the victim, across the gap and on under the alert. The owner's crop leaves out the pill's px in the gap
     * only: the alert's border and fill beside it aren't the pill, and stay in.
     */
    @Test
    fun aCardsBorderAndFillOverTheNeighboursPillStayIn() {
        val brown = 0xFF614E16.toInt()
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                x == owner[0] + owner[2] - 1 && cells(owner)(x, y) -> 0xFF343434.toInt()
                cells(owner)(x, y) -> brown
                y in 60..70 && x in 240..330 -> 0xFF9E9E9E.toInt()
                cells(victim)(x, y) -> card
                else -> bg
            }
        }
        val masks = masksIn(px, px, owner, victim)
        assertTrue(covers(masks, owner, 260, 65))
        assertFalse(covers(masks, owner, 254, 65))
        assertFalse(covers(masks, owner, 250, 65))
    }

    /**
     * The owner draws an icon past its right side with background between it and the cell: rows 70 to 85, x 260 to 275
     * in HA and 270 to 285 in Vitro (in-house review of 8fc40d5). No card provably owns it, so neither crop leaves it
     * out: the owner's crop judges it in the margin, and Vitro's reaches into the victim's crop, where it is judged too.
     * Left out as another card's, a 10 px move passed everywhere.
     */
    @Test
    fun aDetachedIconStaysInBothCrops() {
        fun icon(from: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 70..85 && x in from..from + 15 -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        val web = icon(260)
        val vitro = icon(270)
        assertEquals(emptyList<List<Int>>(), masksIn(web, vitro, owner, victim))
        assertEquals(emptyList<List<Int>>(), masksIn(web, vitro, victim, owner))
    }

    /**
     * The review's case with the owner's bar starting at x 30, across its whole cell (in-house review of 8fc40d5). The
     * pill's rows are still the victim's: on them the pill runs 5 px into the owner and 40 into the victim. Decided over
     * the whole shape, the bar's 225 px gave the owner the pill, which then decided the owner.
     */
    @Test
    fun theNeighboursPillOverTheOwnersLongBarIsStillTheNeighbours() {
        val web = touching(barEnd = 265, barStart = 30)
        val vitro = touching(barEnd = 275, barStart = 30)
        assertEquals(10.0, extents(web, owner)[2], 1e-9)
        assertEquals(20.0, extents(vitro, owner)[2], 1e-9)
        assertFalse(CardOverflow.measure(vitro, w, h, owner, listOf(victim)).owns(260, 65))
        assertTrue(CardOverflow.measure(vitro, w, h, victim, listOf(owner)).owns(260, 65))
    }

    /**
     * The owner's 1 px rule on row 71, right under the victim's pill, ending at 265 in HA and 275 in Vitro (in-house
     * review of 8fc40d5). It touches only the owner: it is the owner's, and fails it. Given to the deeper card as the
     * row next to a crossing one, it read 0 and 0 and was masked.
     */
    @Test
    fun aOnePxRuleUnderTheNeighboursPillIsTheOwners() {
        val web = touching(barEnd = 265, barRows = 71..71)
        val vitro = touching(barEnd = 275, barRows = 71..71)
        assertEquals(10.0, extents(web, owner)[2], 1e-9)
        assertEquals(20.0, extents(vitro, owner)[2], 1e-9)
    }

    /**
     * A bar from 3 px inside the owner across the gap, to 3 px into the victim in HA and 4 in Vitro (in-house review of
     * 8fc40d5). Neither card leads clearly, so both own it: each measures it to the gap, and neither crop leaves it out.
     * Given to whichever ran deeper, it flipped to the victim in Vitro, and the owner failed with "overflow Δ27".
     */
    @Test
    fun aNearTieIsBothCardsAndNeitherCropLeavesItOut() {
        fun bar(end: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..95 && x in 252 until end -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        val web = bar(victim[0] + 3)
        val vitro = bar(victim[0] + 4)
        for (cell in listOf(owner, victim)) {
            val side = if (cell === owner) 2 else 0
            assertEquals(36.0, extents(web, cell)[side], 1e-9)
            assertEquals(36.0, extents(vitro, cell)[side], 1e-9)
        }
        assertEquals(emptyList<List<Int>>(), masksIn(web, vitro, owner, victim))
        assertEquals(emptyList<List<Int>>(), masksIn(web, vitro, victim, owner))
    }

    /**
     * A clear lead is at least twice the other card's run, and 2 px more. The victim's pill runs 5 px into the owner:
     * 12 px into the victim is the victim's, 11 is both cards'.
     */
    @Test
    fun aClearLeadIsTwiceTheOtherAndTwoPxMore() {
        fun pill(into: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && x in 250 until victim[0] + into -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        assertEquals(0.0, extents(pill(12), owner)[2], 1e-9)
        assertEquals(36.0, extents(pill(11), owner)[2], 1e-9)
    }

    /**
     * Two bars meet in the gap: the owner's runs 210 px into the owner, the victim's 225 px into the victim in HA and
     * 175 in Vitro (in-house review of 8fc40d5). One shape, which neither card leads clearly: both own it, each measures
     * it to the gap, and neither crop leaves it out. So the victim, whose bar changed, is judged on it in its crop. Given
     * to whichever ran deeper, it went to the owner in Vitro only, and the owner failed with a Δ of about 200 px.
     */
    @Test
    fun twoBarsMeetingInTheGapAreBothCards() {
        fun bars(victimBar: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..95 && x in owner[0] + owner[2] - 210 until victim[0] + victimBar -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        val web = bars(225)
        val vitro = bars(175)
        assertEquals(36.0, extents(web, owner)[2], 1e-9)
        assertEquals(36.0, extents(vitro, owner)[2], 1e-9)
        assertEquals(36.0, extents(web, victim)[0], 1e-9)
        assertEquals(36.0, extents(vitro, victim)[0], 1e-9)
        assertEquals(emptyList<List<Int>>(), masksIn(web, vitro, victim, owner))
    }

    /**
     * A ring past the owner's right side, the same in both, but in Vitro its first column is antialiased to just under
     * ink (31 off the background, in-house review of 8fc40d5). The search starts from ink in the first 2 px out, so the
     * ring is followed in both. Started from the first px only, Vitro's ring wasn't followed at all.
     */
    @Test
    fun aRingWithAFaintFirstColumnIsStillFollowed() {
        fun ring(faint: Boolean) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val k = x - (owner[0] + owner[2])
            val stroke = k in 0..25 && y in 60..80 && (y <= 61 || y >= 79 || k <= 1 || k >= 24)
            when {
                stroke && faint && k == 0 -> 0xFF303030.toInt()
                stroke -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        assertEquals(26.0, extents(ring(false), owner)[2], 1e-9)
        assertEquals(26.0, extents(ring(true), owner)[2], 1e-9)
    }

    /**
     * The victim's pill has a 1 px tail hanging under it in the gap, touching neither card's cell. No card provably owns
     * it, so both keep it: each measures it, and neither crop leaves it out (#3118).
     */
    @Test
    fun aFloatingRowOfTheNeighboursPillIsBothCards() {
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && x in 250..330 || y == 71 && x in 265..275 -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        assertEquals(21.0, extents(px, owner)[2], 1e-9)
        assertTrue(CardOverflow.measure(px, w, h, owner, listOf(victim)).owns(270, 71))
        assertTrue(CardOverflow.measure(px, w, h, victim, listOf(owner)).owns(270, 71))
        assertFalse(covers(masksIn(px, px, owner, victim), owner, 266, 71))
    }

    /**
     * The victim is filled with a gradient, from #0277bd at its left edge to #81d4fa at its right. The owner's pill runs
     * 3 px into it in HA and 13 in Vitro. The gradient isn't the pill.
     */
    @Test
    fun aGradientFilledNeighbourIsNotThePill() {
        fun screen(into: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val t = (x - victim[0]).toDouble() / (victim[2] - 1)
            fun ch(a: Int, b: Int) = (a + (b - a) * t).toInt()
            when {
                y in 60 until 96 && x in 200 until victim[0] + into -> pill
                cells(victim)(x, y) -> (0xFF shl 24) or (ch(0x02, 0x81) shl 16) or (ch(0x77, 0xD4) shl 8) or ch(0xBD, 0xFA)
                cells(owner)(x, y) -> card
                else -> bg
            }
        }
        assertEquals(36.0 + 3, extents(screen(3), owner)[2], 1e-9)
        assertEquals(36.0 + 13, extents(screen(13), owner)[2], 1e-9)
        assertEquals(0.0, extents(screen(13), victim)[0], 1e-9)
    }

    /**
     * The victim's pill comes in on rows 60 to 70, and the owner's own icon sits on those rows inside its cell, apart from
     * the pill: x 235 to 244 in HA, 225 to 234 in Vitro (#3118). The mask is the pill's px only, so the icon's move is
     * judged. Left out as a band of rows from the crop's edge, past the pill's end by a pad, it passed.
     */
    @Test
    fun anIconOnTheNeighboursRowsIsJudged() {
        fun screen(icon: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && x in 250..330 -> 0xFF9E9E9E.toInt()
                y in 62..68 && x in icon until icon + 10 -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        val masks = masksIn(screen(235), screen(225), owner, victim)
        assertTrue(covers(masks, owner, 260, 65))
        assertFalse(covers(masks, owner, 240, 65))
        assertFalse(covers(masks, owner, 230, 65))
    }

    /**
     * A bar from 10 px inside the owner across the gap, 21 px into the victim in HA and 22 in Vitro (#3118). Alone, HA's
     * is both cards' (no clear lead) and Vitro's the victim's, and the owner's extent dropped from 36 px to 0 over a px.
     * Measured together, the screens disagree, so it is both cards' on both: no fail on either.
     */
    @Test
    fun aLeadOnOneScreenOnlyIsBothCardsOnBoth() {
        fun bar(into: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && x in owner[0] + owner[2] - 10 until victim[0] + into -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        assertEquals(36.0, extents(bar(21), owner)[2], 1e-9)
        assertEquals(0.0, extents(bar(22), owner)[2], 1e-9)
        // Either way round: the clear lead on HA's screen or on Vitro's.
        for ((a, b) in listOf(21 to 22, 22 to 21)) {
            val (web, vitro) = pair(bar(a), bar(b), owner, victim)
            assertEquals("$a, $b", 36.0, web.extents[2], 1e-9)
            assertEquals("$a, $b", 36.0, vitro.extents[2], 1e-9)
        }
        val (webVictim, vitroVictim) = pair(bar(21), bar(22), victim, owner)
        assertFalse(CardOverflow.worst(webVictim.extents, vitroVictim.extents, m).first > ParityGates.MAX_OVERFLOW_PX)
    }

    /**
     * The owner's pill starts 1 px out from its cell in HA and 2 px out in Vitro, and runs 20 px (#3118). Alone, only a
     * shape touching the cell's first 2 px is followed, so HA's read 21 and Vitro's 0. Measured together, a row followed
     * on one screen is followed on the other from its first ink: 21 and 22.
     */
    @Test
    fun aShapeFollowedOnOneScreenIsFollowedOnBoth() {
        fun shape(from: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && x - (owner[0] + owner[2]) in from until from + 20 -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        assertEquals(0.0, extents(shape(2), owner)[2], 1e-9)
        val (web, vitro) = pair(shape(1), shape(2), owner, victim)
        assertEquals(21.0, web.extents[2], 1e-9)
        assertEquals(22.0, vitro.extents[2], 1e-9)
    }

    /**
     * HA's shape touches the owner's cell on rows 60 to 70 (1 to 5 px out); on Vitro's those rows have only an icon 15
     * to 20 px out. Only a px or two further is followed on the other screen: the icon isn't the shape moved, and isn't
     * followed. Followed to the first ink at any depth, it read 21 px on Vitro only (#3118's replay).
     */
    @Test
    fun aRowFollowedOnTheOtherScreenIsFollowedOnlyAPxOrTwoFurther() {
        fun screen(from: Int, until: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && x - (owner[0] + owner[2]) in from until until -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        val (web, vitro) = pair(screen(1, 6), screen(15, 21), owner, victim)
        assertEquals(6.0, web.extents[2], 1e-9)
        assertEquals(0.0, vitro.extents[2], 1e-9)
    }

    /**
     * HA's shape touches the owner's cell 1 px out; Vitro's starts 2 px out, with a 1 px mark of the owner's on its edge
     * before it, all on row 65 (Codacy on #3139). Every component in the band of a row followed on the other screen is
     * followed: the mark, and the shape after it. Stopping at the first, the mark, read Vitro's shape as nothing.
     */
    @Test
    fun everyComponentInTheOtherScreensBandIsFollowed() {
        fun screen(from: Int, mark: Boolean) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val k = x - (owner[0] + owner[2])
            when {
                y == 65 && (k in from until from + 20 || mark && k == 0) -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        val (web, vitro) = pair(screen(1, false), screen(2, true), owner, victim)
        assertEquals(21.0, web.extents[2], 1e-9)
        assertEquals(22.0, vitro.extents[2], 1e-9)
    }

    /**
     * A row that crosses on one screen only keeps that screen's owner; the other screen's row is decided on its own
     * (Codacy on #3139 asked for "both cards'" there). The victim's pill crosses the gap into the owner on HA's screen
     * (the victim's), and on Vitro's stops a px short of the owner, a column missing: the owner reads its rows as its
     * own, 34 px, and fails, so the change isn't hidden. Made both cards' instead, #3043's case would come back: a
     * neighbour's pill that crosses on one screen only would decide the card it runs into.
     */
    @Test
    fun aRowCrossingOnOneScreenOnlyIsDecidedOnEach() {
        fun screen(gap: Int?) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && x in 250..330 && x != gap -> 0xFF9E9E9E.toInt()
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        val (webOwner, vitroOwner) = pair(screen(null), screen(owner[0] + owner[2] + 34), owner, victim)
        assertEquals(0.0, webOwner.extents[2], 1e-9)
        assertEquals(34.0, vitroOwner.extents[2], 1e-9)
        assertTrue(CardOverflow.worst(webOwner.extents, vitroOwner.extents, m).first > ParityGates.MAX_OVERFLOW_PX)
        // #3043: HA's pill of the owner's stops in the gap, Vitro's crosses 3 px into the victim. The victim isn't
        // decided by it on either screen; the owner fails.
        fun owners(into: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60 until 96 && x in 200 until victim[0] + into -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        val (webVictim, vitroVictim) = pair(owners(-16), owners(3), victim, owner)
        assertEquals(0.0, webVictim.extents[0], 1e-9)
        assertEquals(0.0, vitroVictim.extents[0], 1e-9)
        assertTrue(masksIn(owners(-16), owners(3), victim, owner).isNotEmpty())
    }

    /**
     * The owner's icon hangs under the victim's pill in the gap, touching it, on rows 71 to 80 in HA and 71 to 85 in
     * Vitro, x 258 to 265 (#3118). Its rows touch neither cell: nobody owns them provably, so the owner keeps them, and
     * its crop judges them. Given to the pill's card with the rest of the shape, they were left out of the owner's crop.
     */
    @Test
    fun anIconTouchingTheNeighboursPillOnlyBelowIsTheCards() {
        fun screen(last: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && x in 250..330 -> 0xFF9E9E9E.toInt()
                y in 71..last && x in 258..265 -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        val (_, vitro) = pair(screen(80), screen(85), owner, victim)
        assertTrue(vitro.owns(260, 75))
        val masks = masksIn(screen(80), screen(85), owner, victim)
        assertFalse(covers(masks, owner, 260, 75))
        assertFalse(covers(masks, owner, 260, 83))
    }

    /**
     * The owner's badge in the gap (x 255 to 262) and the victim's pill (from x 266) on the same rows, 60 to 70, joined by
     * a bridge on row 71 (#3118). No row runs across the gap in one piece: they are both cards', so the badge stays in
     * the owner's crop. Decided by the deeper run, the badge's rows went to the victim with its pill.
     */
    @Test
    fun aBadgeTouchingTheNeighboursPillIsBothCards() {
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && (x in 255..262 || x in 266..330) || y == 71 && x in 262..266 -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        assertTrue(CardOverflow.measure(px, w, h, owner, listOf(victim)).owns(258, 65))
        assertFalse(covers(masksIn(px, px, owner, victim), owner, 258, 65))
    }

    /**
     * The victim's pill has an antialiased rim, rows 59 and 71 at #2a2a2a, off the page's #111111 but under ink. The rim
     * is the pill's too: the owner's crop leaves it out with the pill, as it would otherwise read a row of the
     * neighbour's edge as the card's (#3118).
     */
    @Test
    fun aPillsAntialiasedRimIsLeftOutWithIt() {
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && x in 250..330 -> 0xFF9E9E9E.toInt()
                (y == 59 || y == 71) && x in 250..330 -> 0xFF2A2A2A.toInt()
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        val masks = masksIn(px, px, owner, victim)
        assertTrue(covers(masks, owner, 260, 59))
        assertTrue(covers(masks, owner, 260, 71))
    }

    /** The victim's pill comes into the owner's crop in Vitro only: the px left out are left out of both images. */
    @Test
    fun inkHeldOnOneScreenIsLeftOutOfBoth() {
        val vitro = touching(barEnd = 250)
        val web = IntArray(w * h) { i -> if (cells(owner, victim)(i % w, i / w)) card else bg }
        assertTrue(covers(masksIn(web, vitro, owner, victim), owner, 260, 65))
    }

    /** [NeighbourSpill.foreign] gives another card's px in the crop's own px, from the crop's top-left on the screen. */
    @Test
    fun anotherCardsPxAreReadInTheCrop() {
        val reach = CardOverflow.measure(touching(barEnd = 250), w, h, victim, listOf(owner))
        val seen = ArrayList<Pair<Int, Int>>()
        NeighbourSpill.foreign(listOf(reach), 200, 50).each(0, 0, 100, 30) { x, y -> seen += x to y }
        assertTrue(seen.isNotEmpty())
        assertTrue(seen.all { (x, y) -> reach.owns(200 + x, 50 + y) && x in 0 until 100 && y in 0 until 30 })
        assertTrue(reach.owns(260, 65) && (60 to 15) in seen)
    }

    /**
     * The page's background is a gradient, #101010 at the top of the screen to #707070 at its bottom, with nothing drawn
     * past the owner: nothing is ink, so the owner reaches nowhere and owns nothing past its cell.
     */
    @Test
    fun aGradientBackgroundIsNotInk() {
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val v = 0x10 + 0x60 * y / (h - 1)
            if (cells(owner, victim)(x, y)) card else (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val reach = CardOverflow.measure(px, w, h, owner, listOf(victim))
        assertEquals(listOf(0.0, 0.0, 0.0, 0.0), reach.extents.toList())
        var any = false
        reach.eachOwned(0, 0, w, h) { _, _ -> any = true }
        assertFalse(any)
    }

    /**
     * The owner is filled #9a9a9a, close to the victim's #9e9e9e pill, which runs 40 px into the victim in HA and 50 in
     * Vitro (#3118). The pill's run into the owner can't be told from the owner's fill, so the owner reads it as its own,
     * reaching the victim. Misattributed, the change is still caught: the owner fails on overflow.
     */
    @Test
    fun aPillLikeTheCardsFillIsStillCaught() {
        fun screen(into: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && x in 250 until victim[0] + into -> 0xFF9E9E9E.toInt()
                cells(owner)(x, y) -> 0xFF9A9A9A.toInt()
                cells(victim)(x, y) -> card
                else -> bg
            }
        }
        val (web, vitro) = pair(screen(40), screen(50), owner, victim)
        assertTrue(CardOverflow.worst(web.extents, vitro.extents, m).first > ParityGates.MAX_OVERFLOW_PX)
    }

    /**
     * The owner's ink runs from its bottom edge to the bottom of a 7,200 px screen, 7,070 px, with no cell below it: the
     * whole length is measured, and what the search keeps is a bit per pixel it reaches, not an int (an int per pixel
     * came to more than 20 MB on one side).
     */
    @Test
    fun aLongOverflowKeepsItsLengthInBoundedMemory() {
        val tall = 7200
        val px = IntArray(w * tall) { i ->
            val x = i % w; val y = i / w
            when {
                y >= owner[1] + owner[3] && x in owner[0] until owner[0] + owner[2] -> pill
                cells(owner)(x, y) -> card
                else -> bg
            }
        }
        val threads = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val id = Thread.currentThread().id
        val before = threads.getThreadAllocatedBytes(id)
        val reach = CardOverflow.extents(px, w, tall, owner, emptyList())
        val bytes = threads.getThreadAllocatedBytes(id) - before
        assertEquals(tall - 130.0, reach[3], 1e-9)
        assertTrue("allocated $bytes bytes", bytes < 6L * 1024 * 1024)
    }

    /**
     * A badge leaves the owner through its top-right corner, a 3 px stroke rising a px for every 2 px to the right: 26 px
     * past the owner's right side in HA, 36 in Vitro. Only its first row is beside that side; the rest is past the
     * corner, which no side followed, and the crop left it out as another card's. It is the owner's, measured and judged.
     * The same through the bottom-right corner, falling.
     */
    @Test
    fun aBadgeLeavingThroughACornerIsMeasured() {
        fun badge(len: Int, down: Boolean) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val step = if (down) y - (owner[1] + owner[3] - 1) else owner[1] - y
            when {
                step in 0..len && x - (owner[0] + owner[2] - 1) - 2 * step in 0..2 -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        for (down in listOf(false, true)) {
            val web = badge(12, down)
            val vitro = badge(17, down)
            assertEquals("down $down", 26.0, extents(web, owner)[2], 1e-9)
            assertEquals("down $down", 36.0, extents(vitro, owner)[2], 1e-9)
            assertTrue(CardOverflow.worst(extents(web, owner), extents(vitro, owner), m).first > ParityGates.MAX_OVERFLOW_PX)
            assertEquals("down $down", emptyList<List<Int>>(), masksIn(web, vitro, owner, victim))
        }
    }

    /**
     * No cell lies to the owner's right, so its pill runs toward the screen's edge: 450 px past the card in HA, 470 in
     * Vitro (CodeRabbit on #3078). A fixed 400 px reach read both as 400.
     */
    @Test
    fun anOverflowPast400PxKeepsItsLength() {
        val sw = 1000
        fun wide(reach: Int) = IntArray(sw * h) { i ->
            val x = i % sw; val y = i / sw
            when {
                y in 60 until 96 && x in 200 until owner[0] + owner[2] + reach -> pill
                cells(owner)(x, y) -> card
                else -> bg
            }
        }
        val web = CardOverflow.extents(wide(450), sw, h, owner, emptyList())
        val vitro = CardOverflow.extents(wide(470), sw, h, owner, emptyList())
        assertEquals(450.0, web[2], 1e-9)
        assertEquals(470.0, vitro[2], 1e-9)
        assertEquals(20.0, CardOverflow.worst(web, vitro, m).first, 1e-9)
    }

    /**
     * A bar across the gap between two wide cards, 200 px into the near one and 460 into the far one: the far card's,
     * which it runs into by a clear lead, more than twice as deep. A fixed 400 px cap on the run read 400 against 200,
     * no clear lead, and gave it to both (CodeRabbit on #3078).
     */
    @Test
    fun aBarDeeperIntoTheNeighbourPast400PxIsTheNeighbours() {
        val sw = 1300
        val near = intArrayOf(20, 40, 500, 90)
        val far = intArrayOf(556, 40, 700, 90)
        val px = IntArray(sw * h) { i ->
            val x = i % sw; val y = i / sw
            when {
                y in 60 until 96 && x in near[0] + near[2] - 200 until far[0] + 460 -> pill
                cells(near, far)(x, y) -> card
                else -> bg
            }
        }
        assertEquals(0.0, CardOverflow.extents(px, sw, h, near, listOf(far))[2], 1e-9)
        assertEquals(36.0 + 200, CardOverflow.extents(px, sw, h, far, listOf(near))[0], 1e-9)
    }

    /**
     * Another card's grey pill lies just past the victim's bottom-left corner, where the background along its left and
     * bottom sides is read (run 50466191484: w150 s-alert-clear_color-null and m-bubble-state-cover-closed-position).
     * Read there, the page's own background looked like ink, and with no cap on the reach, the bottom side ran down to
     * the screen's edge. The victim draws nothing past its cell.
     */
    @Test
    fun aNeighboursPillOnACornerIsNotTheBackground() {
        val grey = 0xFF9E9E9E.toInt()
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                x in 278..289 && y in 131..140 -> grey
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        assertEquals(listOf(0.0, 0.0, 0.0, 0.0), extents(px, victim).toList())
    }

    /**
     * The owner's own shape runs out across its crop's right edge (CodeRabbit on #3078): rows 45 to 124, from the card's
     * left edge to 20 px past its right in HA and 30 in Vitro. That edge ink is the card's own, not another card's: it
     * stays in the crop and covers none of it, so the card is judged, and fails on overflow.
     */
    @Test
    fun theOwnersInkRunningOutIsNotAnotherCardsCover() {
        fun shape(reach: Int) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 45..124 && x in owner[0] until owner[0] + owner[2] + reach -> pill
                cells(owner, victim)(x, y) -> card
                else -> bg
            }
        }
        val web = shape(20)
        val vitro = shape(30)
        val reach = listOf(web, vitro).map { CardOverflow.measure(it, w, h, owner, listOf(victim)) }
        assertTrue(CardOverflow.worst(reach[0].extents, reach[1].extents, m).first > ParityGates.MAX_OVERFLOW_PX)
        val cw = owner[2] + 2 * m; val ch = owner[3] + 2 * m
        val entering = masksIn(web, vitro, owner, victim)
        assertEquals(emptyList<List<Int>>(), entering)
        assertEquals(null, NeighbourSpill.unjudged(NeighbourSpill.leftOut(emptyList(), entering.map { it.toIntArray() }, cw, ch).covered))
        // Held by another card's reach instead, that ink would be left out.
        val blind = NeighbourSpill.entering(cw, ch, packed = true, own = NOBODY, foreign = reach.map { NeighbourSpill.foreign(listOf(it), owner[0] - m, owner[1] - m) })
        assertTrue(covers(blind.map { it.toList() }, owner, 260, 80))
    }

    internal companion object {
        /**
         * A [w] x [h] screen with [owner] and [victim] side by side, 36 px apart: the victim's grey pill on rows 60 to 70
         * from x 250 to 330, 5 px into the owner and 40 into the victim, and right under it the owner's yellow bar on
         * [barRows], from x [barStart] to [barEnd].
         */
        fun touching(w: Int, h: Int, owner: IntArray, victim: IntArray, barEnd: Int, barStart: Int = 250, barRows: IntRange = 71..100) = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y in 60..70 && x in 250..330 -> 0xFF9E9E9E.toInt()
                y in barRows && x in barStart until barEnd -> 0xFFFFC107.toInt()
                listOf(owner, victim).any { c -> x in c[0] until c[0] + c[2] && y in c[1] until c[1] + c[3] } -> 0xFF1C1C1C.toInt()
                else -> 0xFF111111.toInt()
            }
        }

        /** For [NeighbourSpill.entering] on a crop alone, one per image: no px is the card's own, or every px is another card's. */
        val NOBODY: List<(Int, Int) -> Boolean> = List(2) { { _: Int, _: Int -> false } }

        /** [NeighbourSpill.Owned] for a crop alone: every px [held] gives, one per image. */
        fun ownedWhere(held: List<(Int, Int) -> Boolean>): List<NeighbourSpill.Owned> = held.map { p ->
            NeighbourSpill.Owned { x0, y0, x1, y1, f -> for (y in y0 until y1) for (x in x0 until x1) if (p(x, y)) f(x, y) }
        }
    }
}
