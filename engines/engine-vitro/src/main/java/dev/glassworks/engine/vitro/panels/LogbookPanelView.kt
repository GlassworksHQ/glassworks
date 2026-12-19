/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import dev.glassworks.engine.vitro.cards.HaGraph
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.LogbookCardView
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.cards.LogbookItem
import dev.glassworks.engine.vitro.cards.LogbookRows
import dev.glassworks.engine.vitro.cards.LogbookUsersFeed
import dev.glassworks.engine.vitro.cards.cssText
import dev.glassworks.engine.vitro.cards.lineBox
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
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
) : RecorderPanelView(ctx, query, onFrontend, onNavigate, onBack, wide, reroute, worker) {
    private var unsubscribe: (() -> Unit)? = null
    private var snapshot: (() -> Unit)? = null
    @Volatile private var generation = 0
    private var entries = emptyList<LogbookEntry>()
    private class FilterInput(val entries: List<LogbookEntry>, val active: () -> Boolean)
    private var filterInput: FilterInput? = null
    private val users = LogbookUsersFeed(ctx) { refreshRows() }
    private val rows = LogbookRows(ctx, { users.users },
        if (wide) LogbookRows.Layout.TIMELINE else LogbookRows.Layout.LIST, showCause = true)
    private val adapter = Entries()
    override val insetScroller: android.view.ViewGroup get() = list

    private val list = ListView(context).apply {
        divider = null
        dividerHeight = 0
        isVerticalScrollBarEnabled = false
        this.adapter = this@LogbookPanelView.adapter
    }
    private val floating = rows.dateView("").apply {
        setPadding(ctx.px(16f), ctx.px(8f), ctx.px(16f), ctx.px(8f))
        setBackgroundColor(theme.cardBackgroundColor)
    }
    private val timeline = FrameLayout(context).apply {
        addView(list, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(floating, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        list.setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: android.widget.AbsListView, state: Int) = Unit
            override fun onScroll(view: android.widget.AbsListView, first: Int, visible: Int, total: Int) = updateDate()
        })
    }

    override fun cancelLoad() {
        generation++
        unsubscribe?.invoke()
        unsubscribe = null
        snapshot?.invoke()
        snapshot = null
        users.stop()
        filterInput = null
        entries = emptyList()
        fractions = FloatArray(0)
        adapter.notifyDataSetChanged()
        results.removeAllViews()
    }

    /** A first event replaces the connection, including its budget and any render already posted to main. */
    private class Connection(limit: Long) {
        val remaining = AtomicLong(limit / LogbookFeed.BYTES_PER_ROW)
        val feed = LogbookFeed(limit) // Worker only. The main thread gets immutable snapshots.
        val pending = AtomicReference<List<LogbookEntry>?>()
    }

    override fun load() {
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
                    if (active()) stream.pending.getAndSet(null)?.let { applyCauses(FilterInput(it, ::active)) }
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
        adapter.notifyDataSetChanged()
        filterInput?.takeIf { it.active() }?.let(::applyCauses)
    }

    /** ha-logbook filters the accumulated rows, so changes to the person list never resubscribe. */
    private fun applyCauses(input: FilterInput) {
        val causes = query.filters.causes
        if (causes.isEmpty()) return render(input.entries)
        filterInput = input
        val people = users.users
        worker.execute {
            val visible = input.entries.filter { e -> HaLogbook.causeKey(e, people) { ctx.store[it] } in causes }
            ctx.main.post {
                // A reconnect can retire this stream before its replacement has produced any rows.
                if (input === filterInput && input.active() && people === users.users) render(visible)
            }
        }
    }

    private fun render(next: List<LogbookEntry>) {
        if (next === entries && timeline.parent != null) return
        entries = next
        fractions = FloatArray(next.size) { Float.NaN }
        if (next.isEmpty()) {
            if (query.targetCount > 0 || query.filters.active) showEmpty(hasTargets = true)
            else message(HaText.ui("ui.components.logbook.entries_not_found"))
            return
        }
        if (timeline.parent == null) {
            results.removeAllViews()
            results.addView(timeline, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        adapter.notifyDataSetChanged()
        updateDate()
    }

    private fun message(label: String) {
        results.removeAllViews()
        results.addView(cssText(ctx, 14f, theme.secondaryTextColor).apply {
            text = label
            gravity = Gravity.CENTER
            val pad = ctx.px(16f)
            setPadding(pad, pad, pad, pad)
            lineBox(ctx, this, 14f, 1.6f)
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun date(entry: LogbookEntry) =
        LogbookCardView.dateHeader((entry.whenSec * 1000).toLong(), ctx.now(), HaLocale.timeZone())

    private fun updateDate() {
        val entry = entries.getOrNull(list.firstVisiblePosition) ?: return
        val label = date(entry)
        if (floating.text != label) rows.setDate(floating, label)
    }

    /**
     * Each shown item's exact-top fraction ([LogbookItem.fraction]) by position, for the entries shown now. lit-virtualizer
     * puts an item at the sum of the measured heights above it, so the fraction is carried down from the item laid out
     * just above, which the ListView has measured when it asks for the next one. An item scrolled back into view keeps
     * the fraction it had; one never shown under a measured item starts at 0. Nothing off screen is measured. NaN is
     * "not known yet", so a known 0 stays one. Sized to the entries when they're rendered.
     */
    private var fractions = FloatArray(0)

    /**
     * Whether the items stack from their fractions: the wide timeline, whose rows are whole px (72 CSS px at least,
     * 108 device px). A narrow list row is a stack of 22.4 and 19.2 CSS px lines, unrounded in HA, which its row
     * doesn't report yet; stacked from whole-px rows, its second day's rows moved up and their chevrons a px past HA's
     * (logbook-panel-light-narrow), so the list keeps whole px until its rows report their exact heights.
     */
    private val stacked = wide

    private fun fractionAt(position: Int): Float {
        if (position == 0 || !stacked) return 0f
        val above = list.getChildAt(position - 1 - list.firstVisiblePosition) as? LogbookItem
        val cached = if (position < fractions.size) fractions[position] else Float.NaN
        val f = if (above != null && above.position == position - 1 && !above.isLayoutRequested) above.nextFraction
        else if (cached.isNaN()) 0f else cached
        if (position < fractions.size) fractions[position] = f
        return f
    }

    /** Like lit-virtualizer, each visible item owns its day's header if it starts the day. */
    private inner class Entries : BaseAdapter() {
        override fun getCount() = entries.size
        override fun getItem(position: Int) = entries[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val e = getItem(position)
            val tz = HaLocale.timeZone()
            val first = position == 0 || !LogbookCardView.sameDay(e, entries[position - 1], tz)
            val last = position == entries.lastIndex || !LogbookCardView.sameDay(e, entries[position + 1], tz)
            // The dashboard may not watch this entity. Ask only for entities scrolled into view.
            e.entityId?.takeUnless(ctx.store::isAnswered)?.let { id ->
                if (snapshot == null) {
                    val gen = generation
                    snapshot = ctx.store.subscribeSnapshot {
                        ctx.main.post { if (generation == gen) notifyDataSetChanged() }
                    }
                }
                ctx.watchEntity(id)
            }
            val box = convertView as? LogbookItem ?: LogbookItem(context)
            box.removeAllViews()
            box.position = position
            box.fraction = fractionAt(position)
            if (first) box.addView(rows.dateView(date(e)), LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            val row = rows.row(e, first, last, HaLogbook.NameDetail.AREA)
            row.isClickable = false
            box.addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            box.setGuardedClickListener { toFrontend() }
            return box
        }
    }

    companion object {
        internal val WORKER: Executor = Executors.newSingleThreadExecutor { work ->
            Thread(work, "Vitro-Logbook").apply { isDaemon = true }
        }
    }
}
