/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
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
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import org.json.JSONObject

/**
 * HA's energy, power, water and gas flows (hui-energy-sankey-card.ts, hui-power-sankey-card.ts, hui-water-gas-sankey-card.ts,
 * hui-water-gas-flow-sankey-card.ts, frontend 20261125.5): [EnergySankey]'s nodes and links over the collection's period, or
 * what the sensors read now, in a [SankeyChart]. A tap opens a node's entity, or says what a node or link carries.
 */
class EnergySankeyCardView internal constructor(ctx: VitroCardContext, private val config: CardConfig, private val kind: Kind) :
    EnergyCardView(ctx, config, kind.parts) {
    /** What flows: [now], what the sensors read, else over a period; [meter], a source's type, for water and gas. */
    internal enum class Kind(val now: Boolean, val meter: String?, statistics: EnergyPart? = null) {
        ENERGY(false, null), POWER(true, null), WATER(false, "water", EnergyPart.WATER), GAS(false, "gas", EnergyPart.GAS),
        WATER_FLOW(true, "water"), GAS_FLOW(true, "gas");

        val parts: Set<EnergyPart> = setOfNotNull(EnergyPart.NAMES, statistics)
    }

    private val now = kind.now
    private val chart = ChartView(ctx.context, ctx.dp)
    private val words = energyMessage(ctx, HaText.ui(PREFIX + "loading"))
    private val pad = ctx.px(16f)
    private val column = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    private var data: EnergyData? = null
    private var drawn: SankeyChart? = null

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
        if (title != null) column.addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        column.addView(LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, if (title == null) pad else 0, pad, pad)
            addView(words, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(chart, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(column, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        chart.visibility = View.GONE
        chart.onTapAt(this, ::tapped)
        if (now) observeAny(concerns = { it in live }) { follow() }
        // A room or floor renamed, or a device moved to another.
        observe(EntityStore.DISPLAY_KEY) { draw() }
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
        ChartTips.close(chart)
        live = emptySet()
        ctx.main.removeCallbacks(later)
        waiting = false
    }

    override fun show(d: EnergyData) {
        data = d
        if (now) live = sensors(d).also { it.forEach(ctx.watchEntity) }
        draw()
    }

    /** `_states`' entities: each source's and device's power, and the statistic a battery without a name is called by. */
    private fun sensors(d: EnergyData): Set<String> {
        val out = LinkedHashSet<String>()
        if (kind.meter != null) {
            d.prefs.sources.filter { it.type == kind.meter }.mapNotNullTo(out) { it.stat("stat_rate") }
            metered(d).mapNotNullTo(out) { it.statRate }
            return out.filterTo(LinkedHashSet()) { it.isNotEmpty() }
        }
        for (s in d.prefs.sources) {
            if (s.type == "gas" || s.type == "water") continue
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
        if (ctx.store[id] == null) return null
        val area = HaDisplay.areaOf(id) ?: return null
        val a = HaDisplay.areas[area] ?: return null
        val floor = a.floorId?.let { f -> HaDisplay.floorEntries[f]?.let { f to it } }
        return SankeyPlace(area, a.name, floor?.first, floor?.second?.name, floor?.second?.level)
    }

    /** The devices of the card's meter. */
    private fun metered(d: EnergyData) = if (kind.meter == "gas") d.prefs.deviceConsumptionGas else d.prefs.deviceConsumptionWater

    private fun unit(id: String) = ctx.store[id]?.attributes?.get("unit_of_measurement") as? String

    /** `getFlowRateUnit`: gas is written in its first sensor's unit; water always in liters or gallons a minute (null). */
    private var rateUnit: String? = null

    /** What the sensor [id] reads: watts, or how fast it flows in the card's unit. */
    private fun reading(id: String): Double? = ctx.store[id]?.let {
        if (kind.meter == null) EnergyPowerGraph.watts(it.state, unit(id)) else FlowRates.rate(it.state, unit(id), rateUnit)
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
        // A box over the flow stays as it is while the flow changes under it, as ECharts leaves one that a tap opened.
        if (!sankey.flows) {
            ChartTips.close(chart)
            drawn = null
            words.text = HaText.ui(PREFIX + if (now) "no_data" else "no_data_period")
            lineBox(ctx, words, 14f, 1.6f, gecko = true)
            return
        }
        val shown = raw.opt("show_values") == true
        chart.setSizedScene { w, h -> SankeyChart(sankey, vertical, ::written, shown, w, h, chart.boxWidthCss()).also { drawn = it }.scene(ctx).apply { straight = live } }
    }

    private fun written(v: Double): String {
        val unit = when (kind) {
            Kind.POWER -> return EnergyPowerGraph.short(v, HaLocale.current)
            Kind.ENERGY -> "kWh"
            Kind.WATER -> data?.waterUnit
            Kind.GAS -> data?.gasUnit
            Kind.WATER_FLOW, Kind.GAS_FLOW -> rateUnit ?: return FlowRates.short(v, ctx.haConfig().optJSONObject("unit_system")?.optString("length") == "km", HaLocale.current)
        }
        return HaFormat.formatNumberWithUnit(v, unit, HaLocale.current, if (v < 0.1) HaFormat.NumberOptions(maximumFractionDigits = 3) else null)
    }

    /** TalkBack's tap is nowhere ([onTapAt]): it's told what goes through the home. */
    private fun tapped(tapX: Float, tapY: Float) {
        ChartTips.close()
        val nowhere = tapX.isNaN()
        val (hit, box) = (if (nowhere) drawn?.main() else drawn?.at(tapX, tapY)?.let { it to null }) ?: return
        val x = box?.centerX() ?: tapX
        val y = box?.centerY() ?: tapY
        val node = hit.node
        if (!nowhere) node?.opens?.let { return ctx.openMoreInfo(it) }
        val rows = if (node != null) listOf(ChartTip.Row(node.color.of(ctx.theme), node.label, null), ChartTip.Row(null, written(node.value), null))
            else listOf(ChartTip.Row(null, "${hit.from!!.label} → ${hit.to!!.label}", null), ChartTip.Row(null, written(hit.link!!.value!!), null))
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
    build = { EnergySankeyCardView(ctx, card, EnergySankeyCardView.Kind.ENERGY) },
    masonry = MasonrySize.Static { 5 },
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(6, 2) },
)

internal object PowerSankeyCardSpec : CardSpec(
    type = "power-sankey",
    build = { EnergySankeyCardView(ctx, card, EnergySankeyCardView.Kind.POWER) },
    masonry = MasonrySize.Static { 5 },
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(6, 2) },
)

internal object WaterSankeyCardSpec : CardSpec(
    type = "water-sankey",
    build = { EnergySankeyCardView(ctx, card, EnergySankeyCardView.Kind.WATER) },
    masonry = MasonrySize.Static { 5 },
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(6, 2) },
)

internal object GasSankeyCardSpec : CardSpec(
    type = "gas-sankey",
    build = { EnergySankeyCardView(ctx, card, EnergySankeyCardView.Kind.GAS) },
    masonry = MasonrySize.Static { 5 },
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(6, 2) },
)

internal object WaterFlowSankeyCardSpec : CardSpec(
    type = "water-flow-sankey",
    build = { EnergySankeyCardView(ctx, card, EnergySankeyCardView.Kind.WATER_FLOW) },
    masonry = MasonrySize.Static { 5 },
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(6, 2) },
)

internal object GasFlowSankeyCardSpec : CardSpec(
    type = "gas-flow-sankey",
    build = { EnergySankeyCardView(ctx, card, EnergySankeyCardView.Kind.GAS_FLOW) },
    masonry = MasonrySize.Static { 5 },
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(6, 2) },
)
