/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import dev.glassworks.esphome.TimerEventType
import dev.glassworks.pane.PanelEvent
import dev.glassworks.pane.PanelTimer
import java.util.concurrent.Future

// HA 2026.12 rounds remaining seconds up. Allow two more seconds for clock drift and delivery:
// HA's finish normally starts the blueprint's five-second wait for a chime before we report one.
private const val FINISH_GRACE_MS = 2_000L

/** Sent before restoring timers, so even a tap on the first restored alarm reaches this countdown. */
interface TimerSession : PanelEvent {
    fun delivered(ids: List<String>)
    fun stopTimer(id: String, silenceOnly: Boolean)
}

/**
 * HA sends changes, with no replay on reconnect (core 2026.12, esphome/timer_list.py). Keep each
 * deadline until HA changes that id or it comes due, even if HA reconnects with an empty memory.
 * The connection and the alarm take turns here, including delivery to the panes.
 */
internal class AssistTimers(
    private val store: TimerStore,
    private val clock: () -> Long,
    private val emit: (PanelEvent) -> Unit,
    private val soundEnabled: () -> Boolean = { true },
    private val schedule: (Long, () -> Unit) -> Future<*>,
) : TimerSession {
    private val timers = linkedMapOf<String, Countdown>()
    private val ended = linkedSetOf<String>()
    private var alarm: Future<*>? = null
    private var stopped = false
    private var restoredAt = Long.MIN_VALUE
    private var checkTimeAt = Long.MAX_VALUE

    @Synchronized fun restore() {
        val now = clock()
        val saved = store.read(now) ?: return
        ended.addAll(saved.ended)
        if (saved.timers.isEmpty()) return
        for (t in saved.timers) timers[t.timer.id] = t
        restoredAt = now
        update(now, restoring = true)
    }

    @Synchronized fun stop() {
        stopped = true
        alarm?.cancel(false)
    }

    /** Queuing audio isn't delivery. Keep the finish on disk until it was heard or acknowledged. */
    @Synchronized override fun delivered(ids: List<String>) {
        if (stopped) return
        val pending = ids.filter { timers[it]?.pending == true }
        if (pending.isEmpty()) return
        for (id in pending) remember(id)
        store.save(clock(), timers.values, ended)
    }

    @Synchronized override fun stopTimer(id: String, silenceOnly: Boolean) {
        if (stopped || id.isEmpty()) return
        val entry = timers[id] ?: return
        if (silenceOnly && !entry.pending) entry.silenced = true else remember(id)
        update(clock())
    }

    /** The existing Assist watchdog checks only while a rebooted panel is waiting for the time. */
    @Synchronized fun checkClock() {
        if (!stopped && checkTimeAt != Long.MAX_VALUE && store.wallTime() >= checkTimeAt) update(clock())
    }

    @Synchronized fun onTimer(type: Int, id: String, name: String, totalSeconds: Int, secondsLeft: Int, active: Boolean) {
        if (stopped) return
        val now = clock()
        when (type) {
            TimerEventType.STARTED, TimerEventType.UPDATED -> {
                ended.remove(id)
                val end = if (active) now + secondsLeft * 1000L else null
                timers[id] = Countdown(PanelTimer(id, name, totalSeconds, secondsLeft, active, end))
            }
            TimerEventType.CANCELLED -> remember(id)
            TimerEventType.FINISHED -> {
                val entry = timers[id]
                if (id in ended || entry?.pending == true) return
                val timer = entry?.timer
                val end = minOf(now, timer?.endsAt ?: now)
                timers[id] = Countdown(PanelTimer(id, name.ifBlank { timer?.name.orEmpty() },
                    timer?.totalSeconds ?: totalSeconds, 0, true, end), silenced = entry?.silenced == true)
                update(now, finishedId = id)
                return
            }
            else -> return
        }
        update(now, cancelledId = id.takeIf { type == TimerEventType.CANCELLED })
    }

    /** Keep recent ids through dismissal and app restart, not the names. HA itself archives ten. */
    private fun remember(id: String) {
        timers.remove(id)
        if (id.isEmpty()) return
        ended.add(id)
        if (ended.size > 64) ended.remove(ended.first())
    }

    @Synchronized private fun due() {
        if (stopped) return
        // A cancelled task could already be running. Recheck the current deadlines.
        update(clock())
    }

    private fun update(now: Long, cancelledId: String? = null, finishedId: String? = null, restoring: Boolean = false) {
        alarm?.cancel(false)
        val wall = store.wallTime()
        checkTimeAt = Long.MAX_VALUE
        val finishes = mutableListOf<PanelEvent.TimerFinished>()
        var next = Long.MAX_VALUE
        for (entry in timers.values.sortedBy { it.timer.endsAt }) {
            if (entry.pending && !restoring) continue
            val synced = entry.adjustClock(now, wall)
            val timer = entry.timer
            val end = timer.endsAt ?: continue
            val fromHA = timer.id == finishedId
            val ringNow = fromHA || entry.pending || (synced && end <= now)
            if (!ringNow && end + FINISH_GRACE_MS > now) {
                entry.awaitingClock?.let { checkTimeAt = minOf(checkTimeAt, it.savedAt) }
                next = minOf(next, end + FINISH_GRACE_MS)
                continue
            }
            val missedBy = if (!fromHA && (synced || end <= restoredAt)) now - end else null
            finishes += PanelEvent.TimerFinished(timer.name, timer.id, missedBy, timer.totalSeconds,
                silent = entry.silenced || !soundEnabled())
            if (entry.silenced) remember(timer.id) else entry.pending = true
        }
        if (next != Long.MAX_VALUE) alarm = schedule((next - clock()).coerceAtLeast(0L), ::due)
        val snapshot = timers.values.filterNot { it.pending }.map { it.snapshot(now) }
        store.save(clock(), timers.values, ended)
        finishes.forEach(emit)
        emit(PanelEvent.TimersChanged(snapshot, cancelledId))
    }
}
