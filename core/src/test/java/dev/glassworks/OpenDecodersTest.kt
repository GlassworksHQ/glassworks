/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.app.Application
import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.time.Duration
import kotlin.concurrent.thread

/** The app's decoders are let go before it ends itself, and never keep it from ending ([OpenDecoders]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class OpenDecodersTest {
    private val looper get() = shadowOf(Looper.getMainLooper())
    private val log = mutableListOf<String>()

    private fun opened(kind: String, release: (done: () -> Unit) -> Unit) = OpenDecoders.opened(kind) { release(it) }
    private fun leave() = OpenDecoders.releaseThen { log += "end" }
    private fun after(ms: Long) = looper.idleFor(Duration.ofMillis(ms))
    private fun warnings() = ShadowLog.getLogsForTag("Glassworks").map { it.msg }.filter { "free" in it || "release" in it }

    @After fun forget() = OpenDecoders.forgetForTests()

    @Test fun withoutADecoderTheEndIsAtOnce() {
        leave()
        assertEquals(listOf("end"), log)
        assertFalse(OpenDecoders.leaving)
    }

    @Test fun theEndWaitsForTheLastDecoderAndNoLonger() {
        val dones = mutableListOf<() -> Unit>()
        repeat(2) { opened("camera") { done -> log += "release"; dones += done } }
        leave()
        assertEquals("asked at once", listOf("release", "release"), log)
        dones[0]()
        dones[0]() // twice counts once
        looper.idle()
        assertFalse("end" in log)
        thread { dones[1]() }.join() // a player answers on a thread of its own
        looper.idle()
        assertEquals(listOf("release", "release", "end"), log)
        assertFalse("both are free, so off the list", OpenDecoders.any)
        after(OpenDecoders.LIMIT_MS)
        assertEquals("once", 1, log.count { it == "end" })
        assertTrue(warnings().isEmpty())
    }

    @Test fun oneThatNeverAnswersCostsTheLimitAndIsNamed() {
        opened("hls_camera") { }
        opened("video") { it() }
        leave()
        after(OpenDecoders.LIMIT_MS - 1)
        assertTrue(log.isEmpty())
        after(1)
        assertEquals(listOf("end"), log)
        assertEquals(listOf("Still not free after 500 ms, ending anyway: hls_camera"), warnings())
    }

    @Test fun oneThatThrowsCostsNothing() {
        opened("audio") { throw LinkageError("nothing of this in the log") }
        val asked = mutableListOf<String>()
        opened("video") { asked += "video"; it() }
        leave()
        looper.idle()
        assertEquals("the others are still asked", listOf("video"), asked)
        assertEquals(listOf("end"), log)
        assertEquals(listOf("Couldn't release a decoder (audio): LinkageError"), warnings())
    }

    @Test fun aSecondRestartMeanwhileEndsNothingTwiceAndALaterOneWorks() {
        opened("camera") { }
        leave()
        assertTrue(OpenDecoders.leaving)
        leave()
        after(OpenDecoders.LIMIT_MS)
        assertEquals(listOf("end"), log)
        assertFalse(OpenDecoders.leaving)
        leave()
        after(OpenDecoders.LIMIT_MS)
        assertEquals(listOf("end", "end"), log)
    }

    @Test fun oneThatIsFreeAlreadyIsNotAsked() {
        var asked = 0
        opened("camera") { asked++ }.close()
        leave()
        assertEquals(0, asked)
        assertEquals(listOf("end"), log)
    }

    /** A camera's address that comes while the process waits, a card built then, an announcement: they open one too. */
    @Test fun oneThatOpensMeanwhileIsLetGoTooWithinTheSameLimit() {
        val dones = mutableListOf<() -> Unit>()
        opened("camera") { dones += it }
        leave()
        thread { opened("audio") { dones += it } }.join() // on a thread of its own
        looper.idle()
        assertEquals("asked as well", 2, dones.size)
        dones[0]()
        looper.idle()
        assertTrue("the second one still counts", log.isEmpty())
        dones[1]()
        looper.idle()
        assertEquals(listOf("end"), log)

        // One that opens again as it goes, and then stays: every one is free for a moment, but the list isn't empty.
        opened("camera") { opened("camera") { }; it() }
        leave()
        after(OpenDecoders.LIMIT_MS - 1)
        assertEquals("not without it", listOf("end"), log)
        after(1)
        assertEquals("not a moment later for it", listOf("end", "end"), log)
    }

    /** Opened on another thread just as the process finds nothing open: it says "leaving" before it looks. */
    @Test fun leavingIsSaidBeforeTheFirstLook() {
        var seen: Boolean? = null
        opened("camera") { done -> thread { seen = OpenDecoders.leaving; opened("audio") { it() } }.join(); done() }
        leave()
        assertEquals(true, seen)
        assertTrue("the new one is asked first", log.isEmpty())
        looper.idle()
        assertEquals(listOf("end"), log)
        assertFalse(OpenDecoders.any)
    }

    /** Closed by its owner while the process waits, without an answer: it's free all the same. */
    @Test fun oneItsOwnerClosesMeanwhileIsNotWaitedFor() {
        val open = opened("camera") { }
        leave()
        open.close()
        looper.idle()
        assertEquals(listOf("end"), log)
    }
}
