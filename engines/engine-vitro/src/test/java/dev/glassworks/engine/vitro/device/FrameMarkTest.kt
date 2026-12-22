/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The wait for a frame drawn after HA's page hid its camera controls (#3504), on a screen that lags behind the page. */
class FrameMarkTest {
    private val magenta = 0xFFFF00FF.toInt()
    private val video = 0xFF46546E.toInt()

    /** A page whose changes reach the screen [lagMs] later, and a screenshot that takes [shotMs]. */
    private inner class Screen(val lagMs: Long, val shotMs: Long = 300, val answers: (Int) -> Boolean = { true }) {
        var clock = 0L
        val asked = ArrayList<Boolean>()
        private val changes = ArrayList<Pair<Long, Boolean>>()
        val seen = ArrayList<Boolean>()
        val points = HashSet<Pair<Int, Int>>()

        fun wait(until: Long = 40_000) = FrameMark.await(
            ask = { mark ->
                asked += mark
                clock += 200
                if (answers(asked.size)) { changes += clock to mark; intArrayOf(40, 60, 1539, 1076) } else null
            },
            pixel = { x, y ->
                points += x to y
                clock += shotMs
                val mark = changes.lastOrNull { it.first + lagMs <= clock }?.second == true
                seen += mark
                if (mark) magenta else video
            },
            now = { clock }, sleep = { clock += it }, until = until,
        )
    }

    @Test fun itEndsOnAScreenshotDrawnAfterTheMarkCameAndWent() {
        for (lag in listOf(0L, 900L, 12_000L)) {
            val s = Screen(lag)
            val wait = s.wait()
            assertEquals("lag $lag", null, wait.failure)
            assertEquals("lag $lag", s.clock to s.seen.size, wait.ms to wait.shots)
            assertEquals("lag $lag", listOf(true, false), s.asked)
            assertEquals("lag $lag: seen, then gone", listOf(true, false), s.seen.takeLast(2))
            assertTrue("lag $lag: ${s.clock}", s.clock >= 2 * lag)
            assertEquals("the middle of the dialog", setOf(809 to 598), s.points)
        }
    }

    @Test fun aScreenThatStaysBehindIsNoCapture() {
        val s = Screen(60_000)
        assertEquals("the screen never showed the page's last frame", s.wait().failure)
        assertFalse("the page is asked to take the mark away", s.asked.last())
        assertTrue("${s.clock}", s.clock in 40_000..41_000)
    }

    @Test fun aMarkThatNeverLeavesIsNoCaptureEither() {
        val s = Screen(0)
        // The page answers, and what's on the screen stays as it was with the mark.
        val wait = FrameMark.await({ intArrayOf(0, 0, 100, 100) }, { _, _ -> s.clock += 300; magenta }, { s.clock }, { s.clock += it }, until = 5_000)
        assertEquals("the screen never let go of an older frame of the page", wait.failure)
    }

    /** What the run asks of the picture it kept, whatever the wait saw: none with the mark on it is ever compared. */
    @Test fun aPictureWithTheMarkOnItIsRefused() {
        val box = intArrayOf(40, 60, 1539, 1076)
        fun problem(wait: FrameMark.Wait, left: Int?, top: Int = 568) = wait.problem(box, 1620, 8100) { x, y ->
            if (left != null && x in left until left + 60 && y in top until top + 60) magenta else video
        }
        val passed = FrameMark.Wait(3_000, 4, null)
        assertEquals(null, problem(passed, null))
        assertEquals("in the middle", FrameMark.LEFT, problem(passed, 779))
        assertEquals("where the dialog was before it moved", FrameMark.LEFT, problem(passed, 1515, 1070))
        assertEquals("the page behind isn't the picture", null, problem(passed, 779, 1200))
        val late = FrameMark.Wait(40_000, 9, "the screen never showed the page's last frame")
        assertEquals("a wait that failed fails the screen, mark or not", late.failure, problem(late, null))
        assertEquals("a picture smaller than the dialog", null, passed.problem(box, 100, 100) { x, y -> check(x < 100 && y < 100); video })
    }

    @Test fun aProbeThatDidNotAnswerIsAskedAgain() {
        val s = Screen(0, answers = { it != 1 && it != 3 })
        assertEquals(null, s.wait().failure)
        assertEquals(listOf(true, true, false, false), s.asked)
    }

    @Test fun onlyTheMarksColorCounts() {
        assertTrue(FrameMark.shown(magenta))
        assertTrue(FrameMark.shown(0xFFF800F8.toInt()))
        for (c in listOf(video, 0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFFFF0000.toInt(), 0xFF0000FF.toInt())) assertFalse(FrameMark.shown(c))
    }
}
