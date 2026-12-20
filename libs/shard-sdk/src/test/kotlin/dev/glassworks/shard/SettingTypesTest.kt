/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.lang.reflect.Proxy

/** The settings added for richer sections (#2491): their rules, and reading a list value. */
class SettingTypesTest {
    /** Just enough SharedPreferences for [Setting.list]: getString over [values], a ClassCastException for a non-String. */
    private fun prefs(values: Map<String, Any?>): SharedPreferences =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getString" -> when (val v = values[args!![0] as String]) {
                    null -> args[1]
                    is String -> v
                    else -> throw ClassCastException("not a String")
                }
                "contains" -> (args!![0] as String) in values
                else -> throw UnsupportedOperationException(method.name)
            }
        } as SharedPreferences

    private fun refused(block: () -> Unit) {
        try {
            block()
            fail("not refused")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test fun `a list reads a JSON array of strings`() {
        val p = prefs(mapOf("lights" to """[ "light.hallway", "light.porch" ]""", "words" to """["a \"quote\"","line\nbreak","é","\u00e9"]"""))
        assertEquals(listOf("light.hallway", "light.porch"), Setting.list(p, "lights"))
        assertEquals(listOf("a \"quote\"", "line\nbreak", "é", "é"), Setting.list(p, "words"))
        assertEquals(emptyList<String>(), Setting.list(prefs(mapOf("x" to "[]")), "x"))
    }

    @Test fun `a list that's missing or malformed is empty, never an exception`() {
        val p = prefs(mapOf("number" to 3, "text" to "light.hallway", "object" to """{"a":"b"}""", "numbers" to "[1,2]",
            "open" to """["a"""", "trailing" to """["a"],""", "nested" to """[["a"]]""", "bad escape" to """["\x"]"""))
        for (key in listOf("missing", "number", "text", "object", "numbers", "open", "trailing", "nested", "bad escape")) {
            assertEquals(key, emptyList<String>(), Setting.list(p, key))
        }
    }

    @Test fun `the new kinds check what they're given`() {
        Setting.EntityPicker("lights", "Lights", "", listOf("light", "switch"), multiple = true)
        refused { Setting.EntityPicker("lights", "Lights", "", listOf("Light"), multiple = false) }
        refused { Setting.EntityPicker("Lights", "Lights", "", emptyList(), multiple = false) }

        Setting.TextList("words", "Words", "", listOf("hi"), maxItems = 1)
        refused { Setting.TextList("words", "Words", "", listOf("hi", "there"), maxItems = 1) }
        refused { Setting.TextList("words", "Words", "", emptyList(), maxItems = 0) }
        refused { Setting.TextList("words", "Words", "", emptyList(), maxItems = 101) }

        Setting.Color("color", "Color", "", 0xFFB060)
        refused { Setting.Color("color", "Color", "", 0x1000000) }
        refused { Setting.Color("color", "Color", "", -1) }

        Setting.TimeOfDay("from", "From", "", 22 * 60)
        refused { Setting.TimeOfDay("from", "From", "", 24 * 60) }
        refused { Setting.TimeOfDay("from", "From", "", -1) }

        Setting.ShownWhen("schedule", listOf("true"), listOf(Setting.TimeOfDay("from", "From", "", 0)))
        refused { Setting.ShownWhen("schedule", emptyList(), emptyList()) }
        refused { Setting.ShownWhen("schedule", listOf("true"), listOf(Setting.ShownWhen("other", listOf("a"), emptyList()))) }
    }

    @Test fun `progress and finished do nothing unless a host shows them`() {
        val host = object : SettingsHost { override fun show(items: List<Setting>) {} }
        host.progress("test", 0.5f)
        host.finished("test", "Done", ok = true)
    }
}
