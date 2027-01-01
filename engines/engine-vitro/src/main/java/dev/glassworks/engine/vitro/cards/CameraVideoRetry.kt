/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.Handler
import android.os.SystemClock

/**
 * When a camera that plays MJPEG because its video failed tries the video again. HA's `ha-camera-stream` (frontend
 * 20261125.7) never does by itself: it stays on MJPEG until the camera or Home Assistant comes back from being
 * unavailable, or the card is built again. A wall panel shows one page for days, so Vitro goes back on its own.
 *
 * - **A growing pause.** The first try comes [FIRST_MS] after the failure, and each pause is twice the last, up to
 *   [MAX_MS]. Video that played for [STEADY_MS] starts over from the first pause; video that keeps breaking off doesn't.
 * - **Only while the camera can be seen** ([mayTry]). The pause runs on meanwhile: one that ended out of sight is
 *   followed by a try as soon as the camera shows.
 * - **One camera at a time.** A try can take a decoder and a stream at Home Assistant, so cameras that failed together
 *   take turns. One that hasn't played after [TURN_MS] goes on trying, but no longer holds up the next.
 * - **Cameras that can talk, and what may be a doorbell, keep the longest pause** ([careful]): opening their video can
 *   wake them, or take the one call they can hold. It's asked again right before a try: Home Assistant's lists may have
 *   come meanwhile.
 * - **Only a free slot** ([freeSlotOnly]): a try never ends another camera's video.
 *
 * Main thread only.
 */
internal class CameraVideoRetry(
    private val main: Handler,
    private val mayTry: () -> Boolean,
    private val careful: () -> Boolean,
    private val tryNow: () -> Unit,
) {
    private var pause = FIRST_MS

    /** When the video failed for which a try waits ([SystemClock.elapsedRealtime]), or -1: none waits. */
    private var failedAt = -1L

    /** That try's pause, for a camera that isn't [careful]. */
    private var wait = FIRST_MS

    /** Since when video has played, or -1. */
    private var playsSince = -1L

    /** A try runs: its video hasn't shown a picture yet, and hasn't failed. */
    private var trying = false

    /**
     * From a try until its video shows or fails, also while it waits for a slot: it takes one only if it's free, and MJPEG
     * stays on screen meanwhile.
     */
    var freeSlotOnly = false
        private set

    private val due = Runnable { if (failedAt >= 0 && mayTry()) if (remaining() > 0) arm() else takeTurn() }
    private val turnOver = Runnable { leaveTurn() }
    private val start = Runnable {
        if (turn !== this) return@Runnable
        if (failedAt < 0 || !mayTry() || remaining() > 0) {
            leaveTurn()
            return@Runnable arm()
        }
        failedAt = -1L
        trying = true
        freeSlotOnly = true
        main.postDelayed(turnOver, TURN_MS)
        tryNow()
    }

    /** The camera's video failed and MJPEG plays for it. Called as often as it's true: one try waits at a time. */
    fun failed() {
        endTry()
        freeSlotOnly = false
        if (failedAt < 0) {
            val now = SystemClock.elapsedRealtime()
            if (playsSince >= 0 && now - playsSince >= STEADY_MS) pause = FIRST_MS
            playsSince = -1L
            failedAt = now
            wait = pause
            pause = (pause * 2).coerceAtMost(MAX_MS)
        }
        arm()
    }

    /** Video shows. */
    fun played() {
        if (playsSince < 0) playsSince = SystemClock.elapsedRealtime()
        cancel()
        freeSlotOnly = false
    }

    /** No try is needed now: the camera waits for a decoder instead. */
    fun cancel() {
        endTry()
        failedAt = -1L
        disarm()
    }

    /** The camera can be seen again or no longer, or Home Assistant's lists changed: a try goes by it. */
    fun changed() {
        if (mayTry()) arm() else disarm()
    }

    /** The camera pauses: a try that runs is over, one that waits stays due. */
    fun paused() {
        endTry()
        freeSlotOnly = false
        disarm()
    }

    /** What failed before says nothing any more (Home Assistant came back, a new run): the first pause comes next. */
    fun reset() {
        cancel()
        freeSlotOnly = false
        pause = FIRST_MS
        playsSince = -1L
    }

    /** How long the try that waits has to, ms. */
    private fun remaining() = failedAt + (if (careful()) MAX_MS else wait) - SystemClock.elapsedRealtime()

    private fun arm() {
        if (failedAt < 0 || !mayTry() || turn === this || this in line) return
        main.removeCallbacks(due)
        main.postDelayed(due, remaining().coerceAtLeast(0L))
    }

    private fun disarm() {
        main.removeCallbacks(due)
        line -= this
        if (!trying) leaveTurn()
    }

    private fun takeTurn() {
        if (turn != null) {
            line += this
            return
        }
        turn = this
        start.run()
    }

    private fun endTry() {
        if (!trying) return
        trying = false
        leaveTurn()
    }

    private fun leaveTurn() {
        main.removeCallbacks(turnOver)
        main.removeCallbacks(start)
        if (turn !== this) return
        val next = line.firstOrNull()
        turn = next
        if (next == null) return
        line -= next
        // Not from inside this camera's choice of players: the next one runs its own.
        next.main.post(next.start)
    }

    companion object {
        /** The pause before the first try. */
        const val FIRST_MS = 15_000L

        /** The longest pause between tries. */
        const val MAX_MS = 300_000L

        /** Video that played this long was back for good: the next failure starts from [FIRST_MS] again. */
        const val STEADY_MS = 60_000L

        /** How long a try keeps the other cameras from starting theirs. */
        const val TURN_MS = 10_000L

        /** Whose try runs, and who waits for the next turn, longest first. */
        private var turn: CameraVideoRetry? = null
        private val line = LinkedHashSet<CameraVideoRetry>()
    }
}
