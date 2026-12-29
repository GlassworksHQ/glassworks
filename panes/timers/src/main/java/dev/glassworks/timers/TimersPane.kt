/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.os.Handler
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelEvent
import dev.glassworks.screen.ScreenPolicy
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.TimerBoard
import java.util.concurrent.Future

/**
 * Voice timers as a pane: the countdown board, the screen waking when one finishes and the finished
 * chimes. It has no Home Assistant entities. The voice assistant reports timers as
 * [PanelEvent.TimersChanged] and [PanelEvent.TimerFinished].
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
) : Pane {
    override val id = "timers"

    /**
     * [schedule] runs an action after a delay, [play] starts one chime and returns the length in ms of a sound
     * of the person's own, else 0 ([TimerChimes]), and [silence] cuts it.
     * The shell owns the chime player: the wake sound shares it.
     */
    constructor(
        ctx: PaneContext,
        screen: ScreenPolicy,
        schedule: (delayMs: Long, action: () -> Unit) -> Future<*>,
        play: () -> Long,
        silence: () -> Unit,
    ) : this(
        TimerChimes(schedule, play, silence), mainThread(ctx),
        wakeScreen = { screen.wake("timer") },
        screenChanged = { screen.onStateChanged?.invoke() },
        screenUsed = { if (screen.screenOn) screen.userActivity() },
        screenOn = { screen.screenOn },
    )

    override fun start() {
        TimerBoard.onDismissed = { chimes.stop() }
    }

    override fun stop() {
        TimerBoard.onDismissed = null
        chimes.stop()
    }

    /**
     * The wake word while a finished timer shows does what a tap on it does (#5333), and true says it's used up: no Assist
     * run starts. Once the screen has gone dark and the chimes are over nobody sees the timer, so the word is the
     * assistant's as usual. Any thread.
     */
    fun dismissByWakeWord(): Boolean {
        if (!screenOn() && !chimes.ringing || !TimerBoard.dismissInTime()) return false
        EspHomeLog.i("Finished timer dismissed by the wake word")
        ui { screenUsed(); screenChanged() }
        return true
    }

    override fun onEvent(event: PanelEvent) {
        when (event) {
            is PanelEvent.TimerFinished -> {
                EspHomeLog.i("Timer '${event.name}' finished")
                TimerBoard.finished(event.name)
                ui { wakeScreen(); screenChanged() }
                // Three chimes ~3 s apart so it's noticeable across the room; a tap on the done screen stops them.
                chimes.ring()
            }
            is PanelEvent.TimersChanged -> {
                TimerBoard.update(event.timers.map { TimerBoard.Entry(it.id, it.name, it.totalSeconds, it.secondsLeft, it.active) })
                ui { screenChanged() }
            }
            else -> Unit
        }
    }

    private companion object {
        fun mainThread(ctx: PaneContext): (() -> Unit) -> Unit {
            val handler = Handler(ctx.context.mainLooper)
            return { handler.post(it) }
        }
    }
}
