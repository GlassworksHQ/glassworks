/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.panels.nativePanel

/**
 * What the app draws over the page's bottom edge and takes touches on: the audio tab, while music plays (#3996), in the
 * window's px ([dev.glassworks.engine.Page.setBottomCover]). A page gets room at its end to scroll its last row clear of
 * it ([EndRoom]), and what floats or is pinned at the bottom moves up only where the tab is really over it ([liftOf]).
 * Nothing moves under a finger or while something scrolls: [apply] gets the change once both are over. Main thread.
 */
internal class BottomCover(private val root: View, private val apply: (Rect?) -> Unit) {
    /** As the page has it now: [next], once nothing moves. */
    var area: Rect? = null
        private set
    private var next: Rect? = null
    private var touched = false
    private var movedAt = -QUIET_MS
    private val later = Runnable(::settle)

    init {
        val scrolled = ViewTreeObserver.OnScrollChangedListener { movedAt = SystemClock.uptimeMillis() }
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = v.viewTreeObserver.addOnScrollChangedListener(scrolled)
            override fun onViewDetachedFromWindow(v: View) = v.viewTreeObserver.removeOnScrollChangedListener(scrolled)
        })
    }

    fun set(area: Rect?) {
        next = area?.let(::Rect)
        settle()
    }

    /** Every touch on the page, before the page has it. */
    fun onTouch(ev: MotionEvent) {
        touched = ev.actionMasked != MotionEvent.ACTION_UP && ev.actionMasked != MotionEvent.ACTION_CANCEL
        if (touched) return
        movedAt = SystemClock.uptimeMillis() // a fling starts now, and only the next frame says so
        settle()
    }

    private fun settle() {
        root.removeCallbacks(later)
        if (next == area || touched) return
        val wait = movedAt + QUIET_MS - SystemClock.uptimeMillis()
        if (wait > 0) {
            root.postDelayed(later, wait)
            return
        }
        area = next
        apply(next)
    }

    companion object {
        /** A page that hasn't scrolled for this long stands still. */
        private const val QUIET_MS = 150L

        /** How far [v] has to move up from where it's laid out to be clear of [area], px: 0 where [area] isn't over it, or it would leave the page's top. */
        fun liftOf(v: View, area: Rect?): Int {
            val parent = v.parent as? View
            if (area == null || parent == null || v.visibility != View.VISIBLE || v.width == 0 || v.height == 0) return 0
            val at = IntArray(2).also(parent::getLocationInWindow)
            val top = at[1] + v.top - parent.scrollY
            val left = at[0] + v.left - parent.scrollX
            val lift = top + v.height - area.top
            return if (area.intersects(left, top, left + v.width, top + v.height) && v.top - parent.scrollY >= lift) lift else 0
        }

        /** Moves [v] up by [liftOf], and back. Whatever else moves it is left alone while nothing covers it. */
        fun lift(v: View, area: Rect?, before: Int): Int {
            val now = liftOf(v, area)
            if (now != before) v.translationY += (before - now).toFloat()
            return now
        }
    }
}

/** A cached or new view, and the panel over it, take what [BottomCover] says now. */
internal fun VitroView.applyBottomCover(area: Rect?) {
    contentHost.cover = area
    for (i in 0 until overlayLayer.childCount) (overlayLayer.getChildAt(i) as? PinnedFrame)?.lift()
    nativePanel?.applyBottomCover(area)
}

/** A view's pinned cards (card-mod `position: fixed`) and its sidebar's tabs: each moves up from under [cover], alone. */
internal class PinnedFrame(context: Context, private val cover: () -> Rect?) : FrameLayout(context) {
    private val lifted = HashMap<View, Int>()

    init {
        clipChildren = false
        clipToPadding = false
    }

    fun lift() {
        val area = cover()
        if (area == null && lifted.isEmpty()) return
        for (i in 0 until childCount) getChildAt(i).let { lifted[it] = BottomCover.lift(it, area, lifted[it] ?: 0) }
        if (area == null) lifted.clear()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        lift()
    }

    override fun onViewRemoved(child: View) {
        super.onViewRemoved(child)
        lifted.remove(child)
    }
}

/**
 * The room at the end of what [scroller] scrolls, for as much of its bottom as is covered: its bottom padding, on top of
 * its own and the safe area's [inset]. Nothing on the screen moves when it comes. When it goes, a page scrolled into it
 * keeps it until it's scrolled out again.
 */
internal class EndRoom(private val scroller: ViewGroup, private val wants: () -> Boolean = { true }, private val inset: () -> Int) {
    var px = 0
        private set
    private var area: Rect? = null
    private val scrolled = ViewTreeObserver.OnScrollChangedListener { update() }
    private var watching = false

    init {
        // The page's own height and place, known once it's laid out.
        scroller.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> if (px != wanted()) v.post(::update) }
    }

    fun cover(area: Rect?) {
        this.area = area
        update()
    }

    private fun update() {
        val now = wanted()
        val waits = now < px && scroller.isShown && left() < px - now
        if (waits != watching) {
            watching = waits
            scroller.viewTreeObserver.run { if (waits) addOnScrollChangedListener(scrolled) else removeOnScrollChangedListener(scrolled) }
        }
        if (waits || now == px) return
        scroller.setPadding(scroller.paddingLeft, scroller.paddingTop, scroller.paddingRight, scroller.paddingBottom - px + now)
        px = now
        scroller.clipToPadding = now == 0 && inset() == 0
    }

    private fun wanted(): Int {
        val a = area ?: return 0
        if (scroller.height == 0 || !wants()) return 0
        val at = IntArray(2).also(scroller::getLocationInWindow)
        val bottom = at[1] + scroller.height
        return if (a.intersects(at[0], at[1], at[0] + scroller.width, bottom)) (bottom - a.top - inset()).coerceAtLeast(0) else 0
    }

    /** How far it still scrolls down, px. */
    private fun left(): Int = when (scroller) {
        is ScrollView -> scroller.getChildAt(0)?.let { it.bottom + scroller.paddingBottom - scroller.scrollY - scroller.height } ?: Int.MAX_VALUE
        is AbsListView -> if (scroller.lastVisiblePosition < scroller.count - 1) Int.MAX_VALUE
            else scroller.getChildAt(scroller.childCount - 1)?.let { it.bottom - scroller.height + scroller.paddingBottom } ?: Int.MAX_VALUE
        else -> Int.MAX_VALUE
    }
}

/** A scroller with [EndRoom]: what fills the screen stays as tall as the screen, and the room comes after it. */
internal open class RoomyScrollView(context: Context) : ScrollView(context) {
    /** The safe area's part of the bottom padding. */
    protected open val insetPx: Int get() = 0

    /** Whether the page takes room now. */
    protected open fun wantsRoom(): Boolean = true

    val endRoom = EndRoom(this, ::wantsRoom) { insetPx }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (endRoom.px == 0 || !isFillViewport || MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) return
        val child = getChildAt(0) ?: return
        val lp = child.layoutParams as MarginLayoutParams
        val high = measuredHeight - paddingTop - ownPaddingBottom - lp.topMargin - lp.bottomMargin
        if (child.measuredHeight >= high) return
        val wide = getChildMeasureSpec(widthMeasureSpec, paddingLeft + paddingRight + lp.leftMargin + lp.rightMargin, lp.width)
        child.measure(wide, MeasureSpec.makeMeasureSpec(high, MeasureSpec.EXACTLY))
    }
}

/** A scroller's bottom padding without [EndRoom]'s: what its page is as tall as the screen by. */
internal val View.ownPaddingBottom: Int get() = paddingBottom - ((this as? RoomyScrollView)?.endRoom?.px ?: 0)
