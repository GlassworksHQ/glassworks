/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.AssumptionViolatedException
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** [ClockMoves] reads Robolectric's own classes: an update that changes them shows here, not in the one failure that needed it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ClockMovesTest {
    private fun run(test: () -> Unit) =
        ClockMoves().apply(object : Statement() { override fun evaluate() = test() }, Description.EMPTY).evaluate()

    @Test fun aFailureSaysWhatMovedTheClock() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = View(activity).also { activity.setContentView(it) }
        shadowOf(Looper.getMainLooper()).idle()
        val e = assertThrows(AssertionError::class.java) {
            run {
                view.requestLayout()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
                assertEquals("the check's own words", 0, 1)
            }
        }
        val said = e.message!!
        assertTrue(said, said.startsWith("the check's own words"))
        assertTrue(said, said.lines().any { "a frame" in it && "ClockMovesTest" in it })
        assertTrue(said, said.lines().any { "a wait" in it })
    }

    @Test fun aFailureSaysWhyTheConnectionEnded() {
        val e = assertThrows(AssertionError::class.java) { run { android.util.Log.w("Vitro", "HA WebSocket disconnected: Sending failed"); throw AssertionError("one") } }
        assertTrue(e.message, e.message!!.startsWith("one\nWarned: Vitro: HA WebSocket disconnected: Sending failed\n"))
    }

    @Test fun whatFailedStaysTheCauseAndASkippedTestStaysSkipped() {
        for (failure in listOf(IllegalStateException("not an assertion"), AssertionError("one"))) {
            val e = assertThrows(AssertionError::class.java) { run { throw failure } }
            assertSame(failure, e.cause)
        }
        val skipped = AssumptionViolatedException("not here")
        assertSame(skipped, assertThrows(AssumptionViolatedException::class.java) { run { throw skipped } })
    }

    @Test fun aTestThatPassesSaysNothing() = run { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300)) }
}
