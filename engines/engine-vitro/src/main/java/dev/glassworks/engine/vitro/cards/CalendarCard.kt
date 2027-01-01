/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaFormat
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaErrorSeverity
import dev.glassworks.engine.vitro.ui.PausableTimer
import dev.glassworks.engine.vitro.ui.errorCardContent
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.WhileShown
import dev.glassworks.engine.vitro.ui.nextChevron
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.model.text
import org.json.JSONObject
import org.json.JSONArray
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.floor
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.HaGridSize

/**
 * Native HA `calendar` card, as HA 2026's `hui-calendar-card` and `ha-full-calendar` draw it: 6 grid rows, the
 * view's title with previous and next, a Today button and the month / day / list toggle, then FullCalendar's view
 * (`initial_view`, the month grid by default; the list is 7 days from the shown day). Events come from
 * `calendar/event/subscribe` over the shown range, as HA asks for them; each calendar takes its color from HA's
 * graph palette by its place among the calendars. A card 870 px or wider gets HA's desktop calendar ([desktop]): the
 * header on one row and each timed event its time and title; narrower ones the narrow calendar.
 */
class CalendarCardView internal constructor(
    ctx: VitroCardContext, private val config: CardConfig, private val panel: CalendarPanelOptions?,
) : CardSurface(ctx) {
    constructor(ctx: VitroCardContext, config: CardConfig) : this(ctx, config, null)

    private var view: String = panel?.initialView ?: config.raw.optString("initial_view", MONTH).takeIf { it in VIEWS } ?: MONTH
    /** A day inside the shown range: today, then wherever previous / next / Today take it. */
    private var anchor: Long = panel?.anchor ?: ctx.now()
    /** The view and its [anchor] as last drawn. */
    private var drawn: Pair<String, Long>? = null

    /** How far a finger has scrolled the month as drawn, CSS px. Null: it's where FullCalendar puts it ([MonthScroll]). */
    private var monthDrag: Float? = null
    private var weeksScroll: CalendarWeeksScroll? = null
    /**
     * `rows: auto` in a sections grid: the calendar is as tall as its events (hui-calendar-card.ts, `autoHeight`). So it is
     * over the screensaver, where nobody can scroll it and an empty rest would only make the cards smaller.
     */
    private val autoHeight = panel == null && (ctx.scope.lookOnly || ctx.cardLayout == "grid" &&
        (config.raw.optJSONObject("grid_options")?.opt("rows") ?: config.raw.optJSONObject("layout_options")?.opt("grid_rows")) == "auto")

    /** The day [midnight] was last set from: today's start in the calendar's zone. */
    private var today = 0L

    /** At midnight a card showing today moves to the new day (HA's `_scheduleMidnightRefresh`), and any card's "today" does. */
    private val midnight = PausableTimer(ctx.main) { followToday() }
    private val feed = CalendarFeed(ctx, panel?.all ?: calendarIds(config, distinct = false), panel) { onFeed() }

    /** HA's absolute .loading covers the padding until every calendar has answered. */
    private val spinner = FrameLayout(ctx.context).apply { addView(HaSpinner(ctx, 48f), LayoutParams(ctx.px(48f), ctx.px(48f), Gravity.CENTER)) }
    private var warning: View? = null
    private val column = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    private var details: CalendarEventDialog? = null
    private var popover: CalendarMorePopover? = null

    private val titleView = calendarLabel(ctx, ctx.pageSize(PageSize.XXL))
    /** ha-full-calendar's header, narrow or wide as HA draws it at the card's width ([desktop]). */
    private var toolbar: CalendarHeader? = null
    private lateinit var todayButton: TextView

    /**
     * Whether HA draws this card's calendar wide, `narrow` false: a card 870 px or wider (`_measureCard`,
     * hui-calendar-card.ts:300-302). Its one-row header ([CalendarHeader.wide]) and its desktop month
     * ([MonthGrid]'s `desktop`) follow; under 870 px everything stays the narrow calendar.
     */
    internal var desktop = false
        private set

    /** The month grid's scroll at its last layout, CSS px (tests). */
    internal var monthScrollCss = 0f
        private set

    /**
     * Each place FullCalendar can leave the month grid's weeks scrolled at its last layout, CSS px ([MonthScroll]), and
     * the one Vitro draws, for the device parity run: HA's page ends at either of two from run to run (#1453).
     */
    internal var monthScrollOutcomes: Map<MonthScroll.Window, Float> = mapOf(MonthScroll.Window.FINAL to 0f)
        private set
    internal var monthScrollWindow: MonthScroll.Window = MonthScroll.Window.FINAL
        private set

    /**
     * The device parity run's hold on which of [monthScrollOutcomes] the grid draws, where HA's page drew its grid on
     * that screen (DeviceParityRun, through `CalendarScrollPick`); null, as everywhere else, for Vitro's own rule
     * ([MonthScroll.settled]). Test-only: nothing in the app sets it.
     */
    internal var monthScrollHold: MonthScroll.Window? = null
        set(value) {
            if (field == value) return
            field = value
            for (i in 0 until body.childCount) body.getChildAt(i).let { it.forceLayout(); it.requestLayout() }
        }
    private val body = FrameLayout(ctx.context)
    private val firstRead = CalendarFirstRead(this, body) { feed.waiting }
    internal override val room = firstRead.room
    /** The card's own title line (`title`), the calendar's header and its controls, for the grid's exact top ([gridShift]). */
    private var titleLine: View? = null
    private lateinit var header: View
    private val toggles = ArrayList<Pair<String, FrameLayout>>()

    private val divider = ctx.theme.dividerColor
    private val accentText get() = ctx.liveColor("ha-color-on-primary-normal")
    private val toggleFill get() = ctx.livePaint("ha-color-fill-primary-normal-resting")
    private val dimText get() = ctx.liveColor("disabled-text-color")

    /** FullCalendar's .ha-fc-table-header paints the table header fill over the card. */
    private val tableHeader = ctx.theme.color("table-header-background-color")

    init {
        if (panel != null) dropSurface()
        onCardModApplied(activeCardMod)
        config.title?.let { t ->
            // `.header` (hui-calendar-card.ts:322-332): 24 px on `--ha-line-height-condensed` (1.2), 16 px over it and
            // 8 px before it, `white-space: nowrap` with no `overflow`, so a title wider than the card stays on one line
            // and ha-card's `overflow: hidden` cuts it at the card's edge, with no "…". Its baseline where GeckoView
            // snaps it (34.1 device px under the line's top at 1.5x, where the Blink-style split gave 33: a row high).
            val title = calendarLabel(ctx, ctx.titleSize(), ctx.titleColor()).apply {
                text = t.also { tag = CARD_TITLE_IN_ITS_FONT }
                maxLines = 1
                setHorizontallyScrolling(true)
                lineBox(ctx, this, ctx.titleSize(), 1.2f, gecko = true)
            }
            val line = NoWrapLine(title).apply { setPaddingRelative(ctx.px(8f), ctx.px(16f), 0, 0) }
            titleLine = line
            column.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val header = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.px(8f), 0, ctx.px(8f), ctx.px(8f))
            // A narrow card's toggle group runs on past the header, to the card's edge, as HA's does.
            clipChildren = false
            clipToPadding = false
        }
        val today = calendarLabel(ctx, ctx.pageSize(PageSize.M), accentText, Inter.MEDIUM).apply {
            text = HaText.ui("ui.components.calendar.today")
            gravity = Gravity.CENTER
            setPadding(ctx.px(12f), 0, ctx.px(12f), 0)
            isClickable = true
            applyHaRipple(this, ctx.px(16f).toFloat(), ctx.theme.dark)
            setGuardedClickListener { anchor = ctx.now(); refresh() }
        }
        todayButton = today
        val group = CalendarToggleGroup(ctx.context, ctx.dp)
        listOfNotNull(
            MONTH to ("mdi:view-module" to HaText.ui("ui.components.calendar.views.dayGridMonth")),
            panel?.let { WEEK to ("mdi:view-week" to HaText.ui("ui.components.calendar.views.dayGridWeek")) },
            DAY to ("mdi:view-day" to HaText.ui("ui.components.calendar.views.dayGridDay")),
            LIST to ("mdi:view-agenda" to HaText.ui("ui.components.calendar.views.listWeek")),
        )
            .forEachIndexed { i, (v, iconLabel) ->
                val b = FrameLayout(ctx.context).apply {
                    isClickable = true
                    contentDescription = iconLabel.second
                    addView(MdiIconView(ctx.context), FrameLayout.LayoutParams(ctx.px(20f), ctx.px(20f), Gravity.CENTER))
                    tag = iconLabel.first
                    setGuardedClickListener { view = v; refresh() }
                }
                // HA's view buttons: the one showing stays pressed.
                VitroAccess.role(b, A11yRole.TOGGLE_BUTTON) { view == v }
                toggles += v to b
                group.addView(b)
            }
        val bar = CalendarHeader(ctx, titleView, calendarNavigation(ctx, if (pageRtl(this)) "mdi:chevron-right" else "mdi:chevron-left", HaText.ui("ui.common.previous")) { step(-1) },
            calendarNavigation(ctx, nextChevron(this), HaText.ui("ui.common.next")) { step(1) }, today, group, ::headerShift)
        ctx.onColors(bar) {
            today.setTextColor(accentText)
            (today.background as? GradientDrawable)?.setColor(toggleFill)
            refreshChrome()
        }
        toolbar = bar
        header.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        column.clipChildren = false
        column.clipToPadding = false
        this.header = header
        column.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        column.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(column, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(spinner, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        refreshChrome()
        onFeed()
    }

    // Only the column takes ha-card's padding. Its title may overflow into that padding up to the border.
    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) {
        if (panel != null) { column.setPadding(0, 0, 0, 0); return }
        val p = mod.paddingInsets
        column.setPadding(ctx.px(p?.left ?: 8f), ctx.px(p?.top ?: 0f), ctx.px(p?.right ?: 8f), ctx.px(p?.bottom ?: 8f))
        if (p != null) setPadding(0, 0, 0, 0)
    }

    /** What the calendars' answers change: the spinner, the warning of the ones that failed, and the events. */
    private fun onFeed() {
        // The same month under a finger, or still moving, is drawn again once it stands.
        if (drawn == view to anchor && weeksScroll?.hold(::onFeed) == true) return
        val covered = feed.waiting && !firstRead.showsDays
        spinner.visibility = if (covered) VISIBLE else GONE
        column.visibility = if (covered) INVISIBLE else VISIBLE
        panel?.colors?.invoke(feed::colorOf)
        if (feed.failed != (warning != null) || panel != null && feed.failed) {
            warning?.let(column::removeView)
            // `<hui-warning>` over the calendar's header (ha-full-calendar.ts, `error`).
            warning = if (!feed.failed) null else errorCardContent(ctx, HaErrorSeverity.WARNING, HaText.ui("ui.components.calendar.event_retrieval_error") + feed.errorNames(), over = ctx.theme.cardBackgroundColor)
                .also { column.addView(it, column.indexOfChild(header), LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(CardSurface.ERROR_CARD_MIN_DP))) }
        }
        if (!(feed.waiting && firstRead.showsDays && drawn == view to anchor)) renderBody() // the days that wait stay as they are
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // The calendar fills a grid slot or a panel view; anywhere else it's 400 px tall whatever the card is
        // (`--calendar-height`, hui-calendar-card.ts), and with automatic rows as tall as its events.
        val lp = body.layoutParams as LinearLayout.LayoutParams
        val fills = !autoHeight && MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY &&
            (panel != null || ctx.cardLayout == "grid" || ctx.viewType == null || ctx.viewType == "panel")
        val h = if (fills) 0 else if (autoHeight) WRAP_CONTENT else (400f * ctx.dp).roundToInt()
        val w = if (fills) 1f else 0f
        val under = if (fills && config.title?.collapses() == true) ctx.px(1.2f * ctx.titleSize() * ctx.theme.fontScale) else 0 // `100% - var(--header-height)`, the line's room too
        if (lp.height != h || lp.weight != w || lp.bottomMargin != under) { lp.height = h; lp.weight = w; lp.bottomMargin = under }
        val wide = panel?.wide ?: (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            MeasureSpec.getSize(widthMeasureSpec) / ctx.dp >= DESKTOP_WIDTH)
        if (wide != desktop) {
            desktop = wide
            applyDesktop()
            renderBody()
        }
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
    }

    /**
     * The header for [desktop]: wide, no padding beside it (`--calendar-header-padding` is unset; narrow's 8 px is
     * `:host([narrow]) .header`, ha-full-calendar.ts:712-727) and Today a filled `ha-button` (`appearance="filled"`
     * `size="s"`: the primary fill, a pill, 12 px of padding and a 1 px border each side, Gecko's border one device px),
     * where narrow's is plain (ha-full-calendar.ts:236-243 and 307-315).
     */
    private fun applyDesktop() {
        toolbar?.wide = desktop
        val side = if (panel != null && desktop) ctx.px(12f) else if (desktop) 0 else ctx.px(8f)
        header.setPadding(side, header.paddingTop, side, header.paddingBottom)
        val pad = if (desktop) ctx.px(12f) + CardSurface.borderPx(1f, ctx.dp).toInt() else ctx.px(12f)
        todayButton.setPadding(pad, 0, pad, 0)
        todayButton.background = if (!desktop) null else GradientDrawable().apply {
            setColor(toggleFill)
            cornerRadius = 16f * ctx.dp
        }
    }

    /** Follows its events while it shows. */
    private val events = WhileShown(ctx.main, ::subscribe, ::stop, ctx.scope.gate)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        events.follow(isShown)
    }

    override fun onDetachedFromWindow() {
        events.end()
        super.onDetachedFromWindow()
    }

    /** A cached view another one hides stays attached: it drops its subscriptions, and opens them again when shown. */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isAttachedToWindow) return
        events.follow(isShown)
        if (!isShown) closeOverlays()
    }

    private fun stop() {
        feed.stop()
        firstRead.end()
        midnight.cancel()
        closeOverlays()
    }

    private fun closeOverlays() {
        details?.close()
        details = null
        popover?.dismiss()
        popover = null
    }

    /** Hidden, the card waits: midnight comes when it's back, and its event's details go with it. */
    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        midnight.setPaused(paused)
        if (paused) closeOverlays() else if (midnight.isScheduled) followToday()
    }

    /** Whether midnight is posted (tests: nothing is while the card waits). */
    internal val midnightPosted: Boolean get() = midnight.isPosted

    /** A new day since [today]: the card that showed today shows it again, any other draws its today again. */
    private fun followToday() {
        val before = today
        if (newDay()) refresh() else if (before != today) renderBody()
        scheduleMidnight()
    }

    /** Notes today's date; true when it's another one than last noted and the card showed that one, so it moves along. */
    private fun newDay(): Boolean {
        val now = ctx.now()
        val tz = HaLocale.timeZone()
        val before = today
        today = startOfDay(now, tz)
        if (before == 0L || before == today || startOfDay(anchor, tz) != before) return false
        anchor = now
        return true
    }

    private fun scheduleMidnight() = midnight.schedule((addDays(today, 1, HaLocale.timeZone()) - ctx.now()).coerceAtLeast(1_000L))

    override fun onCardFailed() = events.end()

    internal fun refreshPanel() = refresh()
    internal val panelReady get() = feed.loaded

    internal fun selectCalendar(id: String, selected: Boolean) {
        if (events.running) feed.select(id, selected)
    }

    private fun refresh() {
        panel?.let { it.initialView = view; it.anchor = anchor }
        popover?.dismiss()
        popover = null
        refreshChrome()
        if (events.running) subscribe() else renderBody()
    }

    /** Follows the shown range's events, and midnight from now. */
    private fun subscribe() {
        if (failure != null) return
        // Back after a midnight that passed while its view was away.
        if (newDay()) refreshChrome()
        val (start, end) = range(view, anchor, HaLocale.timeZone())
        feed.follow(start, end)
        onFeed()
        firstRead.ask()
        midnight.setPaused(paused)
        scheduleMidnight()
    }

    private fun step(dir: Int) {
        // In the zone the calendar shows its days in, so Next and Previous move by its months and days.
        val c = Calendar.getInstance(HaLocale.timeZone()).apply { timeInMillis = anchor }
        when (view) {
            // FullCalendar's previous and next month are their first days.
            MONTH -> { c.set(Calendar.DAY_OF_MONTH, 1); c.add(Calendar.MONTH, dir) }
            DAY -> c.add(Calendar.DAY_OF_MONTH, dir)
            else -> {
                // A week's are the first days of theirs, the 7-day list's a week on from the day it starts on.
                if (view == WEEK) c.timeInMillis = range(WEEK, anchor, c.timeZone).first
                c.add(Calendar.DAY_OF_MONTH, 7 * dir)
            }
        }
        anchor = c.timeInMillis
        refresh()
    }

    private fun refreshChrome() {
        val t = title(view, anchor, HaLocale.timeZone())
        if (titleView.text.toString() != t) {
            titleView.text = t
            // h1: 24 px on 28.8 px lines (`--ha-line-height-condensed`), wrapping on a narrow card, each baseline where
            // GeckoView snaps it.
            lineBox(ctx, titleView, ctx.pageSize(PageSize.XXL), 1.2f, gecko = true)
        }
        toggles.forEachIndexed { i, (v, b) ->
            val on = v == view
            val r = ctx.px(16f).toFloat()
            b.background = GradientDrawable().apply {
                setColor(if (on) ctx.livePaint("primary-color") else toggleFill)
                val rtl = pageRtl(b)
                cornerRadii = when {
                    (i == 0 && !rtl) || (i == toggles.size - 1 && rtl) -> floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
                    (i == toggles.size - 1 && !rtl) || (i == 0 && rtl) -> floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
                    else -> floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
                }
            }
            (b.getChildAt(0) as MdiIconView).setIcon(b.tag as String, if (on) Color.WHITE else accentText)
        }
    }

    /**
     * How far the view's exact top (device px) sits from where its view starts: what's above it laid out as HA's
     * page lays it out, unrounded (the card's title, 16 + 28.8 px; the header, [CalendarHeader.exactHeight] and its 8 px of
     * padding), less the whole px the views take. HA's grid starts 159.95 device px into the card at 324 px (Vitro's
     * view 160) and 258.65 at 150 px (Vitro's 259) (the device run's web probe, 2026-12-02). The header is measured at
     * the grid's [innerCss] width first, as [MonthGrid]'s scroll measures it, since the grid can be measured before it.
     */
    private fun gridShift(innerCss: Float): Float {
        val bar = toolbar ?: return 0f
        val dp = ctx.dp
        // The header at the grid's width first ([CalendarHeader.heightCssAt]), as the scroll reads it.
        if (panel == null) bar.heightCssAt(innerCss)
        return headerShift() + bar.exactHeight + 8f * dp - (header.paddingTop + bar.measuredHeight + header.paddingBottom)
    }

    /**
     * How far the header's exact top (device px) sits from where its view starts: under the title (67.2 px at 1.5x, a
     * view of 67) and the warning (84.25, one of 84), GeckoView draws what's in it from 151.45 px, not from 151.
     */
    private fun headerShift(): Float {
        val line = titleLine
        val exact = (if (line != null) 16f + (if (config.title.orEmpty().collapses()) 0f else ctx.titleSize() * 1.2f * ctx.theme.fontScale) else 0f) + (if (warning != null) WARNING else 0f)
        return exact * ctx.dp - (line?.measuredHeight ?: 0) - (warning?.measuredHeight ?: 0)
    }

    private fun colorOf(calendarId: String): Int = feed.colorOf(calendarId)

    /** HA's `_handleEventClick`: what's known of the event, in a dialog that goes when the card does. */
    private fun open(e: CalendarEvent) {
        details?.close()
        details = CalendarEventDialog(ctx, e, colorOf(e.calendarId), panel?.frontend).also { it.show() }
    }

    private fun renderBody() {
        // Nothing is drawn under the spinner but the first empty calendar of a card as tall as its events, for its height.
        if (feed.waiting && !firstRead.showsDays && !(autoHeight && body.childCount == 0)) return
        // The same days again (an event came or went) stay scrolled where they were.
        val scrolled = (body.getChildAt(0) as? CalendarListView)?.scrolledTo?.takeIf { drawn == view to anchor } ?: 0
        if (drawn != view to anchor) monthDrag = null
        drawn = view to anchor
        val height = if (autoHeight) body.height else 0
        body.removeAllViews()
        weeksScroll = null
        val tz = HaLocale.timeZone()
        val shown = when (view) {
            LIST -> listView(tz).also { (it as? CalendarListView)?.keepScroll = scrolled }
            // The day view keeps FullCalendar's own order and rows at any width: only the narrow month has HA's dots.
            DAY -> MonthGrid(1, 1, tz, desktop = true)
            WEEK -> MonthGrid(7, 1, tz, desktop = true)
            else -> MonthGrid(7, 6, tz, desktop)
        }
        body.addView(shown, FrameLayout.LayoutParams(MATCH_PARENT, if (autoHeight) WRAP_CONTENT else MATCH_PARENT).apply {
            // The panel's --calendar-border-width is `1px 0`. The grid's side lines go outside, where they're cut off.
            if (panel != null && shown is MonthGrid) CardSurface.borderPx(1f, ctx.dp).let { leftMargin = -it; rightMargin = -it }
        })
        if (firstRead.showsDays) firstRead.drawn(shown, feed.waiting, height)
        // On the page there's no card behind the view. A see-through color is the grid's and the list's own already.
        val fill = CalendarSurface.days(ctx.theme)
        if (panel != null) body.background = ColorDrawable(fill).takeIf { Color.alpha(fill) == 255 || shown is CalendarEmptyList }
    }

    /** The list's 7 days from the shown one, those with events ([CalendarListView]), or its words for none. */
    private fun listView(tz: TimeZone): View {
        val words = FullCalendarLocale.of(HaLocale.current.language, HaRelease.has(HaChange.CALENDAR_LANGUAGES, ctx.haConfig()))
        val (start, end) = range(LIST, anchor, tz)
        val all = feed.shown().inHaOrder()
        val days = generateSequence(start) { addDays(it, 1, tz) }.takeWhile { it < end }.mapNotNull { day ->
            val next = addDays(day, 1, tz)
            val rows = all.filter { overlaps(it, day, next) }.map { e ->
                CalendarListRow(hours(e, day, next, tz) ?: words.allDay, e.title, colorOf(e.calendarId), e.tentative) { open(e) }
            }
            if (rows.isEmpty()) null else CalendarListDay(HaFormat.formatDateWeekday(day), HaFormat.formatDate(day), rows)
        }.toList()
        return if (days.isEmpty()) CalendarEmptyList(ctx, words.noEvents, ::gridShift) else CalendarListView(ctx, days, !desktop, ::gridShift)
    }

    // --------------------------------------------------------------------------------------------- month / day grid

    /**
     * FullCalendar 7's day grid (the `fullcalendar` 7.1.5 HA 2026.12 bundles, with its classic theme and HA's styles,
     * ha-full-calendar.ts 778-1050): a 1 px bordered box (radius 4), a row of 10 px bold weekday names, then week rows
     * split by 1 px lines. A column 80 px wide or less is narrow (`dayNarrowWidth`), 60 or less micro
     * (`dayMicroWidth`): the names go from "SUN" to one letter, and a "+N more" link to "+N". The header row is
     * 15.91 px narrow, 19.28 px wide (its line, 10.91 or 14.29 px).
     *
     * Each day's number (12 px, 25.2 px tall; today's on a 24 x 26 primary disc) sits centered at its top, 5 px down
     * but in the first week; other months' are dimmed. A week's events start under its tallest day top (4 px under the
     * numbers): all-day and multi-day ones as bars across their days, a level each (an event goes under every one
     * before it on its days, HA's strict narrow-month order), and timed ones within a day as 8 px dots after the bars
     * (HA's narrow month hides their text and centers them). On a desktop card (`desktop`), every event takes a level
     * in FullCalendar's own order, the first free one ([placeLevel]), a timed one as its time and title after its dot
     * ([CalendarTimedEvent]), and the "+N more" link loses the narrow month's 6 px over it. A day shows all of its events when they fit in its row
     * (each bar level its height and 1 px, the dots 3 px each and 6 more, the row's last pixel left over); else as many bar levels as
     * fit with the "+N more" link under them: 22 px narrow (11 px on a 12 px line, a cell wide, centered), 26 px wide
     * (12 px on 16, its text's width), its text 8 px down. A bar on days that hide it is cut into pieces with flat
     * ends where it's cut. A bar is 21.59 px narrow (11 px text on 17.6 px), 23.19 wide (12 on 19.2), 1 px in from a
     * rounded start and end inside its days (2 wide), its title clipped. The days share one inner width, each after the
     * first behind its 1 px line ([cellCss]). A past day's events and link
     * are at half opacity.
     *
     * The week rows share the height with their lines, which GeckoView draws a device px wide ([lineCss]); a row is at
     * least its day top, 1 px and its line. When they need more than there is (a narrow card, whose header wraps), the
     * weeks scroll under the names and start a px under today's week's top, as FullCalendar's scroller does. Measured
     * in HA's page at 150, 324, 498 and 672 px, and the rows from the device run's web probe (`calendars`).
     */
    private inner class MonthGrid(
        private val cols: Int,
        private val rows: Int,
        private val tz: TimeZone,
        /**
         * HA's desktop calendar ([desktop]): FullCalendar's own order (`start,-duration,allDay,title`, not strict: an
         * event takes the first level free on all its days, ha-full-calendar.ts:463-471), and each timed event within
         * a day a row of its own, a level like a bar's ([CalendarTimedEvent]) instead of a dot after the bars.
         */
        private val desktop: Boolean,
    ) : ViewGroup(ctx.context), CalendarDaysWait {
        override val words get() = names + weeks
        private val line = Paint().apply { color = divider }

        /**
         * The weekday row's fill ([tableHeader]), under its names and lines. HA's page fills it in every calendar case
         * (luma 39 to 40 against the card's 28 in the dark theme, device run 2026-12-02), and Vitro's row was the card's
         * own color.
         */
        private val headerFills = CalendarSurface.weekdays(ctx.theme, tableHeader)
        private val headerPath = android.graphics.Path()

        /** [headerPath]'s corner radii: the top two on the border's inner radius, the bottom two square. Filled in [onDraw]. */
        private val headerRadii = FloatArray(8)

        /** [onLayout]'s one set of font metrics, filled again for each day number ([moreLinkTop]) instead of one per number. */
        private val metrics = Paint.FontMetrics()
        private val start = range(view, anchor, tz).first
        private val month = Calendar.getInstance(tz).apply { timeInMillis = anchor }.get(Calendar.MONTH)
        private val today = startOfDay(ctx.now(), tz)
        private val names = ArrayList<TextView>()
        private val numbers = ArrayList<TextView>()
        private val days = ArrayList<Long>()
        private val moreLinks = arrayOfNulls<TextView>(cols * rows)
        private val strict = !desktop && panel?.modernOrder != false
        private val all = feed.shown().inHaOrder().let { s -> if (!strict) s else s.sortedBy { if (isDot(it)) 1 else 0 } }

        /** A bar's part in one week: its columns, whether the event starts and ends there, its level, its pieces. */
        private inner class Bar(val event: CalendarEvent, val row: Int, val from: Int, val to: Int, val isStart: Boolean, val isEnd: Boolean, val order: Int) {
            var level = 0
            val pieces = ArrayList<View>()
            /** Each shown piece's columns, start/end flags and level, as the last measure found. */
            val runs = ArrayList<IntArray>()
            /** A week view's: how far under the day top each of [runs] starts, CSS px. */
            val tops = ArrayList<Float>()
        }

        /** A dot: its week, column and place among the day's dots. */
        private inner class Dot(val event: CalendarEvent, val row: Int, val col: Int, val order: Int) {
            var child: View? = null
            var index = 0
            var shown = false

            /** Where FullCalendar stacks it, CSS px under the day top. HA lifts it to its line's start ([onLayout]). */
            var top = 0f
        }

        private val bars = ArrayList<Bar>()
        private val dots = ArrayList<Dot>()

        /** A desktop timed event ([CalendarTimedEvent]): its week, column and level, and whether it shows. */
        private inner class Timed(val event: CalendarEvent, val row: Int, val col: Int, val order: Int) {
            var child: CalendarTimedEvent? = null
            var level = 0
            var top = 0f
            var shown = false
        }

        private val timed = ArrayList<Timed>()

        /** The last measure's geometry, CSS px: the header row, each week's top, height and day top, the scroll. */
        private var micro = false
        private var narrow = false
        private var headerCss = NARROW_HEADER_BOX
        /** Where the grid's exact top sits from its view's, device px ([gridShift]): everything in it is placed from there. */
        private var shift = 0f
        private val rowTops = FloatArray(rows)
        private val rowHs = FloatArray(rows)
        private val rowDayTops = FloatArray(rows)
        private var scrollCss = 0f
        private var scrollMax = 0f
        private var windowCss = 0f
        private var namesMicro: Boolean? = null

        /**
         * A 1 px line (the box's border, the weekday row's and each week's bottom line, the line between two days) as
         * GeckoView draws it, CSS px: whole device px, one at 1.5x (0.667 CSS px). FullCalendar's weeks share the grid's
         * height with the lines GeckoView draws, so a week is 40.74 px in a 243.78 px body ((243.78 + 0.667) / 6), not the
         * 40.79 a 1 px line gives, and the weeks start a device px under the box's top, not 1.5; the days share its width
         * the same way (27.286 device px each in a 197 px row at 150 px: (197 - 6) / 7), and the weekday row ends in one
         * (device run 2026-12-02, `s-calendar-base`).
         */
        private val lineCss get() = CardSurface.borderPx(1f, ctx.dp) / ctx.dp

        /**
         * The weeks' own box, HA's scroller: from the weekday row's line down, so what scrolls under the names is cut at
         * its top by Android's own clip. A clip only drawn (a canvas clip in `drawChild`) hid a scrolled-away week's
         * numbers from the screen but not from Vitro's dump, whose text check then paired HA's December "4" with Vitro's
         * November one under the names (weight -51%, `s-calendar-title-living-room` at 672 px). The grid lays out what's
         * in it, in its own coordinates less [weeksTop].
         */
        private val weeks = CalendarWeeksView(ctx.context, ctx.dp, ctx.theme.color("ha-color-focus"))

        /** Where [weeks] starts in the grid (device px): the weekday row's bottom, where GeckoView snaps the scroller's clip. */
        private val weeksTop get() = (shift + (lineCss + headerCss) * ctx.dp).roundToInt()

        /** Per day: how many bar levels show (all when [fits]), and whether everything fits. */
        private val shownLevels = IntArray(cols * rows)
        private val fits = BooleanArray(cols * rows)
        private val packedHidden = IntArray(cols * rows) { -1 }

        /** Per day: how far down its events go, CSS px under its day top, where its "+N" link starts. */
        private val contentCss = FloatArray(cols * rows)

        /** Where each day is. In a month it's also what a tap on one opens. */
        private val cells: CalendarMonthTap

        init {
            setWillNotDraw(false)
            background = GradientDrawable().apply {
                setColor(CalendarSurface.days(ctx.theme))
                setStroke(ctx.px(1f).coerceAtLeast(1), divider)
                cornerRadius = if (panel == null) 4f * ctx.dp else 0f
            }
            for (c in 0 until cols) {
                names += calendarLabel(ctx, ctx.pageSize(PageSize.XS), weight = ctx.pageWeight(PageWeight.BOLD)).apply {
                    isAllCaps = true
                    // Centered at its exact x by [textAt], from the view's start.
                    gravity = Gravity.START or Gravity.TOP
                }.also { addView(it) }
            }
            addView(weeks)
            // FullCalendar formats Persian dates in Solar Hijri, but the grid, events and
            // out-of-month dimming still follow the Gregorian month (#3199).
            val persianDay = HaIntl.of(HaLocale.current.language).takeIf { it.calendar == "persian" }?.dateFormat("dayNumeric")
            val date = Calendar.getInstance(tz)
            for (i in 0 until cols * rows) {
                val day = addDays(start, i, tz)
                days += day
                date.timeInMillis = day
                val inMonth = rows == 1 || date.get(Calendar.MONTH) == month
                val isToday = day == today
                // A day or a week has its numbers in the header instead ([dayHeader]).
                if (rows > 1) numbers += calendarLabel(ctx, ctx.pageSize(PageSize.S), if (isToday) Color.WHITE else if (inMonth) null else dimText).apply {
                    if (!isToday && !inMonth) ctx.onColors(this) { setTextColor(dimText) }
                    text = persianDay?.format(day, tz) ?: date.get(Calendar.DAY_OF_MONTH).toString()
                    // Today's centered on its disc; the others are placed at their exact x by [textAt], from the start.
                    gravity = if (isToday) Gravity.CENTER else Gravity.START or Gravity.CENTER_VERTICAL
                    if (isToday) background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ctx.theme.primaryColor) }
                    // Virtual day buttons in [CalendarMonthTap] announce the full date; keep the bare number out of TalkBack.
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }
            }
            cells = CalendarMonthTap(
                weeks, cols, rows, ctx.dp, days, rowTops, rowHs, { lineCss }, { cellCss(width) },
                { shift + (lineCss + headerCss - scrollCss) * ctx.dp - weeksTop },
                { day -> title(DAY, day, tz) }, { day -> anchor = day; view = DAY; refresh() },
            )
            if (rows > 1) weeks.monthTap = cells
            if (rows > 1 && !autoHeight) weeks.scroll = CalendarWeeksScroll(weeks, { scrollCss * ctx.dp }, { scrollMax * ctx.dp }, ::scrollWeeks).also { weeksScroll = it }
            val ends = days.map { addDays(it, 1, tz) }
            // HA's narrow month: the bars first, then the dots (narrowMonthEventOrder), each by FullCalendar's order.
            // Its desktop one: FullCalendar's order alone.
            for (r in 0 until rows) {
                val rowStart = days[r * cols]
                val rowEnd = addDays(days[r * cols + cols - 1], 1, tz)
                // Each day's levels in use. Narrow, strict order: an event goes under everything before it on its days.
                val taken = List(cols) { HashSet<Int>() }
                val dotCount = IntArray(cols)
                var rowOrder = 0
                for (e in all) {
                    if (!overlaps(e, rowStart, rowEnd)) continue
                    val cs = (0 until cols).filter { c -> overlaps(e, days[r * cols + c], ends[r * cols + c]) }
                    if (cs.isEmpty()) continue
                    if (isDot(e)) {
                        val c = cs.first()
                        if (desktop) {
                            timed += Timed(e, r, c, rowOrder++).apply { if (autoHeight || cols == 1) level = CalendarWeekPacking.placeLevel(taken, c, c, strict = false) }
                            continue
                        }
                        dots += Dot(e, r, c, rowOrder++).apply { index = dotCount[c]++ }
                    } else {
                        val bar = Bar(e, r, cs.first(), cs.last(), e.startMs >= rowStart, e.endMs <= rowEnd, rowOrder++)
                        if (autoHeight || cols == 1) bar.level = CalendarWeekPacking.placeLevel(taken, cs.first(), cs.last(), strict = strict)
                        bars += bar
                    }
                }
            }
        }

        private fun moreLink(i: Int): TextView {
            val day = days[i]
            val next = addDays(day, 1, tz)
            return calendarLabel(ctx, ctx.fixedTextSize(11f), link = true).apply {
                tag = MORE
                maxLines = 1
                includeFontPadding = false
                transformationMethod = PageParagraph
                if (next <= today) alpha = 0.5f
                isClickable = true
                VitroAccess.role(this, A11yRole.BUTTON)
                setGuardedClickListener {
                    popover?.dismiss()
                    popover = CalendarMorePopover.openForCell(ctx, this@CalendarCardView, weeks, this@MonthGrid,
                        cells::visibleCellRect, rows > 1, i, day, tz, all.filter { overlaps(it, day, next) }, ::colorOf, ::open)
                }
            }
        }

        // Only allocate a child for a visible piece, after packing. Keep it while it still fits.
        private fun visibleEvents() {
            fun past(row: Int, col: Int) = addDays(days[row * cols + col], 1, tz) <= today
            for (b in bars) {
                // Cards retain their title views across height changes. The panel creates only the runs on screen.
                val count = if (panel == null) (b.to - b.from + 2) / 2 else b.runs.size
                while (b.pieces.size > count) weeks.discard(b.pieces.removeAt(b.pieces.lastIndex))
                if (b.pieces.size == count) continue
                val e = b.event
                val time = if (cols == 1) hours(e, start, addDays(start, 1, tz), tz, sliced = false)
                    else if (!e.allDay && b.isStart) timeText(e.startMs, tz) else null
                while (b.pieces.size < count) {
                    val piece = if (cols == 1 || time != null) CalendarBar(ctx, time?.let { barView(e, it, Inter.BOLD) }, barView(e)) else barView(e)
                    b.pieces += opens(piece, e, time)
                }
            }
            for (d in dots) {
                if (!d.shown) { d.child?.let(weeks::discard); d.child = null }
                else if (d.child == null) d.child = dotView(d.event).also { if (past(d.row, d.col)) it.alpha = 0.5f }
            }
            for (t in timed) {
                if (!t.shown) { t.child?.let(weeks::discard); t.child = null }
                else if (t.child == null) t.child = timedView(t.event).also { if (past(t.row, t.col)) it.alpha = 0.5f }
            }
            for (i in moreLinks.indices) {
                if (fits[i]) { moreLinks[i]?.let(weeks::discard); moreLinks[i] = null }
                else if (moreLinks[i] == null) moreLinks[i] = moreLink(i)
            }
            var index = 0
            fun show(child: View) = weeks.include(child, index++)
            // HA's page paints the weeks in order, each day's number, events and "+N" link (FullCalendar's DOM), so a
            // week's number draws over a link that overflows from the week above: HA's December "3" dims the "e" of
            // "+2 more" over it, where Vitro drew every number first and every link last, and the "3" read 24% light
            // (`s-calendar-title-living-room` at 672 px, device run 2026-12-02).
            for (r in 0 until rows) {
                for (c in 0 until cols) numbers.getOrNull(r * cols + c)?.let { show(it) }
                bars.filter { it.row == r }.forEach { b -> b.pieces.forEach { show(it) } }
                dots.filter { it.row == r }.forEach { it.child?.let(::show) }
                timed.filter { it.row == r }.forEach { it.child?.let(::show) }
                for (c in 0 until cols) moreLinks[r * cols + c]?.let { show(it) }
            }
        }

        /** FullCalendar's dot event: timed, starting and ending within one day (HA's `isDotEvent`). */
        private fun isDot(e: CalendarEvent): Boolean = !e.allDay && startOfDay(e.startMs, tz) == startOfDay(maxOf(e.startMs, e.endMs - 1), tz)

        /**
         * A bar (`ha-fc-row-event`): the calendar's color, its title in the color that contrasts with it, clipped at its
         * box with no "…": FullCalendar 7.1.5's classic theme gives a day grid event's title `white-space: nowrap;
         * overflow: hidden` and no `text-overflow` (themes/classic/index.js:114, `blockEventTitleClass`: `fc-classic-TZ4
         * fc-classic-pKG`, theme.css; HA 20261125.1 pins fullcalendar 7.1.5, package.json:100, and adds nothing on the
         * title, ha-full-calendar.ts:835-842) ([GeckoCutText.clip]).
         */
        private fun barView(e: CalendarEvent, words: String = e.title, weight: Int = Inter.REGULAR): TextView = calendarLabel(ctx, ctx.fixedTextSize(12f), if (e.tentative) null else calendarContrast(ctx, colorOf(e.calendarId)), weight, clip = true).apply {
            text = words
            maxLines = 1
            setHorizontallyScrolling(true)
            (this as? GeckoCutText)?.pageParagraph = true
            gravity = Gravity.CENTER_VERTICAL or if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
            contentDescription = words
        }

        /**
         * A desktop timed event: its start time (in the day view its whole [hours]: FullCalendar shows the end where
         * the grid has one column) and its title, bold, each 12 px and clipped at its box.
         */
        private fun timedView(e: CalendarEvent) = CalendarTimedEvent(
            ctx, dot(e),
            calendarLabel(ctx, ctx.fixedTextSize(12f), clip = true).apply { text = if (cols == 1) hours(e, start, addDays(start, 1, tz), tz) else timeText(e.startMs, tz); maxLines = 1 },
            calendarLabel(ctx, ctx.fixedTextSize(12f), weight = 700, clip = true).apply { text = e.title; maxLines = 1 },
        ).also { opens(it, e, if (cols == 1) hours(e, start, addDays(start, 1, tz), tz) else timeText(e.startMs, tz)) }

        /** `.ha-fc-dot`: an 8 px disc in the calendar's color (`--fc-classic-small-dot-width`). */
        private fun dotView(e: CalendarEvent): View = View(ctx.context).apply {
            background = dot(e)
        }.also { opens(it, e, timeText(e.startMs, tz)) }

        /** [v] opens [e]'s details, and TalkBack reads it whole: when it is ([time]), then its title. */
        private fun opens(v: View, e: CalendarEvent, time: String?): View {
            v.contentDescription = listOfNotNull(time, e.title).joinToString(", ")
            VitroAccess.role(v, A11yRole.BUTTON)
            v.setGuardedClickListener { open(e) }
            if (v is ViewGroup) for (i in 0 until v.childCount) v.getChildAt(i).importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            return v
        }

        private fun dot(e: CalendarEvent) = colorOf(e.calendarId).let { if (e.tentative) TentativeEvent.dot(ctx, it) else TentativeEvent.disc(it) }

        private val barCss get() = if (desktop) BAR else (if (narrow) NARROW_BAR_LINE else BAR_LINE) + 2f * lineCss

        /**
         * How far under a row's day top level [k] starts, CSS px. A month's levels are a bar and 1 px each. The day view's
         * are as tall as their event: a bar's 21.2 px and its two borders as GeckoView draws them, a timed one's 23.2 (HA's
         * day at 1.5: 23.533 and 24.2 px apart).
         */
        private fun levelTop(k: Int): Float = if (rows > 1) k * (barCss + 1f) else (0 until k).sumOf { l -> (dayEventCss(bars.any { it.level == l }) + 1f).toDouble() }.toFloat()

        private fun dayEventCss(bar: Boolean) = (if (narrow) NARROW_BAR_LINE else BAR_LINE) + if (bar) 2f * lineCss else 2f

        /** `--ha-font-size-xs` over its 10 px: the weekday names', whose line follows it. FullCalendar's own texts are fixed px. */
        private val nameScale = ctx.pageCssPx(PageSize.XS) / 10f

        /** A day number's box: 3 px of padding around its 1.6 line (HA's weeks that don't fit are 5 + 25.2 + 4 + 1.667). */
        private val numberCss = NUMBER * (ctx.pageCssPx(PageSize.S) / 12f) - 6f * (ctx.pageCssPx(PageSize.S) / 12f - 1f)

        /** How tall a bar or a timed event is: a month's are all a bar's, a day's and a week's their own. */
        private fun eventCss(bar: Boolean) = if (rows == 1) dayEventCss(bar) else barCss

        /** A week view's event starts where the ones over it in its own days end ([CalendarWeekPacking]). */
        private val stacked get() = rows == 1 && cols > 1 && !autoHeight

        /** The day top's height (the number's box and its padding), CSS px: 5 px less in the first week, no number in the day and week views. */
        private fun dayTop(row: Int, isToday: Boolean) = if (rows == 1) 4f else (if (row == 0) 0f else 5f) + (if (isToday) 26f else numberCss) + 4f

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val dp = ctx.dp
            val colCss = (w / dp - 2f) / cols
            micro = colCss <= MICRO_WIDTH
            narrow = micro || colCss <= NARROW_WIDTH
            headerCss = (if (narrow) NARROW_HEADER_BOX else HEADER_BOX) + (if (narrow) NARROW_HEADER_LINE else HEADER_LINE) * (nameScale - 1f) + lineCss
            shift = gridShift(w / dp)
            if (namesMicro != micro) {
                namesMicro = micro
                val older = !HaRelease.has(HaChange.CALENDAR_HEADER_DATES, ctx.haConfig())
                names.forEachIndexed { c, v ->
                    val day = addDays(start, c, tz)
                    v.text = when {
                        cols == 1 -> dayHeader(day, tz, older = older)
                        rows == 1 && !micro -> dayHeader(day, tz, short = true, older = older)
                        micro -> HaIntl.of(HaLocale.current.language).dateFormat("weekdayNarrow")?.format(day, tz) ?: HaFormat.formatDateWeekdayShort(day).take(1)
                        else -> HaFormat.formatDateWeekdayShort(day)
                    }
                }
            }
            // With automatic rows (`dayMaxEventRows` off) each week is as tall as its fullest day.
            setMeasuredDimension(w, 0)
            val h = if (autoHeight) (shift + autoCss() * dp).roundToInt() else MeasureSpec.getSize(heightMeasureSpec)
            setMeasuredDimension(w, h)
            layoutRows((h - shift) / dp, w / dp)
            weeks.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((h - weeksTop).coerceAtLeast(0), MeasureSpec.EXACTLY))
            placeEvents(colCss)
            val cell = cellCss(w)
            val cw = cell * dp
            val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            fun exact(css: Float) = MeasureSpec.makeMeasureSpec((css * dp).roundToInt().coerceAtLeast(0), MeasureSpec.EXACTLY)
            names.forEach { it.measure(MeasureSpec.makeMeasureSpec(cw.roundToInt(), MeasureSpec.EXACTLY), any) }
            // Today's number fills its 24 x 26 disc; the others are as wide as their text, 25.2 px tall.
            numbers.forEach { n ->
                if (n.background != null) n.measure(exact(24f), exact(26f)) else n.measure(any, exact(numberCss))
            }
            dots.forEach { it.child?.measure(exact(8f), exact(8f)) }
            // A desktop timed event: the day less its 2 px margins.
            timed.forEach { event -> event.child?.let { child ->
                if (panel?.modernOrder == true) child.fitPanelDay(narrow, micro)
                child.measure(exact(cell - 2f * timedMargin), exact(eventCss(false)))
            } }
            val textSize = ctx.scaledSp(ctx.fixedTextSize(if (narrow) 11f else 12f))
            for (b in bars) {
                b.pieces.forEachIndexed { k, p ->
                    val run = b.runs.getOrNull(k)
                    val timedBar = p as? CalendarBar
                    // FullCalendar drops a micro day's times, and says when an event starts only where its bar does.
                    timedBar?.timeShown = !micro && (cols == 1 || run != null && run[2] == 1)
                    for (v in if (timedBar != null) listOfNotNull(timedBar.time, timedBar.title) else listOf(p as TextView)) if (v.textSize != textSize * dp) {
                        v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, textSize)
                        v.cssTypeface = VitroFonts.typeface(ctx.context, if (v === timedBar?.time) Inter.BOLD else Inter.REGULAR, textSize)
                    }
                    if (run == null) return@forEachIndexed
                    // The title on the bar's line, past a rounded start's 1 px border (`border-inline-start`, the classic
                    // theme's) and the title's 1 px of padding (`padding-inline: 1px`), and clipped inside a rounded end's
                    // border (the title hides what overflows its padding box). Gecko draws a 1 px border a whole device
                    // pixel wide (1 at 1.5x), so the text starts 2.5 device px in there, not 3.
                    val border = kotlin.math.max(1f, kotlin.math.floor(dp))
                    // The box's edges where GeckoView snaps them, and the title on HA's x rounded once (where the box and
                    // its padding rounded on their own put it half a px left, and a 62 px bar showed "Boiler se" where
                    // HA's clip shows "Boiler s": `calendar-month-bars` at 324 px).
                    val rtl = pageRtl(this)
                    val wPx = MeasureSpec.getSize(widthMeasureSpec).toFloat()
                    // Mirror the complete bar box from its inline-start cell (FullCalendar uses `inset-inline-start: 0`
                    // in `o.start` with `computeSpanWidth(o.start, o.end)`), keeping LTR unchanged.
                    val ltrLeft = cellLeft(run[0], cell) + (if (run[2] == 1) barMargin else 0f) * dp
                    val barPx = barWidth(run, cell) * dp
                    val left = if (rtl) wPx - ltrLeft - barPx else ltrLeft
                    val right = left + barPx
                    val (leftPad, rightPad) = if (rtl) {
                        val textRight = right - (if (run[2] == 1) border else 0f) - dp
                        (if (run[3] == 1) border.toInt() else 0) to (right.roundToInt() - textRight.roundToInt())
                    } else {
                        val textX = left + (if (run[2] == 1) border else 0f) + dp
                        (textX.roundToInt() - left.roundToInt()) to (if (run[3] == 1) border.toInt() else 0)
                    }
                    p.setPadding(leftPad, 0, rightPad, 0)
                    p.measure(MeasureSpec.makeMeasureSpec(right.roundToInt() - left.roundToInt(), MeasureSpec.EXACTLY), exact(eventCss(true)))
                }
            }
            val moreWords = FullCalendarLocale.of(HaLocale.current.language, HaRelease.has(HaChange.CALENDAR_LANGUAGES, ctx.haConfig()))
            moreLinks.forEachIndexed { i, m ->
                m ?: return@forEachIndexed
                val n = hiddenCount(i)
                val text = if (micro) "+$n" else moreWords.moreLinkText(n)
                if (m.text.toString() != text) m.text = text
                // The link's text: 11 px on a 12 px line narrow, 12 on 16 wide (the classic theme's xxs and small text).
                m.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, textSize)
                m.cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, textSize)
                val lineH = exact(if (narrow) NARROW_LINK_LINE else LINK_LINE)
                if (narrow) m.measure(exact(cell - 2f), lineH) else m.measure(any, lineH)
            }
        }

        /**
         * A piece's width, CSS px: its days and the borders between them (`computeSpanWidth`'s crossed borders), less the
         * margin at a rounded start and end (the classic theme's `margin-inline-start` / `-end`, 1 px narrow, 2 wide).
         */
        private val barMargin get() = if (narrow) 1f else 2f
        private val timedMargin get() = if (panel?.modernOrder == true) barMargin else 2f

        private fun barWidth(run: IntArray, cell: Float): Float {
            val m = barMargin
            return (run[1] - run[0] + 1) * (cell + 1f) - 1f - (if (run[2] == 1) m else 0f) - (if (run[3] == 1) m else 0f)
        }

        /**
         * A day's inner width, CSS px, for a grid [wPx] wide: FullCalendar 7's day cells are flex items with one inner
         * width, each after the first behind its 1 px start border (a7fc0962.js `computeSpanWidth`: "Flex cells have
         * uniform inner widths"), in the box's 1 px border, every border GeckoView's [lineCss]. (A bar's width counts
         * the borders it crosses as FullCalendar's script does, 1 CSS px each: [barWidth].)
         */
        private fun cellCss(wPx: Int) = cellCss(wPx, ctx.dp, cols)

        /** Where day column [c]'s inside starts, device px: past the box's border and each earlier day and its border. */
        private fun cellLeft(c: Int, cell: Float) = ctx.dp * (lineCss + c * (cell + lineCss))

        /**
         * Draws [v]'s line starting at [x] (device px, unrounded), as GeckoView draws text at fractional x (Skia's
         * subpixel glyph positions, which Vitro's text asks for too: [dev.glassworks.engine.vitro.ui.CSS_TEXT_FLAGS]),
         * where the view itself stays on whole px and Android starts a centered line on a whole px. HA's narrow "+1"
         * drew its glyphs up to 0.86 device px off HA's, and one column more of ink in a two-glyph run read 11% light
         * on the weight gate (device run 2026-12-02, `s-calendar-base` at 150 px).
         */
        private fun textAt(v: TextView, x: Float) {
            val l = v.layout ?: return
            val drawn = v.left + v.totalPaddingLeft + l.getLineLeft(0)
            v.translationX = x - drawn
        }

        /** [v]'s line's width (device px, unrounded). */
        private fun textWidth(v: TextView): Float = v.layout?.getLineWidth(0) ?: v.paint.measureText(v.text.toString())

        /** How many of day [i]'s events its "+N" link counts: every one it doesn't show. */
        private fun hiddenCount(i: Int): Int {
            if (packedHidden[i] >= 0) return packedHidden[i]
            if (fits[i]) return 0
            val r = i / cols
            val c = i % cols
            return bars.count { it.row == r && c in it.from..it.to && it.level >= shownLevels[i] } +
                timed.count { it.row == r && it.col == c && it.level >= shownLevels[i] }
        }

        /** What day [i]'s events take, CSS px: its levels, then its dots. */
        private fun eventsCss(i: Int, levels: Int): Float {
            val dotN = dots.count { it.row == i / cols && it.col == i % cols }
            return levelTop(levels) + if (dotN > 0) DOT_HARNESS * dotN + DOT_LAST_EXTRA else 0f
        }

        /** How many levels day [i]'s bars and timed events use. */
        private fun levelsOf(i: Int): Int = maxOf(
            bars.filter { it.row == i / cols && i % cols in it.from..it.to }.maxOfOrNull { it.level + 1 } ?: 0,
            timed.filter { it.row == i / cols && it.col == i % cols }.maxOfOrNull { it.level + 1 } ?: 0,
        )

        /**
         * Week [r] as tall as its fullest day (its day top, its events, 1 px and its line; the last one's line is the box's),
         * and in a month at least the grid's width over FullCalendar's aspect ratio (1.35) shared by its weeks.
         */
        private fun autoRow(r: Int): Float {
            val full = (0 until cols).maxOf { c -> dayTop(r, days[r * cols + c] == today) + eventsCss(r * cols + c, levelsOf(r * cols + c)) } + 1f
            val line = lineCss
            val least = if (rows == 1) 0f else (measuredWidth / ctx.dp - 2f * line) / (1.35f * rows)
            return if (r == rows - 1) maxOf(full, least) + line else maxOf(full + line, least)
        }

        private fun autoCss(): Float = 2f * lineCss + headerCss + (0 until rows).sumOf { autoRow(it).toDouble() }.toFloat() - lineCss

        /** Which events show on each day, where, and the pieces each bar is cut into. */
        private fun placeEvents(colCss: Float) {
            // The desktop link has no 6 px over it: that padding is HA's narrow month's (ha-full-calendar.ts:1046-1048).
            val link = (if (narrow) NARROW_LINK else if (desktop) LINK - NARROW_LINK_PAD else LINK) + 2f * lineCss
            if (!autoHeight && cols > 1) {
                bars.forEach { it.runs.clear(); it.tops.clear() }
                dots.forEach { it.shown = false }
                timed.forEach { it.shown = false }
                // HA's narrow month sets a dot's harness 3 px tall and the last one on the page in its day 9 px
                // (ha-full-calendar.ts, the `:has(> .ha-fc-dot-event)` rules), and FullCalendar packs what it measures.
                // A week view's timed events are its second height: they're a little taller than its bars.
                val heights = if (stacked) CalendarWeekPacking.Heights((dayEventCss(true) + 1f).toDouble(), dot = (dayEventCss(false) + 1f).toDouble())
                    else CalendarWeekPacking.Heights((barCss + 1f).toDouble(), dot = DOT_HARNESS.toDouble(), lastDot = (DOT_HARNESS + DOT_LAST_EXTRA).toDouble())
                for (r in 0 until rows) {
                    // `computeFgDims`: the shortest day's `main` box, a pixel and the week's own line (the box's, in the last) short of it.
                    val room = rowHs[r] - (if (r == rows - 1) 0f else lineCss) - rowDayTops[r] - 1f + (if (desktop) 0f else 0.01f)
                    val items = bars.filter { it.row == r }.map { CalendarWeekPacking.Item<Any>(it, it.order, it.from, it.to, it.isStart, it.isEnd) } +
                        timed.filter { it.row == r }.map { CalendarWeekPacking.Item<Any>(it, it.order, it.col, it.col, true, true, isDot = stacked) } +
                        dots.filter { it.row == r }.map { CalendarWeekPacking.Item<Any>(it, it.order, it.col, it.col, true, true, isDot = true) }
                    CalendarWeekPacking.packWeek(cols, items, heights, room, link, strict = strict, { ref, run, top ->
                        if (ref is Bar) {
                            ref.runs += run
                            ref.tops += top
                        } else if (ref is Dot) {
                            ref.top = top
                            ref.shown = true
                        } else if (ref is Timed) {
                            ref.level = run[4]
                            ref.top = top
                            ref.shown = true
                        }
                    }) { c, shown, hidden, content ->
                        val i = r * cols + c
                        shownLevels[i] = shown
                        contentCss[i] = content
                        packedHidden[i] = hidden
                        fits[i] = hidden == 0
                    }
                }
            } else {
                packedHidden.fill(-1)
                for (i in 0 until cols * rows) {
                    val r = i / cols
                    val levels = levelsOf(i)
                    // `computeFgDims`: the shortest day's `main` box, a pixel and the week's own line (the box's, in the last) short of it.
                    val room = rowHs[r] - (if (r == rows - 1) 0f else lineCss) - rowDayTops[r] - 1f
                    // FullCalendar fits what it measures (buildPixelLimitedLayout, a7fc0962.js:1330): each event's harness.
                    fits[i] = autoHeight || eventsCss(i, levels) <= room + 0.01f
                    shownLevels[i] = if (fits[i]) levels else (0..levels).last { k -> levelTop(k) + link <= room + 0.01f || k == 0 }
                    contentCss[i] = levelTop(shownLevels[i])
                }
                // Rows as tall as their events: every dot shows, under its day's bars.
                dots.forEach { d ->
                    d.shown = true
                    d.top = contentCss[d.row * cols + d.col] + d.index * DOT_HARNESS
                }
                timed.forEach { t -> t.shown = t.level < shownLevels[t.row * cols + t.col] }
                bars.forEach { b -> CalendarWeekPacking.sliceBarRuns(b.from, b.to, b.isStart, b.isEnd, b.level, b.row * cols, shownLevels, b.runs) }
            }
            if (rows > 1 && !autoHeight) {
                // The last week's "+N" can end below its week. The scroller goes on to its end, as FullCalendar's does
                // (measured on Home Assistant's page, 20261125.7 at 320 x 320: 233 px to scroll for weeks of 212).
                val last = rows - 1
                val end = (0 until cols).filter { !fits[last * cols + it] }.maxOfOrNull { rowTops[last] + rowDayTops[last] + contentCss[last * cols + it] + link } ?: 0f
                if (end - windowCss > scrollMax + 0.5f) scrollMax = end - windowCss
                monthDrag?.let { scrollCss = it.coerceIn(0f, scrollMax) }
            }
            visibleEvents()
            val rtl = pageRtl(this)
            for (b in bars) {
                if (b.pieces.isEmpty()) continue
                CalendarWeekPacking.styleBarPieces(ctx, b.pieces, b.runs, colorOf(b.event.calendarId), b.event.tentative, rtl) { startCol ->
                    addDays(days[b.row * cols + startCol], 1, tz) <= today
                }
            }
        }

        /** Each week's top, height and day top, and the scroll, CSS px, for a grid [hCss] tall and [wCss] wide. */
        private fun layoutRows(hCss: Float, wCss: Float) {
            for (r in 0 until rows) rowDayTops[r] = (0 until cols).maxOf { c -> dayTop(r, days[r * cols + c] == today) }
            // A row holds its line at its bottom; the last one's is the box's own border. Lines are GeckoView's ([lineCss]).
            val line = lineCss
            val avail = hCss - 2f * line - headerCss + line
            // A week is never shorter than its day top, 1 px and its line: HA's 35.867 px weeks (5 + 25.2 + 4 + 1 + 0.667)
            // when the month doesn't fit, the first 30.867 and the last 35.2 (device run 2026-12-02).
            val mins = FloatArray(rows) { r -> if (autoHeight) autoRow(r) else rowDayTops[r] + 1f + line }
            // Equal shares, each at least its minimum (a share under one's minimum gives it its minimum).
            val y = CalendarWeekPacking.distributeWeekRows(mins, avail, line, rowTops, rowHs)
            // What scrolls, in Gecko's lines: the weeks less the last one's line, in the box less its two borders.
            val content = y - line
            val visible = hCss - 2f * line - headerCss
            val outcomes = scrollOutcomes(content, visible, wCss)
            val window = monthScrollHold?.takeIf { it in outcomes } ?: MonthScroll.settled(outcomes)
            windowCss = visible
            scrollMax = (content - visible).takeIf { it > 0.5f && rows > 1 && !autoHeight } ?: 0f
            scrollCss = monthDrag?.coerceIn(0f, scrollMax) ?: outcomes.getValue(window)
            monthScrollCss = scrollCss
            monthScrollOutcomes = outcomes
            monthScrollWindow = window
        }

        /**
         * Where FullCalendar can leave a grid of [content] px scrolled in a [visible] px window ([MonthScroll]), from the
         * windows HA's card passes through on its way there: its wide header's first ([CalendarHeader.wideHeightCss]),
         * and, where the weekday names end wide, the window under FullCalendar's narrow names (`HEADER_BOX` less
         * `NARROW_HEADER_BOX`). Read in GeckoView on the emulator (2026-12-02 and run 47303335908,
         * docs/research/vitro-device-parity.md): a titled month at 324 px stays at 3.17 (the wide window's limit) or
         * goes to 11.37 (the narrow window's), and at 672 px at 14.73 or 11.37.
         */
        private fun scrollOutcomes(content: Float, visible: Float, innerCss: Float): Map<MonthScroll.Window, Float> {
            // Weeks that fit: nothing scrolls, and the header isn't measured for it.
            if (content <= visible + 0.5f) return MonthScroll.outcomes(content, visible, null, null, null)
            val todayRow = (0 until rows).firstOrNull { r -> (0 until cols).any { c -> days[r * cols + c] == today } }
            val target = todayRow?.let { r -> rowTops[r].let { if (it > 0f) it + 1f else 0f } }
            // A desktop card's header is wide from its first layout on: no earlier window to end in.
            if (desktop) return MonthScroll.outcomes(content, visible, target, null, null)
            val bar = toolbar
            val wide = bar?.let { visible + it.heightCssAt(innerCss) - it.wideHeightCss(innerCss) }
            val names = if (narrow) null else visible + HEADER_BOX - NARROW_HEADER_BOX + (HEADER_LINE - NARROW_HEADER_LINE) * (nameScale - 1f)
            return MonthScroll.outcomes(content, visible, target, wide, names)
        }

        private fun scrollWeeks(px: Float) {
            scrollCss = px / ctx.dp
            monthDrag = scrollCss
            onLayout(false, left, top, right, bottom)
            invalidate()
            weeks.invalidate()
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val dp = ctx.dp
            val cell = cellCss(width)
            val cw = cell * dp
            val inset = lineCss * dp
            // What's in [weeks] is placed in the grid's coordinates, less the box's top (a whole px).
            val wy = weeksTop
            weeks.layout(0, wy, width, kotlin.math.max(wy, height))
            // A box with its [bottom] is that edge snapped too, not its height rounded: 33 or 34 px for 33.8, as GeckoView's.
            fun put(v: View, x: Float, y: Float, bottom: Float? = null) {
                val left = x.roundToInt()
                val top = y.roundToInt() - wy
                v.layout(left, top, left + v.measuredWidth, bottom?.let { it.roundToInt() - wy } ?: (top + v.measuredHeight))
            }
            val rtl = pageRtl(this)
            fun cellX(c: Int) = if (rtl) width - cellLeft(c, cell) - cw else cellLeft(c, cell)
            names.forEachIndexed { c, v ->
                // The 10 px names on their 10.91 px line (14.29 wide) under 2 px of padding, the baseline where GeckoView
                // snaps it, and centered in the day at its exact x: HA's narrow names' baselines sit 16.2 device px under
                // the box's border (device run 2026-12-02).
                val left = cellX(c).roundToInt()
                val y = moreLinkTop(v, shift + inset + 2f * dp, (if (narrow) NARROW_HEADER_LINE else HEADER_LINE) * nameScale * dp)
                v.layout(left, y, left + v.measuredWidth, y + v.measuredHeight)
                textAt(v, cellX(c) + (cw - textWidth(v)) / 2f)
            }
            val bodyTop = shift + inset + headerCss * dp - scrollCss * dp
            fun rowY(row: Int) = bodyTop + rowTops[row] * dp
            for (i in numbers.indices) {
                val c = i % cols
                val row = i / cols
                val n = numbers[i]
                val isToday = n.background != null
                // ha-fc-day-number, centered in the cell: the first week's at its top, the later weeks' 5 px down.
                val nw = if (isToday) 24f * dp else n.measuredWidth.toFloat()
                val top = rowY(row) + (if (row == 0) 0f else 5f) * dp
                if (isToday) {
                    // Today's 24 x 26 disc, its text on the disc's 26 px line, the baseline where GeckoView snaps it (25.5
                    // device px under the disc's top at 1.5x: HA's today at w324 has its baseline 33.0 under its week's top).
                    val left = (cellX(c) + (cw - nw) / 2f).roundToInt()
                    val y = moreLinkTop(n, top, 26f * dp) - wy
                    n.layout(left, y, left + n.measuredWidth, y + n.measuredHeight)
                } else {
                    // The others by their baseline, as GeckoView snaps it under the line's unrounded top (3 px of padding
                    // over a 1.6 line): HA's numbers 32.4 device px under their week's top at 1.5x (the device run's web
                    // probe, 2026-12-02), so a week a fraction of a px off a whole one doesn't take them a row with it.
                    val x = cellX(c) + (cw - textWidth(n)) / 2f
                    val left = x.roundToInt()
                    val y = moreLinkTop(n, top + 3f * dp, n.textSize * 1.6f, metrics) - wy
                    n.layout(left, y, left + n.measuredWidth, y + n.measuredHeight)
                    textAt(n, x)
                }
            }
            for (bar in bars) {
                bar.runs.forEachIndexed { k, run ->
                    val ltrLeft = cellLeft(run[0], cell) + (if (run[2] == 1) barMargin else 0f) * dp
                    val x = if (rtl) width - ltrLeft - barWidth(run, cell) * dp else ltrLeft
                    val y = rowY(bar.row) + (rowDayTops[bar.row] + if (stacked) bar.tops[k] else levelTop(run[4])) * dp
                    (bar.pieces[k] as? CalendarBar)?.lineTop = y - y.roundToInt() + (lineCss + 1f) * dp
                    put(bar.pieces[k], x, y, y + eventCss(true) * dp)
                }
            }
            for (d in dots) {
                if (!d.shown) continue
                // HA's narrow month: dots four to a 12 px line, the line centered in the day. Its CSS lifts each dot over the
                // ones before it in the line, 3 px each.
                val y = rowY(d.row) + (rowDayTops[d.row] + d.top - (d.index % 4) * DOT_HARNESS) * dp
                val dotN = dots.count { it.row == d.row && it.col == d.col && it.shown }
                val inLine = minOf(4, dotN - (d.index / 4) * 4)
                val slot = cw / 4f
                val x = cellX(d.col) + (cw - inLine * slot) / 2f + (d.index % 4 + 0.5f) * slot - 4f * dp
                put(requireNotNull(d.child), x, y + dp)
            }
            for (t in timed) if (t.shown) {
                val y = rowY(t.row) + (rowDayTops[t.row] + if (stacked) t.top else levelTop(t.level)) * dp
                val child = requireNotNull(t.child)
                if (rows == 1) child.exactTop = y - y.roundToInt()
                put(child, cellX(t.col) + timedMargin * dp, y)
            }
            moreLinks.forEachIndexed { i, link ->
                if (link == null || fits[i]) return@forEachIndexed
                val row = i / cols
                // The link's text under 6 px of HA's padding, the link's 1 px border and the theme's 1 px of padding
                // (`fc-classic-7A6`): centered in a cell-wide link when narrow, else at the start of one as wide as its
                // text, past its 2 px margin (`fc-classic-cKZ`), border and padding. Gecko draws the border a whole
                // device pixel wide (2/3 px at 1.5x).
                val border = kotlin.math.max(1f, kotlin.math.floor(dp))
                // From its start: [textAt] puts the text at its exact x (centered in the day when narrow).
                link.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                val x = if (narrow) cellX(i % cols) + 1f * dp else if (rtl) cellX(i % cols) + cw - 3f * dp - border - link.measuredWidth else cellX(i % cols) + 3f * dp + border
                val pad = if (desktop) 1f else 1f + NARROW_LINK_PAD
                val lineTop = rowY(row) + (rowDayTops[row] + contentCss[i] + pad) * dp + border
                val left = x.roundToInt()
                val lineHeight = (if (narrow) NARROW_LINK_LINE else LINK_LINE) * dp
                (link as? CalendarMoreLink)?.cssLineHeightPx = lineHeight
                val top = moreLinkTop(link, lineTop, lineHeight) - wy
                link.layout(left, top, left + link.measuredWidth, top + link.measuredHeight)
                // The text where HA's is, unrounded: centered in the day when narrow, else at the link's start.
                textAt(link, if (narrow) cellX(i % cols) + (cw - textWidth(link)) / 2f else x)
            }
            popover = CalendarMorePopover.syncWithGrid(popover, weeks, this, cells::visibleCellRect, rows > 1, days, fits) { i -> all.filter { overlaps(it, days[i], addDays(days[i], 1, tz)) } }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val dp = ctx.dp
            val cell = cellCss(width)
            val px = ctx.px(1f).coerceAtLeast(1).toFloat()
            // The lines inset by the box's border as GeckoView draws it ([lineCss]: one device px at 1.5x). The inset is
            // tuned on the device: check the next device run for a seam where a line meets the grid's edge or another
            // line before changing it.
            val inset = lineCss * dp
            val headerBottom = shift + lineCss * dp + headerCss * dp
            // The weekday row's fill, inside the box's border and under its line, its top corners on the border's inner
            // radius as the view's `overflow: clip` cuts it. Whole px, so its straight edges don't blend into the rows
            // next to them.
            val fl = inset.roundToInt().toFloat()
            val fr = width - fl
            val fb = headerBottom.roundToInt().toFloat()
            if (fb > px && fr > fl) {
                val r = if (panel == null) (4f * dp - px).coerceAtLeast(0f) else 0f
                headerRadii.fill(r, 0, 4)
                headerPath.rewind()
                headerPath.addRoundRect(fl, px, fr, fb, headerRadii, android.graphics.Path.Direction.CW)
                headerFills.forEach { canvas.drawPath(headerPath, it) }
            }
            // The header's bottom line, each week's, then the lines between days.
            canvas.drawRect(inset, headerBottom - px, width - inset, headerBottom, line)
            canvas.save()
            canvas.clipRect(0f, headerBottom, width.toFloat(), height.toFloat())
            val bodyTop = headerBottom - scrollCss * dp
            for (r in 0 until rows - 1) {
                val y = bodyTop + (rowTops[r] + rowHs[r]) * dp - px
                canvas.drawRect(inset, y, width - inset, y + px, line)
            }
            canvas.restore()
            val rtl = pageRtl(this)
            for (c in 1 until cols) {
                val x = if (rtl) width - cellLeft(c, cell) else cellLeft(c, cell) - px
                canvas.drawRect(x, inset, x + px, height - inset, line)
            }
        }
    }

    companion object {
        /**
         * [MonthGrid]'s day width, CSS px, for a grid [wPx] wide on a screen of [dp] px a CSS px with [cols] columns: the
         * box's two borders and the [cols] - 1 between the days are GeckoView's 1 px lines (whole device px,
         * [CardSurface.borderPx]: 0.667 CSS px at 1.5x). It is never negative: below about 8 CSS px (seven columns) the
         * borders alone fill the grid, and a negative width would pull the columns' lines closer instead of leaving the
         * days no room.
         */
        internal fun cellCss(wPx: Int, dp: Float, cols: Int): Float {
            val line = CardSurface.borderPx(1f, dp) / dp
            return ((wPx / dp - (cols + 1) * line) / cols).coerceAtLeast(0f)
        }

        /**
         * Where a "+N" link's view goes (its top, device px) for its line box starting at [lineTop] (device px,
         * unrounded) and [lineHeight] tall: GeckoView keeps the line's top unrounded, splits the leading evenly around
         * the font's rounded-out ascent and descent, and snaps only the baseline ([CssLineBoxSpan.geckoAbove]). 11 px
         * Roboto on the narrow 12 px line puts it 14.5 device px down at 1.5x. Rounding the top first, as the grid's
         * other views are placed, drew every narrow "+N" a device row under HA's where the top fell past a half pixel.
         * The day numbers are placed the same way (12 px on a 19.2 px line).
         */
        internal fun moreLinkTop(link: TextView, lineTop: Float, lineHeight: Float, metrics: Paint.FontMetrics? = null): Int {
            // A caller placing many views passes one [metrics] to fill, not one allocated per view.
            val fm = metrics?.also { link.paint.getFontMetrics(it) } ?: link.paint.fontMetrics
            val baseline = (lineTop + CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, link.textSize, lineHeight)).roundToInt()
            return baseline - link.baseline
        }

        const val MONTH = "dayGridMonth"
        internal const val WEEK = "dayGridWeek"
        const val DAY = "dayGridDay"
        const val LIST = "listWeek"
        private val VIEWS = setOf(MONTH, DAY, LIST)
        private const val MORE = "more"

        /** FullCalendar's `dayMicroWidth` and `dayNarrowWidth` (its default): a column's width in CSS px. */
        private const val MICRO_WIDTH = 60f
        private const val NARROW_WIDTH = 80f

        /**
         * The weekday names' row without its bottom line (its line and 2 px of padding over and under it), narrow and
         * wide, and the names' line (CSS px, HA's page). The row's line is GeckoView's ([MonthGrid.lineCss]): Chromium's
         * 1 px line made the row 15.91 and 19.28 px, half a device px more than HA's on the panel, which put every week
         * 0.54 device px under HA's.
         */
        private const val NARROW_HEADER_BOX = 14.91f
        private const val HEADER_BOX = 18.28f
        private const val NARROW_HEADER_LINE = 10.91f
        private const val HEADER_LINE = 14.29f

        /** [MonthGrid.numberCss] around a 12 px number. */
        private const val NUMBER = 25.2f

        /** A dot's harness and what the day's last one adds (HA's narrow month CSS), a bar narrow and wide, and the more link (CSS px). */
        private const val DOT_HARNESS = 3f
        private const val DOT_LAST_EXTRA = 6f
        private const val BAR = 23.19f

        /** A 12 px event's 1.6 line and the 1 px of padding over and under it. */
        private const val BAR_LINE = 21.2f

        /** The same for a narrow day's 11 px one. */
        private const val NARROW_BAR_LINE = 19.6f

        /** `hui-warning` over the calendar, CSS px as HA's page lays it out. */
        private const val WARNING = 56.167f

        /** A "+N" link without its two borders, whose lines are GeckoView's ([MonthGrid.lineCss]): 21.333 and 25.333 px with them at 1.5x (device run 2026-12-24). */
        private const val NARROW_LINK = 20f
        private const val LINK = 24f

        /** The 6 px over a "+N" link in HA's narrow month, which [LINK] and [NARROW_LINK] count (ha-full-calendar.ts:1046-1048). */
        private const val NARROW_LINK_PAD = 6f

        /** `hui-calendar-card`'s breakpoint: a card this wide (CSS px) or wider draws the calendar `narrow` false. */
        private const val DESKTOP_WIDTH = 870f

        /** The more link's line, CSS px: 12 narrow (11 px text), 16 wide (12 px). */
        private const val NARROW_LINK_LINE = 12f
        private const val LINK_LINE = 16f

        /** The calendar entities the card names: `entities` (strings or objects), else `entity`. */
        fun calendarIds(config: CardConfig, distinct: Boolean = true): List<String> {
            val fromList = config.entities().filter { it.isEntity }.map { it.entity }
            val all = fromList.ifEmpty { listOfNotNull(config.entity) }.filter { it.startsWith("calendar.") }
            return if (distinct) all.distinct() else all
        }

        fun parseEvents(arr: JSONArray?, calendarId: String, tz: TimeZone = HaLocale.timeZone()) = CalendarEvents.parse(arr, calendarId, tz)
        fun range(view: String, anchorMs: Long, tz: TimeZone, firstWeekday: Int = HaFormat.firstWeekdayIndex()) = CalendarDates.range(view, anchorMs, tz, firstWeekday)
        fun title(view: String, anchorMs: Long, tz: TimeZone) = CalendarDates.title(view, anchorMs, tz)
        internal fun overlaps(e: CalendarEvent, dayStart: Long, dayEnd: Long) = CalendarDates.overlaps(e, dayStart, dayEnd)
        internal fun hours(e: CalendarEvent, from: Long, to: Long, tz: TimeZone, sliced: Boolean = true) = CalendarDates.hours(e, from, to, tz, sliced)
        internal fun dayHeader(ms: Long, tz: TimeZone, short: Boolean = false, older: Boolean = false) = CalendarDates.dayHeader(ms, tz, short, older)
        internal fun timeText(ms: Long, tz: TimeZone) = CalendarDates.timeText(ms, tz)
    }
}

internal object CalendarCardSpec : CardSpec(
    type = "calendar",
    build = { CalendarCardView(ctx, card) },
    masonry = MasonrySize.Static { 12 },
    // hui-logbook-card's and hui-calendar-card's getGridOptions: 12 columns, 6 rows.
    gridDefaults = { HaGridSize(12, 6) },
    gridMinimums = { HaGridSize(4, 4) },
    fullHeight = true,
    heavy = { true },
    configError = {
        val e = raw.opt("entities")
        when {
            // `!config.entities?.length`: a list's length, a string's, anything else's undefined.
            (lengthOf(e) ?: 0) == 0 -> "Entities must be specified"
            e !is JSONArray -> "Entities need to be an array"
            else -> null
        }
    },
)
