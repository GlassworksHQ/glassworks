/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.model.ConditionsError
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.model.visibilityOf
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.OffsetDateTime
import java.util.TimeZone

/**
 * Vitro shows a card under each condition of conditions/like-ha.json where Home Assistant does, in each release it
 * supports. The answers are Home Assistant's own (tools/vitro-parity/conditions-oracle.mjs, which also makes up thousands
 * more: `GW_VITRO_CONDITIONS` names such a file, whose conditions Vitro leaves to Home Assistant's page are skipped).
 */
class ConditionsLikeHaTest {
    private val language = HaLocale.current
    private val zone = TimeZone.getDefault()

    @After fun restore() {
        TimeZone.setDefault(zone)
        HaLocale.reset()
        HaLocale.set(language, notify = false)
    }

    private val home = JSONObject(System.getenv("GW_VITRO_CONDITIONS")?.let { File(it).readText() } ?: javaClass.getResource("/dev/glassworks/engine/vitro/conditions/like-ha.json")!!.readText())
    private val states = home.getJSONObject("states").let { all ->
        all.keys().asSequence().associateWith { id ->
            val s = all.getJSONObject(id)
            EntityState(id, s.getString("state"), values(s.getJSONObject("attributes")))
        }
    }

    private fun values(o: JSONObject): Map<String, Any?> = o.keys().asSequence().associateWith { value(o.get(it)) }
    private fun value(v: Any?): Any? = when (v) {
        JSONObject.NULL -> null
        is JSONArray -> (0 until v.length()).map { value(v.get(it)) }
        is JSONObject -> values(v)
        else -> v
    }

    private fun list(vararg c: Any?) = JSONArray(c.toList())
    private fun group(name: String, vararg c: Any?) = JSONObject().put("condition", name).put("conditions", list(*c))
    private val cores = JSONObject("""{"condition": "state", "entity": "light.on", "state": "on"}""")
    private val pages = JSONObject("""{"condition": "user", "users": ["robin"]}""")

    private val now = OffsetDateTime.parse(home.getString("now")).toInstant().toEpochMilli()

    private fun shown(visibility: Any, host: Any?, release: String): Boolean {
        val config = JSONObject().put("version", "$release.0")
        return VisibilityCondition.allHold(
            visibilityOf(JSONObject().put("visibility", visibility).put("entity", host)), now, states::get, 1024f, 600f, "robin",
            anErrorHides = !HaRelease.has(HaChange.CONDITION_ERROR_SIBLINGS, config),
            aStrayHides = !HaRelease.has(HaChange.CONDITION_LIST_LEFTOVERS, config),
        )
    }

    /** The ways a condition is asked, as conditions-oracle.mjs's WAYS. */
    private fun ways(c: Any): List<JSONArray> = listOf(
        list(c), list(group("not", c)), list(group("or", c, cores)), list(group("or", c, pages)),
        list(group("not", c, group("not", cores))), list(group("not", c, group("not", pages))),
    )

    /** Which conditions a conditional card is an error card for ([ConditionsError]), however it shows without them. */
    @Test fun aConditionalCardRefusesTheConditionsHomeAssistantRefuses() {
        val differ = ArrayList<String>()
        val cases = home.getJSONArray("cases").let { a -> (0 until a.length()).map(a::getJSONObject) }.filter { it.has("condition") }
        for (c in cases) {
            val valid = c.opt("valid") ?: "y"
            assertTrue("the same in each release: $c", valid is String)
            val error = ConditionsError.of(JSONObject().put("conditions", list(c.get("condition"))))
            if ((valid == "y") != (error == null)) differ += "$valid, Vitro ${error ?: "takes it"}: ${c.get("condition")}"
        }
        assertTrue("some are refused", cases.count { it.has("valid") } > 50)
        assertEquals("${differ.size} differ", "", differ.take(40).joinToString("\n"))
    }

    @Test fun everyConditionShowsOrHidesTheCardAsInHomeAssistant() {
        TimeZone.setDefault(TimeZone.getTimeZone(home.getString("zone")))
        // It keeps the device's zone once it has been asked for, by another test maybe.
        HaLocale.reset()
        val cases = home.getJSONArray("cases").let { a -> (0 until a.length()).map(a::getJSONObject) }
        val left = ArrayList<String>()
        val differ = ArrayList<String>()
        for (c in cases) {
            val asked = if (c.has("condition")) ways(c.get("condition")) else listOf(c.get("visibility"))
            if (NativeOptions.defReasons("visibility", asked.first()).isNotEmpty()) { left += c.toString(); continue }
            val answers = c.getJSONObject("shown")
            for (release in answers.keys()) {
                // The one difference on purpose (`visibilityOf`): Home Assistant breaks on a single condition there.
                if (c.opt("visibility") is JSONObject && !HaRelease.atLeast(release, 2026, 12)) continue
                val vitro = asked.joinToString("") { if (shown(it, c.opt("host"), release)) "y" else "n" }
                val ha = answers.getString(release).replace('x', 'n')
                if (vitro != ha) differ += "$release: Home Assistant $ha, Vitro $vitro: ${c.opt("condition") ?: c.opt("visibility")} on ${c.opt("host")}"
            }
        }
        assertEquals("${differ.size} differ", "", differ.take(40).joinToString("\n"))
        if (System.getenv("GW_VITRO_CONDITIONS") == null) assertEquals("Vitro draws a card with each of these", emptyList<String>(), left)
    }
}
