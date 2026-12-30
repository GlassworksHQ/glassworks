/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.SurfaceView
import android.view.TextureView
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import dev.glassworks.engine.vitro.R
import dev.glassworks.engine.vitro.cards.AreaCamera
import dev.glassworks.engine.vitro.cards.IframeCardView
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.PictureImageElement
import dev.glassworks.engine.vitro.cards.SwipeCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView

/**
 * A view whose children are cards that [ViewportCull] may leave out of its drawing: a masonry or sidebar column
 * ([CardColumn]) and a sections view's grid section ([HaGridLayout] with [HaGridLayout.cullsChildren]). Its
 * `drawChild` draws no child the culling [skips], and the culling finds it under the view's scroller.
 */
internal interface CullableContainer {
    /** The view's culling, once it found this container; null: every child drawn. */
    var cull: ViewportCull.Column?

    /** Whether its children are culled one by one; false: the walk looks for containers inside it. */
    val cullsChildren: Boolean get() = true

    /** Whether a child left out of the drawing still has to be laid out at its new width ([finish]). */
    val waits: Boolean get() = false

    /** Lays [child] out now if that waits. Whether it did. */
    fun finish(child: View): Boolean = false
}

/**
 * A masonry or sidebar view's columns, and a sections view's grid sections, draw only the cards in a band around the
 * viewport ([ScrollPath.cull]).
 *
 * On the S1 the render thread's `prepareTree` walks every render node the window's display lists reach, each frame:
 * on Clarity's heavy view (about 2,000 views, most of them far off screen) that was 6.6 ms of a scroll frame, and
 * 1.4 ms with culling (an S1 trace, 2026-11-28). A card the column doesn't draw ([CardColumn.drawChild]) isn't in the
 * column's display list, so the render thread never walks it, and frees what it held for it: the card records itself
 * again as it comes back, on the main thread (0.5 to 0.8 ms a card on the S1), which has time to spare.
 *
 * Nothing else changes. The card stays VISIBLE, attached and laid out: the column's height, every position, the
 * accessibility tree, `isShown` (which cards read to pause and refetch), Clarity's probes and the cameras' on-screen
 * logic are as before. Its live changes wait while it's out of the band ([CardSurface.setCulled]) and catch up before
 * it's drawn again. A card with a camera, an island or a frame of its own (a SurfaceView or a TextureView, whose
 * picture follows its view's drawing) is always drawn. A card whose content paints past its bounds
 * ([LayerPool.spillsPastCard]: a grid section doesn't clip its cells, so a big clock's digits show outside its cell)
 * is culled like any other: what spills is a few px, mostly sideways, and the band reaches [MARGIN_PERCENT] of a screen
 * past the viewport, so it's drawn long before its spill could show. (Drawing them always kept every clock, which
 * marks itself as spilling, ticking off screen.)
 *
 * A sections view's grid sections are culled card by card; the sections grid round them isn't (a section is most of a
 * screen tall), and neither are the view's badges, which sit above the grid.
 *
 * Cards leave at [MARGIN_PERCENT]% of a screen beyond the viewport. They come back an eighth
 * of a screen farther in, so reversing a small scroll doesn't keep toggling the same cards. It's checked as the view scrolls and
 * after each layout; a column records itself again only when a card crosses the band's edge, so a view at rest costs
 * nothing.
 */
internal class ViewportCull(private val scroll: ScrollView) {
    /**
     * A masonry view's scroller, holding its culling: no registry elsewhere, so a scroller dropped with its view (a
     * rebuild, another dashboard) takes its culling and card tree with it.
     */
    internal class Scroller(context: android.content.Context) : ReachingScrollView(context) {
        var cull: ViewportCull? = null
        var cancelRestore: (() -> Unit)? = null

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            // An idle view can be laid out while GONE. Its preparer handles culling on completion.
            if (isShown) cull?.beforeDraw()
        }
    }

    /** Null until the child first leaves the band. KEEP means a camera, island or surface must always draw. */
    private enum class Drawing { KEEP, DRAW, SKIP }

    private var columns: List<Column>? = null

    private val updateTask = Runnable { updatePosted = false; update() }
    private var updatePosted = false

    private val waitingTask = Runnable { finishSome() }
    private var finished = false
    private var waiting = false
    private var waitingSince = 0L
    private var scrolledAt = -WAIT_MS

    /**
     * Cards nobody sees wait for their layout at a new width ([HaGridLayout]): they get it once the page has been still for
     * [WAIT_MS], a few in each frame, and never while it scrolls. One that scrolls near before that gets it then ([Column.update]).
     * Layouts, which a page with changing numbers never stops asking for, put it off for [MOST_MS] in all.
     */
    fun finishWaiting() {
        val now = SystemClock.uptimeMillis()
        waiting = true
        if (waitingSince == 0L) waitingSince = now
        scroll.removeCallbacks(waitingTask)
        scroll.postDelayed(waitingTask, maxOf(minOf(WAIT_MS, waitingSince + MOST_MS - now), scrolledAt + WAIT_MS - now, 0L))
    }

    /** A card got its layout outside a layout of the page: one follows for all of them, once none waits and the page is still. */
    fun cardFinished() {
        finished = true
        if (!waiting) finishWaiting()
    }

    private fun finishSome() {
        val content = scroll.getChildAt(0) ?: return
        // A hidden page goes on as it's laid out to be shown ([beforeDraw]).
        if (!scroll.isAttachedToWindow || !scroll.isShown) {
            waitingSince = 0L
            return
        }
        val end = System.nanoTime() + SLICE_NS
        for (column in columns(content)) {
            val container = column.view as CullableContainer
            if (!container.waits) continue
            for (i in 0 until column.view.childCount) {
                container.finish(column.view.getChildAt(i))
                if (System.nanoTime() >= end) return scroll.postOnAnimation(waitingTask)
            }
        }
        waiting = false
        waitingSince = 0L
        // What follows the cards' sizes, as their shadows and what TalkBack reads, looks at them after a layout.
        if (finished) scroll.requestLayout()
        finished = false
    }

    /** Whether the column leaves [child] out of its drawing. */
    fun skips(child: View): Boolean = child.getTag(R.id.vitro_cull_state) === Drawing.SKIP

    /** The view scrolled: the band moved. */
    fun onScrolled() {
        scrolledAt = SystemClock.uptimeMillis()
        if (waiting) finishWaiting()
        update()
    }

    /** Something under the view was laid out: the columns and the cards' places may have changed. */
    fun onLayout() {
        columns?.forEach { it.reset() }
        columns = null
        if (updatePosted) return
        updatePosted = true
        // Posting lets Android record some cards before we skip them. Moving that work to the
        // first scroll made its slowest draw longer in 30 of 32 paired runs (#4651).
        scroll.post(updateTask)
    }

    /**
     * A batch landed. The scroller has placed all its children and restored its scroll position.
     * Keep an extra screen ready for the first fling (#4651), but don't record the whole page
     * while waiting for the posted update. Cards moved into view must also wake up in this frame.
     */
    private fun beforeDraw() {
        if (waiting) finishWaiting()
        columns = null
        update(warm = true)
    }

    fun update() = update(warm = false)

    private fun update(warm: Boolean) {
        val content = scroll.getChildAt(0) ?: return
        val h = scroll.height
        if (h <= 0 || !scroll.isAttachedToWindow) return
        val margin = h * MARGIN_PERCENT / 100
        val top = scroll.scrollY - margin
        val bandHeight = h + 2 * margin
        android.os.Trace.beginSection("Vitro cull")
        try {
            val found = columns(content)
            for (i in found.indices) {
                val col = found[i]
                val y = offsetIn(col.view, content)
                if (y != DETACHED) col.update(top - y, bandHeight, if (warm) h else 0)
            }
        } finally {
            android.os.Trace.endSection()
        }
    }

    /**
     * Between two card edges the column draws exactly the same children. Remember that interval in the column's
     * own coordinates, so a section moving under a sticky header still uses its current position on every scroll.
     */
    class Column(val owner: ViewportCull, val view: ViewGroup) {
        private var height = 0
        private var first = 0
        private var last = 0
        var allSkipped = false
            private set

        fun reset() {
            height = 0
            allSkipped = false
        }

        /** This column may have changed while it was out of the scroller's list. */
        fun onLayout() {
            reset()
            owner.onLayout()
        }

        /** A removed child may be used again outside this column. */
        fun removed(child: View) {
            owner.clear(child)
            onLayout()
        }

        fun update(top: Int, bandHeight: Int, extra: Int) {
            if (extra == 0 && height == bandHeight && top in first..last && !view.isLayoutRequested) return
            height = bandHeight
            first = Int.MIN_VALUE
            last = Int.MAX_VALUE
            var changed = false
            var all = true
            val returnInset = owner.scroll.height / 8
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i)
                val before = child.getTag(R.id.vitro_cull_state) as? Drawing
                val inset = if (before == Drawing.SKIP) returnInset else -extra
                val outside = child.visibility != View.GONE && outside(child, top, bandHeight, inset)
                val after = when {
                    !outside -> if (before == Drawing.SKIP) Drawing.DRAW else before
                    before == Drawing.KEEP || (before == null && mustDraw(child)) -> Drawing.KEEP
                    else -> Drawing.SKIP
                }
                if (after != Drawing.SKIP) all = false
                if (after != Drawing.SKIP) (view as CullableContainer).finish(child)
                if (before != after) child.setTag(R.id.vitro_cull_state, after)
                if ((before == Drawing.SKIP) != (after == Drawing.SKIP)) {
                    owner.setCulled(child, after == Drawing.SKIP)
                    changed = true
                }
            }
            allSkipped = all && height != 0
            if (extra != 0) height = 0 // The posted pass uses the normal band.
            if (changed) {
                android.os.Trace.beginSection("Vitro cull column")
                view.invalidate()
                android.os.Trace.endSection()
            }
        }

        /** Cache the interval in the same coordinates for both bands. After a switch it is
         * conservative: the reverse crossing is farther away than the boundary we just passed. */
        private fun outside(child: View, top: Int, bandHeight: Int, inset: Int): Boolean {
            val enter = child.top - bandHeight + inset
            val leave = child.bottom - inset
            if (top <= enter) last = minOf(last, enter)
            else if (top >= leave) first = maxOf(first, leave)
            else {
                first = maxOf(first, enter + 1)
                last = minOf(last, leave - 1)
                return false
            }
            return true
        }
    }

    private fun clear(child: View) {
        val skipped = skips(child)
        child.setTag(R.id.vitro_cull_state, null)
        if (skipped) setCulled(child, false)
    }

    /**
     * [card] (or a card inside it) replaced what it holds, as an auto-entities card does when its matches change: what
     * it holds now may have to be drawn always (a camera, an island). A column's card left out is drawn again then;
     * one still left out has its new cards' live changes wait, as the old ones did.
     */
    fun contentChanged(card: View) {
        var child: View = card
        var parent = card.parent
        while (parent is View && !(parent is CullableContainer && parent.cullsChildren)) {
            child = parent
            parent = parent.parent
        }
        val col = (parent as? CullableContainer)?.cull ?: return
        if (col.owner !== this) return
        col.reset()
        if (!skips(child)) {
            child.setTag(R.id.vitro_cull_state, null)
            return
        }
        val keep = mustDraw(child)
        child.setTag(R.id.vitro_cull_state, if (keep) Drawing.KEEP else Drawing.SKIP)
        setCulled(child, !keep)
        if (keep) col.view.invalidate()
    }

    /** Draws every card again (the knob's effect undone, for tests). */
    fun release() {
        val content = scroll.getChildAt(0) ?: return
        for (col in columns(content)) {
            col.reset()
            for (i in 0 until col.view.childCount) clear(col.view.getChildAt(i))
            col.view.invalidate()
        }
    }

    /** The cards drawn now and left out now, counted by views under them (tests and the log). */
    fun counts(): Pair<Int, Int> {
        val content = scroll.getChildAt(0) ?: return 0 to 0
        var drawn = 0
        var left = 0
        for (column in columns(content)) {
            val col = column.view
            for (i in 0 until col.childCount) {
                val c = col.getChildAt(i)
                if (c.visibility == View.GONE) continue
                if (skips(c)) left += countViews(c) else drawn += countViews(c)
            }
        }
        return drawn to left
    }

    private fun columns(content: View): List<Column> = columns ?: ArrayList<Column>().also { found ->
        fun walk(v: View, depth: Int) {
            if (v is CullableContainer && v.cullsChildren && v is ViewGroup) {
                if (v.cull == null) {
                    // A card that grows, a chunk of the build that lands: the places in the column change.
                    v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> v.cull?.onLayout() }
                }
                found += v.cull?.takeIf { it.owner === this } ?: Column(this, v).also { v.cull = it }
                return
            }
            if (v is ViewGroup && depth < MAX_DEPTH) for (i in 0 until v.childCount) walk(v.getChildAt(i), depth + 1)
        }
        walk(content, 0)
        columns = found
    }

    /** [v]'s top in [content]'s coordinates, or [DETACHED] when it isn't under it. */
    private fun offsetIn(v: View, content: View): Int {
        var y = 0
        var p: View? = v
        while (p != null && p !== content) {
            y += p.top - (if (p !== v) p.scrollY else 0)
            p = p.parent as? View
        }
        return if (p === content) y else DETACHED
    }

    private fun setCulled(v: View, culled: Boolean) {
        if (v is CardSurface) v.setCulled(culled)
        if (v is SwipeCardView) v.setOuterPagerHidden(scroll, culled)
        if (v is ViewGroup) for (i in 0 until v.childCount) setCulled(v.getChildAt(i), culled)
    }

    private fun countViews(v: View): Int = 1 + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).sumOf { countViews(g.getChildAt(it)) } } ?: 0)

    companion object {
        private const val DETACHED = Int.MIN_VALUE

        /** Past the sidebar's slide, whose frames have no time to spare. */
        internal const val WAIT_MS = 500L
        internal const val MOST_MS = 2_000L
        private const val SLICE_NS = 4_000_000L

        /** True when [v] or a descendant holds a live surface, camera, web island or iframe that must always draw. */
        internal fun mustDraw(v: View): Boolean {
            if (v is AreaCamera && v.hasLiveCamera) return true // The player surface can arrive after this decision is cached.
            if (v is PictureCardView && v.hasLiveCamera) return true
            if (v is PictureImageElement && v.hasLiveCamera) return true
            if (v is SurfaceView || v is TextureView || v is WebIslandCardView || v is IframeCardView) return true
            if (v is ViewGroup) for (i in 0 until v.childCount) if (mustDraw(v.getChildAt(i))) return true
            return false
        }

        /**
         * [card] replaced its content ([contentChanged]): tells any enclosing swipe pager and the culling of the view
         * it's in, if any. Main thread.
         */
        fun contentChanged(card: View) {
            var p = card.parent
            while (p is View) {
                if (p is SwipeCardView) p.syncHiddenSlide(card)
                if (p is CullableContainer && p.cullsChildren) {
                    p.cull?.owner?.contentChanged(card)
                    return
                }
                p = p.parent
            }
        }

        /**
         * How deep under the scroller containers are looked for (a masonry view's columns are 2 or 3 down, a sections
         * view's grid sections 3 or 4).
         */
        private const val MAX_DEPTH = 6

        /**
         * The band above and below the viewport, percent of its height: cards come back early enough to have caught
         * up and recorded before they show, on the S1's fastest flings.
         */
        private const val MARGIN_PERCENT = 50
    }
}
