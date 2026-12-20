/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An island page whose card ticks (#2560): a playing mini-media-player moves its progress about once a second, a Lit
 * update each time. CI's b526 (run 50172759541, shard 9) waited 56 s on three w150 pages that had their card, settled,
 * their art in and one undefined element (`hc-lovelace`) all along, reporting `updating 1` through the wait and 0 at the
 * capture: on a loaded emulator the update count flipped between reports, and each flip started the 3 s hold
 * ([IslandReadiness.KEPT_MS]) again. A page whose undefined count has held that long and that has reported no update
 * pending within it is what the page keeps; one whose updates never drop to none still waits, and a new undefined count
 * starts the hold again.
 */
class IslandReadinessTickTest {
    private val held = mutableMapOf<String, Pair<String, Long>>()

    private fun done(at: Long, updating: Int, undefined: Int = 1) = IslandReadiness.done(
        "p", JSONObject().put("card", true).put("settled", true).put("updating", updating).put("undefinedElements", undefined), held, at,
    )

    /** The page's reports every 500 ms from 0 to [until]: [updating] and [undefined] at each. Whether it's done at each. */
    private fun reports(until: Long, updating: (Long) -> Int, undefined: (Long) -> Int = { 1 }) =
        (0..until step 500).associateWith { done(it, updating(it), undefined(it)) }

    /** 1 and 0 in turn, from 1 at 0 s: a tick each second. */
    private val ticking = { t: Long -> if (t / 500 % 2 == 0L) 1 else 0 }

    @Test
    fun aTickingPageIsDoneOnceItsUndefinedCountHasHeldThreeSeconds() {
        val done = reports(IslandReadiness.KEPT_MS, ticking)
        assertFalse("2.5 s held", done.getValue(IslandReadiness.KEPT_MS - 500))
        assertTrue("3 s held, an idle report 0.5 s ago", done.getValue(IslandReadiness.KEPT_MS))
    }

    @Test
    fun itsLastIdleReportCountsForThreeSeconds() {
        // Ticking to 3 s (the last idle report at 2.5 s), then updates that change but never drop to none (1 and 2).
        val done = reports(6_000, { t -> if (t <= 3_000) ticking(t) else if (t / 500 % 2 == 0L) 1 else 2 })
        assertTrue("2.5 s after it", done.getValue(5_000))
        assertFalse("3 s after it", done.getValue(5_500))
        assertFalse(done.getValue(6_000))
    }

    @Test
    fun aPageWhoseUpdatesNeverDropToNoneStillWaits() {
        // Counts that keep changing (1 and 2). One that holds still is kept by the first rule, as the web probe's
        // (MediaArtReadinessTest: an update held 3 s is done).
        val done = reports(60_000, { t -> if (t / 500 % 2 == 0L) 1 else 2 })
        assertEquals(emptyList<Long>(), done.filterValues { it }.keys.toList())
    }

    @Test
    fun anIdleReportWhileItsPairIsKeptStillCounts() {
        // CodeRabbit r4980433226: no update pending (one undefined element) every 500 ms to 5.5 s, kept from 3 s by its
        // unchanged pair; then ticking from 6 s. Its idle report at 5.5 s is within 3 s and its undefined count has held
        // since 0: still done at 6 s, not waiting on an idle report from 2.5 s, the last one before its pair was kept.
        val done = reports(6_500, { t -> if (t < 6_000) 0 else 1 })
        assertTrue("the setup: kept by its pair", done.getValue(5_500))
        assertTrue("ticking from 6 s", done.getValue(6_000))
    }

    @Test
    fun aHoldDoesntOutliveAReportWithNothingPending() {
        // Codacy r4980073553: a count held 3 s (kept), then a report with nothing pending, then the same count 100 ms
        // later. Its hold starts again, whether the page ticks or holds still.
        val k = IslandReadiness.KEPT_MS
        assertTrue("the setup: ticking, held 3 s", reports(k, ticking).getValue(k))
        assertTrue(done(k + 100, updating = 0, undefined = 0))
        assertFalse("ticking: the count back 100 ms later", done(k + 200, updating = 0))
        held.clear()
        assertFalse(done(0, updating = 1))
        assertTrue("the setup: held still 3 s", done(k, updating = 1))
        assertTrue(done(k + 100, updating = 0, undefined = 0))
        assertFalse("held still: the count back 100 ms later", done(k + 200, updating = 1))
    }

    @Test
    fun aNewUndefinedCountStartsTheHoldAgain() {
        // Ticking all along; a second undefined element from 2 s.
        val done = reports(6_000, ticking, { t -> if (t < 2_000) 1 else 2 })
        assertFalse(done.getValue(3_000))
        assertFalse(done.getValue(4_500))
        assertTrue("3 s after it changed", done.getValue(5_000))
    }
}
