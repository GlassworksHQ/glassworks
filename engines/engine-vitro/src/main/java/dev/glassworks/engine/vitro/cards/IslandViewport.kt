/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver

/**
 * The host decides whether the dashboard, tab and card are showing. Within a shown tab, pause only
 * painting, leaving the page and its state bridge in place. Listen on the island, so scrolling walks
 * just its ancestors, not every dashboard card. A swipe-card moves its slides by layout, without a
 * window scroll or even a layout traversal.
 */
internal class IslandViewport(private val card: View, dp: Float, private val activate: (Boolean) -> Unit) {
    // Wake about a card ahead. Allow another half card on the way out so a small reversal costs nothing.
    private val wake = 128 * dp
    private val sleep = 192 * dp
    private var hostShown = true
    private var nearby = true
    private val scroll = ViewTreeObserver.OnScrollChangedListener { checkPosition() }
    private val layout = ViewTreeObserver.OnGlobalLayoutListener { checkPosition() }
    private val settled = Runnable { checkPosition() }
    private val slide = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        // A finger hovering at a page boundary alternately exposes and clips the adjacent slide.
        // Wake immediately, but let the slide settle before pausing it.
        if (nearby) {
            card.removeCallbacks(settled)
            card.postDelayed(settled, 100L)
        } else checkPosition()
    }

    /** Gecko can activate a surface independently of the host's last request. */
    val pausedByScroll: Boolean get() = hostShown && !nearby

    fun attach() {
        card.viewTreeObserver.addOnScrollChangedListener(scroll)
        card.viewTreeObserver.addOnGlobalLayoutListener(layout)
        slides { it.addOnLayoutChangeListener(slide) }
    }

    fun detach() {
        card.removeCallbacks(settled)
        card.viewTreeObserver.removeOnScrollChangedListener(scroll)
        card.viewTreeObserver.removeOnGlobalLayoutListener(layout)
        slides { it.removeOnLayoutChangeListener(slide) }
    }

    private inline fun slides(visit: (View) -> Unit) {
        var child = card
        while (true) {
            val parent = child.parent as? ViewGroup ?: return
            if (parent is SwipeCardView) visit(child)
            child = parent
        }
    }

    fun setShown(shown: Boolean) {
        hostShown = shown
        if (shown) nearby = inRange()
        activate(shown && nearby)
    }

    private fun checkPosition() {
        if (!hostShown || !card.isShown) return
        val next = inRange()
        if (next == nearby) return
        nearby = next
        activate(next)
    }

    private fun inRange(): Boolean {
        if (!card.isLaidOut || card.width == 0 || card.height == 0) return true
        val margin = if (nearby) sleep else wake
        var child = card
        var x = 0f
        var y = 0f
        while (true) {
            val parent = child.parent as? ViewGroup ?: return true
            x += child.x - parent.scrollX
            y += child.y - parent.scrollY
            if (parent.clipChildren && parent.width > 0 && parent.height > 0) {
                // Adjacent slides rest flush against the viewport. A margin there would keep both
                // neighbours running forever. Their first movement wakes the incoming page.
                val horizontal = if (parent is SwipeCardView) 0f else margin
                if (x + card.width <= -horizontal || x >= parent.width + horizontal ||
                    y + card.height <= -margin || y >= parent.height + margin) return false
            }
            child = parent
        }
    }
}
