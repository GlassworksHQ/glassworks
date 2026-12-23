/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.PopupWindow
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** What the box over a tapped chart says: a part for the period, and one for the period it's compared with. */
internal class ChartTip(val parts: List<Part>) {
    /** [title], if any, in the middle over [under] and the [rows], with the [total] at the end. */
    class Part(val title: String?, val rows: List<Row>, val total: String? = null, val under: String? = null)

    /** A dot in [color] and "name: value", with the name's [area] in the secondary color; without a color or a value, without them. */
    class Row(val color: Int?, val name: String, val value: String?, val area: String? = null) {
        val end: String get() = if (value == null) "" else ": $value"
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
    private var shown: PopupWindow? = null

    /** The chart the box on screen is over. */
    private var owner: ChartView? = null

    /** What the box on screen says. */
    var showing: ChartTip? = null
        private set

    fun close() {
        shown?.let { runCatching { it.dismiss() } }
        shown = null
        owner = null
        showing = null
    }

    /** Puts [chart]'s own box away, and leaves another chart's. */
    fun close(chart: ChartView) {
        if (owner === chart) close()
    }

    fun show(ctx: VitroCardContext, chart: ChartView, tip: ChartTip, x: Float, y: Float, over: ChartScene? = null) {
        close()
        if (!OpenWindows.canOpen(ctx.context, chart)) return
        val box = Box(ctx, tip, chart.rootView.width / ctx.dp - 2 * MARGIN, chart.rootView.height / ctx.dp - 2 * MARGIN)
        val root = chart.rootView
        val at = IntArray(2).also { chart.getLocationInWindow(it) }
        val dp = ctx.dp
        val mobile = root.width / dp <= 450f || root.height / dp <= 500f
        val left = place(x, box.widthCss, chart.width / dp, at[0] / dp, root.width / dp, mobile, 2f) + if (pageRtl(chart)) 8f else 3f
        val top = place(y, box.heightCss, chart.heightCss, at[1] / dp, root.height / dp, mobile, 0f)
        val window = PopupWindow(box, ceil(box.widthCss * dp).toInt(), ceil(box.heightCss * dp).toInt(), false).apply {
            isTouchable = false
            isOutsideTouchable = true
            isClippingEnabled = false
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = 6f * dp
        }
        window.setOnDismissListener {
            if (shown === window) { shown = null; owner = null; showing = null }
            chart.over = null
        }
        runCatching {
            window.showAtLocation(chart, Gravity.TOP or Gravity.LEFT, Math.round(at[0] + left * dp), Math.round(at[1] + top * dp))
            shown = window
            owner = chart
            OpenWindows.add(OpenWindows.Window(ctx.context, chart, showing = window::isShowing, close = window::dismiss))
            showing = tip
            chart.over = over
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

    private const val GAP = 20f
    private const val MARGIN = 8f

    /** The box itself, CSS px. */
    @SuppressLint("ViewConstructor")
    internal class Box(private val ctx: VitroCardContext, whole: ChartTip, mostCss: Float, tallestCss: Float = Float.MAX_VALUE) : View(ctx.context) {
        private val line = CardSurface.borderPx(1f, ctx.dp) / ctx.dp
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private fun Paint.words(bold: Boolean, color: Int) = apply { textSize = SIZE; cssTypeface = VitroFonts.system(if (bold) 700 else 400); this.color = color; textAlign = Paint.Align.LEFT }
        private val tip = whole.within(((tallestCss - 2 * (PAD + line)) / LINE).toInt())
        private fun start(r: ChartTip.Row) = if (r.color == null) 0f else DOT + DOT_GAP
        private fun name(r: ChartTip.Row) = (if (r.color == null) "" else " ") + r.name + (if (r.area == null) "" else " · ")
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
            return if (left >= LEAST_AREA) Words(name, cut(area, left), value) else Words(cut((if (r.color == null) "" else " ") + r.name, room), null, value)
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
            background = GradientDrawable().apply {
                setColor(ctx.theme.cardBackgroundColor)
                cornerRadius = 4f * ctx.dp
                setStroke(CardSurface.borderPx(1f, ctx.dp), ctx.theme.dividerColor)
            }
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            contentDescription = whole.words
        }

        override fun onDraw(canvas: Canvas) {
            canvas.save()
            canvas.scale(ctx.dp, ctx.dp)
            canvas.translate(PAD + line, PAD + line)
            val rtl = pageRtl(this)
            val main = ctx.theme.primaryTextColor
            var y = 0f
            fun put(text: String, x: Float, bold: Boolean, color: Int) {
                canvas.drawText(if (rtl) "\u200F$text" else text, x, ChartView.baselineY(y + LINE / 2, SIZE, ctx.dp), paint.words(bold, color))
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
                p.under?.let { middle(it, false, ctx.theme.secondaryTextColor) }
                for ((n, r) in p.rows.withIndex()) {
                    val words = rows[i][n]
                    r.color?.let {
                        paint.color = it
                        canvas.drawCircle(from(0f, DOT) + DOT / 2, y + LINE / 2 + 0.33f, DOT / 2, paint)
                    }
                    var x = start(r)
                    val area = words.area
                    for ((text, color) in listOf(words.name + (if (area == null) words.value else "") to main) + if (area == null) emptyList() else listOf(area to ctx.theme.secondaryTextColor, words.value to main)) {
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
            const val PAD = 10f
            const val DOT = 10f
            const val DOT_GAP = 4f
            const val LEAST_AREA = 40f
            const val ROUNDING = 0.01f
        }
    }
}
