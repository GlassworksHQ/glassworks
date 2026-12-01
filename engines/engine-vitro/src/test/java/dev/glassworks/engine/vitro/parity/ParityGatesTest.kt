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

    /** A web run on one line, in screen px (the device run's: run 46671479930, `w150/s-alert-base`, at 1.5x). */
    private fun at(visible: String, x: Int, w: Int, y: Int = 803, h: Int = 22, lines: Int = 1) =
        ParityGates.Run(visible, visible.removeSuffix("…"), lines, intArrayOf(x, y, w, h), 12.0, 400)

    @Test
    fun aLineOneEllipsisCutsAcrossHasNodesMatchesVitrosOneRun() {
        // HA's alert card at 150 px: "Open ·", ha-relative-time and its area in one nowrap span, cut once at its end.
        val web = listOf(at("Back Door", 1434, 98, y = 774, h = 26), at("Open", 1434, 44), at("·", 1483, 5), at("5 min.…", 1493, 65))
        val vitro = listOf(at("Back Door", 1434, 99, y = 775, h = 24), at("Open · 5 min.…", 1434, 126, y = 804, h = 21))
        val pairs = ParityGates.matchTexts(web, vitro)
        assertTrue(pairs.toString(), pairs.all { it.problems.isEmpty() })
        assertEquals(4, pairs.size)
        assertEquals(listOf("Open · 5 min.…"), pairs.drop(1).map { it.vitro?.visible }.distinct())
        // The cut elsewhere still differs, and so does a part the web shows on another line.
        val elsewhere = ParityGates.matchTexts(web, listOf(vitro[0], at("Open · 5 mi…", 1434, 120, y = 804, h = 21)))
        assertTrue(elsewhere.toString(), elsewhere.any { p -> p.problems.any { it.startsWith("cut differently") || it.startsWith("not in Vitro") } })
        val twoLines = listOf(web[0], at("Open", 1434, 44), at("·", 1483, 5), at("5 min.…", 1434, 65, y = 840))
        assertTrue(ParityGates.matchTexts(twoLines, vitro).any { it.problems.isNotEmpty() })
        // No gap between two nodes is no space: "21" and "°…" are "21°…", not "21 °…".
        val glued = listOf(at("21", 0, 20), at("°…", 20, 14))
        assertTrue(ParityGates.matchTexts(glued, listOf(at("21°…", 0, 34))).all { it.problems.isEmpty() })
        assertTrue(ParityGates.matchTexts(glued, listOf(at("21 °…", 0, 38))).any { it.problems.isNotEmpty() })
        // A Vitro run on more lines, or one without an ellipsis, isn't this: the other checks judge it as before.
        assertTrue(ParityGates.matchTexts(web, listOf(vitro[0], vitro[1].copy(lines = 2))).any { it.problems.isNotEmpty() })
    }

    @Test
    fun exactMatchesAreReservedBeforePartialOnes() {
        // "Light" comes first and sits inside "Hall Light": the exact pair is "Hall Light"'s, and "Light" has no run left.
        val pairs = ParityGates.matchTexts(listOf(run("Light"), run("Hall Light")), listOf(run("Hall Light")))
        assertEquals(2, pairs.size)
        assertEquals("not in Vitro: “Light”", pairs[0].problems.single())
        assertTrue(pairs[1].problems.toString(), pairs[1].problems.isEmpty())
        assertEquals("Hall Light", pairs[1].vitro?.visible)
        // In the other order nothing changes, and a partial match still takes what no exact match wants.
        val other = ParityGates.matchTexts(listOf(run("Hall Light"), run("Light")), listOf(run("Hall Light"), run("Light · On")))
        assertTrue(other.toString(), other.all { it.problems.isEmpty() || it.problems.single().startsWith(ParityGates.EXTRA) })
        assertEquals("Light · On", other[1].vitro?.visible)
        assertEquals(ParityGates.EXTRA + "“· On”", other.last().problems.single())
    }

    @Test
    fun anExtraRunKeepsItsMatchedPartMasked() {
        // Web "35 minutes ago" inside Vitro's "On · 35 minutes ago" (19 characters, 190 px: 10 px each).
        val v = ParityGates.Run("On · 35 minutes ago", "On · 35 minutes ago", 1, intArrayOf(100, 40, 190, 20), 14.0, 400)
        val extra = ParityGates.matchTexts(listOf(run("35 minutes ago")), listOf(v)).single { it.problems.singleOrNull()?.startsWith(ParityGates.EXTRA) == true }
        assertEquals(listOf(0..1, 3..3), extra.extra)
        val boxes = ParityGates.matchedBoxes(v, extra.extra)
        // The matched characters 5..18, half a character wider on the left (the box's right edge stops it there).
        assertEquals(1, boxes.size)
        assertEquals(listOf(145, 40, 145, 20), boxes.single().toList())
        // A run with nothing extra keeps its whole box; one with nothing matched has none.
        assertEquals(listOf(100, 40, 190, 20), ParityGates.matchedBoxes(v, emptyList()).single().toList())
        val none = ParityGates.matchTexts(listOf(run("Kitchen")), listOf(v)).single { it.problems.singleOrNull()?.startsWith(ParityGates.EXTRA) == true }
        assertEquals(emptyList<IntArray>(), ParityGates.matchedBoxes(v, none.extra))
        // Extra text between two matched parts: two parts. On more lines the whole box stays masked.
        val mid = ParityGates.Run("Desk Lamp on Kitchen", "Desk Lamp on Kitchen", 1, intArrayOf(0, 0, 200, 20), 14.0, 400)
        val midExtra = ParityGates.matchTexts(listOf(run("Desk Lamp"), run("Kitchen")), listOf(mid)).last().extra
        assertEquals(listOf(10..11), midExtra)
        assertEquals(listOf(listOf(0, 0, 95, 20), listOf(125, 0, 75, 20)), ParityGates.matchedBoxes(mid, midExtra).map { it.toList() })
        assertEquals(listOf(listOf(0, 0, 200, 20)), ParityGates.matchedBoxes(mid.copy(lines = 2), midExtra).map { it.toList() })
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
