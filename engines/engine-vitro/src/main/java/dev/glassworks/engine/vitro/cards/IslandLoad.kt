/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.LoadWhenSized
import dev.glassworks.engine.vitro.R
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import dev.glassworks.engine.vitro.ui.SurfaceCorners
import dev.glassworks.engine.vitro.ui.surfaceHeight

/** Paint only a fill that the native frame leaves to the browser. The real frame still draws its
 * border and shadows on top. Nothing is installed as the card's background or foreground. */
internal class IslandFill(val color: Int) {
    private val shape = HaCardDrawable().also { it.setColor(color) }

    fun draw(canvas: Canvas, card: WebIslandCardView) {
        if (card.seamless || card.surfaceFill()?.ushr(24) != 0) return
        val radius = if (card.stripRadius || card.viewportPage) 0f else
            (card.activeCardMod.borderRadiusDp ?: card.cardTheme.cardBorderRadiusDp) * card.pageDp
        draw(canvas, card.width, card.surfaceHeight, radius, card.surfaceCorners)
    }

    fun draw(canvas: Canvas, width: Int, height: Int, radius: Float, corners: SurfaceCorners? = null) {
        shape.setCornerRadius(radius)
        shape.surfaceCorners = corners
        shape.setBounds(0, 0, width, height)
        shape.draw(canvas)
    }
}

/** Cold paint belongs to the page, including while it is parked between two builds. Main thread. */
internal class IslandLoad private constructor(private val page: Page) {
    private val view get() = page.view
    private val card get() = view.parent as? WebIslandCardView
    private var painted = false
    private var surfaceShown = (LoadWhenSized.surfaceIn(view)?.visibility ?: View.VISIBLE) == View.VISIBLE
    private var remaining = STALLED_MS
    private var started = 0L
    private val stalled = Runnable { painted() }
    private var accessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    private var focusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
    private var blockedGesture = false

    var fill: IslandFill? = null
        private set
    var tile: View? = null
        private set
    val blocksInput get() = fill != null || tile != null

    fun surface() {
        val owner = card ?: return
        page.setSurfaceColor(owner.surfaceColor)
        if (fill != null) {
            fill = IslandFill(owner.coldColor)
            owner.invalidate()
        }
        visibility()
    }

    fun visibility() {
        val owner = card ?: return
        if (painted || tile != null || !surfaceShown || !owner.pageShown) {
            uncover(owner)
        } else if (fill == null && remaining > 0) {
            started = SystemClock.uptimeMillis()
            owner.postDelayed(stalled, remaining)
            fill = IslandFill(owner.coldColor)
            block(owner)
            owner.invalidate()
        }
    }

    fun painted() {
        // On Back the dashboard can be active while its actual surfaces are still hidden.
        if (!surfaceShown || painted) return
        painted = true
        card?.let(::uncover)
    }

    private fun uncover(owner: WebIslandCardView) {
        if (fill == null) return
        remaining -= SystemClock.uptimeMillis() - started
        owner.removeCallbacks(stalled)
        fill = null
        unblock(owner)
        owner.invalidate()
    }

    private fun block(owner: WebIslandCardView) {
        accessibility = view.importantForAccessibility
        focusability = owner.descendantFocusability
        owner.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        view.clearFocus()
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private fun unblock(owner: WebIslandCardView) {
        owner.descendantFocusability = focusability
        view.importantForAccessibility = accessibility
    }

    /** Android 6 can punch a hole through even an empty clip. Keep the surface running but skip its draw. */
    fun hides(child: View) = blocksInput && child === view

    /** A gesture that started under the fill never reaches the page. The parent can still take a drag. */
    fun intercept(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) blockedGesture = false
        if (blocksInput) blockedGesture = true
        return blockedGesture
    }

    private var before = 0
    private var shrink: Runnable? = null
    private var shrinkPosted = false

    fun waitForScript(error: View, height: Int, small: FrameLayout.LayoutParams?) {
        val owner = card ?: return
        painted = true
        uncover(owner)
        tile = error
        block(owner)
        before = height
        if (small == null) return
        if (!view.isAttachedToWindow || view.height <= 1) {
            view.layoutParams = small
            return
        }
        // Keep the old buffer through the tile's first frame, but exclude it from the slot's height.
        view.clipBounds = Rect(0, 0, view.width, 1)
        val params = view.layoutParams as FrameLayout.LayoutParams
        params.bottomMargin = 1 - view.height
        view.layoutParams = params
        shrink = Runnable {
            shrink = null
            shrinkPosted = false
            view.layoutParams = small
        }
    }

    fun laidOut() {
        val next = shrink ?: return
        if (shrinkPosted) return
        val owner = card ?: return
        shrinkPosted = true
        owner.postOnAnimation(next)
    }

    fun resume(): Int {
        val height = tile?.height?.takeIf { it > 0 } ?: before
        endWaiting()
        return height
    }

    private fun endWaiting() {
        if (tile == null) return
        shrink?.let { card?.removeCallbacks(it) }
        shrink = null
        shrinkPosted = false
        view.clipBounds = null
        card?.let(::unblock)
        tile = null
    }

    fun detach() {
        val owner = card ?: return
        uncover(owner)
        shrink?.let {
            owner.removeCallbacks(it)
            it.run()
        }
        view.clipBounds = null
    }

    fun leave(release: Boolean = false) {
        card?.let(::uncover)
        endWaiting()
        blockedGesture = false
        if (release) view.setTag(R.id.vitro_island_load, null)
    }

    companion object {
        const val STALLED_MS = 5_000L

        fun of(view: View) = view.getTag(R.id.vitro_island_load) as? IslandLoad

        fun bind(page: Page, reload: Boolean): IslandLoad {
            if (!reload) of(page.view)?.let { return it }
            return IslandLoad(page).also { page.view.setTag(R.id.vitro_island_load, it) }
        }

        /** IslandSurfaces can hide a page before its card exists, or while the page is parked. */
        fun surfaceShown(surface: View, shown: Boolean) {
            var ancestor: View? = surface
            while (ancestor != null) {
                of(ancestor)?.let {
                    it.surfaceShown = shown
                    it.visibility()
                    return
                }
                ancestor = ancestor.parent as? View
            }
        }
    }
}
