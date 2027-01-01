/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import dev.glassworks.TimerBoard
import dev.glassworks.i18n.Catalog

private val T = Catalog("timers")

/** Words of the timer views (0.4.3, direction B), in the panel's language (timers/en.json). Pure. */
object TimerTexts {

    /** The four lines of the done screen; "" means the line is not shown. */
    data class DoneTexts(val label: String, val main: String, val sub: String, val rest: String)

    /**
     * A timer's length as an adjective: "7-minute", "1-hour", "45-second", or "1 h 30 min" / "2 min 30 s"
     * when it isn't a whole unit; "" when unknown.
     */
    fun length(seconds: Int): String {
        if (seconds <= 0) return ""
        val h = seconds / 3600; val m = seconds / 60 % 60; val s = seconds % 60
        return when {
            seconds < 60 -> T("timers.length.second", "n" to seconds)
            seconds % 3600 == 0 -> T("timers.length.hour", "n" to h)
            seconds < 3600 && s == 0 -> T("timers.length.minute", "n" to m)
            s == 0 -> "${hours(h)} ${minutes(m)}"
            h == 0 -> "${minutes(m)} ${secs(s)}"
            else -> "${hours(h)} ${minutes(m)} ${secs(s)}"
        }
    }

    /** "A", "A and B", "A, B and C". */
    fun join(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items[0]
        else -> T("timers.list.last", "rest" to items.dropLast(1).joinToString(T("timers.list.separator")), "last" to items.last())
    }

    private fun hours(n: Int) = T("timers.unit.hours", "n" to n)
    private fun minutes(n: Int) = T("timers.unit.minutes", "n" to n)
    private fun secs(n: Int) = T("timers.unit.seconds", "n" to n)

    /**
     * The done screen for [done] (oldest first; not empty) while [running] are still going.
     *
     * One timer: "TIMER DONE" / its name ("Timer" if unnamed) / "7-minute timer".
     * Several: "2 TIMERS DONE" / "Eggs and Pasta" / "7-minute and 10-minute timers" (the lengths only
     * for two, and only if both are known). The last line lists up to two running timers.
     */
    fun done(done: List<TimerBoard.Done>, running: List<TimerBoard.Shown>, now: Long): DoneTexts {
        val n = done.size
        val label = T("timers.done.title", "count" to n.coerceAtLeast(1))
        val names = done.map {
            if (it.missedByMs != null && it.name.isBlank() && it.totalSeconds > 0)
                T("timers.done.length", "length" to length(it.totalSeconds))
            else it.name
        }
        val unnamed = T("timers.unnamed")
        val main = when {
            n <= 1 -> names.firstOrNull()?.ifBlank { unnamed } ?: unnamed
            names.all { it.isBlank() } -> T("timers.done.count", "count" to n)
            else -> join(names.map { it.ifBlank { unnamed } })
        }
        val lengths = done.map { length(it.totalSeconds) }
        val sub = when {
            done.any { it.missedByMs != null } -> join(done.map { whenEnded(it.missedByMs, n == 1) })
            n == 1 && lengths[0].isNotEmpty() -> T("timers.done.length", "length" to lengths[0])
            n == 2 && lengths.all { it.isNotEmpty() } -> T("timers.done.lengths", "lengths" to join(lengths))
            else -> ""
        }
        return DoneTexts(label, main, sub, rest(running, now))
    }

    /** Keep the age at the moment the panel came back, so accessibility doesn't announce it every second. */
    private fun whenEnded(missedByMs: Long?, single: Boolean): String {
        val seconds = ((missedByMs ?: 0L) / 1000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (seconds == 0) return T("timers.done.now")
        val age = short(if (seconds < 60) seconds else seconds / 60 * 60)
        return if (single) T("timers.done.ended", "time" to age) else T("timers.done.ago", "time" to age)
    }

    /** "Pasta 4:33", "Pasta 4:33  ·  Rice 12:10", "… +2 more"; "" when nothing runs. */
    fun rest(running: List<TimerBoard.Shown>, now: Long): String {
        if (running.isEmpty()) return ""
        val shown = running.take(2).joinToString("  ·  ") { t ->
            val time = TimerBoard.format(t.secondsLeft(now))
            if (t.active) T("timers.running", "name" to t.label, "time" to time) else T("timers.running.paused", "name" to t.label, "time" to time)
        }
        val more = running.size - 2
        return if (more > 0) "$shown  ·  ${T("timers.more", "count" to more)}" else shown
    }

    /** What the ring shows: "8:12", "1:02:15", and in the last 10 s just the seconds ("7"). */
    fun digits(t: TimerBoard.Shown, now: Long): String {
        val left = t.secondsLeft(now)
        return if (t.hot(now)) left.toString() else TimerBoard.format(left)
    }

    /** The tag under a ring: "PASTA", "TIMER", "PASTA · PAUSED" (upper-cased by the view). */
    fun tag(t: TimerBoard.Shown): String = if (t.active) t.label else T("timers.tag.paused", "name" to t.label)

    // ---------------------------------------------------------------- the board (#691: three or more timers)

    /** The board's heading: "Timers · 4" (upper-cased by the view). */
    fun boardTitle(n: Int): String = T("timers.board.title", "count" to n)

    /** A length in short: "10 min", "1 h 30 min", "45 s", "2 min 30 s"; "" when unknown. */
    fun short(seconds: Int): String {
        if (seconds <= 0) return ""
        val h = seconds / 3600; val m = seconds / 60 % 60; val s = seconds % 60
        return listOfNotNull(h.takeIf { it > 0 }?.let(::hours), m.takeIf { it > 0 }?.let(::minutes), s.takeIf { it > 0 }?.let(::secs))
            .joinToString(" ")
    }

    /** The line under a board row's name: its length, and for a paused timer what's left ("45 min · 24:30 left"). */
    fun boardLine(t: TimerBoard.Shown, now: Long): String {
        val length = short(t.totalSeconds)
        if (t.active) return length
        val left = T("timers.board.left", "time" to TimerBoard.format(t.secondsLeft(now)))
        return if (length.isEmpty()) left else "$length · $left"
    }

    /** A board row's time on the right: what's left ("8:11", "0:07"), or "Paused". */
    fun boardTime(t: TimerBoard.Shown, now: Long): String = if (t.active) TimerBoard.format(t.secondsLeft(now)) else T("timers.board.paused")

    /** The board's last line when it lists only some: "+2 more"; "" when it lists them all. */
    fun boardMore(total: Int, shown: Int): String = if (total > shown) T("timers.more", "count" to total - shown) else ""
}
