/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyDeviceGraphs
import dev.glassworks.engine.vitro.energy.EnergyGraphInput
import dev.glassworks.engine.vitro.energy.EnergyPart
import dev.glassworks.engine.vitro.energy.EnergyPeriod
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergySums
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthy
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.CardSpill
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssRow
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.json.JSONArray

/**
 * HA's devices chart (hui-energy-devices-graph-card.ts, frontend 20261125.5): what each device used over the collection's
 * period, in bars or as a donut with what no device took, and the button that goes from one to the other. Which is shown,
 * and the devices the donut's legend hides, are remembered on the panel once chosen. HA's cards write the shape they start
 * with too, so one that is only a donut makes the bars after it on the page donuts: here each keeps its own.
 */
class EnergyDevicesGraphCardView internal constructor(
    ctx: VitroCardContext, private val config: CardConfig, private val hostContext: VitroCardContext = ctx, private val resource: String = EnergyPrefs.ELECTRICITY,
) : EnergyCardView(ctx, config, setOf(EnergyPart.COMPARE, EnergyPart.NAMES) + deviceParts(resource)) {
    private val modes: List<String> = (config.raw.opt("modes") as? JSONArray)?.let { a -> (0 until a.length()).map { a.opt(it).toString() } }?.ifEmpty { null } ?: listOf(BAR, PIE)
    internal val hostPalette = EnergyHostPalette(this, hostContext, ctx)
    private var seenPaletteVersion = -1L
    private var sliceColors: Map<String, dev.glassworks.engine.vitro.energy.EnergyColor> = emptyMap()
    private var listedColors: List<dev.glassworks.engine.vitro.energy.EnergyColor> = emptyList()
    private var drawnSliceColors: List<Int> = emptyList()
    private var drawnPieText = 0
    private var drawnAxisInks: Triple<Int, Int, Int>? = null
    private val choices = EnergyChoices(ctx, resource)
    private var mode = choices.shape?.takeIf { it in modes } ?: modes[0]
    private val chart = ChartView(ctx.context, ctx.dp)
    private val legend = ChartLegendView(ctx)

    /** 2027.1's names of the bars, which hide and show them as the donut's legend does its slices. */
    private val beside = if (!HaRelease.has(HaChange.ENERGY_RESOURCES, ctx.haConfig())) null else ChartLegendView(ctx).apply {
        beside = DeviceBars.BESIDE
        visibility = GONE
    }
    private val glyph = MdiIconView(ctx.context)
    private var data: EnergyData? = null
    private val column = CssColumn(ctx.context)
    override val noticeSpot: LinearLayout get() = column

    /** How many devices the legend, shown or not, counts for the chart's height. */
    private var entries = 0
    private var names: List<Pair<android.graphics.RectF, String>> = emptyList()
    private var hit: (Float, Float) -> DeviceScene.Hit? = { _, _ -> null }

    /** `.chart-legend { overflow-y: auto }`: a drag that starts on a legend with more to see moves it, not the dashboard. */
    private val legendBox = object : ScrollView(ctx.context) {
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN && (canScrollVertically(1) || canScrollVertically(-1))) parent?.requestDisallowInterceptTouchEvent(true)
            return super.onInterceptTouchEvent(ev)
        }

        /** What it holds stays in it: the views round it let theirs draw past their boxes. */
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            clipBounds = android.graphics.Rect(0, 0, w, h)
        }
    }.apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(legend, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    init {
        val title = config.raw.truthyText("title")
        column.addView(Header(ctx, title).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.px(16f), ctx.px(20f), ctx.px(16f), 0)
            addView(if (title == null) View(ctx.context) else cssBlockText(ctx.headerText(), ctx.titleSize(), ctx.titleColor()).apply {
                tag = CARD_TITLE
                text = title
                setCssLetterSpacing(HEADER_SPACING)
                lineBox(ctx, this, ctx.titleSize(), 1.2f, gecko = true)
            }, LinearLayout.LayoutParams(0, if (title == null) 0 else WRAP_CONTENT, 1f))
            if (modes.size > 1) addView(pickerButton(ctx, "mdi:chart-bar", HaText.ui(PREFIX + "change_chart_type")) { turn() }.apply {
                removeAllViews()
                addView(glyph, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
                rotation = 90f
            }, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)))
        }, ctx.cssRow(MATCH_PARENT, inside = if (modes.size > 1) listOf(20f, 48f) else listOf(20f)))
        column.addView(CssColumn(ctx.context).apply {
            cssPadding(ctx, ctx.px(16f), if (title == null) 16f else 0f, ctx.px(16f), 16f)
            addView(if (beside == null) chart else BarsBesideNames(ctx, beside, chart), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(legendBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(column, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        legend.expanded = truthy(config.raw.opt("expand_legend"))
        for (list in listOfNotNull(legend, beside)) {
            list.onLabel = { ctx.openMoreInfo(it) }
            list.onToggle = ::toggle
        }
        chart.onTapAt(this, ::tapped)
        ctx.onColors(chart) { refreshPalette() }
        draw()
    }

    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) = refreshPalette()

    private fun refreshPalette() {
        val v = hostPalette.sync()
        if (v == seenPaletteVersion) return
        seenPaletteVersion = v
        val nextColors = listedColors.map(hostPalette::colorOf)
        val nextPieText = if (mode == PIE) hostPalette.secondaryText() else drawnPieText
        val nextAxis = Triple(ctx.primaryInk, ctx.secondaryInk, ctx.livePaint("divider-color"))
        if (data != null && (nextColors != drawnSliceColors || nextPieText != drawnPieText)) {
            draw(keepTip = true)
        } else if (data != null && nextAxis != drawnAxisInks) {
            drawnAxisInks = nextAxis
            chart.redraw()
        }
        if (ChartTips.isOver(chart)) ChartTips.repaint(chart)
    }

    /**
     * A tap on a device's name opens it, one on its bar or slice says what it used and where it is. TalkBack's tap is nowhere
     * ([onTapAt]): it's told about the device that used the most.
     */
    private fun tapped(tapX: Float, tapY: Float) {
        ChartTips.close()
        val nowhere = tapX.isNaN()
        val x = if (nowhere) chart.width / ctx.dp / 2f else tapX
        val y = if (nowhere) chart.height / ctx.dp / 2f else tapY
        if (!nowhere) names.firstOrNull { it.first.contains(x, y) }?.let { return ctx.openMoreInfo(it.second) }
        val at = (if (nowhere) shown.firstOrNull()?.let { DeviceScene.Hit(it, false) } else hit(x, y)) ?: return
        val d = at.slice
        val v = (if (at.compared) d.compared else d.value) ?: return
        val locale = HaLocale.current
        val used = HaFormat.formatNumberWithUnit(v, data?.unitOf(resource).orEmpty(), locale, if (v < 0.1) HaFormat.NumberOptions(maximumFractionDigits = 3) else null)
        val share = if (mode != PIE) null else percent(shown.map { (if (at.compared) it.compared else it.value)?.coerceAtLeast(0.0) ?: 0.0 }, shown.indexOf(d))
        val said = if (share == null || share == 0.0) used else used + " (" + HaFormat.formatNumberWithUnit(share, "%", locale) + ")"
        val name = HaText.ui(PREFIX + when (resource) {
            EnergyPrefs.ELECTRICITY -> if (at.compared) "previous_energy_usage" else "energy_usage"
            else -> if (at.compared) "previous_consumption" else "consumption"
        })
        val alpha = if (at.compared) 0x32 else 0x7F
        val sourceColor = sliceColors[d.statistic ?: dev.glassworks.engine.vitro.energy.EnergyDeviceGraphs.UNTRACKED]
        val liveDot = if (hostPalette.isLive && sourceColor != null) ({ EnergyChart.see(hostPalette.colorOf(sourceColor), alpha) }) else null
        val row = ChartTip.Row(if (liveDot == null) EnergyChart.see(d.color, alpha) else null, name, said, liveDot = liveDot)
        ChartTips.show(ctx, chart, ChartTip(listOf(ChartTip.Part(d.name, listOf(row), under = d.statistic?.let(EnergyChartWords::areaName)))), x, y)
    }

    private var shown: List<DeviceSlice> = emptyList()

    override fun stop() {
        super.stop()
        ChartTips.close(chart)
    }

    private fun turn() {
        mode = modes[(modes.indexOf(mode) + 1) % modes.size]
        choices.shape = mode
        draw()
    }

    private fun toggle(id: String, solo: Boolean) {
        val all = legendIds
        val hidden = choices.hiddenInPie
        choices.hiddenInPie = when {
            !solo -> if (id in hidden) hidden - id else hidden + id
            all.all { (it in hidden) == (it != id) } -> hidden - all.toSet()
            else -> hidden + all - id
        }
        draw()
    }

    private var legendIds: List<String> = emptyList()

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // `height`: 300 px for the donut's sake (100 without it), or 28 an entry and 50; the legend takes its part of it: 60 % at
        // most and its 12 px padding (`max-height: 60%` on a content box), and scrolls from there.
        val whole = max(if (PIE in modes) 300f else 100f, entries * 28f + 50f)
        val inner = MeasureSpec.getSize(widthMeasureSpec) - drawnBorderAcrossPx - 2 * ctx.px(16f)
        var under = 0f
        if (legend.visibility != GONE) {
            legend.measure(MeasureSpec.makeMeasureSpec(max(0, inner), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            under = min(legend.measuredHeight / ctx.dp, whole * 0.6f + 12f)
        }
        val box = if (legend.measuredHeight / ctx.dp > under) (under * ctx.dp).roundToInt() else WRAP_CONTENT
        if (legendBox.layoutParams.height != box) legendBox.layoutParams = legendBox.layoutParams.apply { height = box }
        chart.sizeInCard(this, whole - under)
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
    }

    override fun show(d: EnergyData) {
        data = d
        draw()
    }

    /** The names beside the chart have less room in a window the size of a phone's. */
    override fun onMobileSize() {
        if (data != null) draw()
    }

    private fun draw(keepTip: Boolean = false) {
        val pie = mode == PIE
        glyph.setIcon(if (pie) "mdi:chart-bar" else "mdi:chart-donut", ctx.theme.secondaryTextColor)
        legend.visibility = if (pie) VISIBLE else GONE
        legendBox.visibility = legend.visibility
        val named = beside.takeIf { !pie }
        beside?.visibility = if (named != null) VISIBLE else GONE
        chart.fromLeft = named != null
        legend.padWhenEmpty = true
        val d = data
        val local = collection?.calendar()?.first?.local
        if (d == null || local == null) return answersTaps(false)
        val now = ctx.now()
        val input = EnergyGraphInput(d, local, now, EnergyPeriod.endOfDay(now, dev.glassworks.engine.vitro.energy.Wall(local)), { key, args -> HaText.ui(ENERGY + key, args) }, EnergyStatNames(ctx, d))
        val graphs = EnergyDeviceGraphs(input, resource)
        val unit = d.unitOf(resource)
        fun used(v: Double) = EnergySums.used(v, unit, HaLocale.current)
        val called = graphs.names("energy_devices_graph.untracked")
        val all = graphs.totals(hideCompound = truthy(config.raw.opt("hide_compound_stats")), untracked = pie)
        val hidden = choices.hiddenInPie
        val total = all.filter { it.id !in hidden }.fold(0.0) { sum, it -> sum + it.value }
        val most = config.raw.optDouble("max_devices").takeIf { it > 0 }?.toInt() ?: all.size
        val listed = all.sortedByDescending { it.value }.take(most)
        sliceColors = listed.associate { it.id to it.color }
        listedColors = listed.map { it.color }
        val slices = listed.map { v ->
            val id = v.id
            val left = id == EnergyDeviceGraphs.UNTRACKED
            DeviceSlice(
                if (left) HaText.ui(PREFIX + "untracked_consumption") else called(id), hostPalette.colorOf(v.color), v.value, v.compared,
                // HA opens a bar label from the recorded ID. Pie labels and the legend also need a current state.
                id.takeIf { !left && ':' !in it && (!pie && named == null || ctx.store[it] != null) }, id.takeIf { !left },
            )
        }
        drawnSliceColors = slices.map { it.color }
        drawnPieText = hostPalette.secondaryText()
        drawnAxisInks = Triple(ctx.primaryInk, ctx.secondaryInk, ctx.livePaint("divider-color"))
        entries = listed.size
        legendIds = listed.map { it.id }
        legend.hidden = hidden
        if (pie) legend.setItems(listed.zip(slices) { v, s -> LegendItem(v.id, s.name, EnergyChart.see(s.color, 0x7F), used(v.value), s.opens != null) })
        if (named != null) {
            named.hidden = hidden
            val (gone, there) = listed.zip(slices).partition { it.first.id in hidden }
            named.setItems((there + gone).map { (v, s) -> LegendItem(v.id, s.name, EnergyChart.see(s.color, 0x7F), null, s.opens != null) })
        }
        // Hidden devices are gone from the bars too.
        shown = listed.zip(slices).filter { it.first.id !in hidden }.map { it.second }
        val mobile = mobileSize
        val compared = d.compared != null
        val said = listOf(HaText.ui(PREFIX + "total_energy_usage"), used(total))
        if (!keepTip) ChartTips.close(chart)
        val pieces = shown
        val described = shown.joinToString(", ") { it.name + " " + used(it.value) }.ifEmpty { null }
        answersTaps(described != null)
        chart.setSizedScene { w, h ->
            val drawn = if (pie) {
                DevicePie(pieces, compared, said, mobile).scene(w, h, ctx, hostPalette.secondaryText())
            } else DeviceBars.scene(pieces, compared, w, h, mobile, ctx, unit, listed.size.takeIf { named != null })
            names = drawn.names
            hit = drawn.at
            // The bars' names and the axis' numbers alone don't say how much each took.
            drawn.scene.apply { this.said = described }
        }
        requestLayout()
    }

    /** A chart with no device in it, yet or at all, has nothing to tap and no name for TalkBack. */
    private fun answersTaps(on: Boolean) {
        chart.isClickable = on
        chart.importantForAccessibility = if (on) View.IMPORTANT_FOR_ACCESSIBILITY_YES else View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private companion object {
        /** `getPercentSeats`: the [i]th value's share with two decimals, given out so that they all make 100. */
        fun percent(values: List<Double>, i: Int): Double {
            val sum = values.sum()
            if (sum == 0.0) return 0.0
            val votes = values.map { it / sum * 10_000 }
            val seats = votes.map { Math.floor(it) }.toMutableList()
            val rest = votes.mapIndexed { k, v -> v - seats[k] }
            val more = Math.round(10_000 - seats.sum()).toInt().coerceIn(0, values.size)
            for (k in rest.indices.sortedByDescending { rest[it] }.take(more)) seats[k] += 1.0
            return seats[i] / 100
        }

        const val BAR = "bar"
        const val PIE = "pie"
        const val ENERGY = "ui.panel.lovelace.cards.energy."
        const val PREFIX = "ui.panel.lovelace.cards.energy.energy_devices_graph."
    }
}

internal object EnergyDevicesGraphCardSpec : CardSpec(
    type = "energy-devices-graph",
    build = { EnergyDevicesGraphCardView(ctx, card, hostContext, deviceResource(card, ctx.haConfig(), EnergyPrefs.ELECTRICITY)) },
    masonry = MasonrySize.Static { 3 },
)

internal object GasDevicesGraphCardSpec : CardSpec(
    type = "gas-devices-graph",
    build = { EnergyDevicesGraphCardView(ctx, card, hostContext, deviceResource(card, ctx.haConfig(), "gas")) },
    masonry = MasonrySize.Static { 3 },
)

internal object WaterDevicesGraphCardSpec : CardSpec(
    type = "water-devices-graph",
    build = { EnergyDevicesGraphCardView(ctx, card, hostContext, deviceResource(card, ctx.haConfig(), "water")) },
    masonry = MasonrySize.Static { 3 },
)

internal object HeatDevicesGraphCardSpec : CardSpec(
    type = "heat-devices-graph",
    build = { EnergyDevicesGraphCardView(ctx, card, hostContext, deviceResource(card, ctx.haConfig(), "heat")) },
    masonry = MasonrySize.Static { 3 },
)

/** `.has-axis-legend`: the [names] left of the [chart], in a right-to-left page too, and the chart in what they leave. */
@SuppressLint("ViewConstructor")
private class BarsBesideNames(private val ctx: VitroCardContext, private val names: ChartLegendView, private val chart: ChartView) : ViewGroup(ctx.context) {
    init {
        addView(names)
        addView(chart)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        names.besidePx = chart.heightCss * ctx.dp
        val height = MeasureSpec.makeMeasureSpec(names.besidePx.roundToInt(), MeasureSpec.EXACTLY)
        if (names.visibility != GONE) names.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), height)
        chart.measure(MeasureSpec.makeMeasureSpec(max(0, width - besides), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        setMeasuredDimension(width, chart.measuredHeight)
    }

    private val besides get() = if (names.visibility == GONE) 0 else names.measuredWidth

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (names.visibility != GONE) names.layout(0, 0, names.measuredWidth, names.measuredHeight)
        chart.layout(besides, 0, besides + chart.measuredWidth, chart.measuredHeight)
    }
}

/**
 * The flex row of the card's [title] and its button: a title gives way to the button down to its longest word, which is never
 * broken. From there the button runs out at the row's end, past the card too, as nothing in HA's page cuts it.
 */
@SuppressLint("ViewConstructor")
private class Header(ctx: VitroCardContext, private val title: String?) : MirrorLinearLayout(ctx.context) {
    private val spill = CardSpill(this)

    init { clipToPadding = false }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val button = if (childCount > 1) getChildAt(1).layoutParams.width else 0
        val text = getChildAt(0) as? TextView
        val word = if (text == null) 0 else title.orEmpty().split(' ').maxOf { ceil(CssFlex.width(text, it)).toInt() }
        (getChildAt(0).layoutParams as LayoutParams).let {
            val held = word > width - paddingLeft - paddingRight - button
            it.width = if (held) word else 0
            it.weight = if (held) 0f else 1f
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (paddingLeft + word + button > width) spill.spill() else spill.unspill()
    }
}
