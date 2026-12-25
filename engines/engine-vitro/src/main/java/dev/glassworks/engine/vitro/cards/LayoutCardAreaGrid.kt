/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaCssGrid
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 2D CSS Grid container for `custom:layout-card` grids that use `grid-template-areas`, `grid-template-rows`,
 * `view_layout.grid-area`, or `auto` column tracks (#4202). Grids without those keep [LayoutCardView.GridRow]
 * untouched.
 *
 * Implements CSS Grid Level 1 §7.3 (area parsing), §8.3 (explicit placement, negative lines, and unknown area names
 * creating implicit tracks at `exp + 1`), §8.5 (sparse row-major auto-placement into unoccupied cells including `.`),
 * §11.5–11.8 (track sizing via [LayoutCardView.trackSizes] and [sizeRows]), and `align-self: stretch`.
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
) : ViewGroup(ctx.context), ExactHeight {

    internal data class Entry(
        val view: View,
        val area: AreaPlacement,
        val colStart: Int?,
        val colSpan: Int,
    )

    private val entries = ArrayList<Entry>()
    private var lastPlacement: Placement? = null
    private var lastVisible = ArrayList<Entry>()
    private var colLeftPx = IntArray(0)
    private var colRightPx = IntArray(0)
    private var rowTopPx = IntArray(0)
    private var rowBotPx = IntArray(0)

    override var exactHeightPx: Float = Float.NaN
        private set

    init {
        // CSS `overflow: visible`: a card or track wider than the grid paints past its edges.
        clipChildren = false
        clipToPadding = false
    }

    fun addEntry(view: View, areaRaw: String?, colStart: Int?, colSpan: Int) {
        (view.parent as? ViewGroup)?.removeView(view)
        entries += Entry(view, parseGridArea(areaRaw), colStart, colSpan)
        addView(view)
    }

    fun hasHiddenChild(): Boolean = entries.any { it.view.visibility == GONE }

    fun requestMinContentForAuto() {
        val areas = parseAreas(areasRaw)
        val colTracks = LayoutCardView.parseColumns(colTemplate, 1000, colGapDp, emFontDp)
        val hasAuto = colTracks.any { it.autoMin || it.autoMax } ||
            (areas != null && colTracks.size < areas[0].size) ||
            entries.any { it.area is AreaPlacement.Named }
        if (hasAuto) {
            for (e in entries) CssMinContent.find(e.view)?.wantMinContent()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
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
        val placement = placeItems(
            areas = areas,
            explicitCols = explicitCols.size,
            explicitRows = explicitRows.size,
            items = visible.map { ItemSpec(it.area, it.colStart, it.colSpan) },
        )
        lastPlacement = placement

        // Pad column tracks with CSS `grid-auto-columns: auto` for tracks created by areas or implicit lines.
        val autoTrack = LayoutCardView.Track(0f, 0f, autoMin = true, autoMax = true)
        val colTracks = List(placement.totalCols) { i ->
            explicitCols.getOrElse(i) { if (explicitCols.isEmpty() && areas == null && i == 0) LayoutCardView.Track(1f, 0f, autoMin = true) else autoTrack }
        }
        val marginX = cardMargin[1] + cardMargin[3]
        val marginLeftPx = ctx.px(cardMargin[3])
        val marginRightPx = ctx.px(cardMargin[1])
        val marginTopPx = ctx.px(cardMargin[0])
        val marginBotPx = ctx.px(cardMargin[2])
        val exactVertMarginPx = (cardMargin[0] + cardMargin[2]) * ctx.dp.toDouble()

        val gridItems = ArrayList<LayoutCardView.GridItem>()
        for (idx in visible.indices) {
            val rect = placement.rects[idx]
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
        val cLeft = IntArray(placement.totalCols)
        val cRight = IntArray(placement.totalCols)
        var xDp = 0.0
        for (c in 0 until placement.totalCols) {
            cLeft[c] = (xDp * ctx.dp).roundToInt()
            xDp += colWidthsDp[c]
            cRight[c] = (xDp * ctx.dp).roundToInt()
            xDp += colGapDp
        }
        colLeftPx = cLeft
        colRightPx = cRight

        // Measure each item at its cell width to learn its natural height.
        val unspecH = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val rowItems = ArrayList<HaCssGrid.Item>(visible.size)
        var allExact = exactEnabled()
        for (idx in visible.indices) {
            val v = visible[idx].view
            val rect = placement.rects[idx]
            val cellW = (cRight[rect.c1 - 1] - cLeft[rect.c0] - marginLeftPx - marginRightPx).coerceAtLeast(0)
            v.measure(MeasureSpec.makeMeasureSpec(cellW, MeasureSpec.EXACTLY), unspecH)
            val hExact = if (v is LayoutCardView.PinnedSlot) {
                0.0
            } else {
                val e = ExactHeight.of(v, v.measuredHeight)
                if (e.isNaN()) {
                    if ((rect.r0 until rect.r1).any { explicitRows.getOrNull(it)?.fixedDp == null }) allExact = false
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

        val rowGapPx = rowGapDp * ctx.dp.toDouble()
        val rowHeightsExact = sizeRows(placement.totalRows, explicitRows, rowItems, rowGapPx, ctx.dp)
        val rTop = IntArray(placement.totalRows)
        val rBot = IntArray(placement.totalRows)
        var yExact = 0.0
        for (r in 0 until placement.totalRows) {
            rTop[r] = yExact.roundToInt()
            yExact += rowHeightsExact[r]
            rBot[r] = yExact.roundToInt()
            if (r + 1 < placement.totalRows) yExact += rowGapPx
        }
        rowTopPx = rTop
        rowBotPx = rBot

        // CSS Grid `align-self: stretch`: stretch cards to fill their cell height when taller than natural height.
        for (idx in visible.indices) {
            val v = visible[idx].view
            if (v is LayoutCardView.PinnedSlot) continue
            val rect = placement.rects[idx]
            val cellW = (cRight[rect.c1 - 1] - cLeft[rect.c0] - marginLeftPx - marginRightPx).coerceAtLeast(0)
            val cellH = (rBot[rect.r1 - 1] - rTop[rect.r0] - marginTopPx - marginBotPx).coerceAtLeast(0)
            if (cellH > v.measuredHeight) {
                v.measure(
                    MeasureSpec.makeMeasureSpec(cellW, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(cellH, MeasureSpec.EXACTLY),
                )
            }
        }

        exactHeightPx = if (allExact) yExact.toFloat() else Float.NaN
        setMeasuredDimension(availPx, yExact.roundToInt())
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val placement = lastPlacement ?: return
        val rtl = pageRtl(this)
        val marginLeftPx = ctx.px(cardMargin[3])
        val marginTopPx = ctx.px(cardMargin[0])
        val totalW = r - l
        for (idx in lastVisible.indices) {
            val v = lastVisible[idx].view
            val rect = placement.rects[idx]
            val left = if (rtl) {
                totalW - colRightPx[rect.c1 - 1] + marginLeftPx
            } else {
                colLeftPx[rect.c0] + marginLeftPx
            }
            val top = rowTopPx[rect.r0] + marginTopPx
            v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
        }
    }

    companion object {
        internal data class AreaRect(val r0: Int, val c0: Int, val r1: Int, val c1: Int)

        internal sealed class LineEnd {
            data class Line(val n: Int) : LineEnd()
            data class Span(val count: Int) : LineEnd()
        }

        internal sealed class AreaPlacement {
            object Auto : AreaPlacement()
            data class Named(val name: String) : AreaPlacement()
            data class Lines(val rStart: Int, val cStart: Int, val rEnd: LineEnd?, val cEnd: LineEnd?) : AreaPlacement()
        }

        internal data class RowTrack(val fixedDp: Float? = null)
        internal data class ItemSpec(val area: AreaPlacement, val colStart: Int? = null, val colSpan: Int = 1)
        internal data class Placement(val totalRows: Int, val totalCols: Int, val rects: List<AreaRect>)

        private val QUOTED = Regex("\"([^\"]*)\"|'([^']*)'")
        private val WS = Regex("[ \\t\\r\\n\\f]+")
        private val REPEAT = Regex("""^repeat\(\s*([1-9][0-9]*)\s*,\s*(.+)\)$""")
        private val LINE_INT = Regex("""^(-?[1-9][0-9]*)$""")
        private val LINE_SPAN = Regex("""^span[ \t\r\n\f]+([1-9][0-9]*)$""", RegexOption.IGNORE_CASE)
        private val PX_VAL = Regex("""^([0-9]+(?:\.[0-9]+)?)px$""", RegexOption.IGNORE_CASE)
        private val EM_VAL = Regex("""^([0-9]+(?:\.[0-9]+)?)em$""", RegexOption.IGNORE_CASE)
        private val MODELLED_ROW_ATOM = Regex("""^(?:auto|0|0fr|[0-9]+(?:\.[0-9]+)?(?:px|em)|fit-content\(\s*100%\s*\))$""", RegexOption.IGNORE_CASE)

        /** True when every token of [raw] is a row track [parseRowTracks] models accurately. */
        internal fun isModelledRowTracks(raw: String): Boolean {
            val s = raw.trim()
            if (s.isEmpty() || s.equals("none", ignoreCase = true)) return true
            fun split(text: String): List<String> {
                val parts = ArrayList<String>()
                val cur = StringBuilder()
                var depth = 0
                for (c in text) {
                    when {
                        c == '(' -> { depth++; cur.append(c) }
                        c == ')' -> { depth--; cur.append(c) }
                        c in " \t\r\n\u000c" && depth == 0 -> if (cur.isNotEmpty()) { parts += cur.toString(); cur.clear() }
                        else -> cur.append(c)
                    }
                }
                if (cur.isNotEmpty()) parts += cur.toString()
                return parts
            }
            return split(s).all { tok ->
                val m = REPEAT.find(tok)
                if (m != null) split(m.groupValues[2].trim()).all { MODELLED_ROW_ATOM.matches(it) }
                else MODELLED_ROW_ATOM.matches(tok)
            }
        }

        /**
         * Parses CSS `grid-template-areas` per CSS Grid Level 1 §7.3. Returns null when blank, `none`, malformed,
         * rows have different lengths, or any named area is non-rectangular (CSS ignores invalid declarations).
         */
        internal fun parseAreas(raw: String?): List<List<String>>? {
            val s = raw?.trim().orEmpty()
            if (s.isEmpty() || s.equals("none", ignoreCase = true)) return null
            val rows = QUOTED.findAll(s).map { m ->
                (m.groupValues[1].ifEmpty { m.groupValues[2] }).trim().split(WS).filter { it.isNotEmpty() }.map { tok ->
                    if (tok.all { it == '.' }) "." else tok
                }
            }.toList()
            if (rows.isEmpty() || rows.any { it.isEmpty() } || QUOTED.replace(s, "").isNotBlank()) return null
            val cols = rows[0].size
            if (rows.any { it.size != cols }) return null
            for (row in rows) {
                for (tok in row) {
                    if (tok != "." && tok.any { !isNameCodePoint(it) }) return null
                }
            }
            for (name in rows.flatten().toSet()) {
                if (name == ".") continue
                val cells = rows.flatMapIndexed { r, row -> row.mapIndexedNotNull { c, n -> if (n == name) r to c else null } }
                val r0 = cells.minOf { it.first }; val r1 = cells.maxOf { it.first }
                val c0 = cells.minOf { it.second }; val c1 = cells.maxOf { it.second }
                if (cells.size != (r1 - r0 + 1) * (c1 - c0 + 1)) return null
            }
            return rows
        }

        private fun isNameCodePoint(c: Char): Boolean =
            c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-' || c.code >= 0x80

        /** Parses `view_layout.grid-area` into [AreaPlacement]. */
        internal fun parseGridArea(raw: String?): AreaPlacement {
            val s = raw?.trim().orEmpty()
            if (s.isEmpty() || s.equals("auto", ignoreCase = true)) return AreaPlacement.Auto
            if ('/' in s) {
                val parts = s.split('/').map { it.trim() }
                if (parts.size !in 2..4) return AreaPlacement.Auto
                val rStart = LINE_INT.find(parts[0])?.groupValues?.get(1)?.toIntOrNull() ?: return AreaPlacement.Auto
                val cStart = LINE_INT.find(parts[1])?.groupValues?.get(1)?.toIntOrNull() ?: return AreaPlacement.Auto
                fun parseEnd(p: String?): LineEnd? {
                    if (p == null || p.equals("auto", ignoreCase = true)) return null
                    LINE_INT.find(p)?.groupValues?.get(1)?.toIntOrNull()?.let { return LineEnd.Line(it) }
                    LINE_SPAN.find(p)?.groupValues?.get(1)?.toIntOrNull()?.let { return LineEnd.Span(it) }
                    return null
                }
                return AreaPlacement.Lines(rStart, cStart, parseEnd(parts.getOrNull(2)), parseEnd(parts.getOrNull(3)))
            }
            return AreaPlacement.Named(s)
        }

        /** Parses CSS `grid-template-rows` into [RowTrack]s. */
        internal fun parseRowTracks(raw: String?, emFontDp: Float): List<RowTrack> {
            val s = raw?.trim().orEmpty()
            if (s.isEmpty() || s.equals("none", ignoreCase = true)) return emptyList()
            val out = ArrayList<RowTrack>()
            fun split(text: String): List<String> {
                val parts = ArrayList<String>()
                val cur = StringBuilder()
                var depth = 0
                for (c in text) {
                    when {
                        c == '(' -> { depth++; cur.append(c) }
                        c == ')' -> { depth--; cur.append(c) }
                        c in " \t\r\n\u000c" && depth == 0 -> if (cur.isNotEmpty()) { parts += cur.toString(); cur.clear() }
                        else -> cur.append(c)
                    }
                }
                if (cur.isNotEmpty()) parts += cur.toString()
                return parts
            }
            fun parseOne(tok: String): RowTrack = when {
                tok == "0" || tok.equals("0px", ignoreCase = true) || tok.equals("0em", ignoreCase = true) -> RowTrack(0f)
                PX_VAL.matches(tok) -> RowTrack(PX_VAL.find(tok)!!.groupValues[1].toFloat())
                EM_VAL.matches(tok) -> RowTrack(EM_VAL.find(tok)!!.groupValues[1].toFloat() * emFontDp)
                else -> RowTrack(null) // auto, 0fr, fit-content(100%)
            }
            for (tok in split(s)) {
                val m = REPEAT.find(tok)
                if (m != null) {
                    val n = m.groupValues[1].toInt().coerceIn(1, 24)
                    val inner = split(m.groupValues[2].trim()).map(::parseOne)
                    repeat(n) { out += inner }
                } else {
                    out += parseOne(tok)
                }
            }
            return out
        }

        /**
         * Places all [items] per CSS Grid §8.3 and §8.5: explicit items (`Named`, `Lines`) first, then sparse
         * row-major auto-placement into unoccupied cells (including `.` unnamed cells).
         */
        internal fun placeItems(
            areas: List<List<String>>?,
            explicitCols: Int,
            explicitRows: Int,
            items: List<ItemSpec>,
        ): Placement {
            val expCols = max(explicitCols, areas?.firstOrNull()?.size ?: 0).coerceAtLeast(1)
            val expRows = max(explicitRows, areas?.size ?: 0)
            val areaMap = HashMap<String, AreaRect>()
            if (areas != null) {
                for (name in areas.flatten().toSet()) {
                    if (name == ".") continue
                    var r0 = Int.MAX_VALUE; var r1 = -1; var c0 = Int.MAX_VALUE; var c1 = -1
                    areas.forEachIndexed { r, row ->
                        row.forEachIndexed { c, n ->
                            if (n == name) {
                                if (r < r0) r0 = r; if (r > r1) r1 = r
                                if (c < c0) c0 = c; if (c > c1) c1 = c
                            }
                        }
                    }
                    areaMap[name] = AreaRect(r0, c0, r1 + 1, c1 + 1)
                }
            }

            var totalCols = expCols
            var totalRows = expRows
            val rects = arrayOfNulls<AreaRect>(items.size)
            val occupied = ArrayList<BooleanArray>()
            fun ensureSize(r: Int, c: Int) {
                if (c > totalCols) {
                    totalCols = c
                    for (i in occupied.indices) occupied[i] = occupied[i].copyOf(totalCols)
                }
                if (r > totalRows) totalRows = r
                while (occupied.size < r) occupied += BooleanArray(totalCols)
            }
            fun mark(rect: AreaRect) {
                ensureSize(rect.r1, rect.c1)
                for (r in rect.r0 until rect.r1) for (c in rect.c0 until rect.c1) occupied[r][c] = true
            }
            fun isFree(r: Int, c: Int, span: Int): Boolean {
                val row = occupied.getOrNull(r) ?: return true
                for (k in c until c + span) if (k < row.size && row[k]) return false
                return true
            }
            fun resolveLine(line: Int, exp: Int): Int = if (line > 0) line - 1 else (exp + 1 + line).coerceAtLeast(0)

            // Pass 1: explicitly placed items.
            for (i in items.indices) {
                when (val a = items[i].area) {
                    is AreaPlacement.Named -> {
                        val rect = areaMap[a.name] ?: AreaRect(expRows + 1, expCols + 1, expRows + 2, expCols + 2)
                        rects[i] = rect
                        mark(rect)
                    }
                    is AreaPlacement.Lines -> {
                        val rowBase = expRows.coerceAtLeast(1)
                        var r0 = resolveLine(a.rStart, rowBase)
                        var c0 = resolveLine(a.cStart, expCols)
                        var r1 = when (val re = a.rEnd) {
                            is LineEnd.Line -> resolveLine(re.n, rowBase)
                            is LineEnd.Span -> r0 + re.count
                            null -> r0 + 1
                        }
                        var c1 = when (val ce = a.cEnd) {
                            is LineEnd.Line -> resolveLine(ce.n, expCols)
                            is LineEnd.Span -> c0 + ce.count
                            null -> c0 + 1
                        }
                        if (r1 < r0) { val tmp = r0; r0 = r1; r1 = tmp }
                        if (c1 < c0) { val tmp = c0; c0 = c1; c1 = tmp }
                        if (r1 == r0) r1 = r0 + 1
                        if (c1 == c0) c1 = c0 + 1
                        val rect = AreaRect(r0, c0, r1, c1)
                        rects[i] = rect
                        mark(rect)
                    }
                    AreaPlacement.Auto -> Unit
                }
            }

            // Pass 2: sparse row-major auto-placement (items without grid-area, filling `.` and other free cells).
            var cr = 0
            var cc = 0
            for (i in items.indices) {
                if (rects[i] != null) continue
                val span = items[i].colSpan.coerceIn(1, totalCols)
                val pinnedCol = items[i].colStart?.coerceIn(0, totalCols - span)
                if (pinnedCol != null) {
                    if (pinnedCol < cc) cr++
                    while (!isFree(cr, pinnedCol, span)) cr++
                    val rect = AreaRect(cr, pinnedCol, cr + 1, pinnedCol + span)
                    rects[i] = rect
                    mark(rect)
                    cc = pinnedCol + span
                } else {
                    while (true) {
                        while (cc + span <= totalCols && !isFree(cr, cc, span)) cc++
                        if (cc + span <= totalCols) break
                        cr++
                        cc = 0
                    }
                    val rect = AreaRect(cr, cc, cr + 1, cc + span)
                    rects[i] = rect
                    mark(rect)
                    cc += span
                }
            }

            return Placement(
                totalRows = totalRows.coerceAtLeast(1),
                totalCols = totalCols.coerceAtLeast(1),
                rects = rects.map { it!! },
            )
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
