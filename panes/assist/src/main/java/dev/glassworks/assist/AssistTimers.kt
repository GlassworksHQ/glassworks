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

/**
 * HA sends changes, with no replay on reconnect (core 2026.12, esphome/timer_list.py). Keep each
 * deadline until HA changes that id or it comes due, even if HA reconnects with an empty memory.
 * The connection and the alarm take turns here, including delivery to the panes.
 */
internal class AssistTimers(
    private val store: TimerStore,
    private val clock: () -> Long,
    private val emit: (PanelEvent) -> Unit,
    private val schedule: (Long, () -> Unit) -> Future<*>,
) {
    private val timers = linkedMapOf<String, PanelTimer>()
    private val ended = linkedSetOf<String>()
    private var alarm: Future<*>? = null
    private var stopped = false
    private var restoredAt = Long.MIN_VALUE

    @Synchronized fun restore() {
        val now = clock()
        val saved = store.read(now) ?: return
        ended.addAll(saved.ended)
        if (saved.timers.isEmpty()) return
        for (t in saved.timers) timers[t.id] = t
        restoredAt = now
        update(now)
    }

    @Synchronized fun stop() {
        stopped = true
        alarm?.cancel(false)
    }

    @Synchronized fun onTimer(type: Int, id: String, name: String, totalSeconds: Int, secondsLeft: Int, active: Boolean) {
        if (stopped) return
        val now = clock()
        when (type) {
            TimerEventType.STARTED, TimerEventType.UPDATED -> {
                ended.remove(id)
                val end = if (active) now + secondsLeft * 1000L else null
                timers[id] = PanelTimer(id, name, totalSeconds, secondsLeft, active, end)
            }
            TimerEventType.CANCELLED -> {
                timers.remove(id)
                remember(id)
            }
            TimerEventType.FINISHED -> {
                if (id in ended) return
                val timer = timers.remove(id)
                remember(id)
                emit(PanelEvent.TimerFinished(name.ifBlank { timer?.name.orEmpty() }, id, totalSeconds = timer?.totalSeconds ?: totalSeconds))
            }
            else -> return
        }
        update(now, cancelledId = id.takeIf { type == TimerEventType.CANCELLED })
    }

    /** Keep recent ids through dismissal and app restart, not the names. HA itself archives ten. */
    private fun remember(id: String) {
        if (id.isEmpty()) return
        ended.add(id)
        if (ended.size > 64) ended.remove(ended.first())
    }

    @Synchronized private fun due() {
        if (stopped) return
        // A cancelled task could already be running. Recheck the current deadlines.
        update(clock())
    }

    private fun update(now: Long, cancelledId: String? = null) {
        alarm?.cancel(false)
        val running = timers.values.filter { it.active }.sortedBy { it.endsAt }
        for (timer in running) {
            val end = checkNotNull(timer.endsAt)
            val fallback = end + FINISH_GRACE_MS
            if (fallback > now) {
                alarm = schedule((fallback - clock()).coerceAtLeast(0L), ::due)
                break
            }
            timers.remove(timer.id)
            remember(timer.id)
            val missedBy = if (end <= restoredAt) now - end else null
            emit(PanelEvent.TimerFinished(timer.name, timer.id, missedBy, timer.totalSeconds))
        }
        val snapshot = timers.values.map { t ->
            val end = t.endsAt ?: return@map t
            t.copy(secondsLeft = ((end - now + 999) / 1000).toInt().coerceAtLeast(0))
        }
        emit(PanelEvent.TimersChanged(snapshot, cancelledId))
        store.save(clock(), snapshot, ended)
    }
}
