/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.util.Calendar
import kotlin.math.abs

/**
 * Keeps a to-do list's due lines ([TodoRows.dueLines]) in step with the clock while [active]: `ha-relative-time` counts
 * every minute, every second within a minute of the time it tells, and hui-todo-list-card's `_setRefreshTimer` runs a
 * second after midnight ("Today") and after the next deadline (overdue). HA's card has that timer since 2026.11; it runs
 * for 2026.10 too, where a line would stay wrong until the list changes. No due line, no timer.
 */
internal class TodoDueClock(private val ctx: VitroCardContext, private val rows: TodoRows, private val active: () -> Boolean) {
    internal val tick = Runnable { restart() }

    /** Brings the lines up to date and waits for the next change. */
    fun restart() {
        stop()
        if (!active() || rows.dueLines.isEmpty()) return
        val now = ctx.now()
        rows.refreshDue(now)
        ctx.main.postDelayed(tick, nextChange(rows.dueLines.map { it.item }, now))
    }

    fun stop() = ctx.main.removeCallbacks(tick)

    companion object {
        /** How long after [now] one of [items]' due lines can read otherwise, ms. */
        fun nextChange(items: List<TodoItem>, now: Long): Long {
            val midnight = Calendar.getInstance(HaLocale.deviceTimeZone()).run {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                add(Calendar.DAY_OF_MONTH, 1)
                timeInMillis
            }
            var next = midnight - now + 1_000L
            for (item in items) {
                val due = todoDueMs(item.due) ?: continue
                if (due > now) next = minOf(next, due - now + 1_000L)
                // An item due today is looked at each minute too: the panel's time zone may change.
                next = minOf(next, if (abs(due - now) < 60_000L) 1_000L else 60_000L)
            }
            return next
        }
    }
}
