/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import dev.glassworks.engine.vitro.cards.LogbookEntry

/**
 * The Logbook panel's rows as HA's `ha-logbook` keeps them for a fixed range (`_processStreamMessage`, frontend
 * 20261125.1): each stream message's events, oldest first as HA sends them, go in newest first, on top of what's there
 * when they're newer, under it when older, and sorted in when they overlap. A range keeps every row (no purge, which is
 * the `recent` mode's) and drops none twice (HA doesn't).
 *
 * Unlike HA, the rows' memory has a budget ([budgetBytes], at [BYTES_PER_ROW] a row, as LogbookStreamProbe measured
 * Vitro's): once a message would take the rows past it, [take] keeps nothing and says so, and the panel hands the page
 * to HA's frontend rather than show part of it.
 *
 * Not thread-safe: one thread takes the messages (the panel's worker).
 */
internal class LogbookFeed(private val budgetBytes: Long) {
    /** The rows, newest first; null until the first message (HA's "loading"). */
    var entries: List<LogbookEntry>? = null
        private set

    /** Whether a message took the rows past the budget: [entries] is dropped then, and stays null. */
    var overBudget = false
        private set

    /** Check the wire count before allocating any parsed rows for a large message. */
    fun accepts(count: Int): Boolean {
        if ((entries?.size ?: 0).toLong() + count > budgetBytes / BYTES_PER_ROW) {
            overBudget = true
            entries = null
        }
        return !overBudget
    }

    /**
     * One stream message's [events], in the order HA sent them (oldest first). False once over the budget (this message
     * or an earlier one), true otherwise.
     */
    fun take(events: List<LogbookEntry>): Boolean {
        if (!accepts(events.size)) return false
        val old = entries
        val newEntries = events.asReversed().toList()
        entries = when {
            old.isNullOrEmpty() -> newEntries
            // Empty messages still come, to say the history is done.
            newEntries.isEmpty() -> old
            // Newer than every row there: on top.
            newEntries.last().whenSec > old.first().whenSec -> newEntries + old
            // Older than every row there: under them.
            old.last().whenSec > newEntries.first().whenSec -> old + newEntries
            // In between: sorted in, newest first (a stable sort, as the array sort HA's engine runs).
            else -> (old + newEntries).sortedByDescending { it.whenSec }
        }
        return true
    }

    companion object {
        /** What Vitro holds for a row, about (LogbookStreamProbe: 1.0 to 1.5 KB on API 23 and 29). */
        const val BYTES_PER_ROW = 1_536L

        /**
         * The rows' budget on this runtime: at most a quarter of the heap the app may grow to, and no more than half of
         * what's left of it now.
         */
        fun budget(rt: Runtime = Runtime.getRuntime()): Long {
            val max = rt.maxMemory()
            val used = rt.totalMemory() - rt.freeMemory()
            return minOf(max / 4, (max - used) / 2).coerceAtLeast(0L)
        }
    }
}
