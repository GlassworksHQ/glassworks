/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Rect
import android.os.Handler
import android.view.View
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.onScreenAfterPopUpSlide
import dev.glassworks.engine.vitro.ui.openingPopUp
import kotlin.math.max

/** getGlobalVisibleRect knows only the original slide, not a copy drawn across the loop boundary. */
internal fun View.cameraVisible(rect: Rect): Boolean {
    if (getGlobalVisibleRect(rect)) return true
    var ancestor = parent
    while (ancestor is View) {
        if (ancestor is SwipeCardView && ancestor.showsLoopCamera(this, rect)) return true
        ancestor = ancestor.parent
    }
    return false
}

/**
 * Lets a camera rest that nobody can see: [AFTER_MS] after its card was scrolled out of sight and nothing has moved since, it's paused
 * as in a hidden view (WebRTC closes its connection). Until then, and before this (#1549), only its drawing stops: four cameras out of
 * sight kept 90 % of a core busy on an S1. It wakes as a scroll brings its card within a screen of being seen, so its picture has a head
 * start, or once it's on screen. Main thread.
 *
 * [mayRest]: not a camera that takes long to start, nor More Info's, the only one that can be heard or talked to. [mayWake]: whether one
 * that's near, not on screen yet, can have a player without taking one from a camera that is.
 */
internal class CameraRest(private val main: Handler, private val mayRest: () -> Boolean, private val mayWake: () -> Boolean, private val changed: () -> Unit) {
    var resting = false
        private set

    /** How far off screen the card was last, px. */
    private var away = 0
    private val rest = Runnable {
        if (away > 0 && !resting && mayRest()) {
            resting = true
            changed()
        }
    }

    /** The card is [away] px off screen, 0 for on it, where a screen is [screen] px. */
    fun seen(away: Int, screen: Int, scrolled: Boolean = true) {
        if (away == this.away) return
        val closer = away < this.away
        this.away = away
        if (resting && (away == 0 || scrolled && closer && away <= screen && mayWake())) {
            resting = false
            changed()
        }
        restLater()
    }

    /** Starts already resting (card off screen after first layout): wakes once scrolled into the wake band or on screen. */
    fun startResting(away: Int, screen: Int) {
        main.removeCallbacks(rest)
        this.away = away.coerceAtLeast(1)
        resting = true
    }

    /** The camera starts: out of sight already, maybe. */
    fun start() = restLater()

    fun stop() {
        main.removeCallbacks(rest)
        resting = false
    }

    private fun restLater() {
        main.removeCallbacks(rest)
        if (away > 0 && !resting) main.postDelayed(rest, AFTER_MS)
    }

    companion object {
        const val AFTER_MS = 30_000L

        /** A camera whose first picture took longer than this stays open: its still would show for too long each time. */
        const val SLOW_MS = 3_000L

        /** The same for HLS, which has its first piece of video to wait for: over 2 s with a fast home, on an S1. */
        const val SLOW_HLS_MS = 6_000L

        fun slow(kind: CameraStreamKind, firstPictureMs: Long) = firstPictureMs > if (kind == CameraStreamKind.HLS) SLOW_HLS_MS else SLOW_MS

        /** Time from the player's surface to its first frame, excluding view-build time before the surface existed. */
        fun sinceSurfaceMs(startedAt: Long, surfaceAt: Long, sinceStartMs: Long, nowMs: Long): Long =
            if (surfaceAt >= 0L && startedAt >= 0L && surfaceAt > startedAt) minOf(sinceStartMs, (nowMs - surfaceAt).coerceAtLeast(0L)) else sinceStartMs

        /** Shared first-layout / scroll visibility step for dashboard camera cards (`PictureCardView`, `PictureImageElement`). */
        fun followView(
            view: View,
            feed: LiveCameraFeed,
            stream: Boolean,
            unavailable: Boolean,
            windowVisible: Boolean,
            visibleRect: Rect,
            scrolled: Boolean,
            earlyStarted: Boolean = false,
            clearEarly: () -> Unit = {},
            markEarly: () -> Unit = {},
        ) {
            if (!view.isAttachedToWindow || !view.isShown || !windowVisible) return
            // A live element without a CSS width needs the off-screen poster to acquire its natural size.
            val sized = view.width > 0 && view.height > 0
            if (!sized && (!stream || !view.isLaidOut)) return
            val screen = view.rootView.height
            val opening = view.openingPopUp()
            val on = sized && if (opening != null) view.onScreenAfterPopUpSlide(opening, screen) else view.cameraVisible(visibleRect)
            val away = if (on) 0 else awayOf(view)
            when {
                !feed.isRunning -> if (!unavailable) {
                    if (!stream || on) {
                        if (stream && opening != null) markEarly()
                        feed.start()
                        feed.setActive(true)
                    } else {
                        feed.startOffScreen(away, screen)
                    }
                }
                earlyStarted -> {
                    if (opening == null) clearEarly()
                    if (!on) feed.restImmediately(away, screen) else feed.seen(0, screen, scrolled)
                }
                feed.isHidden && !on -> feed.restImmediately(away, screen, onlyIfMayRest = true)
                else -> feed.seen(away, screen, sized && scrolled)
            }
        }

        /**
         * True when [view] or any ancestor strictly inside its [VitroView] page root has a pending layout (for example
         * after `promoteFirstScreen` inserts a tall deferred card above a prepared camera). Toggling `viewRoot` to
         * `VISIBLE` marks `viewRoot` itself dirty even when pre-laid-out children haven't moved, so we stop there.
         */
        internal fun layoutPendingInsideView(view: View): Boolean {
            var dirty = view.isLayoutRequested
            var p = view.parent
            while (p is View) {
                val gp = p.parent
                val ggp = gp?.parent
                if (p is VitroView || gp is VitroView || ggp is VitroView) return dirty
                if (p.isLayoutRequested) dirty = true
                p = gp
            }
            return false
        }

        /** Shared shown/window visibility step for dashboard camera cards (`PictureCardView`, `PictureImageElement`). */
        fun followShown(
            view: View,
            feed: LiveCameraFeed,
            stream: Boolean,
            unavailable: Boolean,
            windowVisible: Boolean,
            onSized: () -> Unit,
        ) {
            if (unavailable) return
            if (view.isShown && windowVisible) {
                if (!stream) {
                    feed.start()
                    feed.setActive(true)
                } else if ((view.isLaidOut || view.width > 0 && view.height > 0) && (feed.isRunning || !layoutPendingInsideView(view))) {
                    onSized()
                    if (feed.isRunning) feed.setActive(true)
                } else if (feed.isRunning) {
                    feed.setActive(true)
                }
            } else {
                feed.setActive(false)
            }
        }

        /** How far [v], which is out of sight, is above or below its window, px: at least 1, as one scrolled away sideways is. */
        fun awayOf(v: View): Int {
            val at = IntArray(2).also(v::getLocationInWindow)
            return max(1, max(at[1] - v.rootView.height, -(at[1] + v.height)))
        }
    }
}
