/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver

/**
 * Keeps Android 10 from crashing the app when the window loses its surface while [view], which holds a `SurfaceView`,
 * moves (#4949).
 *
 * When a buffer takes longer than 500 ms, HWUI draws that frame into a scratch buffer and gives the surface up in the
 * next one. Preparing that next frame also hands the `SurfaceView`'s new position to a worker (`hwuiTask`), which reads
 * the window's `Surface`. HWUI lets the UI thread go before that worker is done, and `ThreadedRenderer` releases the
 * `Surface` at once: a null pointer in native code, which nothing can catch.
 *
 * HWUI does wait for its workers first when a frame holds a mutable bitmap it can't keep as a texture
 * (`TreeInfo.prepareTextures`, `DrawFrameTask::run`). So a frame that may be the one after a stall draws such a bitmap,
 * clipped away: one wider than any GPU's textures.
 *
 * The wait costs the UI thread that frame's drawing time: used in every scroll, frames took up to twice as long on an
 * emulator. So only frames that may crash have it ([Frames]): the web view moves in them, and the frame before stalled, or
 * isn't through yet in the first [Frames.SETTLE_MS] after the screen or the page came up. That is when a panel really stalls: the S1 lost its surface
 * only while its display powered on, which took up to 736 ms (#3917). A first stall later on, in the middle of a scroll,
 * isn't covered.
 *
 * The bitmap is in [view]'s own drawing, so it's there exactly when the `SurfaceView` is.
 *
 * What the window shows is unchanged, and the surface is still lost: Vitro's `SurfaceRecovery` brings it back.
 */
@TargetApi(Build.VERSION_CODES.Q)
internal class LostSurfaceGuard(private val view: ViewGroup, clock: () -> Long = SystemClock::uptimeMillis) {
    private val frames = Frames(clock)
    private var observer: ViewTreeObserver? = null
    private var committed: Runnable? = null
    private var on = true

    // Where the SurfaceView was in the last frame, in the window. HWUI tells its worker only of a change.
    private val place = Matrix()
    private val placeNow = Matrix()
    private var size = 0L
    private var shown = false

    private fun moved(): Boolean {
        val surface = view.getChildAt(0) ?: view
        placeNow.reset()
        surface.transformMatrixToGlobal(placeNow)
        val sizeNow = surface.width.toLong() shl 32 or surface.height.toLong()
        val shownNow = surface.isShown
        if (placeNow == place && sizeNow == size && shownNow == shown) return false
        place.set(placeNow)
        size = sizeNow
        shown = shownNow
        return true
    }

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        val wait = frames.next(moved())
        committed?.let { view.viewTreeObserver.registerFrameCommitCallback(it) }
        if (wait != on) {
            on = wait
            view.invalidate()
        }
        true
    }

    fun attach() {
        detach()
        frames.reset()
        // A new one each time: a frame from before the last detach says nothing about this window.
        lateinit var mine: Runnable
        mine = Runnable { if (mine === committed) frames.committed() }
        committed = mine
        observer = view.viewTreeObserver.also { it.addOnPreDrawListener(preDraw) }
    }

    /** The screen came on, or the window came up: its first frames may have to wait for the display. */
    fun cameUp() = frames.unsettle()

    fun detach() {
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
        observer = null
        committed = null
    }

    fun draw(canvas: Canvas) {
        if (!on || !canvas.isHardwareAccelerated) return
        val save = canvas.save()
        canvas.clipRect(0, 0, 0, 0)
        canvas.drawBitmap(tooWide, 0f, 0f, null)
        canvas.restoreToCount(save)
    }

    /** Whether the next frame may crash: the web view moves in it, and the frame before stalled, or isn't through yet and the window came up just now. */
    internal class Frames(private val clock: () -> Long) {
        private var started = 0L
        private var waiting = 0
        private var stalled = true
        private var moving = true
        private var cameUp = 0L

        /** A frame is about to be drawn, in which the web view [moved]. True when it could be the one that loses the surface. */
        fun next(moved: Boolean): Boolean {
            if (moved) moving = true
            val risky = moving && (stalled || waiting > 0 && clock() - cameUp < SETTLE_MS)
            waiting++
            started = clock()
            return risky
        }

        /** A frame came through. One that took the scratch buffer comes through too, but late. */
        fun committed() {
            if (waiting > 0) waiting--
            stalled = clock() - started >= STALL_MS
            if (stalled) unsettle()
            // Until then: a frame can be called off after it was announced, and the move is in the next one.
            if (waiting == 0) moving = false
        }

        /** For [SETTLE_MS] from now, a frame that isn't through yet may be a stalled one. */
        fun unsettle() {
            cameUp = clock()
        }

        /** Nothing is known of the window's last frame: the next one counts as risky. */
        fun reset() {
            unsettle()
            waiting = 0
            stalled = true
            moving = true
        }

        companion object {
            /** HWUI gives up on a buffer after 500 ms (`ReliableSurface`). */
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
