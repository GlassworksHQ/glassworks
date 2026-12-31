/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyPart
import dev.glassworks.engine.vitro.energy.EnergyPowerGraph
import dev.glassworks.engine.vitro.energy.EnergySankey
import dev.glassworks.engine.vitro.energy.EnergyStatIds
import dev.glassworks.engine.vitro.energy.FlowRates
import dev.glassworks.engine.vitro.energy.SankeyInput
import dev.glassworks.engine.vitro.energy.SankeyPlace
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthy
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.DragControl
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.plainCardColor
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject

/**
 * HA's energy, power, water and gas flows (hui-energy-sankey-card.ts, hui-power-sankey-card.ts, hui-water-gas-sankey-card.ts,
 * hui-water-gas-flow-sankey-card.ts, frontend 20261125.5): [EnergySankey]'s nodes and links over the collection's period, or
 * what the sensors read now, in a [SankeyChart]. A tap opens a node's entity, or says what a node or link carries.
 */
class EnergySankeyCardView internal constructor(
    ctx: VitroCardContext,
    private val config: CardConfig,
    private val kind: Kind,
    private val hostContext: VitroCardContext = ctx,
) : EnergyCardView(ctx, config, kind.parts) {
    internal val hostPalette = EnergyHostPalette(this, hostContext, ctx)
    private var seenPaletteVersion = -1L
    private var drawnNodeColors: List<Int> = emptyList()
    private var drawnAxisInk = 0
    /** What flows: [now], what the sensors read, else over a period; [meter], a source's type, for water, gas and heat. */
    internal enum class Kind(val now: Boolean, val meter: String?, statistics: EnergyPart? = null) {
        ENERGY(false, null), POWER(true, null), WATER(false, "water", EnergyPart.WATER), GAS(false, "gas", EnergyPart.GAS),
        HEAT(false, "heat"), WATER_FLOW(true, "water"), GAS_FLOW(true, "gas"), HEAT_FLOW(true, "heat");

        val parts: Set<EnergyPart> = setOfNotNull(EnergyPart.NAMES, statistics)

        /** What the sensors say is power, not how fast something flows. */
        val power: Boolean get() = meter == null || meter == "heat"

        companion object {
            /** The flow of the resource [config] names, else of the card's [own]. Before 2027.1 HA doesn't read `resource`. */
            fun metered(config: CardConfig, haConfig: JSONObject, own: String?, now: Boolean): Kind {
                val named = (config.raw.opt("resource") as? String)?.takeIf { own == null || HaRelease.has(HaChange.ENERGY_RESOURCES, haConfig) }
                val kinds = values().filter { it.meter != null && it.now == now }
                return kinds.firstOrNull { it.meter == named } ?: kinds.first { it.meter == (own ?: "water") }
            }
        }
    }

    private val now = kind.now
    private val chart = ChartView(ctx.context, ctx.dp)
    private val words = energyMessage(ctx, HaText.ui(PREFIX + "loading"))
    private val pad = ctx.px(16f)
    private val column = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    private var data: EnergyData? = null
    private var drawn: SankeyChart? = null
    private val zoom = SankeyZoom()
    private val january = HaRelease.has(HaChange.ENERGY_RESOURCES, ctx.haConfig())
    private val modern get() = HaRelease.has(HaChange.SANKEY_ZOOM_LABELS, ctx.haConfig())
    private val touch = SankeyTouch(chart, ctx.dp, zoom, { modern }, ::toggleZoom, ::moved) { x, y ->
        guarded("energy") { tapped(x, y) }
    }

    // Keep the ordinary ChartView (including its stretched text and accessibility) at 1x.
    // While zoomed, replay its shapes under the transform and draw the names at chart scale.
    // A node can open More Info. Over the screensaver leave the whole gesture to the panel to wake it.
    private val plot = object : FrameLayout(ctx.context), DragControl {
        override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
            val flow = drawn
            val scene = chart.builtScene
            if (child !== chart || !zoom.zoomed || flow == null || scene == null) return super.drawChild(canvas, child, drawingTime)
            canvas.save()
            canvas.clipRect(0, 0, chart.width, chart.height)
            canvas.scale(ctx.dp, ctx.dp)
            flow.drawZoomed(canvas, scene, zoom)
            canvas.restore()
            return false
        }
    }

    private val reset = FrameLayout(ctx.context).apply {
        val icon = ctx.px(24f)
        val glyph = MdiIconView(ctx.context)
        addView(glyph, LayoutParams(icon, icon, Gravity.CENTER))
        val surface = GradientDrawable().apply { cornerRadius = ctx.px(4f).toFloat() }
        background = surface
        fun paint() {
            glyph.setIcon("mdi:restart", ctx.liveColor("primary-color"))
            surface.setColor(ctx.localFill("card-background-color", ctx.theme.plainCardColor))
            surface.setStroke(ctx.px(1f).coerceAtLeast(1), ctx.shortBorderColor("divider-color"))
        }
        paint()
        ctx.onColors(this) { paint() }
        contentDescription = HaText.ui("ui.components.history_charts.zoom_reset")
        isFocusable = true
        visibility = View.INVISIBLE
        setGuardedClickListener { touch.cancel(); zoom.reset(); moved() }
    }

    private fun toggleZoom() {
        if (zoom.zoomed) zoom.reset() else drawn?.doubleTap(zoom)
        moved()
    }

    private fun moved() {
        ChartTips.close(chart)
        reset.visibility = if (zoom.zoomed) View.VISIBLE else View.INVISIBLE
        plot.invalidate()
    }

    /** The sensors a flow of now reads, while the card follows its collection (read on any thread). */
    @Volatile private var live: Set<String> = emptySet()

    private val title: TextView? = config.raw.truthyText("title")?.let { words ->
        cssBlockText(ctx.headerText(), ctx.titleSize(), ctx.titleColor()).apply {
            tag = CARD_TITLE
            text = words
            setCssLetterSpacing(HEADER_SPACING)
            lineBox(ctx, this, ctx.titleSize(), 1.2f, gecko = true)
            setPadding(pad, ctx.px(20f), pad, pad)
        }
    }

    /** From the top down in a window the size of a phone's, unless [config] says which way. */
    private val fixed: Boolean? = when (config.raw.opt("layout")) { "vertical" -> true; "horizontal" -> false; else -> null }
    private val vertical: Boolean get() = fixed ?: mobileSize

    override fun onMobileSize() {
        if (fixed != null) return
        ChartTips.close(chart)
        requestLayout()
        draw()
    }

    init {
        ctx.onColors(chart) { refreshPalette() }
        if (title != null) column.addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        column.addView(LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, if (title == null) pad else 0, pad, pad)
            addView(words, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            plot.addView(chart, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            val side = ctx.px(32f)
            val end = ctx.px(if (modern) 16f else 4f)
            plot.addView(reset, FrameLayout.LayoutParams(side, side, Gravity.TOP or if (pageRtl()) Gravity.LEFT else Gravity.RIGHT).apply {
                setMargins(end, ctx.px(16f), end, 0)
            })
            addView(plot, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(column, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        chart.visibility = View.GONE
        plot.visibility = View.GONE
        chart.setOnTouchListener(touch)
        chart.setOnGenericMotionListener(touch)
        chart.setGuardedClickListener { tapped(Float.NaN, Float.NaN) }
        VitroAccess.role(chart, A11yRole.IMAGE)
        if (now) observeAny(concerns = { it in live }) { follow() }
        // A room or floor renamed, or a device moved to another.
        observe(EntityStore.DISPLAY_KEY) { draw() }
    }

    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) = refreshPalette()

    private fun refreshPalette() {
        val v = hostPalette.sync()
        if (v == seenPaletteVersion) return
        seenPaletteVersion = v
        val flow = drawn
        if (flow != null) {
            val nextNodes = flow.nodeColors.map(hostPalette::colorOf)
            val nextInk = ctx.primaryInk
            if (nextNodes != drawnNodeColors || nextInk != drawnAxisInk) {
                drawnNodeColors = nextNodes
                drawnAxisInk = nextInk
                chart.redraw()
                if (zoom.zoomed) plot.invalidate()
            }
        }
        if (ChartTips.isOver(chart)) ChartTips.repaint(chart)
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // `height: 400px`, or 500 from the top down, and all of it only in a grid or a panel (`is-grid`, `is-panel`): a taller
        // card beside it in a stack leaves it as it is.
        val fills = ctx.cardLayout == "grid" || ctx.cardLayout == "panel"
        val own = MeasureSpec.makeMeasureSpec(ctx.px(if (vertical) 500f else 400f), MeasureSpec.EXACTLY)
        val height = if (fills && MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) heightMeasureSpec else own
        // The flow takes what the title leaves.
        val inside = MeasureSpec.getSize(widthMeasureSpec) - drawnBorderAcrossPx
        title?.measure(MeasureSpec.makeMeasureSpec(inside, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val room = MeasureSpec.getSize(height) - 2 * drawnBorderPx - (title?.measuredHeight ?: pad) - pad
        chart.sizeInCard(this, maxOf(0, room) / ctx.dp)
        super.measureCard(widthMeasureSpec, height)
    }

    override fun stop() {
        super.stop()
        touch.cancel()
        ChartTips.close(chart)
        live = emptySet()
        ctx.main.removeCallbacks(later)
        waiting = false
    }

    override fun show(d: EnergyData) {
        data = d
        if (now) live = sensors(d).also { it.forEach(ctx::watchEntity) }
        draw()
    }

    /** `_states`' entities: each source's and device's power, and the statistic a battery without a name is called by. */
    private fun sensors(d: EnergyData): Set<String> {
        val out = LinkedHashSet<String>()
        if (kind.meter != null) {
            d.prefs.sources.filter { it.type == kind.meter }.mapNotNullTo(out) { it.stat("stat_rate") }
            d.prefs.devicesOf(kind.meter).mapNotNullTo(out) { it.statRate }
            return out.filterTo(LinkedHashSet()) { it.isNotEmpty() }
        }
        for (s in d.prefs.sources) {
            if (s.type == "gas" || s.type == "water" || s.type == "heat") continue
            val by = if (s.type == "battery") EnergyStatIds.batteryFlowPowerIds(s) else null
            if (by == null) out += listOfNotNull(s.stat("stat_rate"))
            else {
                out += by.values
                if (s.stat("name").isNullOrEmpty()) out += EnergyStatIds.batteryEnergyStatIds(s).let { it.discharge + it.charge }.filterNotNull().take(1)
            }
        }
        d.prefs.deviceConsumption.mapNotNullTo(out) { it.statRate }
        return out.filterTo(LinkedHashSet()) { it.isNotEmpty() }
    }

    private fun place(id: String): SankeyPlace? {
        // The registry places a device without a state too since 2027.1.
        if (!january && ctx.store[id] == null) return null
        val area = HaDisplay.areaOf(id) ?: return null
        val a = HaDisplay.areas[area] ?: return null
        val floor = a.floorId?.let { f -> HaDisplay.floorEntries[f]?.let { f to it } }
        return SankeyPlace(area, a.name, floor?.first, floor?.second?.name, floor?.second?.level)
    }

    private fun unit(id: String) = ctx.store[id]?.attributes?.get("unit_of_measurement") as? String

    /** `getFlowRateUnit`: gas is written in its first sensor's unit; water always in liters or gallons a minute (null). */
    private var rateUnit: String? = null

    /** What the sensor [id] reads: watts, or how fast it flows in the card's unit. */
    private fun reading(id: String): Double? = ctx.store[id]?.let {
        if (kind.power) EnergyPowerGraph.watts(it.state, unit(id), january) else FlowRates.rate(it.state, unit(id), rateUnit)
    }

    /** What the sensors say now, each with its name and unit: what a flow of now is drawn from. */
    private fun readings(): Map<String, Triple<Double?, String?, String?>> = live.associateWith { Triple(reading(it), ctx.store[it]?.friendlyName, unit(it)) }
    private var drawnFrom: Map<String, Triple<Double?, String?, String?>>? = null

    private var drawnAt = 0L
    private var waiting = false
    private var missed = false
    private val later = Runnable {
        waiting = false
        guarded("power") { follow() }
    }

    /**
     * Draws a flow of now for what the sensors say, unless they say the same: at once after a quiet while, else
     * [EVERY_MS] after the last time, with all that changed since. Any sensor moves every node and link, and drawing them took
     * the S1 90 ms: five sensors a second cost it 15 points of the whole panel's CPU (2026-12-22).
     */
    private fun follow() {
        if (paused) {
            missed = true
            return
        }
        if (readings() == drawnFrom) return
        val wait = drawnAt + EVERY_MS - SystemClock.uptimeMillis()
        if (wait <= 0) return draw(live = true)
        if (!waiting) ctx.main.postDelayed(later, wait)
        waiting = true
    }

    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        if (!paused && missed) {
            missed = false
            follow()
        }
    }

    /** [live]: only a sensor changed, with the flow on screen. */
    private fun draw(live: Boolean = false) {
        val d = data ?: return
        if (kind == Kind.GAS_FLOW) rateUnit = this.live.firstNotNullOfOrNull { unit(it)?.ifEmpty { null } }
        if (now) drawnFrom = readings()
        drawnAt = SystemClock.uptimeMillis()
        val raw = config.raw
        fun on(key: String, default: Boolean) = raw.opt(key).let { if (it == null) default else truthy(it) }
        val input = SankeyInput(
            d.prefs, { key, args -> HaText.ui(PREFIX + key, args) }, EnergyStatNames(ctx, d), ::place, { ctx.store[it] != null }, { ctx.store[it]?.friendlyName }, ctx.haConfig().optString("location_name"),
            combine = raw.opt("combine_sources").let { if (it == null || it == JSONObject.NULL) d.combineSources ?: (kind.meter == null) else truthy(it) },
            byFloor = on("group_by_floor", true), byArea = on("group_by_area", true),
            // HA's Number.isFinite rejects numeric text here, which disables the cap.
            maxDevices = if (raw.isNull("max_devices")) EnergySankey.MOST_DEVICES.toDouble() else (raw.opt("max_devices") as? Number)?.toDouble() ?: Double.NaN,
            january = january, untracked = !january || raw.opt("show_untracked") != false,
        )
        val sankey = EnergySankey(input).let {
            when {
                kind.meter == null -> if (now) it.power(::reading) else it.energy(d)
                now -> it.flowing(kind.meter, ::reading)
                else -> it.metered(kind.meter, d)
            }
        }
        words.visibility = if (sankey.flows) View.GONE else View.VISIBLE
        chart.visibility = if (sankey.flows) View.VISIBLE else View.GONE
        plot.visibility = chart.visibility
        // A box over the flow stays as it is while the flow changes under it, as ECharts leaves one that a tap opened.
        if (!sankey.flows) {
            ChartTips.close(chart)
            touch.cancel()
            zoom.reset()
            reset.visibility = View.INVISIBLE
            drawn = null
            words.text = HaText.ui(PREFIX + if (now) "no_data" else "no_data_period")
            lineBox(ctx, words, ctx.pageSize(PageSize.M), 1.6f, gecko = true)
            return
        }
        val shown = raw.opt("show_values") == true
        chart.setSizedScene { w, h ->
            val flow = SankeyChart(sankey, vertical, ::written, shown, w, h, chart.boxWidthCss(), modern)
            drawn = flow
            drawnNodeColors = flow.nodeColors.map(hostPalette::colorOf)
            drawnAxisInk = ctx.primaryInk
            if (zoom.zoomed) plot.invalidate()
            flow.scene(ctx, hostPalette::colorOf).apply { straight = live }
        }
    }

    private fun written(v: Double): String {
        val unit = when (kind) {
            Kind.POWER, Kind.HEAT_FLOW -> return EnergyPowerGraph.short(v, HaLocale.current)
            Kind.ENERGY, Kind.HEAT -> "kWh"
            Kind.WATER -> data?.waterUnit
            Kind.GAS -> data?.gasUnit
            Kind.WATER_FLOW, Kind.GAS_FLOW -> rateUnit ?: return FlowRates.short(v, ctx.haConfig().optJSONObject("unit_system")?.optString("length") == "km", HaLocale.current)
        }
        return HaFormat.formatNumberWithUnit(v, unit, HaLocale.current, if (v < 0.1) HaFormat.NumberOptions(maximumFractionDigits = 3) else null)
    }

    /** TalkBack's tap is nowhere: it's told what goes through the home. */
    private fun tapped(tapX: Float, tapY: Float) {
        ChartTips.close()
        val nowhere = tapX.isNaN()
        val (hit, box) = (if (nowhere) drawn?.main() else drawn?.at((tapX - zoom.x) / zoom.scale, (tapY - zoom.y) / zoom.scale)?.let { it to null }) ?: return
        val x = box?.let { it.centerX() * zoom.scale + zoom.x } ?: tapX
        val y = box?.let { it.centerY() * zoom.scale + zoom.y } ?: tapY
        val node = hit.node
        if (!nowhere) node?.opens?.let { return ctx.openMoreInfo(it) }
        val rows = if (node != null) {
            val dot = if (hostPalette.isLive) ({ hostPalette.colorOf(node.color) }) else null
            listOf(ChartTip.Row(if (dot == null) hostPalette.colorOf(node.color) else null, node.label, null, liveDot = dot), ChartTip.Row(null, written(node.value), null))
        } else listOf(ChartTip.Row(null, "${hit.from!!.label} → ${hit.to!!.label}", null), ChartTip.Row(null, written(hit.link!!.value!!), null))
        ChartTips.show(ctx, chart, ChartTip(listOf(ChartTip.Part(null, rows))), x, y)
    }

    private companion object {
        const val PREFIX = "ui.panel.lovelace.cards.energy."

        /** The most often sensors draw a flow. */
        const val EVERY_MS = 2_000L
    }
}

internal object EnergySankeyCardSpec : CardSpec(
    type = "energy-sankey",
    build = { EnergySankeyCardView(ctx, card, EnergySankeyCardView.Kind.ENERGY, hostContext) },
    masonry = MasonrySize.Static { 5 },
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(6, 2) },
)

internal object PowerSankeyCardSpec : CardSpec(
    type = "power-sankey",
    build = { EnergySankeyCardView(ctx, card, EnergySankeyCardView.Kind.POWER, hostContext) },
    masonry = MasonrySize.Static { 5 },
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(6, 2) },
)

internal object WaterSankeyCardSpec : CardSpec(
    type = "water-sankey",
    build = { EnergySankeyCardView(ctx, card, EnergySankeyCardView.Kind.metered(card, ctx.haConfig(), "water", now = false), hostContext) },
    masonry = MasonrySize.Static { 5 },
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(6, 2) },
)

internal object GasSankeyCardSpec : CardSpec(
    type = "gas-sankey",
    build = { EnergySankeyCardView(ctx, card, EnergySankeyCardView.Kind.metered(card, ctx.haConfig(), "gas", now = false), hostContext) },
    masonry = MasonrySize.Static { 5 },
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(6, 2) },
)

internal object WaterFlowSankeyCardSpec : CardSpec(
    type = "water-flow-sankey",
    build = { EnergySankeyCardView(ctx, card, EnergySankeyCardView.Kind.metered(card, ctx.haConfig(), "water", now = true), hostContext) },
    masonry = MasonrySize.Static { 5 },
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(6, 2) },
)

internal object GasFlowSankeyCardSpec : CardSpec(
    type = "gas-flow-sankey",
    build = { EnergySankeyCardView(ctx, card, EnergySankeyCardView.Kind.metered(card, ctx.haConfig(), "gas", now = true), hostContext) },
    masonry = MasonrySize.Static { 5 },
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(6, 2) },
)

/** 2027.1's, like the next two: an earlier Home Assistant's page says it has no such card ([dev.glassworks.engine.vitro.compat.NewerCards]). */
internal object HeatSankeyCardSpec : CardSpec(
    type = "heat-sankey",
    build = { EnergySankeyCardView(ctx, card, EnergySankeyCardView.Kind.metered(card, ctx.haConfig(), "heat", now = false), hostContext) },
    masonry = MasonrySize.Static { 5 },
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(6, 2) },
)

internal object EnergyResourceSankeyCardSpec : CardSpec(
    type = "energy-resource-sankey",
    build = { EnergySankeyCardView(ctx, card, EnergySankeyCardView.Kind.metered(card, ctx.haConfig(), null, now = false), hostContext) },
    masonry = MasonrySize.Static { 5 },
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(6, 2) },
)

internal object EnergyResourceFlowSankeyCardSpec : CardSpec(
    type = "energy-resource-flow-sankey",
    build = { EnergySankeyCardView(ctx, card, EnergySankeyCardView.Kind.metered(card, ctx.haConfig(), null, now = true), hostContext) },
    masonry = MasonrySize.Static { 5 },
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(6, 2) },
)
