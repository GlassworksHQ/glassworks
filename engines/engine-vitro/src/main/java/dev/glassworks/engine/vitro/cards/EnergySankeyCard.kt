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
 * HA's energy and power flows (hui-energy-sankey-card.ts, hui-power-sankey-card.ts, frontend 20261125.5): [EnergySankey]'s
 * nodes and links over the collection's period, or what the sensors read now, in a [SankeyChart]. A tap opens a node's
 * entity, or says what a node or link carries.
 */
class EnergySankeyCardView internal constructor(ctx: VitroCardContext, private val config: CardConfig, private val power: Boolean) :
    EnergyCardView(ctx, config, setOf(EnergyPart.NAMES)) {
    private val chart = ChartView(ctx.context, ctx.dp)
    private val words = energyMessage(ctx, HaText.ui(PREFIX + "loading"))
    private val pad = ctx.px(16f)
    private val column = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    private var data: EnergyData? = null
    private var drawn: SankeyChart? = null

    /** The sensors the power flow reads, while the card follows its collection (read on any thread). */
    @Volatile private var live: Set<String> = emptySet()

    private val title: TextView? = config.raw.truthyText("title")?.let { words ->
        cssBlockText(ctx, 24f, ctx.theme.primaryTextColor).apply {
            text = words
            setCssLetterSpacing(HEADER_SPACING)
            lineBox(ctx, this, 24f, 1.2f, gecko = true)
            setPadding(pad, ctx.px(20f), pad, pad)
        }
    }

    /** From the top down on a phone, unless [config] says which way. */
    private val vertical = when (config.raw.opt("layout")) {
        "vertical" -> true
        "horizontal" -> false
        else -> resources.configuration.let { it.screenWidthDp <= 450 || it.screenHeightDp <= 500 }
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
        if (power) observeAny(concerns = { it in live }) { follow() }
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
        if (power) live = sensors(d).also { it.forEach(ctx.watchEntity) }
        draw()
    }

    /** `_states`' entities: each source's and device's power, and the statistic a battery without a name is called by. */
    private fun sensors(d: EnergyData): Set<String> {
        val out = LinkedHashSet<String>()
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

    private fun watts(id: String): Double? = ctx.store[id]?.let { EnergyPowerGraph.watts(it.state, it.attributes["unit_of_measurement"] as? String) }

    /** What the sensors say now, each with its name: what the power flow is drawn from. */
    private fun readings(): Map<String, Pair<Double?, String?>> = live.associateWith { watts(it) to ctx.store[it]?.friendlyName }
    private var drawnFrom: Map<String, Pair<Double?, String?>>? = null

    private var drawnAt = 0L
    private var waiting = false
    private var missed = false
    private val later = Runnable {
        waiting = false
        guarded("power") { follow() }
    }

    /**
     * Draws the power flow for what the sensors say now, unless they say the same: at once after a quiet while, else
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
        if (power) drawnFrom = readings()
        drawnAt = SystemClock.uptimeMillis()
        val raw = config.raw
        fun on(key: String, default: Boolean) = raw.opt(key).let { if (it == null) default else truthy(it) }
        val input = SankeyInput(
            d.prefs, { key, args -> HaText.ui(PREFIX + key, args) }, EnergyStatNames(ctx, d), ::place, { ctx.store[it] != null }, { ctx.store[it]?.friendlyName }, ctx.haConfig().optString("location_name"),
            combine = raw.opt("combine_sources").let { if (it == null || it == JSONObject.NULL) d.combineSources ?: true else truthy(it) },
            byFloor = on("group_by_floor", true), byArea = on("group_by_area", true), maxDevices = (raw.opt("max_devices") as? Number)?.toDouble() ?: EnergySankey.MOST_DEVICES.toDouble(),
        )
        val sankey = EnergySankey(input).let { if (power) it.power(::watts) else it.energy(d) }
        words.visibility = if (sankey.flows) View.GONE else View.VISIBLE
        chart.visibility = if (sankey.flows) View.VISIBLE else View.GONE
        // A box over the flow stays as it is while the flow changes under it, as ECharts leaves one that a tap opened.
        if (!sankey.flows) {
            ChartTips.close(chart)
            drawn = null
            words.text = HaText.ui(PREFIX + if (power) "no_data" else "no_data_period")
            lineBox(ctx, words, 14f, 1.6f, gecko = true)
            return
        }
        val shown = raw.opt("show_values") == true
        chart.setSizedScene { w, h -> SankeyChart(sankey, vertical, ::written, shown, w, h).also { drawn = it }.scene(ctx).apply { straight = live } }
    }

    private fun written(v: Double): String =
        if (power) EnergyPowerGraph.short(v, HaLocale.current)
        else HaFormat.formatNumberWithUnit(v, "kWh", HaLocale.current, if (v < 0.1) HaFormat.NumberOptions(maximumFractionDigits = 3) else null)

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

        /** The most often sensors draw the power flow. */
        const val EVERY_MS = 2_000L
    }
}

internal object EnergySankeyCardSpec : CardSpec(
    type = "energy-sankey",
    build = { EnergySankeyCardView(ctx, card, power = false) },
    masonry = MasonrySize.Static { 5 },
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(6, 2) },
)

internal object PowerSankeyCardSpec : CardSpec(
    type = "power-sankey",
    build = { EnergySankeyCardView(ctx, card, power = true) },
    masonry = MasonrySize.Static { 5 },
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(6, 2) },
)
