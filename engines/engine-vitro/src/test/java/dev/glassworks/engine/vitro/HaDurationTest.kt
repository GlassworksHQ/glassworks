/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaDuration
import dev.glassworks.engine.vitro.data.HaLocale
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * #1658: a `duration` sensor in minutes, hours or days, as HA's `computeStateDisplay` writes it through `formatDuration`
 * (frontend 20261125.1). The English expectations are what Node's `Intl.DurationFormat` gives for HA's own code; the
 * German ones are Chromium 141's, which the locale tables come from (a newer CLDR writes "2h, 30 Min.").
 */
class HaDurationTest {
    @Before
    fun december() = HaLocale.applyConfig(JSONObject().put("version", "2026.12.2"))

    @After
    fun forget() {
        HaLocale.reset()
        HaDisplay.reset()
    }

    // Tagged HA format_duration.ts with Intl.DurationFormat (ICU 78). Each row has the arguments,
    // October–December output and January output. Null means HA falls back to a number.
    @Test fun taggedDurationsFollowTheConnectedServer() {
        val json = javaClass.getResourceAsStream("duration-cases.json")!!.bufferedReader().use { it.readText() }
        val cases = JSONArray(json)
        for (version in listOf("2026.10.4", "2026.11.3", "2026.12.2", "2027.1.0b1", "2026.12.4")) {
            HaLocale.applyConfig(JSONObject().put("version", version))
            val january = version == "2027.1.0b1"
            for (i in 0 until cases.length()) {
                val row = cases.getJSONArray(i)
                val input = row.getJSONArray(0)
                val expected = row.getJSONArray(if (january) 2 else 1)
                val precision = if (input.length() > 2) input.getInt(2) else null
                listOf("de", "en", "fr", "he", "ru").forEachIndexed { index, language ->
                    val text = if (expected.isNull(index)) null else expected.getString(index)
                    assertEquals("$version $language $input", text,
                        HaDuration.format(input.getString(0), input.getString(1), precision, HaLocale.current.copy(language = language)))
                }
            }
            val s = EntityState("sensor.runtime", "1.15", mapOf("device_class" to "duration", "unit_of_measurement" to "h"))
            assertEquals(if (january) "1h 9m" else "1h 8m", s.formattedState())
        }
    }

    private val en get() = HaLocale.current.copy(language = "en")
    private val de get() = HaLocale.current.copy(language = "de")

    @Test
    fun itWritesTheTwoFieldsAsHaDoes() {
        assertEquals("2h 30m", HaDuration.format("2.5", "h", null, en))
        assertEquals("1d 6h", HaDuration.format("1.25", "d", null, en))
        assertEquals("45m", HaDuration.format("45", "min", null, en))
        assertEquals("the larger field always", "0h 30m", HaDuration.format("0.5", "h", null, en))
        assertEquals("the smaller only when it isn't 0", "12d", HaDuration.format("12", "d", null, en))
        assertEquals("90m 30s", HaDuration.format("90.5", "min", null, en))
        assertEquals("grouped as a number", "1,500m", HaDuration.format("1500", "min", null, en))
        assertEquals("as GeckoView writes it, not Chromium (#3976)", "2h, 30 Min.", HaDuration.format("2.5", "h", null, de))
        assertEquals("1 T, 6h", HaDuration.format("1.25", "d", null, de))
    }

    @Test
    fun theDisplayPrecisionRoundsFirst() {
        assertEquals("3h", HaDuration.format("2.999", "h", 2, en))
        assertEquals("2h 59m", HaDuration.format("2.999", "h", null, en))
    }

    @Test
    fun whereHasThrowsTheNumberShows() {
        assertNull("not a duration unit", HaDuration.format("1.5", "s", null, en))
        assertNull("fields of both signs", HaDuration.format("-1.5", "h", null, en))
        assertNull("no number", HaDuration.format("", "h", null, en))
        assertEquals("one sign is fine", "-2h", HaDuration.format("-2", "h", null, en))
    }

    @Test
    fun aDurationSensorsStateAndItsEntityCard() {
        val s = EntityState("sensor.run_time", "2.5", mapOf("device_class" to "duration", "unit_of_measurement" to "h", "friendly_name" to "Run time"))
        assertEquals("2h 30m", s.formattedState())
        assertEquals("2h 30m" to "", EntityCardView.valueAndUnit(JSONObject(), s))
        assertEquals("a configured unit too: HA shows none for a duration", "2h 30m" to "", EntityCardView.valueAndUnit(JSONObject().put("unit", "hrs"), s))
        val seconds = EntityState("sensor.lap", "42", mapOf("device_class" to "duration", "unit_of_measurement" to "s"))
        assertEquals("seconds stay a number", "42 s", seconds.formattedState())
        // #1761 item 1: HA's hui-entity-card renders valueFromParts(formatEntityStateToParts) with the unit
        // suppressed for device_class == "duration" (even on units HA doesn't format as a duration or fallback cases).
        assertEquals("entity card suppresses unit on seconds duration", "42" to "", EntityCardView.valueAndUnit(JSONObject(), seconds))
        assertEquals("entity card suppresses configured unit on seconds duration", "42" to "", EntityCardView.valueAndUnit(JSONObject().put("unit", "sec"), seconds))
        val ping = EntityState("sensor.ping", "12", mapOf("device_class" to "duration", "unit_of_measurement" to "ms"))
        assertEquals("entity card suppresses unit on ms ping sensor", "12" to "", EntityCardView.valueAndUnit(JSONObject(), ping))
        val negFallback = EntityState("sensor.neg", "-1.5", mapOf("device_class" to "duration", "unit_of_measurement" to "h"))
        assertEquals("fallback keeps number+unit in formattedState", "-1.5 h", negFallback.formattedState())
        assertEquals("entity card drops unit on fallback duration", "-1.5" to "", EntityCardView.valueAndUnit(JSONObject(), negFallback))
        val unavailable = EntityState("sensor.gone", "unavailable", mapOf("device_class" to "duration", "unit_of_measurement" to "s"))
        assertEquals("Unavailable" to "", EntityCardView.valueAndUnit(JSONObject(), unavailable))
    }

    @Test
    fun parseFloatStatesWithTrailingTextFormatAsDuration() {
        // #1761 item 2: HA 20261125.1 enters formatDuration (which uses parseFloat) without a Number() pre-check.
        val trailing = EntityState("sensor.run_time", "2.5abc", mapOf("device_class" to "duration", "unit_of_measurement" to "h"))
        assertEquals("2h 30m", trailing.formattedState())
        assertEquals("2h 30m" to "", EntityCardView.valueAndUnit(JSONObject(), trailing))
        val nonNumeric = EntityState("sensor.run_time", "abc", mapOf("device_class" to "duration", "unit_of_measurement" to "h"))
        assertEquals("abc h", nonNumeric.formattedState())
        assertEquals("abc" to "", EntityCardView.valueAndUnit(JSONObject(), nonNumeric))
    }

    @Test
    fun aStateIsReadAsJavaScriptsParseFloatReadsIt() {
        // HA's formatDuration reads the state with parseFloat (#1761). Each input next to what Node 24's parseFloat
        // reads from it: the same duration as that number, or none where it reads NaN (HA then shows the number).
        val reads = listOf(
            "12\u0661" to "12", "1e+" to "1",
            "2.5abc" to "2.5", "  2.5" to "2.5", " \t\n2.5" to "2.5", "\u00a02.5" to "2.5",
            // JS's StrWhiteSpaceChar: Zs, the line terminators and the BOM, before the number.
            "\ufeff2.5" to "2.5", "\u20282.5" to "2.5", "\u30002.5" to "2.5", "\u000b2.5" to "2.5",
            "1e" to "1", "5." to "5", ".5" to "0.5", "+.5" to "0.5", "0x10" to "0", "1_0" to "1",
        )
        for ((input, number) in reads) {
            assertEquals("parseFloat of ${input.map { it.code }} is $number", HaDuration.format(number, "h", null, en), HaDuration.format(input, "h", null, en))
        }
        // NaN: not whitespace to JS (Java's FS..US separators, NEL, U+180E), junk first, nothing, a sign or a dot alone,
        // a lower-case infinity or a non-ASCII digit. Infinity is a number, but no duration (HA's DurationFormat throws).
        for (input in listOf("\u001c2.5", "\u001f2.5", "\u00852.5", "\u180e2.5", "abc2.5", "", "   ", ".", "-", "infinity", "\u0662", "Infinity", "-Infinityx", "1e400")) {
            assertNull("parseFloat of ${input.map { it.code }} gives no duration", HaDuration.format(input, "h", null, en))
        }
    }

    @Test
    fun negativeAndGroupedDurationsMatchLocaleSigns() {
        val sv = FrontendLocale(language = "sv")
        val fa = FrontendLocale(language = "fa")
        assertEquals("Swedish uses Unicode minus U+2212", "\u22122h", HaDuration.format("-2", "h", null, sv))
        assertEquals("Persian uses LRM + U+2212 + Persian digits", "\u200E\u2212\u06F2h", HaDuration.format("-2", "h", null, fa))
    }
}
