/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.ui.Inter
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A timed event within one day as HA's desktop month draws it (a card 870 px or wider, `narrow` false): FullCalendar
 * 7.1.5's day-grid list-item event, a dot then the start time and the title on one line. HA's narrow month hides the
 * text and centers the dot (`:host([narrow]) .ha-fc-dayGridMonth .ha-fc-dot-event-text { display: none }`,
 * ha-full-calendar.ts:972-978), so this is only the wide one. The classic theme's wide classes (fullcalendar 7.1.5
 * themes/classic/index.js:30-38, `dayRowCommonClasses`, and theme.css):
 *
 * - the event (`fc-classic-Ika 7A6 Fvv cKZ`): 1 px of padding, 2 px of margin each side, 1 px under it;
 * - the dot (`ha-fc-dot`, `fc-classic-Mjo rVY lNM AAA`): an 8 px disc (a 4 px border, `--fc-classic-small-dot-width`)
 *   in the calendar's color, 4 px of margin each side;
 * - the text (`fc-classic-dl1 1sP XpK z5u aTF a3B`, `ha-fc-dot-event-text`): a flex row with 1 px of padding over and
 *   under and a 2 px gap, 12 px on HA's 1.6 line (`--ha-line-height-normal`, ha-full-calendar.ts:839-842);
 * - the time (`F1o TZ4 pKG 1Zl`) and the title (`F1o DIS TZ4 pKG OLq`, bold): 1 px of padding each side, one line
 *   clipped at its box (`white-space: nowrap; overflow: hidden`, no ellipsis), shrinking 1 : 100 when the day is too
 *   narrow for both, so the title gives way first.
 *
 * Its height is a bar's (1 + 1 + 19.2 + 1 + 1 px): it takes a level in its day as a bar does. Measured against HA's
 * page in `calendar-month-bars` on the S1 and the tablet: "11:00 AM" starts 20 px into its day, the title 4 px after
 * the time, both 4.6 px under the event's top.
 */
internal class CalendarTimedEvent(
    private val ctx: VitroCardContext,
    mark: Drawable,
    private val time: TextView,
    private val title: TextView,
) : ViewGroup(ctx.context) {
    private val dot = View(ctx.context).apply { background = mark }

    /** How far under this view's whole-px top the event's own is, device px: the day view places it to a fraction. */
    var exactTop = 0f
    private var timeBox = 0f
    private var titleBox = 0f
    private var dotMargin = 4f
    private val textStart get() = 1f + 8f + 2f * dotMargin

    /** FullCalendar 7's DayGridRow forces empty time text on a micro day. A narrow day uses the classic theme's xxs row. */
    fun fitPanelDay(narrow: Boolean, micro: Boolean) {
        time.visibility = if (micro) GONE else VISIBLE
        val margin = if (narrow) 1f else 4f
        if (margin == dotMargin) return
        dotMargin = margin
        val size = ctx.scaledSp(ctx.fixedTextSize(if (narrow) 11f else 12f))
        time.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size)
        time.cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, size)
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size)
        title.cssTypeface = VitroFonts.typeface(ctx.context, Inter.BOLD, size)
    }

    init {
        addView(dot)
        // Each text one line that never wraps (`white-space: nowrap`): a title or a time wider than its box runs on
        // past it and is clipped there, so "PM" never drops to a second line and out of the event's box.
        for (v in listOf(time, title)) {
            // In the page's direction: a day view's "09:30 - 10:15" reads from the right in Hebrew.
            (v as? GeckoCutText)?.pageParagraph = true
            v.maxLines = 1
            v.setHorizontallyScrolling(true)
            addView(v)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val dp = ctx.dp
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val tw = CssFlex.width(time)
        val ttw = CssFlex.width(title)
        // What the two texts have: the box less the event's padding, the dot and its margins, the gap and each text's
        // padding (1 + 4 + 8 + 4 before, 2 + 1 + 1 + 1 + 1 + 1 after).
        val avail = w - (textStart + 2f + 4f + 1f) * dp
        val (t, tt) = CssFlex.shrink(floatArrayOf(tw, ttw), CalendarBar.SHRINK, FloatArray(2), avail)
        timeBox = t + 2f * dp
        titleBox = if (time.visibility == GONE) w - (textStart + 1f) * dp else tt + 2f * dp
        val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        fun exact(px: Float) = MeasureSpec.makeMeasureSpec(px.roundToInt().coerceAtLeast(0), MeasureSpec.EXACTLY)
        dot.measure(exact(8f * dp), exact(8f * dp))
        // Each text's view is its box less its 1 px of start padding: GeckoCutText clips at its content box, and the
        // overflow element's padding box is where Gecko clips.
        time.measure(exact(timeBox - dp), any)
        title.measure(exact(titleBox - dp), any)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val dp = ctx.dp
        val w = r - l
        val h = b - t
        val rtl = pageRtl(this)
        fun place(v: View, x: Float, y: Int) {
            val exact = if (rtl) w - x - v.measuredWidth else x
            val left = exact.roundToInt()
            v.layout(left, y, left + v.measuredWidth, y + v.measuredHeight)
            // GeckoView draws text at a fraction of a px, and snaps the dot's box.
            if (v is TextView) v.translationX = exact - left
        }
        place(dot, (1f + dotMargin) * dp, (exactTop + (h - 8f * dp) / 2f).roundToInt())
        // The line box under the event's and the text row's 1 px of padding, each baseline where GeckoView snaps it.
        val lineTop = exactTop + 2f * dp
        val x = textStart * dp + dp
        place(time, x, CalendarCardView.moreLinkTop(time, lineTop, time.textSize * 1.6f))
        val titleX = if (time.visibility == GONE) x else x + timeBox + 2f * dp
        place(title, titleX, CalendarCardView.moreLinkTop(title, lineTop, title.textSize * 1.6f))
    }
}

/**
 * A day-grid bar (`ha-fc-row-event`) that says when its event is, or sits in the day view: the time ([time], bold; null
 * without one) and the title on one 1.6 line, 1 px of padding beside each and 2 px between them, shrinking 1 : 100 as
 * [CalendarTimedEvent]'s do (fullcalendar 7.1.5, `blockEventTimeClass`, `blockEventTitleClass`, `rowEventInnerClass`).
 * Its padding is where the first text starts and where the last one is cut.
 */
internal class CalendarBar(private val ctx: VitroCardContext, val time: TextView?, val title: TextView) : ViewGroup(ctx.context) {
    /** The line box's top from this view's whole-px top, device px, unrounded. */
    var lineTop = 0f

    /** Whether the time shows: not on a micro day, nor where the bar goes on from an earlier week. */
    var timeShown = time != null
        set(v) {
            field = v && time != null
            time?.visibility = if (field) VISIBLE else GONE
        }
    private var timeBox = 0f

    init {
        for (v in listOfNotNull(time, title)) {
            v.maxLines = 1
            v.setHorizontallyScrolling(true)
            addView(v)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val dp = ctx.dp
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, MeasureSpec.getSize(heightMeasureSpec))
        val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        // Each text's view is its box less its start padding: Gecko clips it at the end one's outer edge.
        fun exact(px: Float) = MeasureSpec.makeMeasureSpec(px.roundToInt().coerceAtLeast(0), MeasureSpec.EXACTLY)
        val room = w - paddingLeft - paddingRight - dp
        val t = time.takeIf { timeShown }
        timeBox = 0f
        var titleWidth = room
        if (t != null) {
            val (a, b) = CssFlex.shrink(floatArrayOf(CssFlex.width(t), CssFlex.width(title)), SHRINK, FloatArray(2), room - 4f * dp)
            timeBox = a + dp
            titleWidth = b
            t.measure(exact(timeBox), any)
        }
        title.measure(exact(max(0f, titleWidth) + dp), any)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = pageRtl(this)
        fun place(v: TextView, start: Float) {
            val x = if (rtl) r - l - paddingRight - start - v.measuredWidth else paddingLeft + start
            val left = x.roundToInt()
            val top = CalendarCardView.moreLinkTop(v, lineTop, v.textSize * 1.6f)
            v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
            v.translationX = x - left
        }
        time?.takeIf { timeShown }?.let { place(it, 0f) }
        place(title, if (timeShown) timeBox + 3f * ctx.dp else 0f)
    }

    companion object {
        /** The time's and the title's `flex-shrink`. */
        val SHRINK = floatArrayOf(1f, 100f)
    }
}
