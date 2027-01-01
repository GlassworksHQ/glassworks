/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.ui.Inter
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * mini-graph-card 0.13.0's boxes (`src/style.js`) in CSS px, measured in Home Assistant's frontend
 * (`tools/vitro-parity/debug/mini-graph-probe.mjs`, docs/research/vitro-mini-graph.md): `ha-card`'s 16 px top padding,
 * then each `ha-card > div` with 16 px sides and a 16 px bottom (none on the last), the graph (`order: 10`) last with
 * its legend (`order: -1`) above it. Every box sits at its fractional CSS position, snapped to the nearest device px.
 */
internal class MiniGraphLayout(private val ctx: VitroCardContext, private val mg: MiniGraphConfig) : ViewGroup(ctx.context) {
    class Header(val name: TextView?, val icon: MdiIconView?)
    /** Its [under] is the touched interval's times, or null in a secondary state (`renderStateTime`, `main.js:315-327`). */
    class StateRow(val indicator: Dot?, val value: TextView, val uom: TextView, val under: TextView? = null, /** All of its box, for a tap. */ val hit: View? = null)
    class LegendItem(val dot: Dot, val text: TextView) {
        var index = 0
        val hit = View(text.context)
    }
    class InfoItem(val type: TextView, val value: TextView, val time: TextView)

    var header: Header? = null
    var primary: StateRow? = null

    /** The other entities' states (`.states--secondary`): one as large as the first, several small and under each other. */
    var secondary: List<StateRow> = emptyList()
    var legend: List<LegendItem> = emptyList()
        set(v) { field = v; v.forEach { addView(it.hit); addView(it.dot); addView(it.text) }; requestLayout() }
    var info: List<InfoItem> = emptyList()
        set(v) {
            field.forEach { removeView(it.type); removeView(it.value); removeView(it.time) }
            field = v
            v.forEach { addView(it.type); addView(it.value); addView(it.time) }
            requestLayout()
        }
    lateinit var chart: MiniGraphChart

    /**
     * In place of the graph, its legend and its labels when Home Assistant has no history for an entity: the card waits for
     * it with its spinner (`renderGraph`, `main.js:329-354`), 28 px with 4 around it (`style.js:73-75`).
     */
    var spinner: View? = null
        set(v) {
            if (field === v) return
            field?.let(::removeView)
            field = v
            v?.let(::addView)
            val shown = if (v == null) VISIBLE else GONE
            chart.visibility = shown
            for (l in listOfNotNull(labels, labelsSecondary)) l.visibility = shown
            legend.forEach { it.hit.visibility = shown; it.dot.visibility = shown; it.text.visibility = shown }
            requestLayout()
        }
    var labels: Labels? = null
        set(v) { field = v; requestLayout() }
    var labelsSecondary: Labels? = null
        set(v) { field = v; requestLayout() }

    private val dp = ctx.dp
    // Only the outside padding disappears in a group. The 16px gaps between rows remain (style.js:49-61).
    private val inset = if (mg.group) 0f else 16f
    private val fs = mg.fontSize.toFloat()
    private val fh = mg.fontSizeHeader.toFloat()

    /** A small state's line box: 1.2em of its 2.4em, at .6. */
    private val smallRow = 2.88f * SMALL * fs

    /** Line heights by view, for [lineBoxOf]: each text is one CSS line box of its `line-height`. */
    private val lineHeights = HashMap<TextView, Pair<Float, Float>>()

    fun text(size: Float, color: Int, weight: Int, lineHeight: Float, cut: Boolean = false): TextView =
        cssText(ctx, size, color, weight).apply {
            maxLines = 1
            (this as? GeckoCutText)?.pageParagraph = true
            if (cut) {
                ellipsize = TextUtils.TruncateAt.END
                // `white-space: nowrap`: cut between any two letters, where Android would first break the line at a word.
                setHorizontallyScrolling(true)
            }
            lineHeights[this] = size to lineHeight
        }

    /** A text in the header's own font, only read for its metrics: the icon's line is made of them. */
    private val headerFont by lazy(LazyThreadSafetyMode.NONE) {
        // Upstream's size is a plain `font-size` in px, whatever the theme's font scale.
        cssText(ctx, fh / ctx.theme.fontScale, 0)
    }

    /**
     * A right-to-left page's card runs from the right: every box is placed from its inline start and [place] turns it over.
     * The stylesheet's margins are physical, though (`margin-right: .25rem`, `margin-left: 1.4em`), and stay on their side.
     */
    private var rtl = false
    private var cardCss = 0f

    /** Texts that wrap ([infoItem]'s): their lines stack, each one CSS line box. */
    private val wrapping = HashSet<TextView>()

    /** Makes [tv]'s current text one CSS line box (`lineBox`), or a stack of them for a wrapping text, after each new text. */
    fun lineBoxOf(tv: TextView) {
        val (size, lh) = lineHeights[tv] ?: return
        lineBox(ctx, tv, size, lh, cumulative = tv in wrapping)
    }

    fun addAll() {
        header?.let { h -> h.name?.let(::addView); h.icon?.let(::addView) }
        for (row in listOfNotNull(primary) + secondary) {
            row.indicator?.let(::addView)
            addView(row.value)
            addView(row.uom)
            row.under?.let(::addView)
            row.hit?.let(::addView)
        }
        addView(chart)
        // The labels sit over the graph (`position: absolute`, style.js:322-334).
        labels?.let(::addView)
        labelsSecondary?.let(::addView)
    }

    /** `.graph__legend__item`: its 10 px dot and its name at .75 (`style.js:349-363`). */
    fun legendItem(size: Float, color: Int): LegendItem =
        LegendItem(Dot(context), text(size, color, Inter.REGULAR, 1.6f, cut = true).apply { alpha = 0.75f })

    /** `.info__item`: the type (500, .9, capitalized), the value and the time (.75) (`style.js:368-389`). */
    fun infoItem(size: Float, color: Int): InfoItem = InfoItem(
        wraps(text(size, color, Inter.MEDIUM, 1.6f).apply { alpha = 0.9f }),
        wraps(text(size, color, Inter.REGULAR, 1.6f).apply { alpha = 0.75f }),
        wraps(text(size, color, Inter.REGULAR, 1.6f).apply { alpha = 0.75f }),
    )

    /** A `white-space: normal` text: its lines break between words when its item is narrower than the text. */
    private fun wraps(tv: TextView): TextView = tv.apply {
        maxLines = Int.MAX_VALUE
        ellipsize = null
        cssWrap()
        wrapping += this
    }

    private fun px(css: Float): Int = (css * dp).roundToInt()

    private fun measureText(tv: TextView, maxCss: Float) {
        tv.measure(MeasureSpec.makeMeasureSpec(px(maxCss).coerceAtLeast(0), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
    }

    private fun widthCss(v: View): Float = v.measuredWidth / dp

    /** Each child's box, CSS px from the card's padding box, set by [onMeasure] and placed by [onLayout]. */
    private val boxes = HashMap<View, RectF>()

    /** [v]'s box in CSS px from the card's padding box, as the last measure placed it (tests). */
    internal fun cssBox(v: View): RectF? = boxes[v]

    /** Where a text's baseline falls, device px from the card's padding box, unrounded, for one GeckoView puts a px from its box's. */
    private val baselines = HashMap<View, Float>()

    /** [tv]'s baseline in GeckoView with its line box of [lineHeight] from [topPx], unrounded, device px. */
    private fun baselineFrom(tv: TextView, topPx: Float, lineHeight: Float): Float {
        val fm = tv.paint.fontMetrics
        return topPx + CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, tv.textSize, lineHeight * tv.textSize)
    }

    private fun place(v: View, x: Float, y: Float, w: Float = widthCss(v), h: Float = v.measuredHeight / dp) {
        val left = if (rtl) cardCss - x - w else x
        boxes.getOrPut(v) { RectF() }.set(left, y, left + w, y + h)
    }

    /** The graph fills the card to its bottom edge, in one laid out [extra] px taller than it measured too ([reachDown]). */
    fun graphReachesDown(extra: Int) {
        if (extra <= 0 || spinner != null) return
        layout(left, top, right, bottom + extra)
        chart.reachDown(extra)
        // Their columns end where the graph does (`top: 0; bottom: 0`, style.js:322-334), the lower label at its foot.
        for (l in listOfNotNull(labels, labelsSecondary)) if (l.parent === this) l.layout(l.left, l.top, l.right, l.bottom + extra)
    }

    /** Whether ([x], [y]), px in the card, is on the graph or a legend item. */
    fun showsByTouch(x: Float, y: Float): Boolean {
        fun on(v: View) = v.visibility == VISIBLE && x >= left + v.left && x < left + v.right && y >= top + v.top && y < top + v.bottom
        return on(chart) || legend.any { on(it.hit) }
    }

    /** Everything over the graph, CSS px, as the last measure placed it. */
    private var rowsCss = 0f

    /** The card's content in a cell [widthPx] wide, before rounding. */
    fun exactHeightPx(widthPx: Float): Float = rowsCss * dp + if (spinner == null) chart.exactHeightFor(widthPx) else (SPINNER + 8f) * dp

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wPx = MeasureSpec.getSize(widthMeasureSpec)
        val w = wPx / dp
        rtl = pageRtl(this)
        cardCss = w
        var y = inset
        header?.let { h -> y += measureHeader(h, w, y) + 16f }
        primary?.let { p ->
            // `.states`: the state's line box is the value's 1.2em of 2.4em (style.js:197-202).
            val rowH = 2.88f * fs
            val indicator = if (p.indicator != null && p.indicator.visibility != GONE) 10f else 0f
            val stateW = measureStates(p, secondary, indicator, y, w, rowH)
            p.under?.takeIf { it.visibility != GONE }?.let { t ->
                // `bottom: -1.1rem; left: 0` of the state's box, on one line of its .95rem; the page's rem is 14 px.
                natural(t)
                val lh = 1.6f * UNDER
                val top = y + rowH + 1.1f * 14f - lh
                // From the state's left edge on either page, so a long one runs out of a right-to-left card.
                place(t, if (rtl) inset + stateW - widthCss(t) else inset, top)
                baselines[t] = baselineFrom(t, top * dp, 1.6f)
            }
            y += max(rowH, secondary.size * smallRow + (secondary.size - 1) * SMALL_GAP) + 16f
        }
        if (info.isNotEmpty()) y += measureInfo(w, y)
        spinner?.let { s ->
            val px = px(SPINNER)
            s.measure(MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY))
            rowsCss = y
            place(s, (w - SPINNER) / 2, y + 4f, SPINNER, SPINNER)
            setMeasuredDimension(wPx, exactHeightPx(wPx.toFloat()).roundToInt())
            return
        }
        if (legend.isNotEmpty()) y += measureLegend(w, y)
        chart.measure(MeasureSpec.makeMeasureSpec(wPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val chartH = chart.measuredHeight / dp
        rowsCss = y
        place(chart, 0f, y, w, chartH)
        labels?.let { measureLabels(it, y, chartH, w, right = false) }
        labelsSecondary?.let { measureLabels(it, y, chartH, w, right = true) }
        y += chartH
        // The rows and the graph rounded together: each rounded alone makes a 150 px card a px taller than the page's.
        setMeasuredDimension(wPx, exactHeightPx(wPx.toFloat()).roundToInt())
    }

    /**
     * `.header` (`style.js:73-111`): the name (1.2em, line box 1.4em, centered) and the icon, whose box is
     * `flex: 0 0 1.7em` (at least its 24 px glyph) and whose glyph sits in a line box of the header's font,
     * `vertical-align: middle` (ha-svg-icon). With the name hidden the icon is the only item, at the start.
     */
    private fun measureHeader(h: Header, w: Float, y: Float): Float {
        val nameH = 1.68f * fh
        // The icon's line: the header's own 1.6 line, and the 24 px glyph's middle half an x-height over its baseline.
        val fm = headerFont.paint.fontMetrics
        val lineAbove = max(CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, headerFont.textSize, 1.6f * headerFont.textSize), 12f * dp + xHeightPx(headerFont) / 2f) / dp
        val iconAbove = 12f + xHeightPx(headerFont) / 2f / dp
        val lineH = iconLinePx(headerFont, 1.6f * headerFont.textSize, 24f * dp) / dp
        val rowH = max(if (h.name != null) nameH else 0f, if (h.icon != null) lineH else 0f)
        val iconBox = max(24f, 1.7f * fh)
        h.name?.let { n ->
            measureText(n, w - 2 * inset - (if (h.icon != null) iconBox else 0f))
            place(n, inset, y + (rowH - nameH) / 2)
        }
        h.icon?.let { ic ->
            ic.measure(MeasureSpec.makeMeasureSpec(px(24f), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(px(24f), MeasureSpec.EXACTLY))
            val boxX = if (h.name != null) w - inset - iconBox else inset
            place(ic, boxX + (iconBox - 24f) / 2, y + lineAbove - iconAbove, 24f, 24f)
        }
        return rowH
    }

    /** [tv]'s max-content width, CSS px: its text on one line. */
    private fun natural(tv: TextView): Float {
        tv.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        return widthCss(tv)
    }

    /**
     * Measures [tv] for a box from [xCss] [widthCss] wide, its width taken between its two edges snapped to device px
     * ([snappedPx]), as a browser snaps a box's edges: rounding the width alone puts two boxes that touch in CSS a px
     * into each other (the extrema at 150 px on CI's fonts, #1580).
     */
    private fun measureExactly(tv: TextView, xCss: Float, widthCss: Float) {
        tv.measure(MeasureSpec.makeMeasureSpec(snappedPx(xCss, widthCss, dp).coerceAtLeast(0), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
    }

    /**
     * `.states` (`style.js:115-158`), a flex row with `justify-content: space-between`: the primary `.state` at the start
     * and the secondary ones (`.states--secondary`, `margin-left: 1.4em`) at the end, each its max-content wide (the
     * indicator, the value, `.25rem` and the unit). When they don't fit, both shrink in proportion to that width (both
     * have `min-width: 0`), as a 150 px card shows them; the primary alone is at most the row wide (`max-width: 100%`).
     *
     * One secondary state is as large as the first (`:only-child`). Several are `.state--small`: .6 of it, a column with
     * `.6rem` between them, each ending at the row's end, and their dots 1.6em left of them, on either page.
     */
    private fun measureStates(p: StateRow, s: List<StateRow>, indicator: Float, y: Float, w: Float, rowH: Float): Float {
        val avail = w - 2 * inset
        val pv = natural(p.value)
        val pu = natural(p.uom)
        val pBasis = indicator + pv + 3.5f + pu
        var pw = pBasis
        if (s.isEmpty()) {
            pw = minOf(pBasis, avail)
        } else {
            val values = s.map { natural(it.value) }
            val basis = s.mapIndexed { k, row -> values[k] + 3.5f + natural(row.uom) }
            val sBasis = basis.max()
            var sw = sBasis
            val over = pBasis + 1.4f * fs + sBasis - avail
            if (over > 0 && pBasis + sBasis > 0) {
                pw = pBasis - over * pBasis / (pBasis + sBasis)
                sw = sBasis - over * sBasis / (pBasis + sBasis)
            }
            sw = sw.coerceAtLeast(0f)
            val end = w - inset - (if (rtl) 1.4f * fs else 0f)
            s.forEachIndexed { k, row ->
                val own = minOf(basis[k], sw)
                val small = s.size > 1
                val h = if (small) smallRow else rowH
                val top = y + k * (h + SMALL_GAP)
                layoutState(row, end - own, top, own, 0f, values[k], h, if (small) SMALL else 1f)
                var left = end - own
                var right = end
                row.indicator?.takeIf { small && it.visibility != GONE }?.let { dot ->
                    val size = SMALL * fs
                    val x = if (rtl) right + 1.6f * size - size else left - 1.6f * size
                    measureBox(dot, size, size)
                    place(dot, x, top + (h - size) / 2, size, size)
                    left = minOf(left, x)
                    right = max(right, x + size)
                }
                row.hit?.let { measureBox(it, right - left, h); place(it, left, top, right - left, h) }
            }
        }
        return pw.coerceAtLeast(0f).also { layoutState(p, inset, y, it, indicator, pv, rowH) }
    }

    /**
     * One `.state` [width] wide (`style.js:162-216`): its value keeps its own width while it fits (`flex: 0 1 auto`,
     * ellipsized past it) and the unit (`flex: 1`, a basis of 0) takes what's left after `.25rem`, cut where it doesn't
     * fit, on the line box's bottom at .6. The indicator dot (`style.js:169-172`) leads it, centered: an item of the row too,
     * it gives way with the value (`flex-shrink: 1`), each by its share of their width. [scale] is a small state's `.6em`.
     */
    private fun layoutState(row: StateRow, x: Float, y: Float, width: Float, indicatorNatural: Float, valueNatural: Float, rowH: Float, scale: Float = 1f) {
        val items = indicatorNatural + valueNatural
        val fit = if (items > 0f) ((width - 3.5f) / items).coerceIn(0f, 1f) else 1f
        val indicator = indicatorNatural * fit
        val vw = valueNatural * fit
        val uw = (width - indicator - vw - 3.5f).coerceAtLeast(0f)
        if (indicator > 0f) row.indicator?.let { measureBox(it, indicator, 10f); place(it, x, y + (rowH - 10f) / 2, indicator, 10f) }
        measureExactly(row.value, x + indicator, vw)
        measureExactly(row.uom, x + indicator + vw + 3.5f, uw)
        // Its .25rem is on its right: between it and the card's edge in a right-to-left page.
        place(row.value, x + indicator + (if (rtl) 3.5f else 0f), y, vw)
        // The grouped graph's state sits directly under the header. Blink splits its line in whole CSS px
        // before scaling (31 px above the baseline at the default size). At 420 dpi splitting after costs 2 px.
        baselines[row.value] = if (mg.group) {
            val fm = row.value.paint.fontMetrics
            y * dp + CssLineBoxSpan.above(-fm.ascent, fm.descent, 1.2f * row.value.textSize, dp)
        } else baselineFrom(row.value, y * dp, 1.2f)
        place(row.uom, x + indicator + vw + 3.5f, y + rowH - 2.24f * scale * fs, uw)
        baselines[row.uom] = baselineFrom(row.uom, (y + rowH - 2.24f * scale * fs) * dp, 1.6f)
    }

    private fun measureBox(v: View, wCss: Float, hCss: Float) =
        v.measure(MeasureSpec.makeMeasureSpec(px(wCss), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(px(hCss), MeasureSpec.EXACTLY))

    /**
     * `.info` (`style.js:364-389`): its items spread with `space-between`, the first to the left, the last to the right
     * and a middle one centered on its own lines, with no bottom padding as the card's last `div`. Each item
     * (`flex: 0 1 auto`, `min-width: auto`) is as wide as its widest line, and when they don't fit they shrink in
     * proportion to that, down to their longest word (CSS's flexible-length resolution), their lines wrapping: a 150 px
     * card shows "19.98" over "°C".
     */
    private fun measureInfo(w: Float, y: Float): Float {
        val avail = w - 2 * inset
        val n = info.size
        val basis = FloatArray(n)
        val minContent = FloatArray(n)
        info.forEachIndexed { k, it ->
            for (t in listOf(it.type, it.value, it.time)) {
                basis[k] = max(basis[k], natural(t))
                for (word in t.text.toString().split(' ')) minContent[k] = max(minContent[k], t.paint.measureText(word) / dp)
            }
        }
        val width = basis.copyOf()
        if (basis.sum() > avail) {
            // Shrink by basis-weighted shares; an item that would go under its min-content freezes there, and the rest
            // share the overflow again.
            val frozen = BooleanArray(n)
            while (true) {
                val fixed = (0 until n).filter { frozen[it] }.sumOf { width[it].toDouble() }.toFloat()
                val open = (0 until n).filter { !frozen[it] }
                val openBasis = open.sumOf { basis[it].toDouble() }.toFloat()
                if (open.isEmpty() || openBasis <= 0f) break
                val over = fixed + openBasis - avail
                var changed = false
                for (k in open) {
                    width[k] = basis[k] - over * basis[k] / openBasis
                    if (width[k] < minContent[k]) {
                        width[k] = minContent[k]
                        frozen[k] = true
                        changed = true
                    }
                }
                if (!changed) break
            }
        }
        val gap = if (n > 1) ((avail - width.sum()) / (n - 1)).coerceAtLeast(0f) else 0f
        var x = inset
        var height = 0f
        info.forEachIndexed { k, it ->
            val first = k == 0
            val last = k == n - 1 && !first
            var ty = y
            for (t in listOf(it.type, it.value, it.time)) {
                measureExactly(t, x, width[k])
                // The first item's lines start at its left and the last one's end at its right (`text-align`), on either page;
                // a text that doesn't fill its item hugs the item's inline start or end (`align-items`).
                val hugs = rtl && t.lineCount <= 1
                (t as? GeckoCutText)?.centreExactly = !first && !last
                t.gravity = if (!first && !last) Gravity.CENTER_HORIZONTAL else if (first != hugs) Gravity.LEFT else Gravity.RIGHT
                // Each line is one 1.6em line box, stacked unrounded as the page stacks them (not each view's rounded
                // height, which drifts a device px down three rows); an empty span has no line (the average's time).
                val h = if (t.text.isEmpty()) 0f else t.lineCount.coerceAtLeast(1) * 1.6f * fs
                place(t, x, ty, width[k], h)
                ty += h
            }
            height = max(height, ty - y)
            x += width[k] + gap
        }
        return height
    }
    /**
     * `.graph__legend` (`style.js:45-48`, `342-363`): rows of items spread `space-evenly`, each a 10 px dot and its
     * name, `.4em` around each item, 8 px under the last row.
     */
    private fun measureLegend(w: Float, y: Float): Float {
        val m = 0.4f * fs
        val lh = 1.6f * fs
        val avail = w - 2 * inset
        val itemH = max(lh, 10f)
        val outer = FloatArray(legend.size)
        legend.forEachIndexed { k, it ->
            it.dot.measure(MeasureSpec.makeMeasureSpec(px(10f), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(px(10f), MeasureSpec.EXACTLY))
            measureText(it.text, avail - 2 * m - 10f - m)
            outer[k] = m + 10f + m + widthCss(it.text) + m
        }
        var rowY = y
        var k = 0
        while (k < legend.size) {
            var end = k
            var sum = 0f
            while (end < legend.size && (end == k || sum + outer[end] <= avail)) { sum += outer[end]; end++ }
            val gap = ((avail - sum) / (end - k + 1)).coerceAtLeast(0f)
            var x = inset + gap
            for (i in k until end) {
                val it = legend[i]
                val itemW = outer[i] - 2 * m
                measureBox(it.hit, itemW, itemH)
                place(it.hit, x + m, rowY + m, itemW, itemH)
                place(it.dot, x + m, rowY + m + (itemH - 10f) / 2, 10f, 10f)
                // Its gap to the dot is on its left, so past it in a right-to-left page.
                place(it.text, x + m + 10f + (if (rtl) 0f else m), rowY + m + (itemH - lh) / 2)
                x += outer[i] + gap
            }
            rowY += itemH + 2 * m
            k = end
        }
        return rowY - y + 8f
    }

    /** `.graph__labels` (`style.js:317-341`): `.6em` in, the max at the top and the min at the bottom. */
    private fun measureLabels(l: Labels, y: Float, h: Float, w: Float, right: Boolean) {
        l.chartHeightPx = px(h)
        l.chartTop = y * dp - px(y)
        l.chartExactPx = chart.exactHeightFor(w * dp)
        l.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val lw = l.measuredWidth / dp
        // Both columns are on the right in a right-to-left page, the primary one its margin of 10 px in.
        place(l, if (rtl) (if (right) 0f else 10f) else if (right) w - lw else 0f, y, lw, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for ((v, box) in boxes) {
            if (v.parent !== this || v.visibility == GONE) continue
            val x = px(box.left)
            val y = baselines[v]?.let { it.roundToInt() - v.baseline } ?: px(box.top)
            v.layout(x, y, x + v.measuredWidth, y + if (v is Labels) px(box.height()) else v.measuredHeight)
        }
    }

    internal companion object {
        /** `ha-spinner size="small"`, CSS px. */
        const val SPINNER = 28f

        /** `.state__time`'s `.95rem`, CSS px. */
        const val UNDER = 0.95f * 14f

        /** `.state--small`'s font size, .6 of the card's, and the `.6rem` under each, CSS px. */
        const val SMALL = 0.6f
        private const val SMALL_GAP = 0.6f * 14f

        /**
         * A box's width in device px between its edges snapped to the px grid: `round((x + w) * dp) - round(x * dp)`. The
         * box laid out at `round(x * dp)` then ends where the next box, starting at `x + w`, begins.
         */
        fun snappedPx(xCss: Float, widthCss: Float, dp: Float): Int = ((xCss + widthCss) * dp).roundToInt() - (xCss * dp).roundToInt()
    }

    /** `.graph__container`'s 10 px dot of a color: the legend's and a state's indicator (`style.js:169-172`, `360-363`). */
    class Dot(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var color: Int = 0
            set(v) { if (field != v) { field = v; paint.color = v; invalidate() } }

        override fun onDraw(canvas: Canvas) {
            val r = width / 2f
            // Squeezed beside a long value it's an ellipse (`border-radius: 100%`).
            if (width == height) canvas.drawCircle(r, r, r, paint) else canvas.drawOval(0f, 0f, width.toFloat(), height.toFloat(), paint)
        }
    }

    /**
     * One axis' bound labels (`renderLabels`, `main.js:602-620`): the max and the min in `.graph__labels > span` chips,
     * `calc(.15em + 8.5px)` text, `.2em .6em` padding, a 1em radius on the page's background with its shadow, all at .75.
     */
    inner class Labels(colors: Int, private val size: Float) : ViewGroup(ctx.context) {
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors
            setShadowLayer(1.5f * dp, 0f, 1f * dp, 0x3D000000)
        }
        private val top = text(size, ctx.theme.primaryTextColor, Inter.REGULAR, 1.6f)
        private val bottom = text(size, ctx.theme.primaryTextColor, Inter.REGULAR, 1.6f)
        var chartHeightPx = 0

        /** How far the graph's exact top is from this view's, and its exact height, device px: the texts fall by them. */
        var chartTop = 0f
        var chartExactPx = 0f
        private val chipTops = FloatArray(2)
        val hasValues: Boolean get() = top.text.isNotEmpty()
        private val rect = RectF()

        init {
            alpha = 0.75f
            setWillNotDraw(false)
            addView(top)
            addView(bottom)
        }

        fun set(maxText: String, minText: String) {
            for ((tv, s) in listOf(top to maxText, bottom to minText)) {
                if (tv.tag == s) continue
                tv.tag = s
                tv.text = s
                lineBoxOf(tv)
            }
            requestLayout()
        }

        private fun chipW(tv: TextView) = tv.measuredWidth + 2 * (0.6f * size * dp).roundToInt()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            for (tv in listOf(top, bottom)) tv.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val pad = (0.6f * size * dp).roundToInt()
            setMeasuredDimension(kotlin.math.max(chipW(top), chipW(bottom)) + 2 * pad, chartHeightPx)
        }

        /** `align-items`: the primary column's start or the secondary's end, on the right. */
        private val right: Boolean get() = (this === labelsSecondary) != rtl

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            // `justify-content: space-between` in a column as tall as the graph (`top: 0; bottom: 0`, style.js:322-334):
            // the min at the bottom, unless the two chips don't fit (a graph 150 px wide is ~30 px tall), when there's
            // no space to share and the column packs from the top. The min then hangs below the graph, where ha-card's
            // `overflow: hidden` cuts it off, as this view's bounds do.
            // Each chip and each text's place is rounded once, from the graph's exact edges.
            val line = 1.6f * top.textSize
            val chipPx = line + 0.4f * size * dp
            val inset = 0.6f * size * dp
            val foot = chartExactPx + (b - t) - chartHeightPx
            chipTops[0] = chartTop + inset
            chipTops[1] = chartTop + kotlin.math.max(inset + chipPx, foot - inset - chipPx)
            for ((i, tv) in listOf(top, bottom).withIndex()) {
                val exact = if (right) w - 2 * inset - CssFlex.width(tv) else 2 * inset
                val x = exact.roundToInt()
                val y = baselineFrom(tv, chipTops[i] + 0.2f * size * dp, 1.6f).roundToInt() - tv.baseline
                tv.layout(x, y, x + tv.measuredWidth, y + tv.measuredHeight)
                // Its glyphs fall on quarters of a px from where it starts.
                tv.translationX = exact - x
            }
        }

        override fun dispatchDraw(canvas: Canvas) {
            // No chips until the bounds are known: the card draws its spinner, not the labels, before its history.
            if (!hasValues) return
            val r = size * dp
            val pad = 0.6f * size * dp
            chip(canvas, top, chipTops[0], pad, r)
            chip(canvas, bottom, chipTops[1], pad, r)
            super.dispatchDraw(canvas)
        }

        /** A text's chip, its box's edges snapped to device px as GeckoView snaps a background's. */
        private fun chip(canvas: Canvas, tv: TextView, chipTop: Float, pad: Float, r: Float) {
            fun snap(v: Float) = v.roundToInt().toFloat()
            val w = CssFlex.width(tv) + 2 * pad
            val x = if (right) width - pad - w else pad
            rect.set(snap(x), snap(chipTop), snap(x + w), snap(chipTop + 1.6f * tv.textSize + 0.4f * size * dp))
            canvas.drawRoundRect(rect, r, r, bg)
        }
    }
}
