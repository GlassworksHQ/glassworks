/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.format

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class ShardWordsTest {
    private fun refuses(contains: String, lang: String, json: String) {
        try {
            ShardWords.parse(lang, json)
            fail("accepted: $json")
        } catch (e: ShardRefusal) {
            assertEquals(ShardRefusal.Kind.WORDS, e.kind)
            assertTrue("'${e.message}' should say '$contains'", e.message!!.contains(contains))
        }
    }

    @Test fun `a catalog is a flat object of keys to messages`() {
        assertEquals(mapOf("a.b" to "Hi {name}"), ShardWords.parse("en", """{ "a.b": "Hi {name}" }"""))
        refuses("not a JSON object", "en", "[]")
        refuses("a.b must be a string", "en", """{ "a.b": 3 }""")
        refuses("a.b must be a string", "en", """{ "a.b": { "c": "d" } }""")
        refuses("\"Hello there\" isn't a key", "en", """{ "Hello there": "Hello there" }""")
        refuses("the key \"a\" twice", "en", """{ "a": "x", "a": "y" }""")
    }

    @Test fun `the message subset`() {
        assertEquals(setOf("n", "who"), ShardWords.arguments("{n, plural, =0 {Nobody} one {# person: {who}} other {# people}}"))
        assertEquals(setOf("n"), ShardWords.arguments("{n, number} items"))
        assertEquals(emptySet<String>(), ShardWords.arguments("Don't unplug it"))
        for (bad in listOf("{n, plural, one {x}}", "{n, date}", "{n, number, percent}", "{n, plural, lots {x} other {y}}", "a } b", "{a", "{n, select, a {x} a {y} other {z}}")) {
            try {
                ShardWords.arguments(bad)
                fail("accepted: $bad")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test fun `every case the Kotlin and web formatters share parses the same way here`() {
        // tools/i18n/message-vectors.json: a case with "error" is outside the subset, every other one is in it.
        val path = System.getProperty("glassworks.messageVectors") ?: return
        val cases = JSONObject(File(path).readText()).getJSONArray("cases")
        assertTrue(cases.length() > 20)
        for (n in 0 until cases.length()) {
            val c = cases.getJSONObject(n)
            val message = c.getString("message")
            val parses = runCatching { ShardWords.arguments(message) }.isSuccess
            assertEquals("\"$message\"", !c.has("error"), parses)
        }
    }

    @Test fun `other languages may only use English's keys, with its arguments`() {
        val en = mapOf("a" to "Hi {name}", "b" to "Bye")
        ShardWords.checkAll(mapOf("en" to en, "de" to mapOf("a" to "Hallo {name}")))
        for ((catalogs, says) in listOf(
            mapOf("de" to mapOf("a" to "Hallo {name}")) to "no words/en.json",
            mapOf("en" to en, "de" to mapOf("c" to "Neu")) to "c isn't in words/en.json",
            mapOf("en" to en, "de" to mapOf("a" to "Hallo {who}")) to "a uses other arguments than English",
        )) {
            try {
                ShardWords.checkAll(catalogs)
                fail("accepted: $catalogs")
            } catch (e: ShardRefusal) {
                assertTrue("'${e.message}' should say '$says'", e.message!!.contains(says))
            }
        }
    }

    @Test fun `language tags`() {
        for (ok in listOf("en", "de", "pt-BR", "zh-Hans", "zh-Hant-TW", "fil")) assertTrue(ok, ShardWords.isLanguage(ok))
        for (bad in listOf("EN", "english", "e", "de_DE", "../en", "")) assertTrue(bad, !ShardWords.isLanguage(bad))
    }
}
