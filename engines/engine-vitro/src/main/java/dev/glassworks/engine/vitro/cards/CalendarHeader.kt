/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.roundToInt

/**
 * `ha-full-calendar`'s header (HA frontend 20261125.1, ha-full-calendar.ts 231-347, styles 701-762), in either of the
 * two layouts `hui-calendar-card` picks by its width (`narrow`: `offsetWidth < 870`, hui-calendar-card.ts:300-302):
 *
 * - **Narrow** (under 870 px): a flex row of the title (`h1`, 24 px on 28.8 px lines, 16.08 px margins) and previous /
 *   next (two 32 px buttons a space apart), then a wrapping row of Today (20 px after it) and the view toggle, each 5 px
 *   over what follows. The title shrinks to the longest word and wraps; past that the buttons stack in their 32 px
 *   column and run on past the card. A toggle that doesn't fit beside Today goes to a line of its own. Measured in HA's
 *   page at 150, 324, 498 and 672 px.
 * - **Wide** ([wide], 870 px and up): one flex row, `justify-content: space-between; align-items: center`, with no
 *   padding (`--calendar-header-padding` is unset in the card): `.navigation` (a filled Today button, 20 px after it,
 *   then previous and next, flex items with no space between them), the h1, and the view toggle. The h1 is as wide as
 *   its text when that fits (else down to its longest word, and wraps); every item is centered on the row.
 */
internal class CalendarHeader(
    private val ctx: VitroCardContext,
    private val title: TextView,
    private val prev: View,
    private val next: View,
    private val today: TextView,
    private val group: View,
    /** How far its exact top sits from its view's, device px: everything in it is placed from there. Read as it lays out. */
    private val shift: () -> Float = { 0f },
) : ViewGroup(ctx.context) {
    private val dp = ctx.dp
    private val btn = ctx.px(32f)
    private var titleW = 0f
    private var buttonsX = 0f
    private var stacked = false
    private var wrapped = false
    private var controlsH = 0f

    /** HA's wide header (a card 870 px or wider): one row. Set by the card from its width before it measures. */
    var wide = false
        set(v) {
            if (field == v) return
            field = v
            requestLayout()
        }

    /**
     * The header's height as HA's page lays it out, device px, unrounded: narrow, the title's row (its lines, 28.8 px
     * each, and the h1's margins, or the buttons when they're taller), then Today's row or two, 37 px each; wide, the
     * one row (the h1 with its margins, or a 32 px button when that's taller).
     */
    var exactHeight = 0f
        private set

    /** The header's height at the last measure, its 8 px padding below included (CSS px, unrounded): [exactHeight]'s. */
    val heightCss get() = exactHeight / dp + 8f
    private var measuredAt = -1

    /**
     * [heightCss] for a card [innerCss] wide inside its padding. The month grid can be measured before the header
     * in a pass (a layout the window starts at its own size, then the card's), so it measures the header at that
     * width first when its last measure was at another: the same measure the header's own parent gives it. Forced:
     * `View.measure` answers a spec it has seen before from its cache without [onMeasure], which would leave
     * [exactHeight] at the last width [onMeasure] ran at (a 150 px card's header read as a 324 px one's).
     */
    fun heightCssAt(innerCss: Float): Float {
        // Inside the header's 8 px of padding each side, which the wide header doesn't have.
        val a = ((innerCss - (if (wide) 0f else 16f)) * dp).roundToInt()
        if (a != measuredAt) {
            forceLayout()
            measure(MeasureSpec.makeMeasureSpec(a, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        }
        return heightCss
    }

    /** `--ha-font-size-2xl` over its 24 px: the h1's lines and its `0.67em` margins follow it. */
    private val h1Scale = ctx.pageCssPx(PageSize.XXL) / 24f
    private val h1Margin = H1_MARGIN * h1Scale

    /** The title's line, device px: its size on `--ha-line-height-condensed` (1.2), 28.8 px by default. */
    private val titleLine = 24f * 1.2f * dp * h1Scale

    /**
     * How many lines the title wraps to at its last measure, read from its measured height (whole lines of [titleLine],
     * [lineBox]'s): its `layout` can be one from an earlier width, as `View.measure` takes a spec it saw before from
     * its cache without laying the text out again ("November 2026" read as one line in a 166 px title, two lines
     * tall).
     */
    private fun titleLines(): Int = (title.measuredHeight / titleLine).roundToInt().coerceAtLeast(1)

    /** Only the title, on the narrow header's line: nobody can use the buttons ([dev.glassworks.engine.vitro.ui.CardScope.lookOnly]). */
    private val titleOnly = ctx.scope.lookOnly

    init {
        addView(title)
        if (!titleOnly) listOf(prev, next, today, group).forEach { addView(it) }
        clipChildren = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val a = MeasureSpec.getSize(widthMeasureSpec).toFloat()
        val text = title.text.toString()
        // Its exact widths, 165.35 px for "November" at 1.5x: the buttons start there, and `Paint.measureText` rounds it to 166.
        val maxContent = CssFlex.width(title)
        val minContent = text.split(' ').maxOfOrNull { CssFlex.width(title, it) } ?: 0f
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        if (titleOnly) {
            titleW = kotlin.math.min(a, maxContent)
            title.measure(MeasureSpec.makeMeasureSpec(kotlin.math.ceil(titleW).toInt(), MeasureSpec.EXACTLY), unspecified)
            controlsH = titleLines() * titleLine + 2 * h1Margin * dp
            exactHeight = controlsH
            measuredAt = MeasureSpec.getSize(widthMeasureSpec)
            return setMeasuredDimension(a.toInt(), exactHeight.roundToInt())
        }
        val b = MeasureSpec.makeMeasureSpec(btn, MeasureSpec.EXACTLY)
        prev.measure(b, b)
        next.measure(b, b)
        today.measure(unspecified, b)
        group.measure(unspecified, b)
        if (wide) {
            // The navigation and the toggle keep their width (nothing in them wraps); the h1 takes what's left, down to
            // its longest word.
            val rest = navWidth() + group.measuredWidth
            titleW = (a - rest).coerceIn(minContent, kotlin.math.max(minContent, maxContent))
            title.measure(MeasureSpec.makeMeasureSpec(kotlin.math.ceil(titleW).toInt(), MeasureSpec.EXACTLY), unspecified)
            controlsH = kotlin.math.max(titleLines() * titleLine + 2 * h1Margin * dp, 32f * dp)
            exactHeight = controlsH
        } else {
            measureNarrow(a, maxContent, minContent, unspecified)
        }
        measuredAt = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(a.toInt(), exactHeight.roundToInt())
    }

    /** The wide row's `.navigation`, device px: Today, its 20 px margin, and the two 32 px buttons. */
    private fun navWidth(): Float = today.measuredWidth + 20f * dp + 2 * btn

    private fun measureNarrow(a: Float, maxContent: Float, minContent: Float, unspecified: Int) {
        // Previous and next side by side: two 32 px buttons and the space between them.
        val pair = 2 * btn + BUTTON_SPACE * dp
        // Flexbox's shrink (by base size) with min-content floors: the title's longest word, one button.
        var tw = maxContent
        var bw = pair
        if (tw + bw > a) {
            val over = tw + bw - a
            tw = maxContent - over * maxContent / (maxContent + pair)
            bw = pair - over * pair / (maxContent + pair)
            if (tw < minContent) { tw = minContent; bw = kotlin.math.max(btn.toFloat(), a - tw) }
            else if (bw < btn) { bw = btn.toFloat(); tw = kotlin.math.max(minContent, a - bw) }
        }
        titleW = tw
        stacked = bw < pair - 0.5f
        // `justify-content: space-between`: the buttons at the end, or right after a title that leaves no room.
        buttonsX = if (tw + bw <= a + 0.5f) a - bw else tw
        title.measure(MeasureSpec.makeMeasureSpec(kotlin.math.ceil(tw).toInt(), MeasureSpec.EXACTLY), unspecified)
        // The title's lines as GeckoView stacks them, 28.8 px each, unrounded; the buttons 32 px (64 stacked).
        val titleH = titleLines() * titleLine
        controlsH = kotlin.math.max(titleH + 2 * h1Margin * dp, (if (stacked) 2 * 32f else 32f) * dp)
        wrapped = today.measuredWidth + 20f * dp + group.measuredWidth > a
        val rowH = 37f * dp
        exactHeight = controlsH + (if (wrapped) 2 * rowH else rowH)
    }

    /**
     * The header's height while the card still draws it wide, CSS px, [innerCss] being the card's width inside
     * its border and 8 px padding (the grid's): HA's card starts
     * with `narrow` false and measures itself through a 250 ms debounced ResizeObserver (hui-calendar-card.ts:
     * 298-311), so FullCalendar first lays out under the wide header (ha-full-calendar.ts: the navigation, the h1
     * and the view toggles in one flex row). The row is as wide as its content, between its min-content and its
     * max-content (measured in GeckoView: 454.72 px at 498 and 672, 394.83 at 150 and 324 for "November 2026"),
     * with no padding (`--calendar-header-padding` is unset): Today (its text, 12 px of padding and a 1 px border
     * each side, Gecko's border one device px) and 20 px after it, two 32 px buttons, the h1 and the 138 px group.
     * The h1 wraps at its spaces in what's left; it's 28.8 px a line between 16.08 px margins, and 8 px under all.
     */
    fun wideHeightCss(innerCss: Float): Float {
        val text = title.text.toString()
        val words = text.split(' ').filter { it.isNotEmpty() }
        val paint = title.paint
        val border = kotlin.math.max(1f, kotlin.math.floor(dp)) / dp
        val nav = today.paint.measureText(today.text.toString()) / dp + 2 * (12f + border) + 20f + 2 * 32f
        val maxContent = paint.measureText(text) / dp
        val minContent = words.maxOfOrNull { paint.measureText(it) / dp } ?: 0f
        val rowW = innerCss.coerceIn(nav + minContent + WIDE_GROUP, nav + maxContent + WIDE_GROUP)
        val h1 = rowW - nav - WIDE_GROUP
        val space = paint.measureText(" ") / dp
        var lines = 1
        var line = 0f
        for ((i, word) in words.withIndex()) {
            val ww = paint.measureText(word) / dp
            if (i > 0 && line + space + ww > h1 + 0.01f) { lines++; line = ww } else line += (if (i > 0) space else 0f) + ww
        }
        return lines * 28.8f * h1Scale + 2 * h1Margin + 8f
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val rtl = pageRtl(this)
        val from = shift()
        fun place(v: View, x: Float, y: Float) {
            val left = (if (rtl) w - x - v.measuredWidth else x).roundToInt()
            val top = (from + y).roundToInt()
            v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
        }
        // The title's first line at its exact top (the h1's margin, when the title is the row's tallest): its baseline
        // goes where GeckoView snaps it ([lineBox]'s `gecko`).
        val titleY = (controlsH - titleLines() * titleLine) / 2f
        if (titleOnly) return place(title, 0f, titleY)
        if (wide) {
            val y = (controlsH - btn) / 2f
            val nav = navWidth()
            place(today, 0f, y)
            place(prev, today.measuredWidth + 20f * dp, y)
            place(next, today.measuredWidth + 20f * dp + btn, y)
            // `space-between`: what's left split evenly around the h1, none when the row overflows.
            val free = kotlin.math.max(0f, w - nav - titleW - group.measuredWidth)
            place(title, nav + free / 2f, titleY)
            place(group, nav + titleW + free, y)
            return
        }
        place(title, 0f, titleY)
        if (stacked) {
            val y = (controlsH - 2 * btn) / 2f
            place(prev, buttonsX, y)
            place(next, buttonsX, y + btn)
        } else {
            val y = (controlsH - btn) / 2f
            place(prev, buttonsX, y)
            place(next, buttonsX + btn + BUTTON_SPACE * dp, y)
        }
        place(today, 0f, controlsH)
        if (wrapped) place(group, 0f, controlsH + 37f * dp) else place(group, w - group.measuredWidth.toFloat(), controlsH)
    }

    private companion object {
        /**
         * The header's h1 margin (0.67em of 24 px, 16.08, which Gecko keeps in its 1/60 px app units: 965) and the space
         * between previous and next (CSS px). HA's title line starts 24.125 device px under the header's top at 1.5x.
         */
        const val H1_MARGIN = 965f / 60f

        /** The wide header's view toggles (`ha-button-toggle-group`, three buttons), measured in GeckoView. */
        const val WIDE_GROUP = 138f
        const val BUTTON_SPACE = 3.47f
    }
}

/**
 * One line of `white-space: nowrap` text: the [line] as wide as its text, from the padding's start, running on past
 * this box (and the card's edge, which cuts it) when it's wider.
 */
internal class NoWrapLine(private val line: TextView) : ViewGroup(line.context) {
    init {
        addView(line)
        clipChildren = false
        clipToPadding = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        line.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), paddingTop + line.measuredHeight + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = line.measuredWidth
        val left = if (pageRtl(this)) r - l - paddingStart - w else paddingLeft
        line.layout(left, paddingTop, left + w, paddingTop + line.measuredHeight)
    }
}

/**
 * What Home Assistant paints behind a calendar's days, over the card: `--ha-card-background` again and again. It shows only
 * in a theme with see-through cards (#4305), where the days are brighter than the card round them.
 */
internal object CalendarSurface {
    /** Twice: `#calendar` (ha-full-calendar.ts), and FullCalendar's view in it (`--fc-classic-background`, fullcalendar-theme.ts). */
    fun days(theme: ResolvedTheme): Int {
        val c = theme.cardBackgroundColor
        val clear = 1f - Color.alpha(c) / 255f
        return Color.argb(((1f - clear * clear) * 255f).roundToInt(), Color.red(c), Color.green(c), Color.blue(c))
    }

    /** `.ha-fc-table-header`: the card's color once more, then [tint], `--table-header-background-color`. */
    fun weekdays(theme: ResolvedTheme, tint: Int): List<Paint> =
        listOfNotNull(theme.cardBackgroundColor.takeIf { Color.alpha(it) in 1..254 }, tint).map { c -> Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c } }
}
