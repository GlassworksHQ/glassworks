/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import android.os.SystemClock

/**
 * What the screen did lately and why (#5421), for Manage's Screen page: the latest [KEPT], in memory, gone when the app
 * restarts. [ScreenPolicy] tells it on the main thread, as often as it likes: only a change is kept. [latest] is safe from
 * any thread. The words are made when somebody looks.
 */
class ScreenHistory {
    enum class Did {
        ON,
        /** Back from [DIMMED]. */
        BRIGHT,
        OFF, DIMMED,
        /** Dim's lowest step. */
        BLACK,
        /** Something kept it on past the idle timeout. */
        STAYED,
        /** Something would have lit it, and wasn't let. */
        REFUSED,
    }

    /**
     * [why] and its [seconds] are all that's kept of a [ScreenReason]: what a shard calls its own never gets here.
     * [at]: the time of day, in milliseconds since 1970.
     */
    class Entry(val did: Did, val why: ScreenReason.Why, val at: Long, val seconds: Int = 0)

    /** [since]: on [SystemClock.elapsedRealtime], as a panel can start with its clock wrong and set it later. */
    private class Kept(val did: Did, val why: ScreenReason.Why, val seconds: Int, val since: Long)

    private val kept = ArrayDeque<Kept>()
    private var now = Did.ON

    /** Newest first. */
    fun latest(): List<Entry> {
        val booted = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        return synchronized(kept) { kept.map { Entry(it.did, it.why, booted + it.since, it.seconds) } }.asReversed()
    }

    /** Where the screen is as the policy starts: nothing it did. */
    internal fun begin(on: Boolean) { now = if (on) Did.ON else Did.OFF }

    internal fun on(reason: ScreenReason) {
        if (now != Did.ON) went(Did.ON, if (now == Did.DIMMED) Did.BRIGHT else Did.ON, reason)
    }

    internal fun off(reason: ScreenReason) = went(Did.OFF, Did.OFF, reason)
    internal fun dimmed(reason: ScreenReason) = went(Did.DIMMED, Did.DIMMED, reason)
    internal fun black(reason: ScreenReason) = went(Did.BLACK, Did.BLACK, reason)
    internal fun stayed(reason: ScreenReason) = add(Did.STAYED, reason)

    /** Once for each kind while the screen stays as it is, with the latest time: people walk past a dark panel all day. */
    internal fun refused(reason: ScreenReason) {
        if (now == Did.ON) return
        synchronized(kept) {
            val again = kept.asReversed().takeWhile { it.did == Did.REFUSED }.firstOrNull { it.why == reason.why }
            if (again != null) kept.remove(again)
            add(Did.REFUSED, reason)
        }
    }

    private fun went(to: Did, did: Did, reason: ScreenReason) {
        if (now == to) return
        now = to
        add(did, reason)
    }

    private fun add(did: Did, reason: ScreenReason) = synchronized(kept) {
        kept.addLast(Kept(did, reason.why, reason.seconds, SystemClock.elapsedRealtime()))
        while (kept.size > KEPT) kept.removeFirst()
    }

    companion object { const val KEPT = 10 }
}
