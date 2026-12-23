/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

private val JS_DATE = Regex("""^(\d{4})-(\d{2})-(\d{2})(?:[T ](\d{2}):(\d{2})(?::(\d{2})(?:\.(\d+))?)?\s*(Z|[+-]\d{2}(?::?\d{2})?)?)?$""")

/**
 * What JavaScript's `new Date(text)` makes of an ISO date, in epoch ms: a date and time with an offset at that
 * instant, one without an offset in the panel's zone, and a date alone at UTC midnight. Null where JavaScript's would
 * be an Invalid Date (HA's formatters then throw and show the text as it is).
 */
internal fun jsDateMs(text: String): Long? {
    val m = JS_DATE.matchEntire(text.trim()) ?: return null
    val g = m.groupValues
    val year = g[1].toInt(); val month = g[2].toInt(); val day = g[3].toInt()
    val hasTime = g[4].isNotEmpty()
    val hour = if (hasTime) g[4].toInt() else 0
    val minute = if (hasTime) g[5].toInt() else 0
    val second = g[6].toIntOrNull() ?: 0
    val millis = g[7].takeIf { it.isNotEmpty() }?.padEnd(3, '0')?.substring(0, 3)?.toInt() ?: 0
    if (month !in 1..12 || day !in 1..31 || hour > 24 || minute > 59 || second > 59) return null
    val zone = g[8]
    val tz = when {
        !hasTime || zone == "Z" -> java.util.TimeZone.getTimeZone("UTC")
        zone.isEmpty() -> HaLocale.deviceTimeZone()
        else -> {
            val digits = zone.substring(1).replace(":", "")
            val minutes = digits.substring(0, 2).toInt() * 60 + (if (digits.length >= 4) digits.substring(2, 4).toInt() else 0)
            java.util.SimpleTimeZone((if (zone[0] == '-') -minutes else minutes) * 60_000, "")
        }
    }
    val cal = java.util.Calendar.getInstance(tz).apply {
        isLenient = false
        clear()
        set(year, month - 1, day, hour, minute, second)
        set(java.util.Calendar.MILLISECOND, millis)
    }
    return runCatching { cal.timeInMillis }.getOrNull()
}
