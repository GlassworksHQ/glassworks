/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver

/**
 * Keeps Android 10 from crashing the app when the window loses its surface while [view], which holds a `SurfaceView`,
 * moves (#4949).
 *
 * When a buffer takes longer than 500 ms (4 s in some releases of Android 10, r30 and r41 among them), HWUI draws that
 * frame into a scratch buffer and gives the surface up in the next one. Preparing that next frame also hands the `SurfaceView`'s new position to a worker (`hwuiTask`), which reads
 * the window's `Surface`. HWUI lets the UI thread go before that worker is done, and `ThreadedRenderer` releases the
 * `Surface` at once: a null pointer in native code, which nothing can catch.
 *
 * HWUI does wait for its workers first when a frame holds a mutable bitmap it can't keep as a texture
 * (`TreeInfo.prepareTextures`, `DrawFrameTask::run`). So a frame that may be the one after a stall draws such a bitmap,
 * clipped away: one wider than any GPU's textures. It is in [view]'s own drawing, so it's there exactly when the
 * `SurfaceView` is.
 *
 * The wait costs the UI thread that frame's drawing time, so [Frames] says when: after a frame that stalled, and in the
 * first [Frames.SETTLE_MS] after the screen or the page came up once a frame isn't through before the next one starts. That
 * is when a panel really stalls: the S1 lost its surface only while its display powered on, which took up to 736 ms
 * (#3917). A stall starts those seconds again, and a web view that joins the window starts its own. One guarded web view
 * makes the whole window's frame wait, whether it moves or not: a scroll takes its step while the page is drawn, too late to
 * see here.
 *
 * Not covered: the frame after a first stall later on, if it starts before the stalled one has reported. That can be a
 * step of a scroll, or a single card's update on a still page. And a guarded frame that stalls itself keeps the UI thread
 * for as long as HWUI waits for the buffer: 500 ms, or 4 s in those releases.
 *
 * What the window shows is unchanged, and the surface is still lost: Vitro's `SurfaceRecovery` brings it back.
 */
@TargetApi(Build.VERSION_CODES.Q)
internal class LostSurfaceGuard(private val view: View, clock: () -> Long = SystemClock::uptimeMillis) {
    private val frames = Frames(clock)
    private var observer: ViewTreeObserver? = null
    private var asked: Runnable? = null
    private var on = true

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        val frame = frames.next()
        val report = Runnable { frames.through(frame) }
        // One at a time: with the display off Android runs this without drawing, and would keep every one of them.
        asked?.let(view.viewTreeObserver::unregisterFrameCommitCallback)
        view.viewTreeObserver.registerFrameCommitCallback(report)
        asked = report
        if (frame.waits != on) {
            on = frame.waits
            view.invalidate()
        }
        true
    }

    fun attach() {
        detach()
        frames.reset()
        observer = view.viewTreeObserver.also { it.addOnPreDrawListener(preDraw) }
    }

    /** The screen came on, or the window came up: its first frames may have to wait for the display. */
    fun cameUp() = frames.unsettle()

    fun detach() {
        observer?.takeIf { it.isAlive }?.let { o ->
            o.removeOnPreDrawListener(preDraw)
            asked?.let(o::unregisterFrameCommitCallback)
        }
        observer = null
        asked = null
    }

    fun draw(canvas: Canvas) {
        if (!on || !canvas.isHardwareAccelerated) return
        val save = canvas.save()
        canvas.clipRect(0, 0, 0, 0)
        canvas.drawBitmap(tooWide, 0f, 0f, null)
        canvas.restoreToCount(save)
    }

    /**
     * Which frames may be the one that loses the surface. Android 10 reports a frame that came through, but not every one
     * that was announced: a traversal with nothing to draw takes its callback along, and the next frame's replaces it. So
     * each has a number and its own start, and one that reports settles those before it too.
     */
    internal class Frames(private val clock: () -> Long) {
        /** An announced frame. It [waits] for HWUI's workers when it may lose the surface. */
        class Frame(val number: Long, val start: Long, val waits: Boolean)

        private var announced = 0L
        private var through = 0L
        private var stalled = true
        private var cameUp = 0L
        private var overlapped = false

        /** A traversal is about to draw. */
        fun next(): Frame {
            // Stays until the window has settled: switching it off redraws the web view, which would start another frame.
            overlapped = clock() - cameUp < SETTLE_MS && (overlapped || announced > through)
            return Frame(++announced, clock(), waits = stalled || overlapped)
        }

        /** [frame] came through. One that took the scratch buffer comes through too, but late. */
        fun through(frame: Frame) {
            // Several can report at once, the newest first.
            if (frame.number <= through) return
            through = frame.number
            stalled = clock() - frame.start >= STALL_MS
            if (stalled) unsettle()
        }

        /** For [SETTLE_MS] from now, a frame that isn't through before the next one may be a stalled one. */
        fun unsettle() {
            cameUp = clock()
        }

        /** Another window, or the same one again: nothing is known of its last frame, and what is still out doesn't count. */
        fun reset() {
            through = announced
            overlapped = false
            stalled = true
            unsettle()
        }

        companion object {
            /** HWUI gives up on a buffer after 500 ms, or 4 s in some releases (`CanvasContext::setSurface`). Less than either. */
            const val STALL_MS = 400L

            /** After this long, a frame that isn't through yet is only an ordinary slow one. */
            const val SETTLE_MS = 2_000L
        }
    }

    private companion object {
        /** Mutable, and wider than the largest texture of any GPU (16,384). 64 KB, for all web views together. */
        val tooWide: Bitmap by lazy(LazyThreadSafetyMode.NONE) { Bitmap.createBitmap(1 shl 16, 1, Bitmap.Config.ALPHA_8) }
    }
}
