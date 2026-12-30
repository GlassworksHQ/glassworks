/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.HaGraph
import dev.glassworks.engine.vitro.cards.HaHistory
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.LogbookCardView
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.LogbookDetails
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.cards.LogbookRows
import dev.glassworks.engine.vitro.cards.LogbookTimeline
import dev.glassworks.engine.vitro.cards.LogbookUsersFeed
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.cssText
import dev.glassworks.engine.vitro.cards.lineBox
import dev.glassworks.engine.vitro.cards.pageSize
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** HA's ha-panel-logbook and virtualized ha-logbook, frontend 20261125.1. */
internal class LogbookPanelView(
    ctx: VitroCardContext, query: HistoryQuery, onFrontend: (String) -> Unit, onNavigate: (String) -> Unit,
    onBack: () -> Unit, wide: Boolean, reroute: (String) -> String? = { null },
    private val budget: () -> Long = { LogbookFeed.budget() },
    worker: Executor = WORKER,
    restored: Restored? = null,
    private var restoredPosition: Int = 0,
) : RecorderPanelView(ctx, query, onFrontend, onNavigate, onBack, wide, reroute, worker, restored) {
    override fun rebuildForLocale(ctx: VitroCardContext): NativePanelView? = snapshotForLocale()?.let {
        val position = if (restoredPosition > 0) restoredPosition else timeline.list.firstVisiblePosition
        withSavedSources(LogbookPanelView(ctx, rebuiltQuery(), onFrontend, onNavigate, onBack, wide, reroute, budget, worker, it, position))
    }
    private var unsubscribe: (() -> Unit)? = null
    @Volatile private var generation = 0
    private var entries = emptyList<LogbookEntry>()
    private class FilterInput(val entries: List<LogbookEntry>, val active: () -> Boolean)
    private var filterInput: FilterInput? = null
    private var waitingForTop = false
    private val users = LogbookUsersFeed(ctx) { refreshRows() }
    private val details = LogbookDetails(ctx)
    private val rows = LogbookRows(ctx, { users.users },
        if (wide) LogbookRows.Layout.TIMELINE else LogbookRows.Layout.LIST, showCause = true, details = details)
    // The virtual list starts below two 56px bars. Carry the unsnapped remainder into its first item.
    private val listOrigin = 2 * RecorderPanelView.HEADER * 60 / GeckoSnap.perPx(ctx.dp) - ctx.recorderPx(2 * RecorderPanelView.HEADER)
    private val timeline = LogbookTimeline(ctx, rows, { HaLogbook.NameDetail.AREA },
        origin = if (wide) ({ listOrigin }) else null,
        onTop = { top ->
            // A ListView reports the first row during layout. Replace its rows after layout.
            if (top && waitingForTop) ctx.main.post { if (waitingForTop) showLatest() }
        },
    )
    override val insetScroller: android.view.ViewGroup get() = timeline.list

    override fun onDetachedFromWindow() {
        details.close()
        super.onDetachedFromWindow()
    }

    override fun cancelLoad() {
        generation++
        unsubscribe?.invoke()
        unsubscribe = null
        users.stop()
        filterInput = null
        waitingForTop = false
        entries = emptyList()
        timeline.clear()
        results.removeAllViews()
    }

    /** A first event replaces the connection, including its budget and any render already posted to main. */
    private class Connection(limit: Long) {
        val remaining = AtomicLong(limit / LogbookFeed.BYTES_PER_ROW)
        val feed = LogbookFeed(limit) // Worker only. The main thread gets immutable snapshots.
        val pending = AtomicReference<List<LogbookEntry>?>()
    }

    override fun load() {
        // The dashboard may not have them, and the sources say their names and icons, also with nothing to list.
        query.entityIds.filterNot(HaHistory::isExternal).forEach(ctx::watchEntity)
        val ids = sourceIds
        if (ids.isEmpty() && (query.targetCount > 0 || query.filters.filtersEntities)) return showEmpty(hasTargets = true)
        val gen = generation
        val range = query
        val limit = budget()
        users.start()
        results.addView(FrameLayout(context).apply {
            addView(HaSpinner(ctx, 48f), FrameLayout.LayoutParams(ctx.px(48f), ctx.px(48f), Gravity.CENTER))
        }, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val current = AtomicReference(Connection(limit))
        unsubscribe = ctx.subscribeWsFresh({
            JSONObject().put("type", "logbook/event_stream")
                .put("start_time", HaGraph.isoString(range.startMs))
                .put("end_time", HaGraph.isoString(range.endMs))
                .apply { if (ids.isNotEmpty()) put("entity_ids", JSONArray(ids)) }
        }, event@{ message, first ->
            if (generation != gen) return@event
            val stream = if (first) Connection(limit).also(current::set) else current.get()
            fun active() = generation == gen && current.get() === stream
            // Reserve the chunk before queueing it. Otherwise a slow parser could retain an unbounded
            // backlog of JSON messages before the feed discovers it has exceeded the heap budget.
            val events = message.optJSONArray("events")
            val count = events?.length()?.toLong() ?: 0L
            val available = stream.remaining.getAndAdd(-count)
            if (available < count) {
                if (available >= 0) ctx.main.post {
                    if (active()) {
                        cancelLoad()
                        toFrontend()
                    }
                }
                return@event
            }
            worker.execute {
                if (!active() || stream.remaining.get() < 0) return@execute
                stream.feed.take(LogbookCardView.parseInOrder(events))
                // Coalesce only within this connection. A late snapshot cannot displace a newer stream's rows.
                if (stream.pending.getAndSet(stream.feed.entries) == null) ctx.main.post {
                    if (active()) stream.pending.getAndSet(null)?.let {
                        // HA resumes live updates on reconnect, discarding the old stream's queue.
                        if (filterInput?.let { !it.active() } == true) timeline.clear()
                        filterInput = FilterInput(it, ::active)
                        showLatest()
                    }
                }
            }
        }, { error ->
            ctx.main.post {
                if (generation != gen) return@post
                cancelLoad()
                message(HaText.ui("ui.components.logbook.retrieval_error") + ": " + error?.optString("message").orEmpty())
            }
        })
    }

    private fun refreshRows() {
        timeline.refresh()
        if (query.filters.causes.isNotEmpty()) showLatest()
    }

    /** Each snapshot already includes all the messages HA queues while scrolled down. Keep only
     * the latest and filter it with the current people when the newest row comes back into view. */
    private fun showLatest() {
        val input = filterInput?.takeIf { it.active() } ?: return
        waitingForTop = !timeline.top
        if (waitingForTop) return
        val causes = query.filters.causes
        if (causes.isEmpty()) return render(input.entries)
        val people = users.users
        worker.execute {
            val visible = input.entries.filter { e -> HaLogbook.causeKey(e, people) { ctx.store[it] } in causes }
            ctx.main.post {
                // A reconnect can retire this stream before its replacement has produced any rows.
                if (input === filterInput && input.active() && people === users.users) {
                    if (timeline.top) render(visible) else waitingForTop = true
                }
            }
        }
    }

    private fun render(next: List<LogbookEntry>) {
        if (next === entries && timeline.parent != null) return
        entries = next
        if (next.isEmpty()) {
            if (query.targetCount > 0 || query.filters.active) showEmpty(hasTargets = true)
            else message(HaText.ui("ui.components.logbook.entries_not_found"))
            return
        }
        if (timeline.parent == null) {
            results.removeAllViews()
            results.addView(timeline, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        timeline.show(next)
        if (restoredPosition > 0 && next.isNotEmpty()) {
            timeline.list.setSelection(restoredPosition.coerceAtMost(next.lastIndex))
            restoredPosition = 0
        }
    }

    private fun message(label: String) {
        results.removeAllViews()
        results.addView(cssText(ctx, ctx.pageSize(PageSize.M), theme.secondaryTextColor).apply {
            text = label
            gravity = Gravity.CENTER
            val pad = ctx.px(16f)
            setPadding(pad, pad, pad, pad)
            lineBox(ctx, this, ctx.pageSize(PageSize.M), 1.6f)
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    companion object {
        internal val WORKER: Executor = Executors.newSingleThreadExecutor { work ->
            Thread(work, "Vitro-Logbook").apply { isDaemon = true }
        }
    }
}
