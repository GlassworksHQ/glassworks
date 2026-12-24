/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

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
 * the top centre, or, after a tap, the one activity expanded in a card at the same spot.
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

    private fun rebuild() {
        val scrolled = scroller?.scrollY ?: 0
        stale = false
        removeAllViews()
        targets.clear()
        clocks.clear()
        scroller = null
        val expanded = badges.firstOrNull { it.activity == expandedActivity }
        val space = if (badges.isEmpty()) null else o.liveSpace(expanded != null)
        visibility = if (space == null) GONE else VISIBLE
        if (space != null) {
            val room = o.screenW() - space.left - space.right - 2 * px(MARGIN_DP)
            val v = if (expanded != null) card(expanded) else row(room)
            if (expanded != null) targets += v
            val w = if (expanded != null) MeasureSpec.makeMeasureSpec(minOf(px(NotificationOverlay.CARD_DP), room), MeasureSpec.EXACTLY) else MeasureSpec.UNSPECIFIED
            v.measure(w, MeasureSpec.makeMeasureSpec(o.screenH() - space.top - px(MARGIN_DP), MeasureSpec.AT_MOST))
            naturalW = v.measuredWidth
            naturalH = v.measuredHeight
            addView(v, LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            place()
            scroller?.takeIf { scrolled > 0 }?.let { s -> s.post { s.scrollTo(0, scrolled) } }
        }
        scheduleTick()
    }

    /**
     * Sets where the row or the card stays: below the timers' dock when it is in the way at the top, above it when it
     * is lower down. A dock that leaves too little there (a board of many timers) gets the card beside it, narrower if
     * need be, and is covered only when neither side has the room. The badges wait instead: the timers are being used.
     */
    fun place() {
        val v = getChildAt(0) ?: return
        val card = expandedActivity != null
        val space = o.liveSpace(card) ?: return
        val w = o.screenW()
        val h = o.screenH()
        val margin = px(MARGIN_DP)
        var left = space.left
        var top = space.top
        var right = space.right
        var bottom = margin
        var fits = true
        val x = left + (w - left - right - naturalW) / 2
        o.keepClear?.takeIf { it.left < x + naturalW && it.right > x }?.let { dock ->
            if (dock.centerY() >= h / 2f) bottom = maxOf(bottom, h - dock.top.toInt() + px(GAP_DP))
            else if (dock.top < top + naturalH && dock.bottom > top) top = dock.bottom.toInt() + px(GAP_DP)
            if (h - top - bottom < minOf(naturalH, px(MIN_CARD_DP))) {
                fits = card
                top = space.top
                bottom = margin
                // The pill at the right took the same room at the left, to keep the card centred: beside the dock it isn't.
                val atLeft = dock.left.toInt()
                val atRight = w - right - dock.right.toInt()
                if (card && maxOf(atLeft, atRight) - 2 * margin >= px(NotificationOverlay.LIVE_MIN_DP)) {
                    if (atLeft >= atRight) { left = 0; right = w - dock.left.toInt() } else left = dock.right.toInt()
                }
            }
        }
        val shown = if (fits) VISIBLE else INVISIBLE
        if (v.visibility != shown) {
            v.visibility = shown
            // No clock steps while nobody sees it; back on screen, they catch up at once.
            main.removeCallbacks(tick)
            if (fits) main.post(tick)
        }
        // Padding, not margins: the row stays centred in what is free as its clocks get narrower.
        setPadding(left, 0, right, 0)
        val width = if (card) minOf(naturalW, w - left - right - 2 * margin) else -2
        val p = v.layoutParams as LayoutParams
        if (p.topMargin == top && p.bottomMargin == bottom && p.width == width) return
        p.topMargin = top
        p.bottomMargin = bottom
        p.width = width
        v.requestLayout()
    }

    // ------------------------------------------------------------------ the row

    /** The badges in one row at most [room] px wide. */
    private fun row(room: Int): View {
        val gap = px(GlassPill.BETWEEN_DP)
        val pills = badges.take(MAX_BADGES).map(::badge)
        val more = plus(badges.size)
        for (v in pills + more) v.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        fun width(k: Int) = pills.take(k).sumOf { it.measuredWidth } + gap * (k - 1) + if (badges.size > k) gap + more.measuredWidth else 0
        var k = pills.size
        while (k > 1 && width(k) > room) k--
        if (k == 1) shrink(pills[0], width(1) - room)
        // A badge that didn't fit isn't drawn: its clock doesn't step.
        clocks.removeAll { (pill, _) -> pill in pills.drop(k) }
        targets += pills.take(k)
        if (badges.size > k) targets += plus(badges.size - k)
        return LinearLayout(context).apply {
            clipChildren = false
            targets.forEachIndexed { i, v -> addView(v, LinearLayout.LayoutParams(-2, -2).apply { if (i > 0) marginStart = gap }) }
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

    private fun badge(e: Entry): LinearLayout = LinearLayout(context).apply {
        val l = e.notification.live!!
        val title = e.notification.title.ifEmpty { e.notification.message }
        val value = valueText(e)
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        onPill(l.progress)
        addView(if (value == null) g.text(TITLE_ALONE_SP, weight = Inter.MEDIUM).apply { text = title; maxWidth = px(TITLE_ALONE_MAX_DP); oneLine() }
        else g.text(GlassPill.NAME_SP, g.colors.mu, Inter.MEDIUM).apply {
            text = title.uppercase(Language.locale)
            letterSpacing = GlassPill.NAME_SPACING
            maxWidth = px(GlassPill.NAME_MAX_DP)
            oneLine()
        })
        contentDescription = listOfNotNull(title, value).joinToString(", ")
        if (value != null) {
            val tv = valueView(value, if (value.length > GlassPill.VALUE_LONG) GlassPill.VALUE_LONG_SP else GlassPill.VALUE_SP)
            addView(tv, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(GlassPill.GAP_DP) })
            if (l.clock != null) clocks += this to {
                step(tv, valueText(e)).also { contentDescription = "$title, ${tv.text}" }
            }
        }
        if (o.touch) {
            setOnClickListener { expand(e) }
            setOnLongClickListener {
                val entity = current(e)?.notification?.live?.entityId
                if (entity != null) o.onMoreInfo?.invoke(entity) else expand(e)
                true
            }
            setOnTouchListener(Swipe(this) { current(e)?.let { o.hub.dismiss(it.id) } })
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
        minimumHeight = px(GlassPill.HEIGHT_DP)
        background = Pill(dp, o.look, progress)
        elevation = 6 * dp
        val side = px(GlassPill.PAD_H_DP)
        if (progress == null) setPadding(side, 0, side, 0) else setPadding(side, px(2f), side, px(GlassPill.BAR_RESERVE_DP))
    }

    // ------------------------------------------------------------------ the card

    /** Only a tap expands one, so the card always has its close, its buttons and its swipe. */
    private fun card(e: Entry): View = ExpandedCard(context).apply {
        val n = e.notification
        val l = n.live!!
        orientation = LinearLayout.VERTICAL
        background = o.glassBg(24f)
        elevation = 12 * dp
        setPadding(px(20f), px(16f), px(20f), px(18f))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val label = notificationText("notifications.live") + "  ·  " + NotificationsDefinition.ago(o.now() - e.postedAt)
            addView(g.label(label).apply { setTextColor(g.colors.fa) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(g.text(22f, g.colors.mu, Inter.LIGHT).apply {
                text = "×"
                contentDescription = notificationText("notifications.collapse")
                setPadding(px(10f), 0, 0, 0)
                setOnClickListener { collapse() }
            })
        })
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        if (n.title.isNotEmpty()) body.addView(g.text(19f, weight = Inter.MEDIUM).apply { text = n.title }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })
        if (n.message.isNotEmpty()) body.addView(g.text(15.5f, g.colors.mu).apply { text = n.message; setLineSpacing(0f, 1.2f) },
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
            addView(NotificationOverlay.ButtonRows(context, px(8f), equalWhenPossible = true).apply {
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
        if (clocks.isNotEmpty() && o.canTick() && getChildAt(0)?.visibility == VISIBLE) main.postDelayed(tick, TICK_MS)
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

    /** A badge's glass: the timers' pill, lit from the top edge the badges are at. */
    private class Pill(dp: Float, private val look: OverlayLook, private val progress: Float?) : Drawable() {
        private val pill = GlassPill(dp)
        private val radius = GlassPill.RADIUS_DP * dp

        override fun draw(c: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            pill.glass(c, w, h, look, fromTop = true)
            pill.rim(c, w, h, look)
            progress?.let { pill.bar(c, w, h, look, it) }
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
        private val swipe = Swipe(this, ::collapse)
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { downX = e.rawX; downY = e.rawY }
            if (e.actionMasked != MotionEvent.ACTION_MOVE) return false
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
     * A touch on [view]: a drag sideways or up follows the finger, and past [SWIPE_DP] runs [onSwipe]; short of that it
     * springs back. Up, half the way to the screen's edge is enough: a badge is nearer to it than [SWIPE_DP]. One that
     * doesn't move is a click, or a long click when held.
     */
    private inner class Swipe(private val view: View, private val onSwipe: () -> Unit) : OnTouchListener {
        private val slop = ViewConfiguration.get(view.context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var press = Press.OVER
        private val hold = Runnable { if (view.performLongClick()) press = Press.OVER }

        /** The gesture that began at ([x], [y]) on something inside [view] turned out to be a swipe. */
        fun takeOver(x: Float, y: Float) {
            downX = x
            downY = y
            press = Press.DRAG
        }

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            val dx = e.rawX - downX
            val dy = e.rawY - downY
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    press = Press.DOWN
                    main.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    if (press == Press.DOWN && maxOf(abs(dx), abs(dy)) > slop) {
                        main.removeCallbacks(hold)
                        press = if (abs(dx) > slop || dy < 0) Press.DRAG else Press.OVER
                    }
                    if (press == Press.DRAG) {
                        v.translationX = dx
                        v.translationY = minOf(0f, dy)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(hold)
                    val up = e.actionMasked == MotionEvent.ACTION_UP
                    val far = abs(dx) > SWIPE_DP * dp || (-dy > abs(dx) && -dy > minOf(SWIPE_DP * dp, downY / 2))
                    when {
                        press == Press.DRAG && up && far -> onSwipe()
                        press == Press.DRAG -> v.animate().translationX(0f).translationY(0f).setDuration(SPRING_MS)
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
        const val GAP_DP = 8f
        /** A badge that has no value: its title, larger. */
        const val TITLE_ALONE_SP = 15f
        const val TITLE_ALONE_MAX_DP = 180f
        /** A title or value cut short keeps this much. */
        const val MIN_TITLE_DP = 40f
        /** The card goes beside the timers' dock, or over it, rather than have less than this under it. */
        const val MIN_CARD_DP = 200f
        /** Sideways this far, or up, hides a badge or collapses the card ([Swipe]). */
        const val SWIPE_DP = 72f
        const val COLLAPSE_MS = 15_000L
        const val TICK_MS = 1_000L
        const val SPRING_MS = 160L
    }
}
