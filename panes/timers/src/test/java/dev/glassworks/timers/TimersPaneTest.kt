/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import org.junit.Assert.assertFalse
import android.app.Application
import dev.glassworks.pane.PanelEvent
import dev.glassworks.pane.PanelTimer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import dev.glassworks.TimerBoard
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TimersPaneTest {
    private val jobs = ArrayList<CompletableFuture<Unit>>()
    private var played = 0
    private var silenced = 0
    private var woke = 0
    private var changed = 0
    private var used = 0
    private var lit = true

    private val pane = TimersPane(
        chimes = TimerChimes(
            schedule = { _, _ -> CompletableFuture<Unit>().also { jobs += it } as Future<*> },
            play = { played++; 0 },
            silence = { silenced++ },
        ),
        ui = { it() },
        wakeScreen = { woke++ },
        screenChanged = { changed++ },
        screenUsed = { used++ },
        screenOn = { lit },
    )

    @Before fun setUp() = TimerBoard.reset()
    @After fun tearDown() = TimerBoard.reset()

    @Test
    fun aFinishedTimerShowsTheDoneScreenWakesTheScreenAndChimes() {
        pane.onEvent(PanelEvent.TimerFinished("Pasta"))
        assertEquals(listOf("Pasta"), TimerBoard.done.map { it.name })
        assertEquals(1, woke)
        assertEquals(1, changed)
        assertEquals(1, played)
        assertEquals("the next chime", 1, jobs.size)
    }

    @Test
    fun theFinishedTimerKeepsItsLengthFromTheList() {
        pane.onEvent(PanelEvent.TimersChanged(listOf(PanelTimer("a", "Pasta", 600, 0, true))))
        pane.onEvent(PanelEvent.TimerFinished("Pasta"))
        pane.onEvent(PanelEvent.TimersChanged(emptyList()))
        assertEquals(600, TimerBoard.done.single().totalSeconds)
        assertTrue(TimerBoard.timers.isEmpty())
    }

    @Test
    fun changedTimersFeedTheBoardAndRefreshTheScreen() {
        pane.onEvent(PanelEvent.TimersChanged(listOf(PanelTimer("b", " Eggs ", 420, 220, true), PanelTimer("a", "", 60, 30, false))))
        assertEquals(listOf("a", "b"), TimerBoard.timers.map { it.id })
        assertEquals("Eggs", TimerBoard.timers.last().name)
        assertEquals(1, changed)
        assertEquals(0, woke)
        assertEquals(0, played)
    }

    @Test
    fun tappingTheDoneScreenStopsTheChimesStillToCome() {
        pane.start()
        pane.onEvent(PanelEvent.TimerFinished("Pasta"))
        TimerBoard.dismissFinished()
        assertEquals(1, silenced)
        assertTrue(jobs.all { it.isCancelled })
    }

    @Test
    fun withoutStartATapDoesNotTouchTheChimes() {
        pane.onEvent(PanelEvent.TimerFinished("Pasta"))
        TimerBoard.dismissFinished()
        assertEquals(0, silenced)
    }

    @Test
    fun stopDropsTheDismissHookAndSilencesTheChimes() {
        pane.start()
        assertNotNull(TimerBoard.onDismissed)
        pane.onEvent(PanelEvent.TimerFinished("Pasta"))
        pane.stop()
        assertNull(TimerBoard.onDismissed)
        assertEquals(1, silenced)
        assertTrue(jobs.all { it.isCancelled })
    }

    @Test
    fun eventsOfOtherPanesAreIgnored() {
        pane.onEvent(PanelEvent.SettingChanged("mic_muted"))
        pane.onEvent(PanelEvent.SpeakerClaimed(true))
        assertEquals(0, played + woke + changed + silenced)
        assertTrue(TimerBoard.done.isEmpty() && TimerBoard.timers.isEmpty())
    }

    /** #5333: what a tap does, whatever finished, and only once: the next wake word is Assist's. */
    @Test
    fun theWakeWordDismissesTheDoneScreenOnceAsATapDoes() {
        pane.start()
        assertFalse("nothing finished", pane.dismissByWakeWord())
        pane.onEvent(PanelEvent.TimerFinished("Pasta"))
        pane.onEvent(PanelEvent.TimerFinished("Eggs"))
        val before = changed
        assertTrue(pane.dismissByWakeWord())
        assertTrue(TimerBoard.done.isEmpty())
        assertEquals(1, silenced)
        assertTrue(jobs.all { it.isCancelled })
        assertEquals("the screen hears of it", before + 1, changed)
        assertEquals("its idle time starts over", 1, used)
        assertFalse(pane.dismissByWakeWord())
        assertEquals(1, silenced)
        assertEquals(1, used)
    }

    /** The idle timeout can end before the minute does: a timer nobody sees or hears doesn't swallow a command. */
    @Test
    fun onADarkScreenTheWakeWordStopsTheChimesButNotASilentTimer() {
        pane.start()
        lit = false
        pane.onEvent(PanelEvent.TimerFinished("Pasta"))
        assertTrue("still ringing", pane.dismissByWakeWord())
        assertEquals(1, silenced)
        pane.onEvent(PanelEvent.TimerFinished("Eggs"))
        pane.stop() // the chimes are over
        assertFalse(pane.dismissByWakeWord())
        assertEquals(listOf("Eggs"), TimerBoard.done.map { it.name })
    }
}
