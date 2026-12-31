/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.plainCardColor
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.EnergyConsumptionData
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyPart
import dev.glassworks.engine.vitro.energy.EnergySums
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MeasuresFromOriginY
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * HA's four energy gauges (hui-energy-*-gauge-card.ts, frontend 20261125.5), each `ha-gauge` over a name, with an
 * information button in the corner that explains it: how much of the grid's energy the home gave back
 * ([Kind.NEUTRALITY]), how much of its own energy it used ([Kind.SUFFICIENCY]), how much of its solar energy
 * ([Kind.SOLAR]) and how much low-carbon energy ([Kind.CARBON]), over its collection's period ([EnergyFeed]). Where HA
 * can't work one out it says so in the gauge's place, and a home that doesn't have what a gauge measures gets no card.
 */
class EnergyGaugeCardView internal constructor(ctx: VitroCardContext, config: CardConfig, private val kind: Kind) :
    EnergyCardView(ctx, config, if (kind == Kind.CARBON) setOf(EnergyPart.FOSSIL) else emptySet()), ExactHeight, MeasuresFromOriginY {
    internal enum class Kind(val words: String) {
        NEUTRALITY("grid_neutrality_gauge"),
        SUFFICIENCY("self_sufficiency_gauge"),
        SOLAR("solar_consumed_gauge"),
        CARBON("carbon_consumed_gauge"),
    }

    private data class GaugePalette(
        val track: Int,
        val ink: Int,
        val needleStroke: Int,
        val infoInk: Int,
        val gridReturn: Int,
        val gridConsumption: Int,
        val error: Int,
        val warning: Int,
        val success: Int,
        val info: Int,
    )

    internal var paletteResolves = 0
        private set

    private fun resolvePalette(): GaugePalette {
        paletteResolves++
        return GaugePalette(
            track = ctx.livePaint("primary-background-color"),
            ink = ctx.primaryInk,
            needleStroke = ctx.localFill("card-background-color", ctx.theme.plainCardColor),
            infoInk = ctx.secondaryInk,
            gridReturn = ctx.livePaint("energy-grid-return-color"),
            gridConsumption = ctx.livePaint("energy-grid-consumption-color"),
            error = ctx.livePaint("error-color"),
            warning = ctx.livePaint("warning-color"),
            success = ctx.livePaint("success-color"),
            info = ctx.livePaint("info-color"),
        )
    }

    private var palette = resolvePalette()
    private var lastPercent: Double? = null

    private val dial = GaugeCanvasView(ctx.context, palette.track, palette.ink, palette.needleStroke)
    private val name = energyMessage(ctx, "") { ctx.primaryInk }.apply { centerLines = true; gravity = Gravity.CENTER_HORIZONTAL }
    private val message = energyMessage(ctx, HaText.ui("ui.panel.lovelace.cards.energy.loading")) {
        if (data != null) ctx.cardInk else ctx.theme.primaryTextColor
    }
    private val column = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(ctx.px(16f), ctx.px(16f), ctx.px(16f), ctx.px(16f))
    }
    private val infoIcon = MdiIconView(ctx.context)
    private val info = FrameLayout(ctx.context)

    /** The carbon gauge is about nothing but the share it lacks then. */
    override val besides: Set<EnergyPart> get() = emptySet()

    /** The CO2 signal the carbon gauge follows, for as long as it's there (read on any thread). */
    @Volatile private var signal: String? = null
    private var data: EnergyData? = null
    /** `.name`'s own line height, `normal`, and how much of it is over the baseline, device px. */
    private val nameLine: FloatArray

    /** HA's card renders nothing at all for a home without what it measures. */
    private var nothing = false

    private fun word(key: String) = HaText.ui("ui.panel.lovelace.cards.energy." + kind.words + "." + key)

    init {
        // `.name`: 14 px on the font's own line height, 8 px under the gauge.
        val fm = name.paint.fontMetrics
        nameLine = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, name.textSize)
        column.addView(dial, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        column.addView(name, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(8f) })
        column.addView(message, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        addView(column, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        info.addView(infoIcon.apply { setIcon("mdi:information-outline", palette.infoInk) }, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        addView(info, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.TOP or if (pageRtl(this)) Gravity.LEFT else Gravity.RIGHT).apply {
            topMargin = ctx.px(4f); leftMargin = ctx.px(4f); rightMargin = ctx.px(4f)
        })
        VitroAccess.role(info, A11yRole.BUTTON)
        info.contentDescription = explained()
        info.setGuardedClickListener { EnergyTip.toggle(ctx, info, explained()) }
        if (kind == Kind.NEUTRALITY) setNeutralityLevels(palette)
        ctx.onColors(dial) { refreshColors() }
        say(message.text.toString())
        if (kind == Kind.CARBON) observeAny(concerns = { it == signal }) { render() }
    }

    private fun setNeutralityLevels(p: GaugePalette) {
        dial.setLevels(
            listOf(GaugeLevel(-1.0, p.gridReturn, null), GaugeLevel(0.0, p.gridConsumption, null)),
            -1.0,
            1.0,
        )
    }

    private fun severityColor(value: Double, p: GaugePalette): Int = when {
        kind == Kind.CARBON && value < 10 -> p.error
        kind == Kind.CARBON && value < 30 -> p.warning
        value > 75 -> p.success
        kind != Kind.CARBON && value < 50 -> p.warning
        else -> p.info
    }

    private fun refreshColors() {
        val next = resolvePalette()
        if (next == palette) return
        val prev = palette
        palette = next
        dial.setChrome(next.track, next.ink, next.needleStroke)
        infoIcon.tintColor = next.infoInk
        if (kind == Kind.NEUTRALITY) {
            if (prev.gridReturn != next.gridReturn || prev.gridConsumption != next.gridConsumption) setNeutralityLevels(next)
        } else {
            lastPercent?.let { dial.setArcColor(severityColor(it, next)) }
        }
    }

    private fun explained(): String = when (kind) {
        Kind.NEUTRALITY -> listOf("energy_dependency", "color_explain")
        Kind.SUFFICIENCY -> listOf("card_indicates_self_sufficiency_quota")
        Kind.SOLAR -> listOf("card_indicates_solar_energy_used", "card_indicates_solar_energy_used_charge_home_bat")
        Kind.CARBON -> listOf("card_indicates_energy_used")
    }.joinToString("\n\n") { word(it) }

    override fun stop() {
        super.stop()
        signal = null
        EnergyTip.closeFrom(this)
    }

    override var exactHeightPx = Float.NaN
        private set

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.measureCard(widthMeasureSpec, if (nothing && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY) MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY) else heightMeasureSpec)
        exactHeightPx = if (nothing) 0f else Float.NaN
        if (nothing || dial.visibility != View.VISIBLE || MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) return
        // Snap the bottom from this row's exact top. A later section with charts needs the whole height too.
        val width = ExactOrigin.exactWidthOf(this) ?: measuredWidth.toFloat()
        val available = ((width - paddingLeft - paddingRight) / ctx.dp - 2 * 16f).coerceAtLeast(0f)
        exactHeightPx = paddingTop + paddingBottom + (2 * 16f + 8f) * ctx.dp + gaugeLineHeightPx(available, ctx.dp) + name.measuredHeight
        val height = ExactOrigin.snap(ExactOrigin.ofY(this), exactHeightPx.toDouble())
        setMeasuredDimension(measuredWidth, resolveSize(height, heightMeasureSpec))
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        if (dial.visibility != View.VISIBLE) return
        // LinearLayout truncates half a pixel above a centered pair. Gecko snaps the two edges to the nearest pixel.
        val gap = (name.layoutParams as LinearLayout.LayoutParams).topMargin
        val first = Math.round((column.height - dial.height - gap - name.height) / 2f)
        dial.offsetTopAndBottom(first - dial.top)
        name.offsetTopAndBottom(first + dial.height + gap - name.top)
    }

    override fun show(d: EnergyData) {
        data = d
        signal = if (kind == Kind.CARBON) d.co2SignalEntity else null
        render()
    }

    private fun render() {
        val d = data ?: return
        val sums = EnergySums.summedData(d.prefs, d.stats, null).first
        val from = sums.total["from_grid"]
        val to = sums.total["to_grid"]
        val solar = sums.total["solar"]
        val used by lazy { EnergySums.consumptionData(sums).first.total.getValue(EnergyConsumptionData.USED_TOTAL) }
        nothing = when (kind) {
            Kind.NEUTRALITY -> from == null
            Kind.SOLAR -> solar == null
            Kind.CARBON -> d.co2SignalEntity == null
            Kind.SUFFICIENCY -> false
        }
        alpha = if (nothing) 0f else 1f
        requestLayout()
        if (nothing) return
        when (kind) {
            Kind.NEUTRALITY -> {
                val taken = from ?: 0.0
                val given = to ?: 0.0
                val value = if (given > taken) (1 - taken / given) * -1 else if (given < taken) 1 - given / taken else 0.0
                val amount = HaFormat.formatNumber(abs(given - taken), HaLocale.current, HaFormat.NumberOptions(maximumFractionDigits = 2))
                gauge(value, "$amount kWh", 0, if (given >= taken) "net_returned_grid" else "net_consumed_grid")
            }
            Kind.SUFFICIENCY -> {
                val home = max(0.0, used)
                percent(if (home > 0) (1 - min(1.0, (from ?: 0.0) / home)) * 100 else null, "self_sufficiency_quota", "self_sufficiency_could_not_calc")
            }
            Kind.SOLAR ->
                if (to == null) say(word("self_consumed_solar_could_not_calc"))
                else percent(EnergySums.solarConsumed("to_battery" in sums.series || "from_battery" in sums.series, sums), "self_consumed_solar_energy", "not_produced_solar_energy")
            Kind.CARBON -> {
                if (showEntityNotFound(d.co2SignalEntity!!, ctx.store[d.co2SignalEntity])) {
                    exactHeightPx = Float.NaN
                    return
                }
                val fossil = d.fossilEnergyConsumption?.values?.sum()
                val all = (from ?: 0.0) + max(0.0, (solar ?: 0.0) - (to ?: 0.0))
                // `round(…)`: two decimals before the gauge writes none.
                percent(if (fossil != null && all != 0.0) Math.round((1 - fossil / all) * 100 * 100) / 100.0 else null, "low_carbon_energy_consumed", "low_carbon_energy_not_calculated")
            }
        }
    }

    private fun percent(value: Double?, named: String, without: String) {
        if (value == null) return say(word(without))
        lastPercent = value
        val color = severityColor(value, palette)
        val locale = HaLocale.current
        gauge(value, HaFormat.formatNumber(value, locale, HaFormat.NumberOptions(maximumFractionDigits = 0)) + HaFormat.blankBeforePercent(locale) + "%", color, named)
    }

    private fun gauge(value: Double, text: String, color: Int, named: String) {
        for (v in listOf(dial, name, info)) v.visibility = View.VISIBLE
        message.visibility = View.GONE
        name.text = word(named)
        normalLines(name, nameLine[0], nameLine[1])
        dial.update(value, text, color, null)
    }

    /** [words] alone in the middle of the card, where the gauge would be. */
    private fun say(words: String) {
        lastPercent = null
        for (v in listOf(dial, name, info)) v.visibility = View.GONE
        message.visibility = View.VISIBLE
        message.setTextColor(if (data != null) ctx.cardInk else ctx.theme.primaryTextColor)
        message.text = words
        lineBox(ctx, message, ctx.pageSize(PageSize.M), 1.6f, gecko = true)
    }
}

// One spec per gauge: HA's `getCardSize` is 4 for each, and each fills its slot (`ha-card { height: 100% }`).
internal object EnergyGridNeutralityGaugeCardSpec : CardSpec(
    type = "energy-grid-neutrality-gauge",
    build = { EnergyGaugeCardView(ctx, card, EnergyGaugeCardView.Kind.NEUTRALITY) },
    masonry = MasonrySize.Static { 4 },
    fullHeight = true,
)

internal object EnergySelfSufficiencyGaugeCardSpec : CardSpec(
    type = "energy-self-sufficiency-gauge",
    build = { EnergyGaugeCardView(ctx, card, EnergyGaugeCardView.Kind.SUFFICIENCY) },
    masonry = MasonrySize.Static { 4 },
    fullHeight = true,
)

internal object EnergySolarConsumedGaugeCardSpec : CardSpec(
    type = "energy-solar-consumed-gauge",
    build = { EnergyGaugeCardView(ctx, card, EnergyGaugeCardView.Kind.SOLAR) },
    masonry = MasonrySize.Static { 4 },
    fullHeight = true,
)

internal object EnergyCarbonConsumedGaugeCardSpec : CardSpec(
    type = "energy-carbon-consumed-gauge",
    build = { EnergyGaugeCardView(ctx, card, EnergyGaugeCardView.Kind.CARBON) },
    masonry = MasonrySize.Static { 4 },
    fullHeight = true,
)
