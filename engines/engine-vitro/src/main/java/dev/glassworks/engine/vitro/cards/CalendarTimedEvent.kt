/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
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
    color: Int,
    private val time: TextView,
    private val title: TextView,
) : ViewGroup(ctx.context) {
    private val dot = View(ctx.context).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
    }
    private var timeBox = 0f
    private var titleBox = 0f

    init {
        addView(dot)
        // Each text one line that never wraps (`white-space: nowrap`): a title or a time wider than its box runs on
        // past it and is clipped there, so "PM" never drops to a second line and out of the event's box.
        for (v in listOf(time, title)) {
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
        val tw = time.paint.measureText(time.text.toString())
        val ttw = title.paint.measureText(title.text.toString())
        // What the two texts have: the box less the event's padding, the dot and its margins, the gap and each text's
        // padding (1 + 4 + 8 + 4 before, 2 + 1 + 1 + 1 + 1 + 1 after).
        val avail = w - (TEXT_START + 2f + 4f + 1f) * dp
        val over = tw + ttw - avail
        var t = tw
        var tt = ttw
        if (over > 0f) {
            // Flexbox's shrink: each by its flex-shrink times its base size, down to nothing (`overflow: hidden`).
            val weight = tw + 100f * ttw
            t = tw - over * tw / weight
            tt = ttw - over * 100f * ttw / weight
            if (tt < 0f) { tt = 0f; t = avail.coerceAtLeast(0f) }
        }
        timeBox = t + 2f * dp
        titleBox = tt + 2f * dp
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
            val left = (if (rtl) w - x - v.measuredWidth else x).roundToInt()
            v.layout(left, y, left + v.measuredWidth, y + v.measuredHeight)
        }
        place(dot, 5f * dp, ((h - 8f * dp) / 2f).roundToInt())
        // The line box under the event's and the text row's 1 px of padding, each baseline where GeckoView snaps it.
        val lineTop = 2f * dp
        val x = TEXT_START * dp + dp
        place(time, x, CalendarCardView.moreLinkTop(time, lineTop, time.textSize * 1.6f))
        place(title, x + timeBox + 2f * dp, CalendarCardView.moreLinkTop(title, lineTop, title.textSize * 1.6f))
    }

    private companion object {
        /** Where the time's box starts, CSS px: the event's padding, the dot and its two margins. */
        const val TEXT_START = 1f + 4f + 8f + 4f
    }
}
