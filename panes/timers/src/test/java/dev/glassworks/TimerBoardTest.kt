/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import dev.glassworks.TimerBoard.Entry

class TimerBoardTest {
    private val t0 = 1_000_000L

    @Before fun setUp() = TimerBoard.reset()
    @After fun tearDown() = TimerBoard.reset()

    @Test
    fun soonestFirstAndSecondsRoundUp() {
        TimerBoard.update(listOf(Entry("a", "Pasta", 600, 492, true), Entry("b", " Eggs ", 420, 220, true), Entry("c", "", 3600, 2691, false)), t0)
        assertEquals(listOf("b", "a", "c"), TimerBoard.timers.map { it.id })
        val eggs = TimerBoard.timers[0]
        assertEquals("Eggs", eggs.name)
        assertEquals(220, eggs.secondsLeft(t0))
        assertEquals(220, eggs.secondsLeft(t0 + 1)) // 219.999 s shows as 220
        assertEquals(219, eggs.secondsLeft(t0 + 1000))
        assertEquals(0, eggs.secondsLeft(t0 + 999_999))
        assertEquals("Timer", TimerBoard.timers[2].label)
    }

    @Test
    fun pausedTimersKeepTheirTimeAndNeverWarmUp() {
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 5, false)), t0)
        val p = TimerBoard.timers.single()
        assertEquals(5, p.secondsLeft(t0 + 60_000))
        assertFalse(p.hot(t0))
        assertEquals(5f / 600f, p.remaining(t0 + 60_000), 1e-6f)
    }

    @Test
    fun lastTenSecondsAreHot() {
        TimerBoard.update(listOf(Entry("a", "Eggs", 420, 11, true)), t0)
        val e = TimerBoard.timers.single()
        assertFalse(e.hot(t0))
        assertTrue(e.hot(t0 + 1_000))
        assertTrue(e.hot(t0 + 11_000))
    }

    @Test
    fun remainingIsAFractionOrFullWhenTheTotalIsUnknown() {
        TimerBoard.update(listOf(Entry("a", "", 600, 300, true), Entry("b", "", 0, 30, true)), t0)
        val byId = TimerBoard.timers.associateBy { it.id }
        assertEquals(0.5f, byId.getValue("a").remaining(t0), 1e-6f)
        assertEquals(1f, byId.getValue("b").remaining(t0), 0f)
        assertEquals(0f, byId.getValue("a").remaining(t0 + 400_000), 0f)
    }

    @Test
    fun finishedTakesTheLengthFromTheLastList() {
        TimerBoard.update(listOf(Entry("a", "Pasta", 600, 0, true), Entry("b", "Pasta", 900, 300, true), Entry("c", "Eggs", 420, 100, true)), t0)
        TimerBoard.finished(" Pasta", t0)
        TimerBoard.finished("Rice", t0 + 5) // not in the list: length unknown
        assertEquals(listOf(TimerBoard.Done("Pasta", 600, t0), TimerBoard.Done("Rice", 0, t0 + 5)), TimerBoard.done)
    }

    /** #5424: ended early by Home Assistant, the one that finished needn't be the one closest to its end. */
    @Test
    fun finishedGoesByItsIdWhenItHasOne() {
        TimerBoard.update(listOf(Entry("a", "", 600, 500, true), Entry("b", "", 300, 100, true)), t0)
        TimerBoard.finished("", t0, "a")
        TimerBoard.finished("", t0, "unknown")
        assertEquals(listOf(TimerBoard.Done("", 600, t0, "a"), TimerBoard.Done("", 0, t0, "unknown")), TimerBoard.done)
    }

    @Test
    fun homeAssistantDismissesOneAndTheOthersStay() {
        var calls = 0
        TimerBoard.onDismissed = { calls++ }
        TimerBoard.finished("Eggs", t0, "e")
        TimerBoard.finished("Pasta", t0, "p")
        TimerBoard.finished("Rice", t0)
        assertFalse(TimerBoard.dismiss("x"))
        assertFalse("no id is nobody's id", TimerBoard.dismiss(""))
        assertTrue(TimerBoard.dismiss("e"))
        assertFalse("only once", TimerBoard.dismiss("e"))
        assertEquals(listOf("Pasta", "Rice"), TimerBoard.done.map { it.name })
        assertEquals("nobody dismissed it here", 0, calls)
    }

    @Test
    fun aSilencedTimerStaysOnScreen() {
        TimerBoard.finished("Eggs", t0, "e")
        assertFalse(TimerBoard.silence("x"))
        assertFalse(TimerBoard.silence(""))
        assertTrue(TimerBoard.silence("e"))
        assertFalse("silent already", TimerBoard.silence("e"))
        assertEquals(listOf(true), TimerBoard.done.map { it.silenced })
    }

    @Test
    fun aDismissalNamesItsTimersAndWhetherAPersonDidIt() {
        val seen = ArrayList<Pair<List<String>, Boolean>>()
        TimerBoard.onDismissed = { d -> seen += d.timers.map { it.id } to d.byPerson }
        TimerBoard.finished("Eggs", t0, "e")
        TimerBoard.finished("Pasta", t0, "p")
        TimerBoard.dismissFinished()
        TimerBoard.finished("Rice", t0, "r")
        TimerBoard.dismissInTime(t0)
        TimerBoard.finished("Tea", t0, "t")
        TimerBoard.expire(t0 + TimerBoard.DONE_HOLD_MS)
        assertEquals(listOf(listOf("e", "p") to true, listOf("r") to true, listOf("t") to false), seen)
    }

    @Test
    fun dismissClearsAndTellsOnlyWhenSomethingWasShown() {
        var calls = 0
        TimerBoard.onDismissed = { calls++ }
        TimerBoard.dismissFinished()
        assertEquals(0, calls)
        TimerBoard.finished("Eggs", t0)
        TimerBoard.finished("Pasta", t0 + 10)
        TimerBoard.dismissFinished()
        assertEquals(1, calls)
        assertTrue(TimerBoard.done.isEmpty())
    }

    @Test
    fun theDoneScreenEndsAMinuteAfterTheLastFinish() {
        TimerBoard.finished("Eggs", t0)
        TimerBoard.finished("Pasta", t0 + 30_000)
        assertFalse(TimerBoard.expire(t0 + 60_000))
        assertFalse(TimerBoard.expire(t0 + 89_999))
        assertTrue(TimerBoard.expire(t0 + 90_000))
        assertTrue(TimerBoard.done.isEmpty())
        assertFalse(TimerBoard.expire(t0 + 200_000))
    }

    @Test
    fun formats() {
        assertEquals("0:07", TimerBoard.format(7))
        assertEquals("10:00", TimerBoard.format(600))
        assertEquals("1:02:15", TimerBoard.format(3735))
        assertEquals("0:00", TimerBoard.format(-3))
    }

    /** The wake word (#5333): it clears everything that finished, once, and only within the minute. */
    @Test
    fun dismissedInTimeOnceForAllThatFinishedAndNeverAfterTheMinute() {
        var calls = 0
        TimerBoard.onDismissed = { calls++ }
        assertFalse(TimerBoard.dismissInTime(t0))
        TimerBoard.finished("Eggs", t0)
        TimerBoard.finished("Pasta", t0 + 30_000)
        assertTrue(TimerBoard.dismissInTime(t0 + 89_999))
        assertTrue(TimerBoard.done.isEmpty())
        assertFalse(TimerBoard.dismissInTime(t0 + 89_999))
        assertEquals(1, calls)
        TimerBoard.finished("Rice", t0)
        assertFalse("its minute is over", TimerBoard.dismissInTime(t0 + 60_000))
        assertTrue("the end is the timeout's", TimerBoard.expire(t0 + 60_000))
        assertEquals(2, calls)
    }

    /** Two wake words, or one and a tap, at the same moment: one of them dismissed it, and the chimes stop once. */
    @Test
    fun ofTwoAtOnceOneDismisses() {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        TimerBoard.onDismissed = { calls.incrementAndGet() }
        repeat(200) {
            TimerBoard.finished("Eggs", t0)
            calls.set(0)
            val barrier = java.util.concurrent.CyclicBarrier(2)
            val won = java.util.concurrent.atomic.AtomicInteger()
            val threads = List(2) { Thread { barrier.await(); if (TimerBoard.dismissInTime(t0)) won.incrementAndGet() }.apply { start() } }
            threads.forEach { it.join(5_000) }
            assertEquals(1, won.get())
            assertEquals(1, calls.get())
        }
    }

    @Test
    fun formatFollowsAppLanguageUnderArabicDefaultLocale() {
        val prev = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG"))
            assertEquals("1:05", TimerBoard.format(65))
            assertEquals("1:01:05", TimerBoard.format(3665))
        } finally {
            java.util.Locale.setDefault(prev)
        }
    }
}
