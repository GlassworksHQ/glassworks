/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import dev.glassworks.engine.vitro.device.IslandPasses.Poll.FAILED
import dev.glassworks.engine.vitro.device.IslandPasses.Poll.PENDING
import dev.glassworks.engine.vitro.device.IslandPasses.Poll.PROGRESS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The island wait between two full passes while page reports hold it (#2560). Each pass screenshots the whole 1620 x 8100
 * display: CI's b496 (run 49655989467, shard 7) spent 37.6 s of a 56 s wait on 12 of them while its eight
 * mini-media-player pages hadn't run their island script, and b526 (run 50172759541, shard 9) 22.4 s of 56 s. Each shot
 * took 3 to 5 s there, against under 1 s on the shard's other screens: the shots and the pages share the emulator's CPU.
 * So while the reports hold the wait and nothing moves, the gap between passes doubles up to four passes, and comes back
 * to one on any progress. The last two passes before the deadline are never backed off, every pass taken still reads the
 * pixels (an island that drew and went flat is still seen, #1945), and a poll the control server doesn't answer is
 * retried: only a pass's worth of failures falls back to the pixels.
 */
class IslandWaitBackoffTest {
    private val passMs = 3_000L
    private var now = 0L

    /** One wait between passes, from [now]: how long it lasted, with [poll] answering at each poll's time. */
    private fun wait(passes: IslandPasses, deadline: Long = 600_000, pending: Boolean = true, poll: (Long) -> IslandPasses.Poll = { PENDING }): Long {
        val from = now
        passes.awaitNext(pending, deadline, passMs, { now }, { now += it }) { poll(now) }
        return now - from
    }

    @Test
    fun aStalledWaitBacksOffToFourPassesBetweenShotsAndResetsOnProgress() {
        val p = IslandPasses(5_000)
        assertEquals("one pass, then twice, then four times, and no further", listOf(3_000L, 6_000L, 12_000L, 12_000L, 12_000L), List(5) { wait(p) })
        // A pending page done: the next pass comes at once, and the gap starts again at one pass.
        val t = now
        assertEquals(1_000L, wait(p) { if (it >= t + 1_000) PROGRESS else PENDING })
        assertEquals(listOf(3_000L, 6_000L), List(2) { wait(p) })
        // The pages in (or none reporting): no polls, the pixel passes' own cadence, and the gap starts again too.
        assertEquals(500L, wait(p, pending = false))
        assertEquals(3_000L, wait(p))
    }

    @Test
    fun theBackOffNeverReachesIntoTheLastTwoPassesBeforeTheDeadline() {
        val p = IslandPasses(5_000)
        val deadline = 30_000L
        repeat(3) { wait(p, deadline) }
        assertEquals("the setup: 3, 6 and 12 s", 21_000L, now)
        // The next gap, 12 s, would end at 33 s: it ends where the last two passes start.
        wait(p, deadline)
        assertEquals(deadline - 2 * passMs, now)
        // Those follow each other at the wait's half-second pause.
        assertEquals(listOf(500L, 500L), List(2) { wait(p, deadline) })
    }

    @Test
    fun aFailedPollIsRetriedAndOnlyAPassOfFailuresFallsBackToThePixels() {
        val p = IslandPasses(5_000)
        // The control server slow for 2 s, then answering: the wait keeps its gap.
        assertEquals(3_000L, wait(p) { if (it < 2_500) FAILED else PENDING })
        // One that stopped answering: a pixel pass once its failures have lasted a pass (from the first, at 0.5 s), well
        // inside the 6 s gap.
        assertEquals(500L + passMs, wait(p) { FAILED })
        // An answer between failures starts their count again: failing from 0.5 s, answering at 3 s, failing from 3.5 s
        // on, it falls back at 6.5 s, inside the 12 s gap.
        val u = now
        assertEquals(6_500L, wait(p) { if (it - u == 3_000L) PENDING else FAILED })
    }

    @Test
    fun anIslandSeenOnlyInsideABackedOffGapIsNeverTakenForOneThatDrawsNothing() {
        // Codacy r4980073542: page "a" pending until 30 s, its island drawn only from 10 to 15 s, inside the backed-off
        // gap from 9 to 21 s, and flat after, its page done from 30 s for the 5 s empty wait and more. No pass saw it
        // drawn, but its page was pending through a backed-off gap: it's never put among the pages that draw nothing, so
        // at the capture it counts as missed and the screen is drawn once more (#1442), whose wait starts at one pass's
        // pace again. Page "b", pending only through the first, one-pass gap and flat from then on, still draws nothing.
        val p = IslandPasses(emptyMs = 5_000)
        val deadline = 120_000L
        val at = ArrayList<Long>()
        while (now < deadline - 2 * passMs) {
            val t = now
            at += t
            p.pass(listOf(
                IslandPasses.Island("a", undrawn = t !in 10_000L until 15_000L, partial = false, done = t >= 30_000),
                IslandPasses.Island("b", undrawn = true, partial = false, done = t >= 3_000),
            ), t)
            wait(p, deadline) { if (t < 30_000 && it >= 30_000) PROGRESS else PENDING }
        }
        assertTrue("the setup: passes at 9 and 21 s, none from 10 to 15 s ($at)", 9_000L in at && 21_000L in at && at.none { it in 10_000L until 15_000L })
        val facts = p.facts(reported = true)
        assertTrue("the setup: never seen drawn", "a" !in facts.drawn)
        assertEquals(setOf("b"), facts.drawsNothing)
        assertEquals("missed at the capture, so drawn once more", listOf(0), IslandMiss.missed(listOf(0, 1), emptySet(), { k -> if (k == 0) "a" else "b" }, facts.drawsNothing))
    }

    @Test
    fun anIslandSeenDrawnOnABackedOffPassThenFlatIsStillWaitedFor() {
        // Fewer passes, but each one taken reads the pixels: page "a", stalled until 30 s, drew its island from 9 to 20 s
        // and was flat after. The pass at 9 s (after a 6 s gap) saw it drawn, so once its page is done it lost its
        // surface (#1945, #1486): waited for, never counted in as a card that draws nothing after the 5 s empty wait.
        val p = IslandPasses(emptyMs = 5_000)
        val deadline = 120_000L
        val at = ArrayList<Long>()
        var shown = -1
        while (now < deadline - 2 * passMs) {
            val t = now
            at += t
            shown = p.pass(listOf(IslandPasses.Island("a", undrawn = t !in 9_000L until 20_000L, partial = false, done = t >= 30_000)), t)
            wait(p, deadline) { if (t < 30_000 && it >= 30_000) PROGRESS else PENDING }
        }
        assertTrue("the setup: a pass at 9 s ($at)", 9_000L in at)
        assertEquals("not in", 0, shown)
        val facts = p.facts(reported = true)
        assertEquals(emptySet<String>(), facts.drawsNothing)
        assertTrue(facts.drawn.contains("a"))
    }
}
