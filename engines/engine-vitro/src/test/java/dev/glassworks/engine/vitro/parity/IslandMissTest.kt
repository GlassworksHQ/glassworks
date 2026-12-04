/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.engine.vitro.device.IslandMiss
import dev.glassworks.engine.vitro.device.IslandMiss.Outcome.DRAWN
import dev.glassworks.engine.vitro.device.IslandMiss.Outcome.MISSED
import dev.glassworks.engine.vitro.device.IslandMiss.Outcome.UNSETTLED
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A device-parity screen whose islands the emulator didn't all draw (#1442): CI's log said `islands: 10 of 12 drawn, …`,
 * the capture was taken anyway, and the cards of the undrawn islands were judged. A card whose island the emulator never
 * put on the screen couldn't be compared; one whose page draws nothing stays unsettled as before; the rest are judged.
 *
 * The screen here has five island slots, each its own card:
 * - 0 drew;
 * - 1 is partly composited (pure black from a line to its bottom), though its page says it's done;
 * - 2 is one flat fill and its page has been done a while: a card that draws nothing, where HA's card shows more;
 * - 3 is one flat fill and its page never finished, where HA's card is that same flat fill;
 * - 4 is one flat fill and has no island page (a placeholder): its pixels decide.
 */
class IslandMissTest {
    private val undrawn = listOf(1, 2, 3, 4)
    private val pages = mapOf(0 to "i0", 1 to "i1", 2 to "i2", 3 to "i3")

    /** What the island wait found: pages i1 (it was in for a moment) and i2 done and flat for its empty-card wait. */
    private val drawsNothing = setOf("i1", "i2")

    private val missed = IslandMiss.missed(undrawn, partial = setOf(1), pageOf = { pages[it] }, drawsNothing = drawsNothing)

    /** Vitro's result as DeviceParityRun posts it: `undrawnIslands`, `missedIslands`, and the island wait's count. */
    private val vitro = JSONObject()
        .put("screen", JSONObject().put("w", 1440).put("h", 2400).put("density", 2.0))
        .put("undrawnIslands", JSONArray(undrawn))
        .put("missedIslands", JSONArray(missed))
        .put("islands", JSONObject().put("drawn", 10).put("total", 12).put("done", 12).put("outcome", "out of time").put("ms", 40_012))

    /** HA's card shows what Vitro's island does only for slot 3 (DeviceParityReportTest's same flat fill or black band). */
    private fun card(vararg slots: Int) = DeviceParityReportTest.islandOutcome(vitro, slots.toList(), slots.toList()) { wi, _, _ -> wi == 3 }

    @Test
    fun theRunMissesAPartlyCompositedIslandAndAFlatOneWithoutAPageThatDrawsNothing() {
        // 1: partly composited wins over its page's report. 2: a page that draws nothing. 3: its page never finished.
        // 4: no page, so nothing says it draws nothing.
        assertEquals(listOf(1, 3, 4), missed)
    }

    @Test
    fun aCardWhoseIslandNeverDrewCouldNotBeComparedAndTheDrawnOnesAreJudged() {
        assertEquals(DRAWN, card(0))
        assertEquals(MISSED, card(1))
        assertEquals(MISSED, card(4))
    }

    @Test
    fun aPageThatDrawsNothingStaysUnsettledAndOneLikeHaIsJudged() {
        assertEquals(UNSETTLED, card(2))
        // Never finished, but HA's card is that same flat fill: it drew what HA draws.
        assertEquals(DRAWN, card(3))
    }

    @Test
    fun aMissedSlotOutweighsTheCardsOtherSlots() {
        assertEquals(MISSED, card(0, 4))
        assertEquals(MISSED, card(2, 1))
        assertEquals(UNSETTLED, card(0, 2))
        assertEquals(DRAWN, card(0, 3))
    }

    @Test
    fun aScreenWhoseIslandsAllDrewIsJudged() {
        val drawn = JSONObject().put("screen", JSONObject().put("density", 2.0)).put("undrawnIslands", JSONArray()).put("missedIslands", JSONArray())
        assertEquals(DRAWN, DeviceParityReportTest.islandOutcome(drawn, listOf(0, 1), listOf(0, 1)) { _, _, _ -> false })
    }

    @Test
    fun theErrorSaysWhatTheIslandWaitFoundAndWhetherTheScreenWasDrawnTwice() {
        val once = DeviceParityReportTest.islandMissError(vitro, JSONObject())
        assertTrue(once, once.startsWith("couldn't be compared: an island of it never drew on the emulator"))
        assertTrue(once, "10 of 12 drawn when the 40 s wait ended, out of time" in once)
        assertFalse(once, "second draw" in once)
        val twice = DeviceParityReportTest.islandMissError(vitro, JSONObject().put("redrawn", "islands"))
        assertTrue(twice, twice.endsWith(", on the screen's second draw too"))
    }
}
