/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import org.json.JSONArray

/**
 * A logbook card's rows as `ha-logbook` keeps them for its last [hours] (`_processStreamMessage`, `_setLiveUpdates`,
 * frontend 20261125.5): each message's go in by their time and take the ones past the hours out, and while the list is
 * scrolled down ([live] false) they wait. Home Assistant keeps every row; here it's the newest [limit], [cut] saying that
 * there are older ones. Main thread, but for [read].
 */
internal class LogbookWindow(
    private val hours: Double,
    private val limit: Int = LIMIT,
    /** `_stateFilter`: only rows of these states, as Home Assistant sends them; null for all. */
    private val states: Set<String>? = null,
) {
    /** The rows, newest first; null until the first message ("loading"). */
    var rows: List<LogbookEntry>? = null
        private set
    var cut = false
        private set

    /** One message's newest rows, oldest first, and whether it had older ones. */
    class Chunk(val rows: List<LogbookEntry>, val cut: Boolean)

    private val waiting = ArrayDeque<Chunk>()
    private var live = true

    /** The messages that wait (tests). */
    internal val held: Int get() = waiting.size

    /** [events]' newest rows, no more of them made than the card keeps. Any thread. */
    fun read(events: JSONArray?): Chunk {
        if (events != null && states != null) return read(events, states)
        val from = ((events?.length() ?: 0) - limit).coerceAtLeast(0)
        return Chunk(LogbookCardView.parseInOrder(events, from), from > 0)
    }

    private fun read(events: JSONArray, states: Set<String>): Chunk {
        val kept = ArrayDeque<Any>()
        var cut = false
        for (i in events.length() - 1 downTo 0) {
            // A row without a state (a run, a message) is of none of them.
            val e = events.optJSONObject(i) ?: continue
            val state = e.opt("state") as? String ?: continue
            if (state.isEmpty() || state !in states) continue
            if (kept.size == limit) {
                cut = true
                break
            }
            kept.addFirst(e)
        }
        return Chunk(LogbookCardView.parseInOrder(JSONArray(kept)), cut)
    }

    fun reset() {
        rows = null
        cut = false
        waiting.clear()
        live = true
    }

    /** Takes a message at [nowSec]; true when it changed the rows, false when it waits or says nothing new. */
    fun take(chunk: Chunk, nowSec: Double): Boolean {
        if (live) {
            if (rows != null && chunk.rows.isEmpty()) return false
            add(chunk, nowSec)
            return true
        }
        // An update without a row for the card only says that the first one came in: one that waits does that (#3891).
        if (chunk.rows.isEmpty() && (rows != null || waiting.isNotEmpty())) return false
        waiting += chunk
        // As many as the card keeps push out all it has, and any that waited longer.
        while (waiting.size > 1 && waiting.sumOf { it.rows.size } - waiting.first().rows.size >= limit) waiting.removeFirst()
        return false
    }

    /** The newest row came into view ([on]) or left it; true when rows waited for it. */
    fun live(on: Boolean, nowSec: Double): Boolean {
        live = on
        if (!on || waiting.isEmpty()) return false
        // One merge for all of them: each makes a copy of the rows. In the order of their time, as one message has them.
        val all = waiting.flatMap { it.rows }
        add(Chunk(all.sortedBy { it.whenSec }, waiting.any { it.cut }), nowSec)
        waiting.clear()
        return true
    }

    private fun add(chunk: Chunk, nowSec: Double) {
        val oldest = nowSec - hours * 3600.0
        val had = rows
        val merged = HaLogbook.merge(had, chunk.rows, oldest)
        // The oldest row kept is past the hours: so is every one left out before it.
        val expired = chunk.rows.isNotEmpty() && had?.lastOrNull()?.let { it.whenSec <= oldest } == true
        cut = (cut && !expired) || chunk.cut || merged.size > limit
        rows = if (merged.size > limit) merged.subList(0, limit).toList() else merged
    }

    companion object {
        /** About 3 MB of rows ([dev.glassworks.engine.vitro.panels.LogbookFeed.BYTES_PER_ROW]), on a panel with 1 GB of RAM. */
        const val LIMIT = 2_000
    }
}
