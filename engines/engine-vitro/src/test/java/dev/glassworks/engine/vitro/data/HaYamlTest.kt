/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.system.measureTimeMillis

/** Vitro's YAML against js-yaml's own text, in both of its schemas (`tools/vitro-parity/yaml-cases.mjs` writes the cases). */
class HaYamlTest {
    /** A map is written as its pairs there, as this JSON reader doesn't keep the order of keys. */
    private fun plain(v: Any?): Any? = when (v) {
        null, JSONObject.NULL -> null
        is JSONArray -> (0 until v.length()).map { plain(v.opt(it)) }
        is JSONObject -> v.getJSONArray("map").let { m -> (0 until m.length()).map(m::getJSONArray).associate { it.getString(0) to plain(it.opt(1)) } }
        else -> v
    }

    @Test fun itWritesWhatJsYamlWrites() {
        val cases = JSONArray(javaClass.getResource("yaml-cases.json")!!.readText()).let { a -> (0 until a.length()).map(a::getJSONObject) }
        assertTrue(cases.size > 400)
        val wrong = ArrayList<String>()
        for (c in cases) for ((schema, key) in listOf(HaYaml.Schema.DUMP to "dump", HaYaml.Schema.YAML11 to "editor")) {
            val want = c.getString(key)
            val got = HaYaml.dump(plain(c.get("value")), schema)
            if (want != got) wrong += "$schema of ${c.get("value").toString().take(120)}:\n  js-yaml ${JSONObject.quote(want).take(300)}\n  here    ${JSONObject.quote(got).take(300)}"
        }
        // The case file's JSON has no -0.
        if (HaYaml.dump(listOf(-0.0)) != "- -0.0\n") wrong += "-0"
        assertEquals("${wrong.size} differ:\n${wrong.take(12).joinToString("\n")}", 0, wrong.size)
    }

    /** A megabyte is long, but it's done, and no expression runs out of stack on it. */
    @Test fun aLongStringIsNoTrouble() {
        val word = "word ".repeat(200_000).trim()
        val solid = "x".repeat(1_000_000)
        val took = measureTimeMillis {
            assertEquals(word, HaYaml.dump(mapOf("a" to word)).removePrefix("a: >-\n").lines().filter { it.isNotEmpty() }.joinToString(" ") { it.trim() })
            assertEquals("a: $solid\n", HaYaml.dump(mapOf("a" to solid)))
        }
        assertTrue("$took ms", took < 5_000)
    }
}
