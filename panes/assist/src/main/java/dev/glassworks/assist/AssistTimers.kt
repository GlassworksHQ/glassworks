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
private const val RETRY_MS = 24 * 60 * 60 * 1000L

// Home Assistant forgets its timers as it restarts and tells nobody. A running one ends here by itself, a paused one wouldn't.
private const val PAUSED_MS = 24 * 60 * 60 * 1000L

/** Timers due in the same pass share one sound, even when only some need repeats. */
class TimerBatch(val finishes: List<PanelEvent.TimerFinished>) : PanelEvent

/** Sent before restoring timers, so even a tap on the first restored alarm reaches this countdown. */
interface TimerSession : PanelEvent {
    fun delivered(ids: List<String>)
    fun stopTimer(id: String, silenceOnly: Boolean)

    /** Takes the paused timer [id] off this panel. Home Assistant isn't told and may still have it. Never a running one. Main thread. */
    fun removePaused(id: String)

    /** These rang, or were about to, and something cut them off: they're due again, also after a restart. */
    fun unheard(timers: List<PanelTimer>)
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
    private var expireAt = Long.MAX_VALUE
    private var write: Future<*>? = null

    @Synchronized fun restore() {
        val now = clock()
        // Voice off pauses alarms, but the done screen can still receive a Stop.
        if (!stopped) {
            val saved = store.read(now) ?: return
            ended.addAll(saved.ended)
            for (t in saved.timers) timers[t.timer.id] = t
        }
        stopped = false
        if (timers.isEmpty()) return
        restoredAt = now
        update(now, restoring = true)
    }

    /** The Home Assistant they were started in isn't the panel's any more. */
    @Synchronized fun clear() {
        timers.clear()
        alarm?.cancel(false)
        saveLater()
        if (!stopped) publish(clock())
    }

    @Synchronized fun stop() {
        stopped = true
        alarm?.cancel(false)
    }

    /** Only at device shutdown, before a replacement can read this file. */
    fun awaitWrites() {
        val pending = synchronized(this) { write }
        pending?.get()
    }

    // Never write from a chime callback, tap or wake word. Take the latest state under the same
    // lock as HA changes so a queued acknowledgment can't overwrite a restart or extension.
    private fun saveLater() {
        if (write != null) return
        write = schedule(0L) {
            synchronized(this) {
                store.save(clock(), timers.values, ended)
                write = null
            }
        }
    }

    /** Queuing audio isn't delivery. Keep the finish on disk until it was heard or acknowledged. */
    @Synchronized override fun delivered(ids: List<String>) {
        val pending = ids.filter { timers[it]?.pending == true }
        if (pending.isEmpty()) return
        for (id in pending) remember(id)
        saveLater()
    }

    @Synchronized override fun unheard(timers: List<PanelTimer>) {
        val again = timers.filter { it.id.isNotEmpty() && it.id !in this.timers }
        if (again.isEmpty()) return
        val now = clock()
        for (timer in again) {
            ended.remove(timer.id)
            this.timers[timer.id] = Countdown(timer.copy(secondsLeft = 0, active = true, endsAt = now), pending = true)
        }
        expireAt = minOf(expireAt, now + RETRY_MS)
        saveLater()
    }

    @Synchronized override fun stopTimer(id: String, silenceOnly: Boolean) {
        if (id.isEmpty()) return
        val entry = timers[id] ?: return
        if (silenceOnly && !entry.pending) entry.silenced = true else remember(id)
        saveLater()
        if (!stopped && !entry.pending && !silenceOnly) publish(clock())
    }

    // Not among the ended ones: if Home Assistant still has it and it goes on there, it comes back, and rings.
    override fun removePaused(id: String) {
        schedule(0L) {
            synchronized(this) {
                if (!stopped && timers[id]?.paused == true) {
                    timers.remove(id)
                    val now = clock()
                    store.save(now, timers.values, ended)
                    publish(now)
                }
            }
        }
    }

    /** A paused timer has been here for a day, or starts that day now. */
    private fun pausedDue(wall: Long) = timers.values.any {
        it.paused && it.restsSince(wall)?.let { since -> since != it.pausedAt || wall - since >= PAUSED_MS } == true
    }

    /** The watchdog also retires unheard finishes, and paused timers, after a day. */
    @Synchronized fun checkClock() {
        if (stopped) return
        val expired = expireAt != Long.MAX_VALUE && clock() >= expireAt
        val wall = store.wallTime()
        if (expired || checkTimeAt != Long.MAX_VALUE && wall >= checkTimeAt || pausedDue(wall)) update(clock())
    }

    @Synchronized fun onTimer(type: Int, id: String, name: String, totalSeconds: Int, secondsLeft: Int, active: Boolean) {
        if (stopped) return
        val now = clock()
        when (type) {
            TimerEventType.STARTED, TimerEventType.UPDATED -> {
                ended.remove(id)
                val end = if (active) now + secondsLeft * 1000L else null
                timers[id] = Countdown(PanelTimer(id, name, totalSeconds, secondsLeft, active, end), pausedAt = if (active) null else store.wallTime())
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
        expireAt = Long.MAX_VALUE
        val finishes = mutableListOf<PanelEvent.TimerFinished>()
        var next = Long.MAX_VALUE
        for (entry in timers.values.sortedBy { it.timer.endsAt }) {
            val synced = entry.adjustClock(now, wall)
            val timer = entry.timer
            val end = timer.endsAt
            if (end == null) {
                val since = entry.restsSince(wall) ?: continue
                if (wall - since >= PAUSED_MS) timers.remove(timer.id) else entry.pausedAt = since
                continue
            }
            val expires = end + RETRY_MS
            val retry = timer.id.isNotEmpty() && now < expires && !entry.silenced
            if (entry.pending && !retry) {
                remember(timer.id)
                continue
            }
            if (entry.pending && !restoring) {
                expireAt = minOf(expireAt, expires)
                continue
            }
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
            if (retry) {
                entry.pending = true
                expireAt = minOf(expireAt, expires)
            } else remember(timer.id)
        }
        if (next != Long.MAX_VALUE) alarm = schedule((next - clock()).coerceAtLeast(0L), ::due)
        store.save(clock(), timers.values, ended)
        if (finishes.size > 1) emit(TimerBatch(finishes)) else finishes.forEach(emit)
        publish(now, cancelledId)
    }

    private fun publish(now: Long, cancelledId: String? = null) {
        val snapshot = timers.values.filterNot { it.pending }.map { it.snapshot(now) }
        emit(PanelEvent.TimersChanged(snapshot, cancelledId))
    }
}
