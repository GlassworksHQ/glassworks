/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaTimestamp
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.TimeZone

/** HA's `time_format`s, alone and with a style, as `hui-timestamp-display` writes them (its `Intl` answers from node 24). */
class HaTimestampTest {
    private val zone = TimeZone.getDefault()
    private val now = Instant.parse("2026-11-12T16:08:05Z").toEpochMilli()
    private val later = now + 3 * 3_600_000L

    @Before
    fun chicago() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
        HaLocale.deviceZoneChanged(null)
    }

    @After
    fun home() {
        HaLocale.set(FrontendLocale(), notify = false)
        TimeZone.setDefault(zone)
        HaLocale.deviceZoneChanged(null)
    }

    private fun shown(format: Any?) = HaTimestamp.text(later, HaTimestamp.format(format)!!, now).replace('\u202F', ' ').replace('\u00A0', ' ')
    private fun styled(type: String, style: String) = shown(JSONObject().put("type", type).put("style", style))

    @Test
    fun eachStyleIsItsOwn() {
        assertEquals("In 3 hr.", styled("relative", "short"))
        assertEquals("In 3 hours", styled("relative", "long"))
        assertEquals("3 hr", styled("total", "short"))
        assertEquals("3 hours", styled("total", "long"))
        assertEquals("11/12/2026", styled("date", "short"))
        assertEquals("11/12/2026, 1:08 PM", styled("datetime", "short"))
        assertEquals("1:08:05 PM", styled("time", "long"))
        HaLocale.set(FrontendLocale(language = "de"), notify = false)
        assertEquals("In 3 Std.", styled("relative", "short"))
        assertEquals("12.11.2026", styled("date", "short"))
    }

    @Test
    fun aStyleATypeDoesntHaveIsNone() {
        assertEquals(shown("date"), styled("date", "long"))
        assertEquals(shown("datetime"), styled("datetime", "long"))
        assertEquals(shown("time"), styled("time", "short"))
        assertEquals(shown("date"), shown(JSONObject().put("type", "date")))
    }

    @Test
    fun noFormatIsNone() {
        for (none in listOf(null, JSONObject.NULL, "")) assertNull(HaTimestamp.format(none))
        assertEquals("Invalid display format", shown("week"))
        assertEquals("Invalid display format", shown(JSONObject()))
        assertTrue(HaTimestamp.counts(HaTimestamp.format(JSONObject().put("type", "relative").put("style", "short"))!!))
        assertFalse(HaTimestamp.counts("datetime"))
    }
}
