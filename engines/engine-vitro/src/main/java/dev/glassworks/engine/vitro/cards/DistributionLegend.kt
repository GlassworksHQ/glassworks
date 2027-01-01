/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ObjectAnimator
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.LaysOutFromOriginY
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * hui-distribution-card's `.legend`: a wrapping list, 12 px apart, of a 12 px dot, the entity's name (12 px on the page's 1.6 lines)
 * and its value in the secondary color. A tap takes an entity out of the bar, its name struck through at half the opacity, and puts it
 * back; one with nothing to show is at half the opacity and takes no tap. A name too long for the list wraps, and is never narrower than
 * its longest word (`min-width: auto`): in a list too narrow for that the value runs past the edge.
 *
 * Collapsed, the list shows what fits in two rows, three under 450 px, and a "More (N)" chip ([ChartLegendView.fitInRows]). With [limit]
 * (Home Assistant 2026.10) it's that many entries, whatever they take.
 */
internal class DistributionLegend(
    private val ctx: VitroCardContext,
    private val limit: (() -> Int)?,
    private val onToggle: (String) -> Unit,
) : ViewGroup(ctx.context), ExactHeight, LaysOutFromOriginY {
    /** One entity. [off]: taken out of the bar. [empty]: no value to show in it. */
    data class Entry(val id: String, val name: String, val value: String, val color: Int, val off: Boolean, val empty: Boolean)

    private val gap = 12f * ctx.dp
    private val dot = 12f * ctx.dp
    private val space = 4f * ctx.dp
    private val size = ctx.pageSize(PageSize.S)
    private val line = LINE * size * ctx.dp * ctx.theme.fontScale

    private val items = ArrayList<Item>()
    private val chip = LegendChip(ctx) { expanded = !expanded }

    /** Where the chip is in its `li`, a line of the page's text with the chip in the middle of it, and how high that is, px. */
    private val chipLine = TitleIconLine(cssText(ctx, ctx.pageSize(PageSize.M), Color.BLACK).paint, 24f * ctx.dp, LINE)

    /** `_expandLegend`. */
    var expanded = false
        set(v) { if (field != v) { field = v; if (v) bind(items.size); requestLayout() } }

    /** How many entries the collapsed list shows, as last measured. */
    internal var fit = 0
        private set

    override var exactHeightPx = 0f
        private set

    init {
        addView(chip)
    }

    /** An entry's `li`: laid out here, and it takes the tap. */
    private inner class Item : ViewGroup(ctx.context) {
        lateinit var entry: Entry
        val fill = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        val bullet = View(ctx.context).apply { background = fill }
        val name = cssBlockText(ctx, size, ctx.primaryInk)
        val value: TextView = cssText(ctx, size, ctx.secondaryInk).apply {
            (this as? GeckoCutText)?.pageParagraph = true
            maxLines = 1
        }
        private var fade: ObjectAnimator? = null

        /** Its natural width, its width in the list, and its height, px. */
        var natural = 0f
        var exactWidth = 0f
        var exactHeight = 0f
        private var nameWidth = 0f
        private var valueWidth = 0f
        private var longestWord = 0f

        init {
            clipChildren = false
            addView(bullet)
            addView(name)
            addView(value)
            isClickable = true
            setGuardedClickListener { if (!entry.empty) onToggle(entry.id) }
            VitroAccess.role(this, A11yRole.TOGGLE_BUTTON, checked = { !entry.off })
            ctx.onColors(this) {
                name.setTextColor(ctx.primaryInk)
                value.setTextColor(ctx.secondaryInk)
            }
        }

        fun bind(e: Entry, first: Boolean) {
            val before = if (first) null else entry
            entry = e
            if (before?.name != e.name) {
                name.text = e.name
                lineBox(ctx, name, size, LINE)
            }
            if (before?.value != e.value) {
                value.text = e.value
                lineBox(ctx, value, size, LINE)
                value.visibility = if (e.value.isEmpty()) GONE else VISIBLE
            }
            fill.setColor(e.color)
            name.paintFlags = if (e.off) name.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG else name.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
            isEnabled = !e.empty
            contentDescription = listOf(e.name, e.value).filter { it.isNotEmpty() }.joinToString(", ")
            val opacity = if (e.off || e.empty) 0.5f else 1f
            fade?.cancel()
            // `transition: opacity 0.2s`, for the one that was tapped.
            if (before != null && before.id == e.id && before.off != e.off && isShown) {
                fade = ObjectAnimator.ofFloat(this, View.ALPHA, alpha, opacity).setDuration(200).also { it.start() }
            } else {
                alpha = opacity
            }
            if (before?.name != e.name || before.value != e.value) {
                nameWidth = if (e.name.isEmpty()) 0f else CssFlex.width(name, e.name)
                valueWidth = if (e.value.isEmpty()) 0f else CssFlex.width(value)
                longestWord = if (before?.name == e.name) longestWord else longestWord(e.name)
                natural = around + nameWidth
            }
        }

        /** What its dot, its gaps and its value take. The value has 4 px more on its left, in every language. */
        private val around get() = dot + space + if (valueWidth > 0f) 2 * space + valueWidth else 0f

        private fun longestWord(text: String): Float {
            val breaks = BreakIterator.getLineInstance(Locale.ROOT).apply { setText(text) }
            var longest = 0f
            var from = breaks.first()
            var to = breaks.next()
            while (to != BreakIterator.DONE) {
                longest = max(longest, CssFlex.width(name, text.substring(from, to).trimEnd()))
                from = to
                to = breaks.next()
            }
            return longest
        }

        fun fitInto(room: Float) {
            val words = min(nameWidth, max(longestWord, room - around))
            val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            // All of it on one line, unless the list is narrower. A view a part of a px too narrow would wrap the last word.
            name.measure(if (words < nameWidth) MeasureSpec.makeMeasureSpec(max(words.toInt(), ceil(longestWord).toInt()), MeasureSpec.AT_MOST) else free, free)
            value.measure(free, free)
            exactWidth = around + words
            exactHeight = if (name.text.isEmpty() && valueWidth == 0f) dot else max(dot, max(1, name.lineCount) * line)
            setMeasuredDimension(ceil(exactWidth).toInt(), ExactOrigin.roundHalfUp(exactHeight.toDouble()))
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(measuredWidth, measuredHeight)
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit
        override fun hasOverlappingRendering(): Boolean = false

        /** Places the item at [x] and its middle at [middle], both px in the list whose top is at [from] on the page. */
        fun place(x: Float, middle: Float, from: Float, rtl: Boolean) {
            val left = Math.round(x)
            val top = ExactOrigin.roundHalfUp((from + middle - exactHeight / 2).toDouble())
            layout(left, top, left + measuredWidth, top + measuredHeight)
            val side = ExactOrigin.roundHalfUp(dot.toDouble())
            fun at(v: View, start: Float, width: Float, above: Float) {
                val exact = x + (if (rtl) exactWidth - start - width else start) - left
                val from2 = Math.round(exact)
                // A text hugs the start of its view, which is up to a px wider: the right in a right-to-left page.
                v.translationX = if (v is TextView) exact - from2 - (if (rtl) v.measuredWidth - width else 0f) else 0f
                val y = ExactOrigin.roundHalfUp((from + middle - above / 2).toDouble()) - top
                if (v is TextView) v.layout(from2, y, from2 + v.measuredWidth, y + v.measuredHeight) else v.layout(from2, y, from2 + side, y + side)
            }
            at(bullet, 0f, dot, dot)
            at(name, dot + space, exactWidth - around, name.lineCount * line)
            baseline(name, middle - name.lineCount * line / 2, from, top)
            if (valueWidth > 0f) {
                // `margin-left`, not a margin at the start: in a right-to-left page it's past the value's end.
                at(value, exactWidth - valueWidth - if (rtl) space else 0f, valueWidth, line)
                baseline(value, middle - line / 2, from, top)
            }
        }

        private fun baseline(v: TextView, lineTop: Float, from: Float, top: Int) {
            val down = GeckoSnap.baselineInLine(v.paint, GeckoSnap.au(line, ctx.dp), ctx.dp)
            v.baselineAt(GeckoSnap.snap(GeckoSnap.au(from + lineTop, ctx.dp) + down, ctx.dp) - top)
        }
    }

    /** Each entry at its widest since the list had another width, or other entities: values change, and the chip doesn't flicker. */
    private var widest = FloatArray(0)
    private var widestFor = -1
    private var measuredFor = -1

    /** The entries as last given, and how many of them were measured to fit, none before the first measure. */
    private var entries: List<Entry> = emptyList()
    private var measured = false

    /** An entry past the fit waits with what it says until it's seen or the list has another width: nothing is laid out for it. */
    fun show(entries: List<Entry>) {
        val same = entries.size == items.size
        this.entries = entries
        while (items.size > entries.size) removeView(items.removeAt(items.size - 1))
        while (items.size < entries.size) items.size.let { i -> items += Item().also { addView(it, i); it.bind(entries[i], first = true) } }
        val changed = bind(if (same && measured && !expanded) fit else entries.size)
        if (!same) widestFor = -1
        if (changed || !same) requestLayout()
    }

    /** Gives the first [count] entries what they say now. Whether any said something else. */
    private fun bind(count: Int): Boolean {
        var changed = false
        for (i in 0 until min(count, items.size)) {
            if (items[i].entry == entries[i]) continue
            items[i].bind(entries[i], first = false)
            changed = true
        }
        return changed
    }

    /** Whether an entry shown runs past the list's edge, as last measured. */
    val overflows: Boolean get() = shown().any { it.exactWidth > measuredWidth + 0.5f }

    internal val entryViews: List<View> get() = items
    internal val chipView: View get() = chip

    private fun hiddenBy(fit: Int) = items.size - fit
    private fun shown(): List<Item> = if (expanded) items else items.subList(0, fit)
    private val showsChip get() = fit < items.size

    private fun measureFit(width: Float) {
        limit?.let { most ->
            fit = min(items.size, most())
            return
        }
        if (width.toInt() != widestFor) {
            widestFor = width.toInt()
            widest = FloatArray(items.size)
        }
        for ((i, item) in items.withIndex()) widest[i] = max(widest[i], item.exactWidth)
        val rows = if (width / ctx.dp < ChartLegendView.NARROW_WIDTH) ChartLegendView.NARROW_MAX_ROWS else ChartLegendView.MAX_ROWS
        // The chip's width goes by how many it hides, which goes by its width: the frontend settles that over its resize
        // observer, here in a few rounds ([ChartLegendView]).
        fit = items.size
        for (round in 0 until 4) {
            val next = ChartLegendView.fitInRows(widest, chip.widthWith(LegendChip.text(expanded, hiddenBy(fit))).toFloat(), width, gap, rows)
            if (next == fit) break
            fit = next
        }
    }

    private class Row(val views: MutableList<View> = ArrayList(), var end: Float = 0f, var height: Float = 0f)
    private var rows: List<Row> = emptyList()

    private fun widthOf(v: View) = (v as? Item)?.exactWidth ?: v.measuredWidth.toFloat()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        if (width != measuredFor) bind(items.size)
        measuredFor = width
        measured = true
        for (i in items) i.fitInto(width.toFloat())
        measureFit(width.toFloat())
        // More of them fit than before.
        if (bind(if (expanded) items.size else fit)) {
            for (i in items) i.fitInto(width.toFloat())
            measureFit(width.toFloat())
        }
        chip.show(LegendChip.text(expanded, hiddenBy(fit)), expanded)
        chip.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(ExactOrigin.roundHalfUp(24.0 * ctx.dp), MeasureSpec.EXACTLY))
        val out = ArrayList<Row>()
        for (v in if (showsChip) shown() + chip else shown()) {
            val w = widthOf(v)
            val last = out.lastOrNull()
            // A hair of a float's error doesn't wrap what fits.
            val row = if (last != null && last.end + gap + w <= width + 0.01f) last.also { it.end += gap } else Row().also { out += it }
            row.views += v
            row.end += w
            row.height = max(row.height, (v as? Item)?.exactHeight ?: chipLine.height)
        }
        rows = out
        exactHeightPx = out.map { it.height }.sum() + max(0, out.size - 1) * gap
        setMeasuredDimension(width, ExactOrigin.roundHalfUp(exactHeightPx.toDouble()))
    }

    override fun layOutFromOriginY() = onLayout(false, left, top, right, bottom)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val visible = shown()
        for (i in items) i.visibility = if (i in visible) VISIBLE else INVISIBLE
        chip.visibility = if (showsChip) VISIBLE else INVISIBLE
        val rtl = pageRtl(this)
        // The list's own exact top: its column rounds it on its own.
        val from = ExactOrigin.ofY(this) + ((layoutParams as? CssColumn.RowParams)?.startsPx ?: 0f)
        var y = 0f
        for (row in rows) {
            var start = 0f
            for (v in row.views) {
                val w = widthOf(v)
                val x = if (rtl) r - l - start - w else start
                if (v is Item) v.place(x, y + row.height / 2, from, rtl) else {
                    // The `li` is stretched to its row, and the chip on the line at its top.
                    val top = ExactOrigin.roundHalfUp((from + y + chipLine.iconDown).toDouble())
                    v.layout(Math.round(x), top, Math.round(x) + v.measuredWidth, top + v.measuredHeight)
                }
                start += w + gap
            }
            y += row.height + gap
        }
    }

    /** How far the finger that's down is moved: the space between two entries is half the one's and half the other's. */
    private var toX = 0f
    private var toY = 0f

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            toX = 0f
            toY = 0f
            for (i in items) {
                if (i.visibility != VISIBLE) continue
                val x = e.x.coerceIn(i.left.toFloat(), i.right - 1f) - e.x
                val y = e.y.coerceIn(i.top.toFloat(), i.bottom - 1f) - e.y
                if (abs(x) <= gap / 2 && abs(y) <= gap / 2) {
                    toX = x
                    toY = y
                    break
                }
            }
        }
        val x = toX
        val y = toY
        e.offsetLocation(x, y)
        return super.dispatchTouchEvent(e).also { e.offsetLocation(-x, -y) }
    }

    private companion object {
        /** `--ha-line-height-normal`. */
        const val LINE = 1.6f
    }
}
