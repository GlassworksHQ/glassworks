/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.app.Application
import dev.glassworks.TimerBoard
import dev.glassworks.assist.TimerSession
import dev.glassworks.esphome.ActionCall
import dev.glassworks.esphome.ActionResponse
import dev.glassworks.esphome.ApiAction
import dev.glassworks.esphome.HomeAssistantEvent
import dev.glassworks.pane.PanelEvent
import dev.glassworks.pane.PanelTimer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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

    private fun pane() = TimersPane(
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
    private val pane = pane()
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
            override fun unheard(timers: List<PanelTimer>) = Unit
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

    // ---- a call comes before a finished timer

    private val kept = ArrayList<String>()
    private val told = ArrayList<List<String>>()
    private val session = object : TimerSession {
        override fun delivered(ids: List<String>) { kept -= ids.toSet(); told += ids }
        override fun stopTimer(id: String, silenceOnly: Boolean) { kept -= id }
        override fun unheard(timers: List<PanelTimer>) { kept += timers.map { it.id } }
        override fun removePaused(id: String) = error("nothing is paused here")
    }

    @Test
    fun aCallCutsTheChimesAndTheyStartOverOnceItEnds() {
        pane.onEvent(session)
        loud = true
        pane.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        val at = TimerBoard.done.single().at
        pane.onEvent(PanelEvent.CallShowing(true))
        pane.onEvent(PanelEvent.CallShowing(true)) // its card was drawn again
        assertEquals("cut off", 1, silenced)
        assertTrue(jobs.all { it.isCancelled })
        assertEquals("written down again: a restart rings it", listOf("p"), kept)
        assertFalse("its minute waits", TimerBoard.expire(at + 10 * TimerBoard.DONE_HOLD_MS))
        assertEquals(1, woke)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(5))
        pane.onEvent(PanelEvent.CallShowing(false))
        pane.onEvent(PanelEvent.CallShowing(false))
        assertEquals("it rings again, once", 2, played)
        assertEquals("all of its chimes", 1, jobs.count { !it.isCancelled })
        assertEquals("the screen comes on for it", 2, woke)
        assertTrue("heard now", kept.isEmpty())
        val back = TimerBoard.done.single().at
        assertFalse("a whole minute", TimerBoard.expire(back + TimerBoard.DONE_HOLD_MS - 1))
        assertTrue(back >= at + 5 * 60_000)
        assertTrue(TimerBoard.expire(back + TimerBoard.DONE_HOLD_MS))
    }

    /** All of its chimes were over: the call cuts nothing off, so nothing rings after it, here or after a restart. */
    @Test
    fun aTimerThatHasRungStaysSilentAfterACall() {
        val due = ArrayDeque<() -> Unit>()
        var heard: (() -> Unit)? = null
        val pane = TimersPane(
            TimerChimes({ _, run -> due += run; CompletableFuture<Unit>() }, { h -> played++; if (loud) h() else heard = h; 0 }, { silenced++ }),
            { it() }, { woke++ }, { changed++ }, { used++ }, { lit }, report = { events += it },
        )
        fun chimes() { while (due.isNotEmpty()) due.removeFirst()() }
        fun call(during: () -> Unit = {}) { pane.onEvent(PanelEvent.CallShowing(true)); during(); pane.onEvent(PanelEvent.CallShowing(false)) }
        pane.onEvent(session)
        loud = true
        pane.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        chimes()
        assertEquals(TimerChimes.COUNT, played)
        val told = events.size
        TimerBoard.setView(true); org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(5)); TimerBoard.setView(false)
        repeat(2) { call { assertTrue("not written down as unheard", kept.isEmpty()) } }
        assertEquals("the last one may still have sounded", 2, silenced)
        assertEquals(TimerChimes.COUNT to told, played to events.size)
        assertEquals("it's still on screen", listOf("Pasta"), TimerBoard.done.map { it.name })

        // Another one that ends during a call rings after it, unless somebody has ended it by then.
        call { pane.onEvent(PanelEvent.TimerFinished("Eggs", "e")); TimerBoard.dismiss("e") }
        assertEquals(TimerChimes.COUNT, played)
        call { pane.onEvent(PanelEvent.TimerFinished("Eggs", "e")) }
        chimes()
        assertEquals(2 * TimerChimes.COUNT, played)

        // Its chimes are over and nobody could hear them, or the sound of the only one was still to come: it rings again.
        TimerBoard.dismiss("p"); TimerBoard.dismiss("e")
        loud = false
        for (missed in listOf<Long?>(null, 3_600_001)) {
            played = 0
            pane.onEvent(PanelEvent.TimerFinished("Rice", "r", missedByMs = missed))
            chimes()
            val before = played
            call { heard!!(); assertEquals(listOf("r"), kept); kept.clear() }
            assertEquals("missed by $missed", before + 1, played)
            due.clear()
            TimerBoard.dismiss("r")
        }
    }

    @Test
    fun whatFinishesDuringACallIsSilentAndThenRingsTogether() {
        pane.onEvent(session)
        loud = true
        lit = false
        pane.onEvent(PanelEvent.CallShowing(true))
        pane.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        pane.onEvent(PanelEvent.TimerFinished("Eggs", "e"))
        pane.onEvent(PanelEvent.TimerFinished("Rice"))
        assertEquals("no sound over the call, and nothing wakes for it", 0 to 0, played to woke)
        assertTrue("nor does Home Assistant hear that it rings: other panels do", events.isEmpty() && told.flatten().isEmpty())
        pane.onEvent(PanelEvent.CallShowing(false))
        assertEquals(listOf("Pasta", "Eggs", "Rice"), TimerBoard.done.map { it.name })
        assertEquals(1, played)
        assertEquals(1, woke)
        assertEquals(listOf(mapOf("timer_ids" to "p,e")), events.map { it.data })
    }

    @Test
    fun homeAssistantStopsATimerThatWaitsForGood() {
        pane.onEvent(session)
        pane.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        pane.onEvent(PanelEvent.CallShowing(true))
        pane.onEvent(PanelEvent.TimerFinished("Eggs", "e"))
        call("dismiss_timer", "p")
        pane.onEvent(PanelEvent.TimersChanged(emptyList(), cancelledId = "e")) // by voice, somewhere else
        pane.onEvent(PanelEvent.CallShowing(false))
        assertEquals("only before the call", 1, played)
        assertTrue(TimerBoard.done.isEmpty() && kept.isEmpty())
        assertEquals(1, woke)

        pane.onEvent(PanelEvent.CallShowing(true))
        pane.onEvent(PanelEvent.TimerFinished("Rice", "r"))
        call("silence_timer", "r") // another room was heard
        pane.onEvent(PanelEvent.CallShowing(false))
        assertEquals("it shows, and stays quiet", 1, played)
        assertEquals(listOf("Rice"), TimerBoard.done.map { it.name })
    }

    /** The end of a call and a timer's own end can meet: it may ring twice, never not at all. */
    @Test
    fun aTimerThatEndsInACallGoneBeforeAnyoneFollowedItStillRings() {
        val waiting = ArrayDeque<() -> Unit>()
        val slow = TimersPane(
            TimerChimes({ _, _ -> CompletableFuture<Unit>() }, { heard -> played++; heard(); 0 }, { silenced++ }),
            { it() }, { woke++ }, { changed++ }, { used++ }, { lit }, later = { waiting += it },
        )
        slow.onEvent(PanelEvent.CallShowing(true))
        slow.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        slow.onEvent(PanelEvent.CallShowing(false))
        assertEquals(0, played)
        while (waiting.isNotEmpty()) waiting.removeFirst()()
        assertEquals(1, played)
    }

    /** The next call starts before anyone followed the end of the first. */
    @Test
    fun twoCallsInARowAreOneWait() {
        val waiting = ArrayDeque<() -> Unit>()
        val slow = TimersPane(
            TimerChimes({ _, _ -> CompletableFuture<Unit>() }, { heard -> played++; heard(); 0 }, { silenced++ }),
            { it() }, { woke++ }, { changed++ }, { used++ }, { lit }, later = { waiting += it },
        )
        fun follow() { while (waiting.isNotEmpty()) waiting.removeFirst()() }
        slow.onEvent(session)
        slow.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        slow.onEvent(PanelEvent.CallShowing(true))
        follow()
        slow.onEvent(PanelEvent.CallShowing(false))
        slow.onEvent(PanelEvent.CallShowing(true))
        follow()
        assertEquals("not over the second call", 1, played)
        assertEquals(setOf("p"), kept.toSet())
        slow.onEvent(PanelEvent.CallShowing(false))
        follow()
        assertEquals(2, played)
        assertTrue(kept.isEmpty())
    }

    /** The board is the whole app's. A pane that stops in the middle of a call mustn't leave every later timer silent. */
    @Test
    fun aPaneThatStopsDuringACallLeavesNothingWaiting() {
        pane.onEvent(PanelEvent.CallShowing(true))
        pane.stop()
        val next = pane()
        next.start()
        next.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        assertFalse(TimerBoard.waits)
        assertEquals(1, played)
    }

    /** Assist turned off and on tells again what nobody has heard: one timer, named once. */
    @Test
    fun aTimerToldAgainWhileItWaitsIsStillOne() {
        pane.onEvent(session)
        pane.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        pane.onEvent(PanelEvent.CallShowing(true))
        pane.onEvent(PanelEvent.TimerFinished("Pasta", "p", missedByMs = 5_000))
        pane.onEvent(PanelEvent.TimerFinished("Rice"))
        pane.onEvent(PanelEvent.TimerFinished("Rice"))
        assertEquals("without an id nobody can tell", listOf("Pasta", "Rice", "Rice"), TimerBoard.done.map { it.name })
        pane.onEvent(PanelEvent.CallShowing(false))
        assertEquals(2, played)
    }

    /** Nobody sees or hears it: the word is for the assistant, and the timer isn't ended by it. */
    @Test
    fun theWakeWordLeavesATimerThatWaitsAlone() {
        pane.start()
        pane.onEvent(PanelEvent.CallShowing(true))
        pane.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        assertFalse(pane.dismissByWakeWord())
        pane.onEvent(PanelEvent.CallShowing(false))
        assertEquals(1, TimerBoard.done.size)
        TimerBoard.setView(true)
        assertTrue("it can be heard behind a notification's view", pane.dismissByWakeWord())
    }

    /** Under a notification's view it rings as usual: only its screen and its minute wait. */
    @Test
    fun aNotificationsViewLeavesTheChimesAlone() {
        pane.onEvent(session)
        loud = true
        TimerBoard.setView(true)
        pane.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        assertEquals(1 to 1, played to woke)
        val at = TimerBoard.done.single().at
        assertFalse(TimerBoard.expire(at + 10 * TimerBoard.DONE_HOLD_MS))
        TimerBoard.setView(false, at + 300_000)
        assertEquals("not again", 1, played)
        assertFalse(TimerBoard.expire(at + 300_000 + TimerBoard.DONE_HOLD_MS - 1))
        assertTrue(TimerBoard.expire(at + 300_000 + TimerBoard.DONE_HOLD_MS))
    }

    /** The sound starts a moment after the timer ends, and the view over it can close in between. */
    @Test
    fun aChimeHeardAfterAViewClosedIsStillThatTimers() {
        var heard: (() -> Unit)? = null
        val pane = TimersPane(
            TimerChimes({ _, _ -> CompletableFuture<Unit>() }, { h -> heard = h; 0 }, { silenced++ }),
            { it() }, { woke++ }, { changed++ }, { used++ }, { lit }, report = { events += it },
        )
        pane.onEvent(session)
        TimerBoard.setView(true)
        pane.onEvent(PanelEvent.TimerFinished("Pasta", "p"))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(200))
        TimerBoard.setView(false)
        heard!!()
        assertEquals(listOf(listOf("p")), told)
        assertEquals(listOf(mapOf("timer_ids" to "p")), events.map { it.data })
        // One with its id that ends later is another, which this sound wasn't for.
        TimerBoard.finished("Pasta", id = "p")
        heard!!()
        assertEquals(1, events.size)
    }
}
