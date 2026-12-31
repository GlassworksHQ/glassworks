/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class FlatAreaTest {
    private val dark = 0xff111111.toInt()
    private val wrong = 0xff1c1c1c.toInt()

    private fun screen(w: Int, h: Int, color: Int, slot: IntArray = intArrayOf(0, 0, w, h)) =
        FlatArea.Screen(IntArray(w * h) { color }, w, h, slot)

    @Test
    fun aWholeDarkListFailsAtEveryDensityButASmallPatchDoesNot() {
        for (density in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
            val step = (8 * density).roundToInt()
            fun measure(n: Int) = FlatArea.worst(screen(step * n, step * n, dark), screen(step * n, step * n, wrong), density, emptyList(), 0)
            assertNull(measure(3))
            assertEquals(0.041668, measure(4)!!.score, 0.000001)
            assertTrue(measure(5)!!.score > ParityGates.MAX_REGION)
            assertEquals(0.083336, measure(8)!!.score, 0.000001)
            assertEquals(measure(8)!!.score, measure(16)!!.score, 0.0)
        }
    }

    @Test
    fun fortyCssPixelsStillHoldFiveTilesAt213Dpi() {
        val density = 213f / 160
        val side = (40 * density).roundToInt()
        val fill = FlatArea.worst(screen(side, side, dark), screen(side, side, wrong), density, emptyList(), 0)!!
        assertEquals(25, fill.tiles)
        assertTrue(fill.score > ParityGates.MAX_REGION)
    }

    @Test
    fun aSingleMaskedPixelOrNonuniformTileSplitsTheSurface() {
        val web = screen(8 * 31, 8, dark)
        val vitro = screen(8 * 31, 8, wrong)
        val x = 15 * 8
        assertEquals(31, FlatArea.worst(web, vitro, 1f, emptyList(), 8)!!.tiles)
        assertNull(FlatArea.worst(web, vitro, 1f, listOf(intArrayOf(x + 8, 8, 1, 1)), 8))
        vitro.pixels[x + 1] = dark
        assertNull(FlatArea.worst(web, vitro, 1f, emptyList(), 8))
    }

    @Test
    fun theSlotIntersectionExcludesNeighborsAndOffscreenPixels() {
        val web = screen(128, 64, dark)
        for (slot in listOf(intArrayOf(64, 0, 8, 64), intArrayOf(120, 0, 64, 64), intArrayOf(-56, 0, 64, 64))) {
            assertNull(FlatArea.worst(web, screen(128, 64, wrong, slot), 1f, emptyList(), 0))
        }
    }

    @Test
    fun diagonalTilesAndDifferentColorPairsNeverCombine() {
        val web = screen(64, 64, dark)
        val vitro = screen(64, 64, wrong)
        for (i in vitro.pixels.indices) {
            if ((i / 64 / 8 + i % 64 / 8) % 2 == 0) vitro.pixels[i] = -1
        }
        assertNull(FlatArea.worst(web, vitro, 1f, emptyList(), 0))
    }
}
