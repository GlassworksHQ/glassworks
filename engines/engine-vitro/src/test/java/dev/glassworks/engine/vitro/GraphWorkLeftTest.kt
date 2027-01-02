/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.os.Handler
import android.os.Looper
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.ui.ImagePool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.Executor

/** [graphWorkLeft]: a graph job of an earlier test that's only slow isn't taken for a lost one (#4577). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GraphWorkLeftTest {
    private val main = Handler(Looper.getMainLooper())
    private val before = graphWorkLeft()
    private val graph = ReflectionHelpers.getField<Executor>(GraphWork, "executor")

    /** Longer than any test would wait on a guess. */
    private val slow = 900L

    @Test fun aSlowJobOnAnyOfItsThreadsLandsFirst() {
        for (on in listOf(graph, GraphWork.lines, GraphWork.labels, ImagePool.executor)) {
            var landed = false
            GraphWork.run(main, { Thread.sleep(slow) }, on) { landed = true }
            assertEquals("none is left behind", before, graphWorkLeft())
            assertTrue("it's back on the main looper", landed)
        }
    }

    @Test fun soDoesOneThatTheSlowOneStarts() {
        var landed = false
        GraphWork.run(main, { Thread.sleep(slow) }, graph) { GraphWork.run(main, { Thread.sleep(slow) }, GraphWork.lines) { landed = true } }
        assertEquals(before, graphWorkLeft())
        assertTrue(landed)
    }

    @Test fun aLostOneIsLeftAndTheTestsOwnIsWaitedFor() {
        val known = graphJobsLost
        // As a job whose last step Robolectric dropped leaves it.
        GraphWork.pending.incrementAndGet()
        try {
            GraphWork.run(main, { Thread.sleep(slow) }, graph) {}
            val left = graphWorkLeft()
            assertEquals("the lost one alone", before + 1, left)
            var own = false
            GraphWork.run(main, { Thread.sleep(slow) }, graph) { own = true }
            awaitGraphWork(left)
            assertTrue("its own job is back", own)
        } finally {
            GraphWork.pending.decrementAndGet()
            graphJobsLost = known
        }
    }

    @Test fun aRepostingCallbackCannotTrapTheGraphWait() {
        val loop = object : Runnable { override fun run() { main.post(this) } }
        main.post(loop)
        try {
            val err = runCatching { awaitGraphWork(before, timeoutMs = 40) }.exceptionOrNull()
            assertTrue("reports the busy looper: $err", err is AssertionError && "Main looper still busy" in err.message.orEmpty())
        } finally {
            main.removeCallbacks(loop)
        }
    }

    @Test fun aTimedDrainLeavesLaterTimersAlone() {
        val calls = mutableListOf<Int>()
        main.postDelayed({ calls += 1; main.postDelayed({ calls += 2 }, 5) }, 5)
        main.postDelayed({ calls += 3 }, 11)
        idleMainFor(10)
        assertEquals(listOf(1, 2), calls)
        idleMainFor(1)
        assertEquals(listOf(1, 2, 3), calls)
    }

    @Test fun awaitGraphWorkFailsClearlyWhenOwnJobNeverLands() {
        val left = graphWorkLeft()
        GraphWork.pending.incrementAndGet()
        try {
            val err = runCatching { awaitGraphWork(left, timeoutMs = 40) }.exceptionOrNull()
            assertTrue("timed out with AssertionError: $err", err is AssertionError)
            assertTrue("message names pending and baseline counts: ${err!!.message}", "${left + 1} graph jobs" in err.message.orEmpty())
        } finally {
            GraphWork.pending.decrementAndGet()
        }
    }

    @Test fun graphWorkDrainRuleNamesLeakingTestAndDrainsItsWork() {
        val rule = GraphWorkDrainRule(failOnLeak = true)
        val desc = org.junit.runner.Description.createTestDescription(GraphWorkLeftTest::class.java, "leakySample")
        val beforeRule = graphWorkLeft()
        val hold = java.util.concurrent.CountDownLatch(1)
        var landed = false
        rule.apply(object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                GraphWork.run(main, { hold.await(); Unit }, graph) { landed = true }
                // Release shortly after the test body ends so finished() sees pending > before and drains it.
                Thread { Thread.sleep(30); hold.countDown() }.start()
            }
        }, desc).let { stmt ->
            val err = runCatching { stmt.evaluate() }.exceptionOrNull()
            assertTrue("names the test that left work behind: ${err?.message}", err is AssertionError && "leakySample" in err.message.orEmpty())
        }
        assertTrue("the job was still drained before looper reset", landed)
        assertEquals("count returned to baseline", beforeRule, GraphWork.pending.get())
    }
}
