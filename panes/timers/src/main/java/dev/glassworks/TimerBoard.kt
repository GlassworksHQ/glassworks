/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.os.SystemClock
import dev.glassworks.i18n.Catalog

private val T = Catalog("timers")

/**
 * Voice timers (set via Home Assistant Assist) as absolute deadlines, for the on-screen countdown, and
 * the timers that have just finished, for the "timer done" screen. Written from the ESPHome thread,
 * read from the UI thread. Times are elapsedRealtime milliseconds; every function takes `now` so the
 * logic is testable on the JVM.
 */
object TimerBoard {
    /** One timer as Home Assistant reports it (VoiceAssistantTimerEventResponse). */
    data class Entry(val id: String, val name: String, val totalSeconds: Int, val secondsLeft: Int, val active: Boolean, val endsAt: Long? = null)

    /** A running or paused timer: [name] as HA sent it ("" when unnamed). */
    data class Shown(
        val id: String,
        val name: String,
        val endsAt: Long,
        val active: Boolean,
        val pausedLeft: Int,
        val totalSeconds: Int = 0,
        /** It's finished and waits behind something else ([waits]): its countdown stays at 0:00. */
        val over: Boolean = false,
    ) {
        /** What the screen calls it ("Timer" when unnamed). */
        val label: String get() = name.ifBlank { T("timers.unnamed") }

        /** Whole seconds left, rounded up while running (so 0:00 shows only at the very end). */
        fun secondsLeft(now: Long): Int =
            if (active) ((endsAt - now + 999) / 1000).toInt().coerceAtLeast(0) else pausedLeft.coerceAtLeast(0)

        /** Fraction of the timer still to run, 0..1 (1 when the total is unknown). */
        fun remaining(now: Long): Float {
            if (totalSeconds <= 0) return 1f
            val ms = if (active) (endsAt - now).toFloat() else pausedLeft * 1000f
            return (ms / (totalSeconds * 1000f)).coerceIn(0f, 1f)
        }

        /** The last 10 seconds of a running timer: the countdown warms up, and hidden timers come back. */
        fun hot(now: Long): Boolean = active && !over && secondsLeft(now) <= HOT_SECONDS
    }

    /** [at] starts the minute on screen even for a timer missed while the app was off. */
    data class Done(
        val name: String,
        val totalSeconds: Int,
        val at: Long,
        val id: String = "",
        val silenced: Boolean = false,
        val missedByMs: Long? = null,
        /** When it finished. [at] moves as it comes back from behind something, and this stays. */
        val since: Long = at,
    ) {
        /** One with the same id can finish again later: that's another. */
        fun isSame(other: Done) = id == other.id && name == other.name && since == other.since
    }

    /** The done screen ended with [timers] on it. [byPerson]: a tap or the wake word, not its time running out. */
    data class Dismissed(val timers: List<Done>, val byPerson: Boolean)

    /** A call is on the screen: what's finished waits for its end, unseen and unheard ([setCall]). */
    @Volatile var call = false; private set

    /** A notification's view is on the screen: what's finished waits for its end, unseen ([setView]). */
    @Volatile var view = false; private set

    /** Finished timers stand aside now. Their minute waits too, so none of them runs out behind something else. */
    val waits: Boolean get() = call || view

    fun setCall(on: Boolean, now: Long = SystemClock.elapsedRealtime()) = stand(on, view, now)
    fun setView(on: Boolean, now: Long = SystemClock.elapsedRealtime()) = stand(call, on, now)

    @Synchronized
    private fun stand(forCall: Boolean, forView: Boolean, now: Long) {
        val before = waits
        call = forCall
        view = forView
        if (before && !waits) done = done.map { it.copy(at = now) } // back with a whole minute
    }

    const val HOT_SECONDS = 10

    /** The done screen closes by itself this long after the last timer finished (as before 0.4.3). */
    const val DONE_HOLD_MS = 60_000L

    /** Soonest first. */
    @Volatile var timers: List<Shown> = emptyList(); private set

    /** Finished timers not yet dismissed, oldest first. */
    @Volatile var done: List<Done> = emptyList(); private set

    /**
     * Called (on the thread that dismissed: the main thread for a tap, the microphone's for the wake word) when the done screen is
     * dismissed or its time is over, so the remaining chimes can stop. Not for [dismiss]: who calls that knows.
     */
    @Volatile var onDismissed: ((Dismissed) -> Unit)? = null

    @Volatile internal var audible = true

    /** An inaudible finish counts as delivered once it is visible. */
    @Volatile var onShown: ((List<String>) -> Unit)? = null

    /** Somebody took this paused timer off the panel. It goes with the next [update]. */
    @Volatile var onRemove: ((id: String) -> Unit)? = null

    fun update(list: List<Entry>, now: Long = SystemClock.elapsedRealtime()) {
        timers = list.map {
            Shown(it.id, it.name.trim(), it.endsAt ?: (now + it.secondsLeft * 1000L), it.active, it.secondsLeft, it.totalSeconds)
        }.sortedWith(compareBy({ it.secondsLeft(now) }, { it.id }))
    }

    /**
     * A timer finished. HA's FINISHED event removes it from the list after this runs, so its length is
     * still in [timers]. Without an [id], the one of that name closest to its end is the one. One that is told again, as
     * Assist does with what nobody has heard yet when it's turned on, takes its own place.
     */
    @Synchronized
    fun finished(
        name: String,
        now: Long = SystemClock.elapsedRealtime(),
        id: String = "",
        totalSeconds: Int = 0,
        missedByMs: Long? = null,
        silent: Boolean = false,
    ) {
        val n = name.trim()
        val match = if (id.isNotEmpty()) timers.find { it.id == id } else timers.filter { it.name == n }.minByOrNull { it.secondsLeft(now) }
        done = done.filter { id.isEmpty() || it.id != id } + Done(n, totalSeconds.takeIf { it > 0 } ?: match?.totalSeconds ?: 0, now, id, silent, missedByMs)
    }

    /** Home Assistant dismissed the finished timer [id]; others stay on the done screen. False if it isn't there (any more). */
    @Synchronized
    fun dismiss(id: String): Boolean {
        val rest = done.filter { it.id != id || id.isEmpty() }
        return (rest.size < done.size).also { done = rest }
    }

    /** Home Assistant ended the ringing of the finished timer [id], which stays on screen. False if it isn't there or is silent already. */
    @Synchronized
    fun silence(id: String): Boolean {
        if (id.isEmpty() || done.none { it.id == id && !it.silenced }) return false
        done = done.map { if (it.id == id) it.copy(silenced = true) else it }
        return true
    }

    /** Clears the done list (tap, or [expire]); tells [onDismissed] if there was anything to clear. */
    fun dismissFinished() {
        clear(byPerson = true) { true }
    }

    /** Ends the done screen [DONE_HOLD_MS] after the last finish; true if it did. */
    fun expire(now: Long = SystemClock.elapsedRealtime()): Boolean = clear(byPerson = false) { !waits && now - it.at >= DONE_HOLD_MS }

    /** [dismissFinished], unless the done screen's time is over ([expire] ends it); true if it did. Any thread. */
    fun dismissInTime(now: Long = SystemClock.elapsedRealtime()): Boolean = clear(byPerson = true) { now - it.at < DONE_HOLD_MS }

    /** Clears the done list if [which] says so of the last to finish. One step: of two callers, one clears it. */
    private inline fun clear(byPerson: Boolean, which: (Done) -> Boolean): Boolean {
        val cleared = synchronized(this) {
            val last = done.lastOrNull() ?: return false
            if (!which(last)) return false
            done.also { done = emptyList() }
        }
        onDismissed?.invoke(Dismissed(cleared, byPerson))
        return true
    }

    fun format(seconds: Int): String {
        val s = seconds.coerceAtLeast(0)
        val locale = dev.glassworks.i18n.Language.locale
        return if (s >= 3600) String.format(locale, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        else String.format(locale, "%d:%02d", s / 60, s % 60)
    }

    /** Test hook: back to the start state. Public for tests. */
    fun reset() {
        timers = emptyList()
        done = emptyList()
        call = false
        view = false
        onDismissed = null
        onShown = null
        onRemove = null
        audible = true
    }
}
