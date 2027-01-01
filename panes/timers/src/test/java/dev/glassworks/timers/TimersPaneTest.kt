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
import dev.glassworks.esphome.ActionCall
import dev.glassworks.esphome.ActionResponse
import dev.glassworks.esphome.ApiAction
import dev.glassworks.esphome.HomeAssistantEvent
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
    private var loud = false

    private val pane = TimersPane(
        chimes = TimerChimes(
            schedule = { _, _ -> CompletableFuture<Unit>().also { jobs += it } as Future<*> },
            play = { heard -> played++; if (loud) heard(); 0 },
            silence = { silenced++ },
        ),
        ui = { it() },
        wakeScreen = { woke++ },
        screenChanged = { changed++ },
        screenUsed = { used++ },
        screenOn = { lit },
        report = { events += it },
    )
    private val events = ArrayList<HomeAssistantEvent>()

    /** Home Assistant calls the pane's action [name]. */
    private fun call(name: String, id: String) {
        val action = pane.entities().single { it.objectId == name } as ApiAction
        assertNull(action.invoke(ActionCall(action, mapOf("timer_id" to id), false)))
    }

    @Before fun setUp() = TimerBoard.reset()
    @After fun tearDown() = TimerBoard.reset()

    @Test
    fun anOldTimerChimesOnlyOnceAndStillGetsANewMinuteOnScreen() {
        pane.start()
        loud = true
        pane.onEvent(PanelEvent.TimerFinished("Rice", "r", missedByMs = 3_600_001, totalSeconds = 600))
        assertEquals(1, played)
        assertTrue(jobs.isEmpty())
        assertEquals(1, woke)
        assertTrue(TimerBoard.done.single().silenced)
        assertFalse(TimerBoard.expire())
        pane.onEvent(PanelEvent.TimerFinished("Tea", "t", missedByMs = 3_600_000, totalSeconds = 60))
        assertEquals(2, played)
        assertEquals(1, jobs.size)
        assertEquals(listOf(mapOf("timer_ids" to "r"), mapOf("timer_ids" to "t")), events.map { it.data })
        assertEquals(listOf("Rice", "Tea"), TimerBoard.done.map { it.name })
        assertTrue(pane.dismissByWakeWord())
        assertTrue(jobs.all { it.isCancelled })
    }

    @Test
    fun takingAPausedTimerOffThePanelIsAssistsToDoAndHomeAssistantHearsNothing() {
        val removed = ArrayList<String>()
        pane.onEvent(object : dev.glassworks.assist.TimerSession {
            override fun delivered(ids: List<String>) = Unit
            override fun stopTimer(id: String, silenceOnly: Boolean) = Unit
            override fun removePaused(id: String) { removed += id }
        })
        TimerBoard.onRemove!!("t")
        assertEquals(listOf("t"), removed)
        assertTrue(events.isEmpty())
        pane.stop()
        assertNull(TimerBoard.onRemove)
    }

    @Test
    fun aCorrectionFromHomeAssistantStopsOnlyTheSupersededAlarm() {
        pane.start()
        pane.onEvent(PanelEvent.TimerFinished("Tea", "t"))
        pane.onEvent(PanelEvent.TimerFinished("Rice", "r"))
        val paused = listOf(PanelTimer("t", "Tea", 60, 15, false))
        pane.onEvent(PanelEvent.TimersChanged(paused))
        assertEquals(listOf("r"), TimerBoard.done.map { it.id })
        assertEquals(0, silenced)
        pane.onEvent(PanelEvent.TimersChanged(paused, cancelledId = "r"))
        assertTrue(TimerBoard.done.isEmpty())
        assertEquals(1, silenced)
        assertTrue(events.isEmpty())
    }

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

    // ---- Home Assistant ends one, and hears of one that ended here (#5424)

    /** The names and argument the blueprint calls, for Home Assistant alone, which waits for the answer. */
    @Test
    fun theActionsAreTheOnesTheBlueprintCalls() {
        val actions = pane.entities().map { it as ApiAction }
        assertEquals(listOf("dismiss_timer", "silence_timer"), actions.map { it.objectId })
        for (a in actions) {
            assertEquals(listOf("timer_id"), a.args.map { it.name })
            assertEquals(ActionResponse.STATUS, a.supportsResponse)
            assertTrue("${a.objectId} takes the API key only", a.authOnly)
        }
    }

    @Test
    fun aTapAndTheWakeWordTellHomeAssistantOnceWithEveryTimerOnTheScreen() {
        pane.start()
        pane.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        pane.onEvent(PanelEvent.TimerFinished("Eggs", "e"))
        TimerBoard.dismissFinished()
        pane.onEvent(PanelEvent.TimerFinished("Rice", "r"))
        assertTrue(pane.dismissByWakeWord())
        assertEquals(listOf("esphome.timer_dismissed", "esphome.timer_dismissed"), events.map { it.event })
        assertEquals(listOf(mapOf("timer_ids" to "p,e"), mapOf("timer_ids" to "r")), events.map { it.data })
    }

    /** #5424: Home Assistant silences another panel only when this one says so. */
    @Test
    fun itSaysItRingsOnlyWhenTheChimeCanBeHeardAndForTheTimersThatStillRing() {
        pane.start()
        pane.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        assertEquals("sound off, volume 0 or a busy speaker", emptyList<HomeAssistantEvent>(), events)
        loud = true
        pane.onEvent(PanelEvent.TimerFinished("Eggs", "e"))
        call("silence_timer", "p")
        pane.onEvent(PanelEvent.TimerFinished("Rice", "r"))
        assertEquals(listOf("esphome.timer_ringing", "esphome.timer_ringing"), events.map { it.event })
        assertEquals(listOf(mapOf("timer_ids" to "p,e"), mapOf("timer_ids" to "e,r")), events.map { it.data })
    }

    /** Otherwise the first panel whose minute is over would end the timer on one that rang later. */
    @Test
    fun itsMinuteRunningOutAndHomeAssistantsOwnDismissalAreNotReported() {
        pane.start()
        pane.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        assertTrue(TimerBoard.expire(TimerBoard.done.single().at + TimerBoard.DONE_HOLD_MS))
        pane.onEvent(PanelEvent.TimerFinished("Eggs", "e"))
        call("dismiss_timer", "e")
        pane.onEvent(PanelEvent.TimerFinished("Rice")) // no id: nothing Home Assistant could look up
        TimerBoard.dismissFinished()
        assertEquals(emptyList<HomeAssistantEvent>(), events)
    }

    @Test
    fun homeAssistantDismissesATimerAndTheChimesStopWithTheLastOne() {
        pane.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        pane.onEvent(PanelEvent.TimerFinished("Eggs", "e"))
        val before = changed
        call("dismiss_timer", "e")
        assertEquals(listOf("Pasta"), TimerBoard.done.map { it.name })
        assertEquals("Pasta still rings", 0, silenced)
        assertFalse(jobs.last().isCancelled)
        assertEquals("the screen hears of it", before + 1, changed)
        call("dismiss_timer", "p")
        assertTrue(TimerBoard.done.isEmpty())
        assertEquals(1, silenced)
        assertTrue(jobs.all { it.isCancelled })
    }

    /** The list is cleared first and the chimes hear of it after: a timer can finish in between. */
    @Test
    fun aTimerThatFinishesAsAnotherIsStoppedKeepsItsChimes() {
        pane.start()
        pane.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        val toChimes = checkNotNull(TimerBoard.onDismissed)
        TimerBoard.onDismissed = { d ->
            pane.onEvent(PanelEvent.TimerFinished("Eggs", "e"))
            toChimes(d)
        }
        TimerBoard.dismissFinished()
        assertEquals(listOf("Eggs"), TimerBoard.done.map { it.name })
        assertEquals("Eggs still ring", 0, silenced)
        assertFalse(jobs.last().isCancelled)
    }

    @Test
    fun aSilencedTimerStaysOnScreenAndTheNextOneRingsAgain() {
        pane.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        call("silence_timer", "p")
        assertEquals(listOf("Pasta"), TimerBoard.done.map { it.name })
        assertEquals(1, silenced)
        assertTrue(jobs.all { it.isCancelled })
        pane.onEvent(PanelEvent.TimerFinished("Eggs", "e"))
        assertEquals(2, played)
        assertFalse(jobs.last().isCancelled)
        call("silence_timer", "p")
        assertFalse("Eggs still rings", jobs.last().isCancelled)
    }

    /** Somebody was faster, or its minute is over. A failed call would stop the blueprint before the next panel. */
    @Test
    fun aTimerThatIsGoneIsNoMistakeAndChangesNothing() {
        pane.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        val before = changed
        call("dismiss_timer", "gone")
        call("silence_timer", "gone")
        call("dismiss_timer", "")
        assertEquals(1, TimerBoard.done.size)
        assertEquals(0, silenced)
        assertEquals(before, changed)
    }
}
