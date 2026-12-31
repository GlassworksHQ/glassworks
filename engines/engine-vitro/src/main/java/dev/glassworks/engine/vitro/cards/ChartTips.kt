/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.plainCardColor
import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.PopupWindow
import dev.glassworks.engine.showForPanel
import dev.glassworks.engine.vitro.ui.BoxShadow
import dev.glassworks.engine.vitro.ui.BoxShadows
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** What the box over a tapped chart says: a part for the period, and one for the period it's compared with. */
internal class ChartTip(val parts: List<Part>) {
    /** [title], if any, in the middle over [under] and the [rows], with the [total] at the end. */
    class Part(val title: String?, val rows: List<Row>, val total: String? = null, val under: String? = null)

    /**
     * A dot in [color] and "name: value", with the name's [area] in the secondary color; without a color or a value, without
     * them. [tight]: right after its dot. [ltr]: the value reads from the left on any page.
     */
    class Row(color: Int?, val name: String, val value: String?, val area: String? = null, val tight: Boolean = false,
        private val ltr: Boolean = false, private val liveDot: (() -> Int)? = null,
    ) {
        val color: Int? = color
            get() = liveDot?.invoke() ?: field
        val end: String get() = if (value == null) "" else if (ltr && pageRtl()) ": \u202A$value\u202C" else ": $value"
    }

    /**
     * This in [lines] lines: the longest list gives its last rows up first, for a "…", and the titles and the totals stay. HA's
     * runs off a screen that's too short for it.
     */
    fun within(lines: Int): ChartTip {
        val fixed = parts.sumOf { listOfNotNull(it.title, it.under, it.total).size } + parts.size - 1
        val kept = parts.map { it.rows.size }.toMutableList()
        fun shown(i: Int) = if (kept[i] == parts[i].rows.size) kept[i] else kept[i] + 1
        while (fixed + kept.indices.sumOf(::shown) > lines) {
            val i = kept.indices.maxByOrNull { kept[it] } ?: break
            if (kept[i] == 0) break
            // The first row to go takes one more with it: the "…" has a line too.
            kept[i] -= if (kept[i] == parts[i].rows.size && kept[i] > 1) 2 else 1
        }
        if (kept.indices.all { kept[it] == parts[it].rows.size }) return this
        return ChartTip(parts.mapIndexed { i, p ->
            if (kept[i] == p.rows.size) p else Part(p.title, p.rows.take(kept[i]) + Row(null, "\u2026", null), p.total, p.under)
        })
    }

    /** Read by TalkBack as it's shown. */
    val words: String get() = parts.joinToString("\n") { p -> (listOfNotNull(p.title, p.under) + p.rows.map { listOfNotNull(it.name, it.area).joinToString(" · ") + it.end } + listOfNotNull(p.total)).joinToString("\n") }
}

/**
 * ECharts' tooltip as HA's charts have it on a touch screen (`ha-chart-base.ts`, measured in Firefox): 12 px text on 18 px
 * lines in a box 10 px round them, 20 px from the tap. A tap anywhere puts it away, one on the chart shows another.
 * One at a time. Main thread.
 */
internal object ChartTips {
    /** Where the box goes: 20 px off the tap, wherever the window has room, or 12 px beside it in the chart, at its [TOP] or [LEVEL] with the tap. */
    enum class Place { WINDOW, TOP, LEVEL }

    private var shown: PopupWindow? = null

    /** The chart the box on screen is over. */
    internal var owner: ChartView? = null
        private set

    /** The box on screen and its place in its chart's window, px: the parity harness draws it, as it's in a window of its own. */
    internal var placed: Pair<View, Rect>? = null
        private set

    /** What the box on screen says. */
    var showing: ChartTip? = null
        private set

    fun close() {
        val window = shown
        forget()
        window?.let { runCatching { it.dismiss() } }
    }

    private fun forget() {
        keep()
        shown = null
        showing = null
        placed = null
    }

    /** The box stays, whatever becomes of its chart: another takes it over, or [close] is called. */
    fun keep() {
        owner?.over = null
        owner?.removeOnAttachStateChangeListener(gone)
        owner = null
    }

    fun isOver(chart: ChartView) = owner === chart

    /** A popup is outside the card tree visited when a template answers. */
    fun repaint(chart: ChartView) {
        if (isOver(chart)) (placed?.first as? Shadowed)?.box?.repaint()
    }

    /** The box on screen is one that was [keep]t. */
    val kept: Boolean get() = shown != null && owner == null

    /** A box doesn't outlive its chart. */
    private val gone = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) { if (owner === v) close() }
    }

    /** Puts [chart]'s own box away, and leaves another chart's. */
    fun close(chart: ChartView) {
        if (owner === chart) close()
    }

    /** [again]: the box on screen says this now, in the same window, and TalkBack isn't told. */
    fun show(ctx: VitroCardContext, chart: ChartView, tip: ChartTip, x: Float, y: Float, over: ChartScene? = null, place: Place = Place.WINDOW, again: Boolean = false) {
        val open = shown?.takeIf { again && it.isShowing }
        // The box over the same chart goes on: what's over the chart is only changed, not taken off and put back.
        val same = open != null && owner === chart
        if (open == null) close() else if (!same) keep()
        if (!OpenWindows.canOpen(ctx.context, chart)) return close()
        val box = Box(ctx, tip, chart.rootView.width / ctx.dp - 2 * MARGIN, chart.rootView.height / ctx.dp - 2 * MARGIN)
        val root = chart.rootView
        val at = IntArray(2).also { chart.getLocationInWindow(it) }
        val dp = ctx.dp
        val mobile = root.width / dp <= 450f || root.height / dp <= 500f
        val rtl = pageRtl(chart)
        val left = (if (place == Place.WINDOW) place(x, box.widthCss, chart.width / dp, at[0] / dp, root.width / dp, mobile, 2f)
            else onScreen(beside(x, box.widthCss, chart.width / dp, rtl), box.widthCss, at[0] / dp, root.width / dp)) + if (rtl) 8f else 3f
        val height = chart.height / dp
        val top = when (place) {
            Place.WINDOW -> place(y, box.heightCss, height, at[1] / dp, root.height / dp, mobile, 0f)
            else -> onScreen(max(0f, min(if (place == Place.TOP) FROM_TOP else y - box.heightCss / 2, height - box.heightCss)), box.heightCss, at[1] / dp, root.height / dp)
        }
        val room = ceil(SHADOW * dp).toInt()
        val wide = ceil(box.widthCss * dp).toInt() + 2 * room
        val high = ceil(box.heightCss * dp).toInt() + 2 * room
        val px = Math.round(at[0] + left * dp) - room
        val py = Math.round(at[1] + top * dp) - room
        val shadowed = Shadowed(box, room, dp)
        fun over(window: PopupWindow) {
            // It goes with the chart it's on now: the entry for the one it was on is gone since [keep].
            if (!same) OpenWindows.add(OpenWindows.Window(ctx.context, chart, showing = { shown === window && owner === chart }, close = window::dismiss))
            owner = chart
            showing = tip
            placed = shadowed to Rect(px, py, px + wide, py + high)
            chart.over = over
            if (!same) chart.addOnAttachStateChangeListener(gone)
        }
        if (open != null) {
            (open.contentView as ViewGroup).let { it.removeAllViews(); it.addView(shadowed) }
            open.update(px, py, wide, high)
            return over(open)
        }
        val window = PopupWindow(FrameLayout(ctx.context).apply { addView(shadowed) }, wide, high, false).apply {
            contentView?.let(dev.glassworks.platform.Platform::guardAutofill)
            isTouchable = false
            isOutsideTouchable = true
            isClippingEnabled = false
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        window.setOnDismissListener { if (shown === window) forget() }
        runCatching {
            window.showForPanel(ctx.context) { showAtLocation(chart, Gravity.TOP or Gravity.LEFT, px, py) }
            shown = window
            over(window)
            @Suppress("DEPRECATION")
            chart.announceForAccessibility(tip.words)
        }
    }

    /**
     * `windowTooltipPosition` on one side: 20 px past the tap at [at], or before it when the chart ([view] long) ends there,
     * in the window 8 px from its ends, and on a phone in the chart too ([confine]).
     */
    internal fun place(at: Float, size: Float, view: Float, from: Float, window: Float, confine: Boolean, spare: Float): Float {
        val after = at + GAP
        val before = at - GAP - size
        var pos = if (after + size + spare > view) before else after
        if (confine) pos = max(0f, min(pos, view - size))
        fun fit(others: List<Float>, least: Float, most: Float): Float =
            if (size > most - least) least else (listOf(pos) + others).firstOrNull { it >= least && it + size <= most } ?: max(least, min(pos, most - size))
        val least = MARGIN - from
        val most = window - MARGIN - from
        if (!confine) return fit(listOf(after, before), least, most)
        val inside = max(0f, least) to min(view, most)
        return if (size > inside.second - inside.first) fit(emptyList(), least, most) else fit(listOf(after, before), inside.first, inside.second)
    }

    /** `offsetFromCursor`: 12 px past the tap at [x], on its left on a right-to-left page, or on its other side when the chart ([view] wide) ends there. */
    internal fun beside(x: Float, size: Float, view: Float, rtl: Boolean): Float {
        val right = x + BESIDE
        val left = x - BESIDE - size
        val first = if (rtl) left else right
        val pos = if (first + size <= view && first >= 0f) first else if (rtl) right else left
        return max(0f, min(pos, view - size))
    }

    /** [pos] in the chart, whose own place in the window is [from], moved in when the box would leave the window. */
    internal fun onScreen(pos: Float, size: Float, from: Float, window: Float): Float = max(MARGIN - from, min(pos, window - MARGIN - from - size))

    /** The box in [room] for its shadow, ECharts' own: `1px 2px 10px rgba(0, 0, 0, .2)`. */
    @SuppressLint("ViewConstructor")
    private class Shadowed(val box: Box, room: Int, dp: Float) : FrameLayout(box.context) {
        private val shadow = BoxShadows(listOf(BoxShadow(1f, 2f, 10f, 0f, 0x33000000)), dp, RADIUS * dp, keep = true)
        private val radii = FloatArray(8) { RADIUS * dp }
        private val edge = RectF()

        init {
            setPadding(room, room, room, room)
            addView(box, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }

        override fun dispatchDraw(canvas: Canvas) {
            edge.set(paddingLeft.toFloat(), paddingTop.toFloat(), (width - paddingRight).toFloat(), (height - paddingBottom).toFloat())
            shadow.draw(canvas, edge, radii)
            super.dispatchDraw(canvas)
        }
    }

    /** As far as its shadow goes. */
    private const val SHADOW = 14f
    private const val RADIUS = 4f
    private const val BESIDE = 12f
    private const val FROM_TOP = 10f
    private const val GAP = 20f
    private const val MARGIN = 8f

    /** The box itself, CSS px. */
    @SuppressLint("ViewConstructor")
    internal class Box(private val ctx: VitroCardContext, whole: ChartTip, mostCss: Float, tallestCss: Float = Float.MAX_VALUE) : View(ctx.context) {
        private val line = CardSurface.borderPx(1f, ctx.dp) / ctx.dp
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        private fun Paint.words(text: String, bold: Boolean, color: Int) = apply {
            chartFont(text, bold)
            textSize = SIZE
            this.color = color
            textAlign = Paint.Align.LEFT
        }

        private val tip = whole.within(((tallestCss - 2 * (PAD + line)) / LINE).toInt())
        private fun start(r: ChartTip.Row) = if (r.color == null) 0f else DOT + DOT_GAP
        private fun lead(r: ChartTip.Row) = if (r.color == null || r.tight) "" else " "
        private fun name(r: ChartTip.Row) = lead(r) + r.name + (if (r.area == null) "" else " · ")
        private fun wide(r: ChartTip.Row) = start(r) + ChartView.width(name(r) + r.area.orEmpty() + r.end)
        private val inner = min(mostCss - 2 * (PAD + line), tip.parts.maxOf { p ->
            maxOf(ChartView.width(p.title.orEmpty(), SIZE, true), ChartView.width(p.under.orEmpty()), p.rows.maxOfOrNull(::wide) ?: 0f, ChartView.width(p.total.orEmpty(), SIZE, true))
        })

        /** A row's words as they're drawn: its name, its area and its value. */
        private class Words(val name: String, val area: String?, val value: String)

        /** The same words, with a name (and the area after it) cut where its value would be past the box. */
        private fun words(r: ChartTip.Row): Words {
            val value = r.end
            val room = inner - start(r) - ChartView.width(value)
            val name = name(r)
            val area = r.area ?: return Words(cut(name, room), null, value)
            if (ChartView.width(name + area) <= room) return Words(name, area, value)
            val left = room - ChartView.width(name)
            // An area that would be cut to a letter or two is left out, with the dot before it.
            return if (left >= LEAST_AREA) Words(name, cut(area, left), value) else Words(cut(lead(r) + r.name, room), null, value)
        }

        /** [text] in [room], with "…" for what doesn't fit. */
        private fun cut(text: String, room: Float): String {
            if (ChartView.width(text) <= room + ROUNDING) return text
            var end = text.length
            while (end > 1 && ChartView.width(text.take(end).trimEnd() + "\u2026") > room) end -= if (Character.isLowSurrogate(text[end - 1])) 2 else 1
            return text.take(end).trimEnd() + "\u2026"
        }

        private val rows = tip.parts.map { p -> p.rows.map(::words) }

        /** Each row as it's drawn (tests). */
        val drawnRows: List<String> get() = rows.flatten().map { (it.name + it.area.orEmpty() + it.value).trim() }
        private fun lines(p: ChartTip.Part) = p.rows.size + listOfNotNull(p.title, p.under, p.total).size
        val widthCss = inner + 2 * (PAD + line)

        /** One empty line between the two periods. */
        val heightCss = (tip.parts.sumOf { lines(it) } + tip.parts.size - 1) * LINE + 2 * (PAD + line)

        init {
            contentDescription = whole.words
            repaint()
        }

        fun repaint() {
            background = GradientDrawable().apply {
                val fill = ctx.localFill("card-background-color", ctx.theme.plainCardColor)
                val divider = ctx.liveColor("divider-color")
                setColor(fill)
                cornerRadius = RADIUS * ctx.dp
                // Over the box, as a page draws a border: half of a stroke's own is over what's behind the box.
                setStroke(CardSurface.borderPx(1f, ctx.dp), if (Color.alpha(fill) == 255) WebIslandPage.over(divider, fill) else divider)
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            canvas.save()
            canvas.scale(ctx.dp, ctx.dp)
            canvas.translate(PAD + line, PAD + line)
            val rtl = pageRtl(this)
            val main = ctx.primaryInk
            var y = 0f
            fun put(text: String, x: Float, bold: Boolean, color: Int) {
                canvas.drawText(if (rtl) "\u200F$text" else text, x, floor((y + BASELINE) * ctx.dp + 0.5f) / ctx.dp, paint.words(text, bold, color))
            }
            // From the inline start: its left, or its right on a right-to-left page.
            fun from(start: Float, width: Float) = if (rtl) inner - start - width else start
            fun middle(text: String, bold: Boolean, color: Int) {
                put(text, (inner - ChartView.width(text, SIZE, bold)) / 2, bold, color)
                y += LINE
            }
            for ((i, p) in tip.parts.withIndex()) {
                if (i > 0) y += LINE
                p.title?.let { middle(it, true, main) }
                p.under?.let { middle(it, false, ctx.secondaryInk) }
                for ((n, r) in p.rows.withIndex()) {
                    val words = rows[i][n]
                    r.color?.let {
                        paint.color = it
                        canvas.drawCircle(from(0f, DOT) + DOT / 2, y + LINE / 2 + 0.33f, DOT / 2, paint)
                    }
                    var x = start(r)
                    val area = words.area
                    for ((text, color) in listOf(words.name + (if (area == null) words.value else "") to main) + if (area == null) emptyList() else listOf(area to ctx.secondaryInk, words.value to main)) {
                        val width = ChartView.width(text)
                        put(text, from(x, width), false, color)
                        x += width
                    }
                    y += LINE
                }
                p.total?.let { put(it, from(0f, ChartView.width(it, SIZE, true)), true, main); y += LINE }
            }
            canvas.restore()
        }

        private companion object {
            const val SIZE = 12f
            const val LINE = 18f

            /** From a line's top: Roboto's 1900 up and 500 down of 2048, in the middle of the line, as a page sets text and a chart doesn't. */
            const val BASELINE = (LINE - SIZE * 2400f / 2048f) / 2 + SIZE * 1900f / 2048f

            const val PAD = 10f
            const val DOT = 10f
            const val DOT_GAP = 4f
            const val LEAST_AREA = 40f
            const val ROUNDING = 0.01f
        }
    }
}
