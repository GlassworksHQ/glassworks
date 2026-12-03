/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.VitroFailures
import dev.glassworks.engine.vitro.model.AreaCardConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HaConfigErrors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * A CSS grid with `grid-auto-flow: row` and `grid-auto-rows: auto`, as Home Assistant's sections view and grid sections
 * use it (`hui-grid-section.ts`, `hui-sections-view.ts`, frontend 20261028.5): [columns] equal columns with [colGap] /
 * [rowGap] between them. Each child spans [LayoutParams.span] columns and [LayoutParams.rowSpan] rows, and is placed by
 * CSS's sparse auto-placement ([HaCssGrid.place]): from the cursor on, the first cell where it fits, never before the
 * card ahead of it. Rows are sized by CSS's track sizing for `auto` rows ([HaCssGrid.rows]): a card that spans several
 * rows (a Mushroom card with controls, two rows) grows only the rows that have room, so the cards beside it stack up
 * in the rows it spans, as in HA. With [stretch] a card without a fixed height grows to its grid area
 * (`align-self: stretch`, a grid section's cards); without it it keeps its own (the sections themselves). GONE
 * children take no space, so hidden cards and sections leave no gap. [maxContentWidth] caps the content box, which is
 * then centered, like the view's `max-width` with `margin: 0 auto`.
 */
class HaGridLayout(
    context: Context,
    columns: Int,
    private val colGap: Int,
    private val rowGap: Int,
    private val stretch: Boolean,
) : ViewGroup(context) {
    var maxContentWidth: Int = Int.MAX_VALUE
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    /**
     * The number of columns. HA's sections view changes it as sections come and go (`--content-column-count` follows the
     * span of the sections still shown), and a section's own grid follows the span it gets: a child that spans the whole
     * grid ([LayoutParams.full]) and a span past the new count follow it.
     */
    var columns: Int = columns
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    /**
     * Called after a child's visibility changed from a card's conditions ([childVisibilityChanged]): the sections view
     * drops a section whose cards are all hidden, and counts its columns again.
     */
    var onChildVisibilityChanged: (() -> Unit)? = null

    /** A child was shown or hidden (`hidden` on a card, `display: none`): what depends on which children show re-checks. */
    fun childVisibilityChanged() {
        onChildVisibilityChanged?.invoke()
    }

    // CSS `overflow: visible`: a card's content may paint past its cell (the clock's digits do), so cells don't clip.
    init { clipChildren = false; clipToPadding = false }

    /**
     * [span] columns and [rowSpan] rows (`grid-row: span var(--row-size, 1)`); [fixedHeight] px for a card with a fixed
     * number of grid rows (`.fit-rows`), else its own height. A [full]-width child (`columns: full`) spans every
     * column the grid has, whatever its [span] was when it was added.
     */
    class LayoutParams(val span: Int, val fixedHeight: Int? = null, val rowSpan: Int = 1, val full: Boolean = false) :
        ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT) {
        /**
         * The cell's width as GeckoView lays it out (CSS px, NaN until measured): the grid's tracks in whole app units
         * (1/60 CSS px), so a 3-column section's full-width card is 497.8 px, not 498 (36 tracks of 6.05). The child is
         * still laid out in whole device px; what it draws from its exact size (an ECharts chart's clientWidth) reads it.
         */
        var exactWidthCss: Float = Float.NaN
            internal set
    }

    private var rowOf = IntArray(0)
    private var colOf = IntArray(0)
    private var rowTop = IntArray(0)
    private var rowHeight = IntArray(0)
    private var contentLeft = 0
    private var colWidth = 0f

    /** The gap measuring and placing use: the configured one, or less when the gaps alone outgrow the content. */
    private var gap = 0f

    /**
     * A child threw in its measure, layout or draw past its own guards ([CardSurface]'s, or the [ContainedCard] round
     * every other card): the view swaps it for HA's error card, on the next message. Until then, and without a swap,
     * the grid leaves it out of its draw and its layout, so the other cards carry on. The last line: a card's own guard
     * catches first.
     */
    var onChildFailed: ((child: View) -> Unit)? = null

    private val failedChildren = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<View, Boolean>())
    private val main = Handler(Looper.getMainLooper())

    private fun childFailed(child: View, where: String, e: Exception) {
        if (!failedChildren.add(child)) return
        VitroFailures.report(where, (child as? CardSurface)?.cardType, e)
        val swap = onChildFailed ?: return
        main.post { if (child.parent === this) runCatching { swap(child) } }
    }

    /** [block] for [child], whose throw is contained ([childFailed]). */
    private inline fun guard(child: View, where: String, block: () -> Unit) {
        if (child in failedChildren) return
        try {
            block()
        } catch (e: Exception) {
            childFailed(child, where, e)
        }
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (child in failedChildren) return false
        val saved = canvas.saveCount
        return try {
            super.drawChild(canvas, child, drawingTime)
        } catch (e: Exception) {
            canvas.restoreToCount(saved)
            childFailed(child, "draw", e)
            false
        }
    }

    override fun onViewRemoved(child: View) {
        super.onViewRemoved(child)
        failedChildren.remove(child)
    }

    private fun span(child: View): Int {
        val lp = child.layoutParams as? LayoutParams
        return if (lp == null || lp.full) columns else lp.span.coerceIn(1, columns)
    }

    private fun cellWidth(col: Int, span: Int): Int {
        val left = (col * (colWidth + gap)).roundToInt()
        val right = ((col + span) * (colWidth + gap) - gap).roundToInt()
        return (right - left).coerceAtLeast(0)
    }

    private var rowSpanOf = IntArray(0)

    private fun rowSpan(child: View): Int = ((child.layoutParams as? LayoutParams)?.rowSpan ?: 1).coerceAtLeast(1)

    /** The height of a grid area [span] rows tall from [row]: the rows and the gaps between them. */
    private fun areaHeight(row: Int, span: Int): Int {
        val last = row + span - 1
        return rowTop[last] + rowHeight[last] - rowTop[row]
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val avail = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val content = min(avail, maxContentWidth)
        contentLeft = paddingLeft + (avail - content) / 2
        gap = if (columns > 1 && (columns - 1) * colGap > content) content.toFloat() / (columns - 1) else colGap.toFloat()
        colWidth = (content - (columns - 1) * gap).coerceAtLeast(0f) / columns
        // GeckoView's tracks are whole app units (1/60 CSS px), cut down from the fraction ([LayoutParams.exactWidthCss]).
        val density = resources.displayMetrics.density
        // Within a thousandth of an app unit is whole: 7.75 px / 1.5 * 60 is 309.99998 in Float, and 310 in CSS.
        val trackCss = (floor(colWidth.toDouble() / density * 60.0 + 1e-3) / 60.0).toFloat()
        val n = childCount
        val shown = (0 until n).filter { getChildAt(it).visibility != GONE }
        val spans = shown.map { span(getChildAt(it)) to rowSpan(getChildAt(it)) }
        val cells = HaCssGrid.place(columns, spans)
        rowOf = IntArray(n) { -1 }
        colOf = IntArray(n)
        rowSpanOf = IntArray(n) { 1 }
        val items = ArrayList<HaCssGrid.Item>(shown.size)
        shown.forEachIndexed { k, i ->
            val child = getChildAt(i)
            val (row, col) = cells[k]
            rowOf[i] = row
            colOf[i] = col
            rowSpanOf[i] = spans[k].second
            val lp = child.layoutParams as? LayoutParams
            val fixed = lp?.fixedHeight
            // A 0 px slot (`rows: 0`): the `.card` cell is 0 px, but `ha-card` inside it can't be shorter than its own
            // borders (its minimum height), which overflow the cell into the gap below; the row stays 0 px.
            val hs = fixed?.let { MeasureSpec.makeMeasureSpec(if (it == 0) child.minimumHeight else it, MeasureSpec.EXACTLY) }
                ?: MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            val span = spans[k].first
            (child.layoutParams as? LayoutParams)?.exactWidthCss = span * trackCss + (span - 1) * gap / density
            guard(child, "measure") { child.measure(MeasureSpec.makeMeasureSpec(cellWidth(col, span), MeasureSpec.EXACTLY), hs) }
            items += HaCssGrid.Item(row, spans[k].second, fixed ?: child.measuredHeight)
        }
        val rowCount = cells.withIndex().maxOfOrNull { (k, c) -> c.first + spans[k].second } ?: 0
        rowHeight = HaCssGrid.rows(rowCount, items, rowGap)
        rowTop = IntArray(rowHeight.size)
        var y = paddingTop
        for (r in rowHeight.indices) {
            rowTop[r] = y
            y += rowHeight[r] + if (r < rowHeight.lastIndex) rowGap else 0
        }
        if (stretch) {
            for (i in shown) {
                val child = getChildAt(i)
                if ((child.layoutParams as? LayoutParams)?.fixedHeight != null) continue
                val area = areaHeight(rowOf[i], rowSpanOf[i])
                if (child.measuredHeight < area) {
                    guard(child, "measure") {
                        child.measure(
                            MeasureSpec.makeMeasureSpec(child.measuredWidth, MeasureSpec.EXACTLY),
                            MeasureSpec.makeMeasureSpec(area, MeasureSpec.EXACTLY),
                        )
                    }
                }
            }
        }
        // The parent's height constraint holds (EXACTLY, AT_MOST); UNSPECIFIED (a scroller) gets the whole content.
        setMeasuredDimension(width, resolveSize(y + paddingBottom, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (i >= rowOf.size || rowOf[i] < 0 || child.visibility == GONE) continue
            val x = contentLeft + (colOf[i] * (colWidth + gap)).roundToInt()
            val y = rowTop[rowOf[i]]
            guard(child, "layout") { child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight) }
        }
    }

    override fun generateDefaultLayoutParams(): ViewGroup.LayoutParams = LayoutParams(columns)
    override fun checkLayoutParams(p: ViewGroup.LayoutParams?): Boolean = p is LayoutParams
    override fun generateLayoutParams(p: ViewGroup.LayoutParams?): ViewGroup.LayoutParams = LayoutParams(columns)
}

/**
 * The parts of CSS Grid (Level 1) that HA's grids use, for `auto` rows and items that hold only their own height: the
 * sparse auto-placement of items with an auto position (§8.5, `grid-auto-flow: row`), and the track sizing of `auto`
 * rows in a grid whose height is its content (§11.5, then §11.6's maximize step with indefinite free space).
 */
object HaCssGrid {
    /** An item [span] rows tall from [row], whose content is [height] px. */
    data class Item(val row: Int, val span: Int, val height: Int)

    /**
     * Each item's (row, column), for items given as (columns, rows) spans: the placement cursor starts at the first
     * cell; an item goes to the first column from the cursor where its area overlaps no placed item, else the cursor
     * moves to the next row's first column. The cursor then moves past the item, so no later item goes before it.
     */
    fun place(columns: Int, spans: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
        val taken = ArrayList<BooleanArray>()
        fun free(r: Int, c: Int, cs: Int, rs: Int): Boolean {
            for (rr in r until r + rs) {
                val row = taken.getOrNull(rr) ?: continue
                for (cc in c until c + cs) if (row[cc]) return false
            }
            return true
        }
        var cr = 0
        var cc = 0
        return spans.map { (rawCs, rawRs) ->
            val cs = rawCs.coerceIn(1, columns)
            val rs = rawRs.coerceAtLeast(1)
            while (true) {
                while (cc + cs <= columns && !free(cr, cc, cs, rs)) cc++
                if (cc + cs <= columns) break
                cr++
                cc = 0
            }
            while (taken.size < cr + rs) taken += BooleanArray(columns)
            for (rr in cr until cr + rs) for (c in cc until cc + cs) taken[rr][c] = true
            (cr to cc).also { cc += cs }
        }
    }

    /**
     * The heights of [count] `auto` rows with [gap] px between them, for [items] whose minimum and maximum content
     * contributions are both their height (a block's are). Items one row tall size their row (its base size and growth
     * limit). Then, by span, the items that span several rows add what they lack: to the base sizes first, equally among
     * the rows still under their growth limit (a row nothing sizes has none), then past those limits, equally; then to
     * the growth limits, equally among the rows that have none yet. A row nothing sized is its base size; every row ends
     * at its growth limit, since the grid's height is its content.
     */
    fun rows(count: Int, items: List<Item>, gap: Int): IntArray {
        val inf = Double.POSITIVE_INFINITY
        val base = DoubleArray(count)
        val limit = DoubleArray(count) { inf }
        for (item in items) if (item.span == 1 && item.row < count) {
            val h = item.height.toDouble()
            base[item.row] = max(base[item.row], h)
            limit[item.row] = if (limit[item.row] == inf) h else max(limit[item.row], h)
        }
        for (r in 0 until count) if (limit[r] < base[r]) limit[r] = base[r]
        val spanning = items.filter { it.span > 1 && it.row + it.span <= count }.groupBy { it.span }.toSortedMap()
        for ((_, group) in spanning) {
            // §11.5.1 for the base sizes: up to each row's growth limit, then past it.
            val planned = DoubleArray(count)
            for (item in group) {
                val tracks = item.row until item.row + item.span
                var space = item.height - tracks.sumOf { t -> base[t] } - gap.toDouble() * (item.span - 1)
                if (space <= 0) continue
                val inc = DoubleArray(count)
                while (space > 1e-9) {
                    val open = tracks.filter { t -> base[t] + inc[t] < limit[t] - 1e-9 }
                    if (open.isEmpty()) break
                    val share = space / open.size
                    for (t in open) {
                        val add = min(share, limit[t] - base[t] - inc[t])
                        inc[t] += add
                        space -= add
                    }
                }
                if (space > 1e-9) for (t in tracks) inc[t] += space / item.span
                for (t in tracks) planned[t] = max(planned[t], inc[t])
            }
            for (r in 0 until count) {
                base[r] += planned[r]
                if (limit[r] < base[r]) limit[r] = base[r]
            }
            // The growth limits: a row with none yet takes the share; past that, every row spanned.
            val plannedLimit = DoubleArray(count)
            for (item in group) {
                val tracks = item.row until item.row + item.span
                fun affected(t: Int) = if (limit[t] == inf) base[t] else limit[t]
                val space = item.height - tracks.sumOf { t -> affected(t) } - gap.toDouble() * (item.span - 1)
                if (space <= 0) continue
                val open = tracks.filter { t -> limit[t] == inf }.ifEmpty { tracks.toList() }
                for (t in open) plannedLimit[t] = max(plannedLimit[t], space / open.size)
            }
            for (r in 0 until count) {
                if (limit[r] == inf) {
                    if (plannedLimit[r] > 0) limit[r] = base[r] + plannedLimit[r]
                } else {
                    limit[r] += plannedLimit[r]
                }
            }
        }
        return IntArray(count) { r -> (if (limit[r] == inf) base[r] else limit[r]).roundToInt() }
    }
}

/**
 * The size of a card in a grid section, as HA computes it (`hui-card.getGridOptions()`): the card's own
 * `grid_options` (or the old `layout_options`) over the defaults its type reports. [columns] is in 12ths of a
 * section column, null for `"full"`; [rows] is the grid rows the card spans, or null for `auto`. [rowSize] is HA's
 * `--row-size`, which a fixed-rows slot's height follows (`rowSize * (row height + gap) - gap`): [rows] itself, or a
 * fraction a card may answer (Bubble Card's separator is 0.8 rows, its horizontal buttons stack 1.3), where the slot
 * spans one row (`grid-row: span 1.3` isn't valid CSS, so the browser spans one) and is that much of a row tall.
 */
data class HaGridSize(val columns: Int?, val rows: Int?, val rowSize: Double? = rows?.toDouble()) {
    /** What a card spec's grid arm reads: [minimums]' and [defaults]' parameters and locals, for [card]. */
    internal class GridProbe(val card: CardConfig, val state: dev.glassworks.engine.vitro.data.EntityState?) {
        val raw: org.json.JSONObject = card.raw
        fun tileFeatureLayout(raw: org.json.JSONObject): Pair<Boolean, Int> = HaGridSize.tileFeatureLayout(raw)
        fun featureRows(raw: org.json.JSONObject): Int = HaGridSize.featureRows(raw)
        fun buttonHasIconAndText(raw: org.json.JSONObject): Boolean = HaGridSize.buttonHasIconAndText(raw)
        fun mushroomGrid(type: String, raw: org.json.JSONObject, s: dev.glassworks.engine.vitro.data.EntityState?): Triple<Int, Int, Int> =
            HaGridSize.mushroomGrid(type, raw, s)
    }

    companion object {
        /** The keys of HA's `LovelaceGridOptions`: what a card's `getGridOptions()` and a config's `grid_options` hold. */
        internal val GRID_KEYS = listOf("columns", "rows", "min_columns", "max_columns", "min_rows", "max_rows")

        /**
         * hui-error-card's `getGridOptions()`: what a card whose config its own `setConfig` refused (HA's
         * createCardElement shows the error card in its place) answers in a sections grid.
         */
        internal fun errorCardOptions(): org.json.JSONObject =
            org.json.JSONObject().put("columns", 6).put("rows", 1).put("min_columns", 6).put("min_rows", 1)

        /**
         * [state] is the card's entity's (when it has one): some cards' rows depend on what it supports. [element] is
         * what the card itself answered to `getGridOptions()` in its island (hui-card's `getElementGridOptions`,
         * [dev.glassworks.engine.vitro.compat.IslandCardSizes.gridOptions]): it replaces the type's defaults Vitro
         * ports, as HA asks the card. Null (a card Vitro draws, or an island that hasn't said yet): the ports.
         */
        fun of(
            card: CardConfig,
            state: dev.glassworks.engine.vitro.data.EntityState? = null,
            element: org.json.JSONObject? = dev.glassworks.engine.vitro.compat.IslandCardSizes.gridOptions(card.raw),
        ): HaGridSize {
            val raw = card.raw
            // hui-card.getGridOptions: the card type's options ({columns, rows, min_columns, min_rows}), overridden key by
            // key by the config's: `grid_options`, else the old `layout_options` migrated (columns and their bounds x 3).
            val merged = HashMap<String, Any?>()
            if (element != null) {
                // computeCardGridSize's defaults for what the card leaves out: 12 columns, "auto" rows.
                for (k in GRID_KEYS) if (element.has(k) && !element.isNull(k)) merged[k] = element.opt(k)
                if (merged["columns"] == null) merged["columns"] = 12
                if (merged["rows"] == null) merged["rows"] = "auto"
            } else {
                val default = defaults(card, state)
                val typeMin = minimums(card, state)
                merged["columns"] = default.columns ?: "full"
                merged["rows"] = default.rows ?: "auto"
                typeMin.columns?.let { merged["min_columns"] = it }
                typeMin.rows?.let { merged["min_rows"] = it }
            }
            val g = raw.optJSONObject("grid_options")
            val legacy = raw.optJSONObject("layout_options")
            if (g != null) {
                for (k in GRID_KEYS) if (g.has(k)) merged[k] = g.opt(k)
            } else if (legacy != null) {
                fun times3(v: Any?): Any? = (v as? Number)?.let { it.toDouble() * 3 } ?: v
                if (legacy.has("grid_columns")) merged["columns"] = times3(legacy.opt("grid_columns"))
                if (legacy.has("grid_max_columns")) merged["max_columns"] = times3(legacy.opt("grid_max_columns"))
                if (legacy.has("grid_min_columns")) merged["min_columns"] = times3(legacy.opt("grid_min_columns"))
                if (legacy.has("grid_rows")) merged["rows"] = legacy.opt("grid_rows")
                if (legacy.has("grid_max_rows")) merged["max_rows"] = legacy.opt("grid_max_rows")
                if (legacy.has("grid_min_rows")) merged["min_rows"] = legacy.opt("grid_min_rows")
            }
            fun bound(k: String): Int? = (merged[k] as? Number)?.toInt()
            val cols: Any? = merged["columns"]
            val rows: Any? = merged["rows"]
            // conditionalClamp: each bound only when it's set.
            val minCols = bound("min_columns")
            val maxCols = bound("max_columns")
            val minRows = bound("min_rows")
            val maxRows = bound("max_rows")
            val c = when (cols) {
                is Number -> cols.toInt().let { v -> v.coerceAtLeast(minCols ?: 1).let { maxCols?.let { m -> minOf(it, m) } ?: it } }.coerceIn(1, 48)
                else -> null
            }
            val exact = (rows as? Number)?.toDouble()?.takeIf { it.isFinite() }
            if (exact != null && exact != Math.floor(exact)) {
                // A fraction of a row (Bubble Card's 0.8 and 1.3): HA's conditionalClamp, each bound only when it's set.
                var size: Double = exact
                minRows?.let { size = maxOf(size, it.toDouble()) }
                maxRows?.let { size = minOf(size, it.toDouble()) }
                if (size <= 0) return HaGridSize(c, null)
                if (size == Math.floor(size)) return HaGridSize(c, size.toInt())
                return HaGridSize(c, 1, size)
            }
            val r = when (rows) {
                is Number -> rows.toInt().let { v -> v.coerceAtLeast(minRows ?: 1).let { maxRows?.let { m -> minOf(it, m) } ?: it } }
                else -> null
            }
            // No rows at all (a Mushroom template card with no icon, picture, primary, secondary or feature: it renders
            // only its `ha-card`, and `getGridOptions` answers `rows: 0` and no `min_rows`): hui-grid-section's
            // `.fit-rows` height is `0 * (row + gap) - gap`, which CSS clamps to 0, and `grid-row: span 0` isn't valid,
            // so the card spans one auto row: a 0 px cell between two gaps, with the card's two borders drawn over it
            // ([HaGridLayout]). HA's computeCardGridSize clamps only to the bounds the card gives.
            if ((rows as? Number)?.toDouble() == 0.0 && minRows == null) return HaGridSize(c, 1, 0.0)
            return HaGridSize(c, r?.takeIf { it > 0 })
        }

        /**
         * hui-tile-card's `_featurePosition` and `computeCardFeatureRows`: whether the features sit inline (never on a
         * vertical tile, and only with at least one feature), and how many rows the ones below take: one per feature at the
         * bottom, else `ceil(below / min(below, 2))` for the features after the inline one.
         */
        internal fun tileFeatureLayout(raw: org.json.JSONObject): Pair<Boolean, Int> {
            val features = raw.optJSONArray("features")?.length() ?: 0
            val inline = features > 0 && !raw.optBoolean("vertical", false) && raw.optString("features_position") == "inline"
            if (!inline) return false to features
            val below = features - 1
            val columns = minOf(below, 2).coerceAtLeast(1)
            return true to (below + columns - 1) / columns
        }

        /** A state-control card's rows for its `features`: `Math.ceil(features.length * 2 / 3)`. */
        private fun featureRows(raw: org.json.JSONObject): Int = ((raw.optJSONArray("features")?.length() ?: 0) * 2 + 2) / 3

        /** Mushroom 5.3.0's cards that extend `MushroomBaseCard` and keep its `getGridOptions`. */
        internal val MUSHROOM_BASE_CARDS = setOf(
            "custom:mushroom-entity-card", "custom:mushroom-light-card", "custom:mushroom-fan-card",
            "custom:mushroom-cover-card", "custom:mushroom-person-card", "custom:mushroom-lock-card",
            "custom:mushroom-media-player-card", "custom:mushroom-climate-card", "custom:mushroom-vacuum-card",
            "custom:mushroom-humidifier-card", "custom:mushroom-number-card", "custom:mushroom-select-card",
            "custom:mushroom-alarm-control-panel-card", "custom:mushroom-update-card",
        )

        /** Mushroom's `isActive` (`ha/data/entity.ts`): what a card with collapsible controls shows its controls for. */
        internal fun mushroomIsActive(s: dev.glassworks.engine.vitro.data.EntityState): Boolean {
            val domain = s.entityId.substringBefore('.')
            if (domain in setOf("button", "input_button", "scene")) return s.state != "unavailable"
            if (s.state in setOf("unavailable", "unknown", "off")) return false
            return when (domain) {
                "cover", "valve" -> s.state !in setOf("closed", "closing")
                "device_tracker", "person" -> s.state != "not_home"
                "media_player" -> s.state != "standby"
                "vacuum" -> s.state !in setOf("idle", "docked", "paused")
                "plant" -> s.state == "problem"
                else -> true
            }
        }

        /**
         * Each Mushroom 5.3.0 card's `hasControls`. The light, cover, climate, vacuum and update cards read their state
         * object, and have none without one ([stateless]: `if (!this._stateObj) return []`); the fan, humidifier, media
         * player and alarm cards read only their config; the lock, number and select cards always have controls, the
         * entity and person cards never. With a state that isn't known yet ([s] null, not [stateless]), the light,
         * cover and climate read as any option on ([mushroomHasControls]).
         */
        internal fun mushroomCardHasControls(type: String, raw: org.json.JSONObject, s: dev.glassworks.engine.vitro.data.EntityState?, stateless: Boolean = false): Boolean = when (type) {
            "custom:mushroom-light-card", "custom:mushroom-cover-card", "custom:mushroom-climate-card" ->
                !stateless && mushroomHasControls(type, raw, s)
            // vacuum-card.ts: `isCommandsControlSupported`, a configured command one of whose buttons the vacuum
            // supports (VACUUM_BUTTONS: on_off TURN_ON 1 or TURN_OFF 2, start_pause START 8192 or PAUSE 4, stop 8,
            // clean_spot 1024, locate 512, return_home 16). With no state yet, any configured command.
            "custom:mushroom-vacuum-card" -> !stateless && raw.optJSONArray("commands").let { cmds ->
                val listed = (0 until (cmds?.length() ?: 0)).map { cmds!!.optString(it) }
                if (s == null) listed.isNotEmpty() else {
                    val f = (s.attributes["supported_features"] as? Number)?.toInt() ?: 0
                    val masks = mapOf("on_off" to 3, "start_pause" to (8192 or 4), "stop" to 8, "clean_spot" to 1024, "locate" to 512, "return_home" to 16)
                    listed.any { c -> masks[c]?.let { f and it != 0 } == true }
                }
            }
            // update-card.ts: `show_buttons_control` and an entity that supports INSTALL (1).
            "custom:mushroom-update-card" -> !stateless && raw.optBoolean("show_buttons_control") &&
                (s == null || ((s.attributes["supported_features"] as? Number)?.toInt() ?: 0) and 1 != 0)
            // fan-card.ts: any of its three options, whatever the fan supports.
            "custom:mushroom-fan-card" -> raw.optBoolean("show_percentage_control") || raw.optBoolean("show_oscillate_control") ||
                raw.optBoolean("show_direction_control")
            "custom:mushroom-entity-card", "custom:mushroom-person-card" -> false
            else -> mushroomHasControls(type, raw, s)
        }

        /**
         * `MushroomBaseCard.getGridOptions` (Mushroom 5.3.0, `utils/base-card.ts`): (columns, rows, min_columns), with
         * `min_rows` its rows. A row for the icon or info and one for the controls (vertical: one each for the icon, the
         * info and the controls); horizontal is one 12-column row; a card with neither controls nor info is 3 x 1.
         * Collapsible controls count only while the entity is active ([mushroomIsActive]).
         */
        internal fun mushroomGrid(type: String, raw: org.json.JSONObject, s: dev.glassworks.engine.vitro.data.EntityState?): Triple<Int, Int, Int> {
            fun opt(k: String) = if (raw.has(k) && !raw.isNull(k)) raw.optString(k) else null
            // computeAppearance: `layout ?? (vertical ? "vertical" : "default")`; the infos and icon `||` their defaults.
            val layout = opt("layout") ?: if (raw.optBoolean("vertical", false)) "vertical" else "default"
            val primary = opt("primary_info")?.ifEmpty { null } ?: if (raw.optBoolean("hide_name")) "none" else "name"
            val secondary = opt("secondary_info")?.ifEmpty { null } ?: if (raw.optBoolean("hide_state")) "none" else "state"
            val icon = opt("icon_type")?.ifEmpty { null } ?: if (raw.optBoolean("hide_icon")) "none" else "icon"
            val collapsible = raw.has("collapsible_controls") && raw.optBoolean("collapsible_controls")
            val hasInfo = primary != "none" || secondary != "none"
            val hasIcon = icon != "none"
            val active = s != null && mushroomIsActive(s)
            val controls = mushroomCardHasControls(type, raw, s) && (!collapsible || active)
            var rows = 0
            var columns = 6
            var minColumns = 4
            when (layout) {
                "vertical" -> {
                    rows += (if (hasIcon) 1 else 0) + (if (hasInfo) 1 else 0) + (if (controls) 1 else 0)
                    minColumns = 2
                }
                "horizontal" -> { rows = 1; columns = 12 }
                "default" -> rows += (if (hasInfo || hasIcon) 1 else 0) + (if (controls) 1 else 0)
            }
            if (!controls && !hasInfo) { columns = 3; rows = 1; minColumns = 2 }
            return Triple(columns, maxOf(rows, 1), minColumns)
        }

        /** The minimum size a card type reports from `getGridOptions()`: entity and sensor 6 x 2, the graphs 6 wide. */
        fun minimums(card: CardConfig, state: dev.glassworks.engine.vitro.data.EntityState? = null): HaGridSize =
            // A config the card's setConfig refuses is hui-error-card ([HaConfigErrors]): its minimums.
            if (HaConfigErrors.of(card) != null) HaGridSize(6, 1) else when (card.type) {
            // hui-tile-card's getGridOptions: `min_columns` 6 (12 with inline features, 3 when vertical) and `min_rows`
            // its own rows, so a smaller `grid_options` is clamped up to them.
            // A tile without an entity is HA's error card (setConfig threw): hui-error-card's minimums.
            "tile" -> if (card.entity == null) HaGridSize(6, 1) else {
                val (inline, rows) = tileFeatureLayout(card.raw)
                val vertical = card.raw.optBoolean("vertical", false)
                HaGridSize(if (vertical) 3 else if (inline) 12 else 6, 1 + rows + if (vertical) 1 else 0)
            }
            "entity", "sensor", "history-graph" -> HaGridSize(6, 2)
            "statistics-graph" -> HaGridSize(6, 3)
            "thermostat", "humidifier" -> HaGridSize(6, 2 + featureRows(card.raw))
            // hui-error-card: `min_columns: 6, min_rows: 1`.
            ErrorCardView.TYPE -> HaGridSize(6, 1)
            // MushroomBaseCard: `min_rows` its rows, `min_columns` 4 (2 vertical or icon only).
            in MUSHROOM_BASE_CARDS -> mushroomGrid(card.type, card.raw, state).let { (_, rows, minCols) -> HaGridSize(minCols, rows) }
            // hui-button-card: `min_columns` 2, `min_rows` its rows.
            "button", "entity-button" -> HaGridSize(2, if (buttonHasIconAndText(card.raw)) 2 else 1)
            else -> HaGridSize(null, null)
        }

        /** hui-button-card's getGridOptions: 6 x 2 with an icon and a name or state (its defaults: icon, name), else 3 x 1. */
        private fun buttonHasIconAndText(raw: org.json.JSONObject): Boolean =
            raw.optBoolean("show_icon", true) && (raw.optBoolean("show_name", true) || raw.optBoolean("show_state", false))

        /**
         * Whether a Mushroom card draws its row of controls (Mushroom's `hasControls`): an option that is on and that
         * [state]'s entity supports (a brightness control for a light that dims; with no state yet, any option on).
         */
        internal fun mushroomHasControls(type: String, raw: org.json.JSONObject, state: dev.glassworks.engine.vitro.data.EntityState? = null): Boolean = when (type) {
            "custom:mushroom-light-card" -> {
                val modes = (state?.attributes?.get("supported_color_modes") as? List<*>)?.map { it.toString() }
                (raw.optBoolean("show_brightness_control") && (modes == null || modes.any { it != "onoff" })) ||
                    (raw.optBoolean("show_color_temp_control") && (modes == null || "color_temp" in modes)) ||
                    (raw.optBoolean("show_color_control") && (modes == null || modes.any { it in setOf("hs", "rgb", "rgbw", "rgbww", "xy") }))
            }
            "custom:mushroom-fan-card" -> {
                // FanEntityFeature: SET_SPEED 1, OSCILLATE 2, DIRECTION 4.
                val f = (state?.attributes?.get("supported_features") as? Number)?.toInt()
                fun has(bit: Int) = f == null || f and bit != 0
                (raw.optBoolean("show_percentage_control") && has(1)) || (raw.optBoolean("show_oscillate_control") && has(2)) ||
                    (raw.optBoolean("show_direction_control") && has(4))
            }
            "custom:mushroom-cover-card" -> {
                // Mushroom 5.3.0's `_controls`: buttons for a cover with OPEN 1, CLOSE 2 or STOP 8, the position slider
                // with SET_POSITION 4, the tilt one with SET_TILT_POSITION 128 (none without supported_features).
                val f = if (state == null) null else (state.attributes["supported_features"] as? Number)?.toInt() ?: 0
                fun has(bits: Int) = f == null || f and bits != 0
                (raw.optBoolean("show_buttons_control") && has(1 or 2 or 8)) || (raw.optBoolean("show_position_control") && has(4)) ||
                    (raw.optBoolean("show_tilt_position_control") && has(128))
            }
            "custom:mushroom-climate-card" -> {
                // A temperature control with a target to show; the hvac_modes the entity has and the card lists.
                val target = state == null || state.attributes["temperature"] != null ||
                    (state.attributes["target_temp_low"] != null && state.attributes["target_temp_high"] != null)
                val listed = (0 until (raw.optJSONArray("hvac_modes")?.length() ?: 0)).map { raw.optJSONArray("hvac_modes")!!.optString(it) }
                val modes = (state?.attributes?.get("hvac_modes") as? List<*>)?.map { it.toString() }
                (raw.optBoolean("show_temperature_control") && target) || listed.any { modes == null || it in modes }
            }
            "custom:mushroom-humidifier-card" -> raw.optBoolean("show_target_humidity_control")
            "custom:mushroom-vacuum-card" -> (raw.optJSONArray("commands")?.length() ?: 0) > 0
            "custom:mushroom-media-player-card" -> (raw.optJSONArray("media_controls")?.length() ?: 0) > 0 || (raw.optJSONArray("volume_controls")?.length() ?: 0) > 0
            "custom:mushroom-number-card", "custom:mushroom-select-card", "custom:mushroom-lock-card" -> true
            // Mushroom's `hasControls`: `Boolean(config.states?.length)`; without `states` the card has no buttons.
            "custom:mushroom-alarm-control-panel-card" -> (raw.optJSONArray("states")?.length() ?: 0) > 0
            else -> false
        }

        /** What each card type reports from `getGridOptions()` (HA 2026.11, Mushroom 5). */
        fun defaults(card: CardConfig, state: dev.glassworks.engine.vitro.data.EntityState? = null): HaGridSize {
            val raw = card.raw
            // A config the card's setConfig refuses is hui-error-card ([HaConfigErrors]): 6 columns, 1 row.
            if (HaConfigErrors.of(card) != null) return HaGridSize(6, 1)
            return when (card.type) {
                "clock" -> {
                    val size = raw.optString("clock_size", "small")
                    if (raw.optString("clock_style") == "analog") {
                        HaGridSize(6, when (size) { "medium" -> 3; "large" -> 4; else -> 2 })
                    } else {
                        HaGridSize(6, when (size) { "medium", "large" -> 2; else -> 1 })
                    }
                }
                // A tile without an entity is HA's error card: hui-error-card's 6 x 1.
                "tile" -> if (card.entity == null) HaGridSize(6, 1) else {
                    val vertical = raw.optBoolean("vertical", false)
                    // Inline, the first feature sits beside the info; the others go below in up to two columns. HA's
                    // `columns` stays 6, and its `min_columns` of 12 clamps it ([minimums]).
                    val (_, featureRows) = tileFeatureLayout(raw)
                    HaGridSize(6, 1 + featureRows + if (vertical) 1 else 0)
                }
                // hui-error-card's getGridOptions: 6 columns, 1 row.
                ErrorCardView.TYPE -> HaGridSize(6, 1)
                // hui-entity-card's (and so hui-sensor-card's) getGridOptions: 6 columns, 2 rows.
                "entity", "sensor" -> HaGridSize(6, 2)
                // hui-logbook-card's and hui-calendar-card's getGridOptions: 12 columns, 6 rows.
                "logbook", "calendar" -> HaGridSize(12, 6)
                // hui-area-card's getGridOptions: 6 columns; one row for the tile, two more for the picture (not
                // compact), one more for a vertical compact tile. Its features aren't drawn yet, so they add none.
                "area" -> {
                    val compact = AreaCardConfig.displayType(raw) == "compact"
                    HaGridSize(6, 1 + (if (compact) 0 else 2) + (if (compact && raw.optBoolean("vertical", false)) 1 else 0))
                }
                // Measured in HA: the light card spans the section's width.
                "light" -> HaGridSize(12, null)
                // hui-thermostat-card's and hui-humidifier-card's getGridOptions: 12 columns, 5 rows (and two thirds of
                // a row per feature, rounded up).
                "thermostat", "humidifier" -> HaGridSize(12, 5 + featureRows(raw))
                // hui-button-card's getGridOptions (`entity-button` is the same card).
                "button", "entity-button" -> if (buttonHasIconAndText(raw)) HaGridSize(6, 2) else HaGridSize(3, 1)
                // hui-statistic-card: 6 columns, 2 rows.
                "statistic" -> HaGridSize(6, 2)
                // hui-date-card: one row small, two medium or large.
                "date" -> HaGridSize(6, if (raw.optString("date_size") in setOf("medium", "large")) 2 else 1)
                // hui-toggle-group-card, hui-shortcut-card, hui-alert-card: one row, two vertical.
                "toggle-group", "shortcut", "alert" -> HaGridSize(6, if (raw.optBoolean("vertical", false)) 2 else 1)
                // hui-iframe-card: the section's full width, 4 rows.
                "iframe" -> HaGridSize(12, 4)
                // hui-error-card (a `section` card, a config HA rejects): 6 columns, 1 row.
                "section" -> HaGridSize(6, 1)
                // button-card answers only with `section_mode`: 6 columns, 2 rows; otherwise the full width.
                "custom:button-card" -> if (raw.optBoolean("section_mode", false)) HaGridSize(6, 2) else HaGridSize(12, null)
                // Mushroom's empty card: 6 columns, 1 row.
                "custom:mushroom-empty-card" -> HaGridSize(6, 1)
                // Measured in HA: the picture cards span the section's full width at their image's height.
                "picture", "picture-entity", "picture-glance" -> HaGridSize(12, null)
                "heading" -> HaGridSize(null, null)
                // hui-weather-forecast-card's getGridOptions: one row, one for the current conditions, one for the
                // forecast and one more for a daily one.
                "weather-forecast" -> {
                    val current = raw.optBoolean("show_current", true)
                    val forecast = raw.optBoolean("show_forecast", true)
                    HaGridSize(12, 1 + (if (current) 1 else 0) + (if (forecast) 1 + (if (raw.optString("forecast_type") == "daily") 1 else 0) else 0))
                }
                "custom:mushroom-template-card" -> {
                    // template-card.ts getGridOptions: a row with any content, and a vertical card one more when it has
                    // a primary line (or a secondary and no icon); `multiline_secondary` leaves the rows to the content.
                    // A JSON null is no content (org.json's optString would say "null"), as the card itself reads it.
                    fun has(k: String) = !raw.isNull(k) && raw.optString(k).isNotBlank()
                    val hasContent = has("icon") || has("picture") || has("primary") || has("secondary")
                    // migrateTemplateCardConfig: `layout` sets `vertical` only when `vertical` isn't set.
                    val vertical = if (raw.has("vertical") && !raw.isNull("vertical")) raw.optBoolean("vertical", false) else raw.optString("layout") == "vertical"
                    val extra = vertical && (has("primary") || (has("secondary") && !has("icon")))
                    // `features`: each one a row below, or, inline (never on a vertical card), the first beside the
                    // content in a 12-column card and the rest below in up to two columns (`_featureRows`).
                    val features = raw.optJSONArray("features")?.length() ?: 0
                    val inline = !vertical && raw.optString("features_position") == "inline"
                    var columns = 6
                    var rows = if (hasContent) 1 else 0
                    if (features > 0) {
                        if (inline) {
                            columns = 12
                            val below = features - 1
                            val perRow = minOf(below, 2).coerceAtLeast(1)
                            rows = 1 + (below + perRow - 1) / perRow
                        } else {
                            rows += features
                        }
                    }
                    if (raw.has("multiline_secondary") && raw.optBoolean("multiline_secondary")) HaGridSize(columns, null)
                    // `rows: 0` with nothing to show: a 0 px slot ([of]).
                    else HaGridSize(columns, rows + if (extra) 1 else 0)
                }
                in MUSHROOM_BASE_CARDS -> mushroomGrid(card.type, raw, state).let { (cols, rows, _) -> HaGridSize(cols, rows) }
                else -> HaGridSize(12, null)
            }
        }
    }
}
