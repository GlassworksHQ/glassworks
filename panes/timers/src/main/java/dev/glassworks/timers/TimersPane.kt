/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.os.Handler
import dev.glassworks.assist.TimerBatch
import dev.glassworks.assist.TimerSession
import dev.glassworks.audio.MasterVolume
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelEvent
import dev.glassworks.pane.PanelTimer
import dev.glassworks.screen.ScreenPolicy
import dev.glassworks.esphome.ActionArg
import dev.glassworks.esphome.ActionArgType
import dev.glassworks.esphome.ActionResponse
import dev.glassworks.esphome.ApiAction
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.esphome.HomeAssistantEvent
import dev.glassworks.TimerBoard
import dev.glassworks.screen.ScreenReason
import java.util.concurrent.Future

/**
 * Voice timers as a pane: the countdown board, the screen waking when one finishes and the finished
 * chimes. The voice assistant reports timers as [PanelEvent.TimersChanged] and [PanelEvent.TimerFinished].
 *
 * What Home Assistant can't see or do by itself about a finished timer (#5424), for a blueprint that rings it in several rooms:
 * - The action `dismiss_timer` ends the finished timer `timer_id`; `silence_timer` ends its ringing and leaves it on screen. One
 *   that isn't there (any more) is no mistake: somebody was faster, or its minute is over.
 * - The bus event [DISMISSED] says somebody dismissed the done screen here, by a tap or the wake word, with the ids of all the
 *   timers on it in one event. Its minute running out and Home Assistant's own `dismiss_timer` don't fire it.
 * - The bus event [RINGING] says a chime can really be heard here, with the ids of the timers it rings for. It comes with each
 *   of the three. Without it Home Assistant can't count on this panel: its sound may be off, its volume at 0 or its speaker busy.
 *
 * A finished timer makes room for a call ([PanelEvent.CallShowing]): its chimes stop, what finishes meanwhile makes no sound,
 * and both are written down again as not yet rung, so not even a restart loses them. When the call is over, everything still
 * on the board rings from the start. One whose chimes were over before the call has rung, and stays on screen in silence. Under a notification's view only the screen makes room, and the chimes are heard as usual.
 *
 * [ui] runs a block on the main thread. [wakeScreen], [screenChanged] and [screenUsed] (somebody used the panel, as a
 * touch says) run there. [screenOn] is asked on any thread.
 */
class TimersPane(
    private val chimes: TimerChimes,
    private val ui: (() -> Unit) -> Unit,
    private val wakeScreen: () -> Unit,
    private val screenChanged: () -> Unit,
    private val screenUsed: () -> Unit,
    private val screenOn: () -> Boolean,
    private val report: (HomeAssistantEvent) -> Unit = {},
    /** Runs a block off the main thread, in order: a call is told there, and a chime writes sound. */
    private val later: (() -> Unit) -> Unit = { it() },
) : Pane {
    override val id = "timers"

    /** A timer that finishes and Home Assistant ending another one's ringing, one at a time: the second must not cut the first's chimes. */
    private val ringing = Any()

    /** The chimes stopped for a call, and ring again after it. Under [ringing]. */
    private var held = false

    /** What the last chimes were for, and whether they could be heard. Under [ringing]. */
    private var last: Ring? = null

    private class Ring(val timers: List<TimerBoard.Done>) { @Volatile var heard = false }

    /** Those whose chimes were over as the last call came: it cut nothing off, so they don't ring after it. Under [ringing]. */
    private var rung: List<TimerBoard.Done> = emptyList()
    @Volatile private var session: TimerSession? = null

    private val actions = listOf(
        timerAction("dismiss_timer", silenceOnly = false),
        timerAction("silence_timer", silenceOnly = true),
    )

    override fun entities(): List<ApiEntity> = actions

    /**
     * [schedule] runs an action after a delay, [play] starts one chime, runs what it's given once that can be heard and
     * returns the length in ms of a sound of the person's own, else 0 ([TimerChimes]), and [silence] cuts it.
     * The shell owns the chime player: the wake sound shares it.
     */
    constructor(
        ctx: PaneContext,
        screen: ScreenPolicy,
        schedule: (delayMs: Long, action: () -> Unit) -> Future<*>,
        play: (heard: () -> Unit) -> Long,
        silence: () -> Unit,
    ) : this(
        TimerChimes(schedule, play, silence), mainThread(ctx),
        wakeScreen = { screen.wake(ScreenReason.TIMER) },
        screenChanged = { screen.onStateChanged?.invoke() },
        screenUsed = { if (screen.screenOn) screen.userActivity() },
        screenOn = { screen.screenOn },
        report = ctx.fireEvent,
        later = { schedule(0L, it) },
    )

    private fun timerAction(name: String, silenceOnly: Boolean) = ApiAction(
        name, listOf(ActionArg("timer_id", ActionArgType.STRING)), ActionResponse.STATUS,
    ) { call ->
        val id = call.string("timer_id").trim()
        // A stop in another room can beat our own deadline. Enter Assist before taking the ringing lock.
        session?.stopTimer(id, silenceOnly)
        val changed = synchronized(ringing) {
            val changed = if (silenceOnly) TimerBoard.silence(id) else TimerBoard.dismiss(id)
            if (changed) stopIfQuiet()
            changed
        }
        if (changed) {
            EspHomeLog.i("$name from Home Assistant")
            ui { screenChanged() }
        }
        null
    }.apply { authOnly = true }

    override fun start() {
        TimerBoard.onShown = { ids -> session?.delivered(ids) }
        TimerBoard.onRemove = { id -> session?.removePaused(id) }
        TimerBoard.onDismissed = { d ->
            // Another timer may have finished since the list was cleared: its chimes go on.
            synchronized(ringing) { if (TimerBoard.done.all { it.silenced }) chimes.stop() }
            val ids = d.timers.map { it.id }.filter { it.isNotEmpty() }
            if (d.byPerson) {
                session?.delivered(ids)
                tell(DISMISSED, ids)
            }
        }
    }

    private fun ring(once: Boolean) {
        // The sound starts asynchronously. Its callback cannot vouch for a timer that finished later.
        val sounding = TimerBoard.done.filterNot { it.silenced }
        val owner = session
        val ring = Ring(sounding).also { last = it }
        chimes.ring(once) {
            if (TimerBoard.call) return@ring // cut off by a call: it rings again
            ring.heard = true
            val done = TimerBoard.done
            val heard = sounding.filter { timer -> done.any(timer::isSame) }
            val ids = heard.map { it.id }.filter { it.isNotEmpty() }
            for (timer in heard) if (timer.once) TimerBoard.silence(timer.id)
            owner?.delivered(ids)
            tell(RINGING, ids)
        }
    }

    private val TimerBoard.Done.once get() = (missedByMs ?: 0) > HOUR_MS

    private fun stopIfQuiet() {
        val sounding = TimerBoard.done.filterNot { it.silenced }
        if (sounding.isEmpty()) chimes.stop()
        else if (sounding.all { it.once }) chimes.cancelRepeats()
    }

    private fun finished(finishes: List<PanelEvent.TimerFinished>) {
        EspHomeLog.i("Timer finished")
        synchronized(ringing) {
            for (event in finishes) {
                TimerBoard.finished(event.name, id = event.id, totalSeconds = event.totalSeconds,
                    missedByMs = event.missedByMs, silent = event.silent)
            }
            val audible = finishes.filterNot { it.silent }
            if (audible.isEmpty()) return@synchronized
            if (TimerBoard.call) held = true else ring(once = audible.all { (it.missedByMs ?: 0) > HOUR_MS })
        }
        ui { if (!TimerBoard.call) wakeScreen(); screenChanged() }
    }

    private fun onCall(on: Boolean) {
        if (TimerBoard.call == on) return
        TimerBoard.setCall(on)
        ui {
            if (!on && TimerBoard.done.isNotEmpty()) wakeScreen()
            screenChanged()
        }
        later(::followCall)
    }

    /** As the call is by now: one that came and went at once leaves the chimes ringing on. */
    private fun followCall() {
        val waiting = synchronized(ringing) {
            if (TimerBoard.call) {
                last?.let { rung = if (it.heard && !chimes.ringing) it.timers else emptyList() }
                last = null
                chimes.stop() // the last one may still sound
                TimerBoard.done.filter { timer -> !timer.silenced && rung.none(timer::isSame) }.also { if (it.isNotEmpty()) held = true }
            } else {
                if (!held) return
                held = false
                val sounding = TimerBoard.done.filterNot { it.silenced }
                if (sounding.any { rung.none(it::isSame) }) ring(once = sounding.all { it.once })
                return
            }
        }
        // Outside the lock, as Assist calls in here with its own.
        val named = waiting.filter { it.id.isNotEmpty() }
        session?.unheard(named.map { PanelTimer(it.id, it.name, it.totalSeconds, 0, true) })
        // One that somebody ended in the meantime must not be written down for good.
        session?.delivered(named.map { it.id }.filter { id -> TimerBoard.done.none { it.id == id } })
    }

    private fun tell(event: String, ids: List<String>) {
        if (ids.isNotEmpty()) report(HomeAssistantEvent(event, mapOf("timer_ids" to ids.joinToString(","))))
    }

    override fun stop() {
        session = null
        TimerBoard.onShown = null
        TimerBoard.onRemove = null
        TimerBoard.onDismissed = null
        TimerBoard.setCall(false) // the board outlives this pane, and nobody else would tell it that the call is over
        chimes.stop()
    }

    /**
     * The wake word while a finished timer shows does what a tap on it does (#5333), and true says it's used up: no Assist
     * run starts. Once the screen has gone dark, or shows something else, and the chimes are over nobody notices the timer, so
     * the word is the assistant's as usual. Any thread.
     */
    fun dismissByWakeWord(): Boolean {
        if ((!screenOn() || TimerBoard.waits) && !chimes.ringing || !TimerBoard.dismissInTime()) return false
        EspHomeLog.i("Finished timer dismissed by the wake word")
        ui { screenUsed(); screenChanged() }
        return true
    }

    override fun onEvent(event: PanelEvent) {
        when (event) {
            is TimerSession -> {
                session = event
                // Assist can restore an alarm before the shell reaches this pane's start().
                start()
            }
            is PanelEvent.VolumeGain -> TimerBoard.audible = event.level >= MasterVolume.AUDIBLE
            is PanelEvent.CallShowing -> onCall(event.on)
            is PanelEvent.TimerFinished -> finished(listOf(event))
            is TimerBatch -> finished(event.finishes)
            is PanelEvent.TimersChanged -> {
                synchronized(ringing) {
                    // HA can correct a local finish with a pause, extension, restart or cancellation.
                    val corrected = TimerBoard.done.filter { d -> d.id.isNotEmpty() &&
                        (d.id == event.cancelledId || event.timers.any { it.id == d.id }) }
                    for (timer in corrected) TimerBoard.dismiss(timer.id)
                    if (corrected.isNotEmpty()) stopIfQuiet()
                    TimerBoard.update(event.timers.map {
                        TimerBoard.Entry(it.id, it.name, it.totalSeconds, it.secondsLeft, it.active, it.endsAt)
                    })
                }
                ui { screenChanged() }
            }
            else -> Unit
        }
    }

    companion object {
        private const val HOUR_MS = 3_600_000L

        /** The bus event for a dismissed done screen. Its `timer_ids` are Home Assistant's own ids, with commas between them. */
        const val DISMISSED = "esphome.timer_dismissed"

        /** The bus event for a chime that can be heard, with the same `timer_ids`. */
        const val RINGING = "esphome.timer_ringing"

        private fun mainThread(ctx: PaneContext): (() -> Unit) -> Unit {
            val handler = Handler(ctx.context.mainLooper)
            return { handler.post(it) }
        }
    }
}
