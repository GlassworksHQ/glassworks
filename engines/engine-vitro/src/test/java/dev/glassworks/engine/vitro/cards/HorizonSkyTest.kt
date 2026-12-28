/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class HorizonSkyTest {
    // Invented points. No inputs or outputs came from a home.
    private fun location(lat: Int, lon: Int, elevation: Int, zone: String) = JSONObject()
        .put("latitude", lat).put("longitude", lon).put("elevation", elevation).put("time_zone", zone)

    @Test fun invalidOrIncompleteConfigDoesNotInventAHome() {
        assertNull(HorizonSky.from(JSONObject()))
        assertNull(HorizonSky.from(location(91, 0, 0, "UTC")))
        assertNull(HorizonSky.from(location(0, -181, 0, "UTC")))
        assertNull(HorizonSky.from(location(0, 0, 0, "Unknown/City")))
    }

    @Test fun matchesReleasedHorizonCard() {
        val places = listOf(
            location(52, -79, 111, "America/New_York"), location(-35, 147, 320, "Australia/Sydney"),
            location(81, 16, 15, "Europe/Oslo"), location(12, 77, -7, "Asia/Kolkata"),
            location(-72, 168, 0, "Pacific/Auckland"), location(0, 0, 0, "UTC"),
        ).map { requireNotNull(HorizonSky.from(it)) }
        val rows = requireNotNull(javaClass.getResourceAsStream("horizon.csv")).bufferedReader().use { it.readLines() }
        assertEquals(72, rows.size)
        for ((i, row) in rows.withIndex()) {
            val values = row.split(',').map { it.toDouble() }
            val sky = places[values[0].toInt()]
            val now = values[1].toLong()
            val day = sky.day(now)
            val track = HorizonTrack(day, sky.flip, sky.winterDarkness(now, sky.zone))
            val sun = track.sun(now)
            val pos = sky.position(now)
            val moon = track.moon(pos, sky.flip)
            val actual = listOf(day.dawn, day.rise, day.noon, day.set, day.dusk, pos.sunAltitude, pos.moonAltitude,
                pos.moonAzimuth, pos.lit, pos.lightAngle, pos.rotation, track.scale, track.horizon,
                sun.x, sun.y, track.riseX, track.setX, moon.x, moon.y)
            for ((column, value) in actual.withIndex()) {
                val tolerance = when (column) {
                    in 0..4 -> 1.0 // timestamps in ms
                    in 5..10 -> 0.000001 // angles and illuminated fraction
                    11 -> 0.001 // vertical scale
                    else -> 0.1 // SVG coordinates in the 550 by 150 viewBox
                }
                assertEquals("row $i field $column", values[column + 2], value?.toDouble() ?: -1.0, tolerance)
            }
        }
    }

    @Test fun dstSpringForwardRecomputesPreviousDayOnCachedSky() {
        val loc = location(52, -79, 111, "America/New_York")
        val cached = requireNotNull(HorizonSky.from(loc))
        val fresh = requireNotNull(HorizonSky.from(loc))
        // 2026-03-08 is US DST spring-forward (23 h day).
        // 2026-03-09 00:30 EDT = 04:30Z (now - 24h is Mar 7 23:30 EST).
        // 2026-03-09 01:10 EDT = 05:10Z (now - 24h is Mar 8 00:10 EST; solar noon on Mar 8 is 13:28 EDT so < 12h after).
        // 2026-03-09 01:35 EDT = 05:35Z (> 12h after Mar 8 solar noon -> advances to Mar 9).
        fun utc(year: Int, month: Int, day: Int, hour: Int, min: Int): Long =
            Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                clear()
                set(year, month - 1, day, hour, min, 0)
            }.timeInMillis
        val t0030 = utc(2026, 3, 9, 4, 30)
        val t0110 = utc(2026, 3, 9, 5, 10)
        val t0135 = utc(2026, 3, 9, 5, 35)

        cached.day(t0030)
        val at0110Cached = cached.day(t0110)
        val at0110Fresh = fresh.day(t0110)
        assertEquals("cached sky must match fresh sky after DST spring-forward", at0110Fresh.noon, at0110Cached.noon)
        val cal = Calendar.getInstance(TimeZone.getTimeZone("America/New_York")).apply { timeInMillis = at0110Cached.noon }
        assertEquals("still on March 8 solar day at 01:10 EDT", 8, cal.get(Calendar.DAY_OF_MONTH))

        val at0135Cached = cached.day(t0135)
        cal.timeInMillis = at0135Cached.noon
        assertEquals("advances to March 9 solar day at 01:35 EDT", 9, cal.get(Calendar.DAY_OF_MONTH))
    }

    @Test fun polarSeasonUsesCurrentInstantNotSelectedSolarNoon() {
        val utc = TimeZone.getTimeZone("UTC")
        val ny = TimeZone.getTimeZone("America/New_York")
        val sky = requireNotNull(HorizonSky.from(location(89, 0, 0, "UTC")))
        val mar1 = Calendar.getInstance(utc).apply {
            clear()
            set(2026, Calendar.MARCH, 1, 0, 5, 0)
        }.timeInMillis
        val day = sky.day(mar1)
        val noonCal = Calendar.getInstance(utc).apply { timeInMillis = day.noon }
        assertEquals("selected solar noon is still Feb 28", 28, noonCal.get(Calendar.DAY_OF_MONTH))
        assertNull(day.rise)
        assertFalse("March 1 in device UTC is northern spring, not winter darkness", sky.winterDarkness(mar1, utc))
        assertTrue("March 1 00:05Z is still Feb 28 in device America/New_York -> winter darkness", sky.winterDarkness(mar1, ny))
        val track = HorizonTrack(day, sky.flip, sky.winterDarkness(mar1, utc))
        assertEquals("polar-day curve puts horizon at bottom of curve (146 * scale)", 146.0 * track.scale, track.horizon, 0.2)
        assertTrue(sky.winterDarkness(mar1 - 600_000L, utc)) // Feb 28 23:55 UTC is still winter
    }
}
