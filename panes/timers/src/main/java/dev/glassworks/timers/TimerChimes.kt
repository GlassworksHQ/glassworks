/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import java.util.concurrent.Future

/**
 * The finished-timer chime: [COUNT] chimes [GAP_MS] apart so it's heard across the room, and [stop]
 * for when the done screen is dismissed (the chimes still to come are dropped and the one playing is
 * cut). [schedule] runs an action after a delay (the device's executor), [play] starts one chime,
 * [silence] stops the sound. A sound of the person's own can be longer than the gap: [play] returns the length in ms of
 * the one it started (0 for the built-in chime), and the next one waits for its end. It runs what it's given once that chime
 * can be heard, on any thread: never with the sound off, the volume at 0 or another sound in its place. Thread-safe.
 */
class TimerChimes(
    private val schedule: (delayMs: Long, action: () -> Unit) -> Future<*>,
    private val play: (heard: () -> Unit) -> Long,
    private val silence: () -> Unit,
) {
    /** The chimes still to come, or null when none are. */
    private var series: Series? = null

    private class Series(val heard: () -> Unit, var left: Int = COUNT) { var next: Future<*>? = null }

    /** More chimes are to come. */
    val ringing: Boolean @Synchronized get() = series != null

    /** A late reminder plays just once, leaving any other timer's remaining chimes in place. */
    @Synchronized
    fun ring(once: Boolean = false, heard: () -> Unit = {}) {
        if (once) {
            play(heard)
            return
        }
        series?.next?.cancel(false)
        chime(Series(heard).also { series = it })
    }

    /** One chime of [s], and the next one after it. Each measures its own sound: a new one can arrive between two. */
    @Synchronized
    private fun chime(s: Series) {
        if (series !== s) return // stopped or restarted as this one came due
        val gap = maxOf(GAP_MS, play(s.heard) + PAUSE_MS)
        if (--s.left > 0) s.next = schedule(gap) { chime(s) } else series = null
    }

    @Synchronized
    fun cancelRepeats() {
        series?.next?.cancel(false)
        series = null
    }

    @Synchronized
    fun stop() {
        cancelRepeats()
        silence()
    }

    companion object {
        const val COUNT = 3
        const val GAP_MS = 3_000L

        /** The least silence between two. */
        const val PAUSE_MS = 1_000L
    }
}
