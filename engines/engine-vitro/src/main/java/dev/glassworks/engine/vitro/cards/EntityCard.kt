/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.LaysOutFromOriginY
import dev.glassworks.engine.vitro.ui.enablePressFeedback
import dev.glassworks.engine.vitro.ui.LocalRelayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.ui.Inter
import org.json.JSONObject
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.StateDraws
import dev.glassworks.engine.vitro.ui.bindHaActions

/**
 * Native HA `entity` card (`hui-entity-card`), and the `sensor` card, which is an entity card with a graph footer
 * (`hui-sensor-card`): the name (16 px, medium, secondary) on a 40 px line under 8 px of padding with the icon on
 * its right, the value (28 px) and its unit (16 px, secondary) on one baseline 4 px higher, 16 px in from the
 * sides and above the bottom. A `footer: {type: graph}` (or the sensor card's `graph: line`) draws
 * [GraphFooterView] along the bottom: pinned to it in a sections grid, where the card fills its slot (2 rows by
 * default), and below the value elsewhere.
 */
class EntityCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight, LaysOutFromOriginY {
    // hui-entity-card's `.name` and `.info > *`: `overflow: hidden; white-space: nowrap; text-overflow: ellipsis`
    // (hui-entity-card.ts:354-362, 378-382, frontend 20261125.1).
    /** `--ha-font-size-l`, the name's and the unit's. */
    private val largeCss = ctx.pageSize(PageSize.L)
    private val nameView = extLabel(ctx, largeCss, ctx.secondaryInk, ctx.pageWeight(PageWeight.MEDIUM), cut = true).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
    }
    private val iconView = MdiIconView(ctx.context)
    private val valueView: TextView = LinkCutText(ctx.context).apply {
        labelStyle(ctx, VALUE_PX, ctx.cardInk, Inter.REGULAR)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val unitView = extLabel(ctx, largeCss, ctx.secondaryInk, cut = true).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    /** hui-sensor-card's `.info { direction: ltr }`: its value and unit stay as they are in a right-to-left page. */
    private val valueLeftToRight = config.type == "sensor"

    init {
        ctx.onColors(this) {
            nameView.setTextColor(ctx.secondaryInk)
            unitView.setTextColor(ctx.secondaryInk)
            valueView.setTextColor(ctx.cardInk)
            renderColors(config.entity?.let { ctx.store[it] })
        }
        // In a right-to-left page HA's browser cuts a line at its left edge: a number loses its first digits.
        (nameView as? GeckoCutText)?.pageParagraph = true
        if (!valueLeftToRight) for (t in listOf(valueView, unitView)) (t as? GeckoCutText)?.pageParagraph = true
    }
    /** `.info`: the value and its unit. */
    private val info: LinearLayout
    private var unitFirst = false
    private val footerConfig: JSONObject? =
        if (config.type == "sensor") GraphFooterView.sensorFooter(config.raw)
        else config.raw.optJSONObject("footer")
    private val footer: View? = footerConfig?.let { EntitiesHeaderFooter.entityFooter(ctx, it) { id, cb -> observe(id, cb) } }
    private val graph: GraphFooterView? = footer as? GraphFooterView

    /** HA pins the footer to the bottom only in a sections grid (`layout === "grid"`), where the card fills its slot. */
    private val fixedFooter = footer != null && ctx.cardLayout == "grid"

    private val col = Column()

    /** `.info`'s line, `line-height: 1.2` round its larger text: 33.6 CSS px for the 28 px value, a fraction of a device px at 1.5x. */
    private val infoLine: Float get() = LINE * maxOf(valueView.textSize, if (unitView.visibility == GONE) 0f else unitView.textSize)

    /** The header (8 px over a 40 px line), 4 px of it under `.info`'s line, and the 16 px under that, unrounded. */
    private val ownPx: Float get() = (HEADER_CSS - OVERLAP_CSS + BOTTOM_CSS) * ctx.dp + infoLine

    /** The height of a footer in the column, unrounded: a graph's is a fifth of the card's, [width] px wide. Null for one only known in whole px. */
    private fun footerPx(width: Int): Float? = when {
        footer == null || fixedFooter -> 0f
        graph?.showsGraph == true -> ((ExactOrigin.exactWidthOf(this, width) ?: width.toFloat()) - paddingLeft - paddingRight) / 5f
        else -> null
    }

    override val exactHeightPx: Float get() = footerPx(measuredWidth)?.let { paddingTop + paddingBottom + ownPx + it } ?: Float.NaN

    override fun layOutFromOriginY() = col.place()

    /** `ha-card`'s flex column: as tall as its parts add up to before rounding, each at the px nearest its exact place. */
    private inner class Column : LinearLayout(ctx.context) {
        init { orientation = VERTICAL }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) return
            // The card's own width is still the last measure's here.
            val width = this@EntityCardView.run { this@Column.measuredWidth + paddingLeft + paddingRight }
            setMeasuredDimension(measuredWidth, ExactOrigin.roundHalfUp((ownPx + (footerPx(width) ?: footer?.measuredHeight?.toFloat() ?: 0f)).toDouble()))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            place()
        }

        /** Every baseline, and the graph's top, from the card's exact top ([ExactOrigin.ofY]). */
        fun place() {
            val dp = ctx.dp
            val from = ExactOrigin.ofY(this@EntityCardView)
            fun baseline(topPx: Float, linePx: Float, of: TextView) = GeckoSnap.snap(GeckoSnap.au(from + topPx, dp) + GeckoSnap.baselineInLine(of.paint, GeckoSnap.au(linePx, dp), dp), dp)
            nameView.offsetTopAndBottom(baseline(NAME_TOP_CSS * dp, NAME_LINE_CSS * dp, nameView) - GeckoSnap.topIn(nameView, this) - nameView.drawnBaseline)
            // `justify-content: space-between`: what a taller card has over goes to the two gaps, over `.info` and under it.
            val footerPx = footerPx(this@EntityCardView.width) ?: footer?.measuredHeight?.toFloat() ?: 0f
            val over = if (fixedFooter) 0f else (height - ownPx - footerPx).takeIf { it >= 1f } ?: 0f
            val infoTop = (HEADER_CSS - OVERLAP_CSS) * dp + over / 2
            info.offsetTopAndBottom(baseline(infoTop, LINE * valueView.textSize, valueView) - info.top - valueView.top - valueView.drawnBaseline)
            if (fixedFooter || graph?.showsGraph != true) return
            graph.layout(graph.left, ExactOrigin.snap(from, (ownPx + over).toDouble()), graph.right, height)
        }
    }

    /** The graph footer's redraw waits while the card does ([paused]). */
    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        graph?.setPaused(paused)
    }

    /**
     * A new value or unit (text sized to itself) lays out this card again, not the dashboard, as long as the card keeps
     * its size ([LocalRelayout]): the 5 Hz sensor of a long view no longer measures the whole view. Null while
     * CardSurface's constructor runs.
     */
    private var local: LocalRelayout? = LocalRelayout(this)

    override fun requestLayout() {
        if (local?.take() != true) super.requestLayout()
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        local?.onMeasure(widthMeasureSpec, heightMeasureSpec)
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
    }

    init {
        val header = MirrorLinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.px(16f), ctx.px(8f), ctx.px(16f), 0)
            addView(nameView, LinearLayout.LayoutParams(0, ctx.px(40f), 1f))
            // hui-entity-card's .icon inherits the body font on a 40px line. ha-svg-icon
            // aligns to the baseline minus half the x-height, independently of the title.
            addView(iconView, LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)).apply {
                gravity = Gravity.TOP
                topMargin = SpecialRows.inlineIconTop(EntityRowView.paint(ctx), ctx.dp, 40f)
            })
        }
        col.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // `.info`: baseline-aligned value and unit, line-height 1.2, 4 px up into the header's padding.
        valueView.setLineSpacing(0f, 1f)
        val info = object : MirrorLinearLayout(ctx.context) {
            override val mirrors: Boolean get() = !valueLeftToRight && super.mirrors

            // `.info` is a flex row whose children (`.info > * { overflow: hidden }`) shrink in proportion to their
            // widths when the value and its unit don't fit: "Unkno…" keeps its "°C" (hui-entity-card.ts:370-391).
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val valueLp = valueView.layoutParams as LayoutParams
                val unitLp = unitView.layoutParams as LayoutParams
                valueLp.width = WRAP_CONTENT
                unitLp.width = WRAP_CONTENT
                if (unitView.visibility == VISIBLE && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                    val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                    valueView.measure(free, heightMeasureSpec)
                    unitView.measure(free, heightMeasureSpec)
                    val avail = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight - valueLp.marginEnd - unitLp.marginEnd
                    val basis = floatArrayOf(valueView.measuredWidth.toFloat(), unitView.measuredWidth.toFloat())
                    if (basis.sum() > avail) {
                        val w = PlantReadingsRow.flexShrink(basis, floatArrayOf(0f, 0f), avail.toFloat())
                        valueLp.width = w[0].toInt()
                        unitLp.width = w[1].toInt()
                    }
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = true
            setPadding(ctx.px(16f), 0, ctx.px(16f), ctx.px(16f))
            // `.first-part { margin-right: 4px }` sits on the value, with a unit after it or none (on the unit when
            // it comes first, [placeUnit]): a 115.7 px "Unknown" in the 116.7 px that 150 px leaves is cut to "Unkno…" in the 112.7 px
            // the margin leaves (hui-entity-card.ts:241, :401-405, frontend 20261125.1).
            addView(valueView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, 0f).apply { marginEnd = ctx.px(4f) })
            addView(unitView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        this.info = info
        lineBox(valueView, VALUE_PX)
        lineBox(unitView, largeCss)
        // `ha-card`: a column with `justify-content: space-between` over the header, `.info` and `.footer` (an empty
        // div without one), so a card taller than its content (a sections slot, `height: 100%`) splits the rest into
        // the two gaps: the value line sits lower than right under the header. With a pinned footer
        // (`.with-fixed-footer`) it's `flex-start`. The gaps only grow when the card has an exact height.
        val spaced = !fixedFooter
        if (spaced) col.addView(View(ctx.context), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        col.addView(info, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = -ctx.px(4f) })
        if (spaced) col.addView(View(ctx.context), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        if (footer != null && !fixedFooter) col.addView(footer, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(col, LayoutParams(MATCH_PARENT, if (spaced) MATCH_PARENT else WRAP_CONTENT))
        if (footer != null && fixedFooter) addView(footer, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        // `.with-fixed-footer .footer { position: absolute; bottom: 0 }`: a picture taller than the card, or buttons on more
        // rows than it has room for, run out over its top.
        if (footer != null && graph == null && fixedFooter) {
            clipChildren = false
            clipToPadding = false
        }

        val eid = config.entity
        isClickable = true
        bindHaActions(ctx, config.raw, eid, defaultTap = "more-info", defaultHold = "none")
        enablePressFeedback()
        // hui-entity-card (and the sensor card, its subclass): hui-warning instead of the card while the entity doesn't exist.
        if (eid != null) observe(eid, { StateDraws.mayWait(config) }) { s -> if (!showEntityNotFound(eid, s)) update(s) } else render(null)
    }

    /** A state change: only what's inside the card changes ([render]), so [local] lays out only the card. */
    private fun update(s: EntityState?) {
        val l = local
        if (l == null) render(s) else l.run { render(s) }
    }

    /** Puts the unit before the value ("$" 12.50) or after it, `.first-part`'s 4 px after whichever comes first. */
    private fun placeUnit(first: Boolean) {
        if (first == unitFirst) return
        unitFirst = first
        (valueView.layoutParams as LinearLayout.LayoutParams).marginEnd = if (first) 0 else ctx.px(4f)
        (unitView.layoutParams as LinearLayout.LayoutParams).marginEnd = if (first) ctx.px(4f) else 0
        info.removeView(unitView)
        info.addView(unitView, if (first) 0 else 1)
    }

    /** A line box of `--ha-line-height-condensed` (1.2) around [tv]'s [sizeCss] px text, as `.info` sets it. */
    private fun lineBox(tv: TextView, sizeCss: Float) {
        val fm = tv.paint.fontMetrics
        val content = fm.descent - fm.ascent
        val half = ((LINE * sizeCss * ctx.dp * ctx.theme.fontScale - content) / 2f).coerceAtLeast(0f).toInt()
        tv.setPadding(0, half, 0, half)
    }

    /** HA's `_getStateColor`: `color`, `state_color`, or (the entity card's default) a light; never for the sensor card. */
    private fun colored(s: EntityState?): Boolean {
        if (s == null) return false
        val raw = config.raw
        if (raw.text("color") != null) return true
        if (!raw.isNull("state_color")) return raw.optBoolean("state_color")
        return config.type != "sensor" && s.domain == "light"
    }

    /**
     * HA's `_computeColor`: an explicit `color` (a theme color name or any CSS color) while the entity is active, else
     * none; `color: state` (or no color) the state's own color, which `stateColorCss` makes `--state-unavailable-color`
     * for an unavailable entity (an unavailable light's icon is grey, not the card's inactive blue).
     */
    private fun stateColor(s: EntityState?): Int? {
        if (s == null) return null
        val cfg = config.raw.text("color").orEmpty().trim()
        if (cfg.isNotEmpty() && cfg != "state") {
            if (!s.isActive) return null
            return HaStateColor.cssColor(ctx, cfg)
        }
        val action = s.attributes["hvac_action"] as? String
        if (!action.isNullOrEmpty()) return HaStateColor.hvacColor(ctx, s, action)
        if (s.state == "unavailable") return unavailableIconColor()
        // A domain HA doesn't color by state (a plain sensor; a battery sensor is) has no state color.
        if (!HaTimelineChart.isStateColored(s)) return null
        // The reported color comes before the domain's (`rgb_color`, as a light reports it).
        val rgb = (s.attributes["rgb_color"] as? List<*>)?.mapNotNull { (it as? Number)?.toInt() }
        if (rgb != null && rgb.size >= 3) return android.graphics.Color.rgb(rgb[0], rgb[1], rgb[2])
        if (!s.isActive) return ctx.iconInk
        return HaStateColor.of(ctx, s) ?: iconColorFor(ctx, s)
    }

    private fun unavailableIconColor(): Int =
        HaStateColor.property(ctx, "state-unavailable-color") ?: ctx.theme.disabledTextColor

    private fun render(s: EntityState?) {
        // The same text isn't set again: setText lays the text out again, and asks for a layout, even then.
        nameView.setTextIfChanged(config.name(s) ?: s?.displayName ?: config.entity.orEmpty())
        val (value, unit) = valueAndUnit(config.raw, s, ctx.haConfig())
        placeUnit(s != null && unitComesFirst(config.raw, s))
        valueView.setTextIfChanged(value)
        renderColors(s)
        unitView.setTextIfChanged(unit)
        val unitVisibility = if (unit.isEmpty()) GONE else VISIBLE
        if (unitView.visibility != unitVisibility) unitView.visibility = unitVisibility
    }

    private fun renderColors(s: EntityState?) {
        val color = if (colored(s)) stateColor(s) else null
        // HA's `filter: stateColorBrightness`: a colored light's icon dims with its brightness.
        // iconColorCSS: `ha-state-icon[data-state="unavailable"]` takes `--state-unavailable-color`, under the card's
        // `--state-icon-color`, whether or not the card colors the icon by state.
        val unavailable = s?.state == "unavailable"
        val iconColor = color?.let { stateColorBrightness(s, it) }
            ?: if (unavailable) unavailableIconColor() else ctx.iconInk
        iconView.setIcon(MdiIcons.resolveIconName(config.icon, s), iconColor)
        config.raw.text("attribute")?.let { AttributeLink.style(valueView, s?.attributes?.get(it), ctx.theme, ctx.cardInk) }
        // The footer takes the card's color only when the card sets `color` and has one (HA's `--accent-color`
        // override); otherwise, on every render, the theme's accent.
        graph?.color = color?.takeIf { config.raw.text("color") != null } ?: ctx.theme.accentColor
    }

    companion object {
        /** `--ha-line-height-condensed`. */
        private const val LINE = 1.2f

        /** The value's text, in CSS px. Its unit is `--ha-font-size-l`. */
        internal const val VALUE_PX = 28f
        private const val NAME_TOP_CSS = 8f
        private const val NAME_LINE_CSS = 40f
        private const val HEADER_CSS = NAME_TOP_CSS + NAME_LINE_CSS

        /** `.info`'s `margin-top: -4px`, and its padding below. */
        private const val OVERLAP_CSS = 4f
        private const val BOTTOM_CSS = 16f

        /** `valueFromParts(formatEntityStateToParts)`: the state without its unit ([EntityState.stateParts]). */
        fun stateValue(s: EntityState): String = s.stateParts().value

        /** hui-entity-card's `unitFirst`: money whose language writes the currency first, unless the card names a unit or attribute. */
        fun unitComesFirst(raw: JSONObject, s: EntityState): Boolean =
            s.deviceClass == "monetary" && !raw.has("attribute") && raw.text("unit").isNullOrEmpty() && s.stateParts().unitFirst

        /**
         * HA's entity card value: with an `attribute` key (an empty one too), `ha-attribute-value hide-unit` (the
         * attribute's value without its unit, or "Unknown" when the entity has no such attribute), else the state; the
         * unit is `computeEntityUnitDisplay`'s: none while the entity is unavailable or unknown, else the config's
         * `unit`, else the attribute's (or the state's) own (hui-entity-card.ts, compute_entity_unit_display.ts,
         * ha-attribute-value.ts, frontend 20261125.1). [haConfig]: HA's config, for an attribute's unit system.
         */
        fun valueAndUnit(raw: JSONObject, s: EntityState?, haConfig: JSONObject = JSONObject()): Pair<String, String> {
            if (s == null) return "–" to ""
            val unitCfg = raw.text("unit").orEmpty()
            if (raw.has("attribute")) {
                // `"attribute" in this._config` picks the attribute; computeEntityUnitDisplay reads `config.attribute`.
                val attr = raw.text("attribute").orEmpty()
                val v = s.attributes[attr]
                val parts = if (attr.isNotEmpty() && v != null) HaStateDisplay.attributeValueParts(s, attr, v, haConfig, translateOptionsList = true) else null
                val value = if (attr.isNotEmpty() && s.attributes.containsKey(attr)) {
                    // A null attribute is "Unknown" (computeAttributeValueToParts), its value part all there is.
                    parts?.first ?: HaText.ui("state.default.unknown")
                } else {
                    HaText.ui("state.default.unknown")
                }
                val unit = when {
                    s.state == "unavailable" || s.state == "unknown" -> ""
                    // `!config.attribute && duration` comes before the config's unit: `attribute: ""` is falsy.
                    attr.isEmpty() && s.deviceClass == "duration" -> ""
                    unitCfg.isNotEmpty() -> unitCfg
                    attr.isNotEmpty() -> parts?.second.orEmpty()
                    // `attribute: ""` is falsy: the state's own unit, as for a card without one.
                    else -> valueAndUnit(JSONObject(), s, haConfig).second
                }
                return value to unit
            }
            // computeEntityUnitDisplay: no unit for a duration, else the config's, else the state's.
            // On a duration sensor, HA's hui-entity-card renders valueFromParts(formatEntityStateToParts): the
            // formatted duration ("2h 30m") when HaDuration formats it, else stateValue(s) with no unit ("42", "12",
            // "-1.5"; #1761).
            if (s.deviceClass == "duration" && !s.isUnavailable) {
                return stateValue(s) to ""
            }
            // formatEntityStateToParts: HA's formatEntityState, without the tile's extras ("On", not "65%").
            val parts = s.stateParts()
            return parts.value to if (s.isUnavailable) "" else unitCfg.ifEmpty { parts.unit.orEmpty() }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// light
// ---------------------------------------------------------------------------------------------

internal object EntityCardSpec : CardSpec(
    type = "entity",
    build = { EntityCardView(ctx, card) },
    masonry = MasonrySize.Static { 2 + (if (has("footer")) 3 else 0) },
    gridMinimums = { HaGridSize(6, 2) },
    // hui-entity-card's (and so hui-sensor-card's) getGridOptions: 6 columns, 2 rows.
    gridDefaults = { HaGridSize(6, 2) },
    fullHeight = true,
    configError = { entityCard() },
)

internal object SensorCardSpec : CardSpec(
    type = "sensor",
    build = { EntityCardView(ctx, card) },
    masonry = MasonrySize.Static { 2 + (if (raw.optString("graph") == "line") 3 else 0) },
    gridMinimums = { HaGridSize(6, 2) },
    // hui-entity-card's (and so hui-sensor-card's) getGridOptions: 6 columns, 2 rows.
    gridDefaults = { HaGridSize(6, 2) },
    fullHeight = true,
    configError = { if (!truthy("entity") || domainOf("entity") !in SENSOR_DOMAINS) "Specify an entity from within the sensor domain" else null },
)
