/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.MultiEntityRowModel
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a multiple-entity-row says, beside the card's own answers (tools/vitro-parity/multiple-entity-row-oracle.mjs). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MultiEntityRowModelTest {
    private val before = HaLocale.current

    @After fun restore() { HaLocale.set(before, notify = false); HaDisplay.reset() }

    private fun row(json: String) = MultiEntityRowModel(JSONObject(json), "sensor.main")
    private fun shown(v: MultiEntityRowModel.Value, s: EntityState, now: Long = 0) = MultiEntityRowModel.display(v, s, now, JSONObject()).text

    @Test fun everyFormatAnswersAsTheCardDoes() {
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray("""[{"ei": "sensor.precise", "dp": 1}]""")))
        val rows = JSONObject(javaClass.getResource("rows/multiple-entity-row.json")!!.readText()).getJSONArray("rows")
        val wrong = ArrayList<String>()
        for (i in 0 until rows.length()) {
            val r = rows.getJSONArray(i)
            fun given(at: Int): Any? = r.get(at).takeIf { (it as? JSONObject)?.has("none") != true }
            HaLocale.set(FrontendLocale(language = "en", numberFormat = r.getString(0)), notify = false)
            val attribute = r.getInt(2) == 1
            val value = r.get(1).takeIf { it != JSONObject.NULL && given(1) != null }
            val s = EntityState("sensor.precise", if (attribute) "x" else value as String, mapOf("unit_of_measurement" to "W") + if (attribute) mapOf("v" to value) else emptyMap())
            val o = JSONObject().put("entity", "sensor.precise")
            if (attribute) o.put("attribute", "v")
            if (!r.isNull(3)) o.put("format", r.getString(3))
            given(4)?.let { o.put("unit", it) }
            val got = shown(MultiEntityRowModel.Value(o, "sensor.main"), s)
            if (got != r.getString(5)) wrong += "$r: $got"
        }
        assertTrue(rows.length() > 2_000)
        assertEquals("${wrong.size} of ${rows.length()}:\n${wrong.take(25).joinToString("\n")}", 0, wrong.size)
    }

    @Test fun headers() {
        val power = EntityState("sensor.power", "5", mapOf("friendly_name" to "Power"))
        val m = row("""{"entities": ["sensor.power", {"entity": "sensor.power", "name": "Now"}, {"entity": "sensor.power", "name": false}, {"entity": "sensor.power", "name": " "}, {"attribute": "v"}]}""")
        assertEquals(listOf("Power", "Now", null, null, null), m.values.map { it.header(power) })
        assertTrue("so the values without one keep its line", m.keepsHeaderLine)
        assertFalse(row("""{"entities": [{"entity": "a.b", "name": false}]}""").keepsHeaderLine)
        assertTrue(row("""{"state_header": "Light"}""").keepsHeaderLine)
    }

    @Test fun theSecondLine() {
        val states = mapOf("sensor.a" to EntityState("sensor.a", "20", mapOf("friendly_name" to "Inside", "unit_of_measurement" to "W")))
        fun line(info: String) = row("""{"secondary_info": $info}""").run { if (ownInfo) secondLine(states::get, 0, JSONObject()).text else null }
        assertEquals("Home Assistant's own", null, line("\"last-changed\""))
        assertEquals("by the stairs", line("\"by the stairs\""))
        assertEquals("Inside 20.0 W", line("""{"entity": "sensor.a", "format": "precision1"}"""))
        assertEquals("Now 20 W", line("""{"entity": "sensor.a", "name": "Now", "unit": "W"}"""))
        assertEquals("20 W", line("""{"entity": "sensor.a", "name": false, "unit": "W"}"""))
        assertEquals("Probe Entity not found", line("""{"entity": "sensor.gone", "name": "Probe"}"""))
        assertEquals("", line("""{"entity": "sensor.gone", "name": "Probe", "hide_unavailable": true}"""))
        assertEquals(setOf("sensor.a"), row("""{"secondary_info": {"entity": "sensor.a"}}""").entities)
    }

    @Test fun aLineMayBreakBeforeHomeAssistantsPercent() {
        val air = EntityState("sensor.air", "58", mapOf("unit_of_measurement" to "%"))
        assertEquals("58\u200b%", shown(MultiEntityRowModel.Value(JSONObject(), "sensor.air"), air))
        assertEquals("58 %", shown(MultiEntityRowModel.Value(JSONObject().put("unit", "%"), "sensor.air"), air))
    }

    /** A key left empty in YAML is null. The card's own code answers for each (v4.13.1, src/entity.js, src/index.js). */
    @Test fun optionsLeftEmpty() {
        val power = EntityState("sensor.a", "20", mapOf("unit_of_measurement" to "W", "v" to 7))
        fun one(json: String) = shown(MultiEntityRowModel.Value(JSONObject(json), "sensor.a"), power).replace('\u00a0', ' ')
        assertEquals("the entity's own unit", "20 W", one("""{"unit": null}"""))
        assertEquals("an attribute has none", "7", one("""{"attribute": "v", "unit": null}"""))
        assertEquals("20.0 W", one("""{"unit": null, "format": "precision1"}"""))
        assertEquals("an attribute that's empty still counts as one for the unit", "20", one("""{"attribute": null}"""))
        assertEquals("20", one("""{"attribute": ""}"""))
        assertEquals("20 kW", one("""{"attribute": null, "unit": "kW"}"""))
        assertEquals("20 W", one("""{"format": null, "name": null, "icon": null, "toggle": null, "hide_unavailable": null, "styles": null}"""))
        assertTrue(row("""{"name": false, "secondary_info": ""}""").hidesName)
        assertTrue(row("""{"name": false, "secondary_info": null}""").hidesName)
        assertFalse(row("""{"name": false, "secondary_info": {}}""").hidesName)
        assertFalse(row("""{"name": false, "secondary_info": "last-changed"}""").hidesName)
        assertEquals(null, row("""{"state_header": null}""").stateHeader)
    }

    /** `hass.formatEntityName`: the registry's name, not `friendly_name` alone (`entityName`, from Home Assistant 2026.4 on). */
    @Test fun aHeaderIsHomeAssistantsNameForTheEntity() {
        val power = EntityState("sensor.power", "5", mapOf("friendly_name" to "Garden pump Power"))
        assertEquals("Garden pump Power", MultiEntityRowModel.Value(JSONObject("""{"entity": "sensor.power"}"""), "sensor.main").header(power))
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray("""[{"ei": "sensor.power", "en": "Power", "di": "d1"}]""")))
        HaDisplay.applyDevices(JSONArray("""[{"id": "d1", "name": "Pump"}]"""))
        assertEquals(power.displayName, MultiEntityRowModel.Value(JSONObject("""{"entity": "sensor.power"}"""), "sensor.main").header(power))
        assertTrue(power.displayName, power.displayName != "Garden pump Power")
    }

    /** One written as text replaces the card's default and holds no `action` to run. */
    @Test fun anActionWrittenAsText() {
        val v = MultiEntityRowModel.Value(JSONObject("""{"entity": "light.a", "tap_action": "toggle", "hold_action": "toggle", "double_tap_action": "toggle"}"""), "sensor.main")
        assertEquals(listOf("", "", ""), listOf(v.tap?.action, v.hold?.action, v.doubleTap?.action))
        assertEquals(null, MultiEntityRowModel.Value(JSONObject("""{"hold_action": null}"""), "sensor.main").hold)
    }

    @Test fun whatHides() {
        val gone = EntityState("sensor.a", "unavailable", emptyMap())
        val m = row("""{"show_state": false, "entities": [{"entity": "sensor.a", "hide_unavailable": true}, {"entity": "sensor.a"}, {"entity": "sensor.a", "attribute": "v", "hide_unavailable": true}]}""")
        assertEquals(null, m.main)
        assertEquals(listOf(true, false, true), m.values.map { it.hides(gone) })
        assertTrue("its attribute isn't there", m.values[2].hides(EntityState("sensor.a", "5", emptyMap())))
    }
}
