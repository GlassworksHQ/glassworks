/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.OutlineClip
import kotlin.math.sqrt

/**
 * Whether [view] would draw in a round corner that something around it clips to, for Android 6 to 8.1.
 *
 * The graphics code there keeps one round clip at a time (`Snapshot::setClippingRoundRect` of its HWUI replaces the one before),
 * so a view that clips to its outline draws past the round corner of a card or a pop-up it sits in the corner of. Since Android
 * 9 they add up.
 *
 * Asked as the view draws, it answers from what it knows, and looks again after a layout of the page: what's around the view may
 * have moved or changed its size without the view being drawn again. What scrolls or swipes moves without a layout, so there
 * every place it can come to counts.
 *
 * A page with changing numbers lays out several times a second, nearly always without moving anything here. So only when a place,
 * a size or a background on the way up is another one does a view look at the corners ([place]), and the views of a page go that way
 * up together ([Page]): 64 graphs and bars that each looked by themselves took 1.8 ms for every layout (NSPanel Pro 120).
 */
internal class NestedOutline(private val view: View) {
    private var known = false
    private var meets = false
    private var radius = 0f

    /** [place] as it was at the last look. */
    private var at = 0L

    private var page: Page? = null

    init {
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = join()
            override fun onViewDetachedFromWindow(v: View) {
                known = false
                page?.leave(this@NestedOutline)
                page = null
            }
        })
        if (view.isAttachedToWindow) join()
    }

    private fun join() {
        page = pages.getOrPut(view.rootView) { Page(view.rootView) }.also { it.add(this) }
    }

    /** After a layout: [now] is its [place]. */
    private fun moved(now: Long) {
        if (now == at) return
        at = now
        if (look(view, radius) == meets) return
        meets = !meets
        view.invalidate()
    }

    /** For a view with corners of [radius] px. */
    fun meetsOne(radius: Float): Boolean {
        if (!known || radius != this.radius) {
            this.radius = radius
            at = place(view, null)
            meets = look(view, radius)
            known = view.isAttachedToWindow
        }
        return meets
    }

    /** The views of one window that ask: after a layout, one listener goes through them. */
    private class Page(private val root: View) : ViewTreeObserver.OnGlobalLayoutListener {
        private val views = ArrayList<NestedOutline>()

        /** What [place] is for the parents met so far, in one round. */
        private val met = HashMap<ViewGroup, Long>()

        fun add(v: NestedOutline) {
            if (views.isEmpty()) root.viewTreeObserver.addOnGlobalLayoutListener(this)
            views += v
        }

        fun leave(v: NestedOutline) {
            views -= v
            if (views.isNotEmpty()) return
            root.viewTreeObserver.removeOnGlobalLayoutListener(this)
            pages.remove(root)
        }

        override fun onGlobalLayout() {
            met.clear()
            for (i in views.indices) views[i].let { if (it.known) it.moved(place(it.view, met)) }
            met.clear()
        }
    }

    private companion object {
        /** By their windows' roots; a page goes with its last view. Main thread. */
        val pages = HashMap<View, Page>()

        val box = RectF()
        val part = RectF()

        /**
         * All of [look]'s that a layout can change, as one number: where [view] and what's around it are, and their surfaces. [met]
         * has it for the parents that were asked before.
         */
        fun place(view: View, met: HashMap<ViewGroup, Long>?): Long {
            val p = view.parent as? ViewGroup
            val around = if (p == null) 0L else met?.get(p) ?: around(p, met).also { met?.put(p, it) }
            return (((around * 31 + view.left) * 31 + view.top) * 31 + view.right) * 31 + view.bottom
        }

        private fun around(p: ViewGroup, met: HashMap<ViewGroup, Long>?): Long =
            (place(p, met) * 31 + System.identityHashCode(p.background)) * 31 + (if (p.clipToOutline || p is CardSurface && p.outlineClip) 1 else 0)

        fun look(view: View, radius: Float): Boolean {
            part.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
            var across = false
            var down = false
            var v = view
            while (true) {
                val p = v.parent as? ViewGroup ?: return false
                part.offset(v.left - p.scrollX + v.translationX, v.top - p.scrollY + v.translationY)
                across = across || p is SwipeCardView || p.canScrollHorizontally(1) || p.canScrollHorizontally(-1)
                down = down || p.canScrollVertically(1) || p.canScrollVertically(-1)
                // A card decides as it draws whether it clips: its corners count either way.
                val r = if (p.clipToOutline || p is CardSurface && p.outlineClip) OutlineClip.clipRadius(p) else 0f
                box.set(0f, 0f, p.width.toFloat(), p.height.toFloat())
                if (r > 0f && (across || !(if (down) clearOfSides(r) else OutlineClip.holds(box, r, part, radius)))) return true
                v = p
            }
        }

        /** Whether [part] stays clear of [box]'s corners at any height: a corner of [r] px takes less than a px of the sides it has. */
        fun clearOfSides(r: Float): Boolean {
            val side = minOf(part.left - box.left, box.right - part.right)
            return side >= r || side >= 0f && r - sqrt(r * r - (r - side) * (r - side)) < 1f
        }
    }
}
