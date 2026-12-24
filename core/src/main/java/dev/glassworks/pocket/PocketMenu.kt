/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.FocusFinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import dev.glassworks.engine.SidebarPlace
import dev.glassworks.ui.Motion

/**
 * Glassworks Pocket's settings, where someone asked for them: over Home Assistant's own sidebar, exactly as wide, sliding
 * in from its inner edge as its next page while the sidebar's rows move aside. With no sidebar to go over (Home Assistant's
 * page in the browser, or the rail of icons) it's a drawer of its own, over a dimmed page. Main thread.
 */
internal class PocketMenu(context: Context) : FrameLayout(context) {
    private val dp = resources.displayMetrics.density

    /** As wide as what it covers: cuts the page off at the sidebar's edge as it slides. */
    private val frame = object : FrameLayout(context) {
        /** A tap between the page's rows isn't one beside it. Not clickable: that would make it a stop for the keyboard and TalkBack. */
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent) = true
    }
    private var page: View? = null
    private var place: SidebarPlace? = null
    private var overSidebar = false
    private var animator: ValueAnimator? = null

    /** 0 out of sight, 1 in place. */
    private var progress = 0f

    /** It leaves with the sidebar under it, and not back into it: from this [progress] and this far into its slide in. */
    private var leaving = false
    private var leftAt = 1f
    private var leftFrom = 0f

    /** What's behind it, with what each was before: silent for TalkBack meanwhile, and no place for the keyboard to land. */
    private class Hushed(val view: View, val accessibility: Int, val focusability: Int?)
    private var hushed = emptyList<Hushed>()

    val isOpen get() = page != null && target > 0f
    private var target = 0f

    init {
        visibility = INVISIBLE // never GONE: laid out while it's closed, it knows its size as it opens
        addView(frame)
        setOnClickListener { dismiss() }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Shows [content] in [from], the sidebar it was asked for in; null when that's on Home Assistant's own page. */
    fun open(content: View, from: SidebarPlace?) {
        if (isOpen) return
        finish()
        place = from
        overSidebar = from != null && from.view.width >= MIN_SIDEBAR_DP * dp
        page = content
        frame.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        leaving = false
        progress = 0f
        visibility = VISIBLE
        hush()
        arrange()
        move(1f, SLIDE_MS)
        if (!isInTouchMode) content.requestFocus()
    }

    /** One step back: into the sidebar it came from, or away. True when it was open. */
    fun back(): Boolean {
        if (!isOpen) return false
        move(0f, SLIDE_MS)
        return true
    }

    /** Away, and the sidebar under it too. */
    fun dismiss() {
        if (!isOpen) return
        // A sidebar that stays beside the page has nowhere to go: back into it then.
        if (place?.close?.invoke() == false && overSidebar) { back(); return }
        leaving = true
        leftAt = progress
        leftFrom = page?.translationX ?: 0f
        move(0f, LEAVE_MS)
    }

    /** Gone at once: the page under it went. */
    fun finish() {
        val running = animator
        animator = null
        running?.cancel()
        place?.view?.translationX = 0f
        place = null
        page = null
        target = 0f
        frame.removeAllViews()
        for (h in hushed) {
            h.view.importantForAccessibility = h.accessibility
            h.focusability?.let { (h.view as ViewGroup).descendantFocusability = it }
        }
        hushed = emptyList()
        visibility = INVISIBLE
    }

    private fun move(to: Float, ms: Long) {
        target = to
        val old = animator
        animator = null
        old?.cancel()
        if (!Motion.animatorsOn(context) || !isLaidOut) return settle()
        animator = ValueAnimator.ofFloat(progress, to).apply {
            duration = ms
            interpolator = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)
            addUpdateListener { if (animator === it) { progress = it.animatedValue as Float; draw() } }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { if (animator === animation) { animator = null; settle() } }
            })
            start()
        }
    }

    private fun settle() {
        progress = target
        if (target == 0f) finish() else draw()
    }

    private val rtl get() = (place?.view ?: this).layoutDirection == LAYOUT_DIRECTION_RTL

    private fun arrange() {
        val room = (parent as? View)?.let { it.width - it.paddingLeft - it.paddingRight } ?: 0
        val under = place?.view?.takeIf { overSidebar }
        val width = under?.width ?: minOf((OWN_WIDTH_DP * dp).toInt(), if (room > 0) (room * 0.88f).toInt() else Int.MAX_VALUE)
        val left = when {
            // Where it's going to be: it may still be sliding in.
            under != null -> intArrayOf(0, 0).also(under::getLocationInWindow)[0] - under.translationX.toInt() - intArrayOf(0, 0).also((parent as View)::getLocationInWindow)[0] - (parent as View).paddingLeft
            rtl -> room - width
            else -> 0
        }
        frame.layoutParams = LayoutParams(width, LayoutParams.MATCH_PARENT, Gravity.LEFT).apply { leftMargin = left }
        draw()
    }

    private fun draw() {
        val width = frame.layoutParams.width.toFloat()
        val side = if (rtl) -1f else 1f
        if (!overSidebar) {
            frame.translationX = -side * width * (1f - progress) // from the screen's edge, as a drawer
        } else if (leaving) {
            val left = if (leftAt > 0f) progress / leftAt else 0f
            frame.translationX = -side * width * (1f - left)
            page?.translationX = leftFrom * left
        } else {
            frame.translationX = 0f
            page?.translationX = side * width * (1f - progress) // from the sidebar's inner edge, as its next page
        }
        if (overSidebar && !leaving) place?.view?.translationX = -side * ASIDE * width * progress
        // Over an open drawer the page is dimmed already.
        setBackgroundColor(if (overSidebar) Color.TRANSPARENT else (DIM * progress).toInt() shl 24)
    }

    private fun hush() {
        val beside = (parent as? ViewGroup)?.let { p -> (0 until p.childCount).map(p::getChildAt).filter { it !== this } }.orEmpty()
        hushed = beside.map { Hushed(it, it.importantForAccessibility, (it as? ViewGroup)?.descendantFocusability) }
        for (view in beside) {
            view.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            // The sidebar draws its rows again as Home Assistant changes, and would take the focus with them.
            (view as? ViewGroup)?.descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        }
    }

    /** Tab and the arrow keys stay in it while it's open. */
    override fun focusSearch(focused: View?, direction: Int): View? =
        if (!isOpen) super.focusSearch(focused, direction) else FocusFinder.getInstance().findNextFocus(this, focused, direction) ?: focused

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Turned or resized: the sidebar under it may be another one now, or none.
        if (oldw > 0 && w != oldw && page != null) post { finish() }
    }

    override fun onDetachedFromWindow() {
        finish()
        super.onDetachedFromWindow()
    }

    private companion object {
        /** Narrower than this it's the rail of icons, with no room for words. */
        const val MIN_SIDEBAR_DP = 200
        const val OWN_WIDTH_DP = 320
        const val SLIDE_MS = 420L

        /** Home Assistant's own drawer's, which goes with it. */
        const val LEAVE_MS = 250L
        const val ASIDE = 0.26f
        const val DIM = 0x8C
    }
}
