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
}
