/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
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
import dev.glassworks.platform.Platform

/** Paint only a fill that the native frame leaves to the browser. The real frame still draws its
 * border and shadows on top. Nothing is installed as the card's background or foreground. */
internal class IslandFill(val color: Int) {
    private val shape = HaCardDrawable().also { it.setColor(color) }

    fun draw(canvas: Canvas, card: WebIslandCardView) {
        if (card.seamless || card.surfaceFill()?.ushr(24) != 0) return
        val square = card.stripRadius || card.viewportPage
        val radius = if (square) 0f else (card.activeCardMod.borderRadiusDp ?: card.cardTheme.cardBorderRadiusDp) * card.pageDp
        draw(canvas, card.width, card.surfaceHeight, radius, if (square) null else card.surfaceCorners)
    }

    fun draw(canvas: Canvas, width: Int, height: Int, radius: Float, corners: SurfaceCorners? = null) {
        shape.setCornerRadius(radius)
        shape.surfaceCorners = corners
        shape.setBounds(0, 0, width, height)
        shape.draw(canvas)
    }
}

/** Cold paint belongs to the page, including while it is parked between two builds. Main thread. */
internal class IslandLoad private constructor(private val page: Page, private val attempt: Int) {
    private var awaitingLocation: String? = null
    private val view get() = page.view
    private val card get() = view.parent as? WebIslandCardView
    private var painted = false
    private var surfaceShown = (LoadWhenSized.surfaceIn(view)?.visibility ?: View.VISIBLE) == View.VISIBLE
    private var remaining = STALLED_MS
    private var started = 0L
    private val stalled = Runnable { finish() }
    private var accessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    private var focusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
    private var blockedGesture = false
    private var downTime: Long? = null
    private val blockedKeys = mutableSetOf<Int>()
    private val focusable = mutableListOf<Pair<View, Boolean>>()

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

    /** A second load of a parked slot can race the first document's paint. Give the replacement
     * a distinct location and wait for Gecko to commit it before accepting its paint. */
    fun load(url: String) {
        val target = if (attempt == 1) url else android.net.Uri.parse(url).buildUpon()
            .appendQueryParameter("vitro_load", attempt.toString()).build().toString()
        if (attempt > 1) awaitingLocation = target
        page.load(target)
    }

    fun locationChanged(url: String?) {
        if (url == awaitingLocation) awaitingLocation = null
    }

    fun painted() {
        if (awaitingLocation != null) return
        finish()
    }

    private fun finish() {
        // Gecko may send its only content paint behind HA. Remember it for the next surface show.
        if (painted) return
        painted = true
        if (surfaceShown) card?.let(::uncover)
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
        downTime?.let { down ->
            downTime = null
            blockedGesture = true
            val cancel = MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            try { owner.cancelPageGesture(cancel) } finally { cancel.recycle() }
        }
        accessibility = view.importantForAccessibility
        focusability = owner.descendantFocusability
        owner.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        view.clearFocus()
        // Before FOCUSABLE_AUTO, direct requestFocus could bypass the ancestor's descendant policy.
        if (!Platform.hasFocusableAuto) blockFocus(view)
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private fun blockFocus(child: View) {
        if (child.isFocusable) {
            focusable.add(child to child.isFocusableInTouchMode)
            child.isFocusable = false
        }
        if (child is ViewGroup) for (i in 0 until child.childCount) blockFocus(child.getChildAt(i))
    }

    private fun unblock(owner: WebIslandCardView) {
        for ((child, inTouchMode) in focusable) {
            if (inTouchMode) child.isFocusableInTouchMode = true else child.isFocusable = true
        }
        focusable.clear()
        owner.descendantFocusability = focusability
        view.importantForAccessibility = accessibility
    }

    /** Android 6 can punch a hole through even an empty clip. Keep the surface running but skip its draw. */
    fun hides(child: View) = blocksInput && child === view

    /** A gesture that started under the fill never reaches the page. The parent can still take a drag. */
    fun interceptTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                blockedGesture = blocksInput
                downTime = null
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> downTime = null
        }
        return blocksInput || blockedGesture
    }

    fun touchConsumed(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) downTime = event.downTime
    }

    /** Keep reporting unhandled keys to the host, including Back. Never send half a press to the page. */
    fun interceptKey(event: KeyEvent): Boolean {
        val key = event.keyCode
        if (event.action == KeyEvent.ACTION_UP) return blockedKeys.remove(key) || blocksInput
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount == 0) blockedKeys.remove(key)
            if (blocksInput) blockedKeys.add(key)
        }
        return blocksInput || key in blockedKeys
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

    private fun resetInput() {
        blockedGesture = false
        downTime = null
        blockedKeys.clear()
    }

    fun detach() {
        resetInput()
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
        resetInput()
        if (release) view.setTag(R.id.vitro_island_load, null)
    }

    companion object {
        const val STALLED_MS = 5_000L

        fun of(view: View) = view.getTag(R.id.vitro_island_load) as? IslandLoad

        fun bind(page: Page, reload: Boolean): IslandLoad {
            val previous = of(page.view)
            if (!reload && previous != null) return previous
            return IslandLoad(page, (previous?.attempt ?: 0) + 1).also { page.view.setTag(R.id.vitro_island_load, it) }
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
