/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.IslandSurfaces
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
    val requestsFrame: Boolean get() = false
    val coverHostView: ViewGroup
    fun invalidateCover() = coverHostView.invalidate()
    fun cancelPageGesture(cancel: MotionEvent)
    fun requestFrame(id: Int, height: Int): Boolean = false
}

/**
 * Paint and surface state follow the page across builds and trips to Home Assistant. A card shows
 * its live page only when painted, framed for the current surface generation, and Home Assistant's
 * fallback surface is hidden (or this card's own five-second limit expired). Main thread.
 */
internal class IslandLoad private constructor(
    private val page: Page,
    private val attempt: Int,
    cold: Boolean,
    private val surfaces: IslandSurfaces?,
) {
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
    internal var surfaceGen = 0
        private set
    private var framedGen = 0
    private var requestedGen = 0
    private var targetHeight = 0
    private var growing = false
    private var growthFromHeight = 0
    private var recoverUntil = 0L
    private var deferred = false
    private var surfaceShown = (LoadWhenSized.surfaceIn(view)?.visibility ?: View.VISIBLE) == View.VISIBLE
    private var surfaceWaiting = false
    private var timedOut = false
    private var remaining = STALLED_MS
    private var started = 0L
    private val stalled = Runnable { timeout() }
    private val grow = Runnable {
        deferred = false
        if (owner == null) return@Runnable
        if (growing && view.layoutParams?.height?.let { it in 1..growthFromHeight } == true) {
            finishGrowth()
            return@Runnable
        }
        view.requestLayout()
    }
    private var blockedHost: IslandCoverHost? = null
    private var accessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    private var focusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
    private var blockedGesture = false
    private var downTime: Long? = null
    private val blockedKeys = mutableSetOf<Int>()
    private val focusable = mutableListOf<Pair<View, Boolean>>()

    // Ignore composites queued before Android finished destroying and recreating the SurfaceView.
    private val surfaceCallback: SurfaceHolder.Callback? = LoadWhenSized.surfaceIn(view)?.let { sv ->
        object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (!surfaceWaiting) return
                surfaceWaiting = false
                maybeRequestFrame()
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceWaiting = true
            }
        }.also { sv.holder.addCallback(it) }
    }

    init {
        surfaces?.track(this)
    }

    var covered = false
        private set
    var fill: IslandFill? = null
        private set
    var tile: View? = null
        private set
    val blocksInput get() = covered || tile != null
    private val fallbackVisible get() = surfaces?.fallbackVisible == true
    private val needsCover get() = !timedOut && (!painted || framedGen < surfaceGen || fallbackVisible)

    fun surface() {
        val host = owner ?: return
        if (host.drawsCoverFill) page.setSurfaceColor(host.coverSurfaceColor)
        if (covered && host.drawsCoverFill) {
            fill = IslandFill(host.coverFillColor)
            host.invalidateCover()
        }
        visibility()
    }

    fun fallbackChanged() {
        if (fallbackVisible) resetBudget()
        visibility()
    }

    fun visibility() {
        val host = owner
        if (host == null || !needsCover || tile != null || !surfaceShown || !host.pageShown) {
            uncover()
        } else {
            if (!covered && remaining > 0) {
                started = SystemClock.uptimeMillis()
                host.coverHostView.postDelayed(stalled, remaining)
                covered = true
                fill = if (host.drawsCoverFill) IslandFill(host.coverFillColor) else null
                block(host)
                host.invalidateCover()
            }
            maybeRequestFrame()
        }
    }

    fun bridgeConnected() {
        requestedGen = 0
        maybeRequestFrame()
    }

    private fun maybeRequestFrame() {
        val host = owner ?: return
        if (!host.requestsFrame || !painted || framedGen >= surfaceGen) return
        if (tile != null || deferred || !surfaceShown || surfaceWaiting || !host.pageShown) return
        if (requestedGen == surfaceGen) return
        if (host.requestFrame(surfaceGen, targetHeight)) requestedGen = surfaceGen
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

    /** For JS-bridged islands this is only a hint; iframes have no bridge and rely on it after surfaceChanged. */
    fun composited() {
        if (!surfaceShown || surfaceWaiting || framedGen >= surfaceGen) return
        val host = owner ?: return
        if (host.requestsFrame) {
            maybeRequestFrame()
            return
        }
        framedGen = surfaceGen
        visibility()
    }

    /** The island bridge drew two animation frames on the visible page at the requested surface generation. */
    fun frame(id: Int) {
        if (id != surfaceGen || framedGen >= surfaceGen) return
        if (growing && targetHeight > 0 && targetHeight != view.height) return
        growing = false
        targetHeight = 0
        framedGen = surfaceGen
        visibility()
    }

    private fun resetBudget() {
        timedOut = false
        remaining = STALLED_MS
        if (!covered) return
        val host = blockedHost ?: owner ?: return
        started = SystemClock.uptimeMillis()
        host.coverHostView.removeCallbacks(stalled)
        host.coverHostView.postDelayed(stalled, remaining)
    }

    private fun timeout() {
        timedOut = true
        remaining = 0L
        painted = true
        framedGen = surfaceGen
        growing = false
        targetHeight = 0
        if (deferred) {
            deferred = false
            (blockedHost ?: owner)?.coverHostView?.removeCallbacks(grow)
            view.requestLayout()
        }
        uncover()
    }

    private fun uncover() {
        if (!covered) return
        remaining = (remaining - (SystemClock.uptimeMillis() - started)).coerceAtLeast(0L)
        val host = blockedHost ?: owner
        host?.coverHostView?.removeCallbacks(stalled)
        covered = false
        fill = null
        requestedGen = 0
        if (tile == null) unblock()
        host?.invalidateCover()
    }

    private fun block(host: IslandCoverHost) {
        if (blockedHost === host) return
        unblock()
        blockedHost = host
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

    private fun unblock() {
        val host = blockedHost ?: return
        blockedHost = null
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
        growing = false
        targetHeight = 0
        recoverUntil = 0L
        deferred = false
        host.coverHostView.removeCallbacks(grow)
        uncover()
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

    /** A tiny first report can precede async rendering. Only real growth consumes recovery. */
    fun beforeLayout(): Boolean {
        val host = owner ?: return true
        if (deferred) return false
        if (tile != null || recoverUntil == 0L || view.measuredHeight <= view.height || SystemClock.uptimeMillis() >= recoverUntil) return true
        val wasVisible = view.height > 1 && !covered && host.pageShown
        if (view.height > 1) recoverUntil = 0L
        growthFromHeight = view.height
        growing = true
        targetHeight = 0
        surfaceGen++
        requestedGen = 0
        resetBudget()
        visibility()
        // Resizing a live surface can discard the old buffer before the window displays the fill.
        if (wasVisible) {
            deferred = true
            host.coverHostView.postOnAnimation(grow)
        }
        return !deferred
    }

    fun afterLayout() {
        shrink?.let { next ->
            if (!shrinkPosted) {
                owner?.let { host ->
                    shrinkPosted = true
                    host.coverHostView.postOnAnimation(next)
                }
            }
        }
        if (!growing) {
            maybeRequestFrame()
            return
        }
        if (view.height <= 0) return
        if (view.height <= growthFromHeight) {
            finishGrowth()
            return
        }
        if (targetHeight != view.height) {
            if (targetHeight != 0) surfaceGen++
            targetHeight = view.height
            requestedGen = 0
        }
        maybeRequestFrame()
    }

    private fun finishGrowth() {
        growing = false
        targetHeight = 0
        framedGen = surfaceGen
        visibility()
    }

    fun resume(inline: Boolean = false): Int {
        val height = tile?.height?.takeIf { it > 0 } ?: before
        endWaiting(unblockNow = false)
        if (inline) recoverUntil = SystemClock.uptimeMillis() + STALLED_MS
        visibility()
        if (!covered) unblock()
        return height
    }

    private fun endWaiting(unblockNow: Boolean = true) {
        if (tile == null) return
        val host = blockedHost ?: owner
        shrink?.let { host?.coverHostView?.removeCallbacks(it) }
        shrink = null
        shrinkPosted = false
        view.clipBounds = null
        tile = null
        if (unblockNow && !covered) unblock()
    }

    private fun resetInput() {
        blockedGesture = false
        downTime = null
        blockedKeys.clear()
    }

    fun detach() {
        resetInput()
        val host = blockedHost ?: owner
        if (deferred) {
            deferred = false
            host?.coverHostView?.removeCallbacks(grow)
        }
        uncover()
        shrink?.let {
            host?.coverHostView?.removeCallbacks(it)
            it.run()
        }
        view.clipBounds = null
    }

    fun leave(release: Boolean = false) {
        val host = blockedHost ?: owner
        if (deferred) {
            deferred = false
            host?.coverHostView?.removeCallbacks(grow)
        }
        recoverUntil = 0L
        uncover()
        endWaiting()
        unblock()
        resetInput()
        requestedGen = 0
        if (growing) {
            growing = false
            targetHeight = 0
            surfaceGen++
        }
        if (release) {
            detachPage(clearSurfaces = true)
        }
    }

    private fun detachPage(clearSurfaces: Boolean) {
        surfaceCallback?.let { LoadWhenSized.surfaceIn(view)?.holder?.removeCallback(it) }
        surfaces?.untrack(this)
        view.setTag(R.id.vitro_island_load, null)
        if (clearSurfaces) view.setTag(R.id.vitro_island_surfaces, null)
    }

    companion object {
        const val STALLED_MS = 5_000L

        fun of(view: View) = view.getTag(R.id.vitro_island_load) as? IslandLoad

        fun bind(page: Page, reload: Boolean, cold: Boolean = true): IslandLoad {
            val previous = of(page.view)
            if (!reload && previous != null) return previous
            val surfaces = page.view.getTag(R.id.vitro_island_surfaces) as? IslandSurfaces
            previous?.let {
                it.leave(release = false)
                it.detachPage(clearSurfaces = false)
            }
            return IslandLoad(page, (previous?.attempt ?: 0) + 1, cold, surfaces).also {
                page.view.setTag(R.id.vitro_island_load, it)
            }
        }

        /** IslandSurfaces can hide a page before its card exists, or while the page is parked or cached. */
        fun surfaceShown(surface: View, shown: Boolean) {
            var ancestor: View? = surface
            while (ancestor != null) {
                of(ancestor)?.let { load ->
                    val wasShown = load.surfaceShown
                    load.surfaceShown = shown
                    if (shown && !wasShown) {
                        load.surfaceGen++
                        load.growing = false
                        load.targetHeight = 0
                        load.requestedGen = 0
                        load.resetBudget()
                    }
                    load.visibility()
                    return
                }
                ancestor = ancestor.parent as? View
            }
        }
    }
}
