/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.Handler
import android.os.SystemClock

/**
 * A card's timer that waits while nobody can see the card: its card is [CardSurface.paused] (culled, its view hidden,
 * HA's frontend in front, the screen off) or the view isn't shown. Paused, nothing runs, and the time it was due is
 * kept. Resumed, a time that passed meanwhile runs [onDue] at once (the catch-up: what the card shows is current
 * before it draws), and one still ahead runs when it comes, so a card culled and drawn again while scrolling does no
 * work it wouldn't have done anyway. [onDue] sets the next time itself ([schedule]). Main thread.
 */
internal class PausableTimer(
    private val handler: Handler,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val onDue: () -> Unit,
) {
    /** When [onDue] is due, by [clock]; [NONE] when nothing is set. */
    private var dueAt = NONE

    /** True while the card waits: nothing is posted. */
    var paused = false
        private set

    private val task = Runnable {
        dueAt = NONE
        onDue()
    }

    /** True while [onDue] is set to run (posted, or waiting for [setPaused] false). */
    val isScheduled: Boolean get() = dueAt != NONE

    /** True while [onDue] is posted to run (tests: nothing is posted while paused). */
    val isPosted: Boolean get() = dueAt != NONE && !paused

    /** [onDue] in [delayMs], replacing the time set before. */
    fun schedule(delayMs: Long) {
        handler.removeCallbacks(task)
        dueAt = clock() + delayMs
        if (!paused) handler.postDelayed(task, delayMs)
    }

    /** Nothing set any more. */
    fun cancel() {
        handler.removeCallbacks(task)
        dueAt = NONE
    }

    /** The card starts or stops waiting. */
    fun setPaused(paused: Boolean) {
        if (this.paused == paused) return
        this.paused = paused
        handler.removeCallbacks(task)
        if (paused || dueAt == NONE) return
        val left = dueAt - clock()
        if (left <= 0L) task.run() else handler.postDelayed(task, left)
    }

    private companion object {
        const val NONE = Long.MIN_VALUE
    }
}
