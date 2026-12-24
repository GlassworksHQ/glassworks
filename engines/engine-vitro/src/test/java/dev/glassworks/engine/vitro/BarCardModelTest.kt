/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.BarCardModel
import dev.glassworks.engine.vitro.cards.BarCardModel.Js
import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** bar-card 3.2.0's values, colors and percents, each against what its source (`src/bar-card.ts`) computes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BarCardModelTest {
    private fun bar(json: String) = BarCardModel(JSONObject(json)).bars.single()

    private fun state(state: String, vararg attrs: Pair<String, Any?>) =
        EntityState("sensor.x", state, mapOf("friendly_name" to "X Sensor", *attrs))

    private fun render(json: String, s: EntityState, previous: Any? = Js.Undefined) = BarCardModel.render(bar(json), s, previous)

    @Test
    fun valuesKeepTheStatesOwnDigitsAndASpaceBeforeTheUnit() {
        val plain = """{"entity": "sensor.x"}"""
        assertEquals("21.37 °C", render(plain, state("21.37", "unit_of_measurement" to "°C")).valueText)
        assertEquals("1234.5 W", render(plain, state("1234.5", "unit_of_measurement" to "W")).valueText)
        assertEquals("30 %", render(plain, state("30", "unit_of_measurement" to "%")).valueText)
        assertEquals("30", render(plain, state("30")).valueText)
        // `decimal` is toFixed on the double's exact value: 1.005 is 1.00499…, so it rounds down.
        assertEquals("21.4 °C", render("""{"entity": "sensor.x", "decimal": 1}""", state("21.37", "unit_of_measurement" to "°C")).valueText)
        assertEquals("1235", render("""{"entity": "sensor.x", "decimal": 0}""", state("1234.5")).valueText)
        assertEquals("1.00", render("""{"entity": "sensor.x", "decimal": 2}""", state("1.005")).valueText)
        assertEquals("-0.0", render("""{"entity": "sensor.x", "decimal": 1}""", state("-0.01")).valueText)
        // A configured unit wins; a value that isn't a number has none.
        assertEquals("7 kWh", render("""{"entity": "sensor.x", "unit_of_measurement": "kWh"}""", state("7", "unit_of_measurement" to "W")).valueText)
        assertEquals("unknown", render(plain, state("unknown", "unit_of_measurement" to "W")).valueText)
    }

    @Test
    fun limitValueAndComplementaryComputeAsNumbers() {
        assertEquals("100 %", render("""{"entity": "sensor.x", "limit_value": true}""", state("120", "unit_of_measurement" to "%")).valueText)
        assertEquals("0 %", render("""{"entity": "sensor.x", "limit_value": true}""", state("-4", "unit_of_measurement" to "%")).valueText)
        // `config.max - entityState` in doubles.
        assertEquals("25.700000000000003 %", render("""{"entity": "sensor.x", "complementary": true}""", state("74.3", "unit_of_measurement" to "%")).valueText)
        assertEquals(74.3, render("""{"entity": "sensor.x", "complementary": true}""", state("74.3")).percent, 1e-9)
    }

    @Test
    fun theLastMatchingSeverityRangeWins() {
        val cfg = """{"entity": "sensor.x", "severity": [
            {"from": 0, "to": 50, "color": "red", "icon": "mdi:alert"},
            {"from": 20, "to": 60, "color": "orange"},
            {"from": 90, "to": 100, "hide": true},
            {"text": "on", "color": "green"},
            {"value": 10, "color": "blue"}]}"""
        val mid = render(cfg, state("30"))
        assertEquals("orange", mid.color)
        // The later range has no icon: its undefined overwrites the earlier match's, so the domain icon shows.
        assertEquals("hass:eye", mid.icon)
        assertEquals("red", render(cfg, state("10")).color)
        assertEquals("mdi:alert", render(cfg, state("10")).icon)
        assertTrue(render(cfg, state("95")).hidden)
        assertEquals("green", render(cfg, state("on")).color)
        // bar-card 1.x's `value` is never read: 70 matches nothing and keeps the card's color.
        assertEquals(BarCardModel.DEFAULT_COLOR, render(cfg, state("70")).color)
    }

    @Test
    fun percentsForNumbersTextAndUnavailable() {
        val cfg = """{"entity": "sensor.x", "min": 10, "max": 30}"""
        assertEquals(50.0, render(cfg, state("20")).percent, 1e-9)
        assertEquals(150.0, render(cfg, state("40")).percent, 1e-9)
        assertEquals(100.0, render(cfg, state("idle")).percent, 1e-9)
        assertEquals(100.0, render(cfg, state("unknown")).percent, 1e-9)
        val gone = render(cfg, state("unavailable"))
        assertEquals(0.0, gone.percent, 1e-9)
        assertEquals("var(--bar-card-disabled-color, ${BarCardModel.DEFAULT_COLOR})", gone.color)
        assertEquals(25.0, render("""{"entity": "sensor.x", "direction": "right-reverse"}""", state("75")).percent, 1e-9)
        // bar-card.ts l. 174-189: only `direction: 'up'` stands a bar up (`barDirection = 'top'`, a column); every other
        // value keeps `barDirection = 'right'`, a left-anchored horizontal fill, and `_computePercent` (l. 525-529)
        // reverses only the percent for the four `*-reverse` values. So `up-reverse` and `down-reverse` are horizontal
        // bars filled to 100 - p from the left, which is what Vitro draws; `up` itself goes to the island.
        for (dir in listOf("left-reverse", "up-reverse", "down-reverse")) {
            assertEquals(dir, 25.0, render("""{"entity": "sensor.x", "direction": "$dir"}""", state("75")).percent, 1e-9)
        }
    }

    @Test
    fun theIndicatorComparesAsJavaScriptDoes() {
        val cfg = """{"entity": "sensor.x"}"""
        assertEquals("", render(cfg, state("5")).indicator)
        assertEquals("▲", render(cfg, state("6"), "5").indicator)
        assertEquals("▼", render(cfg, state("4"), "5").indicator)
        // Two strings compare by their characters: "9" > "10".
        assertEquals("▲", render(cfg, state("9"), "10").indicator)
        assertEquals("", render(cfg, state("on"), "off").indicator)
    }

    @Test
    fun namesIconsAndAttributes() {
        assertEquals("X Sensor", render("""{"entity": "sensor.x"}""", state("1")).name)
        assertEquals("Mine", render("""{"entity": "sensor.x", "name": "Mine"}""", state("1")).name)
        assertEquals("mdi:water", render("""{"entity": "sensor.x"}""", state("1", "icon" to "mdi:water")).icon)
        assertEquals("hass:eye", render("""{"entity": "sensor.x"}""", state("1", "device_class" to "battery")).icon)
        assertEquals("18.5 °C", render("""{"entity": "sensor.x", "attribute": "temp"}""", state("on", "temp" to 18.5, "unit_of_measurement" to "°C")).valueText)
        assertFalse(render("""{"entity": "sensor.x"}""", state("1")).hidden)
    }

    @Test
    fun entitiesMergeOverTheCardAndJoinSeverityLists() {
        val model = BarCardModel(JSONObject("""{"severity": [{"from": 0, "to": 10, "color": "red"}], "positions": {"icon": "off"}, "columns": 2,
            "entities": ["sensor.a", {"entity": "sensor.b", "severity": [{"from": 0, "to": 10, "color": "blue"}], "positions": {"name": "outside"}}, "sensor.c"]}"""))
        assertEquals(3, model.bars.size)
        assertEquals(listOf(listOf(0, 1), listOf(2)), model.rows)
        val b = model.bars[1]
        assertEquals(2, b.getJSONArray("severity").length())
        assertEquals("off", b.getJSONObject("positions").getString("icon"))
        assertEquals("outside", b.getJSONObject("positions").getString("name"))
        assertEquals("inside", b.getJSONObject("positions").getString("value"))
        assertEquals("blue", BarCardModel.render(b, EntityState("sensor.b", "5", emptyMap()), Js.Undefined).color)
        // getCardSize: 1.5 rows plus one; with a height, truncated 50 px units per row.
        assertEquals(2.5, model.cardSize(), 1e-9)
        assertEquals(5.0, BarCardModel(JSONObject("""{"height": "120px", "entities": ["a.a", "b.b"]}""")).cardSize(), 1e-9)
    }

    @Test
    fun liveStatesAreNumbersAsJavaScriptReadsThem() {
        // `Number(entityState)`: trimmed, "" is 0, 0x / 0o / 0b, Infinity.
        val cfg = """{"entity": "sensor.x", "min": 0, "max": 4}"""
        assertEquals(50.0, render(cfg, state("0b10")).percent, 1e-9)
        assertEquals(50.0, render(cfg, state("0x2")).percent, 1e-9)
        assertEquals(50.0, render(cfg, state(" 2 ")).percent, 1e-9)
        assertEquals(0.0, render(cfg, state("")).percent, 1e-9)
        assertEquals(100.0, render(cfg, state("idle")).percent, 1e-9)
    }

    @Test
    fun textSeverityMatchesAListAttributeLoosely() {
        // `value == section.text`: an attribute's ["eco"] is "eco" to JavaScript's ==.
        val cfg = """{"entity": "sensor.x", "attribute": "modes", "severity": [{"text": "eco", "color": "green"}]}"""
        assertEquals("green", render(cfg, state("on", "modes" to listOf("eco"))).color)
    }

    @Test
    fun anAbsentAttributeMatchesTheLastRangeWithoutText() {
        // `entityState` is undefined: Number(undefined) is NaN, so bar-card compares `undefined == section.text`, true
        // for every range with no `text`: the last one wins (a light that's off has no `brightness`).
        val cfg = """{"entity": "sensor.x", "attribute": "brightness", "severity": [{"from": 0, "to": 50, "color": "red"}, {"from": 51, "to": 255, "color": "green"}, {"text": "on", "color": "blue"}]}"""
        assertEquals("green", render(cfg, state("off")).color)
    }

    @Test
    fun anArrayAttributeIsComparedAndReadAsItsJavaScriptString() {
        // bar-card's loose `value == 'unavailable'` and `value == section.text`, and its `Number(value)`, read an array
        // as its joined text and an object as "[object Object]".
        val gone = render("""{"entity": "sensor.x", "attribute": "status"}""", state("on", "status" to listOf("unavailable")))
        assertEquals(0.0, gone.percent, 1e-9)
        assertEquals("var(--bar-card-disabled-color, ${BarCardModel.DEFAULT_COLOR})", gone.color)
        // `Number(["0b10"])` is `Number("0b10")`, 2: half of 4.
        assertEquals(50.0, render("""{"entity": "sensor.x", "attribute": "level", "min": 0, "max": 4}""", state("on", "level" to listOf("0b10"))).percent, 1e-9)
        // A plain object attribute is "[object Object]" to `==`.
        val cfg = """{"entity": "sensor.x", "attribute": "mode", "severity": [{"text": "[object Object]", "color": "green"}]}"""
        assertEquals("green", render(cfg, state("on", "mode" to mapOf("preset" to "eco"))).color)
    }
}
