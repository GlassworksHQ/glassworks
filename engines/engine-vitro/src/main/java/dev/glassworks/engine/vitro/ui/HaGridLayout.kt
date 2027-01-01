/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import dev.glassworks.engine.vitro.VitroFailures
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.floor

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
 *
 * A child that asked for no layout since it was last measured, at the same width, isn't measured again: a card placed
 * in a grid section (a chunk of a sliced build, [BuildScheduler]) or one that changed lays out only itself, and the
 * cards it pushes down only move. A grid section ([cullsChildren]) draws only the cards near the viewport ([ViewportCull]).
 */
internal class HaGridLayout(
    context: Context,
    columns: Int,
    colGap: Float,
    private val rowGap: Float,
    private val stretch: Boolean,
) : ViewGroup(context), CullableContainer, ExactHeight, HandsOnOriginY {
    constructor(context: Context, columns: Int, colGap: Int, rowGap: Int, stretch: Boolean) :
        this(context, columns, colGap.toFloat(), rowGap.toFloat(), stretch)

    // A sections view can give this grid the same whole-pixel bounds with different fractional
    // edges, e.g. when the sidebar is toggled. Its tracks and the cells' fractions then change too.
    private var sectionStart = 0.0
    private var sectionWidth = Double.NaN

    fun sectionBounds(start: Double, width: Double): Boolean {
        val fraction = start - ExactOrigin.roundHalfUp(start)
        if (sectionStart == fraction && sectionWidth == width) return false
        sectionStart = fraction
        sectionWidth = width
        forceLayout()
        return true
    }

    /**
     * The grid's exact height, device px, when a card in it is a fraction of a px tall ([ExactHeight]). Its rows' edges
     * are then each its exact position rounded, as GeckoView draws them (#3005). When every card in it is a known whole
     * height (fixed rows, or whole [ExactHeight]s), its measured height (#2475). NaN when a card in it reports none.
     */
    override var exactHeightPx: Float = Float.NaN
        private set

    /** Main's whole-px height when this grid's exact rows round to another ([ExactHeight.mainHeightPx]); else -1. */
    override var mainHeightPx: Int = -1
        private set

    /** The view's culling ([ViewportCull]), once it found this grid; null: every child drawn. */
    override var cull: ViewportCull.Column? = null

    /**
     * A grid section's cards are culled one by one ([ViewportCull]). The sections grid round them isn't: a section is
     * most of a screen tall, and the culling looks for the grid sections inside it.
     */
    override var cullsChildren: Boolean = false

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

    /** Horizontal gap between columns, px; updated in place when a sections view crosses the narrow (600 dp) breakpoint. */
    internal var colGap: Float = colGap
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    /** `dense_section_placement`: a later section fills a hole before it ([HaCssGrid.place]). Set before the first layout. */
    var dense = false

    /**
     * Called after a child's visibility changed from a card's conditions ([childVisibilityChanged]): the sections view
     * drops a section whose cards are all hidden, and counts its columns again. [snap]: the child changed with no fade.
     */
    var onChildVisibilityChanged: ((snap: Boolean) -> Unit)? = null

    /**
     * A child was shown or hidden (`hidden` on a card, `display: none`): what depends on which children show re-checks.
     * [snap]: the child changed at once (a catch-up on wake, a first attach), so what follows it doesn't fade either.
     */
    fun childVisibilityChanged(snap: Boolean = false) {
        onChildVisibilityChanged?.invoke(snap)
    }

    // CSS `overflow: visible`: a card's content may paint past its cell (the clock's digits do), so cells don't clip.
    init { clipChildren = false; clipToPadding = false }

    /**
     * [span] columns and [rowSpan] rows (`grid-row: span var(--row-size, 1)`); [fixedHeight] px for a card with a fixed
     * number of grid rows (`.fit-rows`), else its own height, and [fixedExact] the slot's exact height, device px, when
     * a fraction of a row makes it one (Bubble Card's 1.3 rows: 75.2 CSS px, 112.8 at 1.5x, in a 112 px slot; #3324).
     * A [full]-width child (`columns: full`) spans every column the grid has, whatever its [span] was when it was added.
     */
    class LayoutParams(val span: Int, val fixedHeight: Int? = null, val rowSpan: Int = 1, val full: Boolean = false, val fixedExact: Float = Float.NaN) :
        ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT), ExactOrigin.Carrier, ExactOrigin.CarrierY {
        /** How far the cell's exact left is from its whole px ([ExactOrigin]), set as the grid measures and places it. */
        override var originFraction = 0f

        /** How far the cell's exact top is from its whole px ([ExactOrigin.ofY]), set as the grid measures it (#3007 review). */
        override var originFractionY = 0f

        /** Exact height the grid stretches this cell to (fixed slot or exact row span), device px; NaN otherwise. */
        override var exactHeightPx = Float.NaN
            internal set

        /** The width spec the child last measured at without a height, and the heights it took then (-1: none yet). */
        internal var naturalWidthSpec = 0
        internal var naturalHeight = -1
        internal var naturalMainHeight = -1
        internal var naturalExact = Double.NaN

        /** A new fraction its cached measure didn't lay out: [onLayout] lays its readers out again ([ExactOrigin.layOutReaders]). */
        internal var layOutAgainY = false

        /** A new stretched exact height with the same bounds and fraction: [onLayout] lays stretched readers out again. */
        internal var layOutHeightAgainY = false

        /**
         * The height the cell is laid out at when it isn't its measured one (-1: it is): a card whose row is only the
         * rounding of its own exact height taller than its whole px (#3305).
         */
        internal var laidHeight = -1

        /** The width spec of a measure that waits, as nobody sees the card ([mayWait]); null: none does. */
        internal var waitingSpec: Int? = null

        /**
         * The whole px the slot covers from a whole-px top: [fixedHeight], or for a slot a fraction of a row tall its
         * exact height rounded, as GeckoView snaps its bottom edge (112.8 px covers 113), so the row under it starts
         * where HA's does even where the rows are whole (#3408 review). Null for a card's own height.
         */
        internal val fixedWhole: Int?
            get() = fixedHeight?.let { f -> if (!fixedExact.isNaN() && abs(fixedExact - f) < 1f) ExactOrigin.snap(0f, fixedExact.toDouble()) else f }

        companion object {
            /**
             * A card's slot as the section builds it: [span] columns, [rowSpan] rows and, with [cssHeight] (CSS px, null:
             * the card's own height), a fixed height in whole device px at [dp] (`(css × dp)` truncated, as `px()`) and
             * its exact one, so a slot a fraction of a row tall keeps the fraction (#3324). Every slot the section
             * builds, again on an island's or a Mushroom card's new rows, comes from here, so none drops the exact height.
             */
            fun slot(span: Int, cssHeight: Float?, dp: Float, rowSpan: Int = 1, full: Boolean = false) =
                LayoutParams(span, cssHeight?.let { (it * dp).toInt() }, rowSpan, full, cssHeight?.let { it * dp } ?: Float.NaN)
        }

        /**
         * The cell's width as GeckoView lays it out (CSS px, NaN until measured): the grid's tracks in whole app units
         * (1/60 CSS px), each the nearest to the fractional column. Below half an app unit that rounds down: a 3-column
         * section's full-width card is 497.8 px, not 498 (36 tracks of 6.05). From half up it rounds up, and the tracks
         * can run past the grid: Firefox 159.0.1 (GeckoView's pin) at 1.5x lays a 590 px, 12-column grid with a 12 px gap
         * out in tracks of 1527 app units, not 1526.67, so a 6-column card at column 7 ends at 600.1 of 600 (#2921 review).
         * The child is still laid out in whole device px; what it draws from its exact size (an ECharts chart's
         * clientWidth) reads it. Cells start and end on the same tracks ([trackPx]).
         */
        var exactWidthCss: Float = Float.NaN
            internal set
    }

    private var rowOf = IntArray(0)
    private var colOf = IntArray(0)
    private var spanOf = IntArray(0)
    private var rowTop = IntArray(0)
    private var rowHeight = IntArray(0)

    /** Each row's exact top past the padding, device px, when its rows are exact ([exactHeightPx]); rounded at layout from the grid's own fraction. */
    private var rowExact = DoubleArray(0)

    /** Each exact row's exact height (its tallest card's), device px, while [exactRows]. */
    private var rowExactHeight = DoubleArray(0)
    private var exactRows = false

    /** The rows before the first one a card reporting no exact height sets: only these are exact (#3007). */
    private var exactPrefix = 0
    private var prefixEnd = 0.0
    override var fractionOnly = false

    /** The items (by index) that report no exact height, gathered as the grid measures them; kept to allocate once. */
    private val unreported = HashSet<Int>()
    private var contentLeft = 0

    /** A column as GeckoView lays it out: the nearest whole app units ([LayoutParams.exactWidthCss]), device px. Cells start and end on it. */
    private var trackPx = 0.0

    /** The gap measuring and placing use: the configured one, or less when the gaps alone outgrow the content. */
    private var gap = 0.0

    /**
     * A child threw in its measure, layout or draw past its own guards ([CardSurface]'s, or the [ContainedCard] round
     * every other card): the view swaps it for HA's error card, on the next message. Until then, and without a swap,
     * the grid leaves it out of its draw and its layout, so the other cards carry on. The last line: a card's own guard
     * catches first.
     */
    var onChildFailed: ((child: View) -> Unit)? = null

    private var failedChildren: MutableSet<View>? = null
    private val main = Handler(Looper.getMainLooper())

    private fun childFailed(child: View, where: String, e: Exception) {
        val failed = failedChildren ?: java.util.Collections.newSetFromMap(java.util.IdentityHashMap<View, Boolean>())
            .also { failedChildren = it }
        if (!failed.add(child)) return
        VitroFailures.report(where, (child as? CardSurface)?.cardType, e)
        val swap = onChildFailed ?: return
        main.post { if (child.parent === this) runCatching { swap(child) } }
    }

    /** [block] for [child], whose throw is contained ([childFailed]). */
    private inline fun guard(child: View, where: String, block: () -> Unit) {
        if (failedChildren?.contains(child) == true) return
        try {
            block()
        } catch (e: Exception) {
            childFailed(child, where, e)
        }
    }

    private var heldBack: MutableSet<View>? = null

    /**
     * [child] keeps its place until the cards before it are in ([PreparedSections]). Meanwhile it isn't drawn, and neither a
     * touch, TalkBack nor a keyboard's focus gets to it.
     */
    fun holdBack(child: View, held: Boolean) {
        if (held == (heldBack?.contains(child) == true)) return
        if (held) {
            val children = heldBack ?: java.util.Collections.newSetFromMap(java.util.IdentityHashMap<View, Boolean>()).also { heldBack = it }
            children += child
            child.holdAccess(this)
        } else {
            letGo(child)
        }
        invalidate()
    }

    /** Whether [child] isn't drawn yet ([holdBack]): what the page draws for it, its shadow and its glass, waits too. */
    fun isHeldBack(child: View): Boolean = heldBack?.contains(child) == true

    private fun letGo(child: View) {
        val children = heldBack ?: return
        if (!children.remove(child)) return
        if (children.isEmpty()) heldBack = null
        child.letAccess(this)
    }

    private fun holds(view: View): Boolean {
        val children = heldBack ?: return false
        var at: View? = view
        while (at != null && at !== this) {
            if (at in children) return true
            at = at.parent as? View
        }
        return false
    }

    override fun addFocusables(views: ArrayList<View>, direction: Int, focusableMode: Int) {
        val from = views.size
        super.addFocusables(views, direction, focusableMode)
        if (heldBack != null) for (i in views.indices.reversed()) if (i >= from && holds(views[i])) views.removeAt(i)
    }

    override fun onRequestFocusInDescendants(direction: Int, previouslyFocusedRect: android.graphics.Rect?): Boolean =
        heldBack == null && super.onRequestFocusInDescendants(direction, previouslyFocusedRect)

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean =
        heldBack?.any { ev.x >= it.left && ev.x < it.right && ev.y >= it.top && ev.y < it.bottom } == true || super.onInterceptTouchEvent(ev)

    override fun dispatchDraw(canvas: Canvas) {
        if (cull?.allSkipped != true) super.dispatchDraw(canvas)
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (failedChildren?.contains(child) == true || heldBack?.contains(child) == true) return false
        if (cull?.owner?.skips(child) == true) return false
        finish(child)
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
        failedChildren?.let { if (it.remove(child) && it.isEmpty()) failedChildren = null }
        letGo(child)
        cull?.removed(child)
    }

    // A card placed in its slot (a chunk of a sliced build) may not change the grid's size: the culling looks again.
    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        cull?.onLayout()
    }

    private fun span(child: View): Int {
        val lp = child.layoutParams as? LayoutParams
        return if (lp == null || lp.full) columns else lp.span.coerceIn(1, columns)
    }

    /** The content box's width, px, as the grid last measured it. */
    private var contentPx = 0.0

    /** Whether the columns run from the right, as CSS grid lays them out under `direction: rtl` ([pageRtl]). */
    private var rtl = false

    /**
     * Where a cell [span] columns wide from column [col] starts, exact device px past the content box's left. Left to
     * right, column 0 starts at the left edge. Right to left, column 0 ends at the content box's right edge and the
     * cells run leftwards (CSS grid's inline axis under `direction: rtl`, which HA sets in a right-to-left language).
     */
    // Every track uses the same step without clamping the last edge: measured in GeckoView RTL, a 36-track
    // 4258 px section at 420 dpi runs to -0.2333 CSS px (-0.613 dev px, full 3047.1, halves 1513.05, singles
    // 64.225), and a 48-track 4263 px section at 560 dpi runs to -0.4 CSS px (-1.4 dev px, full 4040.4).
    private fun cellStart(col: Int, span: Int): Double =
        sectionStart + if (rtl) contentPx - (col + span) * (trackPx + gap) + gap else col * (trackPx + gap)

    /** A cell's width: its left and right edges, each rounded where it falls on the page ([origin], the grid's fraction). */
    private fun cellWidth(col: Int, span: Int, origin: Double): Int {
        val start = cellStart(col, span)
        val left = ExactOrigin.roundHalfUp(origin + start)
        val right = ExactOrigin.roundHalfUp(origin + start + span * (trackPx + gap) - gap)
        return (right - left).coerceAtLeast(0)
    }

    private var rowSpanOf = IntArray(0)

    private fun rowSpan(child: View): Int = ((child.layoutParams as? LayoutParams)?.rowSpan ?: 1).coerceAtLeast(1)

    /**
     * Gives the cell [k], at [row], that reads its exact-top fraction as it measures (a history graph's charts, #3309)
     * the fraction before its first measure, when the pass that gives the cells their fractions ([giveFractions]) will
     * give it that same one whatever the card itself reports (#3319): every cell in the rows above it is measured
     * ([items], in [cells]'s order) and reports an exact height, none spans into its row, and their exact top rounds to
     * their whole-px one. Then the card gets the fraction of that exact top whether it reports an exact height (its row
     * in the exact prefix) or not (the prefix ending at its row, where [giveFractions] keeps the fraction only while
     * the two agree), and isn't measured a second time for it. Otherwise it keeps the one it had, as before. The first
     * row's top is 0 both ways. Measure only.
     */
    private fun presetFractionY(child: View, lp: LayoutParams, k: Int, row: Int, cells: List<Pair<Int, Int>>, items: List<HaCssGrid.Item>) {
        for (j in k until cells.size) if (cells[j].first < row) return
        for (j in items.indices) {
            val it = items[j]
            if (it.row < row && (it.row + it.span > row || j in unreported && maySetItsRow(j, items))) return
        }
        val above = items.filter { it.row < row }
        val exact = HaCssGrid.rowsExact(row, above, rowGap.toDouble())
        val whole = HaCssGrid.rows(row, above, rowGap.toDouble())
        var top = 0.0
        var wholeTop = 0.0
        for (r in 0 until row) {
            top += exact[r] + rowGap
            wholeTop += whole[r] + rowGap
        }
        val fy = ExactOrigin.ofY(this)
        if (ExactOrigin.snap(fy, top) != ExactOrigin.roundHalfUp(wholeTop)) return
        val f = ExactOrigin.fraction(fy + paddingTop + top)
        if (lp.originFractionY == f) return
        lp.originFractionY = f
        // One that asked for this measure itself, with a new fraction too: what reads it inside hasn't asked, and would
        // answer from its last one (a player's name row, whose exact height was then lost).
        ExactOrigin.remeasureY(child)
    }

    /**
     * Whether the cell [k] of [items], which reports no exact height, could be the one its row is as tall as. Not when a
     * card beside it reports at least a px more: the row is that card's then, whatever this one's fraction is (#3382).
     */
    private fun maySetItsRow(k: Int, items: List<HaCssGrid.Item>): Boolean {
        val own = items[k]
        return own.span > 1 || items.indices.none { j ->
            j !in unreported && items[j].row == own.row && items[j].span == 1 && items[j].exact >= own.height + 1
        }
    }

    /** Whether the cell [i]'s [exact] height, more than its whole px, is its one exact row's own height ([rowExactHeight]). */
    private fun ownsRow(i: Int, exact: Double): Boolean {
        val r = rowOf[i]
        return exactRows && rowSpanOf[i] == 1 && r < exactPrefix && r < rowExactHeight.size && exact > floor(exact) &&
            abs(rowExactHeight[r] - exact) < 1e-6
    }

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
        contentPx = if (sectionWidth.isNaN()) content.toDouble() else
            (sectionWidth - paddingLeft - paddingRight).coerceIn(0.0, maxContentWidth.toDouble())
        rtl = pageRtl(this)
        val spacing = colGap.toDouble()
        gap = if (columns > 1) minOf(spacing, contentPx / (columns - 1)) else spacing
        val colWidth = (contentPx - (columns - 1) * gap).coerceAtLeast(0.0) / columns
        // GeckoView's tracks are whole app units (1/60 CSS px), each the nearest to the fraction ([LayoutParams.exactWidthCss]):
        // one quantity for the exact width, where cells start and where they end. Ties go up.
        val density = resources.displayMetrics.density
        // The outer grid shares the view width with the sidebar. Inside each section, Gecko rounds the 12 tracks
        // per column to whole app units (36 × 6.05 + 35 × 8 = 497.8 CSS px at 213/420 dpi; 48 tracks at 560 dpi
        // width 4263 hit 972.5 app units and round up to 973 -> 16.2167 CSS px when multiplied before dividing).
        val trackCss = if (stretch || sectionWidth.isNaN()) {
            floor(colWidth * 60.0 / density + 0.5) / 60.0
        } else {
            colWidth / density
        }
        trackPx = trackCss * density
        val origin = ExactOrigin.of(this).toDouble()
        val only = fractionOnly.also { fractionOnly = false }
        val n = childCount
        val shown = (0 until n).filter { getChildAt(it).visibility != GONE }
        val spans = shown.map { span(getChildAt(it)) to rowSpan(getChildAt(it)) }
        val cells = HaCssGrid.place(columns, spans, dense)
        rowOf = IntArray(n) { -1 }
        colOf = IntArray(n)
        spanOf = IntArray(n) { 1 }
        rowSpanOf = IntArray(n) { 1 }
        val items = ArrayList<HaCssGrid.Item>(shown.size)
        unreported.clear()
        shown.forEachIndexed { k, i ->
            val child = getChildAt(i)
            val (row, col) = cells[k]
            rowOf[i] = row
            colOf[i] = col
            spanOf[i] = spans[k].first
            rowSpanOf[i] = spans[k].second
            val lp = child.layoutParams as? LayoutParams
            val fixed = lp?.fixedWhole
            // A 0 px slot (`rows: 0`): the `.card` cell is 0 px, but `ha-card` inside it can't be shorter than its own
            // borders (its minimum height), which overflow the cell into the gap below; the row stays 0 px.
            val hs = fixed?.let { MeasureSpec.makeMeasureSpec(if (it == 0) child.minimumHeight else it, MeasureSpec.EXACTLY) }
                ?: MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            val span = spans[k].first
            val exactCss = (span * trackCss + (span - 1) * gap / density).toFloat()
            val ws = MeasureSpec.makeMeasureSpec(cellWidth(col, span, origin), MeasureSpec.EXACTLY)
            if (lp != null && fixed != null && mayWait(child, lp, ws, exactCss)) {
                lp.waitingSpec = ws
                lp.exactWidthCss = exactCss
                items += HaCssGrid.Item(row, spans[k].second, fixed, lp.fixedExact.takeIf { abs(it - fixed) < 1f }?.toDouble() ?: fixed.toDouble())
                return@forEachIndexed
            }
            // One that waited took its new exact width, and what's in it has yet to.
            val waited = lp?.waitingSpec != null
            lp?.waitingSpec = null
            // A new exact width lays the cell out again, at the same whole width too (#2921 review): what's in it (a
            // horizontal stack's shares) reads it as it measures, which the natural-height cache below would skip.
            val anew = lp != null && (waited || lp.exactWidthCss != exactCss)
            if (lp != null && anew) {
                lp.exactWidthCss = exactCss
                ExactOrigin.relayout(child)
            }
            ExactOrigin.place(this, child, cellStart(col, span))
            // Each section divides its span again into 12 tracks per column. Dividing
            // the snapped width and then adding its origin again lost a pixel at 213 dpi.
            if (!sectionWidth.isNaN() && child is HaGridLayout) {
                child.sectionBounds(0.0, span * trackPx + (span - 1) * gap)
            }
            val whole: Int
            val exact: Double
            if (fixed == null && lp != null && lp.naturalHeight >= 0 && lp.naturalWidthSpec == ws && (!child.isLayoutRequested || only && !readsFractionInMeasure(child))) {
                // Unchanged since it was measured at this width: its natural height and exact height then, even when
                // the stretch pass below left the child measured taller than its natural size.
                whole = lp.naturalMainHeight
                exact = lp.naturalExact
            } else {
                val reads = readsFractionInMeasure(child)
                if (lp != null && reads) presetFractionY(child, lp, k, row, cells, items)
                // Measured in this pass already ([fractionOnly]), and its slot sets its height: the stretch pass below sees to a px of it (#4784).
                val stands = only && fixed != null && stretch && !anew && !reads && child.measuredWidth == MeasureSpec.getSize(ws)
                if (!stands) guard(child, "measure") { child.measure(ws, hs) }
                val height = child.measuredHeight
                whole = fixed ?: ExactHeight.mainOf(child, height)
                exact = if (fixed != null) lp?.fixedExact?.takeIf { abs(it - fixed) < 1f }?.toDouble() ?: whole.toDouble() else ExactHeight.of(child, height)
                if (fixed == null && lp != null) {
                    lp.naturalWidthSpec = ws
                    lp.naturalHeight = height
                    lp.naturalMainHeight = whole
                    lp.naturalExact = exact
                }
            }
            items += HaCssGrid.Item(row, spans[k].second, whole, if (exact.isNaN()) whole.toDouble() else exact)
            if (exact.isNaN()) unreported += k
        }
        val rowCount = cells.withIndex().maxOfOrNull { (k, c) -> c.first + spans[k].second } ?: 0
        val fy = ExactOrigin.ofY(this)
        // The rows from the items: again if a card that reads its fraction measures to another height for it (#3235 review).
        fun sizeRows(): Int {
            // Exact only through a fully exact prefix (#3007): the rows down to the first one a card that reports no exact
            // height sets. From there down the rows are main's whole px, so a card made exact never unmasks another's.
            exactPrefix = rowCount
            for (k in unreported) if (maySetItsRow(k, items)) exactPrefix = minOf(exactPrefix, items[k].row)
            rowHeight = HaCssGrid.rows(rowCount, items, rowGap.toDouble())
            rowTop = IntArray(rowHeight.size)
            var wholeAt = 0.0
            for (r in rowHeight.indices) {
                rowTop[r] = paddingTop + ExactOrigin.roundHalfUp(wholeAt)
                wholeAt += rowHeight[r] + if (r < rowHeight.lastIndex) rowGap.toDouble() else 0.0
            }
            var y = paddingTop + ExactOrigin.roundHalfUp(wholeAt)
            exactRows = (rowCount > 1 && exactPrefix > 0 && rowGap != floor(rowGap)) ||
                items.any { it.row < exactPrefix && it.exact != it.height.toDouble() }
            exactHeightPx = Float.NaN
            mainHeightPx = -1
            if (exactRows) {
                val exact = HaCssGrid.rowsExact(rowCount, items, rowGap.toDouble())
                rowExactHeight = exact
                rowExact = DoubleArray(exact.size)
                var at = 0.0
                for (r in 0 until exactPrefix) {
                    rowExact[r] = at
                    val top = ExactOrigin.snap(fy, at)
                    rowTop[r] = paddingTop + top
                    rowHeight[r] = ExactOrigin.snap(fy, at + exact[r]) - top
                    at += exact[r] + if (r < exact.lastIndex) rowGap.toDouble() else 0.0
                }
                prefixEnd = at
                if (exactPrefix == rowCount) {
                    mainHeightPx = y + paddingBottom
                    y = paddingTop + ExactOrigin.snap(fy, at)
                    exactHeightPx = (paddingTop + at + paddingBottom).toFloat()
                }
            } else if (exactPrefix == rowCount) {
                // Every row whole and known (a section of fixed-row tiles): the grid is its whole height, so a section under
                // it still starts at its exact top (#2475).
                exactHeightPx = (y + paddingBottom).toFloat()
            }
            return y
        }
        var y = sizeRows()
        // Each cell's exact-top fraction (exact rows, and the next one drawn at its exact top rounded, #3235): a new one lays it out again.
        fun giveFractions(): Boolean {
            var resize = false
            shown.forEachIndexed { k, i ->
                val lp = getChildAt(i).layoutParams as? LayoutParams ?: return@forEachIndexed
                val r = rowOf[i]
                val top = if (exactRows && r < exactPrefix) rowExact[r] else if (exactRows) prefixEnd else (rowTop[r] - paddingTop).toDouble()
                val f = if (r > exactPrefix || paddingTop + ExactOrigin.snap(fy, top) != rowTop[r]) 0f else ExactOrigin.fraction(fy + paddingTop + top)
                if (lp.originFractionY != f && lp.waitingSpec != null) {
                    lp.originFractionY = f
                } else if (lp.originFractionY != f) {
                    lp.originFractionY = f
                    val child = getChildAt(i)
                    val reads = ExactOrigin.relayoutY(child)
                    // One that reads it only as it lays out (a tile's glyph, a glance's row), laid out before, is laid out
                    // again once placed ([LaysOutFromOriginY]): no second measure, and nothing more on a first build.
                    if (reads && child.isLaidOut && !readsFractionInMeasure(child)) lp.layOutAgainY = true
                    // A card that reads the fraction as it measures (Markdown's lines, #3235) is measured again now.
                    if (readsFractionInMeasure(child)) {
                        val ws = if (lp.naturalWidthSpec != 0) lp.naturalWidthSpec else MeasureSpec.makeMeasureSpec(child.measuredWidth, MeasureSpec.EXACTLY)
                        // A fixed reader at its slot's height as the stretch pass gives it, so it isn't measured twice (#3408 review).
                        guard(child, "measure") { child.measure(ws, lp.fixedHeight?.let { fixedSlotHeight(lp, r, fy) }
                            ?.let { MeasureSpec.makeMeasureSpec(if (it == 0) child.minimumHeight else it, MeasureSpec.EXACTLY) }
                            ?: MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)) }
                        if (lp.fixedHeight == null) {
                            lp.naturalWidthSpec = ws
                            lp.naturalHeight = child.measuredHeight
                            val whole = ExactHeight.mainOf(child, child.measuredHeight)
                            val exact = ExactHeight.of(child, child.measuredHeight)
                            lp.naturalMainHeight = whole
                            lp.naturalExact = exact
                            val item = items[k].copy(height = whole, exact = if (exact.isNaN()) whole.toDouble() else exact)
                            // Another whole height, exact height, or exactness (a number or none): the rows follow it.
                            if (item != items[k] || exact.isNaN() != (k in unreported)) {
                                items[k] = item
                                if (exact.isNaN()) unreported += k else unreported.remove(k)
                                resize = true
                            }
                        }
                    }
                }
            }
            return resize
        }
        // A card that measured to another height moves the rows under it, and with them their cells' fractions: each pass
        // gives every cell the fraction of its top as the rows now stand, and a change only moves what's under it, so
        // they settle within a pass a cell. The last pass finds nothing to change; only a reader whose fraction changed
        // measures again in it (#3235 review).
        var passes = 0
        while (giveFractions()) {
            y = sizeRows()
            if (++passes > shown.size) break
        }
        unreported.clear()
        fun exactAreaHeight(row: Int, span: Int): Float {
            if (row + span > exactPrefix) return Float.NaN
            var h = 0.0
            for (r in row until row + span) h += rowExactHeight[r]
            return (h + (span - 1).coerceAtLeast(0) * rowGap.toDouble()).toFloat()
        }
        fun setCellExactHeight(child: View, lp: LayoutParams?, exactH: Float) {
            if (lp == null) return
            val changed = lp.exactHeightPx != exactH && !(lp.exactHeightPx.isNaN() && exactH.isNaN())
            if (!changed) return
            lp.exactHeightPx = exactH
            if (child.isLaidOut && !lp.layOutAgainY) lp.layOutHeightAgainY = true
        }
        if (stretch) {
            for (i in shown) {
                val child = getChildAt(i)
                val lp = child.layoutParams as? LayoutParams
                val area = areaHeight(rowOf[i], rowSpanOf[i])
                if (lp?.fixedHeight != null) {
                    setCellExactHeight(child, lp, lp.fixedExact)
                    if (lp.waitingSpec != null) continue
                    // A fixed slot a fraction of a row tall drawn over the px its exact edges snap to: measured at them, so
                    // what's in it fills them (a card-mod margin's frame lays its card out at the card's measured height).
                    val want = fixedSlotHeight(lp, rowOf[i], fy)
                    if (child.measuredHeight != want) {
                        val ws = MeasureSpec.makeMeasureSpec(child.measuredWidth, MeasureSpec.EXACTLY)
                        guard(child, "measure") { child.measure(ws, MeasureSpec.makeMeasureSpec(if (want == 0) child.minimumHeight else want, MeasureSpec.EXACTLY)) }
                    }
                    continue
                }
                // Its own height, as it last measured without one (its measured height, unless it's stretched now).
                val natural = lp?.naturalHeight?.takeIf { it >= 0 } ?: child.measuredHeight
                val exactH = when {
                    exactRows && rowOf[i] + rowSpanOf[i] <= exactPrefix -> exactAreaHeight(rowOf[i], rowSpanOf[i])
                    !exactRows && rowOf[i] + rowSpanOf[i] <= exactPrefix && area > natural -> area.toFloat()
                    else -> Float.NaN
                }
                setCellExactHeight(child, lp, exactH)
                val ws = lp?.naturalWidthSpec ?: MeasureSpec.makeMeasureSpec(child.measuredWidth, MeasureSpec.EXACTLY)
                lp?.laidHeight = -1
                // A px taller only for its own exact height rounded (a 1551.4 px card's row drawn over 1552 px, as
                // GeckoView snaps its edges): laid out at the area, not measured again for one px of its own (#3305). Only
                // when it's the card that sets its row: beside a taller one it's stretched for real, and measured at it.
                // And only the card itself: a wrapper (a card-mod margin's frame) lays its card out at the card's measured
                // height, so it's measured at the area for the card to fill it (#3319 review).
                if (lp != null && child is ExactHeight && area == natural + 1 && child.measuredHeight == natural && !readsFractionInMeasure(child) &&
                    ownsRow(i, lp.naturalExact)) {
                    lp.laidHeight = area
                } else if (natural < area) {
                    // At the area it had last time, it isn't measured again (View.measure: same specs, no layout asked). Nor,
                    // measured again only for the fraction, a card stretched to it already in this pass (#3235 review).
                    if (!(only && child.measuredHeight == area && !readsFractionInMeasure(child))) {
                        guard(child, "measure") { child.measure(ws, MeasureSpec.makeMeasureSpec(area, MeasureSpec.EXACTLY)) }
                    }
                } else if (child.measuredHeight != natural) {
                    // Stretched before, its own height now: back to it, measured for real. Without a height, View.measure
                    // would take its size from its measure cache and leave what's inside it at the stretched height.
                    guard(child, "measure") {
                        child.forceLayout()
                        child.measure(ws, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                    }
                }
            }
        } else {
            for (i in shown) {
                val child = getChildAt(i)
                val lp = child.layoutParams as? LayoutParams
                setCellExactHeight(child, lp, if (lp?.fixedHeight != null) lp.fixedExact else Float.NaN)
            }
        }
        // The parent's height constraint holds (EXACTLY, AT_MOST); UNSPECIFIED (a scroller) gets the whole content.
        setMeasuredDimension(width, resolveSize(y + paddingBottom, heightMeasureSpec))
    }

    /**
     * The height a fixed slot is drawn over: in the exact rows, a slot a fraction of a row tall over the px its own exact
     * edges snap to (112.8 px from 0.4 is 113, from 0.3 it's 112), whatever the row's other cards make the row; else the
     * whole px it covers from a whole top ([LayoutParams.fixedWhole]).
     */
    private fun fixedSlotHeight(lp: LayoutParams, row: Int, fy: Float): Int {
        val fixed = lp.fixedWhole ?: return 0
        if (lp.fixedExact.isNaN() || abs(lp.fixedExact - fixed) >= 1f || !exactRows || row >= exactPrefix || row >= rowExact.size) return fixed
        val top = rowExact[row]
        return ExactOrigin.snap(fy, top + lp.fixedExact) - ExactOrigin.snap(fy, top)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        // Exact rows from this grid's fraction now: its parent may have given it a new one since it measured.
        val fy = if (exactRows) ExactOrigin.ofY(this) else 0f
        for (i in 0 until childCount) layOutCell(i, fy)
        if ((0 until childCount).any { waits(getChildAt(it)) }) cull?.owner?.finishWaiting()
    }

    private fun layOutCell(i: Int, fy: Float) {
        val child = getChildAt(i)
        if (i >= rowOf.size || rowOf[i] < 0 || child.visibility == GONE) return
        val lp = child.layoutParams as? LayoutParams
        val waiting = lp?.waitingSpec != null
        // One that waits is laid out from scratch later: its fraction is taken then.
        val start = cellStart(colOf[i], spanOf[i])
        val x = contentLeft + if (waiting) ExactOrigin.roundHalfUp(ExactOrigin.of(this) + start) else ExactOrigin.place(this, child, start)
        val y = if (exactRows && rowOf[i] < exactPrefix) paddingTop + ExactOrigin.snap(fy, rowExact[rowOf[i]]) else rowTop[rowOf[i]]
        if (waiting) {
            // Moved only. Its height is the slot's, so the culling finds it where it will be.
            child.offsetLeftAndRight(x - child.left)
            child.offsetTopAndBottom(y - child.top)
            return
        }
        val h = lp?.laidHeight?.takeIf { it >= 0 } ?: child.measuredHeight
        guard(child, "layout") {
            child.layout(x, y, x + child.measuredWidth, y + h)
            if (lp?.layOutAgainY == true) {
                lp.layOutAgainY = false
                lp.layOutHeightAgainY = false
                ExactOrigin.layOutReaders(child, heightOnly = false)
            } else if (lp?.layOutHeightAgainY == true) {
                lp.layOutHeightAgainY = false
                ExactOrigin.layOutReaders(child, heightOnly = true)
            }
        }
    }

    /**
     * Whether [child]'s measure at a new width can wait till somebody sees it (#4784): it isn't drawn ([ViewportCull]), was laid
     * out before, and its slot's height doesn't depend on it. On a page of 200 cards that was over 240 of 350 measures for a sidebar toggle.
     */
    private fun mayWait(child: View, lp: LayoutParams, ws: Int, exactCss: Float): Boolean {
        val owner = cull?.owner ?: return false
        // A grid in a grid takes its exact bounds from this one as it's measured ([sectionBounds]).
        if (!owner.skips(child) || !child.isLaidOut || lp.fixedHeight == 0 || child is HaGridLayout || readsFractionInMeasure(child)) return false
        // The culling looks at the slot's edges, and one that waits keeps the height it has: a px off is its exact top's rounding.
        if (canRunPastSlot(child) || abs(child.measuredHeight - (lp.fixedWhole ?: return false)) > 1) return false
        return lp.waitingSpec != null || child.measuredWidth != MeasureSpec.getSize(ws) || lp.exactWidthCss != exactCss
    }

    override fun waits(child: View): Boolean = (child.layoutParams as? LayoutParams)?.waitingSpec != null

    /** A keyboard or TalkBack gets to a card that waits: it has its real place first. */
    override fun requestChildFocus(child: View, focused: View?) {
        finish(child)
        super.requestChildFocus(child, focused)
    }

    override fun onRequestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) finish(child)
        return super.onRequestSendAccessibilityEvent(child, event)
    }

    override fun finish(child: View): Boolean {
        val lp = child.layoutParams as? LayoutParams ?: return false
        val ws = lp.waitingSpec ?: return false
        val i = indexOfChild(child)
        // Not placed yet: the layout on its way does it.
        if (i >= rowOf.size || rowOf[i] < 0) return false
        lp.waitingSpec = null
        val fy = ExactOrigin.ofY(this)
        ExactOrigin.place(this, child, cellStart(colOf[i], spanOf[i]))
        ExactOrigin.relayout(child)
        guard(child, "measure") { child.measure(ws, MeasureSpec.makeMeasureSpec(fixedSlotHeight(lp, rowOf[i], fy), MeasureSpec.EXACTLY)) }
        layOutCell(i, fy)
        cull?.owner?.cardFinished()
        return true
    }

    override fun generateDefaultLayoutParams(): ViewGroup.LayoutParams = LayoutParams(columns)
    override fun checkLayoutParams(p: ViewGroup.LayoutParams?): Boolean = p is LayoutParams
    override fun generateLayoutParams(p: ViewGroup.LayoutParams?): ViewGroup.LayoutParams = LayoutParams(columns)
}
