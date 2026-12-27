/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.relays

import android.content.Context
import android.icu.text.DateFormat as Skeleton // its constants only: they are compiled in, so Android 6 needs no ICU
import android.text.format.DateFormat
import dev.glassworks.i18n.Language
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Whether the panel's clock can be shown. A panel without a battery for it starts in the past after a power cut, and
 * only the network puts it right. So the last time it had while Home Assistant answered is kept ([seen]), and an earlier
 * one than that isn't shown ([now]).
 */
class ClockTrust(private val load: () -> Long, private val save: (Long) -> Unit, private val wall: () -> Long = System::currentTimeMillis) {
    /** Home Assistant answers. Written about once an hour, and when the clock was set back. */
    fun seen() {
        val now = wall()
        val kept = load()
        if (now < kept || now - kept >= EVERY_MS) save(now)
    }

    /** The time, or null while the panel can't know it. */
    fun now(): Long? = wall().takeIf { it >= maxOf(load(), EARLIEST) }

    private companion object {
        const val EVERY_MS = 3_600_000L
        /** 2026-01-01 UTC: before this screen existed. */
        const val EARLIEST = 1_767_225_600_000L
    }
}

/** The offline screen's times, in the panel's language and its 12 or 24 hours. */
object OfflineTime {
    private fun hours(context: Context) = DateFormat.getBestDateTimePattern(Language.locale, if (DateFormat.is24HourFormat(context)) Skeleton.HOUR24_MINUTE else "hm")
    private fun format(pattern: String, at: Long) = SimpleDateFormat(pattern, Language.locale).format(Date(at))

    /** "9:41", without AM or PM: large on the wall. */
    fun clock(context: Context, at: Long): String = format(withoutHalf(hours(context)), at)

    /** "Friday, December 25". */
    fun date(at: Long): String = format(DateFormat.getBestDateTimePattern(Language.locale, Skeleton.MONTH_WEEKDAY_DAY), at)

    /** "9:12 AM", or "Dec 24" once that was another day. */
    fun since(context: Context, at: Long, now: Long): String =
        if (sameDay(at, now)) format(hours(context), at) else format(DateFormat.getBestDateTimePattern(Language.locale, Skeleton.ABBR_MONTH_DAY), at)

    internal fun withoutHalf(pattern: String): String = pattern.replace(HALF, "")

    private fun sameDay(a: Long, b: Long): Boolean {
        fun day(ms: Long) = Calendar.getInstance(Locale.ROOT).apply { timeInMillis = ms }.let { it.get(Calendar.YEAR) to it.get(Calendar.DAY_OF_YEAR) }
        return day(a) == day(b)
    }

    private val HALF = Regex("[\\s\\u00a0\\u202f]*[aBb]+[\\s\\u00a0\\u202f]*")
}
