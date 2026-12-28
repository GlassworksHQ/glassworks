/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.junit.Assert.assertEquals
import org.junit.Test

/** The numbers are from the full draw of 2026-12-28, whose clocks and calendars were drawn the same and failed. */
class CutInkTest {
    private val ground = 0xff1c1c1c.toInt()
    private val ink = 0xffe1e1e1.toInt()

    /** A card at ([x], [y]) of a screenshot, with a stroke [wide] px wide in the card's rows [rows]. */
    private fun side(rows: IntRange, wide: Int = 2, left: Int = 20, x: Int = 0, y: Int = 0): CutInk.Side {
        val px = IntArray(W * H) { ground }
        for (r in rows) for (c in left until left + wide) px[(y + r) * W + x + c] = ink
        return CutInk.Side(px, W, H, x, y)
    }

    private fun run(y: Int, h: Int, cut: Boolean = false, top: Double = 0.0, bottom: Double = 0.0, x: Int = 10) =
        ParityGates.Run("10", "10", 1, intArrayOf(x, y, 30, h), 24.0, 400, color = ink, cut = cut, cutTop = top, cutBottom = bottom)

    private fun problems(web: ParityGates.Run, vitro: ParityGates.Run, a: CutInk.Side, b: CutInk.Side) =
        ParityGates.cutProblems(listOf(ParityGates.TextPair(web, vitro, emptyList()))) { CutInk.rows(it, a, b) }

    @Test fun aCutThroughTheEmptyPartOfATallerBoxIsNoDifference() {
        // A clock's digits: Vitro's box is the taller one, and its line cuts 19 px of nothing.
        assertEquals(emptyList<String>(), problems(run(88, 76), run(69, 114, cut = true, top = 19.0, bottom = 18.0), side(100..150), side(100..150)))
        // A weekday in Persian: Home Assistant's box is.
        assertEquals(emptyList<String>(), problems(run(96, 27, cut = true, top = 0.8, bottom = 3.8), run(99, 18), side(101..114), side(101..114)))
        // The same boxes and amounts with letters in the cut part.
        assertEquals(1, problems(run(88, 76), run(69, 114, cut = true, top = 30.0), side(90..150), side(99..150)).size)
    }

    @Test fun aLineCutOnOneSideOnlyFailsWhicheverSideItIs() {
        // #4675: the header hides the top of a calendar's "7" in Home Assistant, and Vitro shows it whole.
        val cut = run(100, 26, cut = true, top = 6.0)
        assertEquals(
            "cut differently: “10” is cut at its top by 6.0 px on the web, 0.0 px in Vitro",
            problems(cut, run(100, 26), side(106..124), side(101..124)).single(),
        )
        assertEquals(1, problems(run(100, 26), run(100, 26, cut = true, bottom = 6.0), side(101..124), side(101..119)).size)
        // One px wide, as a thin letter is.
        assertEquals(1, problems(cut, run(100, 26), side(106..124, wide = 1), side(101..124, wide = 1)).size)
    }

    @Test fun oneMissingRowOrAColumnBesideItIsUnderTheLimit() {
        val a = run(99, 20, cut = true, bottom = 2.0)
        assertEquals(emptyList<String>(), problems(run(96, 27), a, side(101..117), side(101..116)))
        assertEquals(emptyList<String>(), problems(run(100, 26), run(100, 26, cut = true, top = 6.0), side(101..124), side(101..124, left = 21)))
    }

    @Test fun theEdgeOfAShapeUnderTheTextIsNoLetter() {
        // A badge's "%" in white on a red pill over a dark card: whole on both sides, and the pill ends 3 rows lower in Vitro.
        fun badge(end: Int, letters: IntRange = 103..114): CutInk.Side {
            val px = IntArray(W * H) { 0xff1e252d.toInt() }
            for (r in 90..end) for (c in 0 until 60) px[r * W + c] = 0xffdb4437.toInt()
            for (r in letters) for (c in 20..23) px[r * W + c] = 0xffffffff.toInt()
            return CutInk.Side(px, W, H, 0, 0)
        }
        fun white(cut: Boolean, bottom: Double) =
            ParityGates.Run("%", "%", 1, intArrayOf(16, 100, 12, 20), 10.5, 500, color = 0xffffffff.toInt(), cut = cut, cutBottom = bottom)
        assertEquals(emptyList<String>(), problems(white(false, 0.0), white(true, 5.0), badge(115), badge(118)))
        // The same badge with the end of its letter gone.
        assertEquals(1, problems(white(false, 0.0), white(true, 9.0), badge(115), badge(118, letters = 103..110)).size)
    }

    @Test fun aWholeTextAPixelHigherIsntCut() {
        // The badge's "%" in the full draw: its box and its letters 1 px higher in Vitro, whose line ends 5 px early.
        val web = run(197, 19)
        assertEquals(emptyList<String>(), problems(web, run(195, 20, cut = true, bottom = 5.0), side(201..211), side(200..210)))
        // Higher and cut: the end of the letters is gone as well.
        assertEquals(1, problems(web, run(195, 20, cut = true, bottom = 7.0), side(201..211), side(200..207)).size)
        // Boxes in the same place don't move: a to-do row's title without its first two rows.
        assertEquals(1, problems(run(100, 26), run(100, 26, cut = true, top = 6.0), side(104..120), side(106..120)).size)
    }

    @Test fun darkLettersOnALightGroundCountToo() {
        fun light(rows: IntRange): CutInk.Side {
            val px = IntArray(W * H) { 0xfffafafa.toInt() }
            for (r in rows) for (c in 20..21) px[r * W + c] = 0xff141414.toInt()
            return CutInk.Side(px, W, H, 0, 0)
        }
        fun dark(cut: Boolean, top: Double) =
            ParityGates.Run("10", "10", 1, intArrayOf(10, 100, 30, 26), 24.0, 400, color = 0xff141414.toInt(), cut = cut, cutTop = top)
        assertEquals(1, problems(dark(false, 0.0), dark(true, 6.0), light(101..124), light(106..124)).size)
        assertEquals(emptyList<String>(), problems(dark(false, 0.0), dark(true, 6.0), light(107..124), light(107..124)))
    }

    @Test fun theCardsAreLinedUpByTheirCorners() {
        val web = side(106..124, x = 0, y = 0)
        val vitro = side(106..124, x = 7, y = 11)
        val same = run(111, 26, cut = true, top = 6.0, x = 17)
        assertEquals(emptyList<String>(), problems(run(100, 26), same, web, vitro))
        assertEquals(1, problems(run(100, 26, cut = true, top = 6.0), run(111, 26, x = 17), web, side(101..124, x = 7, y = 11)).size)
    }

    @Test fun aTextWithoutABoxIsJudgedByItsAmountsAlone() {
        val boxless = ParityGates.Run("10", "10", 1, null, 24.0, 400)
        assertEquals(1, problems(run(100, 26, cut = true, top = 6.0), boxless, side(106..124), side(106..124)).size)
    }

    private companion object {
        const val W = 80
        const val H = 220
    }
}
