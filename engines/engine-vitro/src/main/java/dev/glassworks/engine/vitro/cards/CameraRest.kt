/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.Handler
import android.view.View
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import kotlin.math.max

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
    fun seen(away: Int, screen: Int) {
        if (away == this.away) return
        val closer = away < this.away
        this.away = away
        if (resting && (away == 0 || closer && away <= screen && mayWake())) {
            resting = false
            changed()
        }
        restLater()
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

        /** How far [v], which is out of sight, is above or below its window, px: at least 1, as one scrolled away sideways is. */
        fun awayOf(v: View): Int {
            val at = IntArray(2).also(v::getLocationInWindow)
            return max(1, max(at[1] - v.rootView.height, -(at[1] + v.height)))
        }
    }
}
