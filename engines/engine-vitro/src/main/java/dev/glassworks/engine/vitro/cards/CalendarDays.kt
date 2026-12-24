/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import java.util.Calendar
import java.util.TimeZone

/** The start of [ms]'s day in [tz], the calendar card's zone. */
internal fun startOfDay(ms: Long, tz: TimeZone): Long =
    Calendar.getInstance(tz).apply { timeInMillis = ms; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis

/** The start of the day [days] after [ms]'s: not its hour, as a day whose clocks skip midnight starts at 01:00. */
internal fun addDays(ms: Long, days: Int, tz: TimeZone): Long =
    startOfDay(Calendar.getInstance(tz).apply { timeInMillis = ms; add(Calendar.DAY_OF_MONTH, days) }.timeInMillis, tz)
