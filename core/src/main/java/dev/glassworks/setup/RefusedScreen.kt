/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.FocusFinder
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.platform.PaneTitle
import dev.glassworks.platform.Platform
import dev.glassworks.pocket.Hush
import dev.glassworks.pocket.saysButton
import dev.glassworks.ui.Glass

/**
 * Home Assistant refuses this account (#4789): that as the heading, its reason under it, then the two ways on. A panel's
 * connecting screen ([LoadingOverlay]) and Pocket's loading screen show the same one.
 *
 * The reason is partly Home Assistant's own words, so it may be long. Where it's tight the [picture] gives way first, then
 * the text gets a little smaller, and what still doesn't fit scrolls: nothing is ever cut off.
 *
 * @param picture over the heading. Without one this is only as high as its words, and whoever shows it has the picture.
 */
@SuppressLint("ViewConstructor")
internal class RefusedScreen(context: Context, private val picture: View? = null) : ScrollView(context) {
    var onRetry: () -> Unit = {}
    var onSwitch: () -> Unit = {}
    var onOther: () -> Unit = {}

    /** Something else is open over this, and keeps the focus. */
    var covered: () -> Boolean = { false }

    private val g = Glass(context)
    private val heading = g.heading(SIZES[0].heading).apply { gravity = Gravity.CENTER; PaneTitle.heading(this) }
    private val reason = g.text(SIZES[0].reason, Glass.TX).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.25f) }
    private val retry = g.ghost("").apply { setOnClickListener { if (live) onRetry() } }
    private val switch = g.ghost("").apply { setOnClickListener { if (live) onSwitch() } }

    /** A third way, quieter than the two. */
    private val other = g.plain("").apply { visibility = GONE; setOnClickListener { if (live) onOther() } }
    private val buttons = listOf(retry, switch, other).onEach {
        it.saysButton()
        it.minimumHeight = g.px(TOUCH_DP)
        it.foreground = ring()
        it.isEnabled = false // until it's [live]
    }
    private val row = LinearLayout(context).apply { gravity = Gravity.CENTER; addView(retry, wrap()); addView(switch, wrap()) }
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        picture?.let { addView(it, LinearLayout.LayoutParams(0, 0)) }
        addView(heading, LinearLayout.LayoutParams(-1, -2))
        addView(reason, LinearLayout.LayoutParams(-1, -2))
        addView(row, wrap())
        addView(other, wrap())
    }

    init {
        isFillViewport = true
        isScrollbarFadingEnabled = false // there only if there's more to read
        isFocusable = false // its buttons are the stops for a keyboard, [takeFocus] aside
        descendantFocusability = FOCUS_BEFORE_DESCENDANTS
        Platform.noFocusHighlight(this)
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(column, LayoutParams(-1, -2))
    }

    private fun wrap() = LinearLayout.LayoutParams(-2, -2)

    /** Where a keyboard or a remote is. */
    private fun ring() = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
            cornerRadius = 999f
            setColor(Color.TRANSPARENT)
            setStroke(g.px(RING_DP), Glass.TX)
        })
    }

    /** Sets the words, and whether what's wrong is news: TalkBack says it then ([announce]). */
    fun say(title: String, why: String, retry: String, switch: String): Boolean {
        val news = heading.text.toString() != title || reason.text.toString() != why
        for ((v, words) in listOf(heading to title, reason to why, this.retry to retry, this.switch to switch)) set(v, words)
        return news
    }

    /** What the third way says, or "" for none. Not [offered], it keeps its room. */
    fun other(words: String, offered: Boolean) {
        set(other, words)
        val seen = if (words.isEmpty()) GONE else if (offered) VISIBLE else INVISIBLE
        if (other.visibility != seen) { other.visibility = seen; fitted = null }
    }

    private fun set(v: TextView, words: String) {
        if (v.text.toString() == words) return
        v.text = words
        fitted = null
    }

    /**
     * As this [comes] up, or says something else, it's at its first word and TalkBack says what's wrong: now, or once it's
     * in sight and [live]. As it comes up, TalkBack's focus starts at the heading too, and a keyboard's as [takeFocus] has it.
     */
    fun announce(comes: Boolean = true) {
        scrollTo(0, 0)
        unsaid = true
        arrives = arrives || comes
        removeCallbacks(spoken)
        post(spoken)
    }

    private var unsaid = false
    private var arrives = false
    private val spoken = Runnable {
        if (!unsaid || !live || !isShown || !isLaidOut || isLayoutRequested) return@Runnable
        unsaid = false
        val heard = arrives && !covered() && arrive()
        arrives = false
        announceForAccessibility(if (heard) reason.text else "${heading.text}. ${reason.text}")
    }

    /** Whether TalkBack is at the heading now, and so reads it. */
    private fun arrive(): Boolean {
        takeFocus()
        return heading.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }

    /**
     * A keyboard starts at the first button. Where that would scroll the words away before anyone has read them it starts
     * at the screen itself, and the arrows and Tab go on from there.
     */
    private fun takeFocus(): Boolean {
        if (isInTouchMode || !isLaidOut || isLayoutRequested) return false
        if (!canScrollVertically(1) && !canScrollVertically(-1)) return retry.requestFocus()
        isFocusable = true
        return requestFocus()
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) isFocusable = false
    }

    /** Android would hand the focus of [v] straight on, to the first button or to [v] again. */
    private fun drop(v: View) {
        val all = parent?.parent as? ViewGroup ?: return
        val before = all.descendantFocusability
        all.descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        v.clearFocus()
        all.descendantFocusability = before
    }

    private fun sayLater() { if (unsaid) { removeCallbacks(spoken); post(spoken) } }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        sayLater()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) sayLater()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (live) { keep(true); sayLater() }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(spoken)
        keep(false)
        super.onDetachedFromWindow()
    }

    /**
     * It's in sight and about what's so: its buttons take a tap, it speaks, and the focus stays on it. Not while it comes
     * up under another picture, nor from the moment it starts to leave.
     */
    var live = false
        set(on) {
            if (field == on) return
            field = on
            for (b in buttons) b.isEnabled = on
            if (isAttachedToWindow) keep(on)
            if (on) sayLater() else removeCallbacks(spoken)
        }

    /** Nothing under this screen is read out or takes the focus: not a page that comes to be there meanwhile, either. */
    private var hushed: Pair<List<View>, Hush>? = null
    private val watch = ViewTreeObserver.OnGlobalLayoutListener { hush() }
    private val strays = ViewTreeObserver.OnGlobalFocusChangeListener { was, now ->
        if (now == null || !isUnder(now)) return@OnGlobalFocusChangeListener
        // Back to where it was: here, or on what's open over this.
        val back = was?.takeIf { it !== this && it.isShown && !isUnder(it) && (covered() || isIn(it, this)) }
        if (back?.requestFocus() != true && !takeFocus()) drop(now)
    }

    private fun isIn(v: View, all: Any) = generateSequence<Any>(v) { (it as? View)?.parent }.any { it === all }

    /** What this stands on counts too: that takes every tap, and so a keyboard would stop there, at nothing. */
    private fun isUnder(v: View) = v === parent || hushed?.first.orEmpty().any { isIn(v, it) }

    private fun keep(on: Boolean) {
        viewTreeObserver.run {
            removeOnGlobalLayoutListener(watch)
            removeOnGlobalFocusChangeListener(strays)
            if (on) { addOnGlobalLayoutListener(watch); addOnGlobalFocusChangeListener(strays) }
        }
        if (on) return hush()
        hushed?.second?.end()
        hushed = null
    }

    private fun hush() {
        val screen = parent as? View
        val all = screen?.parent as? ViewGroup ?: return
        val under = (0 until all.indexOfChild(screen)).map(all::getChildAt)
        if (under == hushed?.first) return
        hushed?.second?.end()
        hushed = under to Hush(under)
        for (v in under) v.findFocus()?.let { drop(it); if (!arrives && !covered()) takeFocus() }
    }

    /** Around this screen first, then on to what lies over it. Never to what's under it. */
    override fun focusSearch(focused: View?, direction: Int): View? {
        val inside = FocusFinder.getInstance().findNextFocus(this, focused, direction)
        // Tab goes round and round in here by itself.
        val step = buttons.indexOf(inside) - buttons.indexOf(focused)
        if (inside != null && !(direction == FOCUS_FORWARD && step <= 0) && !(direction == FOCUS_BACKWARD && step >= 0)) return inside
        var next = super.focusSearch(focused, direction)
        // A browser engine's page takes the focus itself, hushed or not.
        repeat(1 + hushed?.first.orEmpty().size) { next = next?.let { if (isUnder(it)) super.focusSearch(it, direction) else it } }
        return next?.takeUnless(::isUnder) ?: inside ?: focused
    }

    /** Keeps clear of Android's bars and the cutout. The same on the left and the right, so it stays in the middle. */
    fun keepClear(left: Int, top: Int, right: Int, bottom: Int) {
        val side = maxOf(left, right)
        if (paddingLeft == side && paddingTop == top && paddingRight == side && paddingBottom == bottom) return
        fitted = null
        setPadding(side, top, side, bottom)
    }

    // ---- sizes

    private class Size(val heading: Float, val reason: Float)

    /** The room the sizes below were picked for: picked again only for another one or other words, as each pick asks for a new layout. */
    private var fitted: Pair<Int, Int>? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val h = MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom
        if (w > 0 && h > 0 && fitted != w to h) {
            fit(w, h)
            fitted = w to h
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun fit(w: Int, h: Int) {
        val small = maxOf(w, h) < g.px(SMALL_DP)
        val room = minOf(g.px(WIDEST_DP), w - 2 * g.px(SIDE_DP)).coerceAtLeast(0)
        val edge = if (picture == null) 0 else g.px(EDGE_DP)
        column.setPaddingRelative((w - room) / 2, edge, (w - room) / 2, edge)
        // Side by side where both fit, else one under the other.
        val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (b in buttons) { b.maxWidth = room; b.measure(any, any) }
        val beside = retry.measuredWidth + switch.measuredWidth + g.px(BETWEEN_DP) <= room
        row.orientation = if (beside) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        gap(switch, if (beside) 0f else BETWEEN_DP)
        (switch.layoutParams as LinearLayout.LayoutParams).run {
            marginStart = if (beside) g.px(BETWEEN_DP) else 0
            resolveLayoutDirection(this@RefusedScreen.layoutDirection) // Android does that only when it's given new ones, and the row may not know its own yet
        }
        gap(reason, 12f)
        gap(row, if (small) 22f else 28f)
        gap(other, 8f)
        picture(0, 0f)
        for (size in if (small) SIZES.drop(1) else SIZES) {
            heading.textSize = size.heading
            reason.textSize = size.reason
            if (high(w) <= h) break
        }
        val under = if (small) 14f else 18f
        val side = minOf(g.px(if (small) 104f else 132f), h - high(w) - g.px(under))
        if (side >= g.px(LEAST_PICTURE_DP)) picture(side, under)
        column.forceLayout()
    }

    private fun high(w: Int): Int {
        for (v in listOf(heading, reason, row, column)) v.forceLayout()
        column.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        return column.measuredHeight
    }

    private fun gap(v: View, over: Float) { (v.layoutParams as LinearLayout.LayoutParams).topMargin = g.px(over) }

    private fun picture(side: Int, under: Float) {
        (picture?.layoutParams as LinearLayout.LayoutParams? ?: return).apply { width = side; height = side; bottomMargin = g.px(under) }
    }

    private companion object {
        /** As drawn, as drawn for a small square panel, and two for more words than these have room for. */
        val SIZES = listOf(Size(36f, 19f), Size(30f, 17f), Size(28f, 15f), Size(26f, 14f))
        const val SMALL_DP = 600f
        const val WIDEST_DP = 620f
        const val SIDE_DP = 28f
        const val EDGE_DP = 12f
        const val BETWEEN_DP = 12f
        const val LEAST_PICTURE_DP = 48f
        const val TOUCH_DP = 48f
        const val RING_DP = 2f
    }
}
