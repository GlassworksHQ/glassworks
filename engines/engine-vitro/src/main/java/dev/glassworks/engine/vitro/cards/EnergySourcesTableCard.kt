/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyPart
import dev.glassworks.engine.vitro.energy.EnergySourcesTable
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthy
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssRow
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * HA's sources table (hui-energy-sources-table-card.ts, frontend 20261125.5): [EnergySourcesTable]'s rows, 52 px each
 * under a 56 px header, with the numbers as wide as they are and the names in what's left. A row opens its statistic's
 * entity. The table scrolls in a slot that's shorter or narrower than it.
 */
class EnergySourcesTableCardView internal constructor(ctx: VitroCardContext, private val config: CardConfig) :
    EnergyCardView(ctx, config, setOf(EnergyPart.COMPARE, EnergyPart.GAS, EnergyPart.WATER, EnergyPart.NAMES)) {
    private val loading: TextView = energyMessage(ctx, HaText.ui("ui.panel.lovelace.cards.energy.loading"))
    private val column = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    override val noticeSpot get() = column
    private val rows = Rows()
    internal val probeViewsCreated: Int get() = rows.probeViewsCreated
    private val line = borderPx(1f, ctx.dp)

    init {
        config.raw.truthyText("title")?.let { title ->
            column.addView(cssBlockText(ctx.headerText(), ctx.titleSize(), ctx.titleColor()).apply {
                tag = CARD_TITLE
                text = title
                setCssLetterSpacing(HEADER_SPACING)
                lineBox(ctx, this, ctx.titleSize(), 1.2f, gecko = true)
                setPadding(ctx.px(16f), ctx.px(20f), ctx.px(16f), 0)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        column.addView(Sideways().apply { addView(rows) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(ScrollView(ctx.context).apply {
            isNestedScrollingEnabled = true
            isVerticalScrollBarEnabled = false
            addView(column, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(loading, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        loading.setPadding(ctx.px(16f), ctx.px(16f), ctx.px(16f), ctx.px(16f))
        column.visibility = View.GONE
    }

    override fun show(d: EnergyData) {
        loading.visibility = View.GONE
        column.visibility = View.VISIBLE
        val types = (config.raw.opt("types") as? JSONArray)?.let { a -> (0 until a.length()).mapTo(LinkedHashSet()) { a.opt(it).toString() } }
        val combine = config.raw.opt("combine_sources").let { if (it == null || it == JSONObject.NULL) d.combineSources == true else truthy(it) }
        rows.show(EnergySourcesTable(
            d, EnergyStatNames(ctx, d), { key, args -> HaText.ui("ui.panel.lovelace.cards.energy.$key", args) }, ctx.haConfig().optString("location_name"),
            types, truthy(config.raw.opt("show_only_totals")), combine,
        ) { id -> (ctx.store[id]?.attributes?.get("unit_of_measurement") as? String) to HaDisplay.registry[id]?.displayPrecision })
    }

    /** `.mdc-data-table__table-container`: scrolls to the side where the table is wider than the card, from the page's start. */
    private inner class Sideways : HorizontalScrollView(ctx.context) {
        init {
            isFillViewport = true
            isHorizontalScrollBarEnabled = false
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            if (changed && pageRtl(this)) scrollTo(max(0, rows.width - width), 0)
        }
    }

    private inner class Rows : CssColumn(ctx.context) {
        /** The least the table takes: its bullets, 100 px of a name, and its numbers. */
        private var least = 0

        /** The bullets' width where there's room for it, and the least they take. */
        private var bullets = 0
        private var fewest = 0

        /** Reused measuring views keyed by `(sizeCss, bold, spacing)` so style never leaks between cells. */
        private val probes = HashMap<MeasureKey, TextView>(6)
        internal var probeViewsCreated = 0
            private set

        private fun measureWidth(words: String, sizeCss: Float, bold: Boolean, spacing: Float): Float {
            val probe = probes.getOrPut(MeasureKey(sizeCss, bold, spacing)) {
                probeViewsCreated++
                text("", sizeCss, bold, spacing)
            }
            (probe as? GeckoCutText)?.pageParagraph = !words.startsWith(LRM)
            probe.text = words
            return probe.measure()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(widthMeasureSpec) else least
            val first = (fewest + width - least).coerceIn(fewest, bullets)
            for (i in 0 until childCount) (getChildAt(i) as ViewGroup).getChildAt(0).layoutParams.width = first
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
        }

        fun show(table: EnergySourcesTable) {
            removeAllViews()
            fun word(key: String) = HaText.ui("ui.panel.lovelace.cards.energy.energy_sources_table.$key")
            fun was(key: String) = if (table.comparing) word(key) else null
            val head = listOf(Cell(word("energy"), was("previous_energy"))) + if (table.costs) listOf(Cell(word("cost"), was("previous_cost"))) else emptyList()
            val body = table.rows.map { it to cells(it, table) }
            // The compared words in the header wrap, so only their longest one counts.
            val own = head.indices.map { i ->
                val h = head[i]
                val words = h.compared?.split(' ')?.maxOf { measureWidth(it, SMALL, false, 0f) } ?: 0f
                val all = body.maxOfOrNull { (row, cells) -> max(measureWidth(cells[i].text, SIZE, row.total, BODY), cells[i].compared?.let { measureWidth(it, SMALL, row.total, BODY) } ?: 0f) } ?: 0f
                maxOf(measureWidth(h.text, SIZE, true, HEAD), words, all) + 2 * SIDE * ctx.dp
            }
            // The numbers' columns are as wide as their texts, to the fraction, and end on whole px from the card's end.
            fun edge(i: Int) = own.drop(i).sum().roundToInt()
            val widths = own.indices.map { edge(it) - edge(it + 1) }
            // A bullet's cell is as wide as the bullet and its side; without any it's the 48 px it asks for, or as little as its
            // side in a card too narrow for that.
            val any = table.rows.any { it.color != null }
            bullets = ctx.px(if (any) SIDE + BULLET + 2 * line / ctx.dp else 48f)
            fewest = if (any) bullets else ctx.px(SIDE)
            least = fewest + ctx.px(100f) + widths.sum()
            addView(row(null, word("source"), head, widths, bullets, last = false, first = true), ctx.cssRow(MATCH_PARENT, 56f, least = true))
            body.forEachIndexed { i, (r, cells) -> addView(row(r, r.label, cells, widths, bullets, last = i == body.size - 1, first = false), ctx.cssRow(MATCH_PARENT, 52f, least = true)) }
            // The table stands on a line of text, which reaches under a table of its header alone.
            cssPadding(ctx, 0, 0f, 0, if (body.isEmpty()) 6f else 0f)
        }

        private fun cells(r: EnergySourcesTable.Row, table: EnergySourcesTable): List<Cell> {
            val locale = HaLocale.current
            val options = r.precision?.let { HaFormat.NumberOptions(it, it) }
            fun energy(v: Double?) = if (v == null) "" else HaFormat.formatNumberWithUnit(v, r.unit, locale, options)
            val currency = ctx.haConfig().optString("currency")
            fun cost(v: Double?) = if (v == null) "" else HaFormat.formatCurrency(v, currency, locale).orEmpty()
            fun was(text: String) = text.takeIf { table.comparing && it.isNotEmpty() }
            // `direction: ltr`: a number reads from the left on a right-to-left page too, whatever marks it starts with.
            fun cell(now: String, then: String?) = if (pageRtl(this)) Cell(LRM + now, then?.let { LRM + it }) else Cell(now, then)
            return listOf(cell(energy(r.energy), was(energy(r.compared)))) + if (table.costs) listOf(cell(cost(r.cost), was(cost(r.comparedCost)))) else emptyList()
        }

        private fun row(r: EnergySourcesTable.Row?, label: String, cells: List<Cell>, widths: List<Int>, bullets: Int, last: Boolean, first: Boolean): View {
            val bold = r == null || r.total
            val spacing = if (r == null) HEAD else BODY
            return Row(over = r?.total == true, under = !last).apply {
                minimumHeight = ctx.px(if (first) 56f else 52f)
                addView(FrameLayout(ctx.context).apply {
                    val color = r?.color?.of(ctx.theme) ?: return@apply
                    addView(View(ctx.context).apply {
                        background = GradientDrawable().apply { setColor(EnergyChart.see(color, 0x7F)); setStroke(line, color); cornerRadius = 4f * ctx.dp }
                    }, FrameLayout.LayoutParams(ctx.px(BULLET) + 2 * line, ctx.px(16f) + 2 * line, Gravity.RIGHT or Gravity.CENTER_VERTICAL).apply { if (pageRtl(this@Rows)) gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL })
                }, LayoutParams(bullets, MATCH_PARENT))
                addView(text(label, SIZE, bold, spacing).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(ctx.px(SIDE), 0, ctx.px(SIDE), 0)
                    gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
                }, LayoutParams(0, WRAP_CONTENT, 1f))
                val end = if (pageRtl(this)) Gravity.LEFT else Gravity.RIGHT
                for ((i, c) in cells.withIndex()) addView(LinearLayout(ctx.context).apply {
                    orientation = VERTICAL
                    val side = ctx.px(SIDE)
                    val rtl = end == Gravity.LEFT
                    // A number may be a fraction of a px wider than its cell's whole ones: it has the side before it too.
                    setPadding(if (rtl) side else 0, 0, if (rtl) 0 else side, 0)
                    addView(text(c.text, SIZE, bold, spacing).apply { maxLines = 1; gravity = end }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                    c.compared?.let {
                        addView(text(it, SMALL, r != null && bold, spacing, ctx.theme.secondaryTextColor).apply { cssWrap(); gravity = end },
                            LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (rtl) rightMargin = side - 1 else leftMargin = side - 1 })
                    }
                }, LayoutParams(widths[i], WRAP_CONTENT))
                r?.opens?.let { id ->
                    VitroAccess.role(this, A11yRole.BUTTON, (listOf(label) + cells.map { it.text.removePrefix(LRM) }).filter { it.isNotEmpty() }.joinToString(", "))
                    setGuardedClickListener { ctx.openMoreInfo(id) }
                }
            }
        }
    }

    /** Key for reused column-measuring probes: each combination keeps its own size, weight and letter spacing. */
    private data class MeasureKey(val sizeCss: Float, val bold: Boolean, val spacing: Float)

    /** What a number's cell says, over what it was in the compared period. */
    private class Cell(val text: String, val compared: String?)

    /** A text's own width, px. The marks that give it its direction have none, but Android gives each the letter spacing. */
    private fun TextView.measure(): Float = CssFlex.width(this, text.filter { it != '\u200E' && it != '\u200F' })

    private fun text(words: String, sizeCss: Float, bold: Boolean, spacing: Float, color: Int = ctx.theme.primaryTextColor): TextView =
        cssText(ctx, sizeCss, color, if (bold) Inter.MEDIUM else Inter.REGULAR).apply {
            (this as? GeckoCutText)?.pageParagraph = !words.startsWith(LRM)
            text = words
            setCssLetterSpacing(spacing * SIZE / sizeCss)
            lineBox(ctx, this, sizeCss, 1.6f, gecko = true)
        }

    /** A row between its lines: one under it, and one over it too for a total. */
    @SuppressLint("ViewConstructor")
    private inner class Row(private val over: Boolean, private val under: Boolean) : MirrorLinearLayout(ctx.context) {
        private val rule = Paint().apply { color = ctx.theme.dividerColor }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, if (over) line else 0, 0, if (under) line else 0)
        }

        /** In the row's middle, or half a px under it, as GeckoView's rounding has it, and a number from where its width puts it. */
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            for (i in 0 until childCount) getChildAt(i).let { v ->
                val room = height - paddingTop - paddingBottom - v.height
                val at = v as? ViewGroup
                if (room % 2 == 1) v.offsetTopAndBottom(1)
                else if (i == 0 && at != null && at.childCount == 1) at.getChildAt(0).let { it.translationY = (v.height - it.height) % 2f }
                if (i > 1 && at != null && !pageRtl(this)) for (k in 0 until at.childCount) (at.getChildAt(k) as TextView).let { it.translationX = floor(CssFlex.width(it)) - CssFlex.width(it) }
            }
        }

        override fun dispatchDraw(canvas: Canvas) {
            if (over) canvas.drawRect(0f, 0f, width.toFloat(), line.toFloat(), rule)
            if (under) canvas.drawRect(0f, (height - line).toFloat(), width.toFloat(), height.toFloat(), rule)
            super.dispatchDraw(canvas)
        }
    }

    private companion object {
        const val SIZE = 14f
        const val SMALL = 12f
        const val SIDE = 16f
        const val BULLET = 32f
        const val LRM = "\u200E"

        /** The letter spacing of the rows and of the header, em. */
        const val BODY = 0.0178571429f
        const val HEAD = 0.0071428571f
    }
}

internal object EnergySourcesTableCardSpec : CardSpec(
    type = "energy-sources-table",
    build = { EnergySourcesTableCardView(ctx, card) },
    masonry = MasonrySize.Static { 3 },
)
