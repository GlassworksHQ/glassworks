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

        fun wait(until: Long = 65_000) = FrameMark.await(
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
        assertTrue("${s.clock}", s.clock in FrameMark.HALF_MS..FrameMark.HALF_MS + 1_000)
    }

    /** #3921: screenshots of 4.5 s on a busy emulator. The mark comes and goes, each within its own time. */
    /** #3967: a dialog ready 45 s into its 90 had 20 s left for the mark, where it needs up to 28 on a slow emulator. */
    @Test fun aDialogReadyLateStillGetsTheWholeWait() {
        val wait = { at: Long -> FrameMark.budget(at, 90_000) - FrameMark.CAPTURE_RESERVE_MS - at }
        assertEquals(90_000, FrameMark.budget(6_000, 90_000)) // in time: the screen's own budget
        assertEquals(59_000, wait(6_000))
        assertEquals(40_000, wait(25_000))
        assertEquals(40_000, wait(45_000))
        assertEquals(110_000, FrameMark.budget(45_000, 90_000))
    }

    @Test fun slowScreenshotsAloneDoNotFailTheWait() {
        for (lag in listOf(0L, 12_000L, 20_000L)) {
            val s = Screen(lag, shotMs = 4_500)
            assertEquals("lag $lag after ${s.clock} ms", null, s.wait().failure)
            assertEquals("lag $lag: seen, then gone", listOf(true, false), s.seen.takeLast(2))
        }
        // Screenshots so slow that a half's time is over after four, with the change on the fifth: it still gets that one.
        val s = Screen(40_000, shotMs = 9_000)
        assertEquals(null, s.wait(until = 120_000).failure)
    }

    /** However slow the screenshots: a mark that stays fails, by the end of the screen's time at the latest. */
    @Test fun aMarkThatStaysFailsHoweverSlowTheScreen() {
        for (shot in listOf(300L, 4_500L, 9_000L)) {
            var clock = 0L
            var shots = 0
            val wait = FrameMark.await({ intArrayOf(0, 0, 100, 100) }, { _, _ -> shots++; clock += shot; magenta }, { clock }, { clock += it }, until = 65_000)
            assertEquals("shots of $shot ms", "the screen never let go of an older frame of the page", wait.failure)
            assertTrue("shots of $shot ms: $clock", clock < 65_000 + shot)
            assertTrue("shots of $shot ms: only $shots looks", shots > FrameMark.HALF_SHOTS)
        }
    }

    @Test fun aMarkThatNeverLeavesIsNoCaptureEither() {
        val s = Screen(0)
        // The page answers, and what's on the screen stays as it was with the mark.
        val wait = FrameMark.await({ intArrayOf(0, 0, 100, 100) }, { _, _ -> s.clock += 300; magenta }, { s.clock }, { s.clock += it }, until = 5_000)
        assertEquals("the screen never let go of an older frame of the page", wait.failure)
    }

    /** The last screenshot can take seconds itself: what it shows by then is too late. */
    @Test fun anAnswerAfterTheDeadlineDoesNotCount() {
        for ((shot, until) in listOf(5_000L to 4_000L, 5_000L to 8_000L)) {
            val s = Screen(0, shotMs = shot)
            val wait = s.wait(until)
            assertEquals("until $until", if (until < shot) "the screen never showed the page's last frame" else "the screen never let go of an older frame of the page", wait.failure)
            assertTrue("no screenshot starts after it: ${s.clock}", s.clock < until + shot + 1_000)
        }
        // A page that answers only then isn't looked at.
        var clock = 0L
        val late = FrameMark.await({ clock += 6_000; intArrayOf(0, 0, 100, 100) }, { _, _ -> error("no screenshot") }, { clock }, { clock += it }, until = 5_000)
        assertEquals("the screen never showed the page's last frame", late.failure)
    }

    /**
     * #3504 itself: the capture starts with HA's camera controls on the screen. The first frozen probe hides them on the
     * page, and the screen follows [lag] later. The picture kept after the wait has neither them nor the mark; one taken
     * right after the page hid them still has them.
     */
    @Test fun thePictureKeptHasNeitherTheCamerasControlsNorTheMark() {
        val white = 0xFFFFFFFF.toInt()
        val box = intArrayOf(40, 60, 1539, 1076)
        for (lag in listOf(900L, 12_000L)) {
            var clock = 0L
            val page = arrayListOf(Triple(-lag, true, false)) // when, the controls, the mark
            fun picture(): (Int, Int) -> Int {
                val (_, controls, mark) = page.last { it.first + lag <= clock }
                return { x, y ->
                    if (mark && x in 779 until 839 && y in 568 until 628) magenta else if (controls && y in 1040 until 1100 && x % 200 < 48) white else video
                }
            }
            fun controlsOn(p: (Int, Int) -> Int) = (box[0] until box[0] + box[2]).any { p(it, 1060) == white }
            assertTrue("they show as it starts", controlsOn(picture()))
            var tooSoon = false
            val wait = FrameMark.await(
                ask = { mark -> clock += 200; page += Triple(clock, false, mark); tooSoon = tooSoon || controlsOn(picture()); box },
                pixel = { x, y -> clock += 300; picture()(x, y) },
                now = { clock }, sleep = { clock += it }, until = 40_000,
            )
            clock += 300
            val kept = picture()
            assertTrue("lag $lag: a picture taken without the wait still had them", tooSoon)
            assertEquals("lag $lag", null, wait.problem(box, 1620, 1200, kept))
            assertFalse("lag $lag: the controls", controlsOn(kept))
        }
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
        // What a camera films can have the color: a dot, a thin line, a small sign.
        for ((w, h) in listOf(1 to 1, 1000 to 9, 9 to 900, 24 to 24)) {
            assertEquals("$w x $h of its color", null, passed.problem(box, 1620, 8100) { x, y -> if (x in 400 until 400 + w && y in 300 until 300 + h) magenta else video })
        }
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
