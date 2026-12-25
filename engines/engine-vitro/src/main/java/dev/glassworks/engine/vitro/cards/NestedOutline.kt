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
 * A page with changing numbers lays out several times a second, nearly always without moving anything here: only when a place, a
 * size or a background on the way up is another one does it look at the corners ([place]). 64 graphs and bars took 1.8 ms for each
 * layout without that (NSPanel Pro 120).
 */
internal class NestedOutline(private val view: View) {
    private var known = false
    private var meets = false
    private var radius = 0f

    /** [place] as it was at the last look. */
    private var at = 0L

    private val layout = ViewTreeObserver.OnGlobalLayoutListener {
        if (!known) return@OnGlobalLayoutListener
        val now = place(view)
        if (now == at) return@OnGlobalLayoutListener
        at = now
        if (look(view, radius) != meets) {
            meets = !meets
            view.invalidate()
        }
    }

    init {
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = v.viewTreeObserver.addOnGlobalLayoutListener(layout)
            override fun onViewDetachedFromWindow(v: View) {
                known = false
                v.viewTreeObserver.removeOnGlobalLayoutListener(layout)
            }
        })
        if (view.isAttachedToWindow) view.viewTreeObserver.addOnGlobalLayoutListener(layout)
    }

    /** For a view with corners of [radius] px. */
    fun meetsOne(radius: Float): Boolean {
        if (!known || radius != this.radius) {
            this.radius = radius
            at = place(view)
            meets = look(view, radius)
            known = view.isAttachedToWindow
        }
        return meets
    }

    private companion object {
        val box = RectF()
        val part = RectF()

        /** All of [look]'s that a layout can change, as one number: where [view] and what's around it are, and their surfaces. */
        fun place(view: View): Long {
            var sum = 0L
            var v = view
            while (true) {
                sum = (((sum * 31 + v.left) * 31 + v.top) * 31 + v.right) * 31 + v.bottom
                val p = v.parent as? ViewGroup ?: return sum
                sum = (sum * 31 + System.identityHashCode(p.background)) * 31 + (if (p.clipToOutline || p is CardSurface && p.outlineClip) 1 else 0)
                v = p
            }
        }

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
