/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Run 50827253902, b003 slot 43. Unscaled crops from (286, 6629) including the gap and the next card. */
class OverflowSeedTest {
    private val w = 526
    private val h = 190
    private val right = 245
    private val web = crop("web")
    private val vitro = crop("vitro")

    private fun crop(side: String): IntArray {
        val image = ImageIO.read(requireNotNull(javaClass.getResource("inline-$side.png")))
        return image.getRGB(0, 0, w, h, null, 0, w)
    }

    private fun screen(px: IntArray) =
        CardOverflow.Screen(px, w, h, intArrayOf(20, 20, 225, 142), listOf(intArrayOf(281, 20, 225, 372)))

    private fun delta(a: IntArray, b: IntArray): Double {
        val (one, two) = CardOverflow.measurePair(screen(a), screen(b))
        return CardOverflow.worst(one, two, 12).first
    }

    @Test fun theSwitchOnePixelUpAndRightIsMeasuredOnBothScreens() {
        for ((a, b) in listOf(web to vitro, vitro to web)) {
            val (one, two) = CardOverflow.measurePair(screen(a), screen(b))
            assertTrue(one.owns(right + 18, 20 + 70))
            assertTrue(two.owns(right + 18, 20 + 70))
            assertEquals(0.975, delta(a, b), 0.001)
        }
    }

    private fun fadeCap(px: IntArray, row: Int) = px.clone().apply {
        fill(0xff1c1c1c.toInt(), row * w + right + 2, row * w + right + 22)
    }

    @Test fun fadingTheVitroTopCapKeepsTheSwitch() {
        val faded = fadeCap(vitro, 77)
        assertEquals(0.975, delta(web, faded), 0.001)
        assertEquals(0.975, delta(faded, web), 0.001)
    }

    @Test fun fadingTheWebBottomCapKeepsTheSwitch() {
        val faded = fadeCap(web, 105)
        assertEquals(0.975, delta(faded, vitro), 0.001)
        assertEquals(0.975, delta(vitro, faded), 0.001)
    }

    @Test fun fadingACapCanAddToTheOneRowShift() {
        for ((a, b) in listOf(fadeCap(web, 78) to vitro, web to fadeCap(vitro, 104))) {
            assertEquals(0.975, delta(a, b), 0.001)
            assertEquals(0.975, delta(b, a), 0.001)
        }
    }

    @Test fun aFaintExtraRowDoesNotMakeAStrokeTaller() {
        val outline = stroke(80, 2, 2)
        val capped = outline.clone()
        val start = 82 * w + right + 2
        capped.fill(0xff3a3a3a.toInt(), start, start + 18)
        assertEquals(0.0, delta(outline, capped), 0.0)
        assertEquals(0.0, delta(capped, outline), 0.0)
    }

    private fun checkCap(paper: Int, ink: Int, cap: Int, expected: Double, rows: Int = 2) {
        fun gray(level: Int) = 0xff000000.toInt() or (level * 0x10101)
        fun bar(height: Int) = stroke(80, 2, height).apply {
            for (i in indices) this[i] = gray(if (this[i] == -1) ink else paper)
        }
        val a = bar(rows)
        val b = bar(2)
        val start = 82 * w + right + 2
        b.fill(gray(cap), start, start + 18)
        assertEquals(expected, delta(a, b), 0.0)
        assertEquals(expected, delta(b, a), 0.0)
    }

    @Test fun anExtraLightGrayRowOnWhiteStillFails() = checkCap(0x11, 0xff, 0xd0, 8.0)
    @Test fun anExtraRowJustBelowTheOldCutStillFails() = checkCap(0x1c, 0xd7, 0xb6, 8.0)
    @Test fun anExtraRowAtTheSwitchCapColorStillFails() = checkCap(0x1c, 0xd7, 0xa9, 8.0)
    @Test fun aSlightlyFainterThirdRowStillMatches() = checkCap(0x1c, 0xd7, 0xb6, 0.0, rows = 3)
    @Test fun aDimStrokeCanHaveAFaintCap() = checkCap(0x11, 0x40, 0x33, 0.0)

    @Test fun aLongerStrokeStillFails() {
        val longer = vitro.clone()
        val start = (20 + 70) * w + right + 20
        longer.fill(longer[start], start, start + 8)
        assertTrue(delta(web, longer) > 7.0)
    }

    @Test fun aMissingSwitchStillFails() {
        val missing = vitro.clone()
        for (y in 57..84) {
            val start = (20 + y) * w + right
            missing.fill(missing[start + 1], start + 3, start + 21)
        }
        assertEquals(7.864, delta(web, missing), 0.001)
    }

    private fun stroke(row: Int, offset: Int, height: Int = 1): IntArray {
        val px = IntArray(w * h) { 0xff111111.toInt() }
        px[80 * w + right] = -1
        for (y in row until row + height) {
            val start = y * w + right + offset
            px.fill(-1, start, start + 18)
        }
        return px
    }

    private fun checkShorterTip(height: Int, start: Int) {
        val outline = stroke(80, 2, height)
        val fragment = stroke(start, 2, height - 1)
        assertEquals(8.0, delta(outline, fragment), 0.0)
        assertEquals(8.0, delta(fragment, outline), 0.0)
    }

    @Test fun losingTheFirstRowOfAnOutlineStillFails() = checkShorterTip(2, 81)
    @Test fun losingTheLastRowOfAnOutlineStillFails() = checkShorterTip(2, 80)
    @Test fun aTwoRowFragmentCannotMatchAThreeRowOutline() = checkShorterTip(3, 81)

    @Test fun aWholeStrokeCanShiftByOneRow() {
        for (height in 1..3) {
            val outline = stroke(80, 2, height)
            val shifted = stroke(81, 2, height)
            assertEquals(0.0, delta(outline, shifted), 0.0)
            assertEquals(0.0, delta(shifted, outline), 0.0)
        }
    }

    @Test fun cornersCanMoveOneRowEitherWayButNoFarther() {
        val ref = stroke(80, 2)
        for (dy in listOf(-1, 1)) {
            assertEquals(1.0, delta(ref, stroke(80 + dy, 3)), 0.0)
            assertEquals(8.0, delta(ref, stroke(80 + 2 * dy, 3)), 0.0)
            assertEquals(8.0, delta(ref, stroke(80 + dy, 4)), 0.0)
        }
    }

    @Test fun anEdgeMarkAloneDoesNotPickUpAnUnrelatedStrokeOneRowAway() {
        val bare = stroke(80, 2)
        bare.fill(bare[0], 80 * w + right + 1, 80 * w + right + 20)
        val (_, other) = CardOverflow.measurePair(screen(bare), screen(stroke(79, 3)))
        assertEquals(1.0, other.extents[2], 0.0)
    }

    @Test fun aBarAsWideAsTheMissingSwitchCannotStandInForItsOutline() {
        for (y in 102..106) {
            val bar = vitro.clone()
            for (row in 77..105) bar.fill(0xff1c1c1c.toInt(), row * w + 246, row * w + 272)
            bar.fill(0xffd7d7d7.toInt(), y * w + 247, y * w + 265)
            assertTrue("row $y", delta(web, bar) > ParityGates.MAX_OVERFLOW_PX)
            assertTrue("reversed row $y", delta(bar, web) > ParityGates.MAX_OVERFLOW_PX)
        }
    }

    /** #3442: from the px beside the cell's edge the bar was taken for the switch, as both end at the same depth. */
    @Test fun aBarInTheSwitchsPlaceIsMeasuredInFullWhereverItStarts() {
        for (x in 245..248) for (y in 78..104) {
            val bar = vitro.clone()
            for (row in 77..105) bar.fill(0xff1c1c1c.toInt(), row * w + 246, row * w + 272)
            bar.fill(0xffd7d7d7.toInt(), y * w + x, y * w + x + 18)
            assertTrue("from $x on row $y", delta(web, bar) > 7.0)
            assertTrue("from $x on row $y, reversed", delta(bar, web) > 7.0)
        }
    }

    /** A curve's last column past the margin: many px of it in one engine and few in the other, for half a px. */
    @Test fun aCurveThatEndsRightBehindTheMarginIsTheSameCurve() {
        fun curve(last: IntRange) = IntArray(w * h) { 0xff111111.toInt() }.also { px ->
            for (y in 60..100) px.fill(-1, y * w + right, y * w + right + 12)
            for (y in last) px[y * w + right + 12] = -1
        }
        assertEquals(0.0, delta(curve(77..83), curve(70..90)), 0.0)
        assertEquals(0.0, delta(curve(70..90), curve(77..83)), 0.0)
    }

    @Test fun aCounterpartCanTouchTheEdgeOnItsOwnRow() {
        val a = stroke(80, 2)
        val b = stroke(79, 3)
        b[80 * w + right] = b[0]
        b[79 * w + right] = -1
        assertEquals(1.0, delta(a, b), 0.0)
        assertEquals(1.0, delta(b, a), 0.0)
    }

    @Test fun aDifferentColorDoesNotMatchTheAdjacentStroke() {
        val red = stroke(79, 3)
        red.fill(0xffff0000.toInt(), 79 * w + right + 3, 79 * w + right + 21)
        assertEquals(8.0, delta(stroke(80, 2), red), 0.0)
    }

    @Test fun aPushedOrClippedSwitchStillFails() {
        val clipped = vitro.clone()
        val pushed = vitro.clone()
        for (y in 77..104) {
            val start = y * w + right
            clipped.fill(vitro[start + 1], start + 16, start + 21)
            vitro.copyInto(pushed, start + 6, start + 3, start + 21)
            pushed.fill(vitro[start + 1], start + 3, start + 6)
        }
        assertTrue(delta(web, clipped) > ParityGates.MAX_OVERFLOW_PX)
        assertTrue(delta(web, pushed) > ParityGates.MAX_OVERFLOW_PX)
    }

    @Test fun aNeighboursBarAcrossTheGapIsStillTheNeighbours() {
        fun fromNextCell(color: Int) = stroke(80, 3).also {
            it.fill(color, 80 * w + right + 3, 80 * w + right + 45)
        }
        assertEquals(0.0, delta(fromNextCell(-1), fromNextCell(0xffff0000.toInt())), 0.0)
    }

    @Test fun aShorterAdjacentStrokeCannotMatchByItsFarEndAlone() {
        val short = stroke(79, 3)
        val end = 79 * w + right + 21
        short.fill(short[0], end - 2, end)
        assertEquals(8.0, delta(stroke(80, 2), short), 0.0)
    }
}
