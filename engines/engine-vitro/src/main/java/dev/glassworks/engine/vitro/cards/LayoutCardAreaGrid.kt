/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.model.GridPlaces
import dev.glassworks.engine.vitro.model.GridTemplateAreas
import dev.glassworks.engine.vitro.ui.readsFractionInMeasure
import dev.glassworks.engine.vitro.ui.HandsOnOriginY
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.OwnHeight
import dev.glassworks.engine.vitro.ui.HaCssGrid
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 2D CSS Grid container for `custom:layout-card` grids that use `grid-template-areas`, `grid-template-rows`,
 * `auto` column tracks, or a card's own rows, `place-self` or columns past the template (#4202, #5568). Grids without those
 * keep [LayoutCardView.GridRow] untouched.
 *
 * Implements CSS Grid Level 1 §7.3 (area parsing), §8 ([GridPlaces]), §11.5–11.8 (track sizing via [LayoutCardView.trackSizes]
 * and [sizeRows]), and §10.3–10.4: a card fills its place, or keeps its own size in it where `place-self` says so.
 */
internal class LayoutCardAreaGrid(
    private val ctx: VitroCardContext,
    private val colTemplate: String,
    private val rowTemplate: String,
    private val areasRaw: String,
    private val colGapDp: Float,
    private val rowGapDp: Float,
    private val emFontDp: Float,
    private val cardMargin: FloatArray,
    private val exactEnabled: () -> Boolean,
) : ViewGroup(ctx.context), ExactHeight, HandsOnOriginY {

    internal data class Entry(
        val view: View,
        val place: GridPlaces.Place,
    )

    private val entries = ArrayList<Entry>()
    private var lastPlacement: GridPlaces.Placed? = null
    private var lastVisible = ArrayList<Entry>()
    private var colLeftPx = IntArray(0)
    private var colRightPx = IntArray(0)
    /** Each card's top: its first row's exact top and its own margin, rounded together. */
    private var cellTopPx = IntArray(0)

    override var exactHeightPx: Float = Float.NaN
        private set
    override var fractionOnly = false

    /** A card's params: they carry the fraction of its own exact top ([ExactOrigin.ofY]), as a grid card's cells do, and its cell's exact height. */
    private class CellParams : LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT), ExactOrigin.CarrierY {
        override var originFractionY = 0f
        override var exactHeightPx = Float.NaN

        /** The card's height before the grid stretched it, which it can't tell any more once it's stretched. */
        val own = OwnHeight()
    }

    override fun checkLayoutParams(p: LayoutParams?) = p is CellParams
    override fun generateDefaultLayoutParams(): LayoutParams = CellParams()
    override fun generateLayoutParams(p: LayoutParams?): LayoutParams = CellParams()

    /** The cards given a new fraction without a measure: [onLayout] lays their readers out again. */
    private val layOutAgain = ArrayList<View>(0)

    /**
     * Gives [v] the exact-top fraction [f] and its cell's exact height [tall]. True when it has to be measured again for it. A card that
     * reads the fraction as it measures and gets a new height alone waits for its next layout: that's under a px.
     */
    private fun aim(v: View, f: Float, tall: Float): Boolean {
        val lp = v.layoutParams as CellParams
        val moved = lp.originFractionY != f
        if (!moved && lp.exactHeightPx.compareTo(tall) == 0) return false
        lp.originFractionY = f
        lp.exactHeightPx = tall
        if (readsFractionInMeasure(v)) {
            if (!moved) return false
            ExactOrigin.remeasureY(v)
            return true
        }
        if (ExactOrigin.relayoutY(v) && v.isLaidOut && v !in layOutAgain) layOutAgain += v
        return false
    }

    init {
        // CSS `overflow: visible`: a card or track wider than the grid paints past its edges.
        clipChildren = false
        clipToPadding = false
    }

    fun addEntry(view: View, place: GridPlaces.Place) {
        (view.parent as? ViewGroup)?.removeView(view)
        entries += Entry(view, place)
        addView(view)
    }

    fun hasHiddenChild(): Boolean = entries.any { it.view.visibility == GONE }

    fun requestMinContentForAuto() {
        val areas = parseAreas(areasRaw)
        val colTracks = LayoutCardView.parseColumns(colTemplate, 1000, colGapDp, emFontDp)
        val hasAuto = colTracks.any { it.autoMin || it.autoMax } ||
            (areas != null && colTracks.size < areas[0].size) ||
            entries.any { it.place.justify != GridPlaces.Self.STRETCH } ||
            GridPlaces.place(areas, colTracks.size, 0, entries.map { it.place }).let { it.columns > maxOf(colTracks.size, areas?.firstOrNull()?.size ?: 0) }
        if (hasAuto) {
            for (e in entries) CssMinContent.find(e.view)?.wantMinContent()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        fractionOnly = false
        val fy = ExactOrigin.ofY(this)
        val availPx = MeasureSpec.getSize(widthMeasureSpec)
        val availDp = availPx / ctx.dp
        val visible = entries.filterTo(ArrayList(entries.size)) { it.view.visibility != GONE }
        lastVisible = visible
        if (visible.isEmpty()) {
            lastPlacement = null
            exactHeightPx = if (exactEnabled()) 0f else Float.NaN
            setMeasuredDimension(availPx, 0)
            return
        }

        val areas = parseAreas(areasRaw)
        val explicitCols = if (colTemplate.isNotBlank()) {
            LayoutCardView.parseColumns(colTemplate, availDp.toInt().coerceAtLeast(1), colGapDp, emFontDp)
        } else {
            emptyList()
        }
        val explicitRows = parseRowTracks(rowTemplate, emFontDp)
        val placement = GridPlaces.place(areas, explicitCols.size, explicitRows.size, visible.map { it.place })
        lastPlacement = placement

        // Pad implicit column tracks (before and after explicit columns) with CSS `grid-auto-columns: auto`.
        val autoTrack = LayoutCardView.Track(0f, 0f, autoMin = true, autoMax = true)
        val colTracks = List(placement.columns) { i -> explicitCols.getOrNull(i - placement.columnShift) ?: autoTrack }
        val rowSpecs = List(placement.rows) { r -> explicitRows.getOrNull(r - placement.rowShift) ?: RowTrack(null) }
        val marginX = cardMargin[1] + cardMargin[3]
        val marginLeftPx = ctx.px(cardMargin[3])
        val marginRightPx = ctx.px(cardMargin[1])
        val marginTopPx = ctx.px(cardMargin[0])
        val marginBotPx = ctx.px(cardMargin[2])
        val exactVertMarginPx = (cardMargin[0] + cardMargin[2]) * ctx.dp.toDouble()

        val gridItems = ArrayList<LayoutCardView.GridItem>()
        for (idx in visible.indices) {
            val rect = placement.cells[idx]
            val span = rect.c1 - rect.c0
            val spanned = (rect.c0 until rect.c1).map { colTracks[it] }
            if (spanned.none { it.autoMin || it.autoMax }) continue
            val v = visible[idx].view
            val minPx = if (v is LayoutCardView.PinnedSlot) 0 else CssMinContent.widthPx(v)
            val maxPx = if (v is LayoutCardView.PinnedSlot) 0 else CssMinContent.maxWidthPx(v)
            val hasAutoMax = spanned.any { it.autoMax }
            if (minPx > 0 || maxPx > 0 || hasAutoMax) {
                gridItems += LayoutCardView.GridItem(
                    first = rect.c0,
                    span = span,
                    minContentDp = minPx / ctx.dp + marginX,
                    maxContentDp = maxOf(minPx, maxPx) / ctx.dp + marginX,
                )
            }
        }
        val colWidthsDp = LayoutCardView.trackSizes(colTracks, colGapDp, availDp, gridItems)

        // Snap column edges cumulatively from exact dp positions so adjacent cells never leave a 1 px crack.
        val cLeft = IntArray(placement.columns)
        val cRight = IntArray(placement.columns)
        var xDp = 0.0
        for (c in 0 until placement.columns) {
            cLeft[c] = (xDp * ctx.dp).roundToInt()
            xDp += colWidthsDp[c]
            cRight[c] = (xDp * ctx.dp).roundToInt()
            xDp += colGapDp
        }
        colLeftPx = cLeft
        colRightPx = cRight

        // Measure each item at its cell width to learn its natural height; one that reads its own top's fraction as it measures, again once that's known.
        val unspecH = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val rowGapPx = rowGapDp * ctx.dp.toDouble()
        val rTop = DoubleArray(placement.rows)
        val rBot = DoubleArray(placement.rows)
        val tops = DoubleArray(visible.size)
        var yExact = 0.0
        var allExact = true
        // The margin goes on uncut, before the edge is rounded from the grid's own exact top: 4 CSS px are 10.5 at 2.625x.
        fun edge(row: Double, marginDp: Float): Double = row + marginDp * ctx.dp.toDouble()
        for (pass in 0..visible.size) {
            val rowItems = ArrayList<HaCssGrid.Item>(visible.size)
            allExact = exactEnabled()
            for (idx in visible.indices) {
                val v = visible[idx].view
                val rect = placement.cells[idx]
                val cellW = widthIn(visible[idx], (cRight[rect.c1 - 1] - cLeft[rect.c0] - marginLeftPx - marginRightPx).coerceAtLeast(0))
                val own = (v.layoutParams as CellParams).own
                val stale = own.stale(v, cellW, unspecH)
                v.measure(MeasureSpec.makeMeasureSpec(cellW, MeasureSpec.EXACTLY), unspecH)
                if (stale) own.read(v, cellW, unspecH)
                val hExact = if (v is LayoutCardView.PinnedSlot) {
                    0.0
                } else {
                    val e = own.exact
                    if (e.isNaN()) {
                        if ((rect.r0 until rect.r1).any { rowSpecs.getOrNull(it)?.fixedDp == null }) allExact = false
                        v.measuredHeight.toDouble()
                    } else {
                        e
                    }
                }
                rowItems += HaCssGrid.Item(
                    row = rect.r0,
                    span = rect.r1 - rect.r0,
                    height = (if (v is LayoutCardView.PinnedSlot) 0 else v.measuredHeight) + marginTopPx + marginBotPx,
                    exact = hExact + exactVertMarginPx,
                )
            }
            val rowHeightsExact = sizeRows(placement.rows, rowSpecs, rowItems, rowGapPx, ctx.dp)
            yExact = 0.0
            for (r in 0 until placement.rows) {
                rTop[r] = yExact
                yExact += rowHeightsExact[r]
                rBot[r] = yExact
                if (r + 1 < placement.rows) yExact += rowGapPx
            }
            var again = false
            for (idx in visible.indices) {
                val rect = placement.cells[idx]
                val stretched = visible[idx].place.align == GridPlaces.Self.STRETCH
                val exact = rowItems[idx].exact - exactVertMarginPx
                val room = edge(rBot[rect.r1 - 1], -cardMargin[2]) - edge(rTop[rect.r0], cardMargin[0])
                val top = edge(rTop[rect.r0], cardMargin[0]) + free(visible[idx].place.align, room - exact)
                tops[idx] = top
                val tall = if (allExact) (if (stretched) room else exact).toFloat() else Float.NaN
                if (aim(visible[idx].view, ExactOrigin.fraction(fy + top), tall)) again = true
            }
            if (!again) break
        }
        cellTopPx = IntArray(visible.size) { ExactOrigin.snap(fy, tops[it]) }

        // CSS Grid `align-self: stretch`: stretch cards to their cell height in both directions (taller or shorter rows).
        for (idx in visible.indices) {
            val v = visible[idx].view
            if (v is LayoutCardView.PinnedSlot || visible[idx].place.align != GridPlaces.Self.STRETCH) continue
            val rect = placement.cells[idx]
            val cellW = widthIn(visible[idx], (cRight[rect.c1 - 1] - cLeft[rect.c0] - marginLeftPx - marginRightPx).coerceAtLeast(0))
            val cellH = (ExactOrigin.snap(fy, edge(rBot[rect.r1 - 1], -cardMargin[2])) - cellTopPx[idx]).coerceAtLeast(0)
            if (cellH != v.measuredHeight) {
                v.measure(
                    MeasureSpec.makeMeasureSpec(cellW, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(cellH, MeasureSpec.EXACTLY),
                )
            }
        }

        exactHeightPx = if (allExact) yExact.toFloat() else Float.NaN
        setMeasuredDimension(availPx, ExactOrigin.snap(fy, yExact))
    }

    /** A card's width in a place [room] px wide: all of it, or with a `place-self` across as wide as its content, wrapped to the room (`fit-content`). */
    private fun widthIn(e: Entry, room: Int): Int {
        if (e.place.justify == GridPlaces.Self.STRETCH || e.view is LayoutCardView.PinnedSlot) return room
        val most = CssMinContent.maxWidthPx(e.view)
        if (most <= 0) return room
        val least = CssMinContent.widthPx(e.view)
        return maxOf(least, room).coerceAtMost(maxOf(least, most))
    }

    /** What [self] leaves of [free] before the card; less than nothing for one larger than its place, which runs over on both sides or one. */
    private fun free(self: GridPlaces.Self, free: Double): Double = when (self) {
        GridPlaces.Self.CENTER -> free / 2
        GridPlaces.Self.END -> free
        else -> 0.0
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val placement = lastPlacement ?: return
        val rtl = pageRtl(this)
        val marginLeftPx = ctx.px(cardMargin[3])
        val totalW = r - l
        for (idx in lastVisible.indices) {
            val v = lastVisible[idx].view
            val rect = placement.cells[idx]
            val justify = lastVisible[idx].place.justify
            val room = colRightPx[rect.c1 - 1] - colLeftPx[rect.c0] - marginLeftPx - ctx.px(cardMargin[1]) - v.measuredWidth
            // From the side the page starts at.
            val inset = if (justify == GridPlaces.Self.STRETCH) 0 else free(justify, room.toDouble()).roundToInt()
            val left = if (rtl) {
                totalW - colRightPx[rect.c1 - 1] + marginLeftPx + (if (justify == GridPlaces.Self.STRETCH) 0 else room - inset)
            } else {
                colLeftPx[rect.c0] + marginLeftPx + inset
            }
            val top = cellTopPx[idx]
            v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
        }
        for (i in layOutAgain.indices) ExactOrigin.layOutReaders(layOutAgain[i])
        layOutAgain.clear()
    }

    companion object {
        internal data class RowTrack(val fixedDp: Float? = null)

        private val REPEAT = Regex("""^repeat\(\s*([1-9]|1[0-9]|2[0-4])\s*,\s*(.+)\)$""", RegexOption.IGNORE_CASE)
        private val PX_VAL = Regex("""^([0-9]+(?:\.[0-9]+)?)px$""", RegexOption.IGNORE_CASE)
        private val EM_VAL = Regex("""^([0-9]+(?:\.[0-9]+)?)em$""", RegexOption.IGNORE_CASE)
        private val MODELLED_ROW_ATOM = Regex("""^(?:auto|0|0fr|[0-9]+(?:\.[0-9]+)?(?:px|em)|fit-content\(\s*100%\s*\))$""", RegexOption.IGNORE_CASE)

        /** Splits [text] on ASCII whitespace outside parentheses ([GridTemplateAreas.splitTopLevel]). */
        internal fun splitTopLevel(text: String): List<String> = GridTemplateAreas.splitTopLevel(text)

        /** True when every token of [raw] is a row track [parseRowTracks] models accurately. */
        internal fun isModelledRowTracks(raw: String): Boolean {
            val s = raw.trim()
            if (s.isEmpty() || s.equals("none", ignoreCase = true)) return true
            return splitTopLevel(s).all { tok ->
                val m = REPEAT.find(tok)
                if (m != null) splitTopLevel(m.groupValues[2]).all { MODELLED_ROW_ATOM.matches(it) }
                else MODELLED_ROW_ATOM.matches(tok)
            }
        }

        /** Parses CSS `grid-template-areas` per CSS Grid Level 1 §7.3 ([GridTemplateAreas.parse]). */
        internal fun parseAreas(raw: String?): List<List<String>>? = GridTemplateAreas.parse(raw)

        /** Parses CSS `grid-template-rows` into [RowTrack]s. */
        internal fun parseRowTracks(raw: String?, emFontDp: Float): List<RowTrack> {
            val s = raw?.trim().orEmpty()
            if (s.isEmpty() || s.equals("none", ignoreCase = true)) return emptyList()
            val out = ArrayList<RowTrack>()
            fun parseOne(tok: String): RowTrack = when {
                tok == "0" || tok.equals("0px", ignoreCase = true) || tok.equals("0em", ignoreCase = true) -> RowTrack(0f)
                PX_VAL.matches(tok) -> RowTrack(PX_VAL.find(tok)!!.groupValues[1].toFloat())
                EM_VAL.matches(tok) -> RowTrack(EM_VAL.find(tok)!!.groupValues[1].toFloat() * emFontDp)
                else -> RowTrack(null) // auto, 0fr, fit-content(100%)
            }
            for (tok in splitTopLevel(s)) {
                val m = REPEAT.find(tok)
                if (m != null) {
                    val n = m.groupValues[1].toInt().coerceIn(1, 24)
                    val inner = splitTopLevel(m.groupValues[2]).map(::parseOne)
                    repeat(n) { out += inner }
                } else {
                    out += parseOne(tok)
                }
            }
            return out
        }

        /**
         * Sizes [totalRows] rows combining fixed rows ([RowTrack.fixedDp]) with `auto` rows (CSS Grid §11.5).
         * When all rows are `auto`, delegates directly to [HaCssGrid.rowsExact].
         */
        internal fun sizeRows(
            totalRows: Int,
            rowSpecs: List<RowTrack>,
            items: List<HaCssGrid.Item>,
            rowGapPx: Double,
            dp: Float,
        ): DoubleArray {
            if (rowSpecs.none { it.fixedDp != null }) {
                return HaCssGrid.rowsExact(totalRows, items, rowGapPx.roundToInt(), exact = true)
            }
            val fixed = BooleanArray(totalRows) { r -> rowSpecs.getOrNull(r)?.fixedDp != null }
            val heights = DoubleArray(totalRows) { r -> rowSpecs.getOrNull(r)?.fixedDp?.let { it * dp.toDouble() } ?: 0.0 }
            for (item in items) {
                if (item.span == 1 && item.row < totalRows && !fixed[item.row]) {
                    heights[item.row] = max(heights[item.row], item.exact)
                }
            }
            for (item in items.filter { it.span > 1 && it.row + it.span <= totalRows }.sortedBy { it.span }) {
                val spanned = item.row until item.row + item.span
                val autoRows = spanned.filter { !fixed[it] }
                if (autoRows.isEmpty()) continue
                val current = spanned.sumOf { heights[it] } + rowGapPx * (item.span - 1)
                val lack = item.exact - current
                if (lack > 1e-9) {
                    val share = lack / autoRows.size
                    for (r in autoRows) heights[r] += share
                }
            }
            return heights
        }
    }
}
