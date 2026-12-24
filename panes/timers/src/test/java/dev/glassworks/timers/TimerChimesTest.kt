/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future

class TimerChimesTest {
    /** A fake executor: records what's scheduled; [runAll] fires whatever wasn't cancelled. */
    private class Fake(var soundMs: Long = 0) {
        val jobs = ArrayList<Triple<Long, () -> Unit, CompletableFuture<Unit>>>()
        var played = 0
        var silenced = 0
        val chimes = TimerChimes(
            schedule = { ms, action -> CompletableFuture<Unit>().also { jobs += Triple(ms, action, it) } as Future<*> },
            play = { played++; soundMs },
            silence = { silenced++ },
        )
        /** Runs the chimes in turn, each scheduled by the one before. */
        fun runAll() { while (true) { val j = jobs.firstOrNull { !it.third.isDone } ?: return; j.third.complete(Unit); j.second() } }
    }

    @Test
    fun threeChimesThreeSecondsApart() {
        val f = Fake()
        f.chimes.ring()
        assertEquals(1, f.played)
        f.runAll()
        assertEquals(listOf(3_000L, 3_000L), f.jobs.map { it.first })
        assertEquals(3, f.played)
    }

    @Test
    fun aLongSoundIsNotCutByTheNextOne() {
        val f = Fake(soundMs = 5_000)
        f.chimes.ring()
        f.runAll()
        assertEquals(listOf(6_000L, 6_000L), f.jobs.map { it.first })
    }

    @Test
    fun aLongerSoundThatArrivesBetweenTwoIsNotCutEither() {
        val f = Fake()
        f.chimes.ring()
        f.soundMs = 9_000
        f.runAll()
        assertEquals(listOf(3_000L, 10_000L), f.jobs.map { it.first })
        assertEquals(3, f.played)
    }

    @Test
    fun aChimeAlreadyDueWhenDismissedStaysSilent() {
        val f = Fake()
        f.chimes.ring()
        f.chimes.stop()
        f.jobs.single().second()
        assertEquals(1, f.played)
    }

    @Test
    fun dismissingStopsTheChimesStillToCome() {
        val f = Fake()
        f.chimes.ring()
        f.chimes.stop()
        assertTrue(f.jobs.all { it.third.isCancelled })
        assertEquals(1, f.silenced)
        f.runAll()
        assertEquals(1, f.played)
    }

    @Test
    fun aSecondTimerRestartsTheSeries() {
        val f = Fake()
        f.chimes.ring()
        f.chimes.ring()
        assertEquals(2, f.played)
        assertEquals(1, f.jobs.count { !it.third.isCancelled })
        f.runAll()
        assertEquals(4, f.played)
    }
}
