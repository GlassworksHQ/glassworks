/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The strict gates on made-up pixels and runs: no Android, no device. */
class ParityGatesTest {
    private val black = 0xff000000.toInt()
    private val white = 0xffffffff.toInt()

    /** [w] x [h] black, with white columns [x0, x1) on rows [y0, y1). */
    private fun bars(w: Int, h: Int, x0: Int, x1: Int, y0: Int = 2, y1: Int = h - 2) =
        IntArray(w * h) { i -> if (i % w in x0 until x1 && i / w in y0 until y1) white else black }

    @Test
    fun inkShareCountsOnlyTheInk() {
        val a = bars(100, 10, 10, 20)
        val b = bars(100, 10, 10, 20)
        val differs = BooleanArray(1000)
        // Two of the 60 ink samples differ: 1/30 of the ink, 0.2% of the crop.
        differs[2 * 100 + 10] = true; differs[3 * 100 + 10] = true
        val ink = ParityGates.inkShare(a, b, differs)
        assertEquals(60, ink.ink)
        assertEquals(2.0 / 60, ink.share, 1e-9)
        // The union: ink on either side counts.
        assertEquals(120, ParityGates.inkShare(a, bars(100, 10, 30, 40), BooleanArray(1000)).ink)
    }

    @Test
    fun weightIsInkPerColumnAndWidthIsItsExtent() {
        val thin = ParityGates.inkProfile(bars(40, 10, 5, 15), 40, 10, intArrayOf(0, 0, 40, 10))!!
        val wide = ParityGates.inkProfile(bars(40, 10, 5, 20), 40, 10, intArrayOf(0, 0, 40, 10))!!
        assertEquals(10, thin.width)
        assertEquals(15, wide.width)
        // Solid bars: the same ink per column, whatever the width.
        assertEquals(thin.weight, wide.weight, 1e-9)
        val heavier = ParityGates.inkProfile(bars(40, 10, 5, 15, y0 = 1, y1 = 9), 40, 10, intArrayOf(0, 0, 40, 10))!!
        assertTrue(heavier.weight > thin.weight)
        assertNull(ParityGates.inkProfile(bars(40, 10, 5, 15), 40, 10, intArrayOf(50, 0, 10, 10)))
    }

    private fun run(visible: String, text: String = visible.removeSuffix("…"), lines: Int = 1) =
        ParityGates.Run(visible, text, lines, null, 14.0, 400)

    @Test
    fun visibleTextMustMatchExactly() {
        val same = ParityGates.matchTexts(listOf(run("Desk Lamp")), listOf(run("Desk Lamp")))
        assertTrue(same.single().problems.isEmpty())
        // HA's node inside one Vitro view: found, and what's left of the view ("On") is text the web doesn't show.
        val merged = ParityGates.matchTexts(listOf(run("35 minutes ago")), listOf(run("On · 35 minutes ago")))
        assertTrue(merged.first().problems.isEmpty())
        assertTrue(merged.last().problems.single().startsWith(ParityGates.EXTRA))
        // The ellipsis elsewhere (the reported case).
        val cut = ParityGates.matchTexts(listOf(run("10:20 A…", "10:20 AM")), listOf(run("10:20 …", "10:20 AM"))).single()
        assertTrue(cut.problems.single(), cut.problems.single().startsWith("cut differently"))
        // Another line count.
        val lines = ParityGates.matchTexts(listOf(run("Living room", lines = 1)), listOf(run("Living room", lines = 2))).single()
        assertTrue(lines.problems.single().contains("line"))
        assertTrue(ParityGates.matchTexts(listOf(run("Kitchen")), listOf(run("Hall"))).first().problems.single().startsWith("not in Vitro"))
        // HA's "21" and "°" as two nodes, Vitro's "21°C" as one run; a dial's value only in its description.
        assertTrue(ParityGates.matchTexts(listOf(run("21"), run("°")), listOf(run("21°C"))).all { it.problems.isEmpty() })
        assertTrue(ParityGates.matchTexts(listOf(run("Heating")), emptyList(), listOf("Thermostat, Heating, 21 °C")).single().problems.isEmpty())
        // One Vitro run never stands for two identical web runs, and what no web run claims is extra.
        val twice = ParityGates.matchTexts(listOf(run("Desk Lamp"), run("Desk Lamp")), listOf(run("Desk Lamp")))
        assertTrue(twice[0].problems.isEmpty())
        assertTrue(twice[1].problems.single().startsWith("not in Vitro"))
        val extra = ParityGates.matchTexts(listOf(run("Kitchen")), listOf(run("Kitchen"), run("On · 35 minutes ago")))
        assertTrue(extra.any { it.problems.singleOrNull()?.startsWith(ParityGates.EXTRA) == true })
        // Split nodes still match one merged run, each in its own place.
        assertTrue(ParityGates.matchTexts(listOf(run("On"), run("35 minutes ago")), listOf(run("On · 35 minutes ago"))).all { it.problems.isEmpty() })
    }

    @Test
    fun shapeSeesAMovedStroke() {
        val a = bars(64, 64, 20, 24, 8, 56)
        assertEquals(1.0, ParityGates.worstSsim(a, a.copyOf(), 64, 64, 2f).ssim, 1e-6)
        // A bar 12 px (6 CSS px) away: beyond the 2 CSS px shift.
        assertTrue(ParityGates.worstSsim(a, bars(64, 64, 32, 36, 8, 56), 64, 64, 2f).ssim < ParityGates.MIN_SSIM)
        // 1 CSS px away: within it.
        assertTrue(ParityGates.worstSsim(a, bars(64, 64, 22, 26, 8, 56), 64, 64, 2f).ssim > 0.95)
    }
}
