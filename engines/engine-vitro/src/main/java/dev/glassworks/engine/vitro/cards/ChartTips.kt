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
        val ltr: Boolean = false, private val liveDot: (() -> Int)? = null,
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
    private val chartLoc = IntArray(2)
    private var lastPx = Int.MIN_VALUE
    private var lastPy = Int.MIN_VALUE
    private var lastWide = 0
    private var lastHigh = 0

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
        lastPx = Int.MIN_VALUE
        lastPy = Int.MIN_VALUE
        lastWide = 0
        lastHigh = 0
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
        val root = chart.rootView
        val dp = ctx.dp
        val mostCss = root.width / dp - 2 * MARGIN
        val tallestCss = root.height / dp - 2 * MARGIN
        val existing = open?.let { (it.contentView as? ViewGroup)?.getChildAt(0) as? Shadowed }
        val reused = existing?.takeIf { it.box.sameStyle(ctx) }
        reused?.box?.bind(ctx, tip, mostCss, tallestCss)
        val box = reused?.box ?: Box(ctx, tip, mostCss, tallestCss)
        val at = chartLoc.also { chart.getLocationInWindow(it) }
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
        val shadowed = reused ?: Shadowed(box, room, dp)
        fun over(window: PopupWindow) {
            // It goes with the chart it's on now: the entry for the one it was on is gone since [keep].
            if (!same) OpenWindows.add(OpenWindows.Window(ctx.context, chart, showing = { shown === window && owner === chart }, close = window::dismiss))
            owner = chart
            showing = tip
            lastPx = px
            lastPy = py
            lastWide = wide
            lastHigh = high
            placed = shadowed to Rect(px, py, px + wide, py + high)
            chart.over = over
            if (!same) chart.addOnAttachStateChangeListener(gone)
        }
        if (open != null) {
            if (reused == null) {
                (open.contentView as ViewGroup).let {
                    it.removeAllViews()
                    it.addView(shadowed)
                }
            }
            if (wide != lastWide || high != lastHigh) {
                open.update(px, py, wide, high)
            } else if (px != lastPx || py != lastPy) {
                open.update(px, py, -1, -1)
            }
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

    private fun sameTip(a: ChartTip?, b: ChartTip): Boolean {
        if (a === b) return true
        if (a == null || a.parts.size != b.parts.size) return false
        for (i in a.parts.indices) {
            val pa = a.parts[i]
            val pb = b.parts[i]
            if (pa.title != pb.title || pa.under != pb.under || pa.total != pb.total || pa.rows.size != pb.rows.size) return false
            for (j in pa.rows.indices) {
                val ra = pa.rows[j]
                val rb = pb.rows[j]
                if (ra.color != rb.color || ra.name != rb.name || ra.value != rb.value || ra.area != rb.area || ra.tight != rb.tight || ra.ltr != rb.ltr) {
                    return false
                }
            }
        }
        return true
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
    internal class Box(initialCtx: VitroCardContext, whole: ChartTip, mostCss: Float, tallestCss: Float = Float.MAX_VALUE) : View(initialCtx.context) {
        private var ctx = initialCtx
        private val line = CardSurface.borderPx(1f, initialCtx.dp) / initialCtx.dp
        private var primaryInk = 0
        private var secondaryInk = 0
        private var fillColor = 0
        private var dividerColor = 0
        private var colorsInitialized = false
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = SIZE
            textAlign = Paint.Align.LEFT
        }
        private val widthCache = HashMap<String, Float>(32)
        private lateinit var tip: ChartTip
        private var lastWhole: ChartTip? = null
        private var lastMostCss = Float.NaN
        private var lastTallestCss = Float.NaN
        private var lastRtl: Boolean? = null
        private var inner = 0f
        private var rows: List<List<Words>> = emptyList()
        var widthCss = 0f
            private set

        /** One empty line between the two periods. */
        var heightCss = 0f
            private set

        fun sameStyle(other: VitroCardContext): Boolean =
            other.context === ctx.context && other.dp == ctx.dp && other.theme === ctx.theme

        private fun cachedWidth(text: String): Float {
            if (text.isEmpty()) return 0f
            widthCache[text]?.let { return it }
            val w = ChartView.width(text)
            if (widthCache.size >= 64) widthCache.clear()
            widthCache[text] = w
            return w
        }

        private fun start(r: ChartTip.Row) = if (r.color == null) 0f else DOT + DOT_GAP
        private fun lead(r: ChartTip.Row) = if (r.color == null || r.tight) "" else " "
        private fun name(r: ChartTip.Row) = lead(r) + r.name + (if (r.area == null) "" else " · ")

        /** A row's words as they're drawn: its name, its area and its value, with pre-measured single-span width. */
        private class Words(val name: String, val area: String?, val value: String, val combined: String, val combinedWidth: Float)

        /** The same words, with a name (and the area after it) cut where its value would be past the box. */
        private fun words(r: ChartTip.Row, fullName: String, fullText: String, fullTextWidth: Float): Words {
            val value = r.end
            val area = r.area
            if (start(r) + fullTextWidth <= inner + ROUNDING) {
                return Words(fullName, area, value, fullText, fullTextWidth)
            }
            val room = inner - start(r) - ChartView.width(value)
            if (area == null) {
                val c = cut(fullName, room)
                val comb = c + value
                return Words(c, null, value, comb, ChartView.width(comb))
            }
            if (ChartView.width(fullName + area) <= room) return Words(fullName, area, value, fullText, fullTextWidth)
            val left = room - ChartView.width(fullName)
            // An area that would be cut to a letter or two is left out, with the dot before it.
            return if (left >= LEAST_AREA) {
                val ca = cut(area, left)
                Words(fullName, ca, value, fullName + ca + value, -1f)
            } else {
                val cn = cut(lead(r) + r.name, room)
                val comb = cn + value
                Words(cn, null, value, comb, ChartView.width(comb))
            }
        }

        /** [text] in [room], with "…" for what doesn't fit. */
        private fun cut(text: String, room: Float): String {
            if (ChartView.width(text) <= room + ROUNDING) return text
            var end = text.length
            while (end > 1 && ChartView.width(text.take(end).trimEnd() + "\u2026") > room) end -= if (Character.isLowSurrogate(text[end - 1])) 2 else 1
            return text.take(end).trimEnd() + "\u2026"
        }

        /** Each row as it's drawn (tests). */
        val drawnRows: List<String> get() = rows.flatten().map { (it.name + it.area.orEmpty() + it.value).trim() }
        private fun lines(p: ChartTip.Part) = p.rows.size + listOfNotNull(p.title, p.under, p.total).size

        /** Rebinds the box in place for [whole] and [nextCtx], repainting whenever card colors or content change. */
        fun bind(nextCtx: VitroCardContext, whole: ChartTip, mostCss: Float, tallestCss: Float = Float.MAX_VALUE) {
            ctx = nextCtx
            syncColors()
            val rtl = pageRtl(this)
            if (sameTip(lastWhole, whole) && mostCss == lastMostCss && tallestCss == lastTallestCss && rtl == lastRtl) {
                return
            }
            lastWhole = whole
            lastMostCss = mostCss
            lastTallestCss = tallestCss
            lastRtl = rtl
            tip = whole.within(((tallestCss - 2 * (PAD + line)) / LINE).toInt())
            var maxW = 0f
            val built = tip.parts.map { p ->
                maxW = max(maxW, ChartView.width(p.title.orEmpty(), SIZE, true))
                maxW = max(maxW, cachedWidth(p.under.orEmpty()))
                maxW = max(maxW, ChartView.width(p.total.orEmpty(), SIZE, true))
                p.rows.map { r ->
                    val nm = name(r)
                    val full = nm + r.area.orEmpty() + r.end
                    val tw = cachedWidth(full)
                    maxW = max(maxW, start(r) + tw)
                    Words(nm, r.area, r.end, if (r.area == null) full else "", tw)
                }
            }
            inner = min(mostCss - 2 * (PAD + line), maxW)
            rows = if (maxW <= inner + ROUNDING) built else tip.parts.mapIndexed { pi, p ->
                val pb = built[pi]
                p.rows.mapIndexed { ri, r ->
                    val w = pb[ri]
                    words(r, w.name, w.combined.ifEmpty { w.name + w.area.orEmpty() + w.value }, w.combinedWidth)
                }
            }
            widthCss = inner + 2 * (PAD + line)
            heightCss = (tip.parts.sumOf { lines(it) } + tip.parts.size - 1) * LINE + 2 * (PAD + line)
            contentDescription = whole.words
            invalidate()
        }

        init {
            bind(initialCtx, whole, mostCss, tallestCss)
        }

        private fun syncColors() {
            val fill = ctx.localFill("card-background-color", ctx.theme.plainCardColor)
            val divider = ctx.livePaint("divider-color")
            val primary = ctx.primaryInk
            val secondary = ctx.secondaryInk
            if (!colorsInitialized || fill != fillColor || divider != dividerColor) {
                applyBackground(fill, divider)
                primaryInk = primary
                secondaryInk = secondary
                colorsInitialized = true
                invalidate()
            } else if (primary != primaryInk || secondary != secondaryInk) {
                primaryInk = primary
                secondaryInk = secondary
                invalidate()
            }
        }

        private fun applyBackground(fill: Int, divider: Int) {
            fillColor = fill
            dividerColor = divider
            background = GradientDrawable().apply {
                setColor(fill)
                cornerRadius = RADIUS * ctx.dp
                // Over the box, as a page draws a border: half of a stroke's own is over what's behind the box.
                setStroke(CardSurface.borderPx(1f, ctx.dp), if (Color.alpha(fill) == 255) WebIslandPage.over(divider, fill) else divider)
            }
        }

        fun repaint() {
            primaryInk = ctx.primaryInk
            secondaryInk = ctx.secondaryInk
            applyBackground(ctx.localFill("card-background-color", ctx.theme.plainCardColor), ctx.livePaint("divider-color"))
            colorsInitialized = true
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            canvas.save()
            canvas.scale(ctx.dp, ctx.dp)
            canvas.translate(PAD + line, PAD + line)
            val rtl = lastRtl ?: pageRtl(this)
            val main = primaryInk
            var y = 0f
            fun put(text: String, x: Float, bold: Boolean, color: Int) {
                paint.chartFont(text, bold)
                paint.color = color
                canvas.drawText(if (rtl) "\u200F$text" else text, x, floor((y + BASELINE) * ctx.dp + 0.5f) / ctx.dp, paint)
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
                p.under?.let { middle(it, false, secondaryInk) }
                for ((n, r) in p.rows.withIndex()) {
                    val words = rows[i][n]
                    r.color?.let {
                        paint.color = it
                        canvas.drawCircle(from(0f, DOT) + DOT / 2, y + LINE / 2 + 0.33f, DOT / 2, paint)
                    }
                    var x = start(r)
                    val area = words.area
                    if (area == null) {
                        val width = if (rtl) words.combinedWidth else 0f
                        put(words.combined, from(x, width), false, main)
                    } else {
                        val w1 = cachedWidth(words.name)
                        put(words.name, from(x, w1), false, main)
                        x += w1
                        val w2 = cachedWidth(area)
                        put(area, from(x, w2), false, secondaryInk)
                        x += w2
                        val w3 = if (rtl) cachedWidth(words.value) else 0f
                        put(words.value, from(x, w3), false, main)
                    }
                    y += LINE
                }
                p.total?.let {
                    put(it, from(0f, ChartView.width(it, SIZE, true)), true, main)
                    y += LINE
                }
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
