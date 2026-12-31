/* SPDX-License-Identifier: MIT
 *
 * Ported from button-card: custom-cards/button-card, tag v7.1.1. Copyright (c) 2018, Alexandre Garcia.
 * The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: rewritten in Kotlin for Vitro's native views; its stylesheet as cascade rules and a small CSS grid layout. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ContainedCard
import dev.glassworks.engine.vitro.ui.GeckoCutTransforms
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * button-card's stylesheet for its grid (src/styles.ts, v7.1.1): each `layout` and its `no-icon`, `no-name`,
 * `no-state` and `no-label` variants, as rules with their CSS specificity, resolved the way the browser cascades them.
 */
internal object ButtonCardSheet {
    data class Resolved(
        val areas: List<List<String>>,
        val columns: List<CssGridSpec.Track>,
        val rows: List<CssGridSpec.Track>,
        /** Per element (`img-cell`, `name`, `state`, `label`): its declarations from the sheet. */
        val items: Map<String, Map<String, String>>,
    )

    /** One rule: the container classes it needs (and the ones it needs absent), what it styles, and its specificity. */
    private class Rule(
        val classes: Set<String>,
        val not: Set<String> = emptySet(),
        val target: String = "container",
        val ids: Int = 1,
        val decls: Map<String, String>,
    ) {
        val specificity: Int get() = ids * 100 + classes.size + not.size
    }

    private fun c(vararg classes: String, not: Set<String> = emptySet(), decls: Map<String, String>) = Rule(classes.toSet(), not, decls = decls)
    private fun item(target: String, vararg classes: String, not: Set<String> = emptySet(), decls: Map<String, String>) =
        Rule(classes.toSet(), not, target, ids = 2, decls = decls)

    private fun grid(areas: String, cols: String, rows: String) = mapOf("areas" to areas, "cols" to cols, "rows" to rows)
    private fun align(a: String) = mapOf("align-self" to a)

    private val RULES: List<Rule> = listOf(
        Rule(emptySet(), target = "img-cell", decls = mapOf("area" to "i", "width" to "100%", "height" to "100%",
            "align-self" to "center", "justify-self" to "center", "position" to "relative")),
        Rule(emptySet(), target = "name", decls = mapOf("area" to "n", "max-width" to "100%", "align-self" to "center", "justify-self" to "center")),
        Rule(emptySet(), target = "state", decls = mapOf("area" to "s", "max-width" to "100%", "align-self" to "center", "justify-self" to "center")),
        Rule(emptySet(), target = "label", decls = mapOf("area" to "l", "max-width" to "100%", "align-self" to "center", "justify-self" to "center")),
        c("vertical", decls = grid("'i' 'n' 's' 'l'", "1fr", "1fr min-content min-content min-content")),
        c("vertical", "section", decls = mapOf("rows" to "auto min-content min-content min-content")),
        item("name", "vertical", "section", not = setOf("no-icon"), decls = mapOf("margin-top" to "8px")),
        c("vertical", "no-icon", decls = grid("'n' 's' 'l'", "1fr", "1fr min-content 1fr")),
        item("state", "vertical", "no-icon", decls = align("center")),
        item("name", "vertical", "no-icon", decls = align("end")),
        item("label", "vertical", "no-icon", decls = align("start")),
        c("vertical", "no-icon", "no-name", decls = grid("'s' 'l'", "1fr", "1fr 1fr")),
        item("state", "vertical", "no-icon", "no-name", decls = align("end")),
        item("label", "vertical", "no-icon", "no-name", decls = align("start")),
        c("vertical", "no-icon", "no-state", decls = grid("'n' 'l'", "1fr", "1fr 1fr")),
        item("name", "vertical", "no-icon", "no-state", decls = align("end")),
        item("label", "vertical", "no-icon", "no-state", decls = align("start")),
        c("vertical", "no-icon", "no-label", decls = grid("'n' 's'", "1fr", "1fr 1fr")),
        item("name", "vertical", "no-icon", "no-label", decls = align("end")),
        item("state", "vertical", "no-icon", "no-label", decls = align("start")),
        c("vertical", "no-icon", "no-label", "no-name", decls = grid("'s'", "1fr", "1fr")),
        item("state", "vertical", "no-icon", "no-label", "no-name", decls = align("center")),
        c("vertical", "no-icon", "no-label", "no-state", decls = grid("'n'", "1fr", "1fr")),
        item("name", "vertical", "no-icon", "no-label", "no-state", decls = align("center")),
        c("vertical", "no-icon", "no-name", "no-state", decls = grid("'l'", "1fr", "1fr")),
        item("label", "vertical", "no-icon", "no-name", "no-state", decls = align("center")),
        c("icon_name_state", decls = grid("'i n' 'l l'", "40% 1fr", "1fr min-content")),
        c("icon_name", decls = grid("'i n' 's s' 'l l'", "40% 1fr", "1fr min-content min-content")),
        c("icon_name", "section", decls = mapOf("rows" to "auto min-content min-content")),
        c("icon_state", decls = grid("'i s' 'n n' 'l l'", "40% 1fr", "1fr min-content min-content")),
        c("icon_state", "section", decls = mapOf("rows" to "auto min-content min-content")),
        c("name_state", decls = grid("'i' 'n' 'l'", "1fr", "1fr min-content min-content")),
        c("name_state", "section", decls = mapOf("rows" to "auto min-content min-content")),
        c("name_state", "no-icon", decls = grid("'n' 'l'", "1fr", "1fr 1fr")),
        item("name", "name_state", "no-icon", decls = align("end")),
        item("name", "name_state", "section", not = setOf("no-icon"), decls = mapOf("margin-top" to "8px")),
        item("label", "name_state", "no-icon", decls = align("start")),
        c("name_state", "no-icon", "no-label", decls = grid("'n'", "1fr", "1fr")),
        item("name", "name_state", "no-icon", "no-label", decls = align("center")),
        c("icon_name_state2nd", decls = grid("'i n' 'i s' 'i l'", "40% 1fr", "1fr min-content 1fr")),
        item("name", "icon_name_state2nd", decls = align("end")),
        item("state", "icon_name_state2nd", decls = align("center")),
        item("label", "icon_name_state2nd", decls = align("start")),
        c("icon_name_state2nd", "no-label", decls = grid("'i n' 'i s'", "40% 1fr", "1fr 1fr")),
        item("name", "icon_name_state2nd", decls = align("end")),
        item("state", "icon_name_state2nd", decls = align("start")),
        c("icon_state_name2nd", decls = grid("'i s' 'i n' 'i l'", "40% 1fr", "1fr min-content 1fr")),
        item("state", "icon_state_name2nd", decls = align("end")),
        item("name", "icon_state_name2nd", decls = align("center")),
        item("label", "icon_state_name2nd", decls = align("start")),
        c("icon_state_name2nd", "no-label", decls = grid("'i s' 'i n'", "40% 1fr", "1fr 1fr")),
        item("state", "icon_state_name2nd", decls = align("end")),
        item("name", "icon_state_name2nd", decls = align("start")),
        c("icon_label", decls = grid("'i l' 'n n' 's s'", "40% 1fr", "1fr min-content min-content")),
    )

    private val cache = HashMap<Set<String>, Resolved>()

    /** The sheet for a container with [classes] (its layout, `no-*` and `section`). */
    fun resolve(classes: Set<String>): Resolved = synchronized(cache) {
        cache.getOrPut(classes) {
            val matching = RULES.withIndex()
                .filter { (_, r) -> classes.containsAll(r.classes) && r.not.none { it in classes } }
                .sortedWith(compareBy({ it.value.specificity }, { it.index }))
            val container = HashMap<String, String>()
            val items = HashMap<String, HashMap<String, String>>()
            for ((_, r) in matching) {
                if (r.target == "container") container.putAll(r.decls) else items.getOrPut(r.target) { HashMap() }.putAll(r.decls)
            }
            // A layout button-card doesn't know gets no template: one auto-placed column (CardCompat sends it to an island).
            Resolved(
                areas = container["areas"]?.let { CssGridSpec.areas(it) } ?: listOf(listOf("i"), listOf("n"), listOf("s"), listOf("l")),
                columns = CssGridSpec.tracks(container["cols"] ?: "1fr")!!,
                rows = CssGridSpec.tracks(container["rows"] ?: "auto auto auto auto")!!,
                items = items,
            )
        }
    }
}

/**
 * A CSS grid with named areas, as button-card's `#container` lays out its parts: tracks in px or % of the container,
 * `fr` and content-sized (`auto`, `min-content`), the browser's sizing of flexible rows when the height is open
 * (every `fr` row grows to the largest share its items need, spanning items included), and each item's
 * `align-self` and `justify-self` in its area.
 */
internal class ButtonGridLayout(private val card: View) : ViewGroup(card.context) {
    private var drawOrder: IntArray? = null
    fun refreshDrawingOrder() { val next = ButtonCardAbsolute.drawingOrder(this); if (!drawOrder.contentEquals(next)) { drawOrder = next; isChildrenDrawingOrderEnabled = next != null; invalidate() } }
    override fun getChildDrawingOrder(childCount: Int, drawingPosition: Int): Int = drawOrder?.takeIf { it.size == childCount }?.get(drawingPosition) ?: drawingPosition

    class Params(var area: String, val isField: Boolean = false) : ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT) {
        var alignSelf: String? = null
        var justifySelf: String? = null
        var cssWidth: ButtonCardCss.Length? = null
        var cssHeight: ButtonCardCss.Length? = null
        var maxWidth: ButtonCardCss.Length? = null
        var minWidth: ButtonCardCss.Length? = null
        var maxHeight: ButtonCardCss.Length? = null
        var minHeight: ButtonCardCss.Length? = null
        /** `width: fit-content` / `height: fit-content`: as big as its content, where it would stretch. */
        var fitContent = false
        var fitContentHeight = false
        /** A text's own padding (top, right, bottom, left) with a % in it, which is of its column's width, and what its first and last line add. */
        var percentPadding: List<ButtonCardCss.Length>? = null
        var linePadding = 0 to 0
        var marginTop: ButtonCardCss.Length? = null
        var margins: List<ButtonCardCss.Length> = emptyList()
        var fontPx: Float = 16.8f
        var positionAbsolute = false
        var positionRelative = false
        var insets: List<ButtonCardCss.Length?> = listOf(null, null, null, null)
        var isText = false
        /** Its `overflow` lets it show outside its box, so an `auto` row stays as tall as it: `.ellipsis` hides that. */
        var spills = false
        /** What a text's exact paddings add to its whole px, device px; NaN when that can't be told. */
        var textRemainder = 0f
        /** A `line-height` of its own, device px unrounded; 0 for `normal`, whose lines are whole px. */
        var linePx = 0f
        /** Where a text's `text-align` puts it, a [android.view.Gravity]; 0 for what isn't one of the card's texts. */
        var textGravity = 0

        // Results of the last measure.
        internal var r0 = 0; internal var r1 = 1; internal var c0 = 0; internal var c1 = 1
        internal var x = 0; internal var y = 0
        internal var relaxed: ButtonCardAbsolute.SavedPad? = null
    }

    private var areas: List<List<String>> = listOf(listOf("i"))
    private var cols: List<CssGridSpec.Track> = listOf(CssGridSpec.Track(fr = 1f))
    private var rows: List<CssGridSpec.Track> = listOf(CssGridSpec.Track(fr = 1f))
    private var rowGap: ButtonCardCss.Length? = null
    private var colGap: ButtonCardCss.Length? = null
    private var alignItems = "center"
    val rowAlignItems: String get() = alignItems
    private var justifyItems: String? = null
    private var alignContent = ButtonCardCss.RowAlignment.STRETCH
    private val dp = context.resources.displayMetrics.density

    /** Sizes of the last measure, px. */
    private var colSizes = IntArray(0)
    private var rowSizes = IntArray(0)
    private var contentTop = 0
    private var rowsShare = false
    private var paddingCorrection = 0f

    /** Each text's height at its width, whole px, before its row stretched it: as [contentHeight] measured it. */
    private val contentPx = HashMap<View, Int>()

    /** The surface needs whole pixels, but a centered child depends on the difference
     * between the exact left and right insets. Preserve the part lost by snapSides. */
    fun horizontalPadding(left: Float, right: Float): Pair<Int, Int> {
        val snapped = snapSides(left, right)
        val correction = (left - snapped.first) - (right - snapped.second)
        if (paddingCorrection != correction) {
            paddingCorrection = correction
            requestLayout()
        }
        return snapped
    }

    fun spec(
        areas: List<List<String>>,
        cols: List<CssGridSpec.Track>,
        rows: List<CssGridSpec.Track>,
        rowGap: ButtonCardCss.Length?,
        colGap: ButtonCardCss.Length?,
        alignItems: String,
        justifyItems: String?,
        alignContent: ButtonCardCss.RowAlignment,
    ) {
        this.areas = areas
        this.cols = cols
        this.rows = rows
        this.rowGap = rowGap
        this.colGap = colGap
        this.alignItems = alignItems
        this.justifyItems = justifyItems
        this.alignContent = alignContent
        requestLayout()
    }

    override fun checkLayoutParams(p: ViewGroup.LayoutParams?) = p is Params

    private fun px(cssPx: Float): Int = (cssPx * dp).roundToInt()

    /** Explicit tracks extended to the template's size; an area outside it goes into one auto row at the end. */
    private fun place(p: Params, nCols: Int, nRows: Int): Boolean {
        var r0 = Int.MAX_VALUE; var r1 = -1; var c0 = Int.MAX_VALUE; var c1 = -1
        areas.forEachIndexed { r, row -> row.forEachIndexed { c, n -> if (n == p.area) { r0 = min(r0, r); r1 = max(r1, r); c0 = min(c0, c); c1 = max(c1, c) } } }
        if (r1 < 0) {
            p.r0 = nRows; p.r1 = nRows + 1; p.c0 = 0; p.c1 = nCols
            return false
        }
        p.r0 = r0; p.r1 = r1 + 1; p.c0 = c0; p.c1 = c1 + 1
        return true
    }

    private var measuring = false

    /** A padding in % is set as the grid measures, and what it's set on is measured next: no new pass for it. */
    override fun requestLayout() { if (!measuring) super.requestLayout() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        measuring = true
        try {
            measureGrid(widthMeasureSpec, heightMeasureSpec)
        } finally {
            measuring = false
        }
    }

    private fun measureGrid(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        ButtonCardAbsolute.restorePadding(this)
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val definiteH = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else null
        val wCss = w / dp
        val nCols = max(cols.size, areas.firstOrNull()?.size ?: 1)
        val nExplicitRows = max(rows.size, areas.size)
        val items = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != GONE }
        var implicitRow = false
        for (v in items) if (!place(v.layoutParams as Params, nCols, nExplicitRows) && !(v.layoutParams as Params).positionAbsolute) implicitRow = true
        val nRows = nExplicitRows + if (implicitRow) 1 else 0
        val cTracks = List(nCols) { cols.getOrElse(it) { CssGridSpec.Track(content = "auto") } }
        val rTracks = List(nRows) { rows.getOrElse(it) { CssGridSpec.Track(content = "auto") } }
        val cg = colGap?.let { px(it.px(wCss)) } ?: 0
        val rg = rowGap?.let { px(it.px(definiteH?.let { h -> h / dp } ?: 0f)) } ?: 0
        val flow = items.filter { !(it.layoutParams as Params).positionAbsolute }

        // Columns: fixed, then content, then the free space to fr tracks (or else to auto tracks).
        val cs = FloatArray(nCols)
        val leastCols = FloatArray(nCols)
        cTracks.forEachIndexed { i, t -> t.fixed?.let { cs[i] = px(it.px(wCss)).toFloat() } }
        for (v in flow) {
            val p = v.layoutParams as Params
            // A padding in % adds nothing to a column that's as wide as its content.
            (v as? NaturalHeight)?.areaWidth = 0
            if (p.c1 - p.c0 != 1) continue
            val t = cTracks[p.c0]
            if (t.content != null) cs[p.c0] = max(cs[p.c0], contentWidth(v, p, wCss, t.content == "min-content").toFloat())
            if (t.fr > 0f || t.content == "auto") leastCols[p.c0] = max(leastCols[p.c0], leastWidth(v, p, wCss).toFloat())
        }
        val colRoom = w - cg * (nCols - 1).toFloat()
        share(cs, cTracks, colRoom, leastCols)
        distribute(cs, cTracks, colRoom - cs.sum(), leastCols)
        colSizes = snapped(cs)

        // Each item's width in its area, then its height there.
        val heights = HashMap<View, Int>()
        contentPx.clear()
        for (v in flow) {
            val p = v.layoutParams as Params
            val areaW = span(colSizes, p.c0, p.c1, cg)
            pad(v, p, areaW)
            val iw = itemWidth(v, p, areaW, wCss)
            heights[v] = contentHeight(v, p, iw, areaW)
        }

        // Rows.
        rowsShare = false
        val rs = rowSizes(rTracks, flow, definiteH?.toFloat(), rg.toFloat(), { px(it).toFloat() }) { heights.getValue(it).toFloat() }
        rowSizes = if (rowsShare) snapped(rs) else IntArray(nRows) { rs[it].roundToInt() }
        val total = rowSizes.sum() + rg * (nRows - 1).coerceAtLeast(0)
        val h = definiteH ?: total
        // Center and end also align overflowing tracks. With an open height h == total.
        contentTop = when (alignContent) {
            ButtonCardCss.RowAlignment.CENTER -> (h - total) / 2
            ButtonCardCss.RowAlignment.END -> h - total
            ButtonCardCss.RowAlignment.START, ButtonCardCss.RowAlignment.STRETCH -> 0
        }

        // The section may round its track to a wider device pixel (497.8 CSS px → 747 at hdpi).
        // Only a full-width area inherits the track and padding remainders.
        val slot = card.parent as? ContainedCard ?: card
        val rtl = pageRtl(this)
        val track = (slot.layoutParams as? HaGridLayout.LayoutParams)?.exactWidthCss?.times(dp)
        val remainder = if (track != null && track.isFinite()) track - track.roundToInt() else 0f

        // Final sizes and positions.
        for (v in flow) {
            val p = v.layoutParams as Params
            val areaW = span(colSizes, p.c0, p.c1, cg)
            val areaH = span(rowSizes, p.r0, p.r1, rg)
            val m = marginsPx(p, wCss)
            val iw = itemWidth(v, p, areaW, wCss)
            val align = p.alignSelf?.takeIf { it != "auto" } ?: alignItems
            val padH = outsideHeight(v, p)
            val rawH = when {
                p.cssHeight != null -> px(p.cssHeight!!.px(areaH / dp, p.fontPx)) + padH
                !p.isText && !p.isField && p.area == "i" -> areaH - m[0] - m[2] + padH // `height: 100%`
                (align == "stretch" || align == "normal") && !p.fitContentHeight && !p.auto(0) && !p.auto(2) -> max(padH, areaH - m[0] - m[2])
                else -> heights[v]!! - m[0] - m[2]
            }
            val maxH = p.maxHeight?.let { px(it.px(areaH / dp, p.fontPx)) + padH } ?: Int.MAX_VALUE
            val minH = p.minHeight?.let { px(it.px(areaH / dp, p.fontPx)) + padH } ?: 0
            val ih = max(minH, min(rawH, maxH)).coerceAtLeast(0)
            alignText(v, p, iw)
            v.measure(MeasureSpec.makeMeasureSpec(iw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ih, MeasureSpec.EXACTLY))
            ButtonCardAbsolute.relaxEndPadding(v, p, iw, ih, rtl)
            val before = span(colSizes, 0, p.c0, cg) + if (p.c0 > 0) cg else 0
            // The columns run from the page's start.
            val ax = if (rtl) w - before - areaW else before
            val ay = contentTop + span(rowSizes, 0, p.r0, rg) + if (p.r0 > 0) rg else 0
            val justify = p.justifySelf?.takeIf { it != "auto" } ?: justifyItems ?: "stretch"
            val farSide = areaW - m[1] - m[3] - iw
            // An auto margin takes the free room before the alignment does.
            p.x = ax + m[3] + if (farSide > 0 && (p.auto(1) || p.auto(3))) autoMargin(farSide, p.auto(3), p.auto(1)) else when (justify) {
                "left" -> 0
                "right" -> farSide
                "end", "self-end", "flex-end" -> if (rtl) 0 else farSide
                "center" -> {
                    val free = areaW - m[1] - m[3] - iw
                    val fraction = if (areaW == w) remainder + paddingCorrection else 0f
                    ((free + fraction) / 2f).roundToInt()
                }
                else -> if (rtl) farSide else 0
            }
            val under = areaH - m[0] - m[2] - ih
            p.y = ay + m[0] + if (under > 0 && (p.auto(0) || p.auto(2))) autoMargin(under, p.auto(0), p.auto(2)) else when (align) {
                "start", "self-start", "flex-start", "baseline" -> 0
                "end", "self-end", "flex-end" -> areaH - m[0] - m[2] - ih
                // GeckoView keeps a half px and draws the text on the next whole one.
                "center" -> Math.floorDiv(areaH - m[0] - m[2] - ih + 1, 2)
                else -> 0
            }
            if (p.positionRelative) {
                // Moved from where it was placed. With both sides set, `top` wins, and the one the page starts from.
                val (t, r, b, l) = p.insets.map { it?.takeIf { i -> !i.isAuto } }
                val fromRight = r != null && (l == null || rtl)
                p.x += if (fromRight) -px(r.px(areaW / dp, p.fontPx)) else l?.let { px(it.px(areaW / dp, p.fontPx)) } ?: 0
                p.y += t?.let { px(it.px(areaH / dp, p.fontPx)) } ?: b?.let { -px(it.px(areaH / dp, p.fontPx)) } ?: 0
            }
        }
        // Absolutely positioned custom fields sit in the card, not the grid: their insets and percentages are of ha-card's
        // padding box (`position: relative`), which reaches over the card's padding round this grid.
        val surface = parent as? CardSurface
        val edge = surface?.contentInsets ?: IntArray(4)
        val cardLeft = (surface?.paddingLeft ?: 0) - edge[0]
        val cardTop = (surface?.paddingTop ?: 0) - edge[1]
        val cardW = w + cardLeft + (surface?.paddingRight ?: 0) - edge[2]
        val cardH = h + cardTop + (surface?.paddingBottom ?: 0) - edge[3]
        for (v in items.filter { (it.layoutParams as Params).positionAbsolute }) {
            val p = v.layoutParams as Params
            pad(v, p, cardW)
            ButtonCardAbsolute.measure(
                v, p, cardW, cardH, cardLeft, cardTop, w, h, rtl, dp, justifyItems, alignItems,
                outsideWidth(v), outsideHeight(v, p), marginsPx(p, cardW / dp), ::px, ::alignText,
            )
        }
        setMeasuredDimension(w, h)
    }

    /**
     * The rows' sizes for the [flow] items' heights ([height], margins included), device px: fixed tracks through [px],
     * content rows, then `fr` rows from [definiteH], or as large as their items need with an open height.
     */
    private fun rowSizes(
        rTracks: List<CssGridSpec.Track>, flow: List<View>, definiteH: Float?, rg: Float, px: (Float) -> Float, height: (View) -> Float,
    ): FloatArray {
        val nRows = rTracks.size
        val rs = FloatArray(nRows)
        val hCss = definiteH?.let { it / dp }
        rTracks.forEachIndexed { i, t ->
            val f = t.fixed ?: return@forEachIndexed
            if (f.unit == "%" && hCss == null) return@forEachIndexed
            rs[i] = px(f.px(hCss ?: 0f))
        }
        fun isContent(i: Int) = rTracks[i].content != null || (rTracks[i].fixed?.unit == "%" && hCss == null)
        val least = FloatArray(nRows)
        for (v in flow) {
            val p = v.layoutParams as Params
            if (p.r1 - p.r0 != 1) continue
            if (isContent(p.r0)) rs[p.r0] = max(rs[p.r0], height(v))
            // GeckoView's smallest row for an item: its own non-% `height` or `min-height`, and nothing at all for a text or
            // a cell without one, whose `overflow` is hidden. Not its paddings either, which Chromium counts.
            val fixedH = p.cssHeight?.takeIf { it.unit != "%" }
            val fixedMinH = p.minHeight?.takeIf { it.unit != "%" }
            if (fixedH != null || p.spills) {
                least[p.r0] = max(least[p.r0], height(v))
            } else if (fixedMinH != null) {
                val m = marginsPx(p, 0f)
                val minContribution = px(fixedMinH.px(0f, p.fontPx)) + outsideHeight(v, p) + m[0] + m[2]
                least[p.r0] = max(least[p.r0], min(height(v), minContribution))
            }
        }
        // Spanning items over content rows only: the excess goes evenly to those rows.
        for (v in flow) {
            val p = v.layoutParams as Params
            if (p.r1 - p.r0 < 2 || (p.r0 until p.r1).any { rTracks[it].fr > 0f }) continue
            val have = (p.r0 until p.r1).sumOf { rs[it].toDouble() }.toFloat() + rg * (p.r1 - p.r0 - 1)
            val excess = height(v) - have
            val content = (p.r0 until p.r1).filter { isContent(it) }
            if (excess > 0 && content.isNotEmpty()) content.forEach { rs[it] += excess / content.size }
        }
        val frSum = rTracks.sumOf { it.fr.toDouble() }.toFloat()
        if (definiteH != null) {
            val room = definiteH - rg * (nRows - 1)
            rowsShare = share(rs, rTracks, room, least)
            // Fractional tracks grow before alignment. Only stretch gives spare height to auto tracks.
            val stretch = alignContent == ButtonCardCss.RowAlignment.STRETCH
            if (frSum > 0f || stretch) distribute(rs, rTracks, room - rs.sum(), least, stretch)
        } else if (frSum > 0f) {
            // The browser's "find the size of an fr" with an open height: the largest share any item needs.
            var unit = 0f
            for (v in flow) {
                val p = v.layoutParams as Params
                val spanned = (p.r0 until p.r1)
                val flex = spanned.sumOf { rTracks[it].fr.toDouble() }.toFloat()
                if (flex <= 0f) continue
                val fixedPart = spanned.filter { rTracks[it].fr == 0f }.sumOf { rs[it].toDouble() }.toFloat() + rg * (spanned.count() - 1)
                unit = max(unit, (height(v) - fixedPart) / max(flex, 1f))
            }
            rTracks.forEachIndexed { i, t -> if (t.fr > 0f) rs[i] = unit * t.fr }
        }
        return rs
    }

    /**
     * `auto` tracks that don't fit in [room] together: each starts at its [least] size, and they take the same share of
     * what's left until one is as large as its content. The other tracks don't give, and an fr one keeps its [least].
     * False when they all fit.
     */
    private fun share(sizes: FloatArray, tracks: List<CssGridSpec.Track>, room: Float, least: FloatArray): Boolean {
        val auto = tracks.indices.filter { tracks[it].content == "auto" }
        var free = room - tracks.indices.sumOf { (if (tracks[it].fr > 0f) least[it] else sizes[it]).toDouble() }.toFloat()
        if (free >= 0f || auto.isEmpty()) return false
        val most = sizes.copyOf()
        for (i in auto) { free += sizes[i] - least[i]; sizes[i] = least[i] }
        var growing = auto.filter { sizes[it] < most[it] }
        while (free > 0.01f && growing.isNotEmpty()) {
            val each = min(free / growing.size, growing.minOf { most[it] - sizes[it] })
            for (i in growing) sizes[i] += each
            free -= each * growing.size
            growing = growing.filter { most[it] - sizes[it] > 0.01f }
        }
        return true
    }

    /**
     * Free space to fr tracks (the sum taken as at least 1), then any remainder to stretched `auto` tracks. An fr track
     * whose share is under its [least] size has that, and the others share what it leaves.
     */
    private fun distribute(sizes: FloatArray, tracks: List<CssGridSpec.Track>, free: Float, least: FloatArray, stretch: Boolean = true) {
        var flexible = tracks.indices.filter { tracks[it].fr > 0f }
        var room = free
        while (flexible.isNotEmpty()) {
            val shares = flexible.sumOf { tracks[it].fr.toDouble() }.toFloat()
            val unit = max(0f, room) / max(shares, 1f)
            val (held, rest) = flexible.partition { least[it] > unit * tracks[it].fr }
            if (held.isEmpty()) {
                for (i in rest) sizes[i] = unit * tracks[i].fr
                room -= unit * shares
                break
            }
            for (i in held) { sizes[i] = least[i]; room -= least[i] }
            flexible = rest
        }
        if (stretch && room > 0f) {
            val auto = tracks.indices.filter { tracks[it].content == "auto" }
            auto.forEach { sizes[it] += room / auto.size }
        }
    }

    /** [sizes] in whole px, each track ending where the browser's does, not a px further for each one rounded up. */
    private fun snapped(sizes: FloatArray): IntArray {
        var end = 0f
        return IntArray(sizes.size) { i -> val from = end.roundToInt(); end += sizes[i]; end.roundToInt() - from }
    }

    private fun span(sizes: IntArray, from: Int, to: Int, gap: Int): Int {
        if (to <= from) return 0
        var s = 0
        for (i in from until min(to, sizes.size)) s += sizes[i]
        return s + gap * (to - from - 1)
    }

    private fun Params.auto(side: Int) = margins.getOrNull(side)?.isAuto == true

    /** Where [free] room puts an item with an auto margin [before] it, [after] it, or both. */
    private fun autoMargin(free: Int, before: Boolean, after: Boolean) = if (before && after) free / 2 else if (before) free else 0

    /**
     * Puts a text at its `text-align` in its box [width] device px wide, but one that's cut at the side the page reads from,
     * whichever way the text does: in the browser the whole line is there, from that side and over the other, where Android
     * would align what's left of it and its "…".
     */
    private fun alignText(v: View, p: Params, width: Int) {
        if (v !is TextView || p.textGravity == 0) return
        val ellipsis = v.ellipsize != null || GeckoCutTransforms.isCut(v.transformationMethod)
        val cut = ellipsis && android.text.Layout.getDesiredWidth(v.text, v.paint) > width - v.compoundPaddingLeft - v.compoundPaddingRight
        val gravity = if (cut) (if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT) or (p.textGravity and Gravity.VERTICAL_GRAVITY_MASK) else p.textGravity
        if (v.gravity != gravity) v.gravity = gravity
    }

    /** Gives an item its padding in %, now that the width it's a share of is known. */
    private fun pad(v: View, p: Params, ofPx: Int) {
        (v as? NaturalHeight)?.areaWidth = ofPx
        val (t, r, b, l) = p.percentPadding?.map { px(it.px(ofPx / dp, p.fontPx)) } ?: return
        val top = t + p.linePadding.first
        val bottom = b + p.linePadding.second
        if (v.paddingLeft != l || v.paddingTop != top || v.paddingRight != r || v.paddingBottom != bottom) { p.relaxed = null; v.setPadding(l, top, r, bottom) }
    }

    /** What an item's side paddings add to a width of its own, which is its content's: only ha-card is `border-box`. */
    private fun outsideWidth(v: View) = when (v) {
        is TextView -> (v.layoutParams as? Params)?.relaxed?.let { it.l + it.r } ?: (v.paddingLeft + v.paddingRight)
        is NaturalHeight -> v.sidePaddings
        else -> 0
    }

    /** What an item's vertical CSS paddings add to a height of its own (`content-box`: only ha-card is `border-box`). */
    private fun outsideHeight(v: View, p: Params) = when (v) {
        is TextView -> ((p.relaxed?.let { it.t + it.b } ?: (v.paddingTop + v.paddingBottom)) - p.linePadding.first - p.linePadding.second).coerceAtLeast(0)
        is NaturalHeight -> v.endPaddings
        else -> 0
    }

    private fun marginsPx(p: Params, wCss: Float): IntArray {
        val m = p.margins.takeIf { it.size == 4 } ?: return IntArray(4)
        return IntArray(4) { i -> if (m[i].isAuto) 0 else px(m[i].px(wCss, p.fontPx)) }
    }

    /** Side padding in fixed units (ignoring `%`, which adds nothing to content-sized columns). */
    private fun fixedSidePadding(v: View, p: Params) =
        p.percentPadding?.let { (_, r, _, l) -> listOf(r, l).sumOf { if (it.unit == "%") 0 else px(it.px(0f, p.fontPx)) } } ?: outsideWidth(v)

    private fun contentWidth(v: View, p: Params, wCss: Float, minimum: Boolean): Int {
        val m = marginsPx(p, wCss)
        // The part of its padding in % adds nothing to a column that's as wide as its content.
        val padding = fixedSidePadding(v, p)
        ownPx(p.cssWidth, p)?.let { return limited(it, p) + padding + m[1] + m[3] }
        if (v is TextView) {
            if (minimum && v.maxLines != 1) return limited(v.buttonMinContentWidth(), p) + padding + m[1] + m[3]
            v.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            return limited(v.measuredWidth - outsideWidth(v), p) + padding + m[1] + m[3]
        }
        return 0
    }

    private fun ownPx(l: ButtonCardCss.Length?, p: Params) = l?.takeIf { it.unit != "%" }?.let { px(it.px(0f, p.fontPx)) }

    /** [width] between an item's px `min-width` and `max-width`, a content's width. */
    private fun limited(width: Int, p: Params) = max(min(width, ownPx(p.maxWidth, p) ?: Int.MAX_VALUE), ownPx(p.minWidth, p) ?: 0)

    /**
     * The smallest fr or `auto` column for an item, as GeckoView has it: a px `width` or `min-width`, or a text that shows
     * outside its box (its longest word when it wraps), with what's round it, else nothing.
     */
    private fun leastWidth(v: View, p: Params, wCss: Float): Int {
        val text = if (p.spills && v is TextView) {
            val parts = if (v.maxLines == 1) listOf(v.text) else v.text.split(' ', '\n')
            parts.maxOf { kotlin.math.ceil(android.text.Layout.getDesiredWidth(it, v.paint)).toInt() }
        } else 0
        val least = limited(ownPx(p.cssWidth, p) ?: text, p)
        return if (least == 0) 0 else marginsPx(p, wCss).let { m -> least + fixedSidePadding(v, p) + m[1] + m[3] }
    }

    /** An item's width in an area [areaW] wide: its own `width`, the area (stretch), or its content (shrink-to-fit). */
    private fun itemWidth(v: View, p: Params, areaW: Int, wCss: Float): Int {
        val m = marginsPx(p, wCss)
        val room = (areaW - m[1] - m[3]).coerceAtLeast(0)
        val padding = outsideWidth(v)
        val maxW = p.maxWidth?.let { px(it.px(areaW / dp, p.fontPx)) + padding } ?: Int.MAX_VALUE
        val minW = p.minWidth?.let { px(it.px(areaW / dp, p.fontPx)) + padding } ?: 0
        val justify = p.justifySelf?.takeIf { it != "auto" } ?: justifyItems ?: "stretch"
        val w = when {
            p.cssWidth != null -> px(p.cssWidth!!.px(areaW / dp, p.fontPx)) + padding
            (justify == "stretch" || justify == "normal") && !p.fitContent && !p.auto(1) && !p.auto(3) -> max(padding, room)
            v is TextView -> {
                v.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                // CSS fit-content: nowrap's min-content is the whole line, so max-width (content-box: + padding) caps it, not room.
                if (v.maxLines == 1) v.measuredWidth else max(padding, min(v.measuredWidth, room))
            }
            else -> room
        }
        return max(minW, min(w, maxW))
    }

    /** An item's height as its row sees it (margins included): text at its width, the icon cell's content. */
    private fun contentHeight(v: View, p: Params, iw: Int, areaW: Int): Int {
        val m = marginsPx(p, 0f)
        val padH = outsideHeight(v, p)
        val most = p.maxHeight?.takeIf { it.unit != "%" }?.let { px(it.px(0f, p.fontPx)) + padH } ?: Int.MAX_VALUE
        val least = p.minHeight?.takeIf { it.unit != "%" }?.let { px(it.px(0f, p.fontPx)) + padH } ?: 0
        p.cssHeight?.takeIf { it.unit != "%" }?.let { return max(least, min(px(it.px(0f, p.fontPx)) + padH, most)) + m[0] + m[2] }
        val inner = when (v) {
            is TextView -> {
                v.measure(MeasureSpec.makeMeasureSpec(iw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                // A custom field set to "" is an empty block in button-card (`<div class="ellipsis"></div>`): no line, only its padding.
                (if (v.text.isEmpty()) v.paddingTop + v.paddingBottom else v.measuredHeight).also { contentPx[v] = it }
            }
            else -> (v as? NaturalHeight)?.naturalHeight(iw) ?: 0
        }
        return max(least, min(inner, most)) + m[0] + m[2]
    }

    /**
     * The card's height as GeckoView lays it out, device px, right after its measure (#3500): [wCss] wide, inside its
     * [padding] (top, right, bottom, left) and [border]s (left, top, right, bottom), at its [aspect] ratio, a height of its
     * own ([fixed]) or as tall as what's in it, and never under its paddings, its borders or [min]. NaN when a part's own
     * height can't be told: a cell whose column depends on its content. NaN too when it follows the width and that's not
     * the exact one ([widthKnown]): a masonry column's can be a px more.
     */
    fun exactCardHeight(wCss: Float, widthKnown: Boolean, padding: List<ButtonCardCss.Length>, border: IntArray, aspect: Float?, fixed: Float?, min: Float?, emPx: Float = CustomButtonCardView.BASE_FONT_PX): Float {
        fun at(css: Float): Float {
            val pad = padding.map { geckoPaddingPx(it, css, dp, emPx) }
            val frame = pad[0] + pad[2] + border[1] + border[3]
            val h = aspect?.let { css * dp / it } ?: fixed ?: (frame + exactContentHeight(css * dp - pad[1] - pad[3] - border[0] - border[2]))
            return maxOf(h, frame, min ?: 0f)
        }
        val h = at(wCss)
        return if (widthKnown || h == at(wCss + 1 / dp)) h else Float.NaN
    }

    private fun exactContentHeight(w: Float): Float {
        val flow = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != GONE && !(it.layoutParams as Params).positionAbsolute }
        if (flow.isEmpty()) return 0f
        val gap = rowGap?.let { if (it.unit == "%") return Float.NaN else geckoPaddingPx(it, 0f, dp) } ?: 0f
        val heights = flow.associateWith { v ->
            val p = v.layoutParams as Params
            val margins = p.margins.takeIf { it.size == 4 }?.let { m -> listOf(m[0], m[2]).sumOf { if (it.isAuto) 0.0 else (it.px(Float.NaN, p.fontPx) * dp).toDouble() }.toFloat() } ?: 0f
            val own = p.cssHeight?.takeIf { it.unit != "%" }
            if (p.minHeight != null || (v is TextView && (own != null || p.maxHeight != null) && p.percentPadding != null)) return@associateWith Float.NaN
            val extraPad = when (v) {
                is NaturalHeight -> v.exactEndPaddings(exactAreaWidth(p, w) / dp)
                is TextView -> outsideHeight(v, p).toFloat()
                else -> 0f
            }
            // A `max-height` in % is of the row, which it doesn't size.
            val most = p.maxHeight?.takeIf { it.unit != "%" }?.let { geckoPaddingPx(it, 0f, dp) + extraPad }
            // NaN with a vertical margin in %, which is drawn as 0.
            val height = when {
                own != null -> own.px(0f, p.fontPx) * dp + extraPad
                v is TextView -> v.exactTextOf(p)
                v is NaturalHeight -> exactAreaWidth(p, w).let { area -> v.exactNaturalHeight(exactItemWidth(p, area) / dp, area / dp) }
                else -> Float.NaN
            }
            margins + if (most == null || height.isNaN()) height else min(height, most)
        }
        if (heights.values.any { it.isNaN() }) return Float.NaN
        val nRows = maxOf(rows.size, areas.size, flow.maxOf { (it.layoutParams as Params).r1 })
        val tracks = List(nRows) { rows.getOrElse(it) { CssGridSpec.Track(content = "auto") } }
        return rowSizes(tracks, flow, null, gap, { it * dp }) { heights.getValue(it) }.sum() + gap * (nRows - 1)
    }

    /** A text's exact height: the whole px it measured at its width, whatever its cell's height made it since, and [Params.textRemainder]. */
    private fun TextView.exactTextOf(p: Params): Float = (p.relaxed?.lineCount ?: lineCount).let { n ->
        if (n == 0 || (p.linePx > 0f && p.linePx < 1f)) Float.NaN else contentPx.getValue(this) + p.textRemainder + (n * p.linePx).let { it - CssLineBoxSpan.toPx(it) }
    }

    /** An item's exact content width in an area [area] device px wide: its own, or the area's. */
    private fun exactItemWidth(p: Params, area: Float): Float =
        if (p.maxWidth != null || p.minWidth != null || p.margins.any { !it.isAuto && it.px(area / dp, p.fontPx) != 0f }) Float.NaN
        else p.cssWidth?.let { geckoPaddingPx(it, area / dp, dp) } ?: area

    /** An item's column in a grid [w] device px wide, exactly, or NaN when it depends on content. */
    private fun exactAreaWidth(p: Params, w: Float): Float {
        val tracks = List(maxOf(cols.size, areas.firstOrNull()?.size ?: 1)) { cols.getOrElse(it) { CssGridSpec.Track(content = "auto") } }
        val gap = colGap?.let { geckoPaddingPx(it, w / dp, dp) } ?: 0f
        fun fixed(i: Int) = tracks[i].fixed?.let { geckoPaddingPx(it, w / dp, dp) }
        return when {
            // Held open by an item's own width.
            p.c1 - p.c0 == 1 && tracks[p.c0].fr > 0f && colSizes.getOrElse(p.c0) { 0 } > w + 1 -> colSizes[p.c0].toFloat()
            p.c0 == 0 && p.c1 == tracks.size -> w
            p.c1 - p.c0 != 1 -> Float.NaN
            fixed(p.c0) != null -> fixed(p.c0)!!
            // The one flexible column takes what the fixed ones leave.
            tracks[p.c0].fr > 0f && tracks.indices.all { it == p.c0 || fixed(it) != null } ->
                w - tracks.indices.filter { it != p.c0 }.sumOf { fixed(it)!!.toDouble() }.toFloat() - gap * (tracks.size - 1)
            else -> Float.NaN
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v.visibility == GONE) continue
            val p = v.layoutParams as Params
            v.layout(p.x, p.y, p.x + v.measuredWidth, p.y + v.measuredHeight)
        }
        refreshDrawingOrder()
    }

    /** A grid item that knows its content height at a width (the icon cell). */
    interface NaturalHeight {
        /** Its area's width, px: what a padding in % is of. */
        var areaWidth: Int

        /** Its paddings left and right, and over and under it, px. */
        val sidePaddings: Int
        val endPaddings: Int

        fun naturalHeight(width: Int): Int

        /** [naturalHeight] before rounding, device px, its content [contentCss] wide in an area [areaCss] wide, CSS px. */
        fun exactNaturalHeight(contentCss: Float, areaCss: Float): Float

        /** [endPaddings] before rounding. */
        fun exactEndPaddings(areaCss: Float): Float
    }
}

/**
 * ha-card's `line-height: normal` as GeckoView, the panels' engine, lays [tv]'s lines out ([CssLineBoxSpan.normalLine]):
 * 16.8 px Roboto at 1.5x is a 33 device px line (22 CSS px), its 31 px of ascent and descent centered in it, where
 * Blink's line, which rounds the ascent and descent to CSS px, is 20 CSS px. TextView's own line is the 31: a wrapped
 * text's lines are spaced to the 33, and the padding over the first and under the last, returned, makes up the rest.
 */
internal fun normalLines(tv: TextView): Pair<Int, Int> {
    val fm = tv.paint.fontMetrics
    val (line, above) = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, tv.textSize).let { it[0].roundToInt() to it[1] }
    // Against the integer metrics the TextView lays its line out with.
    val fmi = tv.paint.fontMetricsInt
    val extra = line - (fmi.descent - fmi.ascent)
    tv.setLineSpacing(extra.toFloat(), 1f)
    val top = above.roundToInt() + fmi.ascent
    return top to extra - top
}

/**
 * One side of the card's padding, [l], in device px as GeckoView resolves it for a card [wCss] CSS px wide at
 * [dp]: in app units (60 a CSS px), a percentage of the width floored to one, as Gecko computes a percentage of
 * its containing block. Unrounded: the card rounds its edges once ([snapSides]).
 */
internal fun geckoPaddingPx(l: ButtonCardCss.Length, wCss: Float, dp: Float, emPx: Float = 16f): Float {
    val au = if (l.unit == "%") {
        kotlin.math.floor(l.value.toDouble() * wCss.toDouble() * APP_UNITS / 100.0 + 1e-6)
    } else {
        l.px(wCss, emPx).takeIf { it.isFinite() }?.let { Math.round(it * APP_UNITS).toDouble() } ?: 0.0
    }
    return (au.coerceAtLeast(0.0) / APP_UNITS * dp).toFloat()
}

/**
 * The paddings [before] and [after] a box (device px, unrounded) as whole px, its edges snapped once: the content
 * starts at [before] rounded, and [after] takes what rounding the two together adds.
 */
internal fun snapSides(before: Float, after: Float): Pair<Int, Int> {
    val first = before.roundToInt()
    return first to ((before + after).roundToInt() - first)
}

/** Gecko's app units in a CSS px. */
private const val APP_UNITS = 60.0
