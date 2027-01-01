/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.model.BubbleSubButtons
import kotlin.math.floor

/**
 * What a card's row keeps for its icon and margins, CSS px, when its sub-buttons and buttons need the rest; nothing with
 * sub-buttons along the bottom ([pinned]: `.fixed-top .bubble-content-container { overflow: hidden }`).
 */
internal fun bubbleRowLeast(pinned: Boolean, showIcon: Boolean, large: Boolean): Float = if (pinned) 0f else if (!showIcon) 32f else if (large) 76f else 70f

/**
 * Where Bubble's stylesheet (components/sub-button/styles.css) puts a card's sub-buttons, in CSS px from the card's start
 * edge and top. [natural]: a button's own width (its text and icon with their padding), null while it is hidden. [grid]:
 * the card's layout puts the ones at its end in a grid, [rowSize] rows of the card tall (`--row-size`), each [rowHeight]
 * with [cardGap] between them (`--row-height` and `--row-gap`).
 */
internal class BubbleSubLayout(
    private val subs: BubbleSubButtons, private val grid: BubbleSubButtons.Grid? = null, private val rowSize: Float = 1f,
    private val rowHeight: Float = 56f, private val cardGap: Float = 8f,
    private val style: (BubbleSubButtons.Button) -> Size? = { null },
    private val natural: (BubbleSubButtons.Button) -> Float?,
) {
    class Size(val width: Float?, val height: Float?)
    class Box(val x: Float, val y: Float, val w: Float, val h: Float)

    val boxes = LinkedHashMap<BubbleSubButtons.Button, Box>()
    /** Exact CSS bounds of each placed bottom group (`put`), for group-scoped tap-to-open sliders. */
    val groupBoxes = LinkedHashMap<BubbleSubButtons.Group, Box>()

    private fun shown(g: BubbleSubButtons.Group) = g.buttons.filter { natural(it) != null }
    private fun shown(groups: List<BubbleSubButtons.Group>) = groups.filter { shown(it).isNotEmpty() }

    private val BubbleSubButtons.Button.tall: Float
        get() = style(this)?.height ?: if (!inlineSlider && grid == BubbleSubButtons.Grid.TWO_ROWS) SHORT else height

    /** A button's width before its group has any to give or take: its own `width`, else its content's, 36 px at least. */
    private fun basis(b: BubbleSubButtons.Button, group: Float?, share: Int): Float {
        style(b)?.width?.let { return maxOf(MIN, it) }
        val w = b.width ?: return maxOf(MIN, natural(b)!!)
        // ensureSliderForSubButton sets the wrapper width directly, without taking out any gaps.
        if (b.inlineSlider) return if (group == null) w else w / 100f * group
        // `applyWidthStyles`: a share of the group, less its part of the gaps between the buttons with a width.
        return if (group == null) maxOf(MIN, w) else maxOf(MIN, w / 100f * group - if (share > 0) (share - 1) * GAP / share else 0f)
    }

    /** The width [g] asks for. */
    private fun width(g: BubbleSubButtons.Group): Float = shown(g).map { basis(it, null, 0) }.let { w -> if (g.column) w.max() else w.sum() + GAP * (w.size - 1) }
    private fun height(g: BubbleSubButtons.Group): Float = shown(g).map { it.tall }.let { h -> if (g.column) h.sum() + GAP * (h.size - 1) else h.max() }

    /** The width of what stands at the card's end, 0 with nothing there. */
    val mainWidth: Float get() = cells()?.width ?: shown(subs.main).map(::width).let { w -> if (w.isEmpty()) 0f else if (subs.mainRows) w.max() else w.sum() + GAP * (w.size - 1) }

    /** Places everything on a card [width] by [height]. [top]: where `main` starts, centered when null. [from]: the least it may start at. [after]: what a card has after it, its own buttons. */
    fun place(width: Float, height: Float, top: Float?, from: Float, after: Float = 0f) {
        boxes.clear()
        groupBoxes.clear()
        placeMain(maxOf(from, width - EDGE - after - mainWidth), height, top)
        placeBottom(width - 2 * EDGE, height - EDGE)
    }

    private fun placeMain(left: Float, height: Float, top: Float?) {
        val groups = shown(subs.main).ifEmpty { return }
        cells()?.let { return it.place(left, top ?: ((height - it.height) / 2f)) }
        val tall = groups.map(::height).let { if (subs.mainRows) it.sum() + GAP * (it.size - 1) else it.max() }
        var x = left
        var y = top ?: ((height - tall) / 2f)
        for (g in groups) {
            val h = height(g)
            if (subs.mainRows) {
                put(g, x, y, mainWidth, h, bottom = false)
                y += h + GAP
            } else {
                val w = width(g)
                put(g, x, y + (tall - h) / 2f, w, h, bottom = false)
                x += w + GAP
            }
        }
    }

    /**
     * `.sub-buttons-grid` and `.rows-2 .bubble-sub-button-container`: what stands at the card's end, a group or a button
     * of its own, in cells filled column by column. One alone spans all the rows (`:has(> :last-child:nth-child(2))`, after
     * Bubble's own `<style>`). Null without a grid.
     */
    private fun cells(): Cells? {
        val kind = grid ?: return null
        val all = if (subs.apart) subs.main.flatMap { g -> g.buttons.map { Cell(null, it) } } else subs.main.map { Cell(it, it.buttons.first()) }
        val shown = all.filter { c -> if (c.group != null) shown(c.group).isNotEmpty() else natural(c.button) != null }
        return if (shown.isEmpty()) null else Cells(kind, shown, alone = all.size == 1)
    }

    /** A group (an empty one is never there), or with none a [button] of its own. */
    private class Cell(val group: BubbleSubButtons.Group?, val button: BubbleSubButtons.Button)

    private inner class Cells(kind: BubbleSubButtons.Grid, private val of: List<Cell>, private val alone: Boolean) {
        private val two = kind == BubbleSubButtons.Grid.TWO_ROWS
        /** `repeat(var(--row-size), 1fr)` is no list for a part of a row, and leaves one; the other's `calc()` rounds. */
        private val rows = if (two) maxOf(1, floor(2 * rowSize + 0.5f).toInt()) else if (rowSize >= 1f && rowSize == floor(rowSize)) rowSize.toInt() else 1
        private val columnGap = if (two) 4f else GAP
        /** Between the card's edges and the rows alike: what the buttons leave of its height, shared. */
        private val rowGap = if (two) 4f else ((rowHeight - 36f) * rowSize + cardGap * (rowSize - 1f)) / (rowSize + 1f)
        private val columns = if (alone) listOf(of) else of.chunked(rows)
        private fun w(c: Cell): Float = c.group?.let(::width) ?: basis(c.button, null, 0)
        private fun h(c: Cell): Float = c.group?.let(::height) ?: c.button.tall
        private val widths = columns.map { c -> c.maxOf(::w) }
        /** As tall as the tallest in each; `1fr` rows are all as tall as the tallest of them all, an empty one too. */
        private val heights = if (alone) floatArrayOf(maxOf(h(of[0]), rowGap * (rows - 1))) else FloatArray(rows) { r -> if (two) columns.mapNotNull { it.getOrNull(r) }.maxOfOrNull(::h) ?: 0f else of.maxOf(::h) }
        val width = widths.sum() + columnGap * (widths.size - 1)
        val height = heights.sum() + rowGap * (heights.size - 1)

        fun place(left: Float, top: Float) {
            var x = left
            columns.forEachIndexed { i, column ->
                var y = top
                column.forEachIndexed { r, c ->
                    val at = y + (heights[r] - h(c)) / 2f
                    if (c.group != null) put(c.group, x, at, widths[i], h(c), bottom = false) else boxes[c.button] = Box(x, at, w(c), h(c))
                    y += heights[r] + rowGap
                }
                x += widths[i] + columnGap
            }
        }
    }

    private fun placeBottom(width: Float, end: Float) {
        val groups = shown(subs.bottom).ifEmpty { return }
        if (subs.bottomRows) {
            var y = end - groups.map(::height).sum() - GAP * (groups.size - 1)
            for (g in groups) { put(g, EDGE, y, width, height(g), bottom = true); y += height(g) + GAP }
            return
        }
        // `alignment-lanes-active`: the groups by their alignment, start, center, fill and end. A lane grows when it is
        // the center's or a button in it fills; the last one keeps to the end when none does.
        val lanes = groups.groupBy { it.lane }.toSortedMap()
        val fills = { g: BubbleSubButtons.Group -> g.lane == BubbleSubButtons.Lane.FILL || shown(g).any { it.fill } }
        val size = lanes.values.map { of -> of.map(::width).sum() + GAP * (of.size - 1) }
        val grows = lanes.map { (lane, of) -> lane == BubbleSubButtons.Lane.CENTER || of.any(fills) }
        val widths = flex(width, lanes.keys.mapIndexed { i, lane ->
            val fill = lane == BubbleSubButtons.Lane.FILL
            Item(if (fill) width else if (grows[i]) 0f else size[i], grow = grows[i], shrink = grows[i], min = 0f)
        })
        val tall = groups.maxOf(::height)
        var x = EDGE
        val slack = width - widths.sum() - GAP * (widths.size - 1)
        lanes.entries.forEachIndexed { i, (lane, of) ->
            if (lane == BubbleSubButtons.Lane.END && slack > 0f) x += slack
            val inner = flex(widths[i], of.map { g -> if (fills(g)) Item(0f, grow = true, shrink = true, min = 0f) else Item(width(g), grow = false, shrink = false, min = 0f) })
            var at = x + offset(lane, widths[i] - inner.sum() - GAP * (inner.size - 1))
            of.forEachIndexed { k, g ->
                val h = height(g)
                put(g, at, end - tall + (tall - h) / 2f, inner[k], h, bottom = true)
                at += inner[k] + GAP
            }
            x += widths[i] + GAP
        }
    }

    private fun offset(lane: BubbleSubButtons.Lane, free: Float): Float = when (lane) {
        BubbleSubButtons.Lane.CENTER -> free / 2f
        BubbleSubButtons.Lane.END -> free
        else -> 0f
    }

    /** Bottom sliders always take percentages. Other bottom buttons use pixels in aligned groups. */
    private fun put(g: BubbleSubButtons.Group, x: Float, y: Float, w: Float, h: Float, bottom: Boolean) {
        if (bottom) groupBoxes[g] = Box(x, y, w, h)
        val of = shown(g)
        val share = if (g.column) 0 else g.buttons.count { it.width != null }
        val own = { b: BubbleSubButtons.Button ->
            val percent = bottom && (b.inlineSlider || g.lane == BubbleSubButtons.Lane.FILL)
            basis(b, if (percent) w else null, share)
        }
        if (g.column) {
            var at = y
            // space-* is invalid for align-items. The default stretches only auto widths.
            val align = g.justify?.takeUnless { it.startsWith("space") }
            for (b in of) {
                val bw = if (b.fill || (b.width == null && style(b)?.width == null && align == null)) w else own(b)
                boxes[b] = Box(x + spread(align, w - bw, 1).first, at, bw, b.tall)
                at += b.tall + GAP
            }
            return
        }
        val widths = flex(w, of.map {
            val min = if (it.inlineSlider) 0f else MIN
            // A flex basis of zero still leaves the plain button's two 8 px paddings. The slider wrapper has none.
            val padding = if (it.inlineSlider) 0f else 2 * PADDING
            if (it.fill) Item(padding, grow = true, shrink = true, min = min)
            else Item(own(it), grow = false, shrink = it.width == null && !it.inlineSlider, min = min)
        })
        val (first, between) = spread(g.justify, w - widths.sum() - GAP * (widths.size - 1), of.size)
        var at = x + first
        of.forEachIndexed { i, b ->
            boxes[b] = Box(at, y + (h - b.tall) / 2f, widths[i], b.tall)
            at += widths[i] + GAP + between
        }
    }

    /** `justify-content` with [free] px left among [n]: what goes before the first and between them. */
    private fun spread(justify: String?, free: Float, n: Int): Pair<Float, Float> = when (justify) {
        "end", "flex-end", "right" -> free to 0f
        "center" -> free / 2f to 0f
        "space-between" -> 0f to if (n > 1 && free > 0f) free / (n - 1) else 0f
        "space-around" -> if (free > 0f) free / n / 2f to free / n else 0f to 0f
        "space-evenly" -> if (free > 0f) free / (n + 1) to free / (n + 1) else 0f to 0f
        else -> 0f to 0f
    }

    internal class Item(val basis: Float, val grow: Boolean, val shrink: Boolean, val min: Float)

    companion object {
        const val PADDING = 8f
        const val GAP = 8f
        private const val EDGE = 8f
        private const val MIN = 36f
        private const val SHORT = 20f

        /** CSS's flexible lengths (css-flexbox-1, 9.7), with grow and shrink 0 or 1: [items]' widths in [room], [GAP] apart. */
        fun flex(room: Float, items: List<Item>): FloatArray {
            val space = room - GAP * (items.size - 1)
            val growing = items.map { maxOf(it.basis, it.min) }.sum() < space
            val out = FloatArray(items.size) { maxOf(items[it].basis, items[it].min) }
            val open = items.indices.filter { if (growing) items[it].grow else items[it].shrink && items[it].basis > items[it].min }.toMutableList()
            while (open.isNotEmpty()) {
                val free = space - items.indices.map { if (it in open) items[it].basis else out[it] }.sum()
                // Shrinking takes from each by its width, growing gives each the same.
                val sum = open.map { items[it].basis }.sum()
                for (i in open) out[i] = items[i].basis + if (growing) free / open.size else if (sum > 0f) free * items[i].basis / sum else 0f
                val short = open.filter { out[it] < items[it].min }
                if (short.isEmpty()) break
                for (i in short) { out[i] = items[i].min; open -= i }
            }
            return out
        }
    }
}
