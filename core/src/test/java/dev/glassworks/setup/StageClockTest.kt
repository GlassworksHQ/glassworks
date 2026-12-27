/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import dev.glassworks.setup.StageClock.Num
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one clock everything on setup's stage hangs on. */
class StageClockTest {
    private val c = StageClock()

    @Test fun aNumberGetsThereInItsTimeAndSaysSoOnce() {
        val n = Num(0f)
        var ends = 0
        c.to(n, 10f, 100f, StageClock.LINEAR, delay = 50f) { ends++ }
        c.advance(50f)
        assertEquals("not before its delay is over", 0f, n.now, 0f)
        c.advance(50f)
        assertEquals(5f, n.now, .001f)
        assertEquals(10f, n.goal, 0f)
        c.advance(500f)
        assertEquals(10f, n.now, 0f)
        assertEquals(1, ends)
        assertTrue(c.idle)
    }

    @Test fun aNewMoveStartsFromWhereItIsAndTheOldOnesEndNeverComes() {
        val n = Num(0f)
        var old = false
        c.to(n, 10f, 100f, StageClock.LINEAR) { old = true }
        c.advance(50f)
        c.to(n, 0f, 100f, StageClock.LINEAR)
        c.advance(50f)
        assertEquals(2.5f, n.now, .001f)
        c.advance(100f)
        assertEquals(0f, n.now, 0f)
        assertFalse(old)
    }

    /** A panel that misses frames ends up where a quick one does. */
    @Test fun aLongFrameChangesNothing() {
        fun run(frame: Float): List<Float> {
            val c = StageClock()
            val a = Num(0f)
            val b = Num(0f)
            c.after(30f) { c.to(a, 1f, 100f, StageClock.LINEAR) { c.to(b, 1f, 100f, StageClock.LINEAR) } }
            c.after(80f) { c.set(a, .25f) }
            var t = 0f
            while (t < 200f) { c.advance(frame); t += frame }
            return listOf(a.now, b.now)
        }
        assertEquals(run(1f), run(200f))
        assertEquals(listOf(.25f, 0f), run(50f))
    }

    @Test fun whatIsCalledOffDoesntCome() {
        val did = mutableListOf<String>()
        c.after(10f, tag = 1) { did += "ring" }
        c.after(10f, tag = 2) { did += "phone" }
        c.clear(1)
        c.advance(20f)
        assertEquals(listOf("phone"), did)
    }

    /** Setup's end clears the stage from within the frame that brings it: that frame doesn't go on with the old time. */
    @Test fun clearedFromWithinAFrameItStartsAnew() {
        val n = Num(0f)
        var late = false
        c.advance(500f)
        c.after(10f) { c.clear(); c.to(n, 1f, 100f) }
        c.after(12f) { late = true }
        c.advance(50f)
        assertEquals(0f, c.time, 0f)
        assertFalse(late)
        c.advance(100f)
        assertEquals(1f, n.now, 0f)
        assertTrue(c.idle)
    }

    @Test fun stillItIsThereAtOnce() {
        c.still = true
        val n = Num(0f)
        var done = false
        c.to(n, 1f, 900f, delay = 100f) { done = true }
        c.after(5_000f) { c.set(n, 2f) }
        assertEquals(2f, n.now, 0f)
        assertTrue(done && c.idle)
    }

    @Test fun finishGoesThroughAllThatsLeft() {
        val n = Num(0f)
        c.to(n, 1f, 100f) { c.after(100f) { c.to(n, 5f, 100f) } }
        c.finish()
        assertEquals(5f, n.now, 0f)
        assertTrue(c.idle)
    }

    @Test fun everyWayStartsAtNothingAndEndsAtAll() {
        for ((name, e) in listOf("linear" to StageClock.LINEAR, "out" to StageClock.OUT, "out3" to StageClock.OUT3, "in" to StageClock.IN, "in and out" to StageClock.IN_OUT, "smooth" to StageClock.SMOOTH, "settle" to StageClock.SETTLE)) {
            assertEquals(name, 0f, e(0f), .001f)
            assertEquals(name, 1f, e(1f), .001f)
        }
        assertTrue("a touch past it, once", (1..99).maxOf { StageClock.SETTLE(it / 100f) } in 1.0001f..1.12f)
    }
}
