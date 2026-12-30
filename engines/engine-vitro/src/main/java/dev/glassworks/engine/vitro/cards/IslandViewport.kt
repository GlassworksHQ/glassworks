/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import dev.glassworks.engine.vitro.ui.DashboardCover
import dev.glassworks.engine.vitro.ui.findVitroView

/**
 * The host decides whether the dashboard, tab and card are showing. Within a shown tab, pause only
 * painting, leaving the page and its state bridge in place. Listen on the island, so scrolling walks
 * just its ancestors, not every dashboard card. A swipe-card moves its slides by layout, without a
 * window scroll or even a layout traversal.
 *
 * A card that changes its size off screen gets a moment to paint at the new one ([paints]).
 */
internal class IslandViewport(private val card: View, dp: Float, private val activate: (Boolean) -> Unit) {
    // Wake about a card ahead. Allow another half card on the way out so a small reversal costs nothing.
    private val wake = 128 * dp
    private val sleep = 192 * dp
    private val media = DashboardCover.Media(::updateShown)
    private var requested = true
    private var hostShown = true
    private var nearby = true
    private val scroll = ViewTreeObserver.OnScrollChangedListener { checkPosition() }
    private val layout = ViewTreeObserver.OnGlobalLayoutListener { checkPosition() }
    private val slide = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> checkPosition() }
    private var inSwipe = false
    private var pausePending = false
    private val settled = Runnable {
        pausePending = false
        checkPosition(waitForSlide = false)
    }

    /** Laid out in or near the window once, while the host showed it. */
    private var beenNear = false
    /** The size changed and may not be painted yet; [asleep]: while the page was paused. */
    private var unpainted = false
    private var asleep = false
    private var changedAt = 0L
    /** When the off-screen painting under way began, or null; and when the next may begin. */
    private var paintingSince: Long? = null
    private var restsUntil = 0L
    private val repaint = Runnable { checkPosition(waitForSlide = false) }
    private val size = View.OnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
        // Not its first layout: nothing is loaded yet, and a card whose size differs from that says so later.
        if (oldR > oldL && oldB > oldT && (r - l != oldR - oldL || b - t != oldB - oldT)) {
            unpainted = true
            asleep = asleep || !hostShown || !nearby
            changedAt = SystemClock.uptimeMillis()
            checkPosition()
        }
    }

    /** Gecko can activate a surface independently of the host's last request. */
    val keepPaused: Boolean get() = media.asleep || hostShown && !nearby

    fun attach() {
        card.viewTreeObserver.addOnScrollChangedListener(scroll)
        card.viewTreeObserver.addOnGlobalLayoutListener(layout)
        slides {
            inSwipe = true
            it.addOnLayoutChangeListener(slide)
        }
        card.addOnLayoutChangeListener(size)
        media.attach(card.findVitroView())
        if (media.asleep || requested != hostShown) updateShown()
    }

    fun detach() {
        media.detach()
        cancelPause()
        stopPainting()
        inSwipe = false
        card.removeOnLayoutChangeListener(size)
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
        requested = shown
        updateShown()
    }

    private fun updateShown() {
        val shown = requested && !media.asleep
        hostShown = shown
        if (shown) {
            nearby = shouldDraw(waitForSlide = true)
        } else {
            cancelPause()
            // Cut short: it paints once the host shows it again.
            asleep = asleep || paintingSince != null
            stopPainting()
        }
        activate(shown && nearby)
    }

    private fun checkPosition(waitForSlide: Boolean = true) {
        if (!hostShown || !card.isShown) return
        val next = shouldDraw(waitForSlide)
        if (next == nearby) return
        nearby = next
        activate(next)
    }

    // A finger hovering at a snap point can clip a slide by one pixel. All signals, including
    // unrelated window layouts and scrolls, must observe the same uninterrupted delay.
    private fun shouldDraw(waitForSlide: Boolean): Boolean {
        if (inRange()) {
            if (!beenNear && card.isLaidOut && card.width > 0 && card.height > 0) {
                beenNear = true
                // The first time a view scrolls to it, it paints whole, whatever its size was before.
                if (!inSwipe) {
                    unpainted = false
                    asleep = false
                }
            }
            cancelPause()
            stopPainting()
            return true
        }
        if (paints()) return true
        if (!inSwipe || !nearby || !waitForSlide) return false
        if (!pausePending) pausePending = card.postDelayed(settled, 100L)
        return true
    }

    /**
     * Whether a card off screen stays awake, or wakes, to paint at its new size. Gecko leaves what a paused page gained
     * black when a swipe or a scroll brings it in, until it goes and comes back (#4288): the second card of a swipe-card
     * pauses at the height every island starts with, and learns its own later. GeckoView doesn't say when a new size is
     * painted, so it gets [PAINT_MS] from the last change, [PAINT_MAX_MS] in all, and the next time no sooner than
     * [PAINT_REST_MS] later: a card that keeps changing its height sleeps most of the time.
     *
     * These paint whole as they come into view, and stay paused: a card that's GONE (a condition, a closed pop-up, a
     * hidden view), as it gets a new surface, and outside a swipe-card one that was never near the window. So the cards
     * further down a view don't all paint as it opens and they learn their heights.
     */
    private fun paints(): Boolean {
        if (!unpainted || !inSwipe && !beenNear) return false
        val now = SystemClock.uptimeMillis()
        val since = paintingSince ?: run {
            // It was awake long enough since.
            if (!asleep && now - changedAt >= PAINT_MS) {
                unpainted = false
                return false
            }
            if (now < restsUntil) return false.also { checkAgainAt(restsUntil) }
            if (asleep) changedAt = now
            asleep = false
            paintingSince = now
            now
        }
        val end = minOf(changedAt + PAINT_MS, since + PAINT_MAX_MS)
        if (now < end) return true.also { checkAgainAt(end) }
        stopPainting()
        unpainted = false
        restsUntil = now + PAINT_REST_MS
        return false
    }

    private fun checkAgainAt(time: Long) {
        card.removeCallbacks(repaint)
        card.postDelayed(repaint, time - SystemClock.uptimeMillis())
    }

    private fun stopPainting() {
        card.removeCallbacks(repaint)
        paintingSince = null
    }

    private fun cancelPause() {
        if (pausePending) card.removeCallbacks(settled)
        pausePending = false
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
            if ((parent.clipChildren || parent is SwipeCardView) && parent.width > 0 && parent.height > 0) {
                // Adjacent slides rest flush against the viewport. A margin there would keep both
                // neighbours running forever. Their first movement wakes the incoming page.
                val outX = if (parent is SwipeCardView) {
                    !parent.overlapsViewportX(x, x + card.width)
                } else {
                    x + card.width <= -margin || x >= parent.width + margin
                }
                if (outX || y + card.height <= -margin || y >= parent.height + margin) return false
            }
            child = parent
        }
    }

    internal companion object {
        const val PAINT_MS = 1_000L
        const val PAINT_MAX_MS = 2_000L
        const val PAINT_REST_MS = 10_000L
    }
}
