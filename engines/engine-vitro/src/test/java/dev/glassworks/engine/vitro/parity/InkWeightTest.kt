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
    private fun artist(side: String, thicken: Boolean = false): ParityGates.Profile {
        val image = ImageIO.read(requireNotNull(javaClass.getResource("artist-$side.png")))
        val w = image.width
        val h = image.height
        val px = image.getRGB(0, 0, w, h, null, 0, w)
        val color = 0xfff6ca75.toInt()
        if (thicken) {
            for (i in px.lastIndex downTo 1) if (i % w != 0 && px[i - 1] == color) px[i] = color
        }
        return requireNotNull(ParityGates.inkProfile(px, w, h, intArrayOf(0, 0, w, h), color))
    }

    @Test fun artistOverTwoBackgroundShadesHasTheSameWeight() {
        val web = artist("web")
        val vitro = artist("vitro")
        assertEquals(169, web.width)
        assertEquals(web.width, vitro.width)
        val tolerance = DeviceParityReportTest.weightTolerance("The Placeholder …")
        assertTrue(artist("vitro", thicken = true).weight / web.weight - 1 > tolerance)
        assertEquals(1.0, vitro.weight / web.weight, tolerance)
    }

    @Test fun aForegroundRunnerUpDoesNotContributeToTheBackground() {
        val bg = 0xff222222.toInt()
        val fg = 0xffeeeeee.toInt()
        val px = intArrayOf(bg, bg, bg, bg, fg, fg, fg, 0xff999999.toInt(), 0xff666666.toInt())
        assertEquals(bg, ParityGates.background(px, fg))
    }
}
