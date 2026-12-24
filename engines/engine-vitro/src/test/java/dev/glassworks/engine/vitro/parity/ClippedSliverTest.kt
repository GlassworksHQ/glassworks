/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A card's score can't hang on where its screen puts it. A w150 logbook cuts its last entry at the card's bottom edge,
 * and one device row of that entry's time shows: its glyphs' tops. No run reads it (every character's middle is past
 * the clip), so the shape gate scored it. HA's GeckoView draws that row or drops it by where WebRender's 1024 x 512 px
 * picture tiles cut the card: on CI the same card scored SSIM 0.86 at x 45 and 0.28 at x 828, where the row was
 * dropped from screen x 1024 on, with both engines' cards unchanged (`w150/t-logbook-unavailable-to-available`, runs
 * 47540872414 and 47549894283). The probe now reports what shows of such characters (`textMasks`, lib/devicepage.mjs),
 * and the report leaves it out of the ink and shape gates as it does every text box
 * ([DeviceParityReportTest.textMasks]).
 *
 * The crops here: 96 x 96 px at density 1.5 (a 16 CSS px square is 24 px), a dark card, a label the dump reads
 * (masked as a run), a 1 px timeline line both sides draw, and the clipped row at y 80, which Vitro draws and HA, on
 * one side of a tile seam, doesn't.
 */
class ClippedSliverTest {
    private val w = 96
    private val h = 96
    private val density = 1.5f
    private val card = 0xFF1C1C1C.toInt()
    private val text = 0xFFE1E1E1.toInt()
    private val time = 0xFF9B9B9B.toInt()

    /** The run the dump reads: a label at the top, masked like every text box. */
    private val label = intArrayOf(10, 6, 60, 18)

    private fun crop(sliver: Boolean) = IntArray(w * h) { i ->
        val x = i % w; val y = i / w
        when {
            y in 8 until 22 && x in 12 until 68 && (x / 3) % 2 == 0 -> text
            // The timeline: a 1 px line both engines draw, a shape the gate still judges.
            x == 20 && y in 30 until 76 -> time
            // The clipped entry's top row: the tops of "12:06:00 AM", in pieces.
            sliver && y == 80 && x in 40 until 90 && (x / 4) % 3 != 0 -> time
            else -> card
        }
    }

    /** The web dump's `textMasks`, CSS px in the viewport: the clipped row (slot 0), and another card's (slot 1). */
    private val dump = JSONObject().put(
        "textMasks",
        JSONArray()
            .put(JSONObject().put("slot", 0).put("box", JSONObject().put("x", 26.4).put("y", 53.4).put("w", 34.0).put("h", 0.6)))
            .put(JSONObject().put("slot", 1).put("box", JSONObject().put("x", 0.0).put("y", 0.0).put("w", 10.0).put("h", 10.0))),
    )

    @Test
    fun masksAreTheSlotsOwnInWholePixels() {
        val masks = DeviceParityReportTest.textMasks(dump, 0, density.toDouble(), 0, 0)
        // 26.4..60.4 x 53.4..54.0 CSS px is 39.6..90.6 x 80.1..81.0 px: widened to the pixels it touches.
        assertEquals(listOf(listOf(39, 80, 52, 1)), masks.map { it.toList() })
        // The view's offset moves it; another slot's mask and a dump without any give none.
        assertEquals(listOf(listOf(42, 87, 52, 1)), DeviceParityReportTest.textMasks(dump, 0, density.toDouble(), 3, 7).map { it.toList() })
        assertEquals(emptyList<List<Int>>(), DeviceParityReportTest.textMasks(dump, 2, density.toDouble(), 0, 0).map { it.toList() })
        assertEquals(emptyList<List<Int>>(), DeviceParityReportTest.textMasks(JSONObject(), 0, density.toDouble(), 0, 0))
    }

    @Test
    fun aClippedRowOneSideDropsDoesNotDecideTheShape() {
        val vitro = crop(sliver = true)
        val haDrew = crop(sliver = true)
        val haDropped = crop(sliver = false)
        val runs = listOf(label)
        // Before: with the runs alone masked, the card passed where HA drew the row and failed where it dropped it.
        val drewBefore = ParityGates.worstSsim(haDrew, vitro, w, h, density, runs).ssim
        val droppedBefore = ParityGates.worstSsim(haDropped, vitro, w, h, density, runs).ssim
        assertTrue("drew: $drewBefore", drewBefore >= ParityGates.MIN_SSIM)
        assertTrue("dropped: $droppedBefore", droppedBefore < ParityGates.MIN_SSIM)
        // With the probe's mask: one score wherever the screen put the card, and a passing one.
        val masked = runs + DeviceParityReportTest.textMasks(dump, 0, density.toDouble(), 0, 0)
        val drew = ParityGates.worstSsim(haDrew, vitro, w, h, density, masked)
        val dropped = ParityGates.worstSsim(haDropped, vitro, w, h, density, masked)
        assertEquals(drew.ssim, dropped.ssim, 0.0)
        assertTrue("masked: ${dropped.ssim}", dropped.ssim >= ParityGates.MIN_SSIM)
        // The timeline is still judged: Vitro without it fails the shape gate, mask or no mask.
        val noLine = vitro.copyOf().also { px -> for (y in 30 until 76) px[y * w + 20] = card }
        assertTrue(ParityGates.worstSsim(haDrew, noLine, w, h, density, masked).ssim < ParityGates.MIN_SSIM)
    }
}
