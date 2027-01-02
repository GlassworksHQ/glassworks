/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyDistribution
import dev.glassworks.engine.vitro.energy.EnergyPart
import dev.glassworks.engine.vitro.energy.EnergySums
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.GeckoWrapText
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.ui.Inter
import org.json.JSONObject

/**
 * Native HA `energy-distribution` card (hui-energy-distribution-card.ts, frontend 20261125.5): the grid, solar, batteries,
 * gas, water and the grid's low-carbon share as circles round the home, the lines between them, and a dot moving along
 * each line that energy flowed on ([EnergyFlowView]). Its numbers are its collection's period's, today without a date
 * card ([EnergyFeed], [EnergyDistribution]); until they're there the card holds HA's "Loading…" alone. The card is
 * never under 210 px wide.
 */
class EnergyDistributionCardView(ctx: VitroCardContext, private val config: CardConfig) :
    EnergyCardView(ctx, config, setOf(EnergyPart.GAS, EnergyPart.WATER, EnergyPart.FOSSIL)), ExactHeight {
    private val loading: TextView = energyMessage(ctx, HaText.ui("ui.panel.lovelace.cards.energy.loading"))
    private val flow = EnergyFlowView(ctx) { paused || ctx.scope.lookOnly }
    private val column = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    override val noticeSpot get() = column
    private var data: EnergyData? = null
    private var shown: EnergyDistribution? = null

    /** The batteries' sensors, followed while the period is still going (read on any thread). */
    @Volatile private var sensors: Set<String> = emptySet()

    /** `hass.panels.energy`: asked for only by a card with `link_dashboard`; null until it's answered. */
    private var energyPanel: Boolean? = null
    private var link: View? = null

    init {
        config.raw.truthyText("title")?.let { title ->
            column.addView(cssBlockText(ctx.headerText(), ctx.titleSize(), ctx.titleColor()).apply {
                tag = CARD_TITLE
                text = title
                setCssLetterSpacing(-0.012f)
                lineBox(ctx, this, ctx.titleSize(), 1.2f, gecko = true)
                // `.card-header` is 20 px over the title and 24 under it, and `.card-content` starts 8 px up into that.
                setPadding(ctx.px(16f), ctx.px(20f), ctx.px(16f), ctx.px(16f))
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        flow.topCss = if (column.childCount > 0) 0f else 16f
        column.addView(flow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(column, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(loading, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        loading.setPadding(ctx.px(16f), ctx.px(16f), ctx.px(16f), ctx.px(16f))
        column.visibility = GONE
        // Through the card's queue: a card that waits catches up once, and a burst of reports draws once.
        observeAny(concerns = { it in sensors }) { showCharge() }
    }

    override var exactHeightPx = Float.NaN
        private set

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // `ha-card { min-width: 210px }`: in a narrower slot the card runs on past it.
        val least = (MIN_WIDTH * ctx.dp).toInt()
        val narrow = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && MeasureSpec.getSize(widthMeasureSpec) < least
        super.measureCard(if (narrow) MeasureSpec.makeMeasureSpec(least, MeasureSpec.EXACTLY) else widthMeasureSpec, heightMeasureSpec)
        exactHeightPx = Float.NaN
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY || column.visibility != VISIBLE || link != null) return
        val title = column.getChildAt(0) as? TextView
        if (column.childCount != (if (title == null) 1 else 2)) return // An alert adds its own height.
        val lines = if (title == null || title.hasNoLine) 0 else title.lineCount
        val header = if (title == null) 0f else 20f + lines * ctx.titleSize() * 1.2f * ctx.theme.fontScale + 16f
        exactHeightPx = paddingTop + header * ctx.dp + flow.exactHeightPx + paddingBottom
        setMeasuredDimension(measuredWidth, resolveSize(Math.round(exactHeightPx), heightMeasureSpec))
    }

    override fun stop() {
        super.stop()
        sensors = emptySet()
    }

    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        flow.follow(back = !paused && !waitedOutOfSight)
    }

    override fun show(d: EnergyData) {
        data = d
        val now = EnergyDistribution(d)
        shown = now
        loading.visibility = GONE
        column.visibility = VISIBLE
        sensors = if (!d.goesOn()) emptySet() else now.batteries.flatMap { b -> listOfNotNull(b.stat("stat_soc"), b.stat("entity_capacity")) }.filter { it.isNotEmpty() }.toSet()
        sensors.forEach(ctx::watchEntity)
        if (config.raw.opt("link_dashboard") == true && energyPanel == null) askPanel()
        render()
    }

    /** `periodIncludesNow`: a battery's charge is now's, so it's shown only with a period that reaches now. */
    private fun EnergyData.goesOn(): Boolean = end.let { it == null || it >= ctx.now() }

    private fun askPanel() {
        energyPanel = false
        ctx.callWs(JSONObject().put("type", "get_panels")) { ok, result, _ ->
            ctx.main.post {
                // Not told: asked again with the next data.
                energyPanel = if (ok) (result as? JSONObject)?.has("energy") == true else null
                showLink()
            }
        }
    }

    /** `.card-actions`: "Go to the energy dashboard", when Home Assistant has one. */
    private fun showLink() {
        if (energyPanel != true || link != null) return
        val button = HaButton(ctx, accent = false, small = true, wraps = true).apply {
            // An `<a>`: its words start at the start on two lines in a narrow card, where a `<button>`'s are centered.
            setFooterLabel(HaText.ui("ui.panel.lovelace.cards.energy.energy_distribution.go_to_energy_dashboard"))
            setGuardedClickListener {
                val from = ctx.session.pageUrl()?.let { runCatching { java.net.URI(it).rawPath }.getOrNull() }?.takeIf { it.isNotEmpty() }
                ctx.navigate("/energy?historyBack=1" + if (from == null) "" else "&backPath=" + java.net.URLEncoder.encode(from, "UTF-8"))
            }
        }
        val border = borderPx(1f, ctx.dp)
        // ha-card.ts:69 `.card-actions { border-top: 1px solid var(--divider-color, #e8e8e8); }`
        val bar = object : FrameLayout(ctx.context) {
            val rule = android.graphics.Paint().apply { color = ctx.shortBorderColor("divider-color", 0xFFE8E8E8.toInt()) }
            override fun dispatchDraw(canvas: android.graphics.Canvas) {
                canvas.drawRect(0f, 0f, width.toFloat(), border.toFloat(), rule)
                super.dispatchDraw(canvas)
            }
        }
        ctx.onColors(bar) {
            val next = ctx.shortBorderColor("divider-color", 0xFFE8E8E8.toInt())
            if (bar.rule.color != next) {
                bar.rule.color = next
                bar.invalidate()
            }
        }
        bar.setPadding(ctx.px(8f), ctx.px(8f) + border, ctx.px(8f), ctx.px(8f))
        val side = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
        bar.addView(button, FrameLayout.LayoutParams(WRAP_CONTENT, ctx.px(32f), side))
        column.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        link = bar
    }

    /** A battery reported: only its circle changes. */
    private fun showCharge() {
        val w = words() ?: return
        if (!flow.showCharge(w)) render(w)
    }

    private fun render(w: EnergyFlowStill.Words? = words()) {
        val e = shown ?: return
        flow.show(e, w ?: return)
        flow.onLowCarbon = {
            val country = data?.co2SignalEntity?.let { ctx.store[it]?.attributes?.get("country_code") as? String }?.takeIf { it.isNotEmpty() }
            ctx.navigate("https://app.electricitymaps.com" + if (country == null) "" else "/zone/$country")
        }
    }

    private fun words(): EnergyFlowStill.Words? {
        val d = data ?: return null
        val e = shown ?: return null
        val locale = HaLocale.current
        fun kwh(v: Double?) = EnergySums.formatConsumptionShort(locale, v, "kWh", e.unit)
        fun word(key: String) = HaText.ui("ui.panel.lovelace.cards.energy.energy_distribution.$key")
        val soc = if (d.goesOn()) EnergyDistribution.charge(e.batteries) { id -> ctx.store[id]?.let { it.state to it.attributes["unit_of_measurement"] as? String } } else null
        return EnergyFlowStill.Words(
            lowCarbon = e.lowCarbon?.let { word("low_carbon") to kwh(it) },
            solar = e.solar?.let { word("solar") to kwh(it) },
            gas = e.gas?.let { word("gas") to EnergySums.formatConsumptionShort(locale, it, d.gasUnit.orEmpty(), displayPrecision = gasPrecision(ctx, d)) },
            water = e.water?.let { word("water") to EnergySums.formatConsumptionShort(locale, it, d.waterUnit.orEmpty()) },
            grid = if (e.hasGrid) word("grid") to kwh(e.fromGrid) else null,
            returned = e.returned?.let(::kwh),
            home = (e.homeName ?: ctx.haConfig().optString("location_name")) to kwh(e.home),
            battery = if (e.hasBattery) word("battery") else null,
            batteryIn = kwh(e.batteryIn), batteryOut = kwh(e.batteryOut),
            charge = soc?.let { HaFormat.formatNumberWithUnit(it, "%", locale, HaFormat.NumberOptions(maximumFractionDigits = 0)) },
            batteryIcon = if (soc == null) "mdi:battery-high" else batteryLevelIcon(soc),
        )
    }

    private companion object {
        const val MIN_WIDTH = 210f
    }
}

/** The most decimals any gas meter in the shown unit is displayed with, null when none says. */
internal fun gasPrecision(ctx: VitroCardContext, d: EnergyData): Int? = meterPrecision(ctx, d, "gas", d.gasUnit)

/** `getStatsDisplayPrecision` of the meters of [type]: the most decimals of any that is in the shown [unit] itself. */
internal fun meterPrecision(ctx: VitroCardContext, d: EnergyData, type: String, unit: String?): Int? = d.prefs.sources.filter { it.type == type }.mapNotNull { it.stat("stat_energy_from") }
    .filter { ctx.store[it]?.attributes?.get("unit_of_measurement") == unit }
    .mapNotNull { dev.glassworks.engine.vitro.data.HaDisplay.registry[it]?.displayPrecision }.maxOrNull()

/** Words that stand alone in an energy card: 14 px on HA's 1.6 line. */
internal fun energyMessage(ctx: VitroCardContext, words: String, ink: (() -> Int)? = null): GeckoWrapText = object : GeckoWrapText(ctx.context) {
    // CSS's fit-content: once it wraps it's as wide as its room, not as its longest line, and starts at the room's start.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.AT_MOST && lineCount > 1) setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), measuredHeight)
    }
}.apply {
    breakWord = true
    breakHyphens = true
    pageParagraph = true
    setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, ctx.pageCssPx(PageSize.M))
    setTextColor(ink?.invoke() ?: ctx.theme.primaryTextColor)
    if (ink != null) ctx.onColors(this) { setTextColor(ink()) }
    cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, 14f)
    includeFontPadding = false
    gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
    text = words
    lineBox(ctx, this, ctx.pageSize(PageSize.M), 1.6f, gecko = true)
}

internal object EnergyDistributionCardSpec : CardSpec(
    type = "energy-distribution",
    build = { EnergyDistributionCardView(ctx, card) },
    masonry = MasonrySize.Static { 3 },
)
