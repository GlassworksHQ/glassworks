/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.i18n

import dev.glassworks.testing.RepoFiles
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The message subset, against the cases the web's formatter (kiln/packages/i18n) passes too. */
class MessageTest {

    @Test
    fun theSharedCases() {
        val cases = JSONObject(RepoFiles.file("tools/i18n/message-vectors.json").readText()).getJSONArray("cases")
        var checked = 0
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val message = c.getString("message")
            val language = c.optString("lang", "en")
            val args = c.optJSONObject("args")?.let { a -> a.keys().asSequence().associateWith { a.get(it) } }.orEmpty()
            if (c.optBoolean("error")) {
                assertThrows("$language: $message", MessageError::class.java) { Message.parse(message).format(args.ifEmpty { mapOf("n" to 1) }, language) }
            } else {
                assertEquals("$language: $message $args", c.getString("out"), Message.parse(message).format(args, language))
            }
            checked++
        }
        assertEquals(cases.length(), checked)
    }

    @Test
    fun argumentsNestedOnesToo() {
        assertEquals(setOf("a", "b", "c", "d", "n"), Message.parse("{a} {n, plural, one {# {b}} other {{c, select, x {{d}} other {}}}}").arguments)
        assertEquals(listOf(setOf("one", "other")), Message.parse("{n, plural, one {#} other {#}}").pluralForms)
    }

    @Test
    fun aPlainArgumentPrintsAsTheCodeDidBefore() {
        // `{n}` is not a number format: 1200 stays 1200, and a whole double drops its ".0", as JavaScript's String(n).
        assertEquals("Timers · 1200", Message.parse("Timers · {n}").format(mapOf("n" to 1200)))
        assertEquals("2 and 2.5", Message.parse("{a} and {b}").format(mapOf("a" to 2.0, "b" to 2.5)))
        assertEquals("1.200 · 1,5", Message.parse("{a, number} · {b, number}").format(mapOf("a" to 1200, "b" to 1.5), "de"))
    }

    @Test
    fun numbersAsIntlPrintsThem() {
        fun n(v: Double, lang: String) = Languages.of(lang).number(v)
        assertEquals("1,234,567.891", n(1234567.891, "en"))
        assertEquals("1.234.567,891", n(1234567.891, "de"))
        assertEquals("1 200", n(1200.0, "fr"))
        // Spanish, Italian and Polish group only from five digits.
        assertEquals("1200", n(1200.0, "es")); assertEquals("12.000", n(12000.0, "es"))
        assertEquals("1200", n(1200.0, "pl")); assertEquals("12 000", n(12000.0, "pl"))
        assertEquals("−5,5", n(-5.5, "sv"))
        // Three decimals at most, half away from zero, as Intl.NumberFormat.
        assertEquals("1.001", n(1.0005, "en"))
        assertEquals("0.001", n(0.0005, "en"))
        assertEquals("2", n(2.0, "en"))
    }
}
