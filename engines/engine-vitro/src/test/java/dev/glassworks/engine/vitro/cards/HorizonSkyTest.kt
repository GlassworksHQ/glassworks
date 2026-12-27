/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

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
            val track = HorizonTrack(day, sky.flip, sky.zone)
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
}
