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

    private fun frame(ms: Long, moved: Boolean = true): Boolean = frames.next(moved).also { now += ms; frames.committed() }

    @Test fun onlyTheFirstOfAnOrdinaryRunWaits() {
        assertTrue("nothing is known before the first", frame(12))
        repeat(100) { assertFalse(frame(12)) }
    }

    @Test fun theFrameAfterAStallWaitsAndTheOnesAfterItDoNot() {
        frame(12)
        assertFalse(frame(505))
        assertTrue("this one gives the surface up", frame(12))
        assertFalse(frame(12))
    }

    @Test fun aFrameWhoseStallIsNotOverYetMakesTheNextWait() {
        frame(12)
        assertFalse(frames.next(true))
        now += 16
        assertTrue("the one before is still out", frames.next(true))
        now += 500
        frames.committed()
        frames.committed()
        assertTrue(frame(12))
        assertFalse(frame(12))
    }

    /** A slow page scrolls with its frames overlapping all the time: that must not cost it anything. */
    @Test fun inASettledWindowAFrameThatIsStillOutIsOrdinary() {
        repeat(170) { frame(12) }
        repeat(100) {
            assertFalse(frames.next(true))
            now += 16
            assertFalse("the one before is still out", frames.next(true))
            now += 16
            frames.committed()
            frames.committed()
        }
    }

    /** The stall came 0.6 s after the display was on, some 50 frames later, in an emulator's wakes. */
    @Test fun forTwoSecondsAfterTheScreenCameOnOrAStallItIsNot() {
        for (cause in listOf<() -> Unit>({ frames.unsettle() }, { frame(505); frame(12) })) {
            repeat(170) { frame(12) }
            cause()
            for (out in listOf(true, false)) {
                assertFalse(frames.next(true))
                assertEquals(out, frames.next(true))
                frames.committed()
                frames.committed()
                if (out) { repeat(100) { frame(16) }; assertFalse(frames.next(true)); assertTrue(frames.next(true)); frames.committed(); frames.committed(); now += 400 }
            }
        }
    }

    /** HWUI hands its worker only a change of place: a card that stands still can't be in the crash. */
    @Test fun aWebViewThatStandsStillNeverWaits() {
        frame(12)
        assertFalse(frame(505, moved = false))
        assertFalse(frame(505, moved = false))
        assertFalse(frames.next(false))
        assertFalse("nor while one is out", frames.next(false))
        assertTrue("until it moves", frames.next(true))
    }

    /** The move was announced, then something held that frame back: it is in the next one. */
    @Test fun aMoveInAFrameThatWasCalledOffStillCounts() {
        frame(12)
        frame(505, moved = false)
        assertTrue(frames.next(true))
        assertTrue(frames.next(false))
    }

    /** A frame that lost the surface reports only once another one is through, with it. */
    @Test fun untilALostFrameReportsEveryFrameWaits() {
        frame(12)
        frame(505)
        assertTrue(frames.next(true))
        now += 100
        assertTrue(frames.next(true))
        now += 12
        frames.committed()
        frames.committed()
        assertFalse(frame(12))
    }

    @Test fun backInAWindowNothingIsKnownAgain() {
        frame(12)
        frames.next(true)
        frames.reset()
        assertTrue(frame(12))
        assertFalse(frame(12))
    }

    @Test fun onlyAndroid10() {
        for (sdk in 23..36) assertEquals("API $sdk", sdk == 29, PlatformApi(sdk).lostSurfaceCrashesSurfaceViews)
    }
}
