/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.os.Handler
import android.os.SystemClock
import dev.glassworks.shard.ShardStatus

/**
 * A running shard's status line (#2492, [ShardStatus]): what the Shards pages show under its name, on the panel and on
 * Manage. Plain text, one line, at most [ShardStatus.MAX_LENGTH] characters; at most one change shown a second, the
 * last of a burst winning, applied on [main]. [stop] clears it for good, when the shard stops.
 */
class ShardStatusLine(
    private val main: Handler,
    private val now: () -> Long = SystemClock::uptimeMillis,
) : ShardStatus {
    /** One line as shown: its text, cleaned, and its state. */
    class Line(val text: String, val state: ShardStatus.State)

    /** The line shown now, or null. */
    @Volatile var current: Line? = null
        private set

    private val lock = Any()
    private var pending: Line? = null
    private var hasPending = false
    private var posted = false
    private var shownAt = Long.MIN_VALUE / 2
    private var stopped = false
    private val flush = Runnable { flush() }

    override fun show(text: String, state: ShardStatus.State) = offer(Line(clean(text), state))

    override fun clear() = offer(null)

    private fun offer(line: Line?) = synchronized(lock) {
        if (stopped) return@synchronized
        pending = line
        hasPending = true
        if (!posted) {
            posted = true
            main.postDelayed(flush, (shownAt + INTERVAL_MS - now()).coerceAtLeast(0L))
        }
    }

    private fun flush() = synchronized(lock) {
        posted = false
        if (stopped || !hasPending) return@synchronized
        current = pending
        pending = null
        hasPending = false
        shownAt = now()
    }

    /** The shard stopped: the line goes, and nothing it says after shows. */
    fun stop() = synchronized(lock) {
        stopped = true
        current = null
        pending = null
        hasPending = false
        main.removeCallbacks(flush)
    }

    companion object {
        /** The fewest milliseconds between two changes shown. */
        const val INTERVAL_MS = 1000L

        /** [text] as one line: line breaks and runs of space made one space, cut to [ShardStatus.MAX_LENGTH] with "…". */
        fun clean(text: String): String {
            val one = text.replace(Regex("\\s+"), " ").trim()
            return if (one.length <= ShardStatus.MAX_LENGTH) one else one.take(ShardStatus.MAX_LENGTH - 1).trimEnd() + "…"
        }
    }
}
