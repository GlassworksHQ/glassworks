/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import dev.glassworks.engine.showForPanel
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CssLineHeight
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.runGuarded
import dev.glassworks.engine.vitro.ui.displayHeightPx
import dev.glassworks.engine.vitro.ui.displayWidthPx
import dev.glassworks.ui.Inter
import java.util.TimeZone
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * FullCalendar's "+N more" day popover as HA draws it (`ha-full-calendar.ts` `.ha-fc-popover` / `.ha-fc-popover-header`,
 * FullCalendar 7.1.5 `Popover` `class O` + `class te`, #3478):
 * - Header: `--secondary-background-color` with a 1 px bottom divider, the day's full date (`popoverFormat`, start-aligned),
 *   and a 20 px close button at inline-end (`top: 2px; inset-inline-end: 2px`).
 * - Body: `--primary-background-color`, 8 px padding, listing every event overlapping that day (both visible and hidden),
 *   with no past-day dimming (`inPopover: true` skips `.ha-fc-day-past`). Because FullCalendar portals the popover outside
 *   `.ha-fc-dayGridMonth`, narrow-month timed events render with their dot, time and title rather than bare dots.
 * - Placement (`Popover.updateSize`): anchored to the day cell's inline-start edge (inline-end in RTL) and the week row's
 *   top minus 1 px (grid top minus 1 px in day view), `min-width: 220px`, growing to content up to the screen less 20 px,
 *   clamped 10 px inside the window edges.
 */
internal class CalendarMorePopover(
    private val ctx: VitroCardContext,
    val dayMs: Long,
    private val tz: TimeZone,
    private var events: List<CalendarEvent>,
    private val colorOf: (String) -> Int,
    private val onEvent: (CalendarEvent) -> Unit,
) : View.OnAttachStateChangeListener {
    private var open: PopupWindow? = null
    private var host: View? = null
    private var backdrop: FrameLayout? = null
    private var scrollView: ScrollView? = null
    private var pendingScrollY = -1
    private var shownColors: List<Int> = emptyList()
    private var shownCell: Rect? = null
    private var shownAlignTop = 0

    val isShowing: Boolean get() = open?.isShowing == true

    fun show(cardHost: View, cellRect: Rect, alignTop: Int) {
        if (open != null || !OpenWindows.canOpen(ctx.context, cardHost)) return
        val rtl = pageRtl(cardHost)
        val window = PopupWindow(ctx.context)
        val container = object : FrameLayout(ctx.context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_UP && (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE)) {
                    dismiss()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            isClickable = true
            setOnClickListener { dismiss() }
            VitroAccess.notAControl(this)
        }
        backdrop = container
        open = window
        host = cardHost
        mountCard(container, window, cardHost, cellRect, alignTop)

        window.contentView = container
        window.asksForInput(ctx.context)
        window.width = MATCH_PARENT
        window.height = MATCH_PARENT
        window.isFocusable = true
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.setOnDismissListener {
            host?.removeOnAttachStateChangeListener(this)
            host = null
            backdrop = null
            scrollView = null
            pendingScrollY = -1
            shownColors = emptyList()
            shownCell = null
            open = null
        }
        window.showForPanel(ctx.context) { showAtLocation(cardHost, Gravity.NO_GRAVITY, 0, 0) }
        cardHost.addOnAttachStateChangeListener(this)
        OpenWindows.add(OpenWindows.Window(ctx.context, cardHost, showing = window::isShowing, close = window::dismiss))
    }

    /** Refreshes the open popover's event rows, width and position in place when the calendar feed updates. */
    fun update(newEvents: List<CalendarEvent>, cellRect: Rect, alignTop: Int) {
        val window = open ?: return
        val container = backdrop ?: return
        val cardHost = host ?: return
        if (!window.isShowing) return
        val newColors = newEvents.map { colorOf(it.calendarId) }
        if (newEvents == events && newColors == shownColors && shownCell == cellRect && shownAlignTop == alignTop) return
        val keepScrollY = if (pendingScrollY >= 0) pendingScrollY else (scrollView?.scrollY ?: 0)
        events = newEvents
        container.removeAllViews()
        mountCard(container, window, cardHost, cellRect, alignTop, newColors, keepScrollY)
    }

    fun dismiss() {
        open?.dismiss()
    }

    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) = dismiss()

    private fun mountCard(
        container: FrameLayout,
        window: PopupWindow,
        cardHost: View,
        cellRect: Rect,
        alignTop: Int,
        colors: List<Int> = events.map { colorOf(it.calendarId) },
        restoreScrollY: Int = 0,
    ) {
        val rtl = pageRtl(cardHost)
        val dp = ctx.dp
        val screenW = cardHost.rootView.width.takeIf { it > 0 } ?: ctx.context.resources.displayWidthPx
        val screenH = cardHost.rootView.height.takeIf { it > 0 } ?: ctx.context.resources.displayHeightPx
        shownColors = colors
        shownCell = Rect(cellRect)
        shownAlignTop = alignTop
        val (card, naturalW) = buildCard(rtl, window, cardHost, restoreScrollY)
        val margin = (EDGE_MARGIN_DP * dp).roundToInt()
        val maxW = (screenW - 2 * margin).coerceAtLeast(1)
        val minW = minOf((MIN_WIDTH_DP * dp).roundToInt(), maxW)
        val maxH = (screenH - 2 * margin).coerceAtLeast(1)
        val popW = naturalW.coerceIn(minW, maxW)
        card.measure(MeasureSpec.makeMeasureSpec(popW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
        val popH = card.measuredHeight.coerceAtMost(maxH)
        val (left, top) = place(cellRect, alignTop, popW, popH, screenW, screenH, dp, rtl)
        container.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        container.addView(
            card,
            FrameLayout.LayoutParams(popW, popH, Gravity.TOP or Gravity.LEFT).apply {
                leftMargin = left
                topMargin = top
            },
        )
    }

    private fun buildCard(rtl: Boolean, window: PopupWindow, cardHost: View, restoreScrollY: Int): Pair<LinearLayout, Int> {
        val dp = ctx.dp
        val border = ctx.px(1f).coerceAtLeast(1)
        val theme = ctx.theme
        val card = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            background = GradientDrawable().apply {
                setColor(theme.backgroundColor)
                setStroke(border, theme.dividerColor)
            }
            elevation = 4f * dp
            isClickable = true
            VitroAccess.notAControl(this)
        }
        val header = object : LinearLayout(ctx.context) {
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                mirrorChildren(this)
            }
        }.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val fill = GradientDrawable().apply { setColor(theme.secondaryBackgroundColor) }
            val line = GradientDrawable().apply { setColor(theme.dividerColor) }
            background = LayerDrawable(arrayOf(line, fill)).apply { setLayerInset(1, 0, 0, 0, border) }
            setPadding(ctx.px(4f), ctx.px(2f), ctx.px(2f), ctx.px(2f) + border)
        }
        val title = textLabel(14f, theme.primaryTextColor, Inter.REGULAR).apply {
            tag = TAG_TITLE
            text = CalendarCardView.title(CalendarCardView.DAY, dayMs, tz)
            gravity = Gravity.CENTER_VERTICAL or if (rtl) Gravity.RIGHT else Gravity.LEFT
            setPadding(ctx.px(4f), ctx.px(2f), ctx.px(4f), ctx.px(2f))
        }
        val close = FrameLayout(ctx.context).apply {
            tag = TAG_CLOSE
            isClickable = true
            VitroAccess.role(this, A11yRole.BUTTON, HaText.ui("ui.common.close"))
            addView(
                MdiIconView(ctx.context).apply { setIcon("mdi:close", theme.primaryTextColor); alpha = 0.65f },
                FrameLayout.LayoutParams(ctx.px(20f), ctx.px(20f), Gravity.CENTER),
            )
            applyHaRipple(this, ctx.px(14f).toFloat(), theme.dark)
            setOnClickListener { dismiss() }
        }
        header.addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        header.addView(close, LinearLayout.LayoutParams(ctx.px(28f), ctx.px(28f)))
        card.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val headerW = ceil(CssFlex.width(title) + (8f + 28f + 6f) * dp).toInt() + 2 * border
        var maxRowW = 0

        val list = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = ctx.px(8f)
            setPadding(pad, pad, pad, pad)
        }
        val next = addDays(dayMs, 1, tz)
        events.forEachIndexed { idx, e ->
            val (row, rowW) = eventRow(e, next, rtl)
            if (rowW > maxRowW) maxRowW = rowW
            row.setOnClickListener {
                if (!window.isShowing) return@setOnClickListener
                window.dismiss()
                cardHost.runGuarded("popoverEvent") { onEvent(e) }
            }
            val lp = LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(ROW_HEIGHT_DP)).apply {
                if (idx > 0) topMargin = ctx.px(2f)
            }
            list.addView(row, lp)
        }
        pendingScrollY = if (restoreScrollY > 0) restoreScrollY else -1
        val scroll = object : ScrollView(ctx.context) {
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                if (pendingScrollY >= 0) {
                    val y = pendingScrollY
                    pendingScrollY = -1
                    val max = (getChildAt(0)?.height?.minus(height - paddingTop - paddingBottom) ?: 0).coerceAtLeast(0)
                    scrollTo(0, y.coerceIn(0, max))
                }
            }
        }.apply {
            isVerticalScrollBarEnabled = true
            addView(list, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        scrollView = scroll
        card.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        val naturalW = maxOf(headerW, maxRowW + ctx.px(16f) + 2 * border)
        return card to naturalW
    }

    private fun eventRow(e: CalendarEvent, next: Long, rtl: Boolean): Pair<View, Int> {
        val singleDayTimed = !e.allDay && startOfDay(e.startMs, tz) == startOfDay(maxOf(e.startMs, e.endMs - 1), tz)
        val color = colorOf(e.calendarId)
        val dp = ctx.dp
        if (singleDayTimed) {
            val time = CalendarCardView.timeText(e.startMs, tz)
            val mark = if (e.tentative) TentativeEvent.dot(ctx, color) else TentativeEvent.disc(color)
            val timeTv = textLabel(12f, ctx.theme.primaryTextColor, Inter.REGULAR, clip = true).apply { text = time; maxLines = 1 }
            val titleTv = textLabel(12f, ctx.theme.primaryTextColor, Inter.BOLD, clip = true).apply { text = e.title; maxLines = 1 }
            // CalendarTimedEvent's chrome: TEXT_START (17) + gap/padding (7) = 24 CSS px.
            val rowW = ceil(CssFlex.width(timeTv) + CssFlex.width(titleTv) + 24f * dp).toInt()
            val v = CalendarTimedEvent(ctx, mark, timeTv, titleTv).also {
                it.contentDescription = "$time, ${e.title}"
                VitroAccess.role(it, A11yRole.BUTTON)
                for (i in 0 until it.childCount) it.getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            return v to rowW
        }
        val isStart = e.startMs >= dayMs
        val isEnd = e.endMs <= next
        val time = CalendarCardView.timeText(e.startMs, tz).takeIf { !e.allDay && isStart }
        val fg = if (e.tentative) ctx.theme.primaryTextColor else CalendarCardView.contrast(ctx, color)
        fun part(words: String, weight: Int) = textLabel(12f, fg, weight, clip = true).apply {
            text = words
            maxLines = 1
            setHorizontallyScrolling(true)
            (this as? GeckoCutText)?.pageParagraph = true
            gravity = Gravity.CENTER_VERTICAL or if (rtl) Gravity.RIGHT else Gravity.LEFT
        }
        val bar: View
        val rowW: Int
        if (time != null) {
            val timeTv = part(time, Inter.BOLD)
            val titleTv = part(e.title, Inter.REGULAR)
            bar = CalendarBar(ctx, timeTv, titleTv).apply { setPadding(ctx.px(4f), 0, ctx.px(4f), 0) }
            // CalendarBar's chrome: 4 px side paddings + 5 px internal spacing.
            rowW = ceil(CssFlex.width(timeTv) + CssFlex.width(titleTv) + 13f * dp).toInt()
        } else {
            val titleTv = part(e.title, Inter.REGULAR).apply { setPadding(ctx.px(5f), 0, ctx.px(5f), 0) }
            bar = titleTv
            rowW = ceil(CssFlex.width(titleTv) + 10f * dp).toInt()
        }
        val r = dp * 4f
        val left = if (rtl) (if (isEnd) r else 0f) else (if (isStart) r else 0f)
        val right = if (rtl) (if (isStart) r else 0f) else (if (isEnd) r else 0f)
        bar.background = if (e.tentative) TentativeEvent.bar(ctx, color, left > 0f, right > 0f) else GradientDrawable().apply {
            cornerRadii = floatArrayOf(left, left, right, right, right, right, left, left)
            setColor(color)
        }
        bar.contentDescription = listOfNotNull(time, e.title).joinToString(", ")
        VitroAccess.role(bar, A11yRole.BUTTON)
        if (bar is ViewGroup) for (i in 0 until bar.childCount) bar.getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        return bar to rowW
    }

    private fun textLabel(sp: Float, color: Int, weight: Int, clip: Boolean = false): TextView =
        (if (clip) GeckoCutText(ctx.context).apply { this.clip = true } else TextView(ctx.context)).apply {
            val scaled = ctx.scaledSp(ctx.fixedTextSize(sp)) // FullCalendar's own px
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, scaled)
            setTextColor(color)
            cssTypeface = VitroFonts.typeface(ctx.context, weight, scaled)
            includeFontPadding = false
        }

    companion object {
        const val MIN_WIDTH_DP = 220f
        const val EDGE_MARGIN_DP = 10f
        private const val ROW_HEIGHT_DP = 23.2f
        internal const val TAG_TITLE = "popover-title"
        internal const val TAG_CLOSE = "popover-close"

        /** [cellAt] says where a day is in [weeks]. A day or a week, whose numbers are in the header, opens it at the grid's top. */
        private fun cellAnchor(weeks: CalendarWeeksView, grid: View, cellAt: (Int) -> Rect?, isMonth: Boolean, index: Int): Pair<Rect, Int> {
            val loc = IntArray(2).also { weeks.getLocationInWindow(it) }
            val cell = cellAt(index)?.apply { offset(loc[0], loc[1]) }
                ?: Rect(loc[0], loc[1], loc[0] + weeks.width, loc[1] + weeks.height)
            val alignTop = if (isMonth) cell.top else IntArray(2).also { grid.getLocationInWindow(it) }[1]
            return cell to alignTop
        }

        /** Anchors and opens the popover for day [index] in [weeks], attached to [cardHost] so feed redraws keep it open. */
        internal fun openForCell(
            ctx: VitroCardContext,
            cardHost: View,
            weeks: CalendarWeeksView,
            grid: View,
            cellAt: (Int) -> Rect?,
            isMonth: Boolean,
            index: Int,
            day: Long,
            tz: TimeZone,
            dayEvents: List<CalendarEvent>,
            colorOf: (String) -> Int,
            onEvent: (CalendarEvent) -> Unit,
        ): CalendarMorePopover {
            val (cell, alignTop) = cellAnchor(weeks, grid, cellAt, isMonth, index)
            return CalendarMorePopover(ctx, day, tz, dayEvents, colorOf, onEvent).also { it.show(cardHost, cell, alignTop) }
        }

        /**
         * Updates an open popover after a feed/color redraw of [grid], or closes it if that day is no longer in the
         * grid or no longer overflows into "+N more".
         */
        internal fun syncWithGrid(
            popover: CalendarMorePopover?,
            weeks: CalendarWeeksView,
            grid: View,
            cellAt: (Int) -> Rect?,
            isMonth: Boolean,
            days: List<Long>,
            fits: BooleanArray,
            eventsForDay: (Int) -> List<CalendarEvent>,
        ): CalendarMorePopover? {
            if (popover == null || !popover.isShowing) return null
            val idx = days.indexOf(popover.dayMs)
            if (idx < 0 || fits[idx]) {
                popover.dismiss()
                return null
            }
            val (cell, alignTop) = cellAnchor(weeks, grid, cellAt, isMonth, idx)
            popover.update(eventsForDay(idx), cell, alignTop)
            return popover
        }

        /**
         * Places a popover of `[popoverWidth] x [popoverHeight]` next to `[cellRect]` and `[alignTop]`, matching
         * FullCalendar 7.1.5 `Popover.updateSize` (`A = 10px` margin, `L = 1px` top offset, RTL right-aligned to the
         * cell), and clamps into `[screenWidth] x [screenHeight]` so it stays on screen near any edge.
         */
        internal fun place(
            cellRect: Rect,
            alignTop: Int,
            popoverWidth: Int,
            popoverHeight: Int,
            screenWidth: Int,
            screenHeight: Int,
            dp: Float,
            rtl: Boolean,
        ): Pair<Int, Int> {
            val margin = (EDGE_MARGIN_DP * dp).roundToInt()
            val rawLeft = if (rtl) cellRect.right - popoverWidth else cellRect.left
            val left = minOf(rawLeft, screenWidth - margin - popoverWidth).coerceAtLeast(margin)
            val rawTop = alignTop - (1f * dp).roundToInt()
            val maxTop = (screenHeight - margin - popoverHeight).coerceAtLeast(margin)
            val top = rawTop.coerceIn(margin, maxTop)
            return left to top
        }
    }
}

/** A "+N" link: drawn by its baseline on the CSS line [CalendarCardView.moreLinkTop] places it on, which it tells the device run's dump. */
internal class CalendarMoreLink(context: Context) : TextView(context), CssLineHeight {
    override var cssLineHeightPx = 0f
}
