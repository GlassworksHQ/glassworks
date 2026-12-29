/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.Rect
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.cssRow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.nextChevron

/**
 * HA's `ha-more-info-logbook` (frontend 20261125.1), the Activity section of a More Info dialog: the "Activity"
 * header with "Show more" (a link to `/logbook` for the entity from the start of yesterday), then `ha-logbook` as the
 * dialog sets it (`narrow`, `no-icon`, `name-detail="none"`, `graph-color`, `max-entries="100"`): the last 24 hours from
 * a `logbook/event_stream` subscription that stays open, newest first under day headers, each row a state dot on a
 * rail, the value, the cause's badge, the time and a chevron. A row's tap opens its entry's detail ([onEntry]).
 *
 * [capped]: `--logbook-max-height: 250px`, the list scrolling inside it (a window more than 450 wide and 500 tall);
 * else as tall as its rows.
 */
internal class MoreInfoLogbookView(
    private val ctx: VitroCardContext,
    private val entityId: String,
    private var capped: Boolean,
    private val onEntry: (LogbookEntry, HaLogbook.Users) -> Unit,
    private val onShowMore: (String) -> Unit,
) : CssColumn(ctx.context), RecorderSection {
    private val theme = ctx.theme
    private val bodySize = ctx.pageSize(PageSize.M)
    private val smallSize = ctx.pageSize(PageSize.S)
    private val side = px(24f)
    private val list = ActivityList()
    private val scroll = object : ScrollView(ctx.context), ExactHeight {
        override val exactHeightPx: Float
            get() = if (capped) minOf(list.exactHeightPx, MAX_HEIGHT * ctx.dp) else list.exactHeightPx

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // `.container { max-height: var(--logbook-max-height) }`: as tall as the rows, up to the cap.
            // The parent supplies the final rounded edge when the heading and cap share a pixel.
            val spec = if (capped && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY) {
                MeasureSpec.makeMeasureSpec(px(MAX_HEIGHT), MeasureSpec.AT_MOST)
            } else heightMeasureSpec
            super.onMeasure(widthMeasureSpec, spec)
        }
    }.apply {
        isVerticalScrollBarEnabled = capped
        isFillViewport = false
        addView(list, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private val header = RecorderHeading(ctx)
    private val body = FrameLayout(ctx.context)

    override fun placeContent(fraction: Float) {
        header.placeBelow(body, fraction)
        list.placeFrom(ExactOrigin.fraction(fraction + header.exactHeightPx.toDouble() + 8f * ctx.dp))
    }

    /** ha-more-info-logbook.ts changes the scroll limit without restarting the Activity stream. */
    fun setHeightCap(enabled: Boolean) {
        if (capped == enabled) return
        capped = enabled
        scroll.isVerticalScrollBarEnabled = enabled
        scroll.requestLayout()
    }

    /** The entries shown, newest first; null until the stream's first message (HA's spinner). */
    private var entries: List<LogbookEntry>? = null
    private var error: String? = null
    private val usersFeed = LogbookUsersFeed(ctx) { render() }
    private val users get() = usersFeed.users
    private var unsubscribe: (() -> Unit)? = null
    private var generation = 0
    private var started = false

    /** The day the headers were last written on: a new day renames "Today" and "Yesterday". */
    private var renderedDay = -1L

    /** The rows on screen, for tests and TalkBack: each row's view and its entry. */
    internal val rows = ArrayList<Pair<View, LogbookEntry>>()

    init {
        orientation = VERTICAL
        // .header: Activity at the inline start, Show more at the end (from the right in a right-to-left page), 8 px over
        // the list, 24 px sides.
        header.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(side, 0, side, 0)
        }
        val headingSize = ctx.pageSize(PageSize.XL)
        val h2 = cssText(ctx, headingSize, theme.primaryTextColor, ctx.pageWeight(PageWeight.MEDIUM))
        h2.text = HaText.ui("ui.dialogs.more_info_control.logbook")
        (h2 as? GeckoCutText)?.pageParagraph = true
        lineBox(ctx, h2, headingSize, 1.6f, gecko = true)
        header.addView(h2, LayoutParams(0, WRAP_CONTENT, 1f))
        val href = showMoreHref(entityId, ctx.now())
        val showMore = moreInfoShowMoreLink(ctx) { onShowMore(href) }
        header.addView(showMore, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        addView(header, ctx.cssRow(ViewGroup.LayoutParams.MATCH_PARENT, bottom = 8f))
        addView(body, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        render()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!started && visibility == VISIBLE) start()
        viewTreeObserver.addOnScrollChangedListener(onScroll)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnScrollChangedListener(onScroll)
        stop()
        super.onDetachedFromWindow()
    }

    /** HA removes Activity while the entity has no state. An unavailable state still counts. */
    fun statePresent(present: Boolean) {
        if (present == (visibility == VISIBLE)) return
        visibility = if (present) VISIBLE else GONE
        if (!present) {
            stop()
            entries = null
            error = null
            render()
        } else if (isAttachedToWindow) start()
    }

    /** Ends the subscription: the dialog closed, or shows something else. */
    fun stop() {
        started = false
        generation++
        unsubscribe?.invoke()
        unsubscribe = null
        usersFeed.stop()
        brands?.close()
        brands = null
        waits.values.forEach { it() }
        waits.clear()
        ctx.main.removeCallbacks(again)
        named.clear()
        names.forEach { it() }
        names.clear()
    }

    /**
     * The other entities the rows name (what set an automation off), which the dashboard may not have: asked for as their rows
     * come into view, of the hundred there can be, and followed until the list goes.
     */
    private val named = HashSet<String>()
    private val names = ArrayList<() -> Unit>()

    /** Those without a state yet: the rows are written again as theirs come. */
    private val waits = HashMap<String, () -> Unit>()
    private val again = Runnable { render() }
    private val inView = Rect()
    private val onScroll = ViewTreeObserver.OnScrollChangedListener { followShown() }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        followShown()
    }

    private fun followShown() {
        if (!started) return
        val ids = rows.filter { (row, _) -> row.getGlobalVisibleRect(inView) }.flatMapTo(LinkedHashSet()) { HaLogbook.namedIn(it.second) } - entityId - named
        if (ids.isEmpty()) return
        named += ids
        names += ctx.session.followWhile(ids)
        for (id in ids) if (store(id) == null) waits[id] = ctx.store.subscribe(id) { state ->
            if (state != null) ctx.main.post {
                waits.remove(id)?.invoke() ?: return@post
                // Once for all that came together.
                ctx.main.removeCallbacks(again)
                ctx.main.post(again)
            }
        }
    }

    private var brands: HaBrandPictures? = null

    /** An integration's picture beside what it caused; the rows are drawn again once Home Assistant's token is here. */
    private fun picture(domain: String): View? = (brands ?: HaBrandPictures(ctx) { render() }.also { brands = it; it.start() }).icon(domain)

    /**
     * `_getLogBookData`: the users (an administrator's from `config/auth/list`, everyone's persons), then the stream
     * from 24 hours ago to a year ahead. It's built again for each connection: a reconnect starts the list over with
     * the window as it is then, as HA's `ready` listener does.
     */
    private fun start() {
        started = true
        val gen = ++generation
        entries = null
        error = null
        usersFeed.start()
        unsubscribe = ctx.subscribeWsFresh({
            LogbookCardView.streamRequest(listOf(entityId), 24, ctx.now())
        }, { ev, first ->
            val incoming = LogbookCardView.parseInOrder(ev.optJSONArray("events"))
            ctx.main.post {
                if (gen != generation) return@post
                // A new connection's stream replays the window: the list starts over, as HA's does.
                if (first) entries = null
                val purge = (ctx.now() - DAY_MS) / 1000.0
                entries = HaLogbook.merge(entries, incoming, purge)
                render()
            }
        }, { err ->
            ctx.main.post {
                if (gen != generation) return@post
                unsubscribe = null
                // `${err}` of HA's error object, as its template writes it.
                error = if (err == null) null else "[object Object]"
                render()
            }
        })
    }

    /** HA's state words ([HaDisplay.labelRevision]) the rows were last written with. */
    private var renderedLabels = -1L

    /**
     * "Today" and "Yesterday" follow the clock: the sheet's ticker calls this, and so does every change of its entity.
     * The rows are written again when HA's state words changed since (a tracker's "not_home" reads "Away" only once its
     * domain's words are in, which can be after the stream's first rows: the sheet follows an entity no card does, and
     * its words come with that subscription, device parity run `more-info-activity-device-tracker`).
     */
    fun tick() {
        if (dayOf(ctx.now()) != renderedDay || HaDisplay.labelRevision != renderedLabels) render()
    }

    private fun store(id: String): EntityState? = ctx.store[id]

    private fun render() {
        body.removeAllViews()
        list.removeAllViews()
        rows.clear()
        renderedDay = dayOf(ctx.now())
        renderedLabels = HaDisplay.labelRevision
        error?.let {
            body.addView(noEntries("${HaText.ui("ui.components.logbook.retrieval_error")}: $it"), FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }
        val shown = entries
        if (shown == null) {
            // .progress-wrapper: ha-spinner (48 px), centred.
            val spinner = HaSpinner(ctx, 48f)
            body.addView(spinner, FrameLayout.LayoutParams(px(48f), px(48f), Gravity.CENTER_HORIZONTAL))
            return
        }
        if (shown.isEmpty()) {
            body.addView(noEntries(HaText.ui("ui.components.logbook.entries_not_found")), FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }
        val limited = shown.take(MAX_ENTRIES)
        val causes = limited.map { HaLogbook.rowCause(it, users, ::store) }
        val tz = HaLocale.timeZone()
        val now = ctx.now()
        limited.forEachIndexed { i, e ->
            val firstOfDay = i == 0 || !sameDay(e, limited[i - 1], tz)
            val lastOfDay = i == limited.size - 1 || !sameDay(e, limited[i + 1], tz)
            if (firstOfDay) {
                // `.date`: 14 px / 500 on a 22.4 px line, 8 px margin and 8 px padding over it.
                val date = cssText(ctx, bodySize, theme.primaryTextColor, ctx.pageWeight(PageWeight.MEDIUM), view = ActivityDate(ctx)).apply {
                    text = LogbookCardView.dateHeader((e.whenSec * 1000).toLong(), now, tz)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(side, ctx.px(16f), side, 0)
                    lineBox(ctx, this, bodySize, 1.6f, gecko = true)
                }
                list.addView(date, ctx.cssRow(MATCH_PARENT))
            }
            val row = row(e, causes[i], firstOfDay, lastOfDay)
            rows += row to e
            list.addView(row, ctx.cssRow(MATCH_PARENT, 40f, least = true))
        }
        body.addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    /** `.no-entries`: centred, 16 px around, the secondary text color. */
    private fun noEntries(text: String): TextView = cssText(ctx, bodySize, theme.secondaryTextColor, ctx.pageWeight(PageWeight.NORMAL)).apply {
        this.text = text
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(px(16f), px(16f), px(16f), px(16f))
        lineBox(ctx, this, bodySize, 1.6f)
    }

    /**
     * One inline `ha-logbook-entry` (`layout-inline`, `node-dot`): 24 px in, the 28 px node column (the dot on the
     * rail, trimmed at the day's ends), 8 px, then the body (at least 40 px, a 1 px divider under it but on the day's
     * last row): the value (wrapping), the cause badge and the time chip, and the 24 px chevron.
     */
    private fun row(e: LogbookEntry, cause: HaLogbook.Cause?, firstOfDay: Boolean, lastOfDay: Boolean): View {
        val unavailable = e.state == "unavailable"
        val body = FrameLayout(ctx.context)
        val value = valueText(e)
        val primary = cssText(ctx, bodySize, theme.primaryTextColor, ctx.pageWeight(PageWeight.NORMAL)).apply {
            // overflow-wrap: anywhere; a long value wraps (the row grows past its 40 px).
            (this as? GeckoCutText)?.pageParagraph = true
            // The row centers a 1.6em line box, but a single text run occupies only the font bounds.
            // Keep its leading outside the run so it doesn't cross the sheet edge before the text does.
            val line = 1.6f * textSize
            minHeight = Math.round(line)
            gravity = Gravity.CENTER_VERTICAL
            val above = CssLineBoxSpan.geckoAbove(-paint.ascent(), paint.descent(), textSize, line)
            val lines = CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, line - above), cumulative = true, baselineAbove = above)
            lines.multilineOnly = true
            text = SpannableString(value).apply { setSpan(lines, 0, length, Spanned.SPAN_INCLUSIVE_INCLUSIVE) }
        }
        val line = object : MirrorLinearLayout(ctx.context) {
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                // The row can lay itself out before the list supplies its fractional origin.
                primary.offsetTopAndBottom((height - primary.height + 1) / 2 - primary.top)
            }
        }.apply {
            orientation = HORIZONTAL
            isBaselineAligned = false
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
        }
        line.addView(primary, LayoutParams(0, WRAP_CONTENT, 1f))
        // .trailing: the cause badge and the time chip, 8 px apart, 8 px after the value.
        val badge = cause?.let { c ->
            logbookCauseBadge(ctx, c, users, ::picture).also { b ->
                line.addView(b, LayoutParams(px(20f), (b as? BrandBadge)?.heightPx ?: px(20f)).apply { marginStart = px(8f) })
            }
        }
        val timeText = LogbookCardView.timeText((e.whenSec * 1000).toLong())
        val time = cssText(ctx, smallSize, theme.secondaryTextColor, ctx.pageWeight(PageWeight.NORMAL)).apply {
            text = timeText
            (this as? GeckoCutText)?.pageParagraph = true
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            // .time-chip: at least 4.5em (6em with AM/PM), tabular figures.
            minWidth = Math.round(textSize * if (HaFormat.useAmPm()) 6f else 4.5f)
            maxLines = 1
            fontFeatureSettings = "tnum"
        }
        line.addView(time, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(8f) })
        // Inline entries center their contents above the bottom border, like the logbook card.
        val border = if (lastOfDay) 0 else CardSurface.borderPx(1f, ctx.dp)
        // A flex row of the page's direction: the dot on the right in a right-to-left page, the time and chevron on the left.
        val chevron = MdiIconView(ctx.context).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val row = ActivityRow(primary, badge, time, chevron, border).apply {
            orientation = HORIZONTAL
            isBaselineAligned = false
            setPadding(side, 0, side, 0)
            minimumHeight = ctx.px(40f)
            isClickable = true
            setOnGuardedClick { onEntry(e, users) }
        }
        // ha-icon-next: the clickable row's chevron, 8 px after the content.
        chevron.setIcon(nextChevron(row), theme.secondaryTextColor)
        line.addView(chevron, LayoutParams(px(24f), px(24f)).apply { marginStart = px(8f) })
        applyHaRipple(row, 0f, theme.dark)
        row.addView(LogbookNode(ctx.context, dotColor(e) ?: Color.TRANSPARENT, theme.dividerColor, disabledColor(), unavailable, firstOfDay, lastOfDay),
            LayoutParams(px(28f), ViewGroup.LayoutParams.MATCH_PARENT).apply { marginEnd = px(8f) })
        body.addView(line, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { bottomMargin = border })
        if (border > 0) {
            body.addView(View(ctx.context).apply { setBackgroundColor(theme.dividerColor) },
                FrameLayout.LayoutParams(MATCH_PARENT, border, Gravity.BOTTOM))
        }
        row.addView(body, LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        // role="button": TalkBack reads the value, what caused it and when, and offers the tap.
        val label = listOfNotNull(value.takeIf { it.isNotEmpty() }, cause?.let(HaLogbook::causePhrase)?.takeIf { it.isNotEmpty() }, timeText)
            .joinToString(", ")
        VitroAccess.role(row, A11yRole.BUTTON, label)
        return row
    }

    /** Stacks `.date` headers and inline rows at their exact CSS heights from the list's exact top. */
    private inner class ActivityList : CssColumn(ctx.context) {
        private var originPx = 0f

        init { clipChildren = false }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            placeFrom(originPx)
        }

        fun placeFrom(origin: Float) {
            originPx = origin
            val dp = ctx.dp
            var y = origin.toDouble()
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (c.visibility == View.GONE) continue
                val top = ExactOrigin.roundHalfUp(y)
                val exact = exactOf(c)
                val bottom = ExactOrigin.roundHalfUp(y + exact)
                if (c.top != top) c.offsetTopAndBottom(top - c.top)
                if (c.bottom != bottom) {
                    // The sheet can move a row back to its measured height after the column rounded
                    // it from zero. endAt skips layout when the target equals the measured height.
                    if (bottom - top == c.measuredHeight) c.layout(c.left, top, c.right, bottom)
                    else c.endAt(bottom)
                }
                when (c) {
                    is ActivityDate -> {
                        val padAu = GeckoSnap.au(16f * dp, dp)
                        val lineAu = GeckoSnap.lineAu(c.paint, dp)
                        c.baselineAt(GeckoSnap.snap(GeckoSnap.au(y.toFloat(), dp) + padAu + GeckoSnap.baselineInLine(c.paint, lineAu, dp), dp))
                    }
                    is ActivityRow -> c.placeContent((y - top).toFloat(), exact.toFloat())
                }
                y += exact
            }
        }
    }

    private class ActivityDate(private val ctx: VitroCardContext) : GeckoCutText(ctx.context), ExactHeight {
        override val exactHeightPx: Float
            get() = 16f * ctx.dp + textSize * 1.6f
    }

    private inner class ActivityRow(
        private val primary: TextView,
        private val badge: View?,
        private val time: TextView,
        private val chevron: View,
        private val border: Int,
    ) : MirrorLinearLayout(ctx.context), ExactHeight {
        override val exactHeightPx: Float
            get() = maxOf(
                40f * ctx.dp,
                maxOf(1, primary.lineCount) * primary.textSize * 1.6f + border,
                time.measuredHeight.toFloat() + border,
                (badge?.measuredHeight ?: 0).toFloat() + border,
            )

        fun placeContent(frac: Float, exactH: Float) {
            if (height == 0) return
            val dp = ctx.dp
            val topAu = GeckoSnap.au(frac, dp)
            val boxAu = GeckoSnap.au(exactH - border, dp)
            if (primary.lineCount == 1) {
                primary.baselineAt(GeckoSnap.centeredBaseline(topAu, boxAu, GeckoSnap.lineAu(primary.paint, dp), primary.paint, dp))
            } else if (primary.lineCount > 1) {
                val lineAu = GeckoSnap.lineAu(primary.paint, dp)
                val blockAu = primary.lineCount * lineAu
                val firstBaseline = GeckoSnap.snap(topAu + (boxAu - blockAu) / 2 + GeckoSnap.baselineInLine(primary.paint, lineAu, dp), dp)
                val dy = firstBaseline - (primary.top + primary.drawnBaseline)
                if (dy != 0) primary.offsetTopAndBottom(dy)
            }
            badge?.let { b ->
                val top = GeckoSnap.centeredTop(topAu, boxAu, b.height, dp)
                if (b.top != top) b.offsetTopAndBottom(top - b.top)
            }
            time.baselineAt(GeckoSnap.centeredBaseline(topAu, boxAu, GeckoSnap.au(time.textSize, dp), time.paint, dp))
            val chevronTop = GeckoSnap.centeredTop(topAu, boxAu, chevron.height, dp)
            if (chevron.top != chevronTop) chevron.offsetTopAndBottom(chevronTop - chevron.top)
        }
    }

    /** `_renderValue`, first letter capitalized (`.primary-text:first-letter`). */
    private fun valueText(e: LogbookEntry): String {
        val v = HaLogbook.value(e, ::store) ?: return ""
        val text = if (v.isState) v.text else HaLogbook.messageText(v.text, ::store)
        return HaFormat.capitalize(text)
    }

    /**
     * The dot's color: with `graph-color`, a state change's dot is the state's color in the history timeline
     * (`computeTimelineColor`); an unavailable one is a ring ([LogbookNode]); a row without a state takes its
     * category's (an automation run light blue, anything else HA logged teal).
     */
    private fun dotColor(e: LogbookEntry): Int? {
        val eid = e.entityId
        val state = e.state
        if (eid != null && !state.isNullOrEmpty() && state != "unavailable") {
            // No state for the entity now: HA's `--history-unavailable-color`, transparent.
            if (store(eid) == null) return Color.TRANSPARENT
            return HaTimelineChart.stateColor(ctx, eid, state)
        }
        return when (HaLogbook.category(e)) {
            "automation" -> ThemeResolver.parseColor(theme.vars["logbook-category-automation-color"])
                ?: theme.color("light-blue-color")
            "integration" -> ThemeResolver.parseColor(theme.vars["logbook-category-integration-color"])
                ?: theme.color("teal-color")
            else -> theme.secondaryTextColor
        }
    }

    private fun disabledColor(): Int =
        theme.color("disabled-color")

    private fun dayOf(ms: Long): Long {
        val tz = HaLocale.timeZone()
        return (ms + tz.getOffset(ms)).floorDiv(DAY_MS)
    }

    private fun sameDay(a: LogbookEntry, b: LogbookEntry, tz: java.util.TimeZone): Boolean {
        fun day(e: LogbookEntry): Long { val ms = (e.whenSec * 1000).toLong(); return (ms + tz.getOffset(ms)).floorDiv(DAY_MS) }
        return day(a) == day(b)
    }

    private fun px(css: Float): Int = Math.round(css * ctx.dp)

    companion object {
        /** `max-entries="100"`. */
        const val MAX_ENTRIES = 100

        /** `--logbook-max-height` in the dialog. */
        const val MAX_HEIGHT = 250f
        const val DAY_MS = 86_400_000L


        /**
         * `/logbook?entity_id=…&start_date=…&back=1` as `createSearchParam` writes it, from `startOfYesterday()` on the
         * device's clock: the history section's link ([MoreInfoHistoryView.showMoreHref]) on the logbook's page.
         */
        fun showMoreHref(entityId: String, nowMs: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String =
            "/logbook" + MoreInfoHistoryView.showMoreHref(entityId, nowMs, zone).removePrefix("/history")
    }
}
