/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaEntityName
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.EnergyPowerGraph
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthy
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.CardSpill
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.FollowsViewport
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.StateDraws
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssRow
import dev.glassworks.engine.vitro.ui.entityNotFoundWarning
import dev.glassworks.engine.vitro.ui.viewport
import dev.glassworks.ui.Inter
import org.json.JSONObject

/**
 * HA's `distribution` card (`hui-distribution-card.ts`): what share of the whole each of its `entities` has, as one bar
 * ([SegmentedBar]) in the entities' colors or the graph colors, over a legend with each one's value ([DistributionLegend]). A tap on a
 * part of the bar opens More Info, one on the legend takes an entity out of the bar. Values are compared across units by their SI prefix
 * (1 kW is 1000 W). An entity at zero or less, or without a number, is in the legend alone.
 */
class DistributionCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight, FollowsViewport {
    /** One of `entities`: [raw] is its own object, null for a plain entity id. */
    private class Item(val id: String, val raw: JSONObject?)

    private val items: List<Item> = config.raw.optJSONArray("entities")?.let { list ->
        (0 until list.length()).map { i ->
            val own = list.optJSONObject(i)
            Item(own?.truthyText("entity") ?: list.opt(i) as? String ?: "", own)
        }
    }.orEmpty()

    private val column = CssColumn(ctx.context)
    private val content = object : CssColumn(ctx.context) {
        override fun exactOf(c: View): Double = if (c is TextView) c.exactTextPx(LINE * c.textSize).toDouble() else super.exactOf(c)
    }
    private val bar = SegmentedBar(ctx.context, BAR * ctx.dp) { ctx.openMoreInfo(it) }
    private val noData = words(HaText.ui("ui.panel.lovelace.cards.distribution.no_data"))
    private val legend = DistributionLegend(ctx, limit(), ::toggle)

    /** What a legend too narrow for its words does past the card's edge ([measureCard]). */
    private val spill by lazy(LazyThreadSafetyMode.NONE) { CardSpill(legend) }

    /** `_hiddenEntities`: taken out of the bar by a tap, until the card is built again. */
    private val off = HashSet<String>()

    /** What the entities' domains or device classes are mixed up in, as HA says it, while its warning is in the card's place. */
    private var mixed: String? = null

    /** What [draw] last drew: the entities' states, whether Home Assistant has none of them, and its names and words. */
    private var drawn: List<EntityState?> = emptyList()
    private var drawnMissing = false
    private var drawnWords = -1

    /** How many times the card was drawn from its states (tests). */
    internal var draws = 0
        private set

    override val exactHeightPx: Float
        get() = paddingTop + paddingBottom + column.exactHeightPx

    /** Home Assistant 2026.10's legend shows a number of entries, and not what fits. */
    private fun limit(): (() -> Int)? =
        if (HaRelease.has(HaChange.DISTRIBUTION_LEGEND_ROWS, ctx.haConfig())) null else fun(): Int = if (ctx.viewport.phoneSized) 6 else 10

    init {
        config.title?.takeIf { it.isNotEmpty() }?.let { column.addView(haCardHeader(ctx, it), ctx.cssRow(MATCH_PARENT)) }
        // `.card-content:not(:first-child) { margin-top: -8px }`; the card's own padding wins over ha-card's.
        column.addView(content, ctx.cssRow(MATCH_PARENT, top = if (column.childCount > 0) -8f else 0f))
        pad()
        if (items.isEmpty()) {
            val icon = MdiIconView(ctx.context)
            // `opacity: 0.3`.
            fun tint() = icon.setIcon("mdi:chart-box", inkOpacity(ctx.secondaryInk, 0.3f))
            tint()
            ctx.onColors(icon) { tint() }
            content.addView(icon, ctx.cssRow(ctx.px(48f), 48f, top = EMPTY_PAD, bottom = 8f).apply { gravity = Gravity.CENTER_HORIZONTAL })
            content.addView(words(HaText.ui("ui.panel.lovelace.cards.distribution.add_entities")), ctx.cssRow(MATCH_PARENT, bottom = EMPTY_PAD))
        } else {
            bar.radius = (ctx.cssVarSize("ha-bar-border-radius") ?: ctx.cssVarSize("ha-border-radius-sm") ?: 4f) * ctx.dp
            // The bar has 2 px over it and 12 to the legend, and takes the finger [REACH] px past it on both sides.
            content.addView(bar, ctx.cssRow(MATCH_PARENT, BAR + 2 * REACH, top = 2f - REACH, bottom = -REACH))
            content.addView(noData, ctx.cssRow(MATCH_PARENT, top = EMPTY_PAD, bottom = EMPTY_PAD))
            content.addView(legend, ctx.cssRow(MATCH_PARENT, top = 12f))
            legend.expanded = HaRelease.has(HaChange.DISTRIBUTION_EXPAND_LEGEND, ctx.haConfig()) && truthy(config.raw.opt("expand_legend"))
            var building = true
            fun track() {
                bar.trackColor = ctx.paintOverride("ha-bar-background-color") ?: ctx.livePaint("secondary-background-color")
            }
            track()
            ctx.onColors(bar) {
                track()
                draw()
            }
            items.map { it.id }.filter { it.isNotEmpty() }.distinct().forEach { id ->
                observe(id, { StateDraws.mayWait(config) }) { if (!building) render() }
            }
            building = false
            render()
        }
        addView(column, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /** `.card-content`'s padding, half as much in a window of 600 px or less. */
    private fun pad() {
        val css = if (ctx.viewport.widthCss <= 600f) 8f else 16f
        content.cssPadding(ctx, ctx.px(css), css, ctx.px(css), css)
    }

    override fun viewportChanged() {
        pad()
        content.requestLayout()
        legend.requestLayout()
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
        // `ha-card` has no `overflow: hidden`. Only then: a card that spills has no layer of its own to scroll with. A row of
        // cards asks as it has measured them ([dev.glassworks.engine.vitro.ui.HorizontalStackRow]), before their layout.
        if (legend.overflows) spill.spill() else spill.unspill()
    }

    /** `.empty-state`'s text. */
    private fun words(said: String): TextView = cssText(ctx, ctx.pageSize(PageSize.M), ctx.secondaryInk).apply {
        text = said
        gravity = Gravity.CENTER
        cssWrap()
        lineBox(ctx, this, ctx.pageSize(PageSize.M), LINE, cumulative = true)
        ctx.onColors(this) { setTextColor(ctx.secondaryInk) }
    }

    private fun toggle(id: String) {
        if (!off.remove(id)) off += id
        draw()
    }

    /** Each entity that reports asks for this: of twelve that report at once, the first draws them all. */
    private fun render() {
        val now = items.map { ctx.store[it.id] }
        val same = drawn.size == now.size && now.indices.all { now[it] === drawn[it] }
        if (!same || drawnWords != ctx.store.displayGeneration || drawnMissing != missing(now)) draw(now)
    }

    /** Gone once Home Assistant has said so of each, as it says so for the card's one entity elsewhere. */
    private fun missing(states: List<EntityState?>) =
        states.all { it == null } && items.all { it.id.isEmpty() || ctx.store.isMissing(it.id) }

    private fun draw(states: List<EntityState?> = items.map { ctx.store[it.id] }) {
        draws++
        drawn = states
        drawnWords = ctx.store.displayGeneration
        val missing = missing(states)
        drawnMissing = missing
        val mixed = if (missing) null else mixedUp(items.zip(states).mapNotNull { (item, s) -> if (s == null) null else item.id.substringBefore('.') to s })
        if (mixed != this.mixed) {
            // Another warning, or none any more.
            showEntityNotFound(false)
            this.mixed = mixed
        }
        if (showEntityNotFound(missing || mixed != null, make = mixed?.let { said -> { mixedWarning(said) } })) return

        val segments = ArrayList<SegmentedBar.Segment>()
        var any = false
        val entries = items.mapIndexed { i, item ->
            val s = states[i]
            val value = s?.let { HaFormat.jsNumberOrNaN(it.state) }?.takeIf { it > 0 && it.isFinite() }
            val color = item.raw?.truthyText("color")?.let { HaStateColor.cssColor(ctx, it) ?: Color.TRANSPARENT } ?: resolveGraphColorForContext(ctx, i)
            val name = if (s == null) item.id else HaEntityName.format(item.raw?.opt("name"), item.id, s.friendlyName) ?: s.displayName
            val said = s?.plainState().orEmpty()
            val hidden = item.id in off
            if (value != null) {
                any = true
                if (!hidden) segments += SegmentedBar.Segment(item.id, value * EnergyPowerGraph.siPrefix(s.unit), color, listOf(name, said).filter { it.isNotEmpty() }.joinToString(", "))
            }
            DistributionLegend.Entry(item.id, name, said, color, hidden, empty = value == null)
        }
        bar.visibility = if (any) VISIBLE else GONE
        noData.visibility = if (any) GONE else VISIBLE
        bar.show(segments)
        legend.show(entries)
    }

    /** `_validateDeviceClasses`: shares of things that don't add up make no whole. */
    private fun mixedUp(known: List<Pair<String, EntityState>>): String? {
        val domains = known.map { it.first }.distinct()
        if (domains.size > 1) {
            return HaText.ui("ui.panel.lovelace.cards.distribution.domain_mismatch", "domains" to domains.joinToString(", "))
        }
        val classes = known.map { it.second.deviceClass ?: "none" }.distinct()
        if (classes.size > 1) {
            return HaText.ui("ui.panel.lovelace.cards.distribution.device_class_mismatch", "classes" to classes.joinToString(", "))
        }
        return null
    }

    /**
     * HA's alert inside its warning card. There the text is cut at the card's edge, as the warning keeps its title on one line, though
     * the card asks for it to wrap (`ha-alert { overflow-wrap: break-word }`): here it wraps, so it can be read.
     */
    private fun mixedWarning(said: String): View = entityNotFoundWarning(ctx, said).apply {
        val row = (this as ViewGroup).getChildAt(0) as ViewGroup
        // Someone who isn't an administrator sees the icon alone.
        if (row.childCount < 2) return@apply
        row.removeViewAt(1)
        row.addView(HaAlert(ctx, weight = Inter.BOLD).apply {
            bind(said)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    internal companion object {
        const val BAR = 12f
        const val REACH = 6f
        const val EMPTY_PAD = 16f

        /** `--ha-line-height-normal`. */
        const val LINE = 1.6f
    }
}

internal object DistributionCardSpec : CardSpec(
    type = "distribution",
    configError = { distributionError(raw) },
    build = { DistributionCardView(ctx, card) },
    masonry = MasonrySize.Static { 3 },
    // hui-distribution-card's getGridOptions: 12 columns, rows for its content.
    gridMinimums = { HaGridSize(3, null) },
    fullHeight = true,
)
