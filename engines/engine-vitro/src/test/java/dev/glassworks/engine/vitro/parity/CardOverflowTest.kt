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

    private fun extents(px: IntArray, cell: IntArray) = CardOverflow.extents(px, w, h, cell, listOf(owner, victim).filter { it !== cell })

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
     * 80 (CodeRabbit on #3078). Unbroken, its top and bottom strokes cross the gap in one row. Broken at staggered
     * columns, no row does, but the shape stays 8-connected: it is the owner's either way, and the victim draws nothing
     * past its cell.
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
        for (broken in listOf(false, true)) {
            assertEquals("broken $broken", 0.0, extents(outline(broken), victim)[0], 1e-9)
            assertEquals("broken $broken", 41.0, extents(outline(broken), owner)[2], 1e-9)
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
     * A bar across the gap between two wide cards, 440 px into the near one and 460 into the far one: the far card's,
     * which it runs deeper into. Both depths are past 400 px, where a fixed cap read them as equal and gave it to the near
     * card (CodeRabbit on #3078).
     */
    @Test
    fun aBarDeeperIntoTheNeighbourPast400PxIsTheNeighbours() {
        val sw = 1300
        val near = intArrayOf(20, 40, 500, 90)
        val far = intArrayOf(556, 40, 700, 90)
        val px = IntArray(sw * h) { i ->
            val x = i % sw; val y = i / sw
            when {
                y in 60 until 96 && x in near[0] + near[2] - 440 until far[0] + 460 -> pill
                cells(near, far)(x, y) -> card
                else -> bg
            }
        }
        assertEquals(0.0, CardOverflow.extents(px, sw, h, near, listOf(far))[2], 1e-9)
        assertEquals(36.0 + 440, CardOverflow.extents(px, sw, h, far, listOf(near))[0], 1e-9)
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
        val pad = (NeighbourSpill.PAD_CSS * 1.5).toInt()
        val grow = 3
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
        fun crop(px: IntArray) = IntArray(cw * ch) { i -> px[(owner[1] - m + i / cw) * w + owner[0] - m + i % cw] }
        val own = reach.map { r -> { x: Int, y: Int -> r.owns(owner[0] - m + x, owner[1] - m + y) } }
        val entering = NeighbourSpill.entering(crop(web), crop(vitro), cw, ch, m, pad, grow, packed = true, own = own)
        assertEquals(emptyList<List<Int>>(), entering.map { it.toList() })
        assertEquals(null, NeighbourSpill.unjudged(NeighbourSpill.leftOut(emptyList(), entering, cw, ch).covered))
        // Without knowing whose it is, that edge ink was a neighbour's, over most of the crop.
        val blind = NeighbourSpill.entering(crop(web), crop(vitro), cw, ch, m, pad, grow, packed = true)
        assertTrue(NeighbourSpill.leftOut(emptyList(), blind, cw, ch).covered > NeighbourSpill.MAX_COVERED)
    }
}
