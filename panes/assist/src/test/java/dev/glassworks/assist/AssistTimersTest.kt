/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Application
import dev.glassworks.esphome.TimerEventType
import dev.glassworks.pane.PanelEvent
import dev.glassworks.pane.PanelTimer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.util.concurrent.CompletableFuture

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssistTimersTest {
    private var elapsed = 100_000L
    private var wall = 100_000_000L
    private var boot = 1
    private val file = File(RuntimeEnvironment.getApplication().noBackupFilesDir, "countdowns")
    private val events = mutableListOf<PanelEvent>()
    private val finishes get() = events.filterIsInstance<PanelEvent.TimerFinished>()
    private val running get() = events.filterIsInstance<PanelEvent.TimersChanged>().last().timers
    private var next = {}
    private var delay = -1L
    private fun start() = AssistTimers(
        TimerStore(file, { boot.toString() }, { wall }), { elapsed }, { events += it },
        schedule = { ms, task -> delay = ms; next = task; CompletableFuture<Unit>() },
    ).also { it.restore() }

    private fun AssistTimers.tea(left: Int, active: Boolean = true, type: Int = TimerEventType.STARTED) =
        onTimer(type, "tea", "Tea", 60, left, active)

    @Test fun disconnectedBeforeZeroAndHomeAssistantRestartingBothLeaveTheCountdownRunning() {
        val timers = start()
        timers.tea(60)
        assertEquals(62_000L, delay)
        wall += 86_400_000L
        elapsed += 61_999
        next()
        assertTrue(finishes.isEmpty())
        assertEquals(0, running.single().secondsLeft)
        assertEquals(1L, delay)
        elapsed++
        next()
        assertEquals(listOf("tea"), finishes.map { it.id })
        assertTrue(running.isEmpty())
        timers.tea(0, false, TimerEventType.FINISHED)
        assertEquals(1, finishes.size)
    }

    @Test fun aFailedWriteKeepsTheFileFromBefore() {
        val store = TimerStore(file, { boot.toString() }, { wall })
        fun tea(id: String) = Countdown(PanelTimer(id, "Tea", 60, 60, true, elapsed + 60_000))
        store.save(elapsed, listOf(tea("before")), listOf("old"))
        val kept = file.readText()
        // AtomicFile writes beside the file first: a folder of that name stops it.
        val beside = File("${file.path}.new").apply { mkdirs() }
        store.save(elapsed, listOf(tea("after")), emptyList())
        assertEquals(kept, file.readText())
        assertEquals(listOf("before"), store.read(elapsed)!!.timers.map { it.timer.id })
        beside.delete()
        store.save(elapsed, listOf(tea("after")), emptyList())
        assertEquals(listOf("after"), store.read(elapsed)!!.timers.map { it.timer.id })
    }

    @Test fun homeAssistantInsideTheGraceRingsImmediatelyWithTheUsualTextAndOnlyOnce() {
        val timers = start()
        timers.tea(2)
        val pending = next
        elapsed += 3_500
        pending()
        assertTrue(finishes.isEmpty())
        timers.tea(0, false, TimerEventType.FINISHED)
        assertEquals(PanelEvent.TimerFinished("Tea", "tea", totalSeconds = 60), finishes.single())
        pending()
        assertEquals(1, finishes.size)
        assertTrue(running.isEmpty())
    }

    @Test fun cancellationOrPauseWinsAgainstAnAlreadyQueuedDeadlineAndRestartCanRingAgain() {
        val timers = start()
        timers.tea(5)
        elapsed += 6_000
        next()
        timers.tea(2, false, TimerEventType.UPDATED)
        next()
        assertEquals(2, running.single().secondsLeft)
        timers.tea(20, true, TimerEventType.UPDATED)
        val beforeExtension = next
        elapsed += 21_000
        next()
        timers.tea(30, true, TimerEventType.UPDATED)
        elapsed += 10_000
        beforeExtension()
        assertEquals(22_000L, delay)
        elapsed += 21_999
        next()
        timers.tea(0, false, TimerEventType.CANCELLED)
        elapsed++
        next()
        timers.tea(0, false, TimerEventType.FINISHED)
        assertTrue(finishes.isEmpty())
        timers.tea(1)
        elapsed += 3_000
        next()
        assertEquals(1, finishes.size)
    }

    @Test fun twoTimersWithinOneGraceEachGetTheirOwnDeadline() {
        val timers = start()
        timers.tea(10)
        elapsed += 1_500
        timers.onTimer(TimerEventType.STARTED, "two", "Tea", 8, 8, true)
        assertEquals(10_000L, delay)
        elapsed += 10_000
        next()
        assertEquals(listOf("two"), finishes.map { it.id })
        assertEquals(500L, delay)
        assertEquals(0, running.single().secondsLeft)
        elapsed += delay
        next()
        assertEquals(listOf("two", "tea"), finishes.map { it.id })
        assertTrue(running.isEmpty())
    }

    @Test fun sameBootIgnoresAWallClockJumpAndAStaleTaskAfterStop() {
        val timers = start()
        timers.tea(60)
        val stale = next
        timers.stop()
        elapsed += 4_123
        wall -= 3_600_000
        start()
        assertEquals(57_877L, delay)
        elapsed += delay
        stale()
        assertTrue(finishes.isEmpty())
        next()
        assertEquals(1, finishes.size)
    }

    @Test fun homeAssistantCanResumeATimerAfterThePanelHasAlreadyRung() {
        val timers = start()
        timers.tea(1)
        elapsed += 3_000
        next()
        timers.tea(4, false, TimerEventType.UPDATED)
        elapsed += 20_000
        timers.tea(4, true, TimerEventType.UPDATED)
        assertEquals(6_000L, delay)
        elapsed += delay
        next()
        assertEquals(listOf("tea", "tea"), finishes.map { it.id })
    }

    @Test fun aRebootBeforeTheClockIsSetCannotPostponeAnAlarmForYears() {
        val timers = start()
        timers.tea(30)
        timers.stop()
        boot++
        elapsed = 5_000
        wall = 5_000
        start()
        assertEquals(32_000L, delay)
    }

    @Test fun aRestoreWithinGraceWaitsOnlyTheRemainderAndMeasuresFromTheRealEnd() {
        val timers = start()
        timers.tea(10)
        timers.stop()
        elapsed += 11_250
        start()
        assertTrue(finishes.isEmpty())
        assertEquals(0, running.single().secondsLeft)
        assertEquals(750L, delay)
        elapsed += delay
        next()
        assertEquals(2_000L, finishes.single().missedByMs)
    }

    @Test fun theBlueprintsShortTimerInAnotherRoomRingsOnceOnTheExplicitFinish() {
        val timers = start()
        val name = "Tea\u00a0· Kitchen"
        timers.onTimer(TimerEventType.STARTED, "copy", name, 60, 60, true)
        val pending = next
        elapsed += 25
        timers.onTimer(TimerEventType.FINISHED, "copy", name, 60, 0, false)
        assertEquals(PanelEvent.TimerFinished(name, "copy", totalSeconds = 60), finishes.single())
        elapsed += 62_000
        pending()
        assertEquals(1, finishes.size)
    }

    @Test fun afterRebootTheWallDeadlineRecoversTheAgeAndPausedTimersStayPaused() {
        val timers = start()
        timers.tea(60)
        timers.onTimer(TimerEventType.STARTED, "rice", "Rice", 90, 17, false)
        timers.stop()
        boot++
        elapsed = 250_000
        wall += 3_660_001
        start()
        assertEquals(3_600_001L, finishes.single().missedByMs)
        assertEquals(17, running.single().secondsLeft)
        assertTrue(!running.single().active)
    }

    private val day = 86_400_000L
    private fun AssistTimers.pausedRice() = onTimer(TimerEventType.UPDATED, "rice", "Rice", 90, 17, false)
    private fun AssistTimers.daysLater(ms: Long) { wall += ms; elapsed += ms; checkClock() }

    @Test fun aPausedTimerNobodyTouchesGoesAfterADayWhileTheAppRuns() {
        wall = 1_800_000_000_000
        val timers = start()
        timers.tea(200_000)
        timers.pausedRice()
        timers.daysLater(day - 1)
        assertEquals(listOf("tea", "rice"), running.map { it.id })
        timers.pausedRice() // changed again: another day
        timers.daysLater(day - 1)
        assertEquals(listOf("tea", "rice"), running.map { it.id })
        timers.daysLater(1)
        assertEquals("a running one stays", listOf("tea"), running.map { it.id })
        assertTrue(!file.readText().contains("Rice"))
        assertTrue(finishes.isEmpty())
    }

    @Test fun aPausedTimerADayOldIsNotRestored() {
        wall = 1_800_000_000_000
        start().apply { pausedRice(); stop() }
        boot++
        elapsed = 5_000
        wall += day
        start()
        assertTrue(running.isEmpty())
        assertTrue(!file.readText().contains("Rice"))
    }

    @Test fun aPausedTimerFromAnOlderAppGetsADayFromTheFirstRead() {
        wall = 1_800_000_000_000
        start().apply { pausedRice(); stop() }
        file.writeText(org.json.JSONObject(file.readText()).apply { getJSONArray("timers").getJSONObject(0).remove("pausedAt") }.toString())
        wall += 10 * day
        start().apply { assertEquals(listOf("rice"), running.map { it.id }); stop() }
        wall += day - 1
        start().apply { assertEquals(listOf("rice"), running.map { it.id }); stop() }
        wall++
        start()
        assertTrue(running.isEmpty())
    }

    @Test fun aClockThatIsSetLateStartsThePausedTimersDayThen() {
        wall = 5_000
        val timers = start()
        timers.pausedRice()
        wall = 1_800_000_000_000
        timers.checkClock()
        assertEquals(listOf("rice"), running.map { it.id })
        timers.daysLater(day)
        assertTrue(running.isEmpty())
    }

    @Test fun aPausedTimerTakenOffThePanelStillRingsIfHomeAssistantGoesOnWithIt() {
        val timers = start()
        timers.tea(60)
        timers.pausedRice()
        timers.removePaused("tea")
        next()
        assertEquals("a running one can't be taken off", listOf("tea", "rice"), running.map { it.id })
        timers.removePaused("rice")
        next()
        assertEquals(listOf("tea"), running.map { it.id })
        assertTrue(!file.readText().contains("Rice"))
        // Resumed while the panel was offline: only the end arrives.
        timers.onTimer(TimerEventType.FINISHED, "rice", "Rice", 90, 0, false)
        assertEquals(listOf("rice"), finishes.map { it.id })
    }

    @Test fun anEarlyFinishIsStillRecoverableUntilTheFirstSound() {
        val timers = start()
        timers.tea(60)
        timers.tea(0, false, TimerEventType.FINISHED)
        timers.stop()
        elapsed += 400
        events.clear()
        start()
        assertEquals(400L, finishes.single().missedByMs)
    }

    @Test fun aFinishWithoutAnIdRingsButCannotRetryOnRestart() {
        val timers = start()
        timers.onTimer(TimerEventType.FINISHED, "", "Tea", 60, 0, false)
        assertEquals(1, finishes.size)
        timers.stop()
        start()
        assertEquals(1, finishes.size)
    }

    @Test fun acknowledgmentsWriteOnTheWorkerAndCannotOverwriteANewerChange() {
        val timers = start()
        timers.tea(0, false, TimerEventType.FINISHED)
        val before = file.readText()
        timers.delivered(listOf("tea"))
        assertEquals(before, file.readText())
        assertEquals(0L, delay)
        val save = next
        timers.tea(60)
        save()
        val started = file.readText()
        timers.stopTimer("tea", silenceOnly = false)
        assertEquals(started, file.readText())
        assertEquals(0L, delay)
        next()
        assertTrue(started != file.readText())
        timers.stop()
        start()
        assertTrue(running.isEmpty())
    }

    @Test fun pendingFinishesExpireOneDayAfterTheRealDeadlineEvenAfterRestart() {
        val timers = start()
        timers.tea(0, false, TimerEventType.FINISHED)
        timers.stop()
        elapsed += 86_399_999
        start().stop()
        assertEquals(2, finishes.size)
        elapsed += 2
        start()
        assertEquals(2, finishes.size)
        assertTrue(!file.readText().contains("Tea"))
    }

    @Test fun aPendingFinishAlsoExpiresWhileThePanelStaysOn() {
        val timers = start()
        timers.tea(0, false, TimerEventType.FINISHED)
        elapsed += 86_400_001
        timers.checkClock()
        assertTrue(!file.readText().contains("Tea"))
    }

    @Test fun theFirstMessageAfterClockSyncRecoversTheTrueDeadlineEvenAfterAnotherAppRestart() {
        val timers = start()
        timers.tea(60)
        timers.stop()
        boot++
        elapsed = 2_000
        wall = 2_000
        start().stop()
        val restarted = start()
        wall = 100_072_000
        elapsed += 1_000
        restarted.onTimer(TimerEventType.STARTED, "rice", "Rice", 120, 120, true)
        assertEquals(12_000L, finishes.single().missedByMs)
        assertEquals(listOf("rice"), running.map { it.id })
    }

    @Test fun aCorrectedClockShortensTheCountdownJustOnce() {
        val timers = start()
        timers.tea(60)
        timers.stop()
        boot++
        elapsed = 2_000
        wall = 2_000
        start()
        wall = 100_040_000
        next()
        assertEquals(22_000L, delay)
        wall += 86_400_000
        elapsed += 1_000
        next()
        assertTrue(finishes.isEmpty())
        assertEquals(21_000L, delay)
    }

    @Test fun theWatchdogRingsAsSoonAsTheClockShowsTheTimerHasEnded() {
        val timers = start()
        timers.tea(60)
        timers.stop()
        boot++
        elapsed = 2_000
        wall = 2_000
        val restarted = start()
        restarted.checkClock()
        assertTrue(finishes.isEmpty())
        wall = 100_060_500
        restarted.checkClock()
        assertEquals(500L, finishes.single().missedByMs)
        restarted.checkClock()
        next()
        assertEquals(1, finishes.size)
    }

    /** A call cut its chimes off. The app can restart before it's over. */
    @Test fun aTimerCutOffByACallRingsAfterARestartUnlessSomebodyEndedIt() {
        fun ringing(): AssistTimers {
            events.clear()
            val timers = start()
            timers.tea(60)
            timers.tea(0, false, TimerEventType.FINISHED)
            timers.delivered(listOf("tea"))
            next()
            timers.unheard(listOf(PanelTimer("tea", "Tea", 60, 0, true), PanelTimer("", "No id", 60, 0, true)))
            next()
            events.clear()
            return timers
        }
        ringing()
        elapsed += 90_000
        start()
        assertEquals(listOf("tea"), finishes.map { it.id })
        assertEquals("Tea" to 60, finishes.single().let { it.name to it.totalSeconds })
        for (end in listOf<(AssistTimers) -> Unit>({ it.stopTimer("tea", false) }, { it.delivered(listOf("tea")) })) {
            end(ringing())
            next()
            events.clear()
            start()
            assertTrue(finishes.isEmpty())
        }
    }
}
