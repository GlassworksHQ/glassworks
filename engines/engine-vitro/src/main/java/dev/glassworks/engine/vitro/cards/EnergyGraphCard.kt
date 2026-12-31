/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaEntityName
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyDeviceGraphs
import dev.glassworks.engine.vitro.energy.EnergyGraph
import dev.glassworks.engine.vitro.energy.EnergyGraphInput
import dev.glassworks.engine.vitro.energy.EnergyMeter
import dev.glassworks.engine.vitro.energy.EnergyMeterGraph
import dev.glassworks.engine.vitro.energy.EnergyNames
import dev.glassworks.engine.vitro.energy.EnergyPart
import dev.glassworks.engine.vitro.energy.EnergyPeriod
import dev.glassworks.engine.vitro.energy.EnergyPowerGraph
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergySeries
import dev.glassworks.engine.vitro.energy.EnergySums
import dev.glassworks.engine.vitro.energy.EnergyUsageGraph
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthy
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.CardSpill
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.coverPadding
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What an energy card calls its statistics: by the names Home Assistant gives their entities and devices. */
internal class EnergyStatNames(private val ctx: VitroCardContext, private val data: EnergyData) : EnergyNames {
    override fun label(id: String): String {
        val state = ctx.store[id]
        if (state != null) return HaEntityName.formatDefault(id, state.friendlyName)
        return data.statsMetadata[id]?.takeIf { !it.isNull("name") }?.optString("name")?.ifEmpty { null } ?: id
    }

    override fun device(id: String): String? = ctx.store[id]?.let { HaEntityName.format(DEVICE, id, it.friendlyName) }

    private companion object {
        /** `ENERGY_DEVICE_NAME`. */
        val DEVICE: JSONArray = JSONArray().put(JSONObject().put("type", "parent_device")).put(JSONObject().put("type", "device"))
    }
}

/** What the charts of [resource]'s devices read beyond the energy itself. */
internal fun deviceParts(resource: String): Set<EnergyPart> = when (resource) { "gas" -> setOf(EnergyPart.GAS); "water" -> setOf(EnergyPart.WATER); else -> emptySet() }

/**
 * The resource a devices chart's [config] names, else the card's [own]. Before 2027.1 HA doesn't read `resource`. A card is
 * built again only for a release that turns out older ([HaRelease.drawnBy]), so an unknown one reads it.
 */
internal fun deviceResource(config: CardConfig, haConfig: JSONObject, own: String): String =
    (config.raw.opt("resource") as? String)?.takeIf { HaRelease.has(HaChange.ENERGY_RESOURCES, haConfig) } ?: own

/** What a chart of bars shows beyond the energy itself. */
private val BARS = setOf(EnergyPart.COMPARE, EnergyPart.NAMES)

/**
 * HA's energy charts (hui-energy-usage-graph-card.ts and its likes, frontend 20261125.5): the home's energy by period in
 * stacks of bars, or its power as lines, over its collection's period and beside the one it's compared with, with the
 * totals by the title and a legend that hides series.
 */
class EnergyGraphCardView internal constructor(
    ctx: VitroCardContext, private val config: CardConfig, private val kind: Kind, private val hostContext: VitroCardContext = ctx,
    /** Whose devices the devices chart shows. */
    private val resource: String = EnergyPrefs.ELECTRICITY,
) : EnergyCardView(ctx, config, kind.parts + deviceParts(resource)), ExactHeight {
    internal val hostPalette = EnergyHostPalette(this, hostContext, ctx)
    private val paletteTracker = EnergyPaletteTracker(hostPalette)
    private fun currentInk(series: List<EnergySeries> = graph?.series.orEmpty()) = EnergyInk(ctx, hostPalette.snapshot(series))

    private fun refreshPalette() = paletteTracker.refresh(
        series = graph?.series, hasChart = onChart != null, tipOpen = ChartTips.isOver(chart),
        onLegend = ::showLegend, onChart = host::again,
        onPointer = { chart.over = laidOut?.pointer(pointed, ctx, it) }, onRepaintTip = { ChartTips.repaint(chart) },
    )

    internal enum class Kind(val parts: Set<EnergyPart>) {
        USAGE(BARS), SOLAR(BARS), GAS(BARS + EnergyPart.GAS), WATER(BARS + EnergyPart.WATER), HEAT(BARS), DEVICES(BARS), POWER(setOf(EnergyPart.POWER, EnergyPart.NAMES));

        val meter: EnergyMeter? get() = when (this) { SOLAR -> EnergyMeter.SOLAR; GAS -> EnergyMeter.GAS; WATER -> EnergyMeter.WATER; HEAT -> EnergyMeter.HEAT; else -> null }

        companion object {
            /**
             * The chart of the resource [config] names, for a card whose own is [own]: none for `energy-resource-graph`. Before
             * 2027.1 HA doesn't read `resource`.
             */
            fun metered(config: CardConfig, haConfig: JSONObject, own: Kind?): Kind =
                METERED[config.raw.opt("resource") as? String].takeIf { own == null || HaRelease.has(HaChange.ENERGY_RESOURCES, haConfig) } ?: own ?: GAS
        }
    }

    private val column = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    override val noticeSpot get() = column
    // Gecko fits whole app units into each pixel. At 213 dpi a 350 CSS px chart
    // takes 467 device px. Use that scale for the canvas, its labels and gestures.
    private val chartDp = 60f / GeckoSnap.perPx(ctx.dp)
    private val host = ZoomableChart(ctx, chartDp = chartDp)
    private val chart = host.chart
    private var pointed = 0L
    private val legend = ChartLegendView(ctx)
    private val chips = Chips(ctx)
    private var header: ExactHeight? = null
    private var fixedHeight = false
    override val exactHeightPx: Float
        get() = if (fixedHeight || column.childCount > if (header != null) 2 else 1) Float.NaN
            else paddingTop + paddingBottom + (header?.exactHeightPx ?: 0f) + (if (header == null) 32f else 16f) * ctx.dp + chart.heightCss * chartDp + legend.exactHeightPx
    override val exactAtPx: Int get() = if (fixedHeight || column.childCount > if (header != null) 2 else 1) -1 else measuredHeight
    private fun legendOrigin(): Float =
        ExactOrigin.ofY(this) + (header?.exactHeightPx ?: 0f) + (if (header == null) 16f * ctx.dp else 0f) + chart.heightCss * chartDp - ((header as? View)?.measuredHeight ?: ctx.px(16f)) - host.measuredHeight
    private val words = energyMessage(ctx, "")

    /** The words in the middle of the card: a block as wide as its room once they wrap, read from its start. */
    private val message = NoData(ctx, words)
    private val messageSpill = CardSpill(message)
    private val choices = if (kind == Kind.DEVICES) EnergyChoices(ctx, resource) else null

    /** The series hidden by the legend, by HA's ids. */
    private var hidden: Set<String> = emptySet()
    private var data: EnergyData? = null
    private var graph: EnergyGraph? = null

    /** The sensors whose power the legend shows, while the card follows its collection (read on any thread). */
    @Volatile private var live: Set<String> = emptySet()

    init {
        val title = config.raw.truthyText("title")
        if (title != null) header = (energyChartHeader(ctx, title, chips) as ExactHeight).also { column.addView(it as View, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        val content = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.px(16f), if (title == null) ctx.px(16f) else 0, ctx.px(16f), ctx.px(16f))
            addView(host, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(legend, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        column.addView(content, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(column, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(message, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        legend.origin = ::legendOrigin
        legend.expanded = truthy(config.raw.opt("expand_legend"))
        legend.onToggle = ::toggle
        ctx.onColors(chart) { refreshPalette() }
        if (kind == Kind.DEVICES) legend.onLabel = { ctx.openMoreInfo(EnergyDeviceGraphs.statistic(it)) }
        if (kind == Kind.POWER) observeAny(concerns = { it in live }) { showLegend() }
        say(ctx.now())
    }

    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) {
        coverPadding(message)
        refreshPalette()
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        fixedHeight = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        // `_getDefaultHeight`: half its width, 200 px at least and `--chart-max-height` (350) at most.
        val width = ((ExactOrigin.exactWidthOf(this, MeasureSpec.getSize(widthMeasureSpec)) ?: MeasureSpec.getSize(widthMeasureSpec).toFloat()) - paddingLeft - paddingRight) / chartDp - 32f
        host.sizeInCard(this, (width / 2).coerceIn(200f, 350f))
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
        if (message.visibility == View.VISIBLE && words.measuredHeight > message.measuredHeight) messageSpill.spill() else messageSpill.unspill()
    }

    override fun stop() {
        super.stop()
        ChartTips.close(chart)
        EnergyTip.closeFrom(chips)
        live = emptySet()
        asked++
        sums.last++
        lines.last++
    }

    /** The last question for the sun's forecasts, and what it was answered with. */
    private var asked = 0
    private var forecasts: Map<String, Map<String, Double>>? = null

    override fun show(d: EnergyData) {
        val before = data
        if (kind != Kind.SOLAR || d.prefs.sources.none { it.type == "solar" && (it.raw.optJSONArray("config_entry_solar_forecast")?.length() ?: 0) > 0 }) {
            // A previous meter's forecast can still arrive after this one has drawn.
            asked++
            forecasts = null
            return draw(d)
        }
        // The same statistics said again: the same forecasts.
        if (before != null && before.stats === d.stats) return draw(d)
        val question = ++asked
        ctx.callWs(JSONObject().put("type", "energy/solar_forecast")) { ok, result, _ ->
            ctx.main.post {
                if (question != asked) return@post
                guarded("energy") {
                    forecasts = (result as? JSONObject)?.takeIf { ok }?.let(EnergyMeterGraph::forecasts)
                    draw(d)
                }
            }
        }
    }

    private fun word(key: String, args: Map<String, Any?> = emptyMap()) = HaText.ui(PREFIX + key, args)

    private fun draw(d: EnergyData) {
        data = d
        val zones = collection?.calendar()?.first ?: return
        val now = ctx.now()
        val input = EnergyGraphInput(d, zones.local, now, EnergyPeriod.endOfDay(now, zones.browser), ::word, EnergyStatNames(ctx, d), combined())
        val meter = kind.meter
        val today = zones.calc.local(d.start).toLocalDate().let {
            it == zones.calc.local(now).toLocalDate() && it == zones.calc.local(d.end ?: EnergyPeriod.endOfDay(now, zones.calc)).toLocalDate()
        }
        // Nothing here touches a view, for the power chart's sake: it's made on the graph thread ([aside]).
        fun make(): EnergyGraph = when {
            meter != null -> EnergyMeterGraph.of(meter, input, forecasts, HaRelease.has(HaChange.SOLAR_FORECAST_TIMES, ctx.haConfig()))
            kind == Kind.USAGE -> EnergyUsageGraph.of(input, ctx.haConfig().optString("location_name"))
            // HA compares each zero-based rank to the limit. The summary instead truncates it with splice.
            kind == Kind.DEVICES -> EnergyDeviceGraphs(input, resource).detail(
                config.raw.optDouble("max_devices").takeIf { it.isFinite() && it > 0 }?.let { ceil(it).toInt() }, { EnergySums.used(it, d.unitOf(resource), HaLocale.current) }, { ':' !in it && ctx.store[it] != null },
            )
            else -> EnergyPowerGraph.of(input, today, ::watts)
        }
        aside(sums, ::make) { made(it, d, input) }
    }

    /** What [make] gives is drawn at once, or for the power chart when the graph thread has it. */
    private fun made(g: EnergyGraph, d: EnergyData, input: EnergyGraphInput) {
        graph = g
        choices?.let { c -> hidden = g.legend.filter { EnergyDeviceGraphs.statistic(it.id) in c.hiddenByHour }.flatMapTo(HashSet()) { listOf(it.id) + it.secondary } }
        val axis = input.axis(fine = kind == Kind.POWER)
        tips = EnergyChartWords(kind, input, g.unit, hostPalette, if (kind == Kind.POWER) null else { v -> said(v, g.unit, meterOptions(d, g.unit)) })
        redraw = { EnergyChart(g.series, axis, g.unit, hidden) }
        if (kind == Kind.POWER) live = d.prefs.sources.mapNotNull { it.stat("stat_rate")?.ifEmpty { null } }.toSet().also { it.forEach(ctx::watchEntity) }
        showChips(g, d)
        showChart()
        sayNoData(g, d)
    }

    /** The power chart's first lines aren't here yet: the card stays as it was, or its legend would stand under an empty chart. */
    private val awaited: Boolean get() = kind == Kind.POWER && onChart == null

    /** The "no data" words, while there is none. */
    private fun sayNoData(g: EnergyGraph, d: EnergyData) {
        if (awaited) return
        val empty = when (kind) {
            Kind.DEVICES -> false
            Kind.USAGE, Kind.POWER -> g.series.all { it.points.isEmpty() }
            else -> g.series.isEmpty()
        }
        message.visibility = if (empty) View.VISIBLE else View.GONE
        say(d.start)
    }

    private var redraw: (() -> EnergyChart)? = null
    private var laidOut: EnergyChart.Layout? = null

    /** The last question of a kind for the graph thread: an answer to an earlier one comes too late. */
    private class Turn { var last = 0 }

    /** Each on its own: a tap on the legend draws the old data anew, and doesn't stop the new. */
    private val sums = Turn()
    private val lines = Turn()

    /**
     * Gives [then] what [make] makes. A week of power is some 14,000 points, which stopped the main thread of an S1 for 0.2
     * to 0.3 s as it opened (#3601), so that chart is made on [GraphWork]'s thread; the others have few enough. What was
     * drawn stays until then.
     */
    private fun <T> aside(turn: Turn, make: () -> T, then: (T) -> Unit) {
        if (kind != Kind.POWER) return then(make())
        val mine = ++turn.last
        GraphWork.run(ctx.main, { runCatching(make) }) { made -> if (mine == turn.last) guarded("energy") { then(made.getOrThrow()) } }
    }

    private fun showChart() {
        val make = redraw ?: return
        ChartTips.close(chart)
        showLegend()
        aside(lines, make) { drawn ->
            // Text is measured on the main thread only, which is quick; the lines are made aside again.
            val layout = host.sceneSize()?.takeIf { kind == Kind.POWER }?.let { (w, h) -> drawn.at(host.zoom).Layout(w, h, chartDp) } ?: return@aside place(drawn)
            val ink = currentInk(drawn.series)
            aside(lines, { layout.scene(ink) }) {
                last = Drawn(drawn, layout, ink, it)
                place(drawn)
            }
        }
    }

    /** [drawn] is on the chart from now on, with the zoom the chart has. */
    private fun place(drawn: EnergyChart) {
        val listens = onChart != null
        val waited = awaited
        onChart = drawn
        if (waited) {
            showLegend()
            graph?.let { g -> data?.let { sayNoData(g, it) } }
        }
        host.bars = kind != Kind.POWER
        host.draw(chart.heightCss, aside(drawn).takeIf { kind == Kind.POWER }) { z, w, h, pan ->
            if (kind == Kind.POWER && pan == null) scene(drawn, z, w, h) else moved(drawn, z, w, h, pan)
        }
        // Once: a finger may be on it as it's drawn again.
        if (listens) return
        chart.setOnClickListener { guardedCallback("energy") { box(Float.NaN, Float.NaN, dragged = false) } }
        VitroAccess.role(chart, A11yRole.IMAGE)
        host.listen(ChartDrag.on(ctx, chart) { x, y -> guardedCallback("energy") { box(x, y, dragged = true) } }) { x, y -> guardedCallback("energy") { box(x, y, dragged = false) } }
    }

    private var onChart: EnergyChart? = null

    /** The power chart as the graph thread last drew it. */
    private class Drawn(val of: EnergyChart, val layout: EnergyChart.Layout, val ink: EnergyInk, val scene: ChartScene)

    private var last: Drawn? = null
    private var drawing = false

    /**
     * What shows of [drawn]. Each step of a zoom wants another one. The power chart's lines come from the graph thread, one
     * at a time: until they're here what was drawn stays, and a step that's passed by then is left out. A card that has its
     * data before its place draws the first one at once, or it would open empty.
     */
    private fun scene(drawn: EnergyChart, zoom: ChartZoom, w: Float, h: Float): ChartScene {
        val ink = currentInk(drawn.series)
        val had = last ?: drawn.at(zoom).Layout(w, h, chartDp).let { Drawn(drawn, it, ink, it.scene(ink)) }.also { last = it }
        if (had.of === drawn && had.layout.chart.zoom == zoom && had.layout.widthCss == w && had.layout.heightCss == h &&
            had.ink.primary == ink.primary && had.ink.divider == ink.divider && had.ink.palette == ink.palette) {
            paletteTracker.drawnChart = ink.palette
            laidOut = had.layout
            return had.scene
        }
        if (!drawing) {
            drawing = true
            val turn = lines.last
            val layout = drawn.at(zoom).Layout(w, h, chartDp)
            GraphWork.run(ctx.main, { runCatching { layout.scene(ink) } }) { made ->
                drawing = false
                guarded("energy") {
                    // Another period or legend may be on the chart since, with this step still on its way.
                    if (turn == lines.last && onChart === drawn) {
                        last = Drawn(drawn, layout, ink, made.getOrThrow())
                        paletteTracker.drawnChart = ink.palette
                    }
                    if (isAttachedToWindow) host.again()
                }
            }
        }
        // What shows, for the box too.
        laidOut = had.layout
        return had.scene
    }

    /** What fingers want of the power chart: its lines for a window from the graph thread, and all of it once they're gone. */
    private fun aside(drawn: EnergyChart) = ChartAside({ z, w, h, pan ->
        val now = drawn.at(z)
        pan.axis = now.values
        val ink = currentInk(drawn.series)
        now.Layout(w, h, chartDp).let { { it.scene(ink, pan) } }
    }) { z, w, h, done ->
        val turn = lines.last
        val layout = drawn.at(z).Layout(w, h, chartDp)
        val ink = currentInk(drawn.series)
        GraphWork.run(ctx.main, { runCatching { layout.scene(ink) } }) { made ->
            guarded("energy") {
                if (turn == lines.last && onChart === drawn) {
                    last = Drawn(drawn, layout, ink, made.getOrThrow())
                    paletteTracker.drawnChart = ink.palette
                }
                done()
            }
        }
    }

    /** [drawn] at [zoom], also while fingers move it ([ChartPan]). */
    private fun moved(drawn: EnergyChart, zoom: ChartZoom, w: Float, h: Float, pan: ChartPan?): ChartScene {
        val now = drawn.at(zoom, pan?.axis)
        if (pan != null && pan.axis == null) pan.axis = now.values
        val ink = currentInk(drawn.series)
        paletteTracker.drawnChart = ink.palette
        return now.Layout(w, h, chartDp).also { laidOut = it }.scene(ink, pan)
    }

    /** The box for a tap at [x] and [y], or for a finger that takes it along. */
    private fun box(x: Float, y: Float, dragged: Boolean) {
        val layout = laidOut ?: return
        val said = tips
        // A tap that's nowhere asks for the last period there's something to say of.
        // Taps, drags and the floating box use page coordinates. Only the plot uses chartDp.
        val toPage = chartDp / ctx.dp
        val time = if (x.isNaN()) layout.times.lastOrNull { layout.shows(it) && said?.tip(layout.chart, it) != null }
        else layout.timeAt(x / toPage, y / toPage)
        val tip = time?.let { said?.tip(layout.chart, it) }
        if (tip == null) return ChartTips.close()
        pointed = time
        val snap = hostPalette.snapshot(layout.chart.series)
        paletteTracker.drawnPointer = snap
        val pointer = layout.pointer(time, ctx, snap)
        if (x.isNaN()) ChartTips.show(ctx, chart, tip, layout.x(time) * toPage, layout.grid.centerY() * toPage, pointer)
        else ChartTips.show(ctx, chart, tip, x, y, pointer, again = dragged)
    }

    private var tips: EnergyChartWords? = null

    /** `energy.no_data`, or for a day that isn't today `no_data_period`. */
    private fun say(start: Long) {
        val today = HaFormat.formatDate(start) == HaFormat.formatDate(ctx.now())
        words.text = word(if (today) "no_data" else "no_data_period")
        lineBox(ctx, words, ctx.pageSize(PageSize.M), 1.6f, gecko = true)
        if (kind == Kind.DEVICES) message.visibility = View.GONE
    }

    private val january = HaRelease.has(HaChange.ENERGY_RESOURCES, ctx.haConfig())
    private fun watts(id: String): Double? = ctx.store[id]?.let {
        EnergyPowerGraph.watts(it.state, it.attributes["unit_of_measurement"] as? String, january)
    }

    private fun showLegend() {
        val g = graph ?: return
        if (awaited) return
        if (kind.meter != null || kind != Kind.DEVICES && config.raw.opt("show_legend") == false) return
        val now = if (kind == Kind.POWER) EnergyPowerGraph.now(data?.prefs ?: return, combined(), ::watts).mapValues { EnergyPowerGraph.short(it.value, HaLocale.current) } else emptyMap()
        val colors = g.series.associate { s ->
            s.id to (s.color?.let(hostPalette::colorOf) ?: hostPalette.primaryText()).let { c ->
                if (kind != Kind.POWER) EnergyChart.see(c, 0x7F) else if (s.id == EnergyPowerGraph.USAGE) c else EnergyChart.see(c, 0xBF)
            }
        }
        // HA's legend is there with nothing in it too.
        legend.padWhenEmpty = true
        legend.hidden = hidden
        paletteTracker.drawnLegend = hostPalette.snapshot(g.series)
        val items = g.legend.map { LegendItem(it.id, it.name, colors[it.id] ?: hostPalette.primaryText(), now[it.id] ?: it.value, it.opens) }
        if (!legend.update(items)) legend.setItems(items)
    }

    /** `combine_sources`, else the collection's choice, else what only the power chart starts from. */
    private fun combined() = config.raw.opt("combine_sources").let { if (it == null || it == JSONObject.NULL) data?.combineSources ?: (kind == Kind.POWER) else truthy(it) }

    /** `_handleDatasetToggle` and `_soloLegend`: an entry's series and the ones hidden with it. */
    private fun toggle(id: String, solo: Boolean) {
        val g = graph ?: return
        fun all(e: EnergyGraph.Entry) = listOf(e.id) + e.secondary
        val own = g.legend.firstOrNull { it.id == id }?.let(::all) ?: return
        val others = g.legend.flatMap(::all) - own.toSet()
        hidden = when {
            !solo -> if (id in hidden) hidden - own.toSet() else hidden + own
            own.none { it in hidden } && others.all { it in hidden } -> emptySet()
            else -> others.toSet()
        }
        // The devices another card has hidden and this one doesn't list stay hidden.
        choices?.let { c -> c.hiddenByHour = c.hiddenByHour - g.legend.map { EnergyDeviceGraphs.statistic(it.id) }.toSet() + g.legend.filter { it.id in hidden }.map { EnergyDeviceGraphs.statistic(it.id) } }
        showChart()
    }

    private fun showChips(g: EnergyGraph, d: EnergyData) {
        EnergyTip.closeFrom(chips)
        chips.removeAllViews()
        val total = g.total?.takeIf { it != 0.0 }
        val locale = HaLocale.current
        val whole = total?.let { said(it, g.unit, meterOptions(d, g.unit)) }.orEmpty()
        fun chip(text: String, tip: String = whole) {
            chips.addView(energyChip(ctx, text, tip))
        }
        fun cost(key: String) {
            val currency = ctx.haConfig().optString("currency").ifEmpty { null } ?: return
            g.cost?.let { HaFormat.formatCurrency(it, currency, locale) }?.let { chip(it, word(key, mapOf("cost" to it))) }
        }
        when (kind) {
            Kind.USAGE -> {
                total?.let { HaFormat.formatNumber(it, locale) }?.let { chip(word("energy_usage_graph.total_usage", mapOf("num" to it))) }
                cost("energy_usage_graph.total_cost")
            }
            Kind.SOLAR, Kind.GAS, Kind.WATER, Kind.HEAT -> {
                total?.let { chip(HaFormat.formatNumberWithUnit(it, g.unit.orEmpty(), locale, meterOptions(d, g.unit))) }
                cost("energy_resource_graph.total_cost")
            }
            else -> Unit
        }
    }

    /** The decimals of a chart's totals, as its meters are displayed: gas alone before 2027.1, then every metered resource. */
    private fun meterOptions(d: EnergyData, unit: String?): HaFormat.NumberOptions? {
        val type = kind.meter?.type ?: return null
        if (kind == Kind.SOLAR || kind != Kind.GAS && !d.prefs.byResource) return null
        return meterPrecision(ctx, d, type, unit)?.let { HaFormat.NumberOptions(it, it) }
    }

    /** `_formatTotal`: "Total consumed 4.3 m³". */
    private fun said(total: Double, unit: String?, options: HaFormat.NumberOptions?): String {
        // 2027.1 has one text for every metered resource, and no longer sends the gas and water charts' own.
        val shared = data?.prefs?.byResource == true
        val key = when (kind) {
            Kind.SOLAR -> "energy_solar_graph.total_produced"
            Kind.GAS -> if (shared) RESOURCE_TOTAL else "energy_gas_graph.total_consumed"
            Kind.WATER -> if (shared) RESOURCE_TOTAL else "energy_water_graph.total_consumed"
            Kind.HEAT -> RESOURCE_TOTAL
            Kind.DEVICES -> if (shared) "energy_devices_detail_graph.total_consumed" else "energy_usage_graph.total_consumed"
            else -> "energy_usage_graph.total_consumed"
        }
        return word(key, mapOf("num" to HaFormat.formatNumber(total, HaLocale.current, options), "unit" to unit))
    }

    private companion object {
        const val PREFIX = "ui.panel.lovelace.cards.energy."
        const val RESOURCE_TOTAL = "energy_resource_graph.total_consumed"
        val METERED = mapOf("gas" to Kind.GAS, "water" to Kind.WATER, "heat" to Kind.HEAT)
    }
}

/**
 * Runs [onTap] with where in the chart (CSS px) a tap was, while [card] is fine: NaN for TalkBack's, which is nowhere.
 * TalkBack reads what the chart says.
 */
@SuppressLint("ClickableViewAccessibility")
internal fun ChartView.onTapAt(card: CardSurface, onTap: (Float, Float) -> Unit) {
    onTapAt { x, y -> card.guardedCallback("energy") { onTap(x, y) } }
}

/** [ChartView.sizeInMeasure] from [card]'s measure pass, with the views between them measured again when it's another height. */
internal fun ChartView.sizeInCard(card: View, heightCss: Float) {
    if (this.heightCss == heightCss) return
    sizeInMeasure(heightCss)
    generateSequence<View>(this) { it.parent as? View }.takeWhile { it !== card }.forEach { it.forceLayout() }
}

/**
 * `.no-data`: [words] over the middle of the whole card, 32 px in from its start and a fifth of its width from each side. They
 * take their longest word's width where that leaves less, and never make the card taller (`position: absolute`).
 */
@SuppressLint("ViewConstructor")
private class NoData(private val ctx: VitroCardContext, private val words: TextView) : ViewGroup(ctx.context) {
    init {
        clipChildren = false
        addView(words)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val said = words.contentDescription?.toString() ?: words.text.toString()
        val least = said.split(' ').maxOf { CssFlex.width(words, it) }
        val width = min(CssFlex.width(words, said), max(room(w), least))
        words.measure(MeasureSpec.makeMeasureSpec(ceil(width).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        setMeasuredDimension(w, if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else 0)
    }

    private fun room(w: Int) = max(0f, w * 0.6f - 32f * ctx.dp)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val start = 32f * ctx.dp + w * 0.2f + (room(w) - words.measuredWidth) / 2f
        val x = (if (pageRtl(this)) w - start - words.measuredWidth else start).roundToInt()
        val y = (b - t - words.measuredHeight) / 2
        words.layout(x, y, x + words.measuredWidth, y + words.measuredHeight)
    }
}

/** `.card-header`: the title and, at the row's end, the [chips]. */
internal fun energyChartHeader(ctx: VitroCardContext, title: String, chips: Chips): View = ChartHeader(ctx, cssBlockText(ctx.headerText(), ctx.titleSize(), ctx.titleColor()).apply {
    tag = CARD_TITLE
    text = title
    setCssLetterSpacing(HEADER_SPACING)
    lineBox(ctx, this, ctx.titleSize(), 1.2f, gecko = true)
}, title, chips)

/** `.card-header { letter-spacing: -0.012em }`, which the chips inherit as the length it is at 24 px. */
internal const val HEADER_SPACING = -0.012f

/**
 * The flex row of a chart's header: where the [title] and the [chips] don't both fit, each gives way by its share of the
 * width, the title to its longest word and the chips to theirs, and they wrap. What still doesn't fit runs out at the
 * row's end, past the card too, as nothing in HA's page cuts it.
 */
@SuppressLint("ViewConstructor")
private class ChartHeader(private val ctx: VitroCardContext, private val title: TextView, private val words: String, private val chips: Chips) : ViewGroup(ctx.context), ExactHeight {
    private val top = GeckoSnap.snap(20 * 60, ctx.dp)
    private val spill = CardSpill(this)
    override var exactHeightPx = 0f

    /** Where the chips start, device px from the row's start edge. */
    private var chipsAt = 0

    init {
        setPadding(ctx.px(16f), top, ctx.px(16f), 0)
        // Each total rounds up separately. Its outline can start just outside the end-aligned row.
        clipChildren = false
        clipToPadding = false
        addView(title)
        addView(chips)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val room = (width - paddingLeft - paddingRight).toFloat()
        val base = floatArrayOf(CssFlex.width(title, words), chips.natural())
        val least = floatArrayOf(words.split(' ').maxOf { CssFlex.width(title, it) }, chips.least())
        val fit = CssFlex.shrink(base, floatArrayOf(1f, 1f), least, room)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        fun exact(px: Float) = MeasureSpec.makeMeasureSpec(ceil(px).toInt(), MeasureSpec.EXACTLY)
        // `justify-content: space-between`: the chips at the end, or right after a title that leaves them too little.
        title.measure(exact(max(fit[0], room - fit[1])), free)
        chips.measure(exact(fit[1]), free)
        chipsAt = paddingStart + max(room - chips.measuredWidth, fit[0]).roundToInt()
        exactHeightPx = 20f * ctx.dp + max(if (title.hasNoLine) 0f else title.lineCount * 1.2f * ctx.titleSize() * ctx.theme.fontScale * ctx.dp, chips.exactHeightPx)
        setMeasuredDimension(width, top + max(title.measuredHeight, chips.measuredHeight))
        if (chipsAt + chips.measuredWidth > width) spill.spill() else spill.unspill()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = pageRtl(this)
        fun put(v: View, start: Int) {
            val x = if (rtl) r - l - start - v.measuredWidth else start
            val y = top + (b - t - top - v.measuredHeight) / 2
            v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        }
        put(title, paddingStart)
        put(chips, chipsAt)
    }
}

/** `.chips`: 8 px apart in rows that end at the header's end. */
@SuppressLint("ViewConstructor")
internal class Chips(private val ctx: VitroCardContext) : ViewGroup(ctx.context) {
    private val gap = ctx.px(8f)
    var exactHeightPx = 0f
    private val all get() = (0 until childCount).map { getChildAt(it) as TextView }

    private fun around(v: TextView) = (v.paddingLeft + v.paddingRight).toFloat()

    /** A chip's own words: a wrapped one's text is its lines. */
    private fun words(v: TextView) = v.tag as String
    private fun whole(v: TextView) = CssFlex.width(v, words(v)) + around(v)
    private fun least(v: TextView) = words(v).split(' ').maxOf { CssFlex.width(v, it) } + around(v)

    /** All of them in one row, device px. */
    fun natural(): Float = all.sumOf { whole(it).toDouble() }.toFloat() + gap * max(0, childCount - 1)

    /** The widest longest word. */
    fun least(): Float = all.maxOfOrNull { least(it) } ?: 0f

    private fun rows(width: Int): List<List<TextView>> {
        val rows = ArrayList<ArrayList<TextView>>()
        var x = 0f
        for (v in all) {
            if (rows.isEmpty() || x + gap + whole(v) > width + 0.5f) { rows += arrayListOf(v); x = whole(v) }
            else { rows.last() += v; x += gap + whole(v) }
        }
        return rows
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        // One wider than the row gives way to it, down to its longest word.
        for (v in all) v.measure(MeasureSpec.makeMeasureSpec(ceil(min(whole(v), max(w.toFloat(), least(v)))).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        setMeasuredDimension(w, tops(rows(w)).last().also { exactHeightPx = it }.roundToInt())
    }

    /** A chip's height as a page has it, unrounded: its lines, 4 px over and under them, and its border. */
    private fun tall(v: TextView) = v.lineCount * 1.2f * ctx.pageSize(PageSize.M) * ctx.theme.fontScale * ctx.dp + 8f * ctx.dp + 2 * dev.glassworks.engine.vitro.ui.CardSurface.borderPx(1f, ctx.dp)

    /** Where each of [rows] starts, and at the end where the last one ends: only the sums are rounded, as on a page. */
    private fun tops(rows: List<List<TextView>>): List<Float> {
        val out = arrayListOf(0f)
        for ((i, r) in rows.withIndex()) out += out.last() + r.maxOf(::tall) + if (i < rows.size - 1) 8f * ctx.dp else 0f
        return out
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = pageRtl(this)
        val rows = rows(r - l)
        val tops = tops(rows)
        for ((i, row) in rows.withIndex()) {
            val y = tops[i].roundToInt()
            // From the page's end back.
            var x = 0
            for (v in row.asReversed()) {
                val left = if (rtl) x else r - l - x - v.measuredWidth
                v.layout(left, y, left + v.measuredWidth, (tops[i] + tall(v)).roundToInt())
                x += v.measuredWidth + gap
            }
        }
    }
}

/** `hui-energy-graph-chip`: a total in a rounded border, said in full on a tap. It wraps between words where it has to. */
internal fun energyChip(ctx: VitroCardContext, words: String, said: String): TextView = cssBlockText(ctx, ctx.pageSize(PageSize.M), ctx.primaryInk, Inter.MEDIUM).apply {
    text = words
    tag = words
    // The header's, in px.
    setCssLetterSpacing(ctx.spacingEm(HEADER_SPACING * ctx.titleSize() * ctx.theme.fontScale, ctx.pageSize(PageSize.M)))
    // The header's line height.
    lineBox(ctx, this, ctx.pageSize(PageSize.M), 1.2f, cumulative = true, gecko = true)
    val line = dev.glassworks.engine.vitro.ui.CardSurface.borderPx(1f, ctx.dp)
    setPadding(ctx.px(8f) + line, ctx.px(4f) + line + paddingTop, ctx.px(8f) + line, ctx.px(4f) + line + paddingBottom)
    val edge = GradientDrawable().apply { cornerRadius = 8f * ctx.dp; setStroke(line, ctx.shortBorderColor("divider-color")) }
    background = edge
    ctx.onColors(this) {
        setTextColor(ctx.primaryInk)
        edge.setStroke(line, ctx.shortBorderColor("divider-color"))
    }
    VitroAccess.role(this, A11yRole.BUTTON, said)
    setGuardedClickListener { EnergyTip.toggle(ctx, this, said, above = true) }
}

internal object EnergyUsageGraphCardSpec : CardSpec(
    type = "energy-usage-graph",
    build = { EnergyGraphCardView(ctx, card, EnergyGraphCardView.Kind.USAGE, hostContext) },
    masonry = MasonrySize.Static { 3 },
    fullHeight = true,
)

internal object EnergySolarGraphCardSpec : CardSpec(
    type = "energy-solar-graph",
    build = { EnergyGraphCardView(ctx, card, EnergyGraphCardView.Kind.SOLAR, hostContext) },
    masonry = MasonrySize.Static { 3 },
    fullHeight = true,
)

internal object EnergyGasGraphCardSpec : CardSpec(
    type = "energy-gas-graph",
    build = { EnergyGraphCardView(ctx, card, EnergyGraphCardView.Kind.metered(card, ctx.haConfig(), EnergyGraphCardView.Kind.GAS), hostContext) },
    masonry = MasonrySize.Static { 3 },
    fullHeight = true,
)

internal object EnergyWaterGraphCardSpec : CardSpec(
    type = "energy-water-graph",
    build = { EnergyGraphCardView(ctx, card, EnergyGraphCardView.Kind.metered(card, ctx.haConfig(), EnergyGraphCardView.Kind.WATER), hostContext) },
    masonry = MasonrySize.Static { 3 },
    fullHeight = true,
)

/** 2027.1's. An earlier Home Assistant has neither this card nor the next, and its page says so ([dev.glassworks.engine.vitro.compat.NewerCards]). */
internal object EnergyHeatGraphCardSpec : CardSpec(
    type = "energy-heat-graph",
    build = { EnergyGraphCardView(ctx, card, EnergyGraphCardView.Kind.metered(card, ctx.haConfig(), EnergyGraphCardView.Kind.HEAT), hostContext) },
    masonry = MasonrySize.Static { 3 },
    fullHeight = true,
)

internal object EnergyResourceGraphCardSpec : CardSpec(
    type = "energy-resource-graph",
    build = { EnergyGraphCardView(ctx, card, EnergyGraphCardView.Kind.metered(card, ctx.haConfig(), null), hostContext) },
    masonry = MasonrySize.Static { 3 },
    fullHeight = true,
)

internal object EnergyDevicesDetailGraphCardSpec : CardSpec(
    type = "energy-devices-detail-graph",
    build = { EnergyGraphCardView(ctx, card, EnergyGraphCardView.Kind.DEVICES, hostContext, deviceResource(card, ctx.haConfig(), EnergyPrefs.ELECTRICITY)) },
    masonry = MasonrySize.Static { 3 },
)

internal object PowerSourcesGraphCardSpec : CardSpec(
    type = "power-sources-graph",
    build = { EnergyGraphCardView(ctx, card, EnergyGraphCardView.Kind.POWER, hostContext) },
    masonry = MasonrySize.Static { 3 },
    fullHeight = true,
)

/** 2027.1's, like the next two and the totals of the same devices ([dev.glassworks.engine.vitro.compat.NewerCards]). */
internal object GasDevicesDetailGraphCardSpec : CardSpec(
    type = "gas-devices-detail-graph",
    build = { EnergyGraphCardView(ctx, card, EnergyGraphCardView.Kind.DEVICES, hostContext, deviceResource(card, ctx.haConfig(), "gas")) },
    masonry = MasonrySize.Static { 3 },
)

internal object WaterDevicesDetailGraphCardSpec : CardSpec(
    type = "water-devices-detail-graph",
    build = { EnergyGraphCardView(ctx, card, EnergyGraphCardView.Kind.DEVICES, hostContext, deviceResource(card, ctx.haConfig(), "water")) },
    masonry = MasonrySize.Static { 3 },
)

internal object HeatDevicesDetailGraphCardSpec : CardSpec(
    type = "heat-devices-detail-graph",
    build = { EnergyGraphCardView(ctx, card, EnergyGraphCardView.Kind.DEVICES, hostContext, deviceResource(card, ctx.haConfig(), "heat")) },
    masonry = MasonrySize.Static { 3 },
)
