/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unscaled 20 × 18 crops of the faded ۱۱ in w672/rtl-fa-calendar-month, run 50637271204,
 * shard 7. Strip origins (378, 494) and (1422, 494). The last faint edge falls in a new column only on the web.
 */
class InkWeightTest {
    private fun profile(side: String): ParityGates.Profile {
        val image = ImageIO.read(requireNotNull(javaClass.getResource("dim-$side.png")))
        val px = image.getRGB(0, 0, 20, 18, null, 0, 20)
        return requireNotNull(ParityGates.inkProfile(px, 20, 18, intArrayOf(0, 0, 20, 18), 0xffe1e1e1.toInt()))
    }

    @Test fun aFaintEdgeColumnDoesNotTurnTheSameTwoStrokesBold() {
        val web = profile("web")
        val vitro = profile("vitro")
        assertEquals(10, web.width)
        assertEquals(9, vitro.width)
        assertEquals(1.0, vitro.mass / web.mass, 0.01)
        assertEquals(1.0, vitro.weight / web.weight, DeviceParityReportTest.weightTolerance("۱۱"))
    }

    @Test fun partialEdgesPreserveStrokeWeightButExtraInkInsideStillFails() {
        fun bars(edge: Int, height: Int): ParityGates.Profile {
            val px = IntArray(20 * 18) { i ->
                val x = i % 20
                val coverage = when {
                    i / 20 !in 3 until 3 + height -> 0
                    x == 5 || x == 14 -> edge
                    x in 6..13 -> 255
                    else -> 0
                }
                0xff000000.toInt() or (coverage * 0x010101)
            }
            return requireNotNull(ParityGates.inkProfile(px, 20, 18, intArrayOf(0, 0, 20, 18)))
        }
        val plain = bars(255, 6)
        val faintEdges = bars(64, 6)
        assertEquals(plain.weight, faintEdges.weight, 1e-9)
        assertTrue(bars(64, 8).weight / plain.weight - 1 > DeviceParityReportTest.weightTolerance("۱۱"))
    }

    // Run 50760715270, b002, w150 paused media player. Both artist boxes start at (70, 6597).
    private fun artwork(side: String, color: Int, thicken: Boolean = false): ParityGates.Profile {
        val image = ImageIO.read(requireNotNull(javaClass.getResource("$side.png")))
        val w = image.width
        val h = image.height
        val px = image.getRGB(0, 0, w, h, null, 0, w)
        if (thicken) {
            for (i in px.lastIndex downTo 1) if (i % w != 0 && px[i - 1] == color) px[i] = color
        }
        return requireNotNull(ParityGates.inkProfile(px, w, h, intArrayOf(0, 0, w, h), color))
    }

    @Test fun artistOverTwoBackgroundShadesHasTheSameWeight() {
        val web = artwork("artist-web", gold)
        val vitro = artwork("artist-vitro", gold)
        assertEquals(169, web.width)
        assertEquals(web.width, vitro.width)
        val tolerance = DeviceParityReportTest.weightTolerance("The Placeholder …")
        assertTrue(artwork("artist-vitro", gold, thicken = true).weight / web.weight - 1 > tolerance)
        assertEquals(1.0, vitro.weight / web.weight, tolerance)
    }

    // Run 50674935886, b670, slot 42. The artist starts at y=6835 on web and y=6837 in Vitro.
    @Test fun aSmallVerticalShiftOverTheGradientDoesNotChangeTheArtistWeight() {
        val web = artwork("artist-offset-web", gold)
        val vitro = artwork("artist-offset-vitro", gold)
        assertEquals(1.0, vitro.weight / web.weight, DeviceParityReportTest.weightTolerance("The Placeholder …"))
    }

    // Run 50674935886, b595 at (937, 6876), 17 × 127. The b595-3 retry puts it at (937, 1139).
    @Test fun wrappedTitleOnTheSunAndSkyKeepsItsWeight() {
        val web = artwork("title-web", 0xffffffff.toInt())
        val vitro = artwork("title-vitro", 0xffffffff.toInt())
        assertEquals(1.0, vitro.weight / web.weight, DeviceParityReportTest.weightTolerance("E v e ni"))
    }

    // Same title in b595-2, retry slot 3, with the sun ahead of the second sky shade.
    @Test fun theSecondRetryOfTheWrappedTitleKeepsItsWeight() {
        val web = artwork("title-sun-web", 0xffffffff.toInt())
        val vitro = artwork("title-sun-vitro", 0xffffffff.toInt())
        assertEquals(1.0, vitro.weight / web.weight, DeviceParityReportTest.weightTolerance("E v e ni"))
    }

    @Test fun aForegroundRunnerUpDoesNotContributeToTheBackground() {
        val bg = 0xff222222.toInt()
        val fg = 0xffeeeeee.toInt()
        val px = intArrayOf(bg, bg, bg, bg, fg, fg, fg, 0xff999999.toInt(), 0xff666666.toInt())
        assertEquals(bg, ParityGates.background(px, fg))
    }

    private val purple = 0xff3a2766.toInt()
    private val violet = 0xff2d1e55.toInt()
    private val gold = 0xfff6ca75.toInt()

    @Test fun equalLumaDoesNotMakeGreenPartOfThePurpleBackground() {
        val green = 0xff104d10.toInt()
        val field = IntArray(100) { if (it < 45) purple else if (it < 85) green else gold }
        assertEquals(purple, ParityGates.background(field, gold))
    }

    @Test fun tiedBucketsDoNotDependOnTheOrderOfThePixels() {
        val green = 0xff104d10.toInt()
        val field = IntArray(100) { if (it < 40) purple else if (it < 70) green else violet }
        assertEquals(0xff33225d.toInt(), ParityGates.background(field, gold))
        assertEquals(0xff33225d.toInt(), ParityGates.background(field.reversedArray(), gold))
        val tied = intArrayOf(green, purple, green, purple, gold)
        assertEquals(green, ParityGates.background(tied, gold))
        assertEquals(green, ParityGates.background(tied.reversedArray(), gold))
    }

    @Test fun aSecondRankedSunDoesNotExcludeAnotherShadeOfSky() {
        // b595-2, full-cover mini player. The sun outranks every other shade of sky.
        val sky = 0xff563446.toInt()
        val field = IntArray(100) {
            when (it) {
                in 0..39 -> sky
                in 40..69 -> 0xffae9152.toInt()
                in 70..89 -> 0xff482e4d.toInt()
                else -> 0xffffffff.toInt()
            }
        }
        assertEquals(0xff4f3149.toInt(), ParityGates.background(field, 0xffffffff.toInt()))
    }

    @Test fun allThreeShadesContributeWhenTheDominantShadeChanges() {
        fun field(first: Int, second: Int) = IntArray(100) {
            when (it) {
                in 0..39 -> first
                in 40..69 -> second
                in 70..89 -> 0xff332259.toInt()
                else -> gold
            }
        }
        assertEquals(0xff33225c.toInt(), ParityGates.background(field(purple, violet), gold))
        assertEquals(0xff33225c.toInt(), ParityGates.background(field(violet, purple), gold))
    }

    @Test fun poolingOnLightAndColoredFieldsStillDetectsAThickerStroke() {
        fun checkStroke(a: Int, b: Int, ink: Int, expected: Int) {
            fun stroke(rows: Int) = IntArray(100) { if (it < 48) a else if (it < 100 - rows * 10) b else ink }
            fun weight(rows: Int) = requireNotNull(
                ParityGates.inkProfile(stroke(rows), 10, 10, intArrayOf(0, 0, 10, 10), ink)
            ).weight
            assertEquals(expected, ParityGates.background(stroke(1), ink))
            assertTrue(weight(2) / weight(1) - 1 > DeviceParityReportTest.weightTolerance("Artist"))
        }
        checkStroke(purple, violet, gold, 0xff33225d.toInt())
        checkStroke(0xfffafafa.toInt(), 0xffe8e8e8.toInt(), 0xff212121.toInt(), 0xfff1f1f1.toInt())
    }

    // Four 16-pixel stems with antialiased sides. Only the background areas swap.
    private fun checkShadeSwap(a: Int, b: Int, accent: Int, ink: Int, edge: Int) {
        fun weight(first: Int, second: Int, heavier: Boolean): Double {
            var backgroundPixel = 0
            val pixels = IntArray(60 * 20) { i ->
                val x = i % 60
                if (i / 60 in 2..17 && x in 13..45 && x % 10 in 3..5) {
                    if (x % 10 == 4 || (heavier && x % 10 == 5)) ink else edge
                } else when (backgroundPixel++) {
                    in 0..455 -> first
                    in 456..791 -> accent
                    else -> second
                }
            }
            return requireNotNull(ParityGates.inkProfile(pixels, 60, 20, intArrayOf(0, 0, 60, 20), ink)).weight
        }
        val original = weight(a, b, false)
        val same = weight(b, a, false) / original
        val thicker = weight(b, a, true) / original
        assertEquals("same stems, thicker ratio $thicker", 1.0, same, 0.01)
        assertTrue("thicker ratio $thicker", thicker - 1 > DeviceParityReportTest.weightTolerance("Artist"))
    }

    // Four stems and 302 accent pixels stay put. Split the remaining 506 between two
    // shades, even where the accent overtakes both. A faint left edge can join the tint.
    private fun checkTintSweep(paper: Int, accent: Int, ink: Int, edge: Int, tint: Int) {
        fun weight(count: Int, faint: Boolean, thicker: Boolean): Double {
            var backgroundPixel = 0
            val px = IntArray(50 * 20) { i ->
                val x = i % 50
                if (i / 50 in 2..17 && x in 3..35 && x % 10 in 3..5) {
                    when (x % 10) {
                        3 -> if (faint) tint else edge
                        4 -> ink
                        else -> if (thicker) ink else edge
                    }
                } else when (backgroundPixel++) {
                    in 0 until count -> tint
                    in count until 506 -> paper
                    else -> accent
                }
            }
            return requireNotNull(ParityGates.inkProfile(px, 50, 20, intArrayOf(0, 0, 50, 20), ink)).weight
        }
        val tolerance = DeviceParityReportTest.weightTolerance("Artist")
        for (faint in listOf(false, true)) {
            val base = weight(0, faint, false)
            for (count in 0..252) {
                val where = "tint ${tint.toUInt().toString(16)} count $count faint $faint"
                assertEquals(where, 1.0, weight(count, faint, false) / base, 0.03)
                assertTrue(where, weight(count, faint, true) / base - 1 > tolerance)
            }
        }
    }

    @Test fun lightTintsPreserveStemsAndExposeOneExtraPixel() {
        for (tint in listOf(0xffe8e0e0, 0xffffd9d4, 0xffe8e8e8)) {
            checkTintSweep(0xfffafafa.toInt(), 0xff4a90d9.toInt(), 0xff212121.toInt(), 0xff888888.toInt(), tint.toInt())
        }
    }

    @Test fun darkTintsPreserveStemsAndExposeOneExtraPixel() {
        for (tint in listOf(violet, 0xff4c3a72.toInt(), 0xff483573.toInt())) {
            checkTintSweep(purple, 0xff104d10.toInt(), gold, 0xff977669.toInt(), tint)
        }
    }

    @Test fun skyShadesCanTradePlacesAroundASecondRankedSun() =
        checkShadeSwap(0xff563446.toInt(), 0xff624056.toInt(), 0xffae9152.toInt(), 0xffffffff.toInt(), 0xffb0a0a8.toInt())

    @Test fun lightShadesCanTradePlacesAroundABlueBand() =
        checkShadeSwap(0xfffafafa.toInt(), 0xffe8e8e8.toInt(), 0xff4a90d9.toInt(), 0xff222222.toInt(), 0xff888888.toInt())

    @Test fun threeShadesUnderTheArtistStillExposeOnePixelOfExtraInk() =
        checkShadeSwap(purple, violet, 0xff332259.toInt(), gold, 0xff977669.toInt())

    @Test fun greenShadesUnderWhiteStemsStillExposeOnePixelOfExtraInk() =
        checkShadeSwap(0xff154824.toInt(), 0xff1b5030.toInt(), 0xff823941.toInt(), 0xffffffff.toInt(), 0xff91aa95.toInt())
}
