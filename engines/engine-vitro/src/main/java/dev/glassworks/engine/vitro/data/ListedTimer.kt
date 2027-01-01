/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** One timer of a `timer_list` entity, as `timer_list/item/subscribe` sends it (Home Assistant 2026.12 on). Durations are seconds. */
internal data class ListedTimer(
    val id: String,
    val name: String?,
    val status: Status,
    val createdDuration: Double,
    val totalDuration: Double,
    val finishesAt: Long?,
    val pausedRemaining: Double,
    val endedAt: Long?,
) {
    /** In the order the card lists them: a finished one needs attention, then the ones that run, then the paused. */
    enum class Status { FINISHED, ACTIVE, PAUSED, OTHER }

    /** `timerListTimerRemaining`: seconds left at [now], by this device's clock for one that runs. */
    fun remaining(now: Long): Double = when (status) {
        Status.ACTIVE -> if (finishesAt == null) 0.0 else max(0.0, (finishesAt - now) / 1000.0)
        Status.PAUSED -> pausedRemaining
        else -> 0.0
    }

    /** `timerListTimerVisible`: a finished one for five minutes. Home Assistant keeps it longer. */
    fun visible(now: Long): Boolean = when (status) {
        Status.ACTIVE, Status.PAUSED -> true
        Status.FINISHED -> endedAt != null && now - endedAt < FINISHED_VISIBLE_MS
        Status.OTHER -> false
    }

    /** What the bar shows of it, 0 to 1. */
    fun fraction(now: Long): Float = if (totalDuration > 0) (remaining(now) / totalDuration).coerceIn(0.0, 1.0).toFloat() else 0f

    /** Its name, or how long it was made for: "5 minutes, 30 seconds". */
    fun label(locale: FrontendLocale = HaLocale.current): String =
        name?.takeIf { it.isNotEmpty() } ?: HaDuration.long(floor(createdDuration).toLong(), locale)

    companion object {
        const val FINISHED_VISIBLE_MS = 5 * 60_000L

        fun of(o: JSONObject): ListedTimer = ListedTimer(
            id = o.optString("timer_id"),
            name = if (o.isNull("name")) null else o.optString("name"),
            status = when (o.optString("status")) {
                "active" -> Status.ACTIVE
                "paused" -> Status.PAUSED
                "finished" -> Status.FINISHED
                else -> Status.OTHER
            },
            createdDuration = number(o, "created_duration"),
            totalDuration = number(o, "total_duration"),
            finishesAt = time(o, "finishes_at"),
            pausedRemaining = number(o, "paused_remaining"),
            endedAt = time(o, "ended_at"),
        )

        private fun number(o: JSONObject, key: String): Double = o.optDouble(key, 0.0).takeIf { it.isFinite() } ?: 0.0
        private fun time(o: JSONObject, key: String): Long? = if (o.isNull(key)) null else EntityStore.parseIsoEpochSeconds(o.optString(key))?.let { (it * 1000).toLong() }

        private fun list(a: JSONArray?): List<ListedTimer> = 
            (0 until (a?.length() ?: 0)).mapNotNull { a?.optJSONObject(it)?.let(::of) }.distinctBy { it.id } // A row is its timer's by the id.

        /** `applyTimerListMessage`: the whole list, or a change to one timer in it. */
        fun apply(timers: List<ListedTimer>, message: JSONObject): List<ListedTimer> {
            if (message.optString("type") == "timers") return list(message.optJSONArray("timers"))
            val timer = of(message.optJSONObject("timer") ?: return timers)
            return when {
                message.optString("event_type") == "removed" -> timers.filter { it.id != timer.id }
                timers.any { it.id == timer.id } -> timers.map { if (it.id == timer.id) timer else it }
                else -> timers + timer
            }
        }

        /** What the card lists at [now]: [visible] ones by [Status], the soonest to finish first in each. */
        fun shown(timers: List<ListedTimer>, now: Long): List<ListedTimer> =
            timers.filter { it.visible(now) }.sortedWith(compareBy({ it.status }, { it.remaining(now) }))

        /** `formatTimerListRemaining`: "9:53" or "1:02:05", and "0:35" under a minute, in Latin digits in every language. */
        fun clock(remaining: Double): String {
            val total = ceil(remaining).toLong()
            val hours = total / 3600
            val minutes = total % 3600 / 60
            fun two(n: Long) = n.toString().padStart(2, '0')
            return if (hours > 0) "$hours:${two(minutes)}:${two(total % 60)}" else "$minutes:${two(total % 60)}"
        }

        /**
         * When what [shown] shows changes next, ms from [now]: a second of the timer that finishes first, or a finished one that has been
         * there for five minutes. Null while nothing moves.
         */
        fun nextChange(shown: List<ListedTimer>, now: Long): Long? {
            val running = shown.filter { it.status == Status.ACTIVE && it.finishesAt != null && it.finishesAt > now }.minByOrNull { it.finishesAt!! }
            val second = running?.let { (it.finishesAt!! - now) % 1000 }?.let { if (it == 0L) 1000L else it }
            val gone = shown.filter { it.status == Status.FINISHED }.minOfOrNull { it.endedAt!! + FINISHED_VISIBLE_MS - now }?.coerceAtLeast(1)
            return listOfNotNull(second, gone).minOrNull()
        }
    }
}
