/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.engine.vitro.device.IslandComposite
import dev.glassworks.engine.vitro.device.IslandMiss
import dev.glassworks.engine.vitro.device.IslandMiss.Outcome.DRAWN
import dev.glassworks.engine.vitro.device.IslandMiss.Outcome.MISSED
import dev.glassworks.engine.vitro.device.IslandMiss.Outcome.UNSETTLED
import dev.glassworks.engine.vitro.device.IslandPasses
import dev.glassworks.engine.vitro.parity.DeviceParityReportTest.Companion.Capture
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A device-parity screen whose islands weren't all drawn at the capture (#1442): CI's log said `islands: 10 of 12 drawn,
 * …`, the capture was taken anyway, and the cards of the undrawn islands were judged. A card whose island was missed
 * couldn't be compared; one whose page draws nothing stays unsettled; the rest are judged.
 *
 * The screen has six island slots, each its own card, driven through the island wait's own bookkeeping
 * ([IslandPasses], one pass every 500 ms) and compared with HA's card by the report's own pixel test
 * ([DeviceParityReportTest.drewLikeHa]):
 * - 0 drew;
 * - 1 is partly composited (pure black from a line to its bottom), though its page says it's done;
 * - 2 is one flat fill and its page has been done a while: a card that draws nothing, where HA's card shows more;
 * - 3 is one flat fill and its page never finished, where HA's card is that same flat fill;
 * - 4 drew, then went flat while its page stayed done: it lost its surface (#1486's page left inactive);
 * - 5 is one flat fill and has no island page (a placeholder).
 */
class IslandMissTest {
    // Shard 7, b496 (#2560): taking 16 whole-screen shots cost 33 of the 54 seconds.
    @Test fun pollPendingPagesWithoutTakingAScreenshotOnEveryTick() {
        val passes = IslandPasses(5_000)
        var now = 0L
        var polls = 0
        fun next(pending: Boolean, until: Long, deadline: Long = 54_000) {
            passes.awaitNext(pending, deadline, 3_000, { now }, { now += it }) {
                polls++
                if (now < until) IslandPasses.Poll.PENDING else IslandPasses.Poll.PROGRESS
            }
        }
        next(true, 1_500)
        assertEquals("resume as soon as the report is ready", 1_500L, now)
        assertEquals(3, polls)
        next(true, Long.MAX_VALUE)
        assertEquals("take a progress shot even if the page stalls", 4_500L, now)
        val before = polls
        next(false, Long.MAX_VALUE)
        assertEquals("settled and pixel-only passes keep their cadence", 5_000L, now)
        next(true, Long.MAX_VALUE, deadline = 11_000)
        assertEquals("leave room for two full shots before the deadline", 5_500L, now)
        assertEquals("no extra requests on either fast path", before, polls)
    }

    private val pages = listOf("p0", "p1", "p2", "p3", "p4", null)
    private val partial = setOf(1)

    /** Each slot at time [t], ms, as the wait's pass sees it. */
    private fun islandsAt(t: Long) = pages.mapIndexed { k, page ->
        when (k) {
            0 -> IslandPasses.Island(page, undrawn = false, partial = false, done = true)
            1 -> IslandPasses.Island(page, undrawn = true, partial = true, done = true)
            2 -> IslandPasses.Island(page, undrawn = true, partial = false, done = t >= 1_000)
            3 -> IslandPasses.Island(page, undrawn = true, partial = false, done = false)
            4 -> IslandPasses.Island(page, undrawn = t >= 2_000, partial = false, done = t >= 500)
            else -> IslandPasses.Island(page, undrawn = true, partial = false, done = false)
        }
    }

    /** The wait's passes from 0 to [until], ms, every 500 ms, with the run's 5 s empty-card wait. */
    private fun passes(until: Long): Pair<IslandPasses, Int> {
        val p = IslandPasses(emptyMs = 5_000)
        var shown = 0
        for (t in 0..until step 500) shown = p.pass(islandsAt(t), t)
        return p to shown
    }

    // A screenshot 720 x 100 px: six slots of 100 x 80 at x = 120k, y = 10, at density 1 (an 8 px inset).
    private val w = 720
    private val h = 100
    private val page = 0xFF18181B.toInt()
    private val card = 0xFF1C1C1C.toInt()
    private val empty = 0xFF2A2A2A.toInt()
    private val ink = 0xFFE0E0E0.toInt()
    private fun rect(k: Int) = intArrayOf(120 * k, 10, 100, 80)

    /** A capture with each slot filled by [fill] (slot, x, y within the slot) and HA's page around them. */
    private fun capture(fill: (k: Int, x: Int, y: Int) -> Int): Capture {
        val px = IntArray(w * h) { page }
        for (k in 0 until 6) { val r = rect(k); for (y in 0 until r[3]) for (x in 0 until r[2]) px[(r[1] + y) * w + r[0] + x] = fill(k, x, y) }
        return Capture(px, w, h) { rect(it) }
    }

    /** A card with text across it: more than one flat fill. */
    private fun drawn(x: Int, y: Int) = if (y in 30..40 && x in 20..80) ink else card

    private val web = capture { k, x, y -> if (k == 3) empty else drawn(x, y) }
    private val vitro = capture { k, x, y ->
        when (k) {
            0 -> drawn(x, y)
            1 -> if (y >= 40) IslandComposite.BLACK else drawn(x, y)
            else -> empty
        }
    }

    /** The run's result for this screen: the capture's undrawn slots, and of those the missed ones, with why. */
    private fun vitroResult(facts: IslandMiss.WaitFacts): JSONObject {
        val undrawn = listOf(1, 2, 3, 4, 5)
        val missed = IslandMiss.missed(undrawn, partial, { pages[it] }, facts.drawsNothing)
        return JSONObject()
            .put("screen", JSONObject().put("w", w).put("h", h).put("density", 1.0))
            .put("undrawnIslands", JSONArray(undrawn))
            .put("missedIslands", JSONArray(missed))
            .put("missedWhy", JSONArray(missed.map { IslandMiss.why(it in partial, pages[it], facts) }))
            .put("islands", JSONObject().put("drawn", 10).put("total", 12).put("done", 12).put("outcome", "out of time").put("ms", 40_012))
    }

    private fun outcome(vit: JSONObject, k: Int, web: Capture = this.web) = DeviceParityReportTest.islandOutcome(vit, listOf(k), listOf(k), web, vitro)

    @Test
    fun theWaitCountsADrawnIslandAndAPageThatDrawsNothingAsIn() {
        // 0 drew; 2 done 6 s and flat, and never drew. Not 4, done since 0.5 s and flat now, which drew: it lost its
        // surface, and the wait waits for it to draw again (#1945: CI captured such islands blank, "6 of 12 drawn, 12 of
        // 12 pages done: in and still"). 1 is partly composited, 3 never done, 5 has no page.
        assertEquals(2, passes(7_000).second)
    }

    @Test
    fun anIslandThatLostItsSurfaceIsInAgainOnceItDrawsAgain() {
        val p = IslandPasses(emptyMs = 5_000)
        fun four(undrawn: Boolean) = listOf(IslandPasses.Island("p4", undrawn = undrawn, partial = false, done = true))
        p.pass(four(undrawn = false), 0)
        // Flat after it drew, its page done for far longer than the empty-card wait: not in.
        for (t in 500L..9_000L step 500) assertEquals("at $t ms", 0, p.pass(four(undrawn = true), t))
        // Its surface back, drawn again: in.
        assertEquals(1, p.pass(four(undrawn = false), 9_500))
    }

    @Test
    fun onlyAFlatIslandThatNeverDrewCountsAsDrawingNothing() {
        // Not the page that drew and lost its surface (4), nor the partly composited one (1), nor the one drawn (0).
        assertEquals(setOf("p2"), passes(7_000).first.facts(reported = true).drawsNothing)
    }

    @Test
    fun drawingNothingIsMeasuredAtTheLastPass() {
        // p2 is done from 1 s: at the 5.5 s pass that's 4.5 s, under the 5 s wait; at the 6 s pass, 5 s.
        assertEquals(emptySet<String>(), passes(5_500).first.facts(reported = true).drawsNothing)
        assertEquals(setOf("p2"), passes(6_000).first.facts(reported = true).drawsNothing)
    }

    @Test
    fun aCardWhoseIslandWasNotDrawnCouldNotBeComparedAndTheDrawnOnesAreJudged() {
        val vit = vitroResult(passes(7_000).first.facts(reported = true))
        assertEquals(listOf(1, 3, 4, 5), (0 until vit.getJSONArray("missedIslands").length()).map { vit.getJSONArray("missedIslands").getInt(it) })
        assertEquals(DRAWN, outcome(vit, 0))
        assertEquals(MISSED, outcome(vit, 1))
        // Drew, then lost its surface: missed, not a card that draws nothing.
        assertEquals(MISSED, outcome(vit, 4))
        assertEquals(MISSED, outcome(vit, 5))
    }

    @Test
    fun aPageThatDrawsNothingStaysUnsettledAndOneLikeHaIsJudged() {
        val vit = vitroResult(passes(7_000).first.facts(reported = true))
        assertEquals(UNSETTLED, outcome(vit, 2))
        // Never finished, but HA's card is that same flat fill: it drew what HA draws.
        assertEquals(DRAWN, outcome(vit, 3))
    }

    @Test
    fun anIslandBlackToItsBottomWhereHaIsTooIsJudged() {
        val vit = vitroResult(passes(7_000).first.facts(reported = true))
        val blackWeb = capture { k, x, y -> if (k == 1 && y >= 40) IslandComposite.BLACK else if (k == 3) empty else drawn(x, y) }
        assertEquals(DRAWN, outcome(vit, 1, blackWeb))
    }

    /**
     * A card holding two islands side by side (#1599): one slot, 300 x 80 at (10, 10), its islands at x 10..149 and
     * 170..309 with HA's page in the gap. The run counts it undrawn, and missed, when either island is black to its
     * bottom ([IslandComposite.slotPartlyComposited]). Where HA's card is black in the same places, the islands drew
     * what HA draws (a card whose own background is pure black): judged, as a single island's black band is.
     */
    @Test
    fun aStackOfIslandsBlackWhereHaIsTooIsJudgedAndOneHaDrawsIsMissed() {
        val sw = 400; val sh = 100
        val slot = intArrayOf(10, 10, 300, 80)
        val left = intArrayOf(10, 10, 140, 80)
        val right = intArrayOf(170, 10, 140, 80)
        // Vitro's capture at the slot's place; HA's ([web]) has its card 40 px right and 5 px down, as HA's page lays it
        // out on a screen of its own: its islands' places are found at their offsets in the slot.
        fun shot(vararg fills: Pair<IntArray, (Int, Int) -> Int>, dx: Int = 0, dy: Int = 0): Capture {
            val px = IntArray(sw * sh) { page }
            for ((r, f) in fills) for (y in 0 until r[3]) for (x in 0 until r[2]) px[(r[1] + dy + y) * sw + r[0] + dx + x] = f(x, y)
            return Capture(px, sw, sh) { intArrayOf(slot[0] + dx, slot[1] + dy, slot[2], slot[3]) }
        }
        fun web(vararg fills: Pair<IntArray, (Int, Int) -> Int>) = shot(*fills, dx = 40, dy = 5)
        val black: (Int, Int) -> Int = { _, _ -> IslandComposite.BLACK }
        val vit = JSONObject()
            .put("screen", JSONObject().put("w", sw).put("h", sh).put("density", 1.0))
            .put("dump", JSONObject().put("slots", JSONArray().put(JSONObject()
                .put("x", 10).put("y", 10).put("w", 300).put("h", 80).put("island", true)
                .put("islandRects", JSONArray().put(JSONArray(left.toList())).put(JSONArray(right.toList()))))))
            .put("undrawnIslands", JSONArray(listOf(0)))
            .put("missedIslands", JSONArray(listOf(0)))
        val vitroBlack = shot(left to black, right to black)
        fun card(web: Capture) = DeviceParityReportTest.islandOutcome(vit, listOf(0), listOf(0), web, vitroBlack)
        assertEquals(DRAWN, card(web(left to black, right to black)))
        assertEquals(MISSED, card(web(left to ::drawn, right to ::drawn)))
        // HA black under one island only: the other island wasn't drawn.
        assertEquals(MISSED, card(web(left to black, right to ::drawn)))
        // Without its islands' rects (an older result), only the slot counts: HA's slot isn't black all across.
        vit.getJSONObject("dump").getJSONArray("slots").getJSONObject(0).remove("islandRects")
        assertEquals(MISSED, card(web(left to black, right to black)))
    }

    @Test
    fun aMissedSlotOutweighsTheCardsOtherSlots() {
        val vit = vitroResult(passes(7_000).first.facts(reported = true))
        fun card(vararg k: Int) = DeviceParityReportTest.islandOutcome(vit, k.toList(), k.toList(), web, vitro)
        assertEquals(MISSED, card(0, 4))
        assertEquals(MISSED, card(2, 1))
        assertEquals(UNSETTLED, card(0, 2))
        assertEquals(DRAWN, card(0, 3))
    }

    @Test
    fun aScreenWhoseIslandsAllDrewIsJudged() {
        val drawnAll = JSONObject().put("screen", JSONObject().put("density", 1.0)).put("undrawnIslands", JSONArray()).put("missedIslands", JSONArray())
        assertEquals(DRAWN, DeviceParityReportTest.islandOutcome(drawnAll, listOf(0, 1), listOf(0, 1), web, vitro))
    }

    @Test
    fun eachMissedIslandSaysWhyAsFarAsTheRunCanTell() {
        val facts = passes(7_000).first.facts(reported = true)
        assertEquals("composited only down to a line, black below it", IslandMiss.why(true, "p1", facts))
        assertEquals("one flat fill, its page not done", IslandMiss.why(false, "p3", facts))
        assertEquals("one flat fill after it had drawn", IslandMiss.why(false, "p4", facts))
        assertEquals("one flat fill, with no island page", IslandMiss.why(false, null, facts))
        assertEquals("one flat fill, and no island page reported anything", IslandMiss.why(false, "p3", passes(7_000).first.facts(reported = false)))
    }

    @Test
    fun theErrorSaysWhyWhatTheWaitFoundAndWhetherTheScreenWasDrawnTwice() {
        val vit = vitroResult(passes(7_000).first.facts(reported = true))
        val once = DeviceParityReportTest.islandMissError(vit, JSONObject(), listOf(4))
        assertEquals("couldn't be compared: an island of it wasn't drawn at the capture (one flat fill after it had drawn); " +
            "the screen's islands: 10 of 12 drawn when the 40 s wait ended, out of time", once)
        // A second draw for any reason: the island was missed on it too.
        for (why in listOf("islands", "blank")) {
            val twice = DeviceParityReportTest.islandMissError(vit, JSONObject().put("redrawn", why), listOf(4))
            assertTrue(twice, twice.endsWith(", on the screen's second draw too"))
        }
        assertFalse(once.contains("emulator"))
    }

    @Test
    fun aMissedIslandWhoseCardsSetConfigThrewSaysWhatAndWhich() {
        // The island bridge's `cardError` (what setConfig threw), as the parity extension keeps it in the page's report:
        // the report line names the card type and the message, so the next miss explains itself (#1599, b226b).
        val reports = mapOf(
            "a" to JSONObject().put("error", true).put("cardError", "Button-card template 'census_name_state_row' is missing!"),
            "b" to JSONObject().put("error", true).put("cardError", "Button-card template 'census_name_state_row' is missing!"),
            "c" to JSONObject().put("error", false).put("settled", true),
            "d" to JSONObject().put("error", true),
        )
        assertEquals("custom:button-card's setConfig threw: Button-card template 'census_name_state_row' is missing!",
            IslandMiss.pageErrors(listOf("a", "b"), listOf("custom:button-card", "custom:button-card")) { reports[it] })
        assertEquals(null, IslandMiss.pageErrors(listOf("c"), listOf("custom:mushroom-light-card")) { reports[it] })
        assertEquals(null, IslandMiss.pageErrors(listOf("x"), listOf("custom:button-card")) { reports[it] })
        // An error with no message kept (an older page, or one the hook missed) still says which card threw.
        assertEquals("custom:bubble-card's setConfig threw", IslandMiss.pageErrors(listOf("d"), listOf("custom:bubble-card")) { reports[it] })
    }

    @Test
    fun aWaitEndedByThePixelsAloneAtItsDeadlineIsNotCalledInAndStill() {
        // With no island page's report, the pixels decide after ISLAND_UNREPORTED_MS ([fallback]). A wait that ended so,
        // less than a pass before its deadline, didn't see the islands in: it ran out (b226b: 10 s of both, "4 of 4
        // drawn ... in and still" while every page had errored).
        assertEquals("deadline reached, no island report", IslandMiss.waitOutcome("in and still", fallback = true, leftMs = 400, passMs = 3_000))
        assertEquals("deadline reached, no island report", IslandMiss.waitOutcome("in, still changing after 5000 ms", fallback = true, leftMs = 0, passMs = 3_000))
        // Earlier than that, the pixels alone decided: said so, beside what they showed.
        assertEquals("in and still, no island report", IslandMiss.waitOutcome("in and still", fallback = true, leftMs = 48_000, passMs = 3_000))
        // Pages that reported never took the fallback: as before.
        assertEquals("in and still", IslandMiss.waitOutcome("in and still", fallback = false, leftMs = 400, passMs = 3_000))
    }

    @Test
    fun aWaitThatEndedWithoutTheUnreportedFallbackIsLabelledAsBefore() {
        // Slots with no island page are done by their pixels with no report at all, often early: the fallback never
        // decided, so the wait's end is what it saw, even when its deadline was near (Codacy on #1799: an early exit
        // called "deadline reached" from the deadline's distance alone).
        assertEquals("in and still", IslandMiss.waitOutcome("in and still", fallback = false, leftMs = 400, passMs = 3_000))
        assertEquals("in and still", IslandMiss.waitOutcome("in and still", fallback = false, leftMs = 55_000, passMs = 3_000))
        assertEquals("in, still changing after 5000 ms", IslandMiss.waitOutcome("in, still changing after 5000 ms", fallback = false, leftMs = 0, passMs = 3_000))
    }

    /**
     * #4840: a vertical-stack slot holding a drawn native tile above a web island. The native tile makes the whole slot
     * non-flat even while the island rect is still one flat fill. Driving [IslandComposite.slotFlat], [IslandPasses],
     * [IslandMiss] and [DeviceParityReportTest.islandOutcome] covers all five cases:
     * 1) native sibling next to a blank island (missed, fallback blocked);
     * 2) an island that arrives late past the 10 s unreported threshold;
     * 3) an island that never arrives up to the deadline;
     * 4) a legitimately flat island whose page reports done (settles at 5 s and is judged when HA matches);
     * 5) a slot without `islandRects` falling back to the whole slot rect.
     */
    private fun verticalStackShot(sw: Int, sh: Int, tile: IntArray, island: IntArray, islandFill: (Int, Int) -> Int, dx: Int = 0, dy: Int = 0): Capture {
        val px = IntArray(sw * sh) { page }
        for (y in 0 until tile[3]) for (x in 0 until tile[2]) px[(tile[1] + dy + y) * sw + tile[0] + dx + x] = drawn(x, y)
        for (y in 0 until island[3]) for (x in 0 until island[2]) px[(island[1] + dy + y) * sw + island[0] + dx + x] = islandFill(x, y)
        return Capture(px, sw, sh) { intArrayOf(tile[0] + dx, tile[1] + dy, tile[2], island[1] + island[3] - tile[1]) }
    }

    private fun cropOf(cap: Capture): (Int, Int, Int, Int) -> IntArray = { x, y, cw, ch ->
        IntArray(cw * ch) { i -> cap.px[(y + i / cw) * cap.w + x + i % cw] }
    }

    @Test
    fun aNativeSiblingNextToABlankIslandBlocksTheNoReportFallbackAndReportsMissed() {
        val sw = 300; val sh = 260; val inset = 8
        val tile = intArrayOf(20, 20, 200, 80)
        val island = intArrayOf(20, 110, 200, 120)
        val slot = intArrayOf(20, 20, 200, 210)
        val blankVitro = verticalStackShot(sw, sh, tile, island, { _, _ -> page })
        val drawnWeb = verticalStackShot(sw, sh, tile, island, ::drawn, dx = 30, dy = 10)

        // Whole slot isn't flat (native tile drew), but the island rect is flat.
        assertFalse(IslandComposite.slotFlat(sw, sh, slot, emptyList(), inset, cropOf(blankVitro)))
        assertTrue(IslandComposite.slotFlat(sw, sh, slot, listOf(island), inset, cropOf(blankVitro)))

        // Past ISLAND_UNREPORTED_MS (10 s) with no report, the wait must NOT finish while the island rect is flat.
        val passes = IslandPasses(emptyMs = 5_000)
        val flat = IslandComposite.slotFlat(sw, sh, slot, listOf(island), inset, cropOf(blankVitro))
        val shown = passes.pass(listOf(IslandPasses.Island("p0", undrawn = flat, partial = false, done = false)), now = 11_000)
        assertEquals(0, shown)
        assertTrue("fallback window is open", IslandPasses.fallback(done = 0, total = 1, reported = false, elapsedMs = 11_000, unreportedMs = 10_000))
        assertFalse("but flat island rect keeps canFinish false", IslandPasses.canFinish(shown, total = 1, done = 0, reported = false, elapsedMs = 11_000, unreportedMs = 10_000))

        // Post-capture undrawn + missed + report outcome flag it as MISSED (never quiet pass).
        val undrawn = if (flat) listOf(0) else emptyList()
        val facts = passes.facts(reported = false)
        val missed = IslandMiss.missed(undrawn, emptySet(), { "p0" }, facts.drawsNothing)
        assertEquals(listOf(0), missed)
        val vit = JSONObject()
            .put("screen", JSONObject().put("w", sw).put("h", sh).put("density", 1.0))
            .put("dump", JSONObject().put("slots", JSONArray().put(JSONObject()
                .put("x", slot[0]).put("y", slot[1]).put("w", slot[2]).put("h", slot[3]).put("island", true)
                .put("islandRects", JSONArray().put(JSONArray(island.toList()))))))
            .put("undrawnIslands", JSONArray(undrawn))
            .put("missedIslands", JSONArray(missed))
        assertEquals(MISSED, DeviceParityReportTest.islandOutcome(vit, listOf(0), listOf(0), drawnWeb, blankVitro))
    }

    @Test
    fun anIslandThatArrivesLateWaitsPastUnreportedLimitThenSettles() {
        val sw = 300; val sh = 260; val inset = 8
        val tile = intArrayOf(20, 20, 200, 80)
        val island = intArrayOf(20, 110, 200, 120)
        val slot = intArrayOf(20, 20, 200, 210)
        val blankShot = verticalStackShot(sw, sh, tile, island, { _, _ -> page })
        val drawnShot = verticalStackShot(sw, sh, tile, island, ::drawn)

        val passes = IslandPasses(emptyMs = 5_000)
        // Still flat at 11 s with no report: keeps waiting.
        val flatBefore = IslandComposite.slotFlat(sw, sh, slot, listOf(island), inset, cropOf(blankShot))
        val shownBefore = passes.pass(listOf(IslandPasses.Island("p0", undrawn = flatBefore, partial = false, done = false)), now = 11_000)
        assertFalse(IslandPasses.canFinish(shownBefore, total = 1, done = 0, reported = false, elapsedMs = 11_000, unreportedMs = 10_000))

        // Pixels arrive at 14 s (even without a page report, or with one at 15 s): wait can finish.
        val flatAfter = IslandComposite.slotFlat(sw, sh, slot, listOf(island), inset, cropOf(drawnShot))
        assertFalse(flatAfter)
        val shownUnreported = passes.pass(listOf(IslandPasses.Island("p0", undrawn = flatAfter, partial = false, done = false)), now = 14_000)
        assertTrue("pixels arrived: unreported fallback may settle now",
            IslandPasses.canFinish(shownUnreported, total = 1, done = 0, reported = false, elapsedMs = 14_000, unreportedMs = 10_000))
        val shownReported = passes.pass(listOf(IslandPasses.Island("p0", undrawn = flatAfter, partial = false, done = true)), now = 15_000)
        assertTrue("reported done and drawn",
            IslandPasses.canFinish(shownReported, total = 1, done = 1, reported = true, elapsedMs = 15_000, unreportedMs = 10_000))
    }

    @Test
    fun anIslandThatNeverArrivesHitsTheDeadlineAndFailsAsMissed() {
        val sw = 300; val sh = 260; val inset = 8
        val tile = intArrayOf(20, 20, 200, 80)
        val island = intArrayOf(20, 110, 200, 120)
        val slot = intArrayOf(20, 20, 200, 210)
        val blankVitro = verticalStackShot(sw, sh, tile, island, { _, _ -> page })
        val drawnWeb = verticalStackShot(sw, sh, tile, island, ::drawn, dx = 20, dy = 5)

        val passes = IslandPasses(emptyMs = 5_000)
        val deadline = 60_000L
        var finishedEarly = false
        for (t in 0L..deadline step 3_000L) {
            val flat = IslandComposite.slotFlat(sw, sh, slot, listOf(island), inset, cropOf(blankVitro))
            val shown = passes.pass(listOf(IslandPasses.Island("p0", undrawn = flat, partial = false, done = false)), now = t)
            if (IslandPasses.canFinish(shown, total = 1, done = 0, reported = false, elapsedMs = t, unreportedMs = 10_000)) {
                finishedEarly = true
            }
        }
        assertFalse("never exits before deadline", finishedEarly)
        val facts = passes.facts(reported = false)
        assertEquals(listOf(0), IslandMiss.missed(listOf(0), emptySet(), { "p0" }, facts.drawsNothing))
        assertEquals("one flat fill, and no island page reported anything", IslandMiss.why(false, "p0", facts))
        val vit = JSONObject()
            .put("screen", JSONObject().put("w", sw).put("h", sh).put("density", 1.0))
            .put("dump", JSONObject().put("slots", JSONArray().put(JSONObject()
                .put("x", slot[0]).put("y", slot[1]).put("w", slot[2]).put("h", slot[3]).put("island", true)
                .put("islandRects", JSONArray().put(JSONArray(island.toList()))))))
            .put("undrawnIslands", JSONArray(listOf(0)))
            .put("missedIslands", JSONArray(listOf(0)))
        assertEquals(MISSED, DeviceParityReportTest.islandOutcome(vit, listOf(0), listOf(0), drawnWeb, blankVitro))
    }

    @Test
    fun aLegitimatelyFlatIslandNextToANativeSiblingSettlesAndIsJudgedLikeHa() {
        val sw = 300; val sh = 260; val inset = 8
        val tile = intArrayOf(20, 20, 200, 80)
        val island = intArrayOf(20, 110, 200, 120)
        val slot = intArrayOf(20, 20, 200, 210)
        val flatVitro = verticalStackShot(sw, sh, tile, island, { _, _ -> page })
        val flatWeb = verticalStackShot(sw, sh, tile, island, { _, _ -> page }, dx = 30, dy = 10)
        val drawnWeb = verticalStackShot(sw, sh, tile, island, ::drawn, dx = 30, dy = 10)

        val passes = IslandPasses(emptyMs = 5_000)
        val flat = IslandComposite.slotFlat(sw, sh, slot, listOf(island), inset, cropOf(flatVitro))
        assertTrue(flat)
        // Done from 1 s: still waiting at 5.5 s, settles at 6 s (does not wait for the 60 s deadline).
        assertFalse(IslandPasses.canFinish(
            passes.pass(listOf(IslandPasses.Island("p0", undrawn = flat, partial = false, done = true)), now = 1_000),
            total = 1, done = 1, reported = true, elapsedMs = 1_000, unreportedMs = 10_000,
        ))
        assertFalse(IslandPasses.canFinish(
            passes.pass(listOf(IslandPasses.Island("p0", undrawn = flat, partial = false, done = true)), now = 5_500),
            total = 1, done = 1, reported = true, elapsedMs = 5_500, unreportedMs = 10_000,
        ))
        val shownAt6s = passes.pass(listOf(IslandPasses.Island("p0", undrawn = flat, partial = false, done = true)), now = 6_000)
        assertEquals(1, shownAt6s)
        assertTrue(IslandPasses.canFinish(shownAt6s, total = 1, done = 1, reported = true, elapsedMs = 6_000, unreportedMs = 10_000))

        val facts = passes.facts(reported = true)
        assertEquals(setOf("p0"), facts.drawsNothing)
        assertEquals(emptyList<Int>(), IslandMiss.missed(listOf(0), emptySet(), { "p0" }, facts.drawsNothing))
        val vit = JSONObject()
            .put("screen", JSONObject().put("w", sw).put("h", sh).put("density", 1.0))
            .put("dump", JSONObject().put("slots", JSONArray().put(JSONObject()
                .put("x", slot[0]).put("y", slot[1]).put("w", slot[2]).put("h", slot[3]).put("island", true)
                .put("islandRects", JSONArray().put(JSONArray(island.toList()))))))
            .put("undrawnIslands", JSONArray(listOf(0)))
            .put("missedIslands", JSONArray())
        assertEquals("flat on both sides: judged, never red or unsettled", DRAWN, DeviceParityReportTest.islandOutcome(vit, listOf(0), listOf(0), flatWeb, flatVitro))
        assertEquals("flat in Vitro where HA drew: stays unsettled", UNSETTLED, DeviceParityReportTest.islandOutcome(vit, listOf(0), listOf(0), drawnWeb, flatVitro))
    }

    @Test
    fun drewLikeHaFallsBackToSlotWithoutIslandRectsAndRequiresEveryFlaggedIslandToMatch() {
        val sw = 400; val sh = 100
        val slot = intArrayOf(10, 10, 300, 80)
        val left = intArrayOf(10, 10, 140, 80)
        val right = intArrayOf(170, 10, 140, 80)
        fun shot(vararg fills: Pair<IntArray, (Int, Int) -> Int>, dx: Int = 0, dy: Int = 0): Capture {
            val px = IntArray(sw * sh) { page }
            for ((r, f) in fills) for (y in 0 until r[3]) for (x in 0 until r[2]) px[(r[1] + dy + y) * sw + r[0] + dx + x] = f(x, y)
            return Capture(px, sw, sh) { intArrayOf(slot[0] + dx, slot[1] + dy, slot[2], slot[3]) }
        }
        val black: (Int, Int) -> Int = { _, _ -> IslandComposite.BLACK }
        val flatGrey: (Int, Int) -> Int = { _, _ -> empty }

        // Multi-island: left is black on both sides, right is flat in Vitro where HA drew -> MUST stay MISSED.
        val vitTwo = JSONObject()
            .put("screen", JSONObject().put("w", sw).put("h", sh).put("density", 1.0))
            .put("dump", JSONObject().put("slots", JSONArray().put(JSONObject()
                .put("x", 10).put("y", 10).put("w", 300).put("h", 80).put("island", true)
                .put("islandRects", JSONArray().put(JSONArray(left.toList())).put(JSONArray(right.toList()))))))
            .put("undrawnIslands", JSONArray(listOf(0)))
            .put("missedIslands", JSONArray(listOf(0)))
        assertEquals(MISSED, DeviceParityReportTest.islandOutcome(
            vitTwo, listOf(0), listOf(0),
            shot(left to black, right to ::drawn, dx = 40, dy = 5),
            shot(left to black, right to flatGrey),
        ))
        // Slot without islandRects: falls back to whole-slot flatFill.
        val vitNoRects = JSONObject()
            .put("screen", JSONObject().put("w", sw).put("h", sh).put("density", 1.0))
            .put("dump", JSONObject().put("slots", JSONArray().put(JSONObject()
                .put("x", 10).put("y", 10).put("w", 300).put("h", 80).put("island", true))))
            .put("undrawnIslands", JSONArray(listOf(0)))
            .put("missedIslands", JSONArray(listOf(0)))
        assertEquals(DRAWN, DeviceParityReportTest.islandOutcome(
            vitNoRects, listOf(0), listOf(0),
            shot(slot to flatGrey, dx = 40, dy = 5),
            shot(slot to flatGrey),
        ))
        assertEquals(MISSED, DeviceParityReportTest.islandOutcome(
            vitNoRects, listOf(0), listOf(0),
            shot(slot to ::drawn, dx = 40, dy = 5),
            shot(slot to flatGrey),
        ))
    }
}
