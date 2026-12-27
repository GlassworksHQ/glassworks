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

/** Card that owns a browser page and covers it without mutating its background or foreground. */
internal interface IslandCoverHost {
    val pageShown: Boolean
    val coverSurfaceColor: Int? get() = null
    val coverFillColor: Int get() = 0
    val drawsCoverFill: Boolean get() = false
    val coverHostView: ViewGroup
    fun invalidateCover() = coverHostView.invalidate()
    fun cancelPageGesture(cancel: MotionEvent)
}

/** Cold paint belongs to the page, including while it is parked between two builds. Main thread. */
internal class IslandLoad private constructor(private val page: Page, private val attempt: Int, cold: Boolean) {
    private var awaitingLocation: String? = null
    private val view get() = page.view
    private val owner: IslandCoverHost? get() {
        var parent = view.parent
        while (parent is View) {
            if (parent is IslandCoverHost) return parent
            parent = parent.parent
        }
        return null
    }
    private var painted = !cold
    private var handoffCovered = false
    private var awaitingComposite = false
    private var surfaceShown = (LoadWhenSized.surfaceIn(view)?.visibility ?: View.VISIBLE) == View.VISIBLE
    private var remaining = STALLED_MS
    private var started = 0L
    private val stalled = Runnable { timeout() }
    private var accessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    private var focusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
    private var blockedGesture = false
    private var downTime: Long? = null
    private val blockedKeys = mutableSetOf<Int>()
    private val focusable = mutableListOf<Pair<View, Boolean>>()

    var covered = false
        private set
    var fill: IslandFill? = null
        private set
    var tile: View? = null
        private set
    val blocksInput get() = covered || tile != null
    private val needsCover get() = !painted || handoffCovered || awaitingComposite

    fun surface() {
        val host = owner ?: return
        if (host.drawsCoverFill) page.setSurfaceColor(host.coverSurfaceColor)
        if (covered && host.drawsCoverFill) {
            fill = IslandFill(host.coverFillColor)
            host.invalidateCover()
        }
        visibility()
    }

    fun visibility() {
        val host = owner ?: return
        if (!needsCover || tile != null || !surfaceShown || !host.pageShown) {
            uncover(host)
        } else if (!covered && remaining > 0) {
            started = SystemClock.uptimeMillis()
            host.coverHostView.postDelayed(stalled, remaining)
            covered = true
            fill = if (host.drawsCoverFill) IslandFill(host.coverFillColor) else null
            block(host)
            host.invalidateCover()
        }
    }

    /** Hold the native cover while Home Assistant's surface overlaps or is still visible behind this card. */
    fun coverForHandoff() {
        if (handoffCovered) return
        val hadCover = needsCover
        handoffCovered = true
        if (!hadCover) remaining = STALLED_MS
        visibility()
    }

    /** Home Assistant's surface is hidden again; keep the cover only if another gate still waits. */
    fun uncoverHandoff() {
        if (!handoffCovered) return
        handoffCovered = false
        visibility()
    }

    /** The restored surface produced its first frame; ignore composites that arrived while hidden. */
    fun composited() {
        if (!surfaceShown || !awaitingComposite) return
        awaitingComposite = false
        visibility()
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
        // Gecko may send its only content paint behind HA. Remember it for the next surface show.
        if (painted) return
        painted = true
        if (surfaceShown) visibility()
    }

    private fun timeout() {
        painted = true
        handoffCovered = false
        awaitingComposite = false
        remaining = 0L
        owner?.let(::uncover)
    }

    private fun uncover(host: IslandCoverHost) {
        if (!covered) return
        remaining = (remaining - (SystemClock.uptimeMillis() - started)).coerceAtLeast(0L)
        host.coverHostView.removeCallbacks(stalled)
        covered = false
        fill = null
        unblock(host)
        host.invalidateCover()
    }

    private fun block(host: IslandCoverHost) {
        downTime?.let { down ->
            downTime = null
            blockedGesture = true
            val cancel = MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            try { host.cancelPageGesture(cancel) } finally { cancel.recycle() }
        }
        val group = host.coverHostView
        accessibility = view.importantForAccessibility
        focusability = group.descendantFocusability
        group.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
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

    private fun unblock(host: IslandCoverHost) {
        for ((child, inTouchMode) in focusable) {
            if (inTouchMode) child.isFocusableInTouchMode = true else child.isFocusable = true
        }
        focusable.clear()
        host.coverHostView.descendantFocusability = focusability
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
        val host = owner ?: return
        painted = true
        awaitingComposite = false
        uncover(host)
        tile = error
        block(host)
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
        val host = owner ?: return
        shrinkPosted = true
        host.coverHostView.postOnAnimation(next)
    }

    fun resume(): Int {
        val height = tile?.height?.takeIf { it > 0 } ?: before
        endWaiting()
        return height
    }

    private fun endWaiting() {
        if (tile == null) return
        val host = owner
        shrink?.let { host?.coverHostView?.removeCallbacks(it) }
        shrink = null
        shrinkPosted = false
        view.clipBounds = null
        host?.let(::unblock)
        tile = null
    }

    private fun resetInput() {
        blockedGesture = false
        downTime = null
        blockedKeys.clear()
    }

    fun detach() {
        resetInput()
        val host = owner ?: return
        uncover(host)
        shrink?.let {
            host.coverHostView.removeCallbacks(it)
            it.run()
        }
        view.clipBounds = null
    }

    fun leave(release: Boolean = false) {
        owner?.let(::uncover)
        endWaiting()
        resetInput()
        awaitingComposite = false
        if (release) {
            handoffCovered = false
            view.setTag(R.id.vitro_island_load, null)
        }
    }

    companion object {
        const val STALLED_MS = 5_000L

        fun of(view: View) = view.getTag(R.id.vitro_island_load) as? IslandLoad

        fun bind(page: Page, reload: Boolean, cold: Boolean = true): IslandLoad {
            val previous = of(page.view)
            if (!reload && previous != null) return previous
            return IslandLoad(page, (previous?.attempt ?: 0) + 1, cold).also { page.view.setTag(R.id.vitro_island_load, it) }
        }

        /** IslandSurfaces can hide a page before its card exists, or while the page is parked. */
        fun surfaceShown(surface: View, shown: Boolean) {
            var ancestor: View? = surface
            while (ancestor != null) {
                of(ancestor)?.let { load ->
                    val wasShown = load.surfaceShown
                    load.surfaceShown = shown
                    if (shown && !wasShown && load.painted && load.tile == null && load.owner?.pageShown == true) {
                        load.awaitingComposite = true
                        load.remaining = STALLED_MS
                    }
                    load.visibility()
                    return
                }
                ancestor = ancestor.parent as? View
            }
        }
    }
}
