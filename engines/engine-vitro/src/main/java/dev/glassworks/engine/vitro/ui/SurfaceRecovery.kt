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
 *
 * On Android 10 a commit alone proves nothing either: the frame in the scratch buffer reports one too (#5481, [Reports]).
 */
internal class SurfaceRecovery(
    private val view: View,
    private val relayout: (View) -> Boolean = ::relayoutWindow,
    private val clock: () -> Long = SystemClock::uptimeMillis,
    commits: Boolean = Platform.hasFrameCommitCallbacks,
    private val newSurface: (View) -> Boolean = ::newWindowSurface,
    private val canDraw: (View) -> Boolean = ::windowCanDraw,
    scratchFrames: Boolean = Platform.scratchFramesReportAsCommitted,
    private val anotherFrame: (View) -> Unit = View::postInvalidateOnAnimation,
) {
    private val watch = Watch(commits)
    private val reports = if (scratchFrames) Reports() else null

    /** Android 10: whether a healthy window's frames are asked for their report, until [asksUntil] ([cameUp]). */
    private var asks = false
    private var asksUntil = 0L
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
    private val timeout = Runnable {
        // Hidden or asleep, no frame can come: the round ends here, and the window starts over when it shows again.
        if (reports != null && !canDraw(view)) watch.abandonRound()
        else act(watch.commitTimedOut(clock()), fromTimeout = true)
    }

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
        // Only during a recovery, and on Android 10 just after the window came up: otherwise a frame registers nothing.
        if (asks && clock() >= asksUntil) asks = false
        if (asks || watch.wantsCommit) {
            val round = watch.commitToRegister()
            if (reports != null) registerReport(reports, reports.next(clock(), round)) else round?.let(::registerCommit)
        }
        if (!checkPosted) {
            checkPosted = true
            view.post(check)
        }
        true
    }
    private val draw = ViewTreeObserver.OnDrawListener { watch.onDraw() }

    /** A frame of [round] reached the screen; one of a round since superseded counts for nothing ([Watch.onCommit]). */
    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    private fun registerCommit(round: Int) = register {
        watch.onCommit(round)
        if (!watch.wantsCommit) view.removeCallbacks(timeout)
    }

    /** Android 10: [frame]'s report. What it means is up to [reports]. */
    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    private fun registerReport(reports: Reports, frame: Reports.Frame) = register {
        val says = reports.through(frame, clock())
        if (says.confirmsRound && frame.round != null) watch.onCommit(frame.round)
        if (!watch.wantsCommit) view.removeCallbacks(timeout)
        // The display is asked only here, after a frame that was late or in a recovery.
        if (says.wantsAnother && canDraw(view)) {
            if (watch.wantsCommit) awaitCommit()
            anotherFrame(view)
        }
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    private fun register(callback: Runnable) {
        val observer = view.viewTreeObserver
        pendingCommit?.let { observer.unregisterFrameCommitCallback(it) }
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
        cameUp()
    }

    /**
     * The screen came on, or the window shows: for [ASKS_MS] each frame is asked for its report on Android 10. That's when a
     * display stalls (#3917). Later on a healthy window's frames cost nothing here.
     */
    fun cameUp() {
        if (reports == null || observer == null) return
        reports.startOver()
        asks = true
        asksUntil = clock() + ASKS_MS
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
        asks = false
        // Rounds only count up: a callback of a round from before counts for nothing once a new one opens.
        watch.reset()
        reports?.reset()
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

        /** The window can't draw now, so no frame will confirm the round. */
        fun abandonRound() {
            unconfirmed = false
            missed = 0
            relayouts = 0
            newSurfaces = 0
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

    /**
     * What a frame's report is worth on Android 10 (#5481). A frame that went into HWUI's scratch buffer reports as committed
     * like any other, and HWUI gives the surface up only when the next frame starts. So the next frame tells:
     *
     * - A frame that reports [LATE_MS] after its start or later may have waited in vain for its buffer. One more frame is asked
     *   for. If the surface is gone, that one draws nothing and [Watch] sees it. Without it a still page would keep the old
     *   picture until something on it changes. At most [MAX_EXTRA] in a row, until a frame is on time again: a page whose
     *   every frame is slow doesn't redraw itself forever.
     * - In a recovery the first report asks for a second frame, and only that one's confirms the round.
     *
     * Frames are asked only during a recovery and for [ASKS_MS] after the window came up ([cameUp]).
     *
     * Not seen: a frame that fails later than that on a page that then stands still, and a frame on a still page that fails at once, not after the 500 ms (4 s in some releases) HWUI waits for a
     * buffer. Its report is as quick as a real one's. Panels lose theirs to a display that stalls, which is late.
     */
    internal class Reports {
        /** An announced frame, in recovery round [round] or none. */
        class Frame(val number: Long, val start: Long, val round: Int?)

        /** What a report says. */
        class Says(val confirmsRound: Boolean, val wantsAnother: Boolean)

        private var announced = 0L
        private var through = 0L
        private var extra = 0
        private var seenRound: Int? = null

        fun next(now: Long, round: Int?): Frame = Frame(++announced, now, round)

        fun through(frame: Frame, now: Long): Says {
            // Several can report at once, the newest first: a lost frame reports with the one that made it.
            if (frame.number <= through) return NOTHING
            through = frame.number
            val late = now - frame.start >= LATE_MS
            if (!late) extra = 0
            if (frame.round != null && frame.round != seenRound) {
                seenRound = frame.round
                // Its own budget: what a slow page used up before doesn't count.
                extra = 0
                return ANOTHER
            }
            val again = late && extra < MAX_EXTRA
            if (again) extra++
            return Says(confirmsRound = frame.round != null, wantsAnother = again)
        }

        /** The window came up: late frames from before don't count. */
        fun startOver() {
            extra = 0
        }

        /** Another window, or the same one again: what is still out doesn't count. */
        fun reset() {
            through = announced
            extra = 0
            seenRound = null
        }

        companion object {
            /** Less than the 500 ms HWUI waits for a buffer at least. */
            const val LATE_MS = 400L

            /** Frames asked for in a row after late ones. */
            const val MAX_EXTRA = 3
            private val NOTHING = Says(confirmsRound = false, wantsAnother = false)
            private val ANOTHER = Says(confirmsRound = false, wantsAnother = true)
        }
    }

    private companion object {
        const val TAG = "Glassworks.Vitro"

        /** The S1's display took up to 736 ms to power on (#3917), and a few late frames can follow each other. */
        const val ASKS_MS = 10_000L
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

