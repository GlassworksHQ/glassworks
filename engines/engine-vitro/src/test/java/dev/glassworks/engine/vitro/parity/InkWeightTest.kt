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
}
