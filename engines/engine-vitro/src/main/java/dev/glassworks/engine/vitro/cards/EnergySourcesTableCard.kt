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
import dev.glassworks.engine.vitro.energy.EnergyColor
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyPart
import dev.glassworks.engine.vitro.energy.EnergySourcesTable
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthy
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.theme.CardModStyle
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactTextBlock
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.LaysOutFromOriginY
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
class EnergySourcesTableCardView internal constructor(
    ctx: VitroCardContext, private val config: CardConfig, private val hostContext: VitroCardContext = ctx,
) : EnergyCardView(ctx, config, setOf(EnergyPart.COMPARE, EnergyPart.GAS, EnergyPart.WATER, EnergyPart.NAMES)),
    ExactHeight, LaysOutFromOriginY {
    internal val hostPalette = EnergyHostPalette(this, hostContext, ctx)
    private var seenPaletteVersion = -1L
    private var drawnPrimary = 0
    private var drawnSecondary = 0
    private var drawnDivider = 0
    private var drawnTotalDivider = 0
    private val loading: TextView = energyMessage(ctx, HaText.ui("ui.panel.lovelace.cards.energy.loading"))
    private val column = Column()
    override val noticeSpot: LinearLayout get() = column
    private val rows = Rows()
    private val scroll = ScrollView(ctx.context).apply {
        isNestedScrollingEnabled = true
        isVerticalScrollBarEnabled = false
        addView(column, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    internal val probeViewsCreated: Int get() = rows.probeViewsCreated
    private val line = borderPx(1f, ctx.dp)

    override val willBeExact: Boolean get() = column.visibility == View.VISIBLE

    override val exactHeightPx: Float
        get() {
            if (column.visibility != View.VISIBLE || scroll.measuredHeight != column.measuredHeight) return Float.NaN
            val h = ExactHeight.of(column, column.measuredHeight)
            return if (h.isNaN()) Float.NaN else (paddingTop + paddingBottom + h).toFloat()
        }

    override val exactAtPx: Int
        get() = if (column.visibility == View.VISIBLE && scroll.measuredHeight == column.measuredHeight && column.exactAtPx >= 0) {
            paddingTop + paddingBottom + column.exactAtPx
        } else -1

    override fun layOutFromOriginY() = column.place(ExactOrigin.ofY(this))

    init {
        config.raw.truthyText("title")?.let { title ->
            val header = cssBlockText(ctx.headerText(), ctx.titleSize(), ctx.titleColor()).apply {
                tag = CARD_TITLE
                text = title
                setCssLetterSpacing(HEADER_SPACING)
                lineBox(ctx, this, ctx.titleSize(), 1.2f, gecko = true)
                setPadding(ctx.px(16f), ctx.px(20f), ctx.px(16f), 0)
            }
            column.addView(ExactTextBlock(ctx.context, header, 20f, 0f), ctx.cssRow(MATCH_PARENT))
        }
        column.addView(Sideways().apply { addView(rows) }, ctx.cssRow(MATCH_PARENT))
        addView(scroll, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(loading, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        loading.setPadding(ctx.px(16f), ctx.px(16f), ctx.px(16f), ctx.px(16f))
        column.visibility = View.GONE
        ctx.onColors(rows) { refreshColors() }
    }

    override fun onCardModApplied(mod: CardModStyle) {
        refreshColors()
    }

    private fun refreshColors() {
        val v = hostPalette.sync()
        val primary = ctx.primaryInk
        val secondary = ctx.secondaryInk
        // Normal rows use longhand `border-bottom-color: var(--divider-color)` (currentcolor on IACVT);
        // total rows use shorthand `border-top: 1px solid var(--divider-color)` (none on IACVT, #5642).
        val divider = ctx.liveColor("divider-color")
        val totalDivider = ctx.shortBorderColor("divider-color")
        val swatchChanged = v != seenPaletteVersion
        if (!swatchChanged && primary == drawnPrimary && secondary == drawnSecondary && divider == drawnDivider && totalDivider == drawnTotalDivider) return
        seenPaletteVersion = v
        drawnPrimary = primary
        drawnSecondary = secondary
        drawnDivider = divider
        drawnTotalDivider = totalDivider
        rows.repaintColors(swatchChanged, primary, secondary, divider, totalDivider)
    }

    /** Stacks the optional header, table and notice from the card's exact top so fractional lines carry into the rows. */
    private inner class Column : CssColumn(ctx.context) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            place(ExactOrigin.ofY(this@EnergySourcesTableCardView))
        }

        fun place(origin: Float) {
            var y = origin.toDouble()
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (c.visibility == View.GONE) continue
                val lp = c.layoutParams as? MarginLayoutParams
                val css = lp as? RowParams
                y += (lp?.topMargin ?: 0) + (css?.lostAbovePx ?: 0f)
                val top = ExactOrigin.roundHalfUp(y)
                val exact = exactOf(c)
                val bottom = ExactOrigin.roundHalfUp(y + exact)
                if (c.top != top) c.offsetTopAndBottom(top - c.top)
                if (c.bottom != bottom) c.endAt(bottom)
                if (c is Sideways) rows.place((y - top).toFloat())
                y += exact + (lp?.bottomMargin ?: 0) + (css?.lostBelowPx ?: 0f)
            }
        }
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

        /** Exact top offset from this column's drawn top, px, given by [Column.place]. */
        private var originPx = 0f

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            place(originPx)
        }

        fun place(origin: Float) {
            originPx = origin
            var y = origin.toDouble()
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (c.visibility == View.GONE) continue
                val top = ExactOrigin.roundHalfUp(y)
                val exact = exactOf(c)
                val bottom = ExactOrigin.roundHalfUp(y + exact)
                if (c.top != top) c.offsetTopAndBottom(top - c.top)
                if (c.bottom != bottom) c.endAt(bottom)
                (c as? Row)?.placeContent((y - top).toFloat(), exact.toFloat())
                y += exact
            }
        }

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
            seenPaletteVersion = hostPalette.sync()
            drawnPrimary = ctx.primaryInk
            drawnSecondary = ctx.secondaryInk
            drawnDivider = ctx.liveColor("divider-color")
            drawnTotalDivider = ctx.shortBorderColor("divider-color")
            fun word(key: String) = HaText.ui("ui.panel.lovelace.cards.energy.energy_sources_table.$key")
            fun was(key: String) = if (table.comparing) word(key) else null
            val head = listOf(Cell(word("energy"), was("previous_energy"))) + if (table.costs) listOf(Cell(word("cost"), was("previous_cost"))) else emptyList()
            val body = table.rows.map { it to cells(it, table) }
            // The compared words in the header wrap, so only their longest one counts.
            val own = head.indices.map { i ->
                val h = head[i]
                val words = h.compared?.split(' ')?.maxOf { measureWidth(it, small, false, 0f) } ?: 0f
                val all = body.maxOfOrNull { (row, cells) -> max(measureWidth(cells[i].text, size, row.total, BODY), cells[i].compared?.let { measureWidth(it, small, row.total, BODY) } ?: 0f) } ?: 0f
                maxOf(measureWidth(h.text, size, true, HEAD), words, all) + 2 * SIDE * ctx.dp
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

        fun repaintColors(swatches: Boolean, primary: Int, secondary: Int, divider: Int, totalDivider: Int) {
            for (i in 0 until childCount) {
                (getChildAt(i) as? Row)?.repaint(swatches, primary, secondary, divider, totalDivider)
            }
        }

        private fun row(r: EnergySourcesTable.Row?, label: String, cells: List<Cell>, widths: List<Int>, bullets: Int, last: Boolean, first: Boolean): View {
            val bold = r == null || r.total
            val spacing = if (r == null) HEAD else BODY
            val minCss = if (first) 56f else 52f
            return Row(minCss, over = r?.total == true, under = !last).apply {
                minimumHeight = ctx.px(minCss)
                addView(FrameLayout(ctx.context).apply {
                    val ec = r?.color ?: return@apply
                    val color = hostPalette.colorOf(ec)
                    val bg = GradientDrawable().apply { setColor(EnergyChart.see(color, 0x7F)); setStroke(line, color); cornerRadius = 4f * ctx.dp }
                    val swatch = View(ctx.context).apply { background = bg }
                    bindSwatch(ec, bg, swatch, color)
                    addView(swatch, FrameLayout.LayoutParams(ctx.px(BULLET) + 2 * line, ctx.px(16f) + 2 * line, Gravity.RIGHT or Gravity.CENTER_VERTICAL).apply { if (pageRtl(this@Rows)) gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL })
                }, LayoutParams(bullets, MATCH_PARENT))
                addView(text(label, size, bold, spacing, drawnPrimary).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(ctx.px(SIDE), 0, ctx.px(SIDE), 0)
                    gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
                }, LayoutParams(0, WRAP_CONTENT, 1f))
                val end = if (pageRtl(this)) Gravity.LEFT else Gravity.RIGHT
                for ((i, c) in cells.withIndex()) addView(LinearLayout(ctx.context).apply {
                    orientation = VERTICAL
                    clipChildren = false
                    val side = ctx.px(SIDE)
                    val rtl = end == Gravity.LEFT
                    // A number may be a fraction of a px wider than its cell's whole ones: it has the side before it too.
                    setPadding(if (rtl) side else 0, 0, if (rtl) 0 else side, 0)
                    addView(text(c.text, size, bold, spacing, drawnPrimary).apply { maxLines = 1; gravity = end }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                    c.compared?.let {
                        addView(text(it, small, r != null && bold, spacing, drawnSecondary).apply { cssWrap(); gravity = end },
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

    private val size get() = ctx.pageSize(PageSize.M)
    private val small get() = ctx.pageSize(PageSize.S)

    /** Key for reused column-measuring probes: each combination keeps its own size, weight and letter spacing. */
    private data class MeasureKey(val sizeCss: Float, val bold: Boolean, val spacing: Float)

    /** What a number's cell says, over what it was in the compared period. */
    private class Cell(val text: String, val compared: String?)

    /** A text's own width, px. The marks that give it its direction have none, but Android gives each the letter spacing. */
    private fun TextView.measure(): Float = CssFlex.width(this, text.filter { it != '\u200E' && it != '\u200F' })

    private fun text(words: String, sizeCss: Float, bold: Boolean, spacing: Float, color: Int = ctx.primaryInk): TextView =
        cssText(ctx, sizeCss, color, if (bold) Inter.MEDIUM else Inter.REGULAR).apply {
            (this as? GeckoCutText)?.pageParagraph = !words.startsWith(LRM)
            text = words
            setCssLetterSpacing(spacing * size / sizeCss)
            lineBox(ctx, this, sizeCss, 1.6f, gecko = true)
        }

    /** A row between its lines: one under it, and one over it too for a total. */
    @SuppressLint("ViewConstructor")
    private inner class Row(private val minCss: Float, private val over: Boolean, private val under: Boolean) :
        MirrorLinearLayout(ctx.context), ExactHeight {
        private val rule = Paint().apply { color = drawnDivider }
        private val topRule = Paint().apply { color = drawnTotalDivider }
        private var swatchColor: EnergyColor? = null
        private var swatchBg: GradientDrawable? = null
        private var swatchView: View? = null
        private var swatchArgb = 0

        fun bindSwatch(ec: EnergyColor, bg: GradientDrawable, view: View, argb: Int) {
            swatchColor = ec
            swatchBg = bg
            swatchView = view
            swatchArgb = argb
        }

        fun repaint(swatches: Boolean, primary: Int, secondary: Int, divider: Int, totalDivider: Int) {
            if (swatches) {
                val ec = swatchColor
                val bg = swatchBg
                if (ec != null && bg != null) {
                    val next = hostPalette.colorOf(ec)
                    if (next != swatchArgb) {
                        swatchArgb = next
                        bg.setColor(EnergyChart.see(next, 0x7F))
                        bg.setStroke(line, next)
                        swatchView?.invalidate()
                    }
                }
            }
            (getChildAt(1) as? TextView)?.let { if (it.currentTextColor != primary) it.setTextColor(primary) }
            for (i in 2 until childCount) {
                val cell = getChildAt(i) as? ViewGroup ?: continue
                (cell.getChildAt(0) as? TextView)?.let { if (it.currentTextColor != primary) it.setTextColor(primary) }
                if (cell.childCount > 1) {
                    (cell.getChildAt(1) as? TextView)?.let { if (it.currentTextColor != secondary) it.setTextColor(secondary) }
                }
            }
            if (rule.color != divider || topRule.color != totalDivider) {
                rule.color = divider
                topRule.color = totalDivider
                invalidate()
            }
        }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            setPadding(0, if (over) line else 0, 0, if (under) line else 0)
        }

        override val exactHeightPx: Float
            get() {
                var h = minCss * ctx.dp
                val pad = (paddingTop + paddingBottom).toFloat()
                for (i in 1 until childCount) {
                    val c = getChildAt(i)
                    val cellH = when (c) {
                        is TextView -> max(1, c.lineCount) * 1.6f * c.textSize
                        is ViewGroup -> (0 until c.childCount).sumOf { k ->
                            val tv = c.getChildAt(k) as TextView
                            (max(1, tv.lineCount) * 1.6f * tv.textSize).toDouble()
                        }.toFloat()
                        else -> c.measuredHeight.toFloat()
                    }
                    h = max(h, cellH + pad)
                }
                return h
            }

        /** Shifts numeric text horizontally from where its exact width puts it. Vertical baselines settle in [placeContent]. */
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            if (!pageRtl(this)) for (i in 2 until childCount) {
                val at = getChildAt(i) as? ViewGroup ?: continue
                for (k in 0 until at.childCount) (at.getChildAt(k) as TextView).let { it.translationX = floor(CssFlex.width(it)) - CssFlex.width(it) }
            }
        }

        /** Centers the swatch and every cell's text baselines from this row's exact top and height, as GeckoView does. */
        fun placeContent(frac: Float, exactH: Float) {
            if (height == 0) return
            val dp = ctx.dp
            val topAu = GeckoSnap.au(frac + paddingTop, dp)
            val boxAu = GeckoSnap.au(exactH - paddingTop - paddingBottom, dp)
            (getChildAt(0) as? ViewGroup)?.takeIf { it.childCount == 1 }?.let { frame ->
                val swatch = frame.getChildAt(0)
                val dy = GeckoSnap.centeredTop(topAu, boxAu, swatch.height, dp) - (frame.top + swatch.top)
                if (dy != 0) swatch.offsetTopAndBottom(dy)
            }
            (getChildAt(1) as? TextView)?.let { label ->
                label.baselineAt(GeckoSnap.centeredBaseline(topAu, boxAu, GeckoSnap.lineAu(label.paint, dp), label.paint, dp))
            }
            for (i in 2 until childCount) {
                val cell = getChildAt(i) as? ViewGroup ?: continue
                if (cell.childCount == 1) {
                    val t0 = cell.getChildAt(0) as TextView
                    val baseline = GeckoSnap.centeredBaseline(topAu, boxAu, GeckoSnap.lineAu(t0.paint, dp), t0.paint, dp)
                    val dy = baseline - (cell.top + t0.top + t0.drawnBaseline)
                    if (dy != 0) cell.offsetTopAndBottom(dy)
                } else if (cell.childCount >= 2) {
                    val t0 = cell.getChildAt(0) as TextView
                    val t1 = cell.getChildAt(1) as TextView
                    val line0Au = GeckoSnap.lineAu(t0.paint, dp)
                    val line1Au = GeckoSnap.lineAu(t1.paint, dp)
                    val blockAu = line0Au + max(1, t1.lineCount) * line1Au
                    val blockTopAu = topAu + (boxAu - blockAu) / 2
                    val b0 = GeckoSnap.snap(blockTopAu + GeckoSnap.baselineInLine(t0.paint, line0Au, dp), dp)
                    val b1 = GeckoSnap.snap(blockTopAu + line0Au + GeckoSnap.baselineInLine(t1.paint, line1Au, dp), dp)
                    val cellDy = b0 - (cell.top + t0.top + t0.drawnBaseline)
                    if (cellDy != 0) cell.offsetTopAndBottom(cellDy)
                    val t1Dy = b1 - (cell.top + t1.top + t1.drawnBaseline)
                    if (t1Dy != 0) t1.offsetTopAndBottom(t1Dy)
                }
            }
        }

        override fun dispatchDraw(canvas: Canvas) {
            if (over) canvas.drawRect(0f, 0f, width.toFloat(), line.toFloat(), topRule)
            if (under) canvas.drawRect(0f, (height - line).toFloat(), width.toFloat(), height.toFloat(), rule)
            super.dispatchDraw(canvas)
        }
    }

    private companion object {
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
    build = { EnergySourcesTableCardView(ctx, card, hostContext) },
    masonry = MasonrySize.Static { 3 },
)
