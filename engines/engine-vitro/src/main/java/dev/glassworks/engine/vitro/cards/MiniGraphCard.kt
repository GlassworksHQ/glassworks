/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.HaRootVars
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import org.json.JSONObject
import dev.glassworks.engine.vitro.model.text

/**
 * `custom:mini-graph-card` 0.13.0 drawn natively (kalkih/mini-graph-card, `src/main.js`, `src/style.js`): its header
 * (name and icon), the entities' states, the extrema, the legend, the graph ([MiniGraphChart], from [MiniGraphGraph])
 * and its bound labels, laid out in CSS px as the card's stylesheet places them ([MiniGraphLayout]). It reads each
 * entity's history with `GET /api/history/period` as the card does, one entity per request, through the session's
 * history read. `native-options.json` lists the options drawn here; any other sends the card to its island.
 */
class MiniGraphCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight {
    private val mg = MiniGraphConfig(config.raw)
    private val colors = MiniGraphColors(mg, ::cssColor)
    private val text = ctx.theme.primaryTextColor
    private val fs = mg.fontSize.toFloat()
    private val fh = mg.fontSizeHeader.toFloat()

    /** The entities' states, by index ([observe]). */
    private val states = arrayOfNulls<EntityState>(mg.entities.size)

    private val graphs: List<MiniGraphGraph> = MiniGraphData.graphs(mg)


    /** The bounds of each axis, kept from one read to the next as the card keeps them (`main.js:876-892`). */
    private var bound = doubleArrayOf(0.0, 0.0)
    private var boundSecondary = doubleArrayOf(0.0, 0.0)

    private val layout = MiniGraphLayout(ctx, mg)
    /** Its rows before rounding, and the graph's shape in the cell's exact width (#3469); NaN with no exact width. */
    override val exactHeightPx: Float
        get() = ExactOrigin.exactWidthOf(this)?.let { layout.exactHeightPx(it - paddingLeft - paddingRight) + paddingTop + paddingBottom } ?: Float.NaN

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        layout.graphReachesDown(bottom - top - measuredHeight)
    }

    private val name = layout.text(1.2f * fh, text, Inter.MEDIUM, 1.6f, cut = true)
    private val icon = MdiIconView(ctx.context)
    private val primary = StateViews(0)
    private val secondary: StateViews? = mg.entities.indices.drop(1).singleOrNull { mg.entities[it].showState }?.let { StateViews(it) }
    private val chart = MiniGraphChart(ctx.context, ctx.theme.backgroundColor)
    private val legend = ArrayList<MiniGraphLayout.LegendItem>()
    private val info = ArrayList<MiniGraphLayout.InfoItem>()
    private val labels = layout.Labels(ctx.theme.backgroundColor, 0.15f * fs + 8.5f)
    private val labelsSecondary = layout.Labels(ctx.theme.backgroundColor, 0.15f * fs + 8.5f)

    /** One entity's state: an indicator, the value and its unit (`renderState`, `main.js:287-313`). */
    private inner class StateViews(val index: Int) {
        val value: TextView = layout.text(2.4f * fs, text, Inter.LIGHT, 1.2f, cut = true)
        val uom: TextView = layout.text(1.4f * fs, text, Inter.REGULAR, 1.6f, cut = true).apply { alpha = 0.6f }
        val indicator: MiniGraphLayout.Dot? = if (index == 0 && mg.entities.getOrNull(0)?.showIndicator == true) MiniGraphLayout.Dot(ctx.context) else null
    }

    // History reads: the newest answer per entity wins, and one that comes back after the card stopped showing doesn't.
    private var historyGeneration = 0
    private val historyRequest = IntArray(mg.entities.size)
    private val historyApplied = IntArray(mg.entities.size)
    private val history = arrayOfNulls<List<HistoryPoint>>(mg.entities.size)
    private val historyRefresh = Runnable { loadHistory() }
    private var lastStateRead = 0L

    /**
     * When the last read started ([VitroCardContext.now]), so a card that resumes reads only once a refresh is due.
     * Declared before `init`, whose read sets it: an initializer after `init` would run later and reset it to 0, and the
     * card's first resume would then read again at once.
     */
    private var lastReadAt = 0L

    init {
        layout.header = if (mg.showName || mg.showIcon) MiniGraphLayout.Header(if (mg.showName) name else null, if (mg.showIcon) icon else null) else null
        layout.primary = if (mg.showState) MiniGraphLayout.StateRow(primary.indicator, primary.value, primary.uom) else null
        layout.secondary = if (mg.showState) secondary?.let { MiniGraphLayout.StateRow(null, it.value, it.uom) } else null
        layout.chart = chart
        layout.labels = if (mg.labelsVisible) labels else null
        layout.labelsSecondary = if (mg.labelsSecondaryVisible) labelsSecondary else null
        layout.addAll()
        addView(layout, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        buildLegend()

        mg.entities.forEachIndexed { i, e ->
            observe(e.entity) { s ->
                val changed = states[i]?.state != s?.state
                states[i] = s
                render()
                // A new state reads the history again (`set hass`, main.js:57-82), at most once a minute here.
                if (changed && s != null && ctx.now() - lastStateRead > STATE_READ_MIN_MS && historyRequest.any { it > 0 }) {
                    lastStateRead = ctx.now()
                    loadHistory()
                }
            }
        }
        isClickable = true
        setGuardedClickListener { tap(mg.tapAction.text("entity") ?: mg.entities.firstOrNull()?.entity) }
        primary.value.setGuardedClickListener { tap(mg.entities.firstOrNull()?.entity) }
        primary.uom.setGuardedClickListener { tap(mg.entities.firstOrNull()?.entity) }
        secondary?.let { sv -> val id = mg.entities[sv.index].entity; sv.value.setGuardedClickListener { tap(id) }; sv.uom.setGuardedClickListener { tap(id) } }
        loadHistory()
    }

    /** handleClick.js: the card's `tap_action` for [entityId]; mini-graph-card runs no hold or double tap. */
    private fun tap(entityId: String?) {
        val a = mg.tapAction
        val action = when (a.optString("action", "more-info")) {
            "more-info" -> ActionConfig("more-info")
            // A path, url or service left empty (JSON null) is none, never the text "null" (#1659).
            "navigate" -> a.text("navigation_path")?.let { ActionConfig("navigate", navigationPath = it) }
            "url" -> a.text("url")?.let { ActionConfig("url", urlPath = it) }
            "call-service" -> a.text("service")?.let { ActionConfig("call-service", service = it, serviceData = a.optJSONObject("service_data") ?: JSONObject()) }
            else -> null
        } ?: return
        ctx.performAction(action, entityId)
    }

    private fun buildLegend() {
        val shown = mg.visibleEntities.filter { mg.entities[it].showLegend }
        if (shown.size <= 1 || !mg.showLegend) return
        for (i in shown) {
            val item = layout.legendItem(fs, text)
            val id = mg.entities[i].entity
            item.text.setGuardedClickListener { tap(id) }
            item.index = i
            legend += item
        }
        layout.legend = legend
    }

    /** A CSS color as the card's page resolves it (`var(--accent-color)`, CSS's names, `#hex`, `rgb()`). */
    private fun cssColor(raw: String): Int? {
        val v = raw.trim()
        when (v.replace(" ", "")) {
            "var(--accent-color)" -> return ctx.theme.accentColor
            "var(--primary-color)" -> return ctx.theme.primaryColor
        }
        return ButtonCardCss.color(v, HaRootVars.of(ctx.theme.dark) + ctx.theme.vars)
    }

    /** `computeName(i)` (`main.js:695-699`): the entity's own `name`, else its friendly name, else its id. */
    private fun computeName(i: Int): String {
        val e = mg.entities[i]
        return e.name ?: (states[i]?.attributes?.get("friendly_name") as? String)?.ifEmpty { null } ?: states[i]?.entityId ?: e.entity
    }

    /** `computeUom(i)` (`main.js:710-724`). */
    private fun computeUom(i: Int): String =
        mg.entities[i].unit ?: mg.unit ?: (states[i]?.attributes?.get("unit_of_measurement") as? String).orEmpty()

    private fun formatState(raw: String?): String =
        MiniGraphColors.formatState(MiniGraphColors.parseFloatJs(raw ?: ""), mg.decimals, HaLocale.current.language)

    /** Everything that follows the states: the texts, the adaptive colors and the legend's dots. */
    private fun render() {
        val s0 = states.getOrNull(0)
        // `this.color`: entity 0's color for its state (`shouldUpdate`, main.js:150-159).
        val color0 = colors.color(s0?.state, 0)
        // The card is one control (its tap): TalkBack reads its name and state even when it shows neither.
        if (mg.entities.isNotEmpty()) {
            val label = "${mg.name ?: computeName(0)}, ${formatState(s0?.state)} ${computeUom(0)}".trimEnd()
            if (contentDescription?.toString() != label) contentDescription = label
        }
        if (mg.showName) {
            setText(name, mg.name ?: computeName(0))
            name.setTextColor(if (mg.nameAdaptiveColor) color0 else text)
            name.alpha = if (mg.nameAdaptiveColor) 1f else 0.65f
        }
        if (mg.showIcon) {
            val iconName = MdiIcons.resolveIconName(mg.icon, s0).ifEmpty { "mdi:thermometer" }
            icon.setIcon(iconName, if (mg.iconAdaptiveColor) color0 else ctx.theme.stateIconColor)
        }
        for (sv in listOfNotNull(primary, secondary)) {
            val st = states[sv.index]
            setText(sv.value, formatState(st?.state))
            setText(sv.uom, computeUom(sv.index))
            val c = if (mg.entities[sv.index].stateAdaptiveColor) colors.color(st?.state, sv.index) else text
            sv.value.setTextColor(c)
            sv.uom.setTextColor(c)
            sv.indicator?.color = colors.color(st?.state, sv.index)
        }
        for (item in legend) {
            setText(item.text, computeName(item.index))
            item.dot.color = colors.color(states[item.index]?.state, item.index)
        }
        layout.requestLayout()
    }

    private fun setText(tv: TextView, value: String) {
        if (tv.tag == value) return
        tv.tag = value
        tv.text = value
        layout.lineBoxOf(tv)
    }

    /**
     * Reads each graphed entity's history (`updateEntity`, `main.js:905-1008`), one request per entity as the card's
     * REST reads are; while the card shows and is drawn, again every [HISTORY_REFRESH_MS], and once more when it
     * shows again. A card in a hidden cached view or culled out of the drawn band ([paused]) doesn't read on a timer.
     */
    private fun loadHistory() {
        ctx.main.removeCallbacks(historyRefresh)
        val gen = historyGeneration
        lastReadAt = ctx.now()
        if (isAttachedToWindow && isShown && !paused) ctx.main.postDelayed(historyRefresh, HISTORY_REFRESH_MS)
        mg.entities.forEachIndexed { i, e ->
            if (!e.showGraph) return@forEachIndexed
            val seq = ++historyRequest[i]
            val read = { map: Map<String, List<HistoryPoint>> ->
                val pts = map[e.entity].orEmpty()
                ctx.main.post {
                    if (gen != historyGeneration || seq <= historyApplied[i]) return@post
                    historyApplied[i] = seq
                    history[i] = pts
                    applyHistory()
                }
                Unit
            }
            // A graph up to now reads a minute past it, so a panel whose clock is behind Home Assistant's still gets the
            // newest change; a day's or an hour's window ends where the card's does.
            if (mg.groupBy == "date" || mg.groupBy == "hour") ctx.fetchHistoryUntil(listOf(e.entity), mg.hours.toInt(), windowEnd(), read)
            else ctx.fetchHistory(listOf(e.entity), mg.hours.toInt(), read)
        }
    }

    /** Where the graph's window ends: now, or the next midnight or hour in the browser's zone. */
    private fun windowEnd(): Long = MiniGraphData.windowEnd(mg.groupBy, ctx.now(), HaLocale.deviceTimeZone().toZoneId())

    /** `updateData` (`main.js:772-823`) once the histories are in: the graphs, the bounds, the paths and the extrema. */
    private fun applyHistory() {
        val end = windowEnd().toDouble()
        mg.entities.forEachIndexed { i, e -> history[i]?.let { MiniGraphData.update(graphs[i], e, it, end) } }
        // `renderGraph` waits for every graphed entity's history (`main.js:330-334`).
        if (mg.entities.indices.any { mg.entities[it].showGraph && !graphs[it].hasHistory }) return
        val visible = mg.visibleEntities
        MiniGraphData.bounds(mg, graphs, bound, boundSecondary).let { (p, s) -> bound = p; boundSecondary = s }
        val series = ArrayList<MiniGraphChart.Series>()
        mg.entities.forEachIndexed { i, e ->
            val g = graphs[i]
            if (!g.hasHistory || g.xs.isEmpty()) return@forEachIndexed
            val b = if (e.secondary) boundSecondary else bound
            g.min = b[0]
            g.max = b[1]
            if (mg.bars) {
                val bars = g.bars(series.size, visible.size, mg.barSpacing)
                series += MiniGraphChart.Series(null, null, null, colors.color(states[i]?.state, i), null, null, bars, IntArray(bars.size) { colors.color(bars.v[it].toString(), i) })
                return@forEachIndexed
            }
            val coords = g.drawnCoords()
            val line = g.path(coords)
            val gradient = if (mg.thresholds.isNotEmpty() && e.color == null) colors.gradient(g.min, g.max) else null
            val points = if (mg.pointsVisible && e.showPoints) g.points(coords) else null
            series += MiniGraphChart.Series(
                line = line.takeIf { e.showLine },
                fill = if (mg.showFill && e.showFill) g.fill(line, coords) else null,
                points = points,
                color = colors.color(states[i]?.state, i),
                gradient = gradient,
                pointColors = if (gradient != null && points != null) IntArray(points.size) { colors.color(points.v[it].toString(), i) } else null,
            )
        }
        chart.setGraph(series, mg.height, mg.lineWidth, mg.showFill, mg.fade)
        // `renderLabels` draws an axis' labels only when a visible entity is on it (main.js:602-620).
        if (visible.any { !mg.entities[it].secondary }) labels.set(formatState(bound[1].toString()), formatState(bound[0].toString()))
        if (visible.any { mg.entities[it].secondary }) labelsSecondary.set(formatState(boundSecondary[1].toString()), formatState(boundSecondary[0].toString()))
        updateExtrema(history[0].orEmpty())
        render()
    }

    /** `updateExtrema` (`main.js:1021-1037`): entity 0's lowest, mean and highest state over the [window], with times. */
    private fun updateExtrema(window: List<HistoryPoint>) {
        if (!mg.showExtrema && !mg.showAverage) return
        val ex = MiniGraphData.extrema(window) ?: return
        val lo = ex.min
        val hi = ex.max
        val avg = ex.avg
        val uom = computeUom(0)
        val locale = HaLocale.current.copy(timeFormat = if (mg.hour24) "24" else "12", timeZone = "local")
        // `getTime` is the browser's `toLocaleString` (utils.js:13): HA's page wraps "4:50" over "PM" in a narrow item.
        fun time(p: HistoryPoint) = HaFormat.formatTime((p.epochSec * 1000).toLong(), locale)
        val entries = buildList {
            if (mg.showExtrema) add(Triple("Min", formatState(lo.value.toString()), time(lo)))
            if (mg.showAverage) add(Triple("Avg", formatState(avg.toString()), ""))
            if (mg.showExtrema) add(Triple("Max", formatState(hi.value.toString()), time(hi)))
        }
        if (info.isEmpty()) {
            entries.forEach { _ -> info += layout.infoItem(fs, text) }
            layout.info = info
        }
        entries.forEachIndexed { k, (type, value, t) ->
            val item = info[k]
            setText(item.type, type)
            // `${computeState(state)} ${computeUom(0)}`: the space stays when the unit is empty.
            setText(item.value, "$value $uom".trimEnd())
            setText(item.time, t)
        }
    }

    private var historyShown = false
    private var attachedBefore = false

    /**
     * Hidden (a cached view not shown) or culled: the refresh stops, and an answer already on its way still lands. On
     * resume it reads at once if a refresh came due meanwhile, else when it does, so a card scrolled in and out of the
     * drawn band doesn't read its history each time.
     */
    override fun onPausedChanged(paused: Boolean) {
        ctx.main.removeCallbacks(historyRefresh)
        if (paused || !isAttachedToWindow || !isShown) return
        val wait = lastReadAt + HISTORY_REFRESH_MS - ctx.now()
        if (wait <= 0) loadHistory() else ctx.main.postDelayed(historyRefresh, wait)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        historyShown = isShown
        val again = attachedBefore
        attachedBefore = true
        if (isShown && !paused) {
            if (again) loadHistory() else {
                ctx.main.removeCallbacks(historyRefresh)
                ctx.main.postDelayed(historyRefresh, HISTORY_REFRESH_MS)
            }
        }
    }

    override fun onDetachedFromWindow() {
        ctx.main.removeCallbacks(historyRefresh)
        historyGeneration++
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isAttachedToWindow) return
        val shown = isShown
        if (shown == historyShown) return
        historyShown = shown
        if (!shown) {
            ctx.main.removeCallbacks(historyRefresh)
            historyGeneration++
        } else if (!paused) {
            loadHistory()
        }
    }

    private companion object {
        /** How often a shown graph reads its history again. */
        const val HISTORY_REFRESH_MS = 5 * 60_000L

        /** The least time between two reads a state change starts. */
        const val STATE_READ_MIN_MS = 60_000L
    }
}

internal object MiniGraphCardSpec : CardSpec(
    type = "custom:mini-graph-card",
    build = { MiniGraphCardView(ctx, card) },
    // `getCardSize() { return 3; }` (main.js:1075-1077).
    masonry = MasonrySize.Static { 3 },
    optionCheck = { MiniGraphCompat.check(raw, reasons) },
)
