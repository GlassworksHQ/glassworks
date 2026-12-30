/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoWrapText
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.CssWrapText
import dev.glassworks.engine.vitro.ui.cssNoOptionalLigatures
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** An event on one day of the list: its hours that day (or "All-day"), its title and its calendar's color. */
internal class CalendarListRow(val time: String, val title: String, val color: Int, val tentative: Boolean, val open: () -> Unit)

/** A day of the list with its events. */
internal class CalendarListDay(val weekday: String, val date: String, val rows: List<CalendarListRow>)

/**
 * FullCalendar 7.1.5's list (`listWeek`, 7 days) in HA's styles (ha-full-calendar.ts, `.ha-fc-list-*`; the classic
 * theme's list classes, themes/classic/index.js:252-262). Each day with events:
 *
 * - its header, a 1 px line over the weekday and the date (16 px on 22.86, 8 px over and under, 12 px beside), one at
 *   each end, shrinking and wrapping between words where they don't fit. It sticks to the top while its day scrolls;
 * - a row per event, 12 px of padding all around: the time, then the calendar's dot between 12 px margins, then the
 *   title, 14 px on 20, each centered in the row's height. A [narrow] card (under 870 px) gives the time a quarter of
 *   the row, where it wraps between words and a word too wide is cut ("10…"), and wraps the title anywhere. A wide one
 *   gives it half, 200 px at most, and keeps both on one line.
 *
 * [shift] is where the list's exact top sits from this view's, device px, for a width in CSS px: everything is placed
 * from there, unrounded, and each edge and baseline snapped where GeckoView snaps it (measured in Firefox at 1.5 on
 * `calendar-list-events`).
 */
internal class CalendarListView(
    private val ctx: VitroCardContext,
    days: List<CalendarListDay>,
    private val narrow: Boolean,
    private val shift: (Float) -> Float,
) : ScrollView(ctx.context) {
    /** `--ha-font-size-l`, the days' headers'. Before [content], which builds them. */
    private val headerCss = ctx.pageSize(PageSize.L)

    private val content = Content(days)

    /** Where to scroll once laid out: the same days drawn again stay where they were. */
    var keepScroll = 0

    /** Where it's scrolled, or will be once laid out. */
    val scrolledTo: Int get() = if (keepScroll > 0) keepScroll else scrollY

    init {
        isVerticalScrollBarEnabled = false
        // A solid card needs no more of its own color here.
        val fill = CalendarSurface.days(ctx.theme)
        if (Color.alpha(fill) in 1..254) background = GradientDrawable().apply { setColor(fill); cornerRadius = 4f * ctx.dp }
        // The dashboard scrolls too: a drag here is the list's until the list ends.
        isNestedScrollingEnabled = true
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (keepScroll > 0) scrollTo(0, keepScroll)
        keepScroll = 0
        content.stick(scrollY)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        content.stick(t)
    }

    private inner class Day(day: CalendarListDay) {
        val header = Header(day)
        val rows = day.rows.map { Row(it) }
        /** The day's end in the content, device px: its header doesn't stick past it. */
        var bottom = 0
    }

    private inner class Row(row: CalendarListRow) {
        val time = if (narrow) wrapText(row.time, anywhere = false) else lineText(row.time, clip = false)
        val title = if (narrow) wrapText(row.title, anywhere = true) else lineText(row.title, clip = true)
        val dot = View(ctx.context).apply { background = if (row.tentative) TentativeEvent.dot(ctx, row.color) else TentativeEvent.disc(row.color) }

        /** The whole row: a tap opens the event, and TalkBack reads its time and title as one. */
        val button = View(ctx.context).apply {
            contentDescription = "${row.time}, ${row.title}"
            VitroAccess.role(this, A11yRole.BUTTON)
            setGuardedClickListener { row.open() }
        }

        init {
            for (v in listOf(time, title, dot)) v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        /** A 10 px disc: two 5 px borders, each a whole number of device px, but a tentative one's a 10 px box. */
        val dotPx = if (row.tentative) 10f * ctx.dp else 2f * CardSurface.borderPx(5f, ctx.dp)
        var top = 0f
        var height = 0f
    }

    /** The rows and headers of every day, placed by [onMeasure] in device px, unrounded. */
    private inner class Content(days: List<CalendarListDay>) : ViewGroup(ctx.context) {
        private val shown = days.map { Day(it) }
        private val order = ArrayList<Int>()

        init {
            // In reading order for TalkBack, but the headers drawn last, over the rows that scroll under them.
            isChildrenDrawingOrderEnabled = true
            val headers = ArrayList<Int>()
            for (d in shown) {
                headers += childCount
                addView(d.header)
                for (r in d.rows) for (v in listOf(r.button, r.time, r.dot, r.title)) {
                    order += childCount
                    addView(v)
                }
            }
            order += headers
        }

        override fun getChildDrawingOrder(childCount: Int, drawingPosition: Int): Int = order.getOrElse(drawingPosition) { drawingPosition }

        private fun timeWidth(row: Float) = if (narrow) row / 4f else min(row / 2f, 200f * ctx.dp)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val dp = ctx.dp
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            fun exact(px: Float) = MeasureSpec.makeMeasureSpec(px.roundToInt().coerceAtLeast(0), MeasureSpec.EXACTLY)
            val inner = max(0f, w - 24f * dp)
            var y = shift(w / dp)
            for (d in shown) {
                d.header.top = y
                d.header.measure(exact(w.toFloat()), any)
                y += d.header.exactHeight
                for (r in d.rows) {
                    val time = timeWidth(inner)
                    r.time.measure(exact(time), any)
                    r.title.measure(exact(inner - time - 24f * dp - r.dotPx), any)
                    r.dot.measure(exact(r.dotPx), exact(r.dotPx))
                    r.top = y
                    r.height = 24f * dp + max(r.time.lineCount, r.title.lineCount) * ctx.fixedTextSize(ROW_LINE) * ctx.theme.fontScale * dp
                    r.button.measure(exact(w.toFloat()), exact(r.height))
                    y += r.height
                }
                d.bottom = y.roundToInt()
            }
            setMeasuredDimension(w, y.roundToInt().coerceAtLeast(0))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val dp = ctx.dp
            val inner = max(0f, width - 24f * dp)
            val line = ctx.fixedTextSize(ROW_LINE) * ctx.theme.fontScale * dp
            for (d in shown) {
                val top = d.header.top.roundToInt()
                d.header.layout(0, top, width, (d.header.top + d.header.exactHeight).roundToInt())
                for (row in d.rows) {
                    fun put(v: TextView, start: Float) {
                        val lineTop = row.top + (row.height - v.lineCount * line) / 2f
                        placeText(v, start, width, CalendarCardView.moreLinkTop(v, lineTop, line))
                    }
                    row.button.layout(0, row.top.roundToInt(), width, row.top.roundToInt() + row.button.measuredHeight)
                    val dot = 12f * dp + timeWidth(inner) + 12f * dp
                    put(row.time, 12f * dp)
                    put(row.title, dot + row.dotPx + 12f * dp)
                    val left = if (pageRtl(this)) width - dot - row.dotPx else dot
                    val dotTop = row.top + (row.height - row.dotPx) / 2f
                    row.dot.layout(left.roundToInt(), dotTop.roundToInt(), left.roundToInt() + row.dot.measuredWidth, dotTop.roundToInt() + row.dot.measuredHeight)
                }
            }
        }

        /** `position: sticky; top: 0`: each day's header stays at the top of what shows until its day ends. */
        fun stick(scroll: Int) {
            for (d in shown) {
                val at = d.header.top.roundToInt()
                d.header.translationY = (scroll - at).coerceIn(0, max(0, d.bottom - at - d.header.height)).toFloat()
            }
        }
    }

    /** A day's header: the weekday and the date at each end, under a 1 px line, on the card's own color. */
    private inner class Header(day: CalendarListDay) : ViewGroup(ctx.context) {
        private val names = listOf(day.weekday, day.date).map { name ->
            CssWrapText(ctx.context).apply {
                style(this, headerCss)
                cssWrap()
                transformationMethod = PageParagraph
                gravity = Gravity.TOP or if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
                text = name
                lineBox(ctx, this, headerCss, HEADER_LINE, gecko = true)
            }.also { addView(it) }
        }
        private val line = CardSurface.borderPx(1f, ctx.dp)
        private val rule = Paint().apply { color = ctx.theme.dividerColor }
        private val lineHeight = headerCss * HEADER_LINE * ctx.theme.fontScale * ctx.dp

        /** Where it starts in the content and how tall it is, device px, unrounded. */
        var top = 0f
        var exactHeight = 0f

        /** Each name's box: its text and 12 px beside it, device px. */
        private val boxes = FloatArray(2)

        init {
            setWillNotDraw(false)
            // `--fc-classic-background`: `--ha-card-background`, else `--card-background-color` (fullcalendar-theme.ts).
            setBackgroundColor(ctx.theme.cardBackgroundColor)
            // Stuck over a row, it takes the tap that would open the event under it.
            isClickable = true
            VitroAccess.notAControl(this)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val pad = 24f * ctx.dp
            val whole = FloatArray(2) { CssFlex.width(names[it]) }
            val least = FloatArray(2) { i -> names[i].text.split(' ').maxOf { CssFlex.width(names[i], it) } }
            val fit = CssFlex.shrink(whole, floatArrayOf(1f, 1f), least, w - 2f * pad)
            for (i in 0..1) {
                boxes[i] = fit[i] + pad
                // A px over its words' width, so Android breaks no line that fits.
                names[i].measure(MeasureSpec.makeMeasureSpec(ceil(fit[i]).toInt() + 1, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            }
            exactHeight = line + 16f * ctx.dp + names.maxOf { it.lineCount } * lineHeight
            setMeasuredDimension(w, exactHeight.roundToInt())
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val lineTop = top - top.roundToInt() + line + 8f * ctx.dp
            val lines = names.maxOf { it.lineCount }
            names.forEachIndexed { i, v ->
                // `justify-content: space-between`: the date at the far end, or right after a weekday that leaves no room.
                val start = 12f * ctx.dp + if (i == 0) 0f else max(boxes[0], width - boxes[1])
                placeText(v, start, width, CalendarCardView.moreLinkTop(v, lineTop + (lines - v.lineCount) * lineHeight / 2f, lineHeight))
            }
        }

        override fun onDraw(canvas: Canvas) = canvas.drawRect(0f, 0f, width.toFloat(), line.toFloat(), rule)
    }

    /** Lays [v] out [start] device px from the inline start of a box [width] wide, its text at that exact px. */
    private fun placeText(v: TextView, start: Float, width: Int, top: Int) {
        val x = if (pageRtl(v)) width - start - v.measuredWidth else start
        val left = x.roundToInt()
        v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
        v.translationX = x - left
    }

    /** A narrow row's text: wrapped as GeckoView wraps it, a word too wide broken ([anywhere]) or cut on its line. */
    private fun wrapText(s: String, anywhere: Boolean): TextView = GeckoWrapText(ctx.context).apply {
        style(this, ctx.fixedTextSize(14f))
        breakWord = anywhere
        breakHyphens = true
        pageParagraph = true
        rowText(this, s)
    }

    /** A wide row's one line, cut at its box: with a "…" (the time) or without (the title, [clip]). */
    private fun lineText(s: String, clip: Boolean): TextView = GeckoCutText(ctx.context).apply {
        style(this, ctx.fixedTextSize(14f))
        maxLines = 1
        pageParagraph = true
        if (clip) this.clip = true else ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.TOP or if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
        rowText(this, s)
    }

    private fun rowText(v: TextView, s: String) {
        // GeckoView sets it with the letters of "fl" and "fi" apart (#2809), which can take a title to one more line.
        v.cssNoOptionalLigatures()
        v.text = s
        lineBox(ctx, v, ctx.fixedTextSize(14f), ROW_LINE / 14f, gecko = true)
    }

    private fun style(v: TextView, sizeCss: Float) {
        v.setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.scaledSp(sizeCss))
        v.setTextColor(ctx.primaryInk)
        ctx.onColors(v) { v.setTextColor(ctx.primaryInk) }
        v.cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, ctx.scaledSp(sizeCss))
        v.includeFontPadding = false
    }

    private companion object {
        /** The theme's `line-height: calc(1.25 / .875)`: 20 px for a row's 14 px text, and as a factor for the header's. */
        const val ROW_LINE = 20f
        const val HEADER_LINE = 1.25f / 0.875f
    }
}

/**
 * The list with nothing in it: FullCalendar's words (14 px on HA's 1.6 line) in the middle of a muted box (8% of the text
 * color, 4 px corners: `noEventsClass`, `--fc-classic-muted`). [shift] is [CalendarListView]'s.
 */
internal class CalendarEmptyList(private val ctx: VitroCardContext, words: String, private val shift: (Float) -> Float) : ViewGroup(ctx.context), CalendarDaysWait {
    override val words: List<View> get() = listOf(text)
    private val text = TextView(ctx.context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.scaledSp(ctx.pageSize(PageSize.M)))
        setTextColor(ctx.primaryInk)
        cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, ctx.scaledSp(ctx.pageSize(PageSize.M)))
        includeFontPadding = false
        cssWrap()
        gravity = Gravity.LEFT
        transformationMethod = PageParagraph
        this.text = words
        lineBox(ctx, this, ctx.pageSize(PageSize.M), 1.6f, gecko = true)
    }.also { addView(it) }

    init {
        val fill = GradientDrawable().apply { cornerRadius = 4f * ctx.dp }
        background = fill
        fun update() {
            val c = ctx.primaryInk
            text.setTextColor(c)
            fill.setColor(Color.argb((Color.alpha(c) * 0.08f).roundToInt(), Color.red(c), Color.green(c), Color.blue(c)))
        }
        update()
        ctx.onColors(this) { update() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        text.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        // As tall as it's given, or its words' line and 60 px over and under it.
        setMeasuredDimension(w, if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) ownPx().roundToInt() else MeasureSpec.getSize(heightMeasureSpec))
    }

    private fun ownPx(): Float = (text.lineCount * ctx.pageSize(PageSize.M) * 1.6f * ctx.theme.fontScale + 120f) * ctx.dp

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val line = ctx.pageSize(PageSize.M) * 1.6f * ctx.theme.fontScale * ctx.dp
        val from = shift(width / ctx.dp)
        // In less room than that it keeps its 60 px over the words, and its end is cut off.
        val lineTop = from + (maxOf(height - from, ownPx()) - text.lineCount * line) / 2f
        val textWidth = (0 until text.lineCount).maxOf { text.layout.getLineWidth(it) }
        val x = (width - textWidth) / 2f
        val left = x.roundToInt()
        val top = CalendarCardView.moreLinkTop(text, lineTop, line)
        text.layout(left, top, left + text.measuredWidth, top + text.measuredHeight)
        text.translationX = x - left
    }
}
