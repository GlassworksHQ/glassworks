/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaFormat
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CssLineHeight
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.floor
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.HaGridSize

/** One calendar event: times in epoch ms, an all-day event from its first day's local midnight. */
data class CalendarEvent(
    val summary: String,
    val startMs: Long,
    val endMs: Long,
    val allDay: Boolean,
    val calendarId: String,
)

/**
 * Native HA `calendar` card, as HA 2026's `hui-calendar-card` and `ha-full-calendar` draw it: 6 grid rows, the
 * view's title with previous and next, a Today button and the month / day / list toggle, then FullCalendar's view
 * (`initial_view`, the month grid by default; the list is 7 days from the shown day). Events come from
 * `calendar/event/subscribe` over the shown range, as HA asks for them; each calendar takes its color from HA's
 * graph palette by its place among the calendars.
 */
class CalendarCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx) {
    private val ids: List<String> = calendarIds(config)
    private var view: String = config.raw.optString("initial_view", MONTH).takeIf { it in VIEWS } ?: MONTH
    /** A day inside the shown range: today, then wherever previous / next / Today take it. */
    private var anchor: Long = ctx.now()
    private val events = HashMap<String, List<CalendarEvent>>()
    private val unsubs = ArrayList<() -> Unit>()
    private var generation = 0

    private val titleView = label(24f, ctx.theme.primaryTextColor)
    /** ha-full-calendar's header as HA draws it on any card under 870 px (`narrow`). */
    private var toolbar: NarrowHeader? = null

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
    /** The card's own title line (`title`), the calendar's header and its controls, for the grid's exact top ([gridShift]). */
    private var titleLine: View? = null
    private lateinit var header: View
    private val toggles = ArrayList<Pair<String, FrameLayout>>()

    private val divider = ctx.theme.dividerColor
    private val accentText = theme("ha-color-on-primary-normal") ?: if (ctx.theme.dark) 0xFF37C8FD.toInt() else 0xFF006787.toInt()
    private val toggleFill = theme("ha-color-fill-primary-normal-resting") ?: if (ctx.theme.dark) 0xFF002E3E.toInt() else 0xFFDFF3FC.toInt()
    private val dimText = theme("disabled-text-color") ?: if (ctx.theme.dark) 0xFF6F6F6F.toInt() else 0xFFBDBDBD.toInt()

    /**
     * The weekday row's fill: HA's `.ha-fc-table-header` paints `--table-header-background-color` (`--input-fill-color`,
     * 5% white in dark, #f5f5f5 in light) over the card's color (`fullcalendar-theme.ts`, frontend 20261125.1).
     */
    private val tableHeader = theme("table-header-background-color") ?: if (ctx.theme.dark) 0x0DFFFFFF else 0xFFF5F5F5.toInt()

    init {
        // ha-card: `padding: 0 8px 8px`; ha-full-calendar's header `padding: 0 8px 8px` inside it.
        val col = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.px(8f), 0, ctx.px(8f), ctx.px(8f))
        }
        config.title?.let { t ->
            // `.header` (hui-calendar-card.ts:322-332): 24 px on `--ha-line-height-condensed` (1.2), 16 px over it and
            // 8 px before it, `white-space: nowrap` with no `overflow`, so a title wider than the card stays on one line
            // and ha-card's `overflow: hidden` cuts it at the card's edge, with no "…". Its baseline where GeckoView
            // snaps it (34.1 device px under the line's top at 1.5x, where the Blink-style split gave 33: a row high).
            val title = label(24f, ctx.theme.primaryTextColor).apply {
                text = t
                maxLines = 1
                setHorizontallyScrolling(true)
                lineBox(ctx, this, 24f, 1.2f, gecko = true)
            }
            val line = NoWrapLine(title).apply { setPaddingRelative(ctx.px(8f), ctx.px(16f), 0, 0) }
            titleLine = line
            col.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val header = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.px(8f), 0, ctx.px(8f), ctx.px(8f))
            // A narrow card's toggle group runs on past the header, to the card's edge, as HA's does.
            clipChildren = false
            clipToPadding = false
        }
        val today = label(14f, accentText, Inter.MEDIUM).apply {
            text = HaText.ui("ui.components.calendar.today")
            gravity = Gravity.CENTER
            setPadding(ctx.px(12f), 0, ctx.px(12f), 0)
            isClickable = true
            applyHaRipple(this, ctx.px(16f).toFloat(), ctx.theme.dark)
            setGuardedClickListener { anchor = ctx.now(); refresh() }
        }
        val group = LinearLayout(ctx.context).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(
            MONTH to ("mdi:view-module" to HaText.ui("ui.components.calendar.views.dayGridMonth")),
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
                group.addView(b, LinearLayout.LayoutParams(ctx.px(46f), ctx.px(32f)).apply { if (i > 0) marginStart = ctx.px(1f) })
            }
        val bar = NarrowHeader(titleView, iconButton("mdi:chevron-left", "Previous") { step(-1) },
            iconButton("mdi:chevron-right", "Next") { step(1) }, today, group)
        toolbar = bar
        header.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.clipChildren = false
        col.clipToPadding = false
        this.header = header
        col.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(col, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        refreshChrome()
        renderBody()
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Out of a grid, FullCalendar's own aspect ratio (1.35) sizes the view.
        val lp = body.layoutParams as LinearLayout.LayoutParams
        val grid = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        val h = if (grid) 0 else (MeasureSpec.getSize(widthMeasureSpec) / 1.35f).roundToInt()
        val w = if (grid) 1f else 0f
        if (lp.height != h || lp.weight != w) { lp.height = h; lp.weight = w }
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        subscribe()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    /** A cached view another one hides stays attached: it drops its subscriptions, and opens them again when shown. */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isAttachedToWindow) return
        if (isShown) subscribe() else stop()
    }

    private fun stop() {
        generation++
        unsubs.forEach { runCatching { it() } }
        unsubs.clear()
    }

    override fun onCardFailed() = stop()

    private fun refresh() {
        refreshChrome()
        renderBody()
        if (isAttachedToWindow) subscribe()
    }

    /** `calendar/event/subscribe` per calendar over the shown range, as `subscribeCalendarEvents` asks. */
    private fun subscribe() {
        stop()
        if (failure != null) return
        val gen = generation
        val (start, end) = range(view, anchor, HaLocale.timeZone())
        for (id in ids) {
            val msg = JSONObject().put("type", "calendar/event/subscribe").put("entity_id", id)
                .put("start", LogbookCardView.isoMillis(start)).put("end", LogbookCardView.isoMillis(end))
            unsubs += ctx.subscribeWs(msg, { ev ->
                val list = parseEvents(ev.optJSONArray("events"), id)
                ctx.main.post {
                    if (gen != generation) return@post
                    events[id] = list
                    renderBody()
                }
            }, { _ -> })
        }
    }

    private fun step(dir: Int) {
        // In the zone the calendar shows its days in, so Next and Previous move by its months and days.
        val c = Calendar.getInstance(HaLocale.timeZone()).apply { timeInMillis = anchor }
        when (view) {
            MONTH -> c.add(Calendar.MONTH, dir)
            DAY -> c.add(Calendar.DAY_OF_MONTH, dir)
            else -> c.add(Calendar.DAY_OF_MONTH, 7 * dir)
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
            lineBox(ctx, titleView, 24f, 1.2f, gecko = true)
        }
        toggles.forEachIndexed { i, (v, b) ->
            val on = v == view
            val r = ctx.px(16f).toFloat()
            b.background = GradientDrawable().apply {
                setColor(if (on) ctx.theme.primaryColor else toggleFill)
                cornerRadii = when (i) {
                    0 -> floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
                    toggles.size - 1 -> floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
                    else -> floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
                }
            }
            (b.getChildAt(0) as MdiIconView).setIcon(b.tag as String, if (on) Color.WHITE else accentText)
        }
    }

    /**
     * How far the month grid's exact top (device px) sits from where its view starts: what's above it laid out as HA's
     * page lays it out, unrounded (the card's title, 16 + 28.8 px; the header, [NarrowHeader.exactHeight] and its 8 px of
     * padding), less the whole px the views take. HA's grid starts 159.95 device px into the card at 324 px (Vitro's
     * view 160) and 258.65 at 150 px (Vitro's 259) (the device run's web probe, 2026-12-02). The header is measured at
     * the grid's [innerCss] width first, as [MonthGrid]'s scroll measures it, since the grid can be measured before it.
     */
    private fun gridShift(innerCss: Float): Float {
        val bar = toolbar ?: return 0f
        val dp = ctx.dp
        // The header at the grid's width first ([NarrowHeader.heightCssAt]), as the scroll reads it.
        bar.heightCssAt(innerCss)
        val line = titleLine
        val exact = (if (line != null) 16f * dp + 24f * 1.2f * dp * ctx.theme.fontScale else 0f) + bar.exactHeight + 8f * dp
        val whole = (line?.measuredHeight ?: 0) + header.paddingTop + bar.measuredHeight + header.paddingBottom
        return exact - whole
    }

    private fun allEvents(): List<CalendarEvent> = ids.flatMap { events[it].orEmpty() }

    private fun colorOf(calendarId: String): Int {
        // getCalendars: the calendars HA has, sorted, each its graph color by that place.
        val all = ctx.store.all().keys.filter { it.startsWith("calendar.") && ctx.store[it]?.state != "unavailable" }.sorted()
        val i = all.indexOf(calendarId).takeIf { it >= 0 } ?: ids.indexOf(calendarId).coerceAtLeast(0)
        return HaGraphColors.byIndex(ctx.theme, i)
    }

    private fun renderBody() {
        body.removeAllViews()
        val tz = HaLocale.timeZone()
        when (view) {
            LIST -> body.addView(listView(tz), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            else -> body.addView(MonthGrid(if (view == DAY) 1 else 7, if (view == DAY) 1 else 6, tz), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
    }

    // --------------------------------------------------------------------------------------------- list

    /**
     * FullCalendar's list (`listWeek`, 7 days): per day with events, a 39.8 px header (the weekday at 16 px on the
     * left, the date on the right, a line above), then 44 px rows: the time ("All-day"), the calendar's 10 px dot and
     * the summary, 14 px.
     */
    private fun listView(tz: TimeZone): View {
        val scroll = ScrollView(ctx.context).apply { isVerticalScrollBarEnabled = false }
        val col = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val (start, end) = range(LIST, anchor, tz)
        val all = sortEvents(allEvents())
        var day = start
        var any = false
        while (day < end) {
            val next = addDays(day, 1, tz)
            val todays = all.filter { overlaps(it, day, next) }
            if (todays.isNotEmpty()) {
                any = true
                col.addView(listHeader(day, tz), LinearLayout.LayoutParams(MATCH_PARENT, (39.8f * ctx.dp).roundToInt()))
                for (e in todays) col.addView(listRow(e, tz), LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(44f)))
            }
            day = next
        }
        if (!any) {
            return label(14f, ctx.theme.primaryTextColor).apply {
                text = FullCalendarLocale.of(HaLocale.current.language).noEvents
                gravity = Gravity.CENTER
            }
        }
        return scroll
    }

    private fun listHeader(day: Long, tz: TimeZone): View = FrameLayout(ctx.context).apply {
        setBackgroundColor(ctx.theme.cardBackgroundColor)
        addView(View(ctx.context).apply { setBackgroundColor(divider) }, FrameLayout.LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1), Gravity.TOP))
        addView(label(16f, ctx.theme.primaryTextColor).apply {
            text = HaFormat.formatDateWeekday(day)
            gravity = Gravity.CENTER_VERTICAL
        }, FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT, Gravity.START).apply { leftMargin = ctx.px(12f); topMargin = ctx.px(1f) })
        addView(label(16f, ctx.theme.primaryTextColor).apply {
            text = HaFormat.formatDate(day)
            gravity = Gravity.CENTER_VERTICAL
        }, FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT, Gravity.END).apply { rightMargin = ctx.px(12f); topMargin = ctx.px(1f) })
    }

    private fun listRow(e: CalendarEvent, tz: TimeZone): View = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.px(12f), 0, ctx.px(12f), 0)
        addView(label(14f, ctx.theme.primaryTextColor).apply {
            text = if (e.allDay) FullCalendarLocale.of(HaLocale.current.language).allDay else "${timeText(e.startMs, tz)} - ${timeText(e.endMs, tz)}"
            maxLines = 1
        }, LinearLayout.LayoutParams(ctx.px(114.5f), WRAP_CONTENT))
        addView(View(ctx.context).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(colorOf(e.calendarId)) }
        }, LinearLayout.LayoutParams(ctx.px(10f), ctx.px(10f)).apply { marginStart = ctx.px(12f); marginEnd = ctx.px(12f) })
        addView(label(14f, ctx.theme.primaryTextColor).apply {
            text = e.summary
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }

    // --------------------------------------------------------------------------------------------- month / day grid

    /**
     * One line of `white-space: nowrap` text: the [line] as wide as its text, from the padding's start, running on past
     * this box (and the card's edge, which cuts it) when it's wider.
     */
    private inner class NoWrapLine(private val line: TextView) : ViewGroup(ctx.context) {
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
            val left = if (layoutDirection == LAYOUT_DIRECTION_RTL) r - l - paddingRight - w else paddingLeft
            line.layout(left, paddingTop, left + w, paddingTop + line.measuredHeight)
        }
    }

    /**
     * `ha-full-calendar`'s header on a card under 870 px (`narrow`, ha-full-calendar.ts 297-353, styles 712-760): a
     * flex row of the title (`h1`, 24 px on 28.8 px lines, 16.08 px margins) and previous / next (two 32 px buttons a
     * space apart), then a wrapping row of Today (20 px after it) and the view toggle, each 5 px over what follows.
     * The title shrinks to the longest word and wraps; past that the buttons stack in their 32 px column and run on
     * past the card. A toggle that doesn't fit beside Today goes to a line of its own. Measured in HA's page at 150,
     * 324, 498 and 672 px.
     */
    private inner class NarrowHeader(
        private val title: TextView,
        private val prev: View,
        private val next: View,
        private val today: TextView,
        private val group: View,
    ) : ViewGroup(ctx.context) {
        private val dp = ctx.dp
        private val btn = ctx.px(32f)
        private var titleW = 0f
        private var buttonsX = 0f
        private var stacked = false
        private var wrapped = false
        private var controlsH = 0f

        /**
         * The header's height as HA's page lays it out, device px, unrounded: the title's row (its lines, 28.8 px each,
         * and the h1's margins, or the buttons when they're taller), then Today's row or two, 37 px each.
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
            val a = ((innerCss - 16f) * dp).roundToInt()
            if (a != measuredAt) {
                forceLayout()
                measure(MeasureSpec.makeMeasureSpec(a, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            }
            return heightCss
        }

        /** The title's line, device px: 24 px on `--ha-line-height-condensed` (1.2). */
        private val titleLine get() = 24f * 1.2f * dp * ctx.theme.fontScale

        /**
         * How many lines the title wraps to at its last measure, read from its measured height (whole lines of [titleLine],
         * [lineBox]'s): its `layout` can be one from an earlier width, as `View.measure` takes a spec it saw before from
         * its cache without laying the text out again ("November 2026" read as one line in a 166 px title, two lines
         * tall).
         */
        private fun titleLines(): Int = (title.measuredHeight / titleLine).roundToInt().coerceAtLeast(1)

        init {
            listOf(title, prev, next, today, group).forEach { addView(it) }
            clipChildren = false
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val a = MeasureSpec.getSize(widthMeasureSpec).toFloat()
            val text = title.text.toString()
            val maxContent = title.paint.measureText(text)
            val minContent = text.split(' ').maxOfOrNull { title.paint.measureText(it) } ?: 0f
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
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            title.measure(MeasureSpec.makeMeasureSpec(kotlin.math.ceil(tw).toInt(), MeasureSpec.EXACTLY), unspecified)
            val b = MeasureSpec.makeMeasureSpec(btn, MeasureSpec.EXACTLY)
            prev.measure(b, b)
            next.measure(b, b)
            today.measure(unspecified, b)
            group.measure(unspecified, b)
            // The title's lines as GeckoView stacks them, 28.8 px each, unrounded; the buttons 32 px (64 stacked).
            val titleH = titleLines() * titleLine
            controlsH = kotlin.math.max(titleH + 2 * H1_MARGIN * dp, (if (stacked) 2 * 32f else 32f) * dp)
            wrapped = today.measuredWidth + 20f * dp + group.measuredWidth > a
            val rowH = 37f * dp
            exactHeight = controlsH + (if (wrapped) 2 * rowH else rowH)
            measuredAt = MeasureSpec.getSize(widthMeasureSpec)
            setMeasuredDimension(a.toInt(), exactHeight.roundToInt())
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
            return lines * 28.8f + 2 * H1_MARGIN + 8f
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            fun place(v: View, x: Float, y: Float) {
                val left = (if (rtl) w - x - v.measuredWidth else x).roundToInt()
                val top = y.roundToInt()
                v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
            }
            // The title's first line at its exact top (the h1's margin, when the title is the row's tallest): its baseline
            // goes where GeckoView snaps it ([lineBox]'s `gecko`).
            place(title, 0f, (controlsH - titleLines() * titleLine) / 2f)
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
    }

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
     * (HA's narrow month hides their text and centers them). A day shows all of its events when they fit in its row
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
    private inner class MonthGrid(private val cols: Int, private val rows: Int, private val tz: TimeZone) : ViewGroup(ctx.context) {
        private val line = Paint().apply { color = divider }

        /**
         * The weekday row's fill ([tableHeader]), under its names and lines. HA's page fills it in every calendar case
         * (luma 39 to 40 against the card's 28 in the dark theme, device run 2026-12-02), and Vitro's row was the card's
         * own color.
         */
        private val headerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tableHeader }
        private val headerPath = android.graphics.Path()

        /** [headerPath]'s corner radii: the top two on the border's inner radius, the bottom two square. Filled in [onDraw]. */
        private val headerRadii = FloatArray(8)

        /** [onLayout]'s one set of font metrics, filled again for each day number ([moreLinkTop]) instead of one per number. */
        private val metrics = Paint.FontMetrics()
        private val start = range(if (cols == 1) DAY else MONTH, anchor, tz).first
        private val month = Calendar.getInstance(tz).apply { timeInMillis = anchor }.get(Calendar.MONTH)
        private val today = startOfDay(ctx.now(), tz)
        private val names = ArrayList<TextView>()
        private val numbers = ArrayList<TextView>()
        private val days = ArrayList<Long>()
        private val moreLinks = ArrayList<TextView?>()

        /** A bar's part in one week: its columns, whether the event starts and ends there, its level, its pieces. */
        private inner class Bar(val event: CalendarEvent, val row: Int, val from: Int, val to: Int, val isStart: Boolean, val isEnd: Boolean) {
            var level = 0
            val pieces = ArrayList<TextView>()
            /** Each shown piece's columns, start and end (rounded) flags, as the last measure found. */
            val runs = ArrayList<IntArray>()
        }

        /** A dot: its week, column and place among the day's dots. */
        private inner class Dot(val event: CalendarEvent, val row: Int, val col: Int, val view: View) {
            var index = 0
            var shown = false
        }

        private val bars = ArrayList<Bar>()
        private val dots = ArrayList<Dot>()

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
        private val weeks = object : ViewGroup(ctx.context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
                setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))

            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit
        }

        /** Where [weeks] starts in the grid (device px): the weekday row's bottom, where GeckoView snaps the scroller's clip. */
        private val weeksTop get() = (shift + (lineCss + headerCss) * ctx.dp).roundToInt()

        /** Per day: how many bar levels show (all when [fits]), and whether everything fits. */
        private val shownLevels = IntArray(cols * rows)
        private val fits = BooleanArray(cols * rows)

        init {
            setWillNotDraw(false)
            background = GradientDrawable().apply {
                setColor(ctx.theme.cardBackgroundColor)
                setStroke(ctx.px(1f).coerceAtLeast(1), divider)
                cornerRadius = 4f * ctx.dp
            }
            for (c in 0 until cols) {
                names += label(10f, ctx.theme.primaryTextColor, 700).apply {
                    isAllCaps = true
                    // Centered at its exact x by [textAt], from the view's start.
                    gravity = Gravity.START or Gravity.TOP
                }.also { addView(it) }
            }
            addView(weeks)
            for (i in 0 until cols * rows) {
                val day = addDays(start, i, tz)
                days += day
                val inMonth = cols == 1 || Calendar.getInstance(tz).apply { timeInMillis = day }.get(Calendar.MONTH) == month
                val isToday = day == today
                numbers += label(12f, if (isToday) Color.WHITE else if (inMonth) ctx.theme.primaryTextColor else dimText).apply {
                    text = Calendar.getInstance(tz).apply { timeInMillis = day }.get(Calendar.DAY_OF_MONTH).toString()
                    // Today's centered on its disc; the others are placed at their exact x by [textAt], from the start.
                    gravity = if (isToday) Gravity.CENTER else Gravity.START or Gravity.CENTER_VERTICAL
                    if (isToday) background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ctx.theme.primaryColor) }
                }
            }
            // HA's narrow month: the bars first, then the dots (narrowMonthEventOrder), each by FullCalendar's order.
            val all = sortEvents(allEvents()).sortedBy { if (isDot(it)) 1 else 0 }
            for (r in 0 until rows) {
                val rowStart = days[r * cols]
                val rowEnd = addDays(days[r * cols + cols - 1], 1, tz)
                // Strict order: an event goes under everything before it on its days.
                val top = IntArray(cols)
                val dotCount = IntArray(cols)
                for (e in all) {
                    if (!overlaps(e, rowStart, rowEnd)) continue
                    val cs = (0 until cols).filter { c -> overlaps(e, days[r * cols + c], addDays(days[r * cols + c], 1, tz)) }
                    if (cs.isEmpty()) continue
                    if (isDot(e)) {
                        val c = cs.first()
                        val past = addDays(days[r * cols + c], 1, tz) <= today
                        val v = dotView(e).also { if (past) it.alpha = 0.5f }
                        dots += Dot(e, r, c, v).apply { index = dotCount[c]++ }
                    } else {
                        val bar = Bar(e, r, cs.first(), cs.last(), e.startMs >= rowStart, e.endMs <= rowEnd)
                        bar.level = cs.maxOf { top[it] }
                        cs.forEach { top[it] = bar.level + 1 }
                        // At most one piece every other day in a week.
                        repeat((cs.size + 1) / 2) { bar.pieces += barView(e) }
                        bars += bar
                    }
                }
            }
            for (i in 0 until cols * rows) {
                val day = days[i]
                val next = addDays(day, 1, tz)
                val any = bars.any { it.row == i / cols && i % cols in it.from..it.to } || dots.any { it.row == i / cols && it.col == i % cols }
                moreLinks += if (!any) null else label(11f, ctx.theme.primaryTextColor, link = true).apply {
                    tag = MORE
                    maxLines = 1
                    includeFontPadding = false
                    if (next <= today) alpha = 0.5f
                    isClickable = true
                    setGuardedClickListener { anchor = day; view = DAY; refresh() }
                }
            }
            // HA's page paints the weeks in order, each day's number, events and "+N" link (FullCalendar's DOM), so a
            // week's number draws over a link that overflows from the week above: HA's December "3" dims the "e" of
            // "+2 more" over it, where Vitro drew every number first and every link last, and the "3" read 24% light
            // (`s-calendar-title-living-room` at 672 px, device run 2026-12-02).
            for (r in 0 until rows) {
                for (c in 0 until cols) weeks.addView(numbers[r * cols + c])
                bars.filter { it.row == r }.forEach { b -> b.pieces.forEach { weeks.addView(it) } }
                dots.filter { it.row == r }.forEach { weeks.addView(it.view) }
                for (c in 0 until cols) moreLinks[r * cols + c]?.let { weeks.addView(it) }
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
        private fun barView(e: CalendarEvent): TextView = label(12f, contrast(colorOf(e.calendarId)), clip = true).apply {
            text = e.summary
            maxLines = 1
            setHorizontallyScrolling(true)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            contentDescription = e.summary
        }

        /** `.ha-fc-dot`: an 8 px disc in the calendar's color (`--fc-classic-small-dot-width`). */
        private fun dotView(e: CalendarEvent): View = View(ctx.context).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(colorOf(e.calendarId)) }
            contentDescription = e.summary
        }

        private val barCss get() = if (narrow) NARROW_BAR else BAR

        /** The day top's height (the number's box and its padding), CSS px: 5 px less in the first week. */
        private fun dayTop(row: Int, isToday: Boolean) = (if (row == 0) 0f else 5f) + (if (isToday) 26f else NUMBER) + 4f

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            setMeasuredDimension(w, h)
            val dp = ctx.dp
            val colCss = (w / dp - 2f) / cols
            micro = colCss <= MICRO_WIDTH
            narrow = micro || colCss <= NARROW_WIDTH
            headerCss = (if (narrow) NARROW_HEADER_BOX else HEADER_BOX) + lineCss
            shift = gridShift(w / dp)
            if (namesMicro != micro) {
                namesMicro = micro
                names.forEachIndexed { c, v ->
                    val day = addDays(start, c, tz)
                    v.text = when {
                        cols == 1 -> HaFormat.formatDateWeekday(day)
                        micro -> HaIntl.of(HaLocale.current.language).dateFormat("weekdayNarrow")?.format(day, tz) ?: HaFormat.formatDateWeekdayShort(day).take(1)
                        else -> HaFormat.formatDateWeekdayShort(day)
                    }
                }
            }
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
                if (n.background != null) n.measure(exact(24f), exact(26f)) else n.measure(any, exact(NUMBER))
            }
            dots.forEach { it.view.measure(exact(8f), exact(8f)) }
            val textSize = ctx.scaledSp(if (narrow) 11f else 12f)
            for (b in bars) {
                b.pieces.forEachIndexed { k, p ->
                    if (p.textSize != textSize) {
                        p.textSize = textSize
                        p.cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, textSize)
                    }
                    val run = b.runs.getOrNull(k) ?: return@forEachIndexed
                    // The title on the bar's line, past a rounded start's 1 px border (`border-inline-start`, the classic
                    // theme's) and the title's 1 px of padding (`padding-inline: 1px`), and clipped inside a rounded end's
                    // border (the title hides what overflows its padding box). Gecko draws a 1 px border a whole device
                    // pixel wide (1 at 1.5x), so the text starts 2.5 device px in there, not 3.
                    val border = kotlin.math.max(1f, kotlin.math.floor(dp))
                    // The box's edges where GeckoView snaps them, and the title on HA's x rounded once (where the box and
                    // its padding rounded on their own put it half a px left, and a 62 px bar showed "Boiler se" where
                    // HA's clip shows "Boiler s": `calendar-month-bars` at 324 px).
                    val left = cellLeft(run[0], cell) + (if (run[2] == 1) barMargin else 0f) * dp
                    val right = left + barWidth(run, cell) * dp
                    val textX = left + (if (run[2] == 1) border else 0f) + dp
                    p.setPadding(textX.roundToInt() - left.roundToInt(), 0, if (run[3] == 1) border.toInt() else 0, 0)
                    p.measure(MeasureSpec.makeMeasureSpec(right.roundToInt() - left.roundToInt(), MeasureSpec.EXACTLY), exact(barCss))
                }
            }
            moreLinks.forEachIndexed { i, m ->
                m ?: return@forEachIndexed
                val text = if (micro) "+${hiddenCount(i)}" else "+${hiddenCount(i)} more"
                if (m.text.toString() != text) m.text = text
                // The link's text: 11 px on a 12 px line narrow, 12 on 16 wide (the classic theme's xxs and small text).
                m.textSize = textSize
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
            val drawn = v.left + v.totalPaddingLeft + minOf(l.getPrimaryHorizontal(0), l.getPrimaryHorizontal(v.text.length))
            v.translationX = x - drawn
        }

        /** [v]'s line's width (device px, unrounded). */
        private fun textWidth(v: TextView): Float = v.layout?.getLineWidth(0) ?: v.paint.measureText(v.text.toString())

        /** How many of day [i]'s events its "+N" link counts: every one it doesn't show. */
        private fun hiddenCount(i: Int): Int {
            val r = i / cols
            val c = i % cols
            val dayBars = bars.filter { it.row == r && c in it.from..it.to }
            val dayDots = dots.count { it.row == r && it.col == c }
            if (fits[i]) return 0
            return dayBars.count { it.level >= shownLevels[i] } + dayDots
        }

        /** Which bar levels and dots show on each day, and the pieces each bar is cut into. */
        private fun placeEvents(colCss: Float) {
            for (i in 0 until cols * rows) {
                val r = i / cols
                val c = i % cols
                val levels = bars.filter { it.row == r && c in it.from..it.to }.maxOfOrNull { it.level + 1 } ?: 0
                val dotN = dots.count { it.row == r && it.col == c }
                val room = rowHs[r] - rowDayTops[r] - 1f
                // FullCalendar fits what it measures (buildPixelLimitedLayout, a7fc0962.js:1330): each event's harness.
                // HA's narrow month sets a dot's harness 3 px tall and the day's last one 9 px (ha-full-calendar.ts, the
                // `:has(> .ha-fc-dot-event)` rules), so a day's dots take 3 px each and 6 more, however they wrap.
                val need = levels * (barCss + 1f) + (if (dotN > 0) DOT_HARNESS * dotN + DOT_LAST_EXTRA else 0f)
                fits[i] = need <= room + 0.01f
                val link = if (narrow) NARROW_LINK else LINK
                shownLevels[i] = if (fits[i]) levels else (0..levels).last { k -> k * (barCss + 1f) + link <= room + 0.01f || k == 0 }
            }
            dots.forEach { d -> d.shown = fits[d.row * cols + d.col] }
            for (b in bars) {
                b.runs.clear()
                var c = b.from
                while (c <= b.to) {
                    if (b.level >= shownLevels[b.row * cols + c]) { c++; continue }
                    val from = c
                    while (c + 1 <= b.to && b.level < shownLevels[b.row * cols + c + 1]) c++
                    b.runs += intArrayOf(from, c, if (from == b.from && b.isStart) 1 else 0, if (c == b.to && b.isEnd) 1 else 0)
                    c++
                }
                b.pieces.forEachIndexed { k, p -> p.visibility = if (k < b.runs.size) VISIBLE else GONE }
                b.pieces.forEachIndexed { k, p ->
                    val run = b.runs.getOrNull(k) ?: return@forEachIndexed
                    val r = ctx.dp * 4f
                    val left = if (run[2] == 1) r else 0f
                    val right = if (run[3] == 1) r else 0f
                    p.background = GradientDrawable().apply {
                        cornerRadii = floatArrayOf(left, left, right, right, right, right, left, left)
                        setColor(colorOf(b.event.calendarId))
                    }
                    // `.ha-fc-day-past .ha-fc-event`: a piece that starts on a past day.
                    p.alpha = if (addDays(days[b.row * cols + run[0]], 1, tz) <= today) 0.5f else 1f
                }
            }
            for (d in dots) d.view.visibility = if (d.shown) VISIBLE else GONE
            for (i in moreLinks.indices) moreLinks[i]?.visibility = if (fits[i]) GONE else VISIBLE
        }

        /** Each week's top, height and day top, and the scroll, CSS px, for a grid [hCss] tall and [wCss] wide. */
        private fun layoutRows(hCss: Float, wCss: Float) {
            for (r in 0 until rows) rowDayTops[r] = (0 until cols).maxOf { c -> dayTop(r, days[r * cols + c] == today) }
            // A row holds its line at its bottom; the last one's is the box's own border. Lines are GeckoView's ([lineCss]).
            val line = lineCss
            val avail = hCss - 2f * line - headerCss + line
            // A week is never shorter than its day top, 1 px and its line: HA's 35.867 px weeks (5 + 25.2 + 4 + 1 + 0.667)
            // when the month doesn't fit, the first 30.867 and the last 35.2 (device run 2026-12-02).
            val mins = FloatArray(rows) { r -> rowDayTops[r] + 1f + line }
            // Equal shares, each at least its minimum (a share under one's minimum gives it its minimum).
            val fixed = BooleanArray(rows)
            val ext = FloatArray(rows)
            while (true) {
                val free = (0 until rows).filter { !fixed[it] }
                if (free.isEmpty()) break
                val share = (avail - (0 until rows).filter { fixed[it] }.sumOf { mins[it].toDouble() }.toFloat()) / free.size
                val over = free.filter { mins[it] > share }
                if (over.isEmpty()) { free.forEach { ext[it] = share }; break }
                over.forEach { fixed[it] = true }
            }
            for (r in 0 until rows) if (fixed[r]) ext[r] = mins[r]
            var y = 0f
            for (r in 0 until rows) {
                rowTops[r] = y
                rowHs[r] = if (r == rows - 1) ext[r] - line else ext[r]
                y += ext[r]
            }
            // What scrolls, in Gecko's lines: the weeks less the last one's line, in the box less its two borders.
            val content = y - line
            val visible = hCss - 2f * line - headerCss
            val outcomes = scrollOutcomes(content, visible, wCss)
            val window = monthScrollHold?.takeIf { it in outcomes } ?: MonthScroll.settled(outcomes)
            scrollCss = outcomes.getValue(window)
            monthScrollCss = scrollCss
            monthScrollOutcomes = outcomes
            monthScrollWindow = window
        }

        /**
         * Where FullCalendar can leave a grid of [content] px scrolled in a [visible] px window ([MonthScroll]), from the
         * windows HA's card passes through on its way there: its wide header's first ([NarrowHeader.wideHeightCss]),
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
            val bar = toolbar
            val wide = bar?.let { visible + it.heightCssAt(innerCss) - it.wideHeightCss(innerCss) }
            val names = if (narrow) null else visible + HEADER_BOX - NARROW_HEADER_BOX
            return MonthScroll.outcomes(content, visible, target, wide, names)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val dp = ctx.dp
            val cell = cellCss(width)
            val cw = cell * dp
            val inset = lineCss * dp
            // What's in [weeks] is placed in the grid's coordinates, less the box's top (a whole px).
            val wy = weeksTop
            weeks.layout(0, wy, width, kotlin.math.max(wy, height))
            fun put(v: View, x: Float, y: Float) {
                val left = x.roundToInt()
                val top = y.roundToInt() - wy
                v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
            }
            names.forEachIndexed { c, v ->
                // The 10 px names on their 10.91 px line (14.29 wide) under 2 px of padding, the baseline where GeckoView
                // snaps it, and centered in the day at its exact x: HA's narrow names' baselines sit 16.2 device px under
                // the box's border (device run 2026-12-02).
                val left = cellLeft(c, cell).roundToInt()
                val y = moreLinkTop(v, shift + inset + 2f * dp, (if (narrow) NARROW_HEADER_LINE else HEADER_LINE) * dp)
                v.layout(left, y, left + v.measuredWidth, y + v.measuredHeight)
                textAt(v, cellLeft(c, cell) + (cw - textWidth(v)) / 2f)
            }
            val bodyTop = shift + inset + headerCss * dp - scrollCss * dp
            fun rowY(row: Int) = bodyTop + rowTops[row] * dp
            fun cellX(c: Int) = cellLeft(c, cell)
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
            val m = if (narrow) 1f else 2f
            for (bar in bars) {
                bar.runs.forEachIndexed { k, run ->
                    val x = cellX(run[0]) + (if (run[2] == 1) m else 0f) * dp
                    put(bar.pieces[k], x, rowY(bar.row) + (rowDayTops[bar.row] + bar.level * (barCss + 1f)) * dp)
                }
            }
            for (d in dots) {
                if (!d.shown) continue
                val levels = bars.filter { it.row == d.row && d.col in it.from..it.to }.maxOfOrNull { it.level + 1 } ?: 0
                val y = rowY(d.row) + (rowDayTops[d.row] + levels * (barCss + 1f)) * dp
                // HA's narrow month: dots four to a 12 px line, the line centered in the day.
                val dotN = dots.count { it.row == d.row && it.col == d.col }
                val inLine = minOf(4, dotN - (d.index / 4) * 4)
                val slot = cw / 4f
                val x = cellX(d.col) + (cw - inLine * slot) / 2f + (d.index % 4 + 0.5f) * slot - 4f * dp
                put(d.view, x, y + (1f + (d.index / 4) * 12f) * dp)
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
                val x = if (narrow) cellX(i % cols) + 1f * dp else cellX(i % cols) + 3f * dp + border
                val lineTop = rowY(row) + (rowDayTops[row] + shownLevels[i] * (barCss + 1f) + 7f) * dp + border
                val left = x.roundToInt()
                val lineHeight = (if (narrow) NARROW_LINK_LINE else LINK_LINE) * dp
                (link as? MoreLink)?.cssLineHeightPx = lineHeight
                val top = moreLinkTop(link, lineTop, lineHeight) - wy
                link.layout(left, top, left + link.measuredWidth, top + link.measuredHeight)
                // The text where HA's is, unrounded: centered in the day when narrow, else at the link's start.
                textAt(link, if (narrow) cellX(i % cols) + (cw - textWidth(link)) / 2f else x)
            }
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
                val r = (4f * dp - px).coerceAtLeast(0f)
                headerRadii.fill(r, 0, 4)
                headerPath.rewind()
                headerPath.addRoundRect(fl, px, fr, fb, headerRadii, android.graphics.Path.Direction.CW)
                canvas.drawPath(headerPath, headerFill)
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
            for (c in 1 until cols) {
                val x = cellLeft(c, cell) - px
                canvas.drawRect(x, inset, x + px, height - inset, line)
            }
        }
    }

    // --------------------------------------------------------------------------------------------- helpers

    private fun label(sp: Float, color: Int, weight: Int = Inter.REGULAR, clip: Boolean = false, link: Boolean = false): TextView =
        (if (clip) GeckoCutText(ctx.context).apply { this.clip = true } else if (link) MoreLink(ctx.context) else TextView(ctx.context)).apply {
        val scaled = ctx.scaledSp(sp)
        textSize = scaled
        setTextColor(color)
        cssTypeface = VitroFonts.typeface(ctx.context, weight, scaled)
        includeFontPadding = false
    }

    private fun iconButton(icon: String, description: String, onClick: () -> Unit): FrameLayout = FrameLayout(ctx.context).apply {
        isClickable = true
        contentDescription = description
        addView(MdiIconView(ctx.context).apply { setIcon(icon, ctx.theme.primaryTextColor) }, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        applyHaRipple(this, ctx.px(16f).toFloat(), ctx.theme.dark)
        setGuardedClickListener { onClick() }
    }

    private fun theme(name: String): Int? = ThemeResolver.parseColor(ctx.theme.vars[name])

    private fun contrast(bg: Int): Int = if (HaGraphColors.luminosity(bg) > 0.179) Color.BLACK else Color.WHITE

    /** A "+N" link: drawn by its baseline on the CSS line [moreLinkTop] places it on, which it tells the device run's dump. */
    private class MoreLink(context: android.content.Context) : TextView(context), CssLineHeight {
        override var cssLineHeightPx = 0f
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

        /** A day number's box: 3 px of padding around a 19.2 px line (HA's weeks that don't fit are 5 + 25.2 + 4 + 1.667). */
        private const val NUMBER = 25.2f

        /** A dot's harness and what the day's last one adds (HA's narrow month CSS), a bar narrow and wide, and the more link (CSS px). */
        private const val DOT_HARNESS = 3f
        private const val DOT_LAST_EXTRA = 6f
        private const val NARROW_BAR = 21.59f
        private const val BAR = 23.19f
        private const val NARROW_LINK = 22f
        private const val LINK = 26f

        /** The more link's line, CSS px: 12 narrow (11 px text), 16 wide (12 px). */
        private const val NARROW_LINK_LINE = 12f
        private const val LINK_LINE = 16f

        /**
         * The header's h1 margin (0.67em of 24 px, 16.08, which Gecko keeps in its 1/60 px app units: 965) and the space
         * between previous and next (CSS px). HA's title line starts 24.125 device px under the header's top at 1.5x.
         */
        private const val H1_MARGIN = 965f / 60f

        /** The wide header's view toggles (`ha-button-toggle-group`, three buttons), measured in GeckoView. */
        private const val WIDE_GROUP = 138f
        private const val BUTTON_SPACE = 3.47f
        private val DATE_ONLY = Regex("""^\d{4}-\d{2}-\d{2}$""")

        /** The calendar entities the card names: `entities` (strings or objects), else `entity`. */
        fun calendarIds(config: CardConfig): List<String> {
            val fromList = config.entities().filter { it.isEntity }.map { it.entity }
            return fromList.ifEmpty { listOfNotNull(config.entity) }.filter { it.startsWith("calendar.") }.distinct()
        }

        /**
         * A subscription event's (or the REST answer's) events: `start` / `end` as strings, or `{dateTime}` /
         * `{date}`. A date is all day, from that day's local midnight.
         */
        fun parseEvents(arr: JSONArray?, calendarId: String, tz: TimeZone = HaLocale.timeZone()): List<CalendarEvent> {
            if (arr == null) return emptyList()
            val out = ArrayList<CalendarEvent>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val (start, allDay) = parseWhen(o.opt("start"), tz) ?: continue
                val end = parseWhen(o.opt("end"), tz)?.first ?: start
                out += CalendarEvent(o.optString("summary", "").ifEmpty { "Untitled" }, start, end, allDay, calendarId)
            }
            return out
        }

        private fun parseWhen(v: Any?, tz: TimeZone): Pair<Long, Boolean>? {
            val text = when (v) {
                is JSONObject -> v.optString("dateTime", "").ifEmpty { v.optString("date", "") }
                is String -> v
                else -> ""
            }.trim()
            if (text.isEmpty()) return null
            if (DATE_ONLY.matches(text)) {
                val parts = text.split('-').map { it.toInt() }
                return Calendar.getInstance(tz).apply { clear(); set(parts[0], parts[1] - 1, parts[2]) }.timeInMillis to true
            }
            val sec = dev.glassworks.engine.vitro.data.EntityStore.parseTimestamp(text)
            return if (sec > 0) (sec * 1000).toLong() to false else null
        }

        /**
         * The range a view shows (and asks HA for): the month grid's 6 weeks from the user's first weekday (HA's
         * `firstDay: firstWeekdayIndex`) on or before the 1st, a day, or the list's 7 days from the shown day; midnights
         * in the zone HA's calendar uses.
         */
        fun range(view: String, anchorMs: Long, tz: TimeZone, firstWeekday: Int = HaFormat.firstWeekdayIndex()): Pair<Long, Long> {
            val day = startOfDay(anchorMs, tz)
            return when (view) {
                MONTH -> {
                    val c = Calendar.getInstance(tz).apply { timeInMillis = day; set(Calendar.DAY_OF_MONTH, 1) }
                    val back = (c.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY - firstWeekday + 14) % 7
                    val start = addDays(c.timeInMillis, -back, tz)
                    start to addDays(start, 42, tz)
                }
                DAY -> day to addDays(day, 1, tz)
                else -> day to addDays(day, 7, tz)
            }
        }

        /**
         * FullCalendar's title in the user's language: "November 2026" (`{month: "long", year: "numeric"}`), "November
         * 24, 2026", or the list's range of `{year, month: "short", day}` dates, which drops what both ends share ("Nov 24 – 30,
         * 2026"). Close to `Intl`'s ranges, not exact: a language that writes the day first loses its day's own mark on
         * the start ("24 – 30. Nov. 2026" where Intl writes "24.–30. Nov. 2026"). FullCalendar's own words
         * ("All-day", "No events to display") come from its locales, as HA's do ([FullCalendarLocale]).
         */
        fun title(view: String, anchorMs: Long, tz: TimeZone): String {
            val (start, end) = range(view, anchorMs, tz)
            val locale = HaLocale.current
            return when (view) {
                MONTH -> zoned(HaIntl.of(locale.language).dateFormat("monthYear"), anchorMs, tz)
                DAY -> zoned(HaIntl.of(locale.language).dateFormat("date"), start, tz)
                else -> {
                    val t = HaIntl.of(locale.language).dateFormat("dateShort") ?: HaIntl.of("en").dateFormat("dateShort")!!
                    val last = addDays(end, -1, tz)
                    val a = Calendar.getInstance(tz).apply { timeInMillis = start }
                    val b = Calendar.getInstance(tz).apply { timeInMillis = last }
                    val names = t.tokens.filterIsInstance<HaIntl.DateTemplate.Token.Field>().map { it.name }
                    val monthFirst = names.indexOfFirst { it.startsWith("M") } < names.indexOfFirst { it.startsWith("d") }
                    when {
                        a.get(Calendar.YEAR) != b.get(Calendar.YEAR) -> "${t.format(start, tz)} – ${t.format(last, tz)}"
                        a.get(Calendar.MONTH) != b.get(Calendar.MONTH) -> "${without(t, start, tz, setOf("y"))} – ${t.format(last, tz)}"
                        monthFirst -> "${without(t, start, tz, setOf("y"))} – ${without(t, last, tz, setOf("Mt", "M", "MM"))}"
                        else -> "${without(t, start, tz, setOf("y", "Mt", "M", "MM"))} – ${t.format(last, tz)}"
                    }
                }
            }
        }

        private fun zoned(t: HaIntl.DateTemplate?, ms: Long, tz: TimeZone): String = t?.format(ms, tz).orEmpty()

        /** [t] at [ms] without the [drop] fields and the literal that joins each to the rest. */
        private fun without(t: HaIntl.DateTemplate, ms: Long, tz: TimeZone, drop: Set<String>): String {
            val parts = t.parts(ms, tz).toMutableList()
            var i = 0
            while (i < parts.size) {
                if (parts[i].first in drop) {
                    parts.removeAt(i)
                    // The literal after it (", " after "Nov 24" in English), else the one before it ("24. Nov").
                    if (i < parts.size && parts[i].first == "literal") parts.removeAt(i)
                    else if (i > 0 && parts[i - 1].first == "literal") { parts.removeAt(i - 1); i-- }
                } else i++
            }
            return parts.joinToString("") { it.second }.trim()
        }

        /** FullCalendar's event order: start, longer first, all-day first, title. */
        fun sortEvents(events: List<CalendarEvent>): List<CalendarEvent> = events.sortedWith(
            compareBy<CalendarEvent> { it.startMs }.thenByDescending { it.endMs - it.startMs }.thenBy { !it.allDay }.thenBy { it.summary },
        )

        private fun overlaps(e: CalendarEvent, dayStart: Long, dayEnd: Long): Boolean =
            e.startMs < dayEnd && (e.endMs > dayStart || (e.endMs == e.startMs && e.startMs >= dayStart))

        /** FullCalendar's event time, as HA sets it: `formatTime`'s hour and minutes in the calendar's zone. */
        private fun timeText(ms: Long, tz: TimeZone): String {
            val name = if (HaFormat.useAmPm()) "time.h12" else "time.h23"
            val t = HaIntl.of(HaLocale.current.language).dateFormat(name) ?: HaIntl.of("en").dateFormat(name)!!
            return t.format(ms, tz)
        }

        private fun startOfDay(ms: Long, tz: TimeZone): Long =
            Calendar.getInstance(tz).apply { timeInMillis = ms; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis

        private fun addDays(ms: Long, days: Int, tz: TimeZone): Long =
            Calendar.getInstance(tz).apply { timeInMillis = ms; add(Calendar.DAY_OF_MONTH, days) }.timeInMillis
    }
}

/**
 * Where FullCalendar leaves a month grid whose weeks don't fit. It scrolls to today's week (its top, plus 1 for the
 * line above it) each time a row's measured height changes, and the browser clamps that to the scroll there is then
 * (DayGridLayout.updateScrollY, fullcalendar 7.1.5 chunks/34962c89.js:230-244). So the scroll is today's week clamped
 * to the window the grid had at its rows' last change, and HA's card passes through more than one window: it lays out
 * under its wide header and switches to the narrow one 250 ms later (hui-calendar-card.ts:298-311). When the weeks
 * already sat at their least height under the wide header, the switch only shrinks the window and no row changes,
 * so the scroll stays at the wide window's limit; whether a row changes once more after the switch, which takes it
 * to the narrow window's limit, is a race inside HA's page. GeckoView ended `s-calendar-title-living-room` at 324 px
 * at 3.17 in five runs of five on 2026-12-02 and at 11.37 in CI's run 47303335908 (#1453).
 *
 * Under the parity triage rule each of those is what HA draws, so the device run draws Vitro at the one HA's page
 * shows on that screen ([CalendarCardView.monthScrollHold]); Vitro itself draws [settled], the more common one.
 */
internal object MonthScroll {
    /** The window the grid had at its rows' last change. */
    enum class Window {
        /** The one it ends in, under HA's narrow header. */
        FINAL,
        /** HA's wide header's, before its 250 ms switch. */
        WIDE_HEADER,
        /** Under FullCalendar's narrow weekday names, where they end wide (HA's narrow header). */
        NARROW_NAMES,
    }

    /**
     * Each place the grid can end, CSS px: [content] the weeks at their least height (in GeckoView's lines), [visible]
     * the window it ends in, [target] today's week's top plus 1 (null: today isn't in the grid, which FullCalendar
     * leaves at the top), [wideHeader] and [narrowNames] the earlier windows (null: none). An earlier window counts only
     * when it's larger than [visible] and the weeks already overflowed it at their least height: in one that held
     * them, they stretch, and the next window's change moves their rows, which scrolls again.
     */
    fun outcomes(content: Float, visible: Float, target: Float?, wideHeader: Float?, narrowNames: Float?): Map<Window, Float> {
        if (content <= visible + 0.5f || target == null) return mapOf(Window.FINAL to 0f)
        val out = LinkedHashMap<Window, Float>()
        out[Window.FINAL] = target.coerceIn(0f, content - visible)
        for ((w, window) in listOf(Window.WIDE_HEADER to wideHeader, Window.NARROW_NAMES to narrowNames)) {
            if (window == null || window <= visible || content <= window + 0.5f) continue
            out[w] = target.coerceIn(0f, content - window)
        }
        return out
    }

    /**
     * The one Vitro draws: the wide header's limit when there is one (the weeks overflowed the wide header's window, so
     * the switch moved no row, the common outcome), else the final window's.
     */
    fun settled(outcomes: Map<Window, Float>): Window = if (Window.WIDE_HEADER in outcomes) Window.WIDE_HEADER else Window.FINAL
}

internal object CalendarCardSpec : CardSpec(
    type = "calendar",
    build = { CalendarCardView(ctx, card) },
    masonry = MasonrySize.Static { 12 },
    // hui-logbook-card's and hui-calendar-card's getGridOptions: 12 columns, 6 rows.
    gridDefaults = { HaGridSize(12, 6) },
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
