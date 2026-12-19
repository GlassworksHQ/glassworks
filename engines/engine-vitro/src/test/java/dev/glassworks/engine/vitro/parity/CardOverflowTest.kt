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
}
