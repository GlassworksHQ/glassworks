/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import dev.glassworks.ui.dismissAction
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.i18n.Language
import dev.glassworks.notifications.NotificationStore.Entry
import dev.glassworks.ui.GlassPill
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The live activities over the dashboard and the screensaver (#3551), inside [NotificationOverlay]: a row of badges at
 * the top centre, or a [column] of two on a small screen, with the selected activity expanded in a card just below its badge.
 *
 * - A badge is drawn as a voice timer's pill ([GlassPill]): the title in small capitals, a large value (the clock, else
 *   the chip text, else the percent), and the progress as the bar along the bottom. At most [MAX_BADGES] show, fewer
 *   when they would not fit, then a "+N" pill that opens the list.
 * - Where they may go is [NotificationOverlay.liveSpace]'s, and [place] keeps them off the timers' dock.
 * - A tap on a badge expands it; a hold opens its entity's More Info, or expands it when it has none. A swipe up or
 *   sideways hides a badge, or collapses the card, which also collapses [COLLAPSE_MS] after the last touch on it.
 * - A tap on the card opens its `url`, else its entity's More Info, else collapses it.
 * - The clocks step once a second, only while one is drawn, the screen is on and the window is shown.
 *
 * Main thread only.
 */
internal class LiveActivities(private val o: NotificationOverlay) : FrameLayout(o.context) {
    private val g get() = o.g
    private val dp = g.dp
    private val compact get() = o.compactPills()
    private val pillGap get() = px(if (compact) GlassPill.COMPACT_BETWEEN_DP else GlassPill.BETWEEN_DP)
    private fun px(v: Float) = o.px(v)
    private val main = Handler(Looper.getMainLooper())

    private var badges = emptyList<Entry>()
    /** The expanded activity ([Entry.activity]): not the entry's id, because an update replaces the entry. */
    private var expandedActivity: Long? = null
    /** What takes a touch now: the pills, or the expanded card. */
    private val targets = ArrayList<View>()
    /** Each sets one clock's text, and says whether it gets wider or narrower ([step]). */
    private val clocks = ArrayList<Pair<View, () -> Boolean>>()
    /** The row's or card's size with the whole screen to itself. */
    private var naturalW = 0
    private var naturalH = 0
    private var scroller: ScrollView? = null
    /** A finger is on a badge or the card. What changes meanwhile is drawn when it lifts ([stale]), so it can't cancel a tap. */
    private var touching = false
    private var stale = false
    private val tick = Runnable { tickClocks() }
    private val collapseLater = Runnable { collapse() }

    init {
        clipChildren = false
        clipToPadding = false
    }

    /** The activities to draw, or what is around them, changed. */
    fun update(badges: List<Entry>) {
        this.badges = badges
        if (expandedActivity != null && badges.none { it.activity == expandedActivity }) setExpanded(null)
        redraw()
    }

    private fun redraw() {
        if (touching) stale = true else rebuild()
    }

    /** Whether the point ([x], [y], in the window) is on a badge or the card. */
    fun hits(x: Float, y: Float): Boolean {
        if (!o.touch || !isShown) return false
        val at = IntArray(2)
        return targets.any { v ->
            v.getLocationInWindow(at)
            v.isShown && x >= at[0] && x < at[0] + v.width && y >= at[1] && y < at[1] + v.height
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val ends = ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL
        if (ends) touching = false
        val handled = super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) touching = handled
        if (handled && expandedActivity != null) armCollapse()
        if (ends && stale) post { if (stale && !touching) rebuild() }
        return handled
    }

    private var openCard: View? = null
    val pictureActivity: Long? get() = expandedActivity?.takeIf { openCard != null }
    private var drawnActivity: Long? = null
    private var anchor: View? = null
    private var outside: Long? = null

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            outside = expandedActivity?.takeIf { openCard?.isShown == true && !o.hitsOtherSurface(event.x, event.y) }
        }
        val pressed = outside ?: return false
        if (event.actionMasked == MotionEvent.ACTION_UP && pressed == expandedActivity) collapse()
        return true
    }

    fun closeExpanded(): Boolean {
        if (expandedActivity == null) return false
        collapse()
        return true
    }

    private fun rebuild() {
        val scrolled = if (expandedActivity == drawnActivity) scroller?.scrollY ?: 0 else 0
        stale = false
        val expanded = badges.firstOrNull { it.activity == expandedActivity }
        val space = if (badges.isEmpty()) null else o.liveSpace(expanded != null)
        val wasVisible = visibility == VISIBLE && childCount > 0
        if (expanded == null && space != null) openCard?.let { o.motion.leave(it) }
        removeAllViews()
        targets.clear()
        clocks.clear()
        scroller = null
        openCard = null
        anchor = null
        visibility = if (space == null) GONE else VISIBLE
        if (space != null) {
            val room = o.screenW() - space.left - space.right - 2 * px(MARGIN_DP)
            val pills = row(room)
            pills.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
            naturalW = pills.measuredWidth
            naturalH = pills.measuredHeight
            addView(pills, LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT))
            if (!wasVisible) o.motion.enter(pills)
            if (expanded != null) {
                val card = card(expanded)
                openCard = card
                targets += card
                addView(card, LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT))
                if (expanded.activity != drawnActivity) o.motion.enter(card)
            }
            place()
            scroller?.takeIf { scrolled > 0 }?.let { s -> s.post { s.scrollTo(0, scrolled) } }
        }
        drawnActivity = expanded?.activity
        o.prunePictures()
        scheduleTick()
    }

    /** Fit the strip and its open card together. Prefer beside a small dock, then below or above it.
     * If the timer board fills the panel, wait rather than laying a control over it. */
    fun place() {
        val pills = getChildAt(0)
        if (pills == null) {
            if (badges.isNotEmpty() && o.liveSpace(expandedActivity != null) != null) redraw()
            return
        }
        val card = openCard
        val space = o.liveSpace(card != null)
        if (space == null) {
            pills.visibility = INVISIBLE
            card?.visibility = INVISIBLE
            visibility = GONE
            main.removeCallbacks(tick)
            return
        }
        visibility = VISIBLE
        val margin = px(MARGIN_DP)
        val gap = pillGap
        var left = space.left + margin
        var right = o.screenW() - space.right - margin
        var top = space.top
        var bottom = o.screenH() - margin
        val required = naturalH + if (card == null) 0 else gap + px(MIN_CARD_DP)
        val preferred = maxOf(naturalW, if (card == null) 0 else px(NotificationOverlay.CARD_DP))
        val dock = o.keepClear
        var centerAt = (left + right) / 2
        if (dock != null && dock.right + gap > left && dock.left - gap < right && dock.bottom > top) {
            // The left inset mirrors a lone notification pill only to center the row.
            // Its side is available when a timer board forces the activity off center.
            val before = dock.left.toInt() - gap - margin
            val after = right - kotlin.math.ceil(dock.right).toInt() - gap
            val below = kotlin.math.ceil(dock.bottom).toInt() + gap
            val above = dock.top.toInt() - gap
            val beside = maxOf(before, after)
            val inWay = dock.left < centerAt + (preferred + 1) / 2 && dock.right > centerAt - preferred / 2
            when {
                !inWay -> {
                    if (dock.left >= centerAt) right = minOf(right, dock.left.toInt())
                    else left = maxOf(left, kotlin.math.ceil(dock.right).toInt())
                }
                above - top >= required -> bottom = above
                beside >= preferred && dock.height() <= px(100f) ->
                    if (before >= after) { right = margin + before; left = right - preferred }
                    else { left = right - after; right = left + preferred }
                bottom - below >= required -> top = below
                card != null && beside >= maxOf(naturalW, px(NotificationOverlay.LIVE_MIN_DP)) ->
                    if (before >= after) { left = margin; right = left + before } else left = right - after
                else -> bottom = top
            }
            if (inWay) centerAt = (left + right) / 2
        }
        val fits = right - left >= naturalW && bottom - top >= required
        val shown = if (fits) VISIBLE else INVISIBLE
        if (pills.visibility != shown) {
            pills.visibility = shown
            card?.visibility = shown
            main.removeCallbacks(tick)
            if (fits && clocks.isNotEmpty() && o.canTick()) main.post(tick)
        }
        if (!fits) return
        val x = (centerAt - naturalW / 2).coerceIn(left, right - naturalW)
        position(pills, x, top, naturalW, 0)
        if (card != null) {
            val width = minOf(px(NotificationOverlay.CARD_DP), right - left)
            val center = anchor?.let { child ->
                val index = (pills as LinearLayout).indexOfChild(child)
                val offset = (0 until index).sumOf { pills.getChildAt(it).measuredWidth + pillGap }
                x + offset + child.measuredWidth / 2
            } ?: (x + naturalW / 2)
            position(card, (center - width / 2).coerceIn(left, right - width), top + naturalH + gap, width, o.screenH() - bottom)
        }
    }

    private fun position(v: View, x: Int, y: Int, width: Int, bottom: Int) {
        val p = v.layoutParams as LayoutParams
        if (p.leftMargin == x && p.topMargin == y && p.width == width && p.bottomMargin == bottom) return
        p.leftMargin = x
        p.topMargin = y
        p.width = width
        p.bottomMargin = bottom
        v.requestLayout()
    }

    // ------------------------------------------------------------------ the row

    /** The badges in one row at most [room] px wide. */
    private fun row(room: Int): View {
        val gap = pillGap
        val more = plus(badges.size)
        more.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        fun some(short: Boolean) = MutableList(minOf(MAX_BADGES, badges.size)) { i ->
            badge(badges[i], short).also { it.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED) }
        }
        var pills = some(false)
        // Reserve the count only once some badges no longer fit.
        fun rowWidth() = pills.sumOf { it.measuredWidth + gap } + if (badges.size > pills.size) more.measuredWidth else -gap
        // On a small screen, a row of several stays clear of the dashboard's title.
        val most = if (compact) room - 2 * px(TITLE_ROOM_DP - MARGIN_DP) else room
        if (compact && pills.size > 1 && rowWidth() > most) pills = some(true)
        if (compact && badges.size == 2 && rowWidth() > most) return column(some(false), room)
        while (pills.size > 1 && rowWidth() > most) pills.removeAt(pills.lastIndex)
        if (pills.size == 1) shrink(pills[0], rowWidth() - room)
        if (expandedActivity != null) {
            val index = badges.indexOfFirst { it.activity == expandedActivity }
            if (index in pills.indices) anchor = pills[index] else {
                val selected = badge(badges[index])
                selected.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
                shrink(selected, selected.measuredWidth - pills[0].measuredWidth)
                pills[0] = selected
                anchor = selected
            }
        }
        // Only the badges still in the row need their clocks stepped.
        clocks.removeAll { (v, _) -> v !in pills }
        targets += pills
        if (badges.size > pills.size) targets += plus(badges.size - pills.size)
        return LinearLayout(context).apply {
            clipChildren = false
            targets.forEachIndexed { i, v -> addView(v, LinearLayout.LayoutParams(-2, -2).apply { if (i > 0) marginStart = gap }) }
        }
    }

    /** Two badges whose names are too long to share a row on a small screen: one above the other, with more of each name than in
     * a row. The card opens in their middle ([anchor] stays null). */
    private fun column(pills: List<LinearLayout>, room: Int): View {
        for (v in pills) {
            if (v.childCount > 1) (v.getChildAt(0) as TextView).maxWidth = px(COLUMN_NAME_MAX_DP)
            v.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
            shrink(v, v.measuredWidth - room)
        }
        clocks.removeAll { (v, _) -> v !in pills }
        targets += pills
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            pills.forEachIndexed { i, v -> addView(v, LinearLayout.LayoutParams(-2, -2).apply { if (i > 0) topMargin = pillGap }) }
        }
    }

    /** Takes [over] px off a badge that is too wide alone: its title first, then its value. */
    private fun shrink(pill: LinearLayout, over: Int) {
        var left = over
        for (i in 0 until pill.childCount) {
            if (left <= 0) return
            val tv = pill.getChildAt(i) as TextView
            val w = maxOf(tv.measuredWidth - left, minOf(tv.measuredWidth, px(MIN_TITLE_DP)))
            left -= tv.measuredWidth - w
            tv.maxWidth = w
        }
    }

    /** [short]: without the room a timer from another panel has in its title. The description and the card keep it. */
    private fun badge(e: Entry, short: Boolean = false): LinearLayout = LinearLayout(context).apply {
        val l = e.notification.live!!
        val title = e.notification.title.ifEmpty { e.notification.message }
        val value = valueText(e)
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        onPill(l.progress)
        addView(if (value == null) g.text(TITLE_ALONE_SP, weight = Inter.MEDIUM).apply { text = title; maxWidth = px(TITLE_ALONE_MAX_DP); oneLine() }
        else g.text(if (compact) GlassPill.COMPACT_NAME_SP else GlassPill.NAME_SP, o.look.glassMu, Inter.MEDIUM).apply {
            text = (if (short) title.substringBefore(ROOM_MARK) else title).uppercase(Language.locale)
            letterSpacing = if (compact) GlassPill.COMPACT_NAME_SPACING else GlassPill.NAME_SPACING
            maxWidth = px(if (compact) GlassPill.COMPACT_NAME_MAX_DP else GlassPill.NAME_MAX_DP)
            oneLine()
        })
        contentDescription = listOfNotNull(title, value).joinToString(", ")
        if (value != null) {
            val tv = valueView(value, when {
                value.length > GlassPill.VALUE_LONG -> if (compact) GlassPill.COMPACT_VALUE_LONG_SP else GlassPill.VALUE_LONG_SP
                compact -> GlassPill.COMPACT_VALUE_SP
                else -> GlassPill.VALUE_SP
            })
            addView(tv, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(if (compact) GlassPill.COMPACT_GAP_DP else GlassPill.GAP_DP) })
            if (l.clock != null) clocks += this to {
                step(tv, valueText(e)).also { contentDescription = "$title, ${tv.text}" }
            }
        }
        if (o.touch) {
            setOnClickListener { if (expandedActivity == e.activity) collapse() else expand(e) }
            dismissAction { current(e)?.let { o.hub.dismiss(it.id) } }
            setOnLongClickListener {
                val entity = current(e)?.notification?.live?.entityId
                if (entity != null) o.onMoreInfo?.invoke(entity) else expand(e)
                true
            }
            setOnTouchListener(Swipe(this) { dx, dy ->
                current(e)?.let {
                    o.motion.leave(this, swipeX = dx, swipeY = dy)
                    o.hub.dismiss(it.id)
                }
            })
        }
    }

    private fun plus(n: Int) = valueView("+$n", GlassPill.VALUE_LONG_SP).apply {
        gravity = Gravity.CENTER
        minWidth = px(GlassPill.HEIGHT_DP)
        onPill(null)
        if (!o.touch) return@apply
        contentDescription = "+$n, " + notificationText("notifications.showAll").trim(' ', '·')
        setOnClickListener { o.openList() }
    }

    /** Makes this a timer's pill, with [progress] along its bottom when there is some: the words are centred above it. */
    private fun View.onPill(progress: Float?) {
        minimumHeight = px(if (compact) GlassPill.COMPACT_HEIGHT_DP else GlassPill.HEIGHT_DP)
        background = Pill(dp, o.look, progress, compact)
        val side = px(if (compact) GlassPill.COMPACT_PAD_H_DP else GlassPill.PAD_H_DP)
        setPadding(side, 0, side, if (progress != null) px(GlassPill.BAR_RESERVE_DP) else 0)
    }

    // ------------------------------------------------------------------ the card

    /** Only a tap expands one, so the card always has its close, its buttons and its swipe. */
    private fun card(e: Entry): View = ExpandedCard(context).apply {
        val n = e.notification
        val l = n.live!!
        orientation = LinearLayout.VERTICAL
        background = o.glassBg(22f)
        setPadding(px(18f), px(3f), px(18f), px(14f))
        val close = { collapse() }
        dismissAction(close)
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(House(context, o.look.glassMu), LinearLayout.LayoutParams(px(16f), px(16f)).apply { marginEnd = px(7f) })
            val label = notificationText("notifications.live") + " · " + NotificationsDefinition.ago(o.now() - e.postedAt)
            addView(g.text(14f, o.look.glassMu, Inter.MEDIUM).apply { text = label }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(o.closeButton(notificationText("notifications.collapse"), close))
        })
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        if (n.title.isNotEmpty()) body.addView(g.text(18f, weight = 600).apply { text = n.title }, LinearLayout.LayoutParams(-1, -2))
        if (n.message.isNotEmpty()) body.addView(g.text(14f, o.look.glassMu).apply { text = n.message; setLineSpacing(0f, 1.2f) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(5f) })
        valueText(e)?.let { v ->
            val tv = valueView(v, 30f)
            if (l.clock != null) clocks += this to { step(tv, valueText(e)) }
            body.addView(tv, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(14f) })
        }
        l.progress?.let { p -> body.addView(Bar(context, o.look, p), LinearLayout.LayoutParams(-1, px(6f)).apply { topMargin = px(12f) }) }
        // Last, so the value and the bar are in view above it on a 480 dp tall screen.
        if (n.image != null) body.addView(o.picture(e), LinearLayout.LayoutParams(-1, px(190f)).apply { topMargin = px(14f) })
        body.setOnClickListener { tapCard(e) }
        addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = false // it would draw over the text; the fading edge says there is more
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(px(20f))
            addView(body, FrameLayout.LayoutParams(-1, -2))
            scroller = this
        }, LinearLayout.LayoutParams(-1, -2, 1f))
        if (n.actions.isNotEmpty()) {
            addView(o.actions {
                n.actions.forEach { a -> addView(o.smallPill(a.title).apply { setOnClickListener { tapAction(e, a.id) } }) }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14f) })
        }
        setOnClickListener { tapCard(e) }
    }

    /** A tap on the card, not on a button: its page, else its entity's More Info, else the card closes. */
    private fun tapCard(e: Entry) {
        val now = current(e)
        collapse()
        val url = now?.notification?.url
        val entity = now?.notification?.live?.entityId
        when {
            url != null -> o.openPage(now, url)
            entity != null -> o.onMoreInfo?.invoke(entity)
        }
    }

    /** A tap on button [id]: nothing when an update took the button away under the finger. */
    private fun tapAction(e: Entry, id: String) {
        val now = current(e) ?: return
        now.notification.actions.firstOrNull { it.id == id }?.let { o.tap(now, it.id, it.uri) }
    }

    /**
     * [e] as it is now, null when it is over. What is drawn can be older while a finger is on it ([stale]), or while an
     * update waits for the main thread: a touch acts on what Home Assistant sent last, not on an old link or button.
     */
    private fun current(e: Entry) = o.hub.state.live.firstOrNull { it.activity == e.activity }

    private fun expand(e: Entry) {
        if (current(e) == null) return
        setExpanded(e.activity)
        rebuild()
    }

    fun collapse() {
        if (expandedActivity == null) return
        setExpanded(null)
        rebuild()
    }

    private fun setExpanded(activity: Long?) {
        expandedActivity = activity
        armCollapse()
    }

    private fun armCollapse() {
        main.removeCallbacks(collapseLater)
        if (expandedActivity != null) main.postDelayed(collapseLater, COLLAPSE_MS)
    }

    // ------------------------------------------------------------------ the clocks

    /** What the badge says at its right: the clock, else the chip's text, else the percent; null for none. */
    private fun valueText(e: Entry): String? {
        val l = e.notification.live ?: return null
        l.clock?.let { c ->
            val ms = c.readingMs(o.now() - e.postedAt)
            return NotificationOverlay.clock(if (c.countsDown) ms else ms / 1000 * 1000)
        }
        l.text?.let { return it }
        return l.progress?.let { "${(it * 100).roundToInt()}%" }
    }

    private fun valueView(value: String, sp: Float) = g.text(sp, weight = Inter.LIGHT).apply {
        text = value
        // Digits of one width, so a clock's steps don't move what is beside it.
        fontFeatureSettings = "tnum"
        oneLine()
    }

    private fun TextView.oneLine() {
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
    }

    /** Starts or stops the clocks' steps, as something to step is on screen, the screen is on and the window is shown, or not. */
    fun scheduleTick() {
        main.removeCallbacks(tick)
        if (clocks.isNotEmpty() && o.canTick() && visibility == VISIBLE && getChildAt(0)?.visibility == VISIBLE) main.postDelayed(tick, TICK_MS)
    }

    /** Whether [value] is wider or narrower than what [tv] says: then it waits while a finger is on the row, like the row's new place. */
    private fun step(tv: TextView, value: String?): Boolean {
        val resized = tv.text.length != value.orEmpty().length // the digits have one width
        if (!resized || !touching) tv.text = value
        return resized
    }

    private fun tickClocks() {
        // At 1:00:00 a clock gets wider: the row may no longer fit, or reach the timers' dock.
        if (clocks.count { (_, step) -> step() } > 0) redraw()
        scheduleTick()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scheduleTick()
    }

    override fun onDetachedFromWindow() {
        main.removeCallbacks(tick)
        main.removeCallbacks(collapseLater)
        super.onDetachedFromWindow()
    }

    // ------------------------------------------------------------------ pieces

    /** Opaque glass with a single physical pixel around it, like the card. */
    private class Pill(dp: Float, private val look: OverlayLook, private val progress: Float?, compact: Boolean) : Drawable() {
        private val radius = (if (compact) GlassPill.COMPACT_RADIUS_DP else GlassPill.RADIUS_DP) * dp
        private val box = RectF()
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = look.glass }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = OverlayLook.withAlpha(look.glassInk, 0.22f)
            strokeWidth = 1f
        }
        private val pill = GlassPill(dp)

        override fun draw(c: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            box.set(0.5f, 0.5f, w - 0.5f, h - 0.5f)
            c.drawRoundRect(box, radius, radius, fill)
            c.drawRoundRect(box, radius, radius, stroke)
            if (progress != null) pill.bar(c, w, h, look, progress, GlassPill.Fill.LEFT)
        }

        override fun getOutline(outline: Outline) = outline.setRoundRect(bounds, radius)
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** The expanded card's bar: a fill in the theme's two lights over a faint track. */
    private class Bar(context: Context, private val look: OverlayLook, private val fraction: Float) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val box = RectF()

        override fun onDraw(c: Canvas) {
            val r = height / 2f
            p.shader = null
            p.color = look.track
            box.set(0f, 0f, width.toFloat(), height.toFloat())
            c.drawRoundRect(box, r, r, p)
            if (fraction <= 0f) return
            p.color = Color.BLACK // the shader draws at the paint's alpha
            p.shader = LinearGradient(0f, 0f, width.toFloat(), 0f, look.glassProgressA, look.glassProgressB, Shader.TileMode.CLAMP)
            box.right = maxOf(width * fraction, height.toFloat())
            c.drawRoundRect(box, r, r, p)
        }
    }

    /** The expanded card: a swipe sideways or up collapses it, except up over a text that can still scroll that way. */
    private inner class ExpandedCard(context: Context) : LinearLayout(context) {
        private val swipe = Swipe(this) { _, _ -> collapse() }
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var multiple = false

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { downX = e.rawX; downY = e.rawY; multiple = false }
            if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) multiple = true
            if (multiple || e.actionMasked != MotionEvent.ACTION_MOVE) return false
            val dx = abs(e.rawX - downX)
            val up = downY - e.rawY
            val swiped = (dx > slop && dx > abs(up)) || (up > slop && scroller?.canScrollVertically(1) != true)
            if (swiped) swipe.takeOver(downX, downY)
            return swiped
        }

        override fun onTouchEvent(e: MotionEvent): Boolean = swipe.onTouch(this, e)
    }

    private enum class Press { DOWN, DRAG, OVER }

    /**
     * A touch on [view]: a drag sideways or up past [SWIPE_DP] runs [onSwipe]. Up, half the way to the screen's edge is enough: a badge is nearer to it than [SWIPE_DP]. One that
     * doesn't move is a click, or a long click when held.
     */
    private inner class Swipe(private val view: View, private val onSwipe: (Float, Float) -> Unit) : OnTouchListener {
        private val slop = ViewConfiguration.get(view.context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var press = Press.OVER
        private var followsFinger = false
        private val hold = Runnable { if (view.performLongClick()) press = Press.OVER }

        /** The gesture that began at ([x], [y]) on something inside [view] turned out to be a swipe. */
        fun takeOver(x: Float, y: Float) {
            downX = x
            downY = y
            press = Press.DRAG
            followsFinger = o.motion.beginDrag(view)
        }

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            val dx = e.rawX - downX
            val dy = e.rawY - downY
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    press = Press.DOWN
                    followsFinger = o.motion.beginDrag(view)
                    main.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    main.removeCallbacks(hold)
                    if (press == Press.DRAG) o.motion.settle(v)
                    press = Press.OVER
                }
                MotionEvent.ACTION_MOVE -> {
                    if (press == Press.DOWN && maxOf(abs(dx), abs(dy)) > slop) {
                        main.removeCallbacks(hold)
                        press = if (abs(dx) > slop || dy < 0) Press.DRAG else Press.OVER
                    }
                    if (press == Press.DRAG && followsFinger) {
                        v.translationX = dx
                        v.translationY = minOf(0f, dy)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(hold)
                    val up = e.actionMasked == MotionEvent.ACTION_UP
                    val far = abs(dx) > SWIPE_DP * dp || (-dy > abs(dx) && -dy > minOf(SWIPE_DP * dp, downY / 2))
                    when {
                        press == Press.DRAG && up && far -> onSwipe(dx, dy)
                        press == Press.DRAG -> o.motion.settle(v)
                        press == Press.DOWN && up -> v.performClick()
                    }
                    press = Press.OVER
                }
            }
            return true
        }
    }

    companion object {
        /** How many badges the row shows before its "+N" pill. */
        const val MAX_BADGES = 3
        const val MARGIN_DP = 16f
        /** A badge that has no value: its title, larger. */
        const val TITLE_ALONE_SP = 15f
        const val TITLE_ALONE_MAX_DP = 180f
        /** A title or value cut short keeps this much. */
        const val MIN_TITLE_DP = 40f
        /** What a row of badges leaves free at each side of a small screen, where the dashboard has its title. */
        const val TITLE_ROOM_DP = 96f
        /** The longest name in a [column], which still leaves the title of the card below free on a 480 px panel. */
        const val COLUMN_NAME_MAX_DP = 128f
        /** Before the room in "Pasta · Kitchen", with a no-break space: the Timers in every room blueprint puts it there (#5424). */
        const val ROOM_MARK = "\u00a0· "
        /** The card goes beside the timers' dock, or over it, rather than have less than this under it. */
        const val MIN_CARD_DP = 200f
        /** Sideways this far, or up, hides a badge or collapses the card ([Swipe]). */
        const val SWIPE_DP = 72f
        const val COLLAPSE_MS = 15_000L
        const val TICK_MS = 1_000L
    }
}
