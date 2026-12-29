/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceTextColorTest {
    private val grey = 0xffaaaaaa.toInt()
    private val paper = 0xff202020.toInt()

    private fun digits(scale: Float, ink: Int, reported: Int, bg: Int = paper, faded: Boolean = false): DeviceTextColor.Result {
        val w = (12 * scale).roundToInt()
        val h = (11 * scale).roundToInt()
        fun run(c: Int) = ParityGates.Run("74", "74", 1, intArrayOf(0, 0, w, h), 10.6, 400, c)
        fun side(c: Int, ground: Int) = CutInk.Side(IntArray(w * h) {
            val x = (it % w / scale).toInt()
            val y = (it / w / scale).toInt()
            if (y in 2..8 && (x == 4 || x == 9 || y == 2 && x in 1..3 || y == 6 && x in 6..10)) c else ground
        }, w, h, 0, 0)
        val pair = ParityGates.TextPair(run(grey).copy(faded = faded), run(reported), emptyList())
        return DeviceTextColor.check(listOf(pair), side(grey, paper), side(ink, bg))
    }

    @Test
    fun smallDigitsInAnotherColorFailEvenWithAStaleDump() {
        for (d in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
            for (ink in listOf(0x286eb8, 0xd04030, 0x464646, 0x3caa50, 0x202020)) {
                val actual = ink or (0xff shl 24)
                for (reported in listOf(actual, grey)) {
                    val got = digits(d, actual, reported)
                    assertTrue("density $d, ink $ink, reported $reported", got.problems.singleOrNull()?.contains("74") == true)
                }
            }
        }
    }

    @Test
    fun thePictureDecidesWhenPaintAndReportedTintDiffer() {
        val got = digits(1.5f, grey, -1)
        assertEquals(1, got.checked)
        assertTrue(got.problems.isEmpty())
        assertEquals(0, digits(1.5f, grey, grey, -1).checked)
    }

    @Test
    fun fadedTextCountsOnlyWhenTheInkCanBeCompared() {
        val got = digits(1.5f, -1, grey, faded = true)
        assertEquals(1, got.faded)
        assertEquals(1, got.problems.size)
        assertEquals(0, digits(1.5f, grey, grey, -1, faded = true).faded)
    }

    @Test
    fun theColorOfAJoinedLineIsJudgedByItsPixels() {
        val paperBox = intArrayOf(0, 0, 24, 12)
        val line = ParityGates.Run("On 42%", "On 42%", 1, paperBox, 12.0, 400, grey)
        fun piece(s: String, x: Int) = line.copy(text = s, visible = s, box = intArrayOf(x, 0, 10, 12))
        val web = listOf(piece("On", 0), piece("42%", 14))
        val lines = JoinedTexts.of(ParityGates.matchTexts(web, listOf(line)), web)
        fun side(c: Int) = CutInk.Side(IntArray(288) { if (it % 24 in 2..4 || it % 24 in 16..18) c else paper }, 24, 12, 0, 0)
        assertEquals(1, DeviceTextColor.check(lines.pairs, side(grey), side(-65536)).problems.size)
    }
}
