/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager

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
 */
internal class SurfaceRecovery(
    private val view: View,
    private val relayout: (View) -> Boolean = ::relayoutWindow,
    private val clock: () -> Long = SystemClock::uptimeMillis,
) {
    private val watch = Watch()
    private var observer: ViewTreeObserver? = null
    private var checkPosted = false

    /** Runs after the traversal whose pre-draw posted it: whether that traversal drew, and what to do if not. */
    private val check = Runnable {
        checkPosted = false
        val canDraw = view.isAttachedToWindow && view.windowVisibility == View.VISIBLE && view.display?.state != Display.STATE_OFF
        when (val action = watch.afterTraversal(canDraw, clock())) {
            Watch.Action.None -> Unit
            Watch.Action.Redraw -> view.requestLayout()
            is Watch.Action.RedrawIn -> {
                view.removeCallbacks(traverse)
                view.postDelayed(traverse, action.ms)
            }
            Watch.Action.Relayout -> {
                Log.w(TAG, "The window drew nothing for ${Watch.MISSES} traversals in a row (its surface is gone): asking for a new one")
                if (!relayout(view)) Log.w(TAG, "The window's surface can't be asked for: no window layout params")
            }
        }
    }

    /**
     * Another traversal. Not [View.invalidate]: a view that was invalidated and hasn't drawn since ignores the next
     * invalidate, and no view draws while the surface is gone, so only a layout request still reaches the window.
     */
    private val traverse = Runnable { view.requestLayout() }

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        watch.onPreDraw()
        if (!checkPosted) {
            checkPosted = true
            view.post(check)
        }
        true
    }
    private val draw = ViewTreeObserver.OnDrawListener { watch.onDraw() }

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
        checkPosted = false
        observer?.takeIf { it.isAlive }?.let {
            it.removeOnPreDrawListener(preDraw)
            it.removeOnDrawListener(draw)
        }
        observer = null
    }

    /**
     * Counts traversals that drew nothing. A traversal runs the pre-draw listeners, then draws, which runs the draw
     * listeners. One that draws nothing is ordinary now and then (a pre-draw listener held a frame back, the screen is
     * off, the window is hidden), so only [MISSES] in a row while the window can draw count. At most [MAX_RELAYOUTS]
     * relayouts follow with no frame between them, [COOLDOWN_MS] apart, so a window that can't draw for another
     * reason isn't laid out again and again.
     */
    internal class Watch {
        sealed interface Action {
            /** The traversal drew, or the window can't draw now (hidden, the screen off): nothing to do. */
            object None : Action

            /** Ask for another traversal now, to see whether it draws. */
            object Redraw : Action

            /** Ask for another traversal in [ms]. */
            data class RedrawIn(val ms: Long) : Action

            /** Hand the window its layout params again, for a new surface. */
            object Relayout : Action
        }

        private var awaitingDraw = false
        private var missed = 0
        private var relayouts = 0
        private var lastRelayout = 0L

        fun onPreDraw() {
            awaitingDraw = true
        }

        fun onDraw() {
            awaitingDraw = false
            missed = 0
            relayouts = 0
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
            if (relayouts >= MAX_RELAYOUTS) return Action.None
            val wait = lastRelayout + COOLDOWN_MS - now
            if (relayouts > 0 && wait > 0) return Action.RedrawIn(wait)
            missed = 0
            relayouts++
            lastRelayout = now
            return Action.Relayout
        }

        fun reset() {
            awaitingDraw = false
            missed = 0
            relayouts = 0
        }

        companion object {
            /** Traversals in a row that drew nothing before the window is relaid out. */
            const val MISSES = 3

            /** Relayouts in a row, with no frame drawn between them, before the watch stops asking. */
            const val MAX_RELAYOUTS = 3

            /** The least time between two relayouts in a row. */
            const val COOLDOWN_MS = 1_000L
        }
    }

    private companion object {
        const val TAG = "Glassworks.Vitro"
    }
}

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
