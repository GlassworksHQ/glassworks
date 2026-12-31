/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A card that lays out differently at a height it's given than at the same height of its own: HA's button, whose icon has
 * `max-height: 80%`, which only a definite height resolves. A stretched grid item's height is definite in CSS, the one that
 * made its row that tall too, so [GridCardLayout] measures such a card at its cell's height whatever it measured before
 * (#3465).
 */
internal interface LaysOutInDefiniteHeight {
    /** Whether it would lay out differently, now that it has measured itself: false spares it a second measure. */
    val changesInDefiniteHeight: Boolean get() = true
}

/**
 * One of HA's own stacks (`hui-vertical-stack-card`, `hui-horizontal-stack-card`), whose `height: 100%` is definite in a
 * section and in a panel view: a card in it lays out in its own height as in one it's given, so a percentage of it counts
 * (#4353). In masonry a stack's height is its cards'.
 */
internal interface HaStack {
    /** Null for a column or a row that isn't one of HA's stacks: a percentage in it counts for nothing. */
    var heightIsDefinite: Boolean?

    companion object {
        /**
         * Whether the slot HA gives [v] has a definite height, so that a `height: 100%` in it counts. Measured in GeckoView
         * (#5378): a section's cell, a grid card's cell and a horizontal stack stretch the element they hold, in every
         * view, and a conditional card hands that on. A vertical stack hands on its own height, which is `100%` and not
         * stretched: definite in a section, a panel view or a grid card's cell, but not in a horizontal stack in masonry.
         */
        fun holdsInDefiniteHeight(v: View): Boolean {
            var parent = v.parent
            var inColumn = false
            while (parent is ViewGroup) {
                when (parent) {
                    is GridCardLayout, is HaGridLayout -> return true
                    is ConditionalColumn, is TitledColumn -> Unit
                    is HaStack -> when (parent.heightIsDefinite) {
                        true -> return true
                        null -> return false
                        false -> if (parent is HorizontalStackRow && !inColumn) return true else inColumn = true
                    }
                    is CardSurface -> return false
                }
                parent = parent.parent
            }
            return false
        }
    }
}

/**
 * The `#root` of HA's grid card (`hui-grid-card`): `grid-template-columns: repeat([columns], minmax(0, 1fr))` with
 * `grid-gap: [gap]`, the cards placed in order and each stretched to its cell. A GONE card takes no cell, as a
 * `[hidden]` one doesn't in HA, so the cards after it move up.
 *
 * Rows are as tall as their tallest card. With [square] (HA's default, `square` unset or true) every row is the same
 * height (`grid-auto-rows: 1fr`), and at least as tall as a column is wide: HA's `#root::before` (`padding-bottom:
 * 100%`) sits in the first cell. So a square grid's rows are a column's width tall, or the tallest card's height when
 * a card needs more.
 *
 * With a definite height (a stretched card or a section slot), the free height is shared equally among the rows, as
 * `align-content: normal` stretches a grid's tracks.
 *
 * While every row's height can be told exactly, the rows start and end where GeckoView draws them, from the grid's own
 * exact top, and each card gets its row's fraction (#3503). Otherwise they're whole px.
 */
class GridCardLayout(
    context: Context,
    val columns: Int,
    val gap: Int,
    val square: Boolean,
) : ViewGroup(context), ExactHeight, HandsOnOriginY {
    // CSS `overflow: visible`, as in a grid section: a card's content may paint past its cell.
    init { clipChildren = false; clipToPadding = false }

    /**
     * A track's exact width (device px) the last measure settled on: `(width - gaps) / columns`, which the cells round
     * to whole px at each edge ([exactWidth]).
     */
    internal var track = 0f
        private set

    /** A column's width as GeckoView lays it out, device px in whole app units; NaN while the grid's own exact width isn't known. */
    private var exactTrack = Double.NaN

    /** [exactTrack] for a card in one ([ExactOrigin.exactWidthOf]), or null while it isn't known. */
    internal val exactTrackPx: Float? get() = exactTrack.takeIf { !it.isNaN() }?.toFloat()

    /** What the gap lost to whole px: 0.87 of the 20.87 px that 8 CSS px are at 2.625x (#3493). */
    internal var gapLostPx = 0f
        set(value) { if (field != value) { field = value; requestLayout() } }
    private val gapPx: Float get() = gap + gapLostPx
    private val wholeGap: Int get() = ExactOrigin.roundHalfUp(gapPx.toDouble())

    /** The rows' tops the last measure settled on, from the grid's padding. */
    private var rowTop = IntArray(0)

    private var colLeft = IntArray(0)
    private var colRight = IntArray(0)
    private var rowHeight = IntArray(0)

    /** The rows' heights the last measure settled on (px), for tests. */
    internal val rowHeights: List<Int> get() = rowHeight.toList()

    /** A cell's params: they carry its card's exact-top fraction ([ExactOrigin.ofY]), exact stretched row height, and its height before the row stretched it. */
    class CellParams(width: Int, height: Int) : ViewGroup.MarginLayoutParams(width, height), ExactOrigin.CarrierY {
        override var originFractionY = 0f
        override var exactHeightPx = Float.NaN
        internal val own = OwnHeight()

        /** The height it's laid out at without a measure for it, a px more than its own; -1 for the one it measured. */
        internal var laidHeight = -1
    }

    override fun checkLayoutParams(p: ViewGroup.LayoutParams?) = p is CellParams
    override fun generateDefaultLayoutParams(): ViewGroup.LayoutParams = CellParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    override fun generateLayoutParams(p: ViewGroup.LayoutParams?): ViewGroup.LayoutParams = if (p == null) generateDefaultLayoutParams() else CellParams(p.width, p.height)

    /** Its rows' exact heights and the gaps between them (#3503), whatever height it's stretched to. NaN while a row's can't be told. */
    override var exactHeightPx = Float.NaN
        private set
    override var mainHeightPx = -1
        private set
    override var fractionOnly = false

    /** The cards given a new fraction or cell height without a measure: [onLayout] lays their readers out again. */
    private val layOutOrigin = ArrayList<View>(0)
    private val layOutHeight = ArrayList<View>(0)

    private fun shown(): List<View> = (0 until childCount).map(::getChildAt).filter { it.visibility != GONE }

    private fun own(v: View) = (v.layoutParams as CellParams).own

    /** Gives [v] the exact-top fraction [f] and (when [setHeight]) exact cell height [height]. True when it has to be measured again. */
    private fun aim(v: View, f: Float, height: Float = Float.NaN, setHeight: Boolean = true): Boolean {
        val lp = v.layoutParams as CellParams
        val moved = lp.originFractionY != f
        val resized = setHeight && lp.exactHeightPx != height && !(lp.exactHeightPx.isNaN() && height.isNaN())
        if (!moved && !resized) return false
        lp.originFractionY = f
        if (setHeight) lp.exactHeightPx = height
        if (moved && readsFractionInMeasure(v)) {
            ExactOrigin.remeasureY(v)
            return true
        }
        if (v.isLaidOut) {
            if (moved) {
                if (ExactOrigin.relayoutY(v) && v !in layOutOrigin) layOutOrigin += v
            } else if (v !in layOutOrigin && v !in layOutHeight) {
                layOutHeight += v
            }
        }
        return false
    }

    /** Each row's exact height, device px, from its [cards]' own ([OwnHeight.tallest]), or null when one can't be told. */
    private fun exactRows(cards: List<View>, n: Int, count: Int): DoubleArray? {
        if (!square) {
            val rows = cards.chunked(n)
            val each = DoubleArray(rows.size) { r -> OwnHeight.tallest(rows[r].map(::own)) }
            return each.takeIf { it.none(Double::isNaN) }
        }
        // `1fr` rows: all as tall as the tallest card, or as a column is wide (the `::before`). Of a width nobody knows,
        // only that a card is taller than it by a px.
        val all = OwnHeight.tallest(cards.map(::own), exactTrack.coerceAtLeast(0.0), track.toDouble())
        return if (all.isNaN()) null else DoubleArray(count) { all }
    }

    /** [exactTrack] of [n] columns in a grid [width] px wide. GeckoView's tracks are whole app units. */
    private fun exactTrackIn(width: Int, n: Int): Double {
        val exact = ExactOrigin.exactWidthOf(this, width)?.takeIf { ExactOrigin.knowsWidth(this) } ?: return Double.NaN
        val dp = resources.displayMetrics.density.toDouble()
        return floor((exact - paddingLeft - paddingRight - gapPx.toDouble() * (n - 1)) / n / dp * 60 + 0.5) / 60 * dp
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        fractionOnly = false
        val n = columns.coerceAtLeast(1)
        val padX = paddingLeft + paddingRight
        val padY = paddingTop + paddingBottom
        val specWidth = MeasureSpec.getSize(widthMeasureSpec)
        val inner = (specWidth - padX).coerceAtLeast(0)
        // `minmax(0, 1fr)`: equal tracks of what the gaps leave, edges rounded so the tracks tile the width exactly.
        val track = max(0f, (inner - gapPx * (n - 1)) / n)
        this.track = track
        exactTrack = exactTrackIn(specWidth, n)
        // Empty tracks affect the width, but only occupied columns need coordinates.
        val cards = shown()
        // The square grid's ::before shares cell one with the first card and stays when every card hides.
        val cells = if (square) max(1, cards.size) else cards.size
        val occupied = min(n, cells)
        colLeft = IntArray(occupied) { (it * (track + gapPx)).roundToInt() }
        colRight = IntArray(occupied) { (it * (track + gapPx) + track).roundToInt() }

        val rows = if (cells == 0) 0 else 1 + (cells - 1) / n
        val childHeightSpec = getChildMeasureSpec(heightMeasureSpec, padY, LayoutParams.WRAP_CONTENT)
        fun measureOwn(i: Int) {
            val v = cards[i]
            val w = colRight[i % n] - colLeft[i % n]
            val stale = own(v).stale(v, w, childHeightSpec)
            v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), childHeightSpec)
            if (stale) own(v).read(v, w, childHeightSpec)
        }
        val fy = ExactOrigin.ofY(this)
        // Each card from its row's exact top as far as it's known before the measure, so that it's measured once.
        var at = 0.0
        for (r in 0 until rows) {
            val inRow = r * n until min(cards.size, (r + 1) * n)
            for (i in inRow) {
                if (r == 0 || !square) aim(cards[i], if (at.isNaN()) fy else ExactOrigin.fraction(fy + paddingTop + at), setHeight = false)
                measureOwn(i)
            }
            at += OwnHeight.tallest(inRow.map { own(cards[it]) }) + gapPx
        }
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val available = MeasureSpec.getSize(heightMeasureSpec) - padY
        val heights = IntArray(rows)
        val tops = IntArray(rows)
        var content = 0
        // Each row's exact height while none is stretched past it.
        var rowExact: DoubleArray? = null
        var settled = false
        for (pass in 0..cards.size) {
            val exact = if (settled) break else exactRows(cards, n, rows)
            val total = exact?.let { it.sum() + gapPx.toDouble() * (rows - 1).coerceAtLeast(0) } ?: Double.NaN
            exactHeightPx = (padY + total).toFloat()
            settled = true
            if (exact == null) {
                rowExact = null
                content = wholeRows(cards, n, heights)
                if (heightMode == MeasureSpec.EXACTLY && rows > 0 && available > content) {
                    // The free height in equal shares, the remainder to the first rows so the rows fill it exactly.
                    val free = available - content
                    for (r in 0 until rows) heights[r] += free / rows + (if (r < free % rows) 1 else 0)
                    content = available
                }
                for (r in 1 until rows) tops[r] = tops[r - 1] + heights[r - 1] + wholeGap
                for (i in cards.indices) if (aim(cards[i], fy, Float.NaN)) { measureOwn(i); settled = false }
                continue
            }
            // Stretched past its own height, each row gets the same share of what's free.
            val share = if (heightMode == MeasureSpec.EXACTLY && rows > 0 && available - total >= 1) (available - total) / rows else 0.0
            rowExact = exact.takeIf { share == 0.0 }
            var top = 0.0
            for (r in 0 until rows) {
                val f = ExactOrigin.fraction(fy + paddingTop + top)
                val height = exact[r] + share
                tops[r] = ExactOrigin.snap(fy, top)
                heights[r] = ExactOrigin.snap(fy, top + height) - tops[r]
                for (i in r * n until min(cards.size, (r + 1) * n)) if (aim(cards[i], f, height.toFloat())) { measureOwn(i); settled = false }
                top += height + gapPx
            }
            content = ExactOrigin.snap(fy, total + share * rows)
        }
        rowHeight = heights
        rowTop = tops
        cards.forEachIndexed { i, v ->
            val c = i % n
            val w = colRight[c] - colLeft[c]
            val h = heights[i / n]
            // One that sets its row's height, a px less than the cell only because the cell's edges are rounded, is laid out at
            // the cell and not measured again for a px of its own, as in a section ([HaGridLayout], #3305).
            val rounded = h == v.measuredHeight + 1 && v.measuredWidth == w && v is ExactHeight && rowExact?.let { abs(it[i / n] - own(v).exact) < 0.01 } == true &&
                !readsFractionInMeasure(v) && !holdsDefiniteHeight(v)
            (v.layoutParams as CellParams).laidHeight = if (rounded) h else -1
            if (rounded) return@forEachIndexed
            // A card already at its cell's size is done, unless it lays out differently at a height that's given.
            if (v.measuredWidth != w || v.measuredHeight != h || holdsDefiniteHeight(v)) {
                v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            }
        }
        val width = resolveSize(inner + padX, widthMeasureSpec)
        val height = when (heightMode) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightMeasureSpec)
            MeasureSpec.AT_MOST -> min(content + padY, MeasureSpec.getSize(heightMeasureSpec))
            else -> content + padY
        }
        setMeasuredDimension(width, height)
        if (heightMode != MeasureSpec.EXACTLY) mainHeightPx = (padY + wholeRows(cards, n, IntArray(rows))).let { if (exactHeightPx.isNaN() || it == height) -1 else it }
    }

    /** The rows in whole px, into [heights]: as laid out while a card in one reports no exact height. Returns their height with the gaps. */
    private fun wholeRows(cards: List<View>, n: Int, heights: IntArray): Int {
        heights.fill(0)
        cards.forEachIndexed { i, v -> heights[i / n] = max(heights[i / n], own(v).let { if (exactHeightPx.isNaN()) it.px else it.main }) }
        // `1fr` rows: all as tall as the tallest, and the `::before` makes that at least a column's width.
        if (square && heights.isNotEmpty()) heights.fill(max(heights.max(), colRight[0] - colLeft[0]))
        return heights.sum() + wholeGap * (heights.size - 1).coerceAtLeast(0)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val n = columns.coerceAtLeast(1)
        // `display: grid` runs from the inline start: the right in a right-to-left page ([pageRtl]).
        val rtl = pageRtl(this)
        val innerRight = (r - l) - paddingRight
        shown().forEachIndexed { i, v ->
            val c = i % n
            // Shown since the measure: it has a cell in the layout it asked for.
            if (i / n !in rowTop.indices || c !in colLeft.indices) return@forEachIndexed
            val top = paddingTop + rowTop[i / n]
            val left = if (rtl) innerRight - colRight[c] else paddingLeft + colLeft[c]
            val laid = (v.layoutParams as CellParams).laidHeight
            v.layout(left, top, left + v.measuredWidth, top + if (laid >= 0) laid else v.measuredHeight)
        }
        for (i in layOutOrigin.indices) ExactOrigin.layOutReaders(layOutOrigin[i], heightOnly = false)
        for (i in layOutHeight.indices) {
            val v = layOutHeight[i]
            if (v !in layOutOrigin) ExactOrigin.layOutReaders(v, heightOnly = true)
        }
        layOutOrigin.clear()
        layOutHeight.clear()
    }

    companion object {
        /**
         * Whether [v] is a [LaysOutInDefiniteHeight] card, or a wrapper, grid or stack that shows one. It stops at each
         * card: what a card holds is its own.
         */
        private fun holdsDefiniteHeight(v: View): Boolean {
            if (v is LaysOutInDefiniteHeight) return v.changesInDefiniteHeight
            if (v is CardSurface || v !is ViewGroup) return false
            for (i in 0 until v.childCount) v.getChildAt(i).let { if (it.visibility != GONE && holdsDefiniteHeight(it)) return true }
            return false
        }

        /**
         * The width a grid card's track gives [card] to a fraction of a px, as the browser lays it out (a 150 px grid
         * card of two columns: 106.5 device px at 1.5, where the cells are 107 and 106), while [card] is measured in
         * one: its parents up to the grid, if any, neither pad nor indent it. Null outside a grid card, or inside
         * another card.
         */
        fun exactWidth(card: View): Float? = gridAround(card)?.track

        /** [exactWidth], from the grid card's own exact width: what [card]'s height is worked out from. Null when that isn't known. */
        internal fun knownWidth(card: View): Float? = gridAround(card)?.exactTrackPx

        /** The grid card whose track is as wide as [card], or null. */
        private fun gridAround(card: View): GridCardLayout? {
            var v: View = card
            var p = v.parent
            while (p is ViewGroup) {
                val lp = v.layoutParams as? ViewGroup.MarginLayoutParams
                if (lp != null && (lp.leftMargin != 0 || lp.rightMargin != 0)) return null
                if (p is GridCardLayout) return p
                if (p is CardSurface || p.paddingLeft != 0 || p.paddingRight != 0) return null
                v = p
                p = v.parent
            }
            return null
        }
    }
}
