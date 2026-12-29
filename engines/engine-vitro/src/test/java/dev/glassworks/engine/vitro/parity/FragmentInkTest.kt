/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FragmentInkTest {
    private fun side(x: Int, first: Int = -1, second: Int = -1): CutInk.Side {
        val px = IntArray(80 * 26) { -0x1000000 }
        for (y in 6..19) {
            px[80 * y + x] = first
            px[80 * y + x + 1] = second
        }
        return CutInk.Side(px, 80, 26, 0, 0)
    }

    private fun run(s: String, x: Int, w: Int) =
        ParityGates.Run(s, s, 1, intArrayOf(x, 0, w, 26), 14.0, 400, -1)

    @Test
    fun theSameStrokeCanFallAcrossTwoColumnsDifferentlyButCannotBeRecolored() {
        val pair = ParityGates.TextPair(run("|", 14, 4), run("11 |", 0, 18), emptyList())
        fun measure(second: Int) = FragmentInk.measure(
            listOf(pair), side(15, 0xff5e5e5e.toInt(), 0xff666666.toInt()), side(15, 0xff474747.toInt(), second), 1.5f,
        )
        val still = measure(0xff797979.toInt())
        assertEquals(1, still.checked)
        assertTrue(still.problems.isEmpty())
        assertTrue(measure(0xff79ff79.toInt()).problems.isNotEmpty())
    }

    @Test
    fun centeredCutsPreserveTheCommonPrefixOnTheReadingSide() {
        for ((long, short, x) in listOf(Triple("Kit…", "Ki…", 20), Triple("מטב…", "מט…", 50))) {
            val pair = ParityGates.TextPair(run(long, 10, 50), run(short, 15, 40), emptyList())
            val shift = if (x == 20) 5 else -5
            val result = FragmentInk.measure(listOf(pair), side(x), side(x + shift), 1f)
            assertEquals(1, result.checked)
            assertTrue(result.problems.isEmpty())
            assertTrue(FragmentInk.measure(listOf(pair), side(x), side(x + shift + 4), 1f).problems.isNotEmpty())
        }
    }

    @Test
    fun noBoxOrNoSharedPrefixIsNotCountedAsMeasured() {
        val run = run("A…", 0, 10)
        val pairs = listOf(run.copy(box = null), run.copy(visible = "…")).map { ParityGates.TextPair(run, it, emptyList()) }
        assertEquals(0, FragmentInk.measure(pairs, side(5), side(5), 1f).checked)
    }

    @Test
    fun aSinglePieceOfALongerLineCanMoveGrowThickenOrChangeColor() {
        for (scale in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
            fun px(v: Int) = (v * scale).roundToInt()
            val w = px(100)
            val h = px(40)
            fun run(s: String, left: Int, width: Int) =
                ParityGates.Run(s, s, 1, intArrayOf(px(left), px(8), px(width), px(20)), 14.0, 400, -1)
            val pair = ParityGates.TextPair(run("On", 40, 24), run("Hall On", 0, 68), emptyList())
            fun side(dx: Int = 0, dy: Int = 0, size: Int = 0, bold: Int = 0, ink: Int = -1): CutInk.Side {
                val pixels = IntArray(w * h) { -0x1000000 }
                for (x in listOf(43, 50, 57)) {
                    for (j in px(12 + dy) until px(24 + dy + size)) for (i in px(x + dx) until px(x + dx + 2 + bold)) pixels[j * w + i] = ink
                }
                return CutInk.Side(pixels, w, h, 0, 0)
            }
            val web = side()
            val same = FragmentInk.measure(listOf(pair), web, side(), scale)
            assertEquals(1, same.checked)
            assertTrue(same.problems.isEmpty())
            for ((index, fault) in listOf(side(dx = 6), side(dy = 4), side(size = 4), side(bold = 1), side(ink = -65536)).withIndex()) {
                val result = FragmentInk.measure(listOf(pair), web, fault, scale).problems
                assertTrue("density $scale, fault $index, result $result", result.isNotEmpty())
            }
        }
    }
}
