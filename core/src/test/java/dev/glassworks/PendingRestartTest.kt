/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.app.Activity
import android.app.Application
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** A restart that's asked for happens, in the end and once, whatever becomes of the activity it was asked of. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PendingRestartTest {
    private var writing = false
    private var downloading = false
    private var joining = false
    private val restarts = PendingRestart { soon ->
        when {
            joining -> PendingRestart.Wait.WIFI
            writing || (downloading && !soon) -> PendingRestart.Wait.UPDATE
            else -> null
        }
    }
    private val done = ArrayList<String>()
    private fun activity(name: String): () -> Unit = { done += name }
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** What was wrong: a retry posted on the activity's window went with the window, and the restart with it. */
    @Test fun itOutlivesTheActivityItWasAskedOf() {
        val first = Robolectric.buildActivity(Activity::class.java).setup()
        val one = activity("first")
        restarts.carriedOutBy(one)
        downloading = true
        restarts.ask()
        pass(5_000)
        first.pause().stop().destroy()
        restarts.leave(one)
        val two = activity("second")
        assertTrue("the next one hears that it's waiting", restarts.carriedOutBy(two))
        pass(5_000)
        assertEquals("the download still runs", emptyList<String>(), done)
        downloading = false
        pass(1_000)
        assertEquals(listOf("second"), done)
        pass(PendingRestart.LIMIT_MS)
        assertEquals("once", listOf("second"), done)
    }

    @Test fun withNoActivityThereTheNextOneDoesIt() {
        restarts.ask()
        pass(PendingRestart.LIMIT_MS * 2)
        assertEquals(emptyList<String>(), done)
        assertTrue(restarts.carriedOutBy(activity("next")))
        assertEquals("not in the middle of its onCreate", emptyList<String>(), done)
        pass(0)
        assertEquals(listOf("next"), done)
    }

    @Test fun anActivityLeavingAfterTheNextCameTakesNothingWithIt() {
        val old = activity("old")
        restarts.carriedOutBy(old)
        restarts.carriedOutBy(activity("new"))
        restarts.leave(old)
        restarts.ask()
        assertEquals(listOf("new"), done)
    }

    @Test fun askedForSeveralTimesItHappensOnce() {
        restarts.carriedOutBy(activity("it"))
        joining = true
        repeat(3) { restarts.ask(); pass(300) }
        joining = false
        pass(1_000)
        restarts.ask() // while the process is on its way out
        restarts.ask(soon = true, next = true)
        pass(5_000)
        assertEquals(listOf("it"), done)
    }

    /** It didn't work, and the process is still there: then the next one asked for is a new one. */
    @Test fun aLaterOneIsANewOne() {
        restarts.carriedOutBy(activity("it"))
        restarts.ask()
        pass(60_000)
        assertEquals(1, done.size)
        restarts.ask()
        assertEquals(2, done.size)
    }

    @Test fun oneLimitForAllItWaitsFor() {
        restarts.carriedOutBy(activity("it"))
        joining = true
        restarts.ask()
        pass(PendingRestart.LIMIT_MS / 2)
        joining = false; writing = true // another reason doesn't start the time again
        pass(PendingRestart.LIMIT_MS / 2 - 2_000)
        assertEquals(0, done.size)
        pass(3_000)
        assertEquals(1, done.size)
    }

    @Test fun whoWaitsForItWaitsForNoDownload() {
        restarts.carriedOutBy(activity("it"))
        downloading = true
        restarts.ask()
        pass(10_000)
        assertEquals("a changed setting can wait for the download", 0, done.size)
        assertFalse(restarts.waits(soon = true))
        restarts.ask(soon = true)
        assertEquals("a factory reset can't", 1, done.size)
    }

    @Test fun butNeverCutsOffWhatIsBeingWritten() {
        restarts.carriedOutBy(activity("it"))
        writing = true
        assertTrue(restarts.waits(soon = true))
        restarts.ask(soon = true)
        pass(10_000)
        assertEquals(0, done.size)
        writing = false
        pass(1_000)
        assertEquals(1, done.size)
    }

    @Test fun startingOverIsNotForgottenWithTheActivity() {
        joining = true
        val one = activity("first")
        restarts.carriedOutBy(one)
        restarts.ask(soon = true, startsOver = true, next = true)
        restarts.leave(one)
        restarts.carriedOutBy(activity("second"))
        joining = false
        pass(2_000)
        assertEquals(listOf("second"), done)
        assertTrue(restarts.startsOver)
    }

    @Test fun itSaysOnceThatAnUpdateComesFirstAndNothingOfAWifiChange() {
        var said = 0
        restarts.carriedOutBy(activity("it"))
        restarts.onUpdateFirst = { said++ }
        joining = true
        restarts.ask()
        pass(5_000)
        assertEquals(0, said)
        joining = false; downloading = true
        pass(5_000)
        restarts.ask()
        assertEquals(1, said)
    }
}
