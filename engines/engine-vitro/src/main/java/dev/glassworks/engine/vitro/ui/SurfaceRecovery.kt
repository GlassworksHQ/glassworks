/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.content.ContextWrapper
import android.graphics.PixelFormat
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import dev.glassworks.platform.Platform

/**
 * Gives [view]'s window a drawing surface again when Android has dropped it and won't ask for another (#1318).
 *
 * On Android 10, when a window's buffer queue keeps HWUI waiting for a buffer past its 500 ms dequeue timeout, HWUI
 * draws that frame into a scratch buffer and marks the surface failed for good (`ReliableSurface`). The next frame's
 * `reserveNext` fails, HWUI drops the surface, and `ThreadedRenderer` reports it lost: the window's renderer turns off
 * and `ViewRootImpl` releases its `Surface`. From then on every traversal still lays out and runs the pre-draw
 * listeners, but `draw()` returns at once on the invalid surface, and nothing asks the window manager for a new one.
 * The screen keeps the last frame until something relays the window out (a size, visibility or attribute change).
 * The device parity run caught this on CI's emulator, whose buffer queue a 1620x8100 screen starved: no frame for
 * 15 s and more, whatever the dashboard changed. A panel whose compositor stalled that long would show a stale
 * dashboard.
 *
 * The sign is a traversal that runs the pre-draw listeners and never reaches the draw listeners ([Watch]). After one,
 * the view asks for another traversal (a layout request); after [Watch.MISSES] in a row, with the window visible and the display on, the
 * window's own layout params go back to the window manager ([relayoutWindow]). That relayout hands `ViewRootImpl` a
 * valid `Surface` again, its renderer starts over on it, and the next frame draws the whole window.
 *
 * A relayout hands back a `Surface` on the window's same buffer queue. When that queue never drains (CI's #2946: after
 * a resize, every relayout's first buffer timed out again, 2,488 times in 18 minutes), relayouts can't help. On API 29
 * and up the watch knows: once it has relaid the window out, only a frame that reaches the screen (a frame commit,
 * [ViewTreeObserver.registerFrameCommitCallback]) ends the recovery, not a draw. After [Watch.MAX_RELAYOUTS] relayouts
 * that commit nothing, the window gets a new surface ([newWindowSurface]): its format goes to the equivalent one with
 * the same alpha, which the window manager can't change in place, so it builds a new surface and buffer queue. The
 * window shows nothing until its next frame, then redraws in full. Below API 29 there's no commit to go by, and the
 * watch works as before: a draw ends a recovery.
 */
internal class SurfaceRecovery(
    private val view: View,
    private val relayout: (View) -> Boolean = ::relayoutWindow,
    private val clock: () -> Long = SystemClock::uptimeMillis,
    commits: Boolean = Platform.hasFrameCommitCallbacks,
    private val newSurface: (View) -> Boolean = ::newWindowSurface,
    private val canDraw: (View) -> Boolean = ::windowCanDraw,
) {
    private val watch = Watch(commits)
    private var observer: ViewTreeObserver? = null
    private var checkPosted = false

    /** Runs after the traversal whose pre-draw posted it: whether that traversal drew, and what to do if not. */
    private val check = Runnable {
        checkPosted = false
        // Every healthy frame ends here. On Android 10 the display's state is a call to the system server each time
        // ([windowCanDraw]): asked after every frame, it was 7% of the main thread on the S1 while states came in.
        if (watch.missedDraw) act(watch.afterTraversal(canDraw(view), clock()), fromTimeout = false)
    }

    /**
     * A relayout or new surface whose frame hasn't reached the screen [Watch.COMMIT_TIMEOUT_MS] later ([Watch.commitTimedOut]):
     * a window that drew once on its stuck surface and then went idle (a still dashboard) asks for no traversal, so
     * nothing else would look again. Posted only while a relayout is unconfirmed.
     */
    private val timeout = Runnable { act(watch.commitTimedOut(clock()), fromTimeout = true) }

    /** The commit callback of the round in flight ([Watch.commitToRegister]), to unregister on detach. */
    private var pendingCommit: Runnable? = null

    private fun act(action: Watch.Action, fromTimeout: Boolean) {
        when (action) {
            Watch.Action.None -> Unit
            Watch.Action.Redraw -> view.requestLayout()
            is Watch.Action.RedrawIn -> {
                // The timeout waits out the cooldown itself; a traversal's check asks for another traversal then.
                val next = if (fromTimeout) timeout else traverse
                view.removeCallbacks(next)
                view.postDelayed(next, action.ms)
            }
            Watch.Action.Relayout -> {
                Log.w(TAG, if (fromTimeout) "The window's last relayout brought no frame to the screen: asking for a new surface again"
                    else "The window drew nothing for ${Watch.MISSES} traversals in a row (its surface is gone): asking for a new one")
                if (!relayout(view)) Log.w(TAG, "The window's surface can't be asked for: no window layout params")
                awaitCommit()
            }
            Watch.Action.NewSurface -> {
                Log.w(TAG, "${Watch.MAX_RELAYOUTS} relayouts brought no frame to the screen (its buffer queue is stuck): building the window a new surface")
                if (!newSurface(view)) Log.w(TAG, "The window's surface can't be rebuilt: no window layout params")
                awaitCommit()
            }
        }
    }

    /** While a relayout or new surface is unconfirmed, one look [Watch.COMMIT_TIMEOUT_MS] later. */
    private fun awaitCommit() {
        view.removeCallbacks(timeout)
        if (watch.wantsCommit) view.postDelayed(timeout, Watch.COMMIT_TIMEOUT_MS)
    }

    /**
     * Another traversal. Not [View.invalidate]: a view that was invalidated and hasn't drawn since ignores the next
     * invalidate, and no view draws while the surface is gone, so only a layout request still reaches the window.
     */
    private val traverse = Runnable { view.requestLayout() }

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        watch.onPreDraw()
        // Only during a recovery, so a healthy window registers nothing per frame.
        watch.commitToRegister()?.let(::registerCommit)
        if (!checkPosted) {
            checkPosted = true
            view.post(check)
        }
        true
    }
    private val draw = ViewTreeObserver.OnDrawListener { watch.onDraw() }

    /** A frame of [round] reached the screen; one of a round since superseded counts for nothing ([Watch.onCommit]). */
    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    private fun registerCommit(round: Int) {
        val observer = view.viewTreeObserver
        pendingCommit?.let { observer.unregisterFrameCommitCallback(it) }
        val callback = Runnable {
            watch.onCommit(round)
            if (!watch.wantsCommit) view.removeCallbacks(timeout)
        }
        pendingCommit = callback
        observer.registerFrameCommitCallback(callback)
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    private fun unregisterCommit(observer: ViewTreeObserver, callback: Runnable) {
        observer.unregisterFrameCommitCallback(callback)
    }

    /** From [view]'s `onAttachedToWindow`. */
    fun attach() {
        detach()
        watch.reset()
        observer = view.viewTreeObserver.also {
            it.addOnPreDrawListener(preDraw)
            it.addOnDrawListener(draw)
        }
    }

    /** From [view]'s `onDetachedFromWindow`. */
    fun detach() {
        view.removeCallbacks(check)
        view.removeCallbacks(traverse)
        view.removeCallbacks(timeout)
        checkPosted = false
        observer?.takeIf { it.isAlive }?.let { o ->
            o.removeOnPreDrawListener(preDraw)
            o.removeOnDrawListener(draw)
            if (Platform.hasFrameCommitCallbacks) pendingCommit?.let { unregisterCommit(o, it) }
        }
        pendingCommit = null
        observer = null
        // Rounds only count up: a callback of a round from before counts for nothing once a new one opens.
        watch.reset()
    }

    /**
     * Counts traversals that drew nothing. A traversal runs the pre-draw listeners, then draws, which runs the draw
     * listeners. One that draws nothing is ordinary now and then (a pre-draw listener held a frame back, the screen is
     * off, the window is hidden), so only [MISSES] in a row while the window can draw count. At most [MAX_RELAYOUTS]
     * relayouts follow with no frame between them, [COOLDOWN_MS] apart, so a window that can't draw for another
     * reason isn't laid out again and again.
     *
     * With [commits] (API 29+), a relayout is confirmed only by a frame that reaches the screen ([onCommit]): a draw
     * alone doesn't end the recovery, since a surface whose buffer queue is stuck takes the draw and shows nothing.
     * Then [MAX_RELAYOUTS] relayouts that commit nothing lead to a new surface, at most [MAX_NEW_SURFACES] times, each
     * after its own round of relayouts and as far apart, and then the watch stops quietly until a frame commits.
     * Each relayout or new surface opens a round: a commit callback for every traversal of it ([commitToRegister]), as
     * Android 10 drops the one of a traversal with nothing to draw when another follows (#4949), a commit of an
     * older round ignored ([onCommit]), and one that hasn't come [COMMIT_TIMEOUT_MS] later moves the recovery on
     * ([commitTimedOut]), whether or not the window asks for another traversal.
     */
    internal class Watch(private val commits: Boolean = false) {
        sealed interface Action {
            /** The traversal drew, or the window can't draw now (hidden, the screen off): nothing to do. */
            object None : Action

            /** Ask for another traversal now, to see whether it draws. */
            object Redraw : Action

            /** Ask for another traversal in [ms]. */
            data class RedrawIn(val ms: Long) : Action

            /** Hand the window its layout params again, for a new surface. */
            object Relayout : Action

            /** Build the window a new surface and buffer queue: relayouts brought no frame to the screen. */
            object NewSurface : Action
        }

        private var awaitingDraw = false
        private var missed = 0
        private var relayouts = 0
        private var newSurfaces = 0
        private var lastRelayout = 0L
        private var unconfirmed = false
        private var round = 0

        /**
         * Whether the view should hear of the next frame commit: only after a relayout, until a frame commits. Never
         * without [commits] (below API 29), since [unconfirmed] is set only with them.
         */
        val wantsCommit: Boolean get() = unconfirmed

        /** The last traversal's pre-draw ran and nothing was drawn since: only then is there anything to check. */
        val missedDraw: Boolean get() = awaitingDraw

        fun onPreDraw() {
            awaitingDraw = true
        }

        fun onDraw() {
            awaitingDraw = false
            missed = 0
            if (!wantsCommit) {
                relayouts = 0
                newSurfaces = 0
            }
        }

        /** The round to ask a frame commit callback for now, or null: at each traversal while it's unconfirmed. */
        fun commitToRegister(): Int? = if (wantsCommit) round else null

        /** A frame of [forRound] reached the screen; a frame of an older round counts for nothing. */
        fun onCommit(forRound: Int = round) {
            if (forRound != round) return
            unconfirmed = false
            missed = 0
            relayouts = 0
            newSurfaces = 0
        }

        /** After a traversal whose pre-draw ran: [canDraw] when the window is visible and the display on. */
        fun afterTraversal(canDraw: Boolean, now: Long): Action {
            if (!awaitingDraw) return Action.None
            awaitingDraw = false
            if (!canDraw) {
                missed = 0
                return Action.None
            }
            if (++missed < MISSES) return Action.Redraw
            return escalate(now)
        }

        /**
         * [COMMIT_TIMEOUT_MS] after a relayout or new surface: if no frame of it has reached the screen, a round of
         * misses, so the recovery moves on (another relayout, or a new surface), traversals or not.
         */
        fun commitTimedOut(now: Long): Action {
            if (!unconfirmed) return Action.None
            return escalate(now)
        }

        private fun escalate(now: Long): Action {
            // Its last new surface brought no frame either: nothing more to try until one commits.
            if (newSurfaces >= MAX_NEW_SURFACES) return Action.None
            val stronger = relayouts >= MAX_RELAYOUTS
            if (stronger && !commits) return Action.None
            val wait = lastRelayout + COOLDOWN_MS - now
            if ((relayouts > 0 || newSurfaces > 0) && wait > 0) return Action.RedrawIn(wait)
            missed = 0
            lastRelayout = now
            unconfirmed = commits
            round++
            if (stronger) {
                newSurfaces++
                relayouts = 0
                return Action.NewSurface
            }
            relayouts++
            return Action.Relayout
        }

        fun reset() {
            awaitingDraw = false
            missed = 0
            relayouts = 0
            newSurfaces = 0
            unconfirmed = false
        }

        companion object {
            /** Traversals in a row that drew nothing before the window is relaid out. */
            const val MISSES = 3

            /** Relayouts in a row, with no frame between them, before the watch asks for more (or, without commits, stops). */
            const val MAX_RELAYOUTS = 3

            /** New surfaces in a row, with no frame committed between them, before the watch stops asking. */
            const val MAX_NEW_SURFACES = 2

            /** The least time between two relayouts (or new surfaces) in a row. */
            const val COOLDOWN_MS = 1_000L

            /** How long a relayout or new surface has for a frame to reach the screen before the recovery moves on. */
            const val COMMIT_TIMEOUT_MS = COOLDOWN_MS
        }
    }

    private companion object {
        const val TAG = "Glassworks.Vitro"
    }
}

/** [view]'s window shows and its display is on, so a traversal should draw. The display's state may be a call to the system server. */
internal fun windowCanDraw(view: View): Boolean =
    view.isAttachedToWindow && view.windowVisibility == View.VISIBLE && view.display?.state != Display.STATE_OFF

/**
 * Hands [view]'s window its own layout params again, as `Window.setAttributes` does: the window manager relays the
 * window out, and a window whose `Surface` was released gets a valid one. False when [view]'s root holds no window
 * layout params (it isn't the root of a window) or the window manager refused.
 */
internal fun relayoutWindow(view: View): Boolean {
    val root = view.rootView
    val params = root.layoutParams as? WindowManager.LayoutParams ?: return false
    val wm = view.context.getSystemService(WindowManager::class.java) ?: return false
    return runCatching { wm.updateViewLayout(root, params) }.isSuccess
}

/**
 * Builds [view]'s window a new surface: its pixel format goes to the equivalent one with the same alpha
 * ([equivalentFormat]), which the window manager can't change on a live surface, so it destroys the surface and builds
 * a new one with a new buffer queue (Android 10's `WindowManagerService.relayoutWindow`, `FORMAT_CHANGED`). Through the
 * activity's [Window] when there is one, so its own attributes agree. The window shows nothing until it draws again.
 */
internal fun newWindowSurface(view: View): Boolean {
    val window = view.context.activityWindow()
    if (window != null) {
        return runCatching { window.setFormat(equivalentFormat(window.attributes.format)) }.isSuccess
    }
    val root = view.rootView
    val params = root.layoutParams as? WindowManager.LayoutParams ?: return false
    val wm = view.context.getSystemService(WindowManager::class.java) ?: return false
    params.format = equivalentFormat(params.format)
    return runCatching { wm.updateViewLayout(root, params) }.isSuccess
}

/** The other format of the same kind: opaque for opaque, with alpha for alpha, so the window looks the same. */
internal fun equivalentFormat(format: Int): Int = when (format) {
    PixelFormat.OPAQUE -> PixelFormat.RGBX_8888
    PixelFormat.RGBX_8888 -> PixelFormat.OPAQUE
    PixelFormat.RGBA_8888 -> PixelFormat.TRANSLUCENT
    else -> if (PixelFormat.formatHasAlpha(format)) PixelFormat.RGBA_8888 else PixelFormat.OPAQUE
}

private fun android.content.Context.activityWindow(): Window? {
    var c: android.content.Context? = this
    while (c != null) {
        if (c is Activity) return c.window
        c = (c as? ContextWrapper)?.baseContext
    }
    return null
}

