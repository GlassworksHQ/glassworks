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
    val bridgeGeneration: Int get() = 0
    val coverHostView: ViewGroup
    fun invalidateCover() = coverHostView.invalidate()
    fun cancelPageGesture(cancel: MotionEvent)
    fun requestFrame(id: Int, height: Int, frames: Int = 2): Int = 0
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
    pendingFrame: Boolean = false,
    waitingSurface: Boolean = false,
    pendingComposite: Boolean = false,
    hiddenByCard: Boolean = false,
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
    internal var surfaceGen = if (pendingFrame) 1 else 0
        private set
    private var framedGen = 0
    private var wsFramedGen = 0
    private var requestedGen = 0
    private var requestedBridge = 0
    private var surfaceHeightPx = 0
    private var targetHeight = 0
    private var growing = false
    private var growthFromHeight = 0
    private var recoveryRemaining = 0L
    private var recoveryStarted = 0L
    private var deferred = false
    internal var surfaceShown = (LoadWhenSized.surfaceIn(view)?.visibility ?: View.VISIBLE) == View.VISIBLE
        private set
    private var hiddenByCard = hiddenByCard
    private var surfaceWaiting = waitingSurface
    private var compositePending = pendingComposite
    private var oneFrame = waitingSurface
    private var rebuilding = false
    private var reattaching = false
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
    private var focusedBeforeBlock: View? = null
    private var focusAfterBlock: View? = null
    private var accessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    private var focusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
    private var blockedGesture = false
    private var downTime: Long? = null
    private val blockedKeys = mutableSetOf<Int>()
    private val focusable = mutableListOf<Pair<View, Boolean>>()

    // Invalidate the surface generation whenever Android destroys the SurfaceView; reject replies until surfaceChanged.
    private val surfaceCallback: SurfaceHolder.Callback? = LoadWhenSized.surfaceIn(view)?.let { sv ->
        object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                // GeckoView.requestNewSurface can toggle visibility back to VISIBLE while the card's ancestor is GONE.
                if (hiddenByCard) sv.post { syncSurface() }
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                val prev = surfaceHeightPx
                surfaceHeightPx = height
                reattaching = false
                if (surfaceWaiting) {
                    surfaceWaiting = false
                    visibility()
                    return
                }
                if (height > 0 && height != prev && (framedGen < surfaceGen || compositePending) &&
                    !(growing && (targetHeight == 0 || targetHeight == height))) {
                    oneFrame = false
                    surfaceGen++
                    requestedGen = 0
                    wsFramedGen = 0
                    maybeRequestFrame()
                }
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceWaiting = true
                compositePending = true
                if (!reattaching) oneFrame = true
                surfaceHeightPx = 0
                surfaceGen++
                growing = false
                targetHeight = 0
                requestedGen = 0
                wsFramedGen = 0
                resetBudget()
                visibility()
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
    private val needsCover get() = !timedOut && (!painted || rebuilding || framedGen < surfaceGen || compositePending || fallbackVisible)

    fun surface() {
        val host = owner ?: return
        page.setSurfaceColor(host.coverSurfaceColor)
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

    private fun syncSurface() {
        if (Platform.surfaceViewHidesWithParent) return
        val host = owner ?: return
        if (!host.coverHostView.isAttachedToWindow) return
        val sv = LoadWhenSized.surfaceIn(view) ?: return
        val held = IslandSurfaces.isHeld(sv)
        val wantVisible = host.coverHostView.isShown && !held
        if (wantVisible) {
            hiddenByCard = false
            if (sv.visibility == View.INVISIBLE || sv.visibility == View.VISIBLE) {
                // Mark shown before setVisibility: Android can invoke surfaceChanged synchronously inside it.
                onSurfaceShown(true)
                if (sv.visibility == View.INVISIBLE) sv.visibility = View.VISIBLE
            }
        } else if (!held) {
            hiddenByCard = true
            if (sv.visibility == View.VISIBLE) {
                onSurfaceShown(false)
                sv.visibility = View.INVISIBLE
            }
        } else if (!host.coverHostView.isShown) {
            hiddenByCard = true
        }
    }

    private fun onSurfaceShown(shown: Boolean) {
        val wasShown = surfaceShown
        surfaceShown = shown
        if (shown && !wasShown && !surfaceWaiting) {
            surfaceGen++
            growing = false
            targetHeight = 0
            requestedGen = 0
            requestedBridge = 0
            wsFramedGen = 0
            resetBudget()
        }
    }

    fun visibility() {
        syncSurface()
        val host = owner
        val visible = host != null && tile == null && surfaceShown && host.pageShown
        syncRecovery(visible)
        if (!visible || !needsCover) {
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

    /** True when this card is live on screen without a cover or waiting tile. */
    fun isLiveUncovered(): Boolean {
        val host = owner ?: return false
        return !covered && tile == null && surfaceShown && host.pageShown
    }

    /** Covers this island ahead of a one-frame deferred rebuild so detach does not punch a black hole. */
    fun coverForRebuild() {
        val host = owner ?: return
        if (tile != null || !surfaceShown || !host.pageShown) return
        rebuilding = true
        reattaching = true
        oneFrame = false
        growing = false
        targetHeight = 0
        requestedGen = 0
        wsFramedGen = 0
        resetBudget()
        visibility()
    }

    fun bridgeConnected() {
        maybeRequestFrame()
    }

    private fun maybeRequestFrame() {
        val host = owner ?: return
        if (!host.requestsFrame || !painted || (framedGen >= surfaceGen && !compositePending)) return
        if (rebuilding || tile != null || deferred || !surfaceShown || surfaceWaiting || !host.pageShown) return
        if (growing && targetHeight <= 0) return
        if (requestedGen == surfaceGen && requestedBridge == host.bridgeGeneration) return
        // Restored surfaces pre-arm 1 rAF in parallel with Gecko's first composite; growth, resizes and new surfaces use 2.
        val height = when {
            growing -> targetHeight
            surfaceHeightPx > 0 -> surfaceHeightPx
            else -> view.height.coerceAtLeast(0)
        }
        val frames = if (!growing && oneFrame) 1 else 2
        val sent = host.requestFrame(surfaceGen, height, frames)
        if (sent > 0) {
            requestedGen = surfaceGen
            requestedBridge = sent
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
        // Gecko may send its only content paint behind HA. Remember it for the next surface show.
        if (painted) return
        painted = true
        if (surfaceShown) visibility()
    }

    /**
     * Clears [compositePending] once Gecko composites after surfaceChanged. GeckoView's callback carries no
     * surface id, so for JS-bridged islands the page's own [frame] reply after surfaceChanged is the real guard.
     */
    fun composited() {
        if (!surfaceShown || surfaceWaiting) return
        val host = owner ?: return
        compositePending = false
        if (host.requestsFrame) {
            if (framedGen < surfaceGen && wsFramedGen == surfaceGen &&
                (!growing || (targetHeight > 0 && targetHeight == view.height))) {
                finishFrame()
            }
            return
        }
        if (framedGen < surfaceGen) finishFrame()
    }

    /** The island bridge drew the requested frames on the visible page for the current surface generation. */
    fun frame(id: Int) {
        if (!surfaceShown || surfaceWaiting || id != surfaceGen || framedGen >= surfaceGen) return
        if (growing && (targetHeight <= 0 || targetHeight != view.height)) return
        wsFramedGen = surfaceGen
        if (compositePending) return
        finishFrame()
    }

    private fun finishFrame() {
        growing = false
        targetHeight = 0
        oneFrame = false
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
        compositePending = false
        oneFrame = false
        rebuilding = false
        reattaching = false
        wsFramedGen = 0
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
        requestedBridge = 0
        if (tile == null) unblock()
        host?.invalidateCover()
    }

    private fun block(host: IslandCoverHost) {
        if (blockedHost === host) return
        unblock()
        blockedHost = host
        focusedBeforeBlock = view.findFocus()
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
        focusAfterBlock = group.rootView?.findFocus()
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
        val restore = focusedBeforeBlock
        val after = focusAfterBlock
        focusedBeforeBlock = null
        focusAfterBlock = null
        for ((child, inTouchMode) in focusable) {
            if (inTouchMode) child.isFocusableInTouchMode = true else child.isFocusable = true
        }
        focusable.clear()
        host.coverHostView.descendantFocusability = focusability
        view.importantForAccessibility = accessibility
        // Quick-cancel can run HandoffFocus.giveBack() while covered; retry focus once unblocked if nothing else took it.
        val current = host.coverHostView.rootView?.findFocus()
        if (restore != null && restore.isAttachedToWindow && restore.isShown && host.pageShown &&
            (current == null || current === after)) {
            restore.requestFocus()
        }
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

    private fun syncRecovery(visible: Boolean) {
        if (recoveryRemaining <= 0L) { recoveryStarted = 0L; return }
        val now = SystemClock.uptimeMillis()
        if (visible) {
            if (recoveryStarted == 0L) recoveryStarted = now
        } else if (recoveryStarted != 0L) {
            recoveryRemaining = (recoveryRemaining - (now - recoveryStarted)).coerceAtLeast(0L)
            recoveryStarted = 0L
        }
    }

    private fun recoveryActive(): Boolean {
        if (recoveryRemaining <= 0L) return false
        if (recoveryStarted != 0L) {
            val now = SystemClock.uptimeMillis()
            recoveryRemaining = (recoveryRemaining - (now - recoveryStarted)).coerceAtLeast(0L)
            recoveryStarted = if (recoveryRemaining > 0L) now else 0L
        }
        return recoveryRemaining > 0L
    }

    private fun clearRecovery() {
        recoveryRemaining = 0L
        recoveryStarted = 0L
    }

    fun waitForScript(error: View, height: Int, small: FrameLayout.LayoutParams?) {
        val host = owner ?: return
        painted = true
        growing = false
        targetHeight = 0
        clearRecovery()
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
        if (tile != null || view.measuredHeight <= view.height || !recoveryActive()) return true
        val wasVisible = view.height > 1 && !covered && host.pageShown
        if (view.height > 1) clearRecovery()
        growthFromHeight = view.height
        growing = true
        targetHeight = 0
        oneFrame = false
        surfaceGen++
        requestedGen = 0
        wsFramedGen = 0
        resetBudget()
        // Resizing a live surface can discard the old buffer before the window displays the fill.
        if (wasVisible) {
            deferred = true
            host.coverHostView.postOnAnimation(grow)
        }
        visibility()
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
        oneFrame = false
        if (!compositePending) framedGen = surfaceGen
        visibility()
    }

    fun resume(inline: Boolean = false): Int {
        val height = tile?.height?.takeIf { it > 0 } ?: before
        endWaiting(unblockNow = false)
        if (inline) {
            recoveryRemaining = STALLED_MS
            recoveryStarted = 0L
        }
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
        rebuilding = false
        resetInput()
        syncRecovery(false)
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
        rebuilding = false
        syncRecovery(false)
        focusedBeforeBlock = null
        focusAfterBlock = null
        uncover()
        endWaiting()
        unblock()
        resetInput()
        requestedGen = 0
        requestedBridge = 0
        if (release) {
            clearRecovery()
            hiddenByCard = false
            reattaching = false
            growing = false
            targetHeight = 0
            compositePending = false
            oneFrame = false
            wsFramedGen = 0
            detachPage(clearSurfaces = true)
        } else {
            reattaching = true
            oneFrame = false
            targetHeight = 0
            // Web islands restyle over their JS bridge and wait for a frame; iframes rely on surfaceDestroyed/onFirstComposite.
            if (host?.requestsFrame == true && (painted || growing)) {
                surfaceGen++
                wsFramedGen = 0
                resetBudget()
            }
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
            val pendingFrame = previous != null && (previous.framedGen < previous.surfaceGen || previous.surfaceWaiting || previous.compositePending)
            val waitingSurface = previous?.surfaceWaiting == true
            val pendingComposite = previous?.compositePending == true
            val hiddenByCard = previous?.hiddenByCard == true
            previous?.let {
                it.leave(release = false)
                it.detachPage(clearSurfaces = false)
            }
            return IslandLoad(page, (previous?.attempt ?: 0) + 1, cold, surfaces, pendingFrame, waitingSurface, pendingComposite, hiddenByCard).also {
                page.view.setTag(R.id.vitro_island_load, it)
            }
        }

        private fun ofSurface(surface: View): IslandLoad? {
            var ancestor: View? = surface
            while (ancestor != null) {
                of(ancestor)?.let { return it }
                ancestor = ancestor.parent as? View
            }
            return null
        }

        fun hidesSurface(surface: View): Boolean = ofSurface(surface)?.hiddenByCard == true

        fun restoreSurface(surface: View): Boolean {
            if (Platform.surfaceViewHidesWithParent) return false
            val load = ofSurface(surface) ?: return false
            val host = load.owner ?: return false
            if (!host.coverHostView.isAttachedToWindow) return false
            load.visibility()
            return true
        }

        /** IslandSurfaces can hide a page before its card exists, or while the page is parked or cached. */
        fun surfaceShown(surface: View, shown: Boolean) {
            ofSurface(surface)?.let { load ->
                load.onSurfaceShown(shown)
                load.visibility()
            }
        }
    }
}
