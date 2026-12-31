/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.ui.ChoiceTile
import dev.glassworks.ui.FlowRow

/**
 * A step's words and choices beside the stack (#1878): a heading, a line, the step's own view and its status line, with the
 * buttons under them. It all sits in the middle of the room it has, or begins at its top ([fromTop]). When it doesn't fit,
 * what's over the buttons scrolls and the buttons stay; with big letters on a small screen, where the buttons alone would
 * take the room, they scroll with the rest. Main thread.
 */
internal class SetupColumn(context: Context, rows: List<View>, buttons: List<View>) : ViewGroup(context) {
    private val dp = resources.displayMetrics.density
    private fun px(v: Float) = (v * dp).toInt()

    private val rows = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        rows.forEach { v -> if (v.layoutParams == null) addView(v, LinearLayout.LayoutParams(-1, -2)) else addView(v) }
    }
    // The last one is "More": it stands at the other end.
    private val foot = FlowRow(context, px(BUTTON_GAP), px(2f)).apply { buttons.forEach { addView(it) }; last = buttons.last().apply { (this as? TextView)?.gravity = Gravity.CENTER_VERTICAL or Gravity.END } }
    private val words = Words(context)
    private val scroll = ScrollView(context).apply {
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(px(40f)) // what scrolls is gone before the button
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        clipChildren = false
        addView(words, FrameLayout.LayoutParams(-1, -2))
    }

    /** A line that may go where there's too little room: the rest says it too. */
    var spare: View? = null
        set(v) { if (field !== v) { spare(false); field = v; requestLayout() } }

    /** With one, [spare] only goes where this would be under the edge or in what fades there. */
    var inSight: View? = null
        set(v) { if (field !== v) { field = v; requestLayout() } }

    /** Hears that [spare] goes, or is back: what it said may stand elsewhere meanwhile. */
    var onSpare: (gone: Boolean) -> Unit = {}

    /** Its own margin, while it's gone. */
    private var spared = IntArray(0)

    private fun spare(gone: Boolean) {
        val p = spare?.layoutParams as? LinearLayout.LayoutParams ?: return
        if (gone == spared.isNotEmpty()) return
        if (gone) { spared = intArrayOf(p.topMargin); p.topMargin = 0; p.height = 0 } else { p.topMargin = spared[0]; p.height = -2; spared = IntArray(0) }
        spare?.layoutParams = p
        onSpare(gone)
    }

    /** On a small screen the buttons come closer before anything scrolls; beside the stack on a large one the gap is always the same. */
    private val least get() = if (fromTop || tight) TIGHT_GAP else FOOT_GAP

    /** The words have the narrow place beside what's held up on a small screen, or what the keyboard leaves. */
    var tight = false
        set(v) { if (field != v) { field = v; requestLayout() } }

    /** What's between the words and the buttons. */
    private var gap = 0

    /** The buttons go with what scrolls: there's no room for them to stay. */
    private var footScrolls = false

    /** What's over the buttons doesn't fit, and scrolls. */
    val scrolls: Boolean get() = scroll.canScrollVertically(1) || scroll.canScrollVertically(-1)

    /** The words stand under the stack: they begin right there. */
    var fromTop = false
        set(v) { if (field != v) { field = v; requestLayout() } }

    /** Everything in the middle: setup's last scene. */
    var centered: Boolean
        get() = foot.centered
        set(v) { foot.centered = v }

    /** What comes in on its own, from the top down: each line of words, each tile of a choice, the buttons. */
    val parts: List<View> get() {
        fun shown(g: ViewGroup) = (0 until g.childCount).map(g::getChildAt).filter { it.visibility == View.VISIBLE }
        val all = ArrayList<View>()
        for (v in shown(rows)) {
            val own = (v as? ViewGroup)?.let(::shown)?.singleOrNull() as? ViewGroup
            val tiles = own?.let(::shown)
            if (tiles != null && tiles.isNotEmpty() && tiles.all { it is ChoiceTile }) all += tiles else all += v
        }
        if (foot.shown()) all += foot
        return all
    }

    init {
        clipChildren = false
        addView(scroll)
        addView(foot)
    }

    // A new heading starts at the top after ScrollView restores focus at its new height.
    fun toTop() { anew = true; requestLayout() }

    private var anew = false

    /** What the next layout brings into view. */
    private var reveals: View? = null

    /** What went wrong is said under the list or the field, which a small screen may end before: it scrolls there. */
    fun reveal(v: View) { reveals = v; requestLayout() }

    private fun reveal() {
        if (anew) scroll.scrollTo(0, 0)
        anew = false
        val v = reveals ?: return
        reveals = null
        if (!v.isShown || !scrolls) return
        val at = android.graphics.Rect(0, 0, v.width, v.height).also { scroll.offsetDescendantRectToMyCoords(v, it) }
        // Above what the edge fades. At the very end nothing does.
        val y = (at.bottom + scroll.verticalFadingEdgeLength - scroll.height).coerceAtMost(words.measuredHeight - scroll.height)
        if (y > scroll.scrollY) scroll.scrollTo(0, y)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        foot.measure(exactly(w), free)
        val buttons = foot.shown()
        rows.measure(exactly(w), free)
        fun fits(gap: Int) = rows.measuredHeight + (if (buttons) gap + foot.measuredHeight else 0) <= h
        // What the rest says too goes before anything has to scroll.
        if (spared.isNotEmpty()) { spare(false); rows.measure(exactly(w), free) }
        fun under(gap: Int) = if (buttons) gap + foot.measuredHeight else 0
        fun footGoes(gap: Int) = buttons && h - under(gap) < px(LEAST_ROOM)
        if (!fits(px(least)) && spare != null && !seen(if (footGoes(px(least))) h else (h - under(px(least))).coerceAtLeast(0))) { spare(true); rows.measure(exactly(w), free) }
        gap = if (!buttons) 0 else if (fits(px(FOOT_GAP))) px(FOOT_GAP) else px(least)
        footScrolls = footGoes(gap)
        val home: ViewGroup = if (footScrolls) words else this
        if (foot.parent !== home) { (foot.parent as ViewGroup).removeView(foot); home.addView(foot) }
        val room = if (footScrolls) h else (h - under(gap)).coerceAtLeast(0)
        words.footGap = gap
        words.measure(exactly(w), free)
        scroll.measure(exactly(w), exactly(minOf(words.measuredHeight, room)))
        setMeasuredDimension(w, h)
    }

    /** [inSight] ends over what fades in [room], with the rows as they were just measured. */
    private fun seen(room: Int): Boolean {
        val end = end(inSight ?: return false) ?: return true // its step drew it anew, and says so next
        return end <= room - scroll.verticalFadingEdgeLength
    }

    /**
     * Where [v] ends in the rows, from what was measured: laying them out for that would move what has the focus, or
     * scrolls on its own. In a group that places its views another way, that's the group's end. Null when it isn't in them.
     */
    internal fun end(v: View): Int? {
        var at = v
        var end = v.measuredHeight
        while (at !== rows) {
            val group = at.parent as? ViewGroup ?: return null
            end = top(at, group)?.plus(end) ?: group.measuredHeight
            at = group
        }
        return end
    }

    private fun top(v: View, group: ViewGroup): Int? {
        val lp = v.layoutParams as? LinearLayout.LayoutParams ?: return null
        val top = group.paddingTop + lp.topMargin
        if ((group as? LinearLayout ?: return null).orientation == LinearLayout.HORIZONTAL) return top.takeIf { lp.gravity == Gravity.TOP }
        return top + (0 until group.indexOfChild(v)).map(group::getChildAt).filter { it.visibility != View.GONE }
            .sumOf { val p = it.layoutParams as MarginLayoutParams; p.topMargin + it.measuredHeight + p.bottomMargin }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val under = if (footScrolls || !foot.shown()) 0 else foot.measuredHeight + gap
        val top = if (fromTop) 0 else ((b - t - scroll.measuredHeight - under) / 2).coerceAtLeast(0)
        // Resizing scrolls the focused field into view. Finish here or its animation can scroll the next scene.
        scroll.isSmoothScrollingEnabled = false
        scroll.layout(0, top, r - l, top + scroll.measuredHeight)
        scroll.isSmoothScrollingEnabled = true
        // What scrolls ends at the buttons. What doesn't may go past its edges on its way in.
        clipChildren = words.measuredHeight > scroll.measuredHeight
        if (!footScrolls) (top + scroll.measuredHeight + gap).let { y -> foot.layout(0, y, r - l, y + foot.measuredHeight) }
        reveal()
    }

    /** What scrolls: the rows, and the buttons where there's no room for them to stay. */
    private inner class Words(context: Context) : ViewGroup(context) {
        var footGap = 0

        init { clipChildren = false; addView(rows) }

        private val withFoot get() = foot.parent === this

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            rows.measure(exactly(w), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            setMeasuredDimension(w, rows.measuredHeight + if (withFoot) footGap + foot.measuredHeight else 0)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            rows.layout(0, 0, r - l, rows.measuredHeight)
            if (withFoot) foot.layout(0, rows.measuredHeight + footGap, r - l, rows.measuredHeight + footGap + foot.measuredHeight)
        }
    }

    companion object {
        private const val FOOT_GAP = 22f
        private const val TIGHT_GAP = 10f
        private const val BUTTON_GAP = 22f
        /** The least room over the buttons that keeps them where they are. */
        private const val LEAST_ROOM = 150f

        private fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
        private fun ViewGroup.shown() = (0 until childCount).any { getChildAt(it).visibility != View.GONE }
    }
}
