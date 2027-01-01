/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.jsTruthy
import org.json.JSONObject
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatterBuilder

/** hui-time-set-card-feature and its common/time-set.ts. A model belongs to one tile entity. */
internal class TimeSetModel {
    data class Time(val hour: Int = 0, val minute: Int = 0, val second: Int = 0) {
        val key get() = hour to minute
        override fun toString() = listOf(hour, minute, second).joinToString(":") { it.toString().padStart(2, '0') }
    }

    // Identity matters: two writes can have the same time. Service success isn't an entity report.
    class Write(val time: Time, val service: String, val data: JSONObject)
    private val waiting = mutableListOf<Write>()
    private var selection: Write? = null
    private var reported: Time? = null
    val time: Time? get() = selection?.time ?: reported

    fun report(state: EntityState?) {
        val next = state?.let(::parse)
        if (state == null || next?.key != reported?.key) {
            val index = waiting.indexOfFirst { it.time.key == next?.key }
            if (index == -1) waiting.clear() else waiting.subList(0, index + 1).clear()
            if (waiting.none { it === selection }) selection = null
        }
        reported = next
    }

    fun fail(write: Write) {
        waiting.remove(write)
        if (selection === write) selection = null
    }

    fun change(state: EntityState, edit: (Time) -> Time): Write? {
        if (!supports(state) || disabled(state)) return null
        report(state)
        val next = edit(time ?: Time())
        if (time?.key == next.key) return null
        val data = JSONObject().put("entity_id", state.entityId)
        when (state.domain) {
            "datetime" -> {
                val at = ProfileDateTime.zoned(state.state) ?: return null
                val local = at.toLocalDateTime().withHour(next.hour).withMinute(next.minute).withSecond(next.second)
                data.put("datetime", ProfileDateTime.iso(local))
            }
            else -> {
                data.put("time", next.toString())
                if (state.domain == "input_datetime" && jsTruthy(state.attributes["has_date"])) {
                    data.put("date", state.state.substringBefore(' '))
                }
            }
        }
        val service = if (state.domain == "input_datetime") "set_datetime" else "set_value"
        return Write(next, service, data).also { waiting += it; selection = it }
    }

    companion object {
        private val TIME = Regex("""^(\d{1,2}):(\d{2})(?::(\d{2}))?""")

        fun supports(s: EntityState) = s.domain == "time" || s.domain == "datetime" ||
            s.domain == "input_datetime" && jsTruthy(s.attributes["has_time"])

        fun disabled(s: EntityState) = s.state == "unavailable" || s.state == "unknown"

        private fun parse(state: EntityState): Time? {
            if (disabled(state)) return null
            if (state.domain == "datetime") return ProfileDateTime.zoned(state.state)?.let { Time(it.hour, it.minute, it.second) }
            val match = TIME.find(state.state.substringAfterLast(' ')) ?: return null
            val (h, m, s) = match.destructured
            return Time(h.toInt(), m.toInt(), s.toIntOrNull() ?: 0)
        }
    }
}

/** HA's toZonedDate and setDateTimeValue, shared by datetime rows and the time-set feature. */
internal object ProfileDateTime {
    private val ISO = DateTimeFormatterBuilder().appendInstant(3).toFormatter()

    fun zoned(value: String): ZonedDateTime? {
        val iso = value.replace(' ', 'T')
        val instant = try {
            OffsetDateTime.parse(iso).toInstant()
        } catch (_: DateTimeException) {
            try {
                LocalDateTime.parse(iso).atZone(HaLocale.deviceTimeZone().toZoneId()).toInstant()
            } catch (_: DateTimeException) {
                return null
            }
        }
        return instant.atZone(HaLocale.timeZone().toZoneId())
    }

    fun iso(local: LocalDateTime): String {
        // TZDate first interprets the wall time on the device. Its offset in the profile zone
        // picks the occurrence in a fold. A gap moves ahead by the gap length.
        val zone = HaLocale.timeZone().toZoneId()
        val device = local.atZone(HaLocale.deviceTimeZone().toZoneId())
        val preferred = zone.rules.getOffset(device.toInstant())
        return ISO.format(ZonedDateTime.ofLocal(local, zone, preferred).toInstant())
    }
}
