/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

import dev.glassworks.platform.PlatformApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which frames wait for the workers that move a web view (#4949). That the wait itself works is Android's: see the issue. */
class LostSurfaceGuardTest {
    private var now = 0L
    private val frames = LostSurfaceGuard.Frames { now }

    /** One frame from start to end; whether it waited. */
    private fun frame(ms: Long): Boolean = frames.next().also { now += ms; frames.through(it) }.waits

    /** The window has been up long enough. */
    private fun settled() = repeat(170) { frame(12) }

    @Test fun onlyTheFirstOfAnOrdinaryRunWaits() {
        assertTrue("nothing is known before the first", frame(12))
        repeat(300) { assertFalse(frame(12)) }
    }

    @Test fun theFrameAfterAStallWaitsAndTheOnesAfterItDoNot() {
        settled()
        assertFalse(frame(505))
        assertTrue("this one gives the surface up", frame(12))
        assertFalse(frame(12))
    }

    /** #4949 review: a layout that changes nothing runs the pre-draw, draws nothing and never reports. */
    @Test fun aTraversalThatDrewNothingDoesNotHideAStall() {
        settled()
        val stalled = frames.next()
        now += 200
        frames.next() // nothing drawn
        now += 310
        frames.through(stalled)
        assertTrue("the web view moves in this one", frames.next().waits)
    }

    /** Android's message that a frame came through waits behind a traversal that's already scheduled. */
    @Test fun aStallWhoseReportIsHeldBackCountsAnyway() {
        settled()
        val stalled = frames.next()
        now += 505
        val next = frames.next()
        assertTrue("the web view moves in this one, before the report", next.waits)
        frames.through(stalled)
        now += 12
        frames.through(next)
        now += 2_000
        assertFalse(frame(12))
    }

    /** They don't add up either: the next frame that comes through settles them. */
    @Test fun traversalsThatDrewNothingAreForgotten() {
        frame(12)
        repeat(20) { now += 5; frames.next() }
        frame(12)
        repeat(170) { frame(12) }
        repeat(20) { assertFalse(frame(12)) }
    }

    /** A lost frame reports with the one after it, and Android runs the newer one's report first. */
    @Test fun anOlderFramesLateReportSaysNothing() {
        settled()
        frame(505)
        val lost = frames.next()
        now += 700
        val next = frames.next()
        now += 12
        frames.through(next)
        now += 2_000 // no overlap counts any more: only a stall would make the next one wait
        frames.through(lost)
        assertFalse(frame(12))
    }

    /** The stall came 0.6 s after the display was on, some 50 frames later, in an emulator's wakes. */
    @Test fun justAfterTheScreenCameOnAFrameThatIsStillOutMakesTheNextOnesWait() {
        for (cause in listOf<() -> Unit>({ frames.unsettle() }, { frame(505); frame(12) })) {
            settled()
            cause()
            repeat(50) { assertFalse(frame(12)) }
            val out = frames.next()
            now += 16
            assertTrue("it may be stuck", frames.next().waits)
            frames.through(out)
            assertTrue("no back and forth", frame(12))
            now += 2_000
            assertFalse("the window has settled", frame(12))
        }
    }

    /** A slow page scrolls with its frames overlapping all the time: that must not cost it anything. */
    @Test fun inASettledWindowAFrameThatIsStillOutIsOrdinary() {
        settled()
        repeat(100) {
            val a = frames.next()
            now += 16
            val b = frames.next()
            now += 16
            assertFalse(a.waits || b.waits)
            frames.through(a)
            frames.through(b)
        }
    }

    @Test fun backInAWindowNothingIsKnownAgain() {
        settled()
        val before = frames.next()
        frames.reset()
        assertTrue(frame(12))
        now += 505
        frames.through(before)
        assertFalse("a frame of the window before says nothing", frame(12))
    }

    @Test fun onlyAndroid10() {
        for (sdk in 23..36) assertEquals("API $sdk", sdk == 29, PlatformApi(sdk).lostSurfaceCrashesSurfaceViews)
    }
}
