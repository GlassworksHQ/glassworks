/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartLegendView
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.HaGraph
import dev.glassworks.engine.vitro.cards.HaHistory
import dev.glassworks.engine.vitro.cards.HaLineChart
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.HaTimelineChart
import dev.glassworks.engine.vitro.cards.HistoryResult
import dev.glassworks.engine.vitro.cards.LineChartHost
import dev.glassworks.engine.vitro.cards.LineChartSpec
import dev.glassworks.engine.vitro.cards.cssText
import dev.glassworks.engine.vitro.cards.historyEntry
import dev.glassworks.engine.vitro.cards.lineBox
import dev.glassworks.engine.vitro.cards.scrollingLegend
import dev.glassworks.engine.vitro.cards.stateHistoryLineSpec
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.max

/**
 * HA's History panel (`ha-panel-history`, frontend 20261125.1) (#1736), in its narrow layout (870 CSS px or less: the
 * sources pane closed, a chip opens HA's sheet) and its wide one ([wide]: the sources pane, [SourcesPaneView], beside
 * the results, the toolbar's chip left out while it shows).
 *
 * - The top bar (`ha-top-app-bar-fixed`): the menu button, or the back arrow for `back=1`, the title, and the overflow
 *   menu (Download data, Add to dashboard).
 * - The toolbar, 56 px under a divider: the Sources chip (`ha-filter-pane-chip`, "Sources: N" for N entities) and the
 *   date range pill (`ha-date-range-nav`: previous, the range, next).
 * - The results: a spinner while the history loads, then `state-history-charts` as the panel sets it (`inside-labels`,
 *   `sync-charts`, device classes split): a timeline with each name under its bar, a line chart per unit and device
 *   class with its legend; hourly statistics merged before the first state. Or HA's empty state: nothing picked, or
 *   nothing found.
 *
 * What the native panel doesn't draw goes to HA's frontend at the panel's URL ([onFrontend]): the sources sheet on a
 * narrow screen (the chip, "Change sources"), the pane's add-target picker and filters, the date picker (the range),
 * the overflow menu, and the sidebar (the menu button). On a wide screen the chip and "Change sources" open the pane.
 * Previous and next move the range here ([onNavigate] with the new URL, replacing this one), as HA's do.
 */
internal class HistoryPanelView(
    private val ctx: VitroCardContext,
    private var query: HistoryQuery,
    /** HA's frontend at [url] (a control the native panel leaves to it). */
    private val onFrontend: (url: String) -> Unit,
    /** The panel's URL moved (previous or next): replaces the page's location, as HA's `navigate(…, {replace: true})`. */
    private val onNavigate: (path: String) -> Unit,
    /** The back arrow (`back=1`). */
    private val onBack: () -> Unit,
    /** HA's wide layout (wider than [NativePanels.NARROW_MAX_CSS]): the sources pane beside the results. */
    private val wide: Boolean = false,
    /**
     * Why HA's frontend shows the panel at a path rather than Vitro ([NativePanels.frontendReason]), or null: a target
     * change the pane makes is routed as a navigation to its new URL is.
     */
    private val reroute: (path: String) -> String? = { null },
) : LinearLayout(ctx.context) {
    private val theme = ctx.theme
    private val results = LinearLayout(ctx.context).apply { orientation = VERTICAL }
    private val rangeLabel: TextView
    private val toolbar = LinearLayout(ctx.context)

    /** The date range pill, built once: [sources] lays the toolbar out again around it. */
    private val pill: View by lazy { rangePill() }
    private val main = LinearLayout(ctx.context)

    private var toolbarChip: View? = null

    /**
     * Whether the history is loading (`_isLoading`): HA disables the pane, its chip and clear, the targets' remove and
     * Add target, and the toolbar's chip meanwhile.
     */
    private var loading = false
        set(value) {
            if (field == value) return
            field = value
            applyLoading()
        }


    /** `_sourcesShown()`: `_showSources ?? !narrow`, the pane open on a wide screen until closed. */
    private var sourcesShown = wide
    private var unsubscribe: (() -> Unit)? = null
    private var stream: HaGraph.Stream? = null
    private var stateHistory: HistoryResult? = null
    private var statistics: HistoryResult? = null
    private var statsDone = false
    private var generation = 0

    /** What the stream and the statistics answered, kept to compute the charts again as targets' states land. */
    private var streamed: Map<String, List<dev.glassworks.engine.vitro.cards.HistoryState>>? = null
    private var statsAnswer: JSONObject? = null

    /**
     * The back arrow (`_showBack`): set once from `back=1` as HA's `firstUpdated` reads it, for the panel's life. The
     * URL drops `back` (HA removes it at once); the arrow stays an arrow whatever the range does after.
     */
    private val showBack = query.back

    /** A control went to HA's frontend: once its page covers the panel ([onVisibilityChanged]), the panel goes. */
    private var handedOff = false

    /** The statistics' wait for HA's connection to come back (they failed with it), or null. */
    private var statsRetry: (() -> Unit)? = null

    /** The targets the store had no state for: followed until theirs lands ([followTargets]). */
    private val awaited = HashMap<String, () -> Unit>()

    init {
        orientation = VERTICAL
        setBackgroundColor(theme.backgroundColor)
        addView(topBar(), LayoutParams(MATCH_PARENT, ctx.px(HEADER)))
        // The charts take the results' width: the pane opening or closing changes it, and they're drawn again once
        // laid out at the new one (after this layout pass, not inside it).
        results.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol && or - ol > 0) post { if (stateHistory != null && statsDone) render() }
        }
        // `.main`: the pane (wide, while shown), then `.content-column`: the toolbar over the results.
        main.orientation = HORIZONTAL
        addView(main, LayoutParams(MATCH_PARENT, 0, 1f))
        val column = LinearLayout(ctx.context).apply { orientation = VERTICAL }
        toolbar.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
        }
        rangeLabel = cssText(ctx, CHIP_TEXT, theme.primaryTextColor)
        column.addView(toolbar, LayoutParams(MATCH_PARENT, ctx.px(55f)))
        column.addView(divider(), LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1)))
        // `.results`: 16 px all round, 8 px at the sides on a narrow screen.
        val side = ctx.px(if (wide) 16f else 8f)
        val scroll = ScrollView(ctx.context).apply {
            isFillViewport = true
            addView(results.apply { setPadding(side, ctx.px(16f), side, ctx.px(16f)) }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        column.addView(scroll, LayoutParams(MATCH_PARENT, 0, 1f))
        main.addView(column, LayoutParams(0, MATCH_PARENT, 1f))
        sources()
        showRange()
    }

    /**
     * The sources as they are now: the pane beside the results (wide, while shown) with its 1 px end border, and the
     * toolbar's chip, which `ha-panel-history` leaves out while the pane shows on a wide screen.
     */
    private fun sources() {
        // What the pane drawn again keeps of the last one: its group open or not, its scroll.
        val kept = (main.getChildAt(0) as? SourcesPaneView)?.state ?: SourcesPaneView.State()
        while (main.childCount > 1) main.removeViewAt(0)
        if (wide && sourcesShown) {
            val pane = SourcesPaneView(ctx, query, sourcesLabel(), onClose = { showSources(false) }, onClear = { setTargets(emptyMap()) },
                onRemove = { id -> setTargets(removed(id)) }, onFrontend = { toFrontend() }, onAddTarget = ::openPicker,
                restored = kept, disabled = loading)
            main.addView(pane, 0, LayoutParams(ctx.px(SourcesPaneView.WIDTH) - ctx.px(1f).coerceAtLeast(1), MATCH_PARENT))
            main.addView(divider(), 1, LayoutParams(ctx.px(1f).coerceAtLeast(1), MATCH_PARENT))
        }
        toolbar.removeAllViews()
        toolbarChip = if (wide && sourcesShown) null else sourcesChip().also {
            toolbar.addView(it, LayoutParams(WRAP_CONTENT, ctx.px(32f)).apply { marginEnd = ctx.px(16f) })
        }
        applyLoading()
        toolbar.addView(pill, LayoutParams(WRAP_CONTENT, ctx.px(34f)))
    }

    /** The chip opens or closes the pane on a wide screen (`_toggleSources`); on a narrow one, HA's sheet. */
    private fun showSources(show: Boolean) {
        if (sourcesShown == show) return
        sourcesShown = show
        sources()
        // The charts' width follows the results': drawn again once laid out at it (the listener in init).
    }

    /** The targets less [id]'s entity (`remove-target-item`), its key dropped when empty. */
    private fun removed(id: String): Map<String, List<String>> =
        query.targets.mapValues { (k, v) -> if (k == "entity_id") v - id else v }.filterValues { it.isNotEmpty() }

    /**
     * `_targetsChanged` / `_clearSources`: the panel's targets are [targets] now, its URL replaced with theirs
     * (`_updatePath`), and the history asked for again. HA's storage keeps its own (stored on its page only).
     */
    private fun setTargets(targets: Map<String, List<String>>) {
        val next = query.copy(targets = targets, back = false)
        // Routed as a navigation to the new URL is: targets HA's frontend showed (its stored filters), or none once it
        // showed any (HA opens its stored targets), are HA's frontend's at that URL.
        if (reroute(next.path()) != null) {
            handedOff = true
            onFrontend(next.path())
            return
        }
        query = next
        // A target no longer picked isn't followed any more (HA's own watch of it stays the engine's: bounded, cleared
        // with the dashboard).
        for (id in awaited.keys - query.entityIds.toSet()) awaited.remove(id)?.invoke()
        onNavigate(query.path())
        sources()
        load()
    }

    private fun sourcesLabel(): String =
        if (query.targetCount > 0) HaText.ui("ui.panel.history.sources_count", "count" to query.entityIds.size) else HaText.ui("ui.panel.history.sources")

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        load()
    }

    override fun onDetachedFromWindow() {
        detaching = true
        stop()
        detaching = false
        super.onDetachedFromWindow()
    }

    /** In [onDetachedFromWindow]: the parent may be walking its children to detach them all. */
    private var detaching = false

    /** Stops the history subscription, drops answers still on their way, and stops following the targets. */
    fun stop() {
        cancelLoad()
        awaited.values.forEach { it() }
        awaited.clear()
        // A picker still loading is dropped: its answer neither opens it nor hands off ([openPicker]).
        pickerLoad++
        pickerLoading = false
        closePicker()
    }

    /** HA's add-target picker over the panel, while it shows. */
    private var picker: TargetPickerView? = null
    private var pickerLoading = false

    /** Counts picker loads: an answer to an earlier one, or one the panel stopped meanwhile, is dropped. */
    private var pickerLoad = 0

    /** The picker on screen (tests). */
    internal val shownPicker: TargetPickerView? get() = picker

    /**
     * Add target (`ha-target-picker`'s `ha-generic-picker`): HA's lists read ([TargetPickerData]), then the picker over
     * the panel, a bottom sheet where `ha-generic-picker` opens one (`(max-width: 870px)` or `(max-height: 500px)`),
     * else a popover under [button]. Without HA's lists, HA's frontend's picker.
     */
    private fun openPicker(button: View) {
        if (picker != null || pickerLoading) return
        pickerLoading = true
        val load = ++pickerLoad
        TargetPickerData.load(ctx, query.targets) { inputs ->
            // The panel stopped (left, or another page) while HA answered: nothing opens, not even HA's picker.
            if (load != pickerLoad || !isAttachedToWindow) return@load
            pickerLoading = false
            val host = parent as? android.view.ViewGroup ?: return@load
            // The pane closed meanwhile (its chip): Add target is gone, and with it the picker it asked for.
            if (!button.isAttachedToWindow || !isAncestorOf(button)) return@load
            if (inputs == null) { toFrontend(); return@load }
            val sheet = width / ctx.dp <= NativePanels.NARROW_MAX_CSS || height / ctx.dp <= 500f
            val rect = android.graphics.Rect(0, 0, button.width, button.height)
            host.offsetDescendantRectToMyCoords(button, rect)
            val view = TargetPickerView(ctx, sheet, rect, { inputs }, onPick = { type, id ->
                closePicker()
                setTargets(added(type, id))
            }, onClose = ::closePicker)
            picker = view
            host.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
    }

    private fun closePicker() {
        val p = picker ?: return
        picker = null
        val host = p.parent as? android.view.ViewGroup ?: return
        // While the panel detaches its parent may be detaching every child: removing one then breaks that walk, so
        // the picker goes once it's done.
        if (!detaching) host.removeView(p)
        else android.os.Handler(android.os.Looper.getMainLooper()).post { if (p.parent === host) host.removeView(p) }
    }

    private fun isAncestorOf(v: View): Boolean {
        var p = v.parent
        while (p != null) { if (p === this) return true; p = p.parent }
        return false
    }

    /** `_targetPicked`: the targets with [id] added under its type's key, last. */
    private fun added(type: TargetPickerItems.Type, id: String): Map<String, List<String>> {
        val key = "${type.key}_id"
        val out = LinkedHashMap(query.targets)
        out[key] = (out[key].orEmpty() - id) + id
        return out
    }

    /** HA's frontend at the panel's URL, for a control the panel leaves to it. */
    private fun toFrontend() {
        handedOff = true
        onFrontend(query.path())
    }

    /**
     * The engine hides the native view once HA's page has painted over it (the hand-off's curtain settled): a panel
     * that handed off then stops its history and leaves, this panel only (a later one isn't this one's to remove).
     */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!handedOff || changedView === this || visibility == VISIBLE) return
        stop()
        ctx.main.post { (parent as? android.view.ViewGroup)?.removeView(this) }
    }

    private fun cancelLoad() {
        statsRetry?.invoke()
        statsRetry = null
        generation++
        unsubscribe?.invoke()
        unsubscribe = null
        stream = null
    }

    /**
     * HA's panel reads every target's name, icon, unit and device class from `hass.states`, which holds every entity;
     * Vitro's store holds the dashboard's. A target it has no state for is asked of HA ([VitroCardContext.watchEntity])
     * and, once its state lands, the charts are computed again with it (its name, its device class's chart).
     */
    private fun followTargets(ids: List<String>) {
        for (id in ids) {
            if (ctx.store[id] != null || id in awaited) continue
            awaited[id] = ctx.store.subscribe(id) { st ->
                ctx.main.post {
                    if (id !in awaited) return@post
                    // The pane's rows follow their entities themselves ("Entity not found" included): here, the charts,
                    // once its state lands.
                    if (st == null) return@post
                    awaited.remove(id)?.invoke()
                    recompute()
                }
            }
            ctx.watchEntity(id)
        }
    }

    /** The charts again from what HA answered, with the states the store has now. */
    private fun recompute() {
        val ids = query.entityIds
        streamed?.let { stateHistory = HaHistory.compute({ ctx.store[it] }, it, ids, temperatureUnit(), splitDeviceClasses = true) }
        statsAnswer?.let { statistics = HaHistory.statisticsToHistory({ ctx.store[it] }, it, ids, splitDeviceClasses = true) }
        render()
    }

    // --- The top bar ------------------------------------------------------------------------------------------------

    private fun topBar(): View {
        val vars = theme.vars
        fun varColor(name: String, fallback: Int): Int =
            vars[name]?.let { ThemeResolver.parseColor(ThemeResolver.resolveValue(it, vars, 0)) } ?: fallback
        val fg = varColor("app-header-text-color", theme.primaryTextColor)
        val bar = FrameLayout(ctx.context).apply { setBackgroundColor(varColor("app-header-background-color", theme.backgroundColor)) }
        val row = LinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.px(12f), 0, ctx.px(12f), 0)
        }
        // `ha-menu-button` (the sidebar, HA's frontend's) or, for `back=1`, `ha-icon-button-arrow-prev`.
        val lead = iconButton(if (showBack) "mdi:arrow-left" else "mdi:menu", fg,
            HaText.ui(if (showBack) "ui.common.back" else "ui.sidebar.sidebar_toggle")) {
            if (showBack) onBack() else toFrontend()
        }
        row.addView(lead, LayoutParams(ctx.px(48f), ctx.px(48f)))
        val title = cssText(ctx, 20f, fg).apply {
            text = HaText.ui("panel.history")
            maxLines = 1
        }
        lineBox(ctx, title, 20f, 1.2f)
        row.addView(title, LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = ctx.px(8f) })
        row.addView(iconButton("mdi:dots-vertical", fg, HaText.ui("ui.common.menu")) { toFrontend() },
            LayoutParams(ctx.px(48f), ctx.px(48f)))
        bar.addView(row, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // `--app-header-border-bottom`: the divider along its bottom edge.
        bar.addView(divider(), FrameLayout.LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1), Gravity.BOTTOM))
        return bar
    }

    private fun iconButton(icon: String, tint: Int, name: String, onClick: () -> Unit): View = FrameLayout(ctx.context).apply {
        addView(MdiIconView(ctx.context).apply { setIcon(icon, tint) }, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        contentDescription = name
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    // --- The toolbar ------------------------------------------------------------------------------------------------

    private fun outline(radius: Float, fill: Int = 0): GradientDrawable = GradientDrawable().apply {
        cornerRadius = radius * ctx.dp
        setColor(fill)
        setStroke(ctx.px(1f).coerceAtLeast(1), outlineColor())
    }

    private fun outlineColor(): Int =
        theme.vars["outline-color"]?.let { ThemeResolver.parseColor(ThemeResolver.resolveValue(it, theme.vars, 0)) } ?: theme.dividerColor

    /**
     * The toolbar's `ha-filter-pane-chip`, active with targets: on a wide screen it opens the pane, on a narrow one HA's
     * sources sheet (HA's frontend).
     */
    private fun sourcesChip(): View = sourcesChip(ctx, sourcesLabel(), query.targetCount > 0) {
        if (loading) return@sourcesChip
        if (wide) showSources(true) else toFrontend()
    }

    private fun applyLoading() {
        (main.getChildAt(0) as? SourcesPaneView)?.setDisabled(loading)
        toolbarChip?.let {
            it.isEnabled = !loading
            it.alpha = if (loading) SourcesPaneView.DISABLED_ALPHA else 1f
        }
    }

    /** `ha-date-range-nav`: one pill of previous, the range (its calendar icon) and next, the range's borders between. */
    private fun rangePill(): View {
        val pill = LinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = outline(10f)
            val pad = ctx.px(1f).coerceAtLeast(1)
            setPadding(pad, pad, pad, pad)
        }
        pill.addView(iconButton("mdi:chevron-left", theme.primaryTextColor, HaText.ui("ui.common.previous")) { step(false) },
            LayoutParams(ctx.px(32f), ctx.px(32f)))
        pill.addView(divider(), LayoutParams(ctx.px(1f).coerceAtLeast(1), MATCH_PARENT))
        val range = LinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.px(8f), 0, ctx.px(16f), 0)
            isClickable = true
            setOnClickListener { toFrontend() }
        }
        range.addView(MdiIconView(ctx.context).apply { setIcon("mdi:calendar", theme.primaryTextColor) }, LayoutParams(ctx.px(18f), ctx.px(18f)))
        lineBox(ctx, rangeLabel, CHIP_TEXT, 20f / CHIP_TEXT)
        range.addView(rangeLabel, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ctx.px(8f) })
        pill.addView(range, LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        pill.addView(divider(), LayoutParams(ctx.px(1f).coerceAtLeast(1), MATCH_PARENT))
        pill.addView(iconButton("mdi:chevron-right", theme.primaryTextColor, HaText.ui("ui.common.next")) { step(true) },
            LayoutParams(ctx.px(32f), ctx.px(32f)))
        return pill
    }

    /** `_formatRange(" – ")`: each end as `formatShortDateTimeWithConditionalYear`. */
    private fun showRange() {
        val now = ctx.now()
        rangeLabel.text = HaFormat.formatShortDateTimeWithConditionalYear(query.startMs, now) + " – " +
            HaFormat.formatShortDateTimeWithConditionalYear(query.endMs, now)
    }

    /** Previous or next: `shiftDateRange`, the URL replaced, the history asked for again. */
    private fun step(forward: Boolean) {
        val (s, e) = HistoryQuery.shift(query.startMs, query.endMs, forward)
        query = query.copy(startMs = s, endMs = e, back = false)
        showRange()
        onNavigate(query.path())
        load()
    }

    private fun divider(): View = View(ctx.context).apply { setBackgroundColor(theme.dividerColor) }

    // --- The results ------------------------------------------------------------------------------------------------

    /** `_getHistory` and `_getStats`: the stream for the range, and the hourly statistics from an hour before it. */
    private fun load() {
        cancelLoad()
        val gen = generation
        stateHistory = null
        statistics = null
        streamed = null
        statsAnswer = null
        statsDone = false
        val ids = query.entityIds
        if (query.targetCount == 0) return showEmpty(hasTargets = false)
        followTargets(ids)
        showSpinner()
        val s = HaGraph.Stream(null)
        stream = s
        unsubscribe = ctx.subscribeWsFresh({ streamMessage(ids) }, { ev, first ->
            ctx.main.post {
                if (gen != generation || stream !== s) return@post
                if (first) s.restart()
                val combined = s.process(ev, ctx.now())
                streamed = combined
                stateHistory = HaHistory.compute({ ctx.store[it] }, combined, ids, temperatureUnit(), splitDeviceClasses = true)
                render()
            }
        }, { _ ->
            ctx.main.post {
                if (gen != generation) return@post
                // `_subscribed.catch`: an empty history, so the empty state.
                stateHistory = HistoryResult(emptyList(), emptyList())
                render()
            }
        })
        loadStatistics(gen, ids)
    }

    /**
     * `_getStats`: the hourly statistics from an hour before the range. One that failed because HA's connection did
     * (`disconnected`, `send_failed`: no answer of HA's) counts as none for now, and is asked again for the same range
     * ([gen]) once HA is back; HA's own refusal stands.
     */
    private fun loadStatistics(gen: Int, ids: List<String>) {
        // `statsStartDate.setHours(statsStartDate.getHours() - 1)`, on the device's clock.
        val statsStart = Calendar.getInstance().apply { timeInMillis = query.startMs; add(Calendar.HOUR_OF_DAY, -1) }.timeInMillis
        val msg = JSONObject().put("type", "recorder/statistics_during_period")
            .put("start_time", HaGraph.isoString(statsStart))
            .put("end_time", HaGraph.isoString(query.endMs))
            .put("statistic_ids", JSONArray(ids))
            .put("period", "hour")
            .put("types", JSONArray(listOf("mean", "state")))
        ctx.callWs(msg) { ok, result, error ->
            ctx.main.post {
                if (gen != generation) return@post
                if (!ok && error?.optString("code") in CONNECTION_ERRORS && statsRetry == null) {
                    var handle: (() -> Unit)? = null
                    handle = ctx.watchConnection { connected ->
                        if (connected) ctx.main.post {
                            if (gen != generation || statsRetry !== handle) return@post
                            statsRetry = null
                            handle?.invoke()
                            loadStatistics(gen, ids)
                        }
                    }
                    statsRetry = handle
                }
                statsDone = true
                statsAnswer = (result as? JSONObject)?.takeIf { ok }
                statistics = if (ok && result is JSONObject) HaHistory.statisticsToHistory({ ctx.store[it] }, result, ids, splitDeviceClasses = true)
                else HistoryResult(emptyList(), emptyList())
                render()
            }
        }
    }

    /** `subscribeHistory(hass, …, start, end, ids)`. */
    private fun streamMessage(ids: List<String>): JSONObject = JSONObject()
        .put("type", "history/stream")
        .put("entity_ids", JSONArray(ids))
        .put("start_time", HaGraph.isoString(query.startMs))
        .put("end_time", HaGraph.isoString(query.endMs))
        .put("minimal_response", true)
        .put("no_attributes", !ids.any { HaGraph.needsAttributes(it, ctx.store[it] != null) })

    private fun temperatureUnit(): String? = ctx.haConfig().optJSONObject("unit_system")?.optString("temperature")?.takeIf { it.isNotEmpty() }

    private fun showSpinner() {
        loading = true
        results.removeAllViews()
        // `.progress-wrapper`: 16 px padding, the spinner centered at the top.
        results.addView(FrameLayout(ctx.context).apply {
            setPadding(0, ctx.px(16f), 0, ctx.px(16f))
            addView(HaSpinner(ctx, 48f), FrameLayout.LayoutParams(ctx.px(48f), ctx.px(48f), Gravity.CENTER_HORIZONTAL))
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /**
     * The panel's `render`: loading until the history (and the statistics, which merge into it) answered, then the
     * charts, or the empty state when they hold nothing.
     */
    private fun render() {
        val states = stateHistory ?: return
        if (!statsDone) return
        val history = HaHistory.merge(states, statistics)
        loading = false
        if (history.line.isEmpty() && history.timeline.isEmpty()) return showEmpty(hasTargets = true)
        results.removeAllViews()
        val start = query.startMs
        // `_computedEndTime`: the range's end, or now while it is still to come.
        val end = minOf(query.endMs, max(ctx.now(), newest(history)))
        val width = chartWidthCss()
        renderedWidthCss = width
        val tempUnit = temperatureUnit()
        val specs = history.line.map { u -> stateHistoryLineSpec(ctx, u, start, end, width, emptyMap(), emptyMap(), true, tempUnit, null, null, false) }
        // `_maxYWidth`: the line charts' y axes; a timeline with names inside reports none.
        val padding = specs.maxOfOrNull { HaLineChart.yAxis(it.first).third } ?: 0f
        var index = 0
        if (history.timeline.isNotEmpty()) {
            val rows = history.timeline
            for (r in rows) for (st in r.data) HaTimelineChart.stateColor(ctx, r.entityId, st.state)
            val chart = ChartView(ctx.context, ctx.dp).apply { heightCss = HaTimelineChart.height(rows.size, insideLabels = true) }
            chart.setScene { w -> HaTimelineChart.scene(rows, emptyMap(), start, end, padding, w, ctx, true, insideLabels = true) }
            results.addView(historyEntry(ctx, chart, timeline = true, first = index++ == 0, timelineTopMargin = 0f))
        }
        for ((spec, legend) in specs) {
            val padded = LineChartSpec(spec.lines, spec.xMin, spec.xMax, spec.unit, spec.heightCss, false, null, null, padding, windowStart = spec.windowStart)
            val box = LinearLayout(ctx.context).apply { orientation = VERTICAL }
            box.addView(LineChartHost(ctx, padded), LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            val chips = ChartLegendView(ctx).apply {
                setItems(legend)
                onLabel = { id -> ctx.openMoreInfo(id) }
            }
            box.addView(scrollingLegend(chips), LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            results.addView(historyEntry(ctx, box, timeline = false, first = index++ == 0))
        }
    }

    private fun newest(h: HistoryResult): Long = max(
        h.timeline.maxOfOrNull { it.data.lastOrNull()?.lastChanged ?: 0.0 } ?: 0.0,
        h.line.maxOfOrNull { u -> u.data.maxOfOrNull { it.states.lastOrNull()?.lastChanged ?: 0.0 } ?: 0.0 } ?: 0.0,
    ).toLong()

    /** The charts' width (CSS px): the results' less their sides. */
    private fun chartWidthCss(): Double =
        (results.width.takeIf { it > 0 }?.let { (it - results.paddingLeft - results.paddingRight) / ctx.dp.toDouble() }) ?: FALLBACK_WIDTH

    /**
     * `_renderEmptyState`: `ha-empty-state`'s chart icon (64 px), its heading and description, and "Change sources",
     * centered in what the results leave.
     */
    private fun showEmpty(hasTargets: Boolean) {
        loading = false
        results.removeAllViews()
        val col = LinearLayout(ctx.context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ctx.px(16f), ctx.px(32f), ctx.px(16f), ctx.px(32f))
        }
        col.addView(MdiIconView(ctx.context).apply { setIcon("mdi:chart-box-outline", theme.secondaryTextColor) }, LayoutParams(ctx.px(64f), ctx.px(64f)))
        val heading = cssText(ctx, 20f, theme.primaryTextColor, Inter.MEDIUM).apply {
            text = HaText.ui(if (hasTargets) "ui.panel.history.no_results_title" else "ui.panel.history.start_search_title")
            gravity = Gravity.CENTER
        }
        lineBox(ctx, heading, 20f, 1.2f)
        heading.maxWidth = ctx.px(EMPTY_TEXT_MAX)
        col.addView(heading, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ctx.px(16f) })
        val description = cssText(ctx, 14f, theme.secondaryTextColor).apply {
            text = HaText.ui(if (hasTargets) "ui.panel.history.no_results" else "ui.panel.history.start_search")
            gravity = Gravity.CENTER
        }
        lineBox(ctx, description, 14f, 1.5f)
        description.maxWidth = ctx.px(EMPTY_TEXT_MAX)
        col.addView(description, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ctx.px(16f) })
        val change = cssText(ctx, 14f, theme.primaryColor, Inter.MEDIUM).apply {
            text = HaText.ui("ui.panel.history.change_sources")
            isClickable = true
            // `_openSources`: the pane on a wide screen (already open: it stays), HA's sheet on a narrow one.
            setOnClickListener { if (wide) showSources(true) else toFrontend() }
        }
        lineBox(ctx, change, 14f, 1.2f)
        // HA's `ha-button appearance="plain"`: its label centered in the button's 40 px.
        change.gravity = Gravity.CENTER
        col.addView(change, LayoutParams(WRAP_CONTENT, ctx.px(40f)).apply { topMargin = ctx.px(16f) })
        results.addView(FrameLayout(ctx.context).apply {
            addView(col, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        }, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    /** Whether the sources pane shows (tests). */
    internal val paneShown: Boolean get() = wide && sourcesShown

    /** The width the charts were last drawn for, CSS px (tests). */
    internal var renderedWidthCss = 0.0
        private set

    /** The query the panel shows now (tests). */
    internal val shown: HistoryQuery get() = query

    companion object {
        /** `--header-height`. */
        const val HEADER = 56f

        /** The chips' label size, as HA's page draws it (`ha-assist-chip`'s label). */
        const val CHIP_TEXT = 12.25f

        /** A call that failed with HA's connection, not by HA's answer ([HaDashboardClient]'s own codes). */
        private val CONNECTION_ERRORS = setOf(HaDashboardClient.DISCONNECTED, HaDashboardClient.SEND_FAILED)

        /** `ha-empty-state`'s `.content`: 500 px at most, less its 16 px sides, for its text. */
        const val EMPTY_TEXT_MAX = 468f

        /** Until laid out: the Mirror's width less the results' sides. */
        const val FALLBACK_WIDTH = 704.0
    }
}

/**
 * `ha-filter-pane-chip`: the tune icon and [label] in an outlined chip (10 px corners), its container tinted while
 * [active] (`--ha-assist-chip-active-container-color`). The toolbar's, and the pane header's (always active).
 */
internal fun sourcesChip(ctx: VitroCardContext, label: String, active: Boolean, onClick: () -> Unit): View {
    val theme = ctx.theme
    val outline = theme.vars["outline-color"]?.let { ThemeResolver.parseColor(ThemeResolver.resolveValue(it, theme.vars, 0)) } ?: theme.dividerColor
    val fill = if (!active) 0 else theme.vars["ha-assist-chip-active-container-color"]?.let { ThemeResolver.parseColor(ThemeResolver.resolveValue(it, theme.vars, 0)) }
        ?: ((theme.primaryColor and 0x00FFFFFF) or (0x33 shl 24))
    val chip = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.px(8f), 0, ctx.px(16f), 0)
        background = GradientDrawable().apply {
            cornerRadius = 10f * ctx.dp
            setColor(fill)
            setStroke(ctx.px(1f).coerceAtLeast(1), outline)
        }
        isClickable = true
        setOnClickListener { onClick() }
    }
    chip.addView(MdiIconView(ctx.context).apply { setIcon("mdi:tune-variant", theme.primaryTextColor) }, LinearLayout.LayoutParams(ctx.px(18f), ctx.px(18f)))
    val text = cssText(ctx, HistoryPanelView.CHIP_TEXT, theme.primaryTextColor).apply { this.text = label }
    lineBox(ctx, text, HistoryPanelView.CHIP_TEXT, 20f / HistoryPanelView.CHIP_TEXT)
    chip.addView(text, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ctx.px(8f) })
    return chip
}
