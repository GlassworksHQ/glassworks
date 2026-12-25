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
 * A page with changing numbers lays out several times a second, nearly always without moving anything here, and only to ask 64
 * graphs and bars whether they moved took 1 ms each time (NSPanel Pro 120). So nobody asks: Android tells the [Page] when one of
 * them, or something around one, has got other bounds.
 */
internal class NestedOutline(private val view: View) {
    private var known = false
    private var meets = false
    private var radius = 0f
    private var page: Page? = null

    /** The view and all around it, while it's on a page: what [Page] listens to for it. */
    private val around = ArrayList<View>()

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

    private fun lookAgain() {
        if (!known || look(view, radius) == meets) return
        meets = !meets
        view.invalidate()
    }

    /** For a view with corners of [radius] px. */
    fun meetsOne(radius: Float): Boolean {
        if (!known || radius != this.radius) {
            this.radius = radius
            meets = look(view, radius)
            known = view.isAttachedToWindow
        }
        return meets
    }

    /** The views of one window. They look again once a layout is through that moved or resized one of them, or something around one. */
    private class Page(private val root: View) : View.OnLayoutChangeListener, ViewTreeObserver.OnGlobalLayoutListener {
        private val views = ArrayList<NestedOutline>()

        /** What's listened to, and for how many of [views]. */
        private val heard = HashMap<View, Int>()
        private var moved = false

        /** Something around the views has another surface: they look once whoever changed it is through. */
        val restyled = Runnable { lookAgain() }

        fun add(n: NestedOutline) {
            if (views.isEmpty()) root.viewTreeObserver.addOnGlobalLayoutListener(this)
            views += n
            var v: View? = n.view
            while (v != null) {
                val times = heard[v] ?: 0
                if (times == 0) v.addOnLayoutChangeListener(this)
                heard[v] = times + 1
                n.around += v
                v = v.parent as? View
            }
        }

        fun leave(n: NestedOutline) {
            views -= n
            for (v in n.around) {
                val times = (heard[v] ?: 0) - 1
                if (times > 0) heard[v] = times else heard.remove(v).also { v.removeOnLayoutChangeListener(this) }
            }
            n.around.clear()
            if (views.isNotEmpty()) return
            root.viewTreeObserver.removeOnGlobalLayoutListener(this)
            root.removeCallbacks(restyled)
            pages.remove(root)
        }

        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, oldL: Int, oldT: Int, oldR: Int, oldB: Int) {
            if (l != oldL || t != oldT || r != oldR || b != oldB) moved = true
        }

        override fun onGlobalLayout() {
            if (moved) lookAgain()
        }

        private fun lookAgain() {
            moved = false
            for (i in views.indices) views[i].lookAgain()
        }
    }

    companion object {
        /** By their windows' roots; a page goes with its last view. Main thread. None from Android 9 on. */
        private val pages = HashMap<View, Page>()

        private val box = RectF()
        private val part = RectF()

        /** [card] is being given another surface, with other corners it may be: a layout that moves nothing wouldn't tell. */
        fun restyled(card: View) {
            if (pages.isEmpty()) return
            val root = card.rootView
            pages[root]?.let { root.removeCallbacks(it.restyled); root.post(it.restyled) }
        }

        private fun look(view: View, radius: Float): Boolean {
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
        private fun clearOfSides(r: Float): Boolean {
            val side = minOf(part.left - box.left, box.right - part.right)
            return side >= r || side >= 0f && r - sqrt(r * r - (r - side) * (r - side)) < 1f
        }
    }
}
