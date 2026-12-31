/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.EntityContent
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EntityContentTest {
    private val config = JSONObject().put("version", "2027.1.0")
    private val sensor = EntityState("sensor.room", "warm", mapOf("friendly_name" to "Room", "label" to "North"))

    @After fun reset() {
        HaDisplay.reset()
        HaLocale.reset()
    }

    private fun secondary(raw: String, state: EntityState = sensor) =
        EntityContent.tileSecondary(JSONObject(raw), state.domain)?.display(state, 0L, config)?.text

    private fun primary(raw: String) = EntityContent.tilePrimary(JSONObject(raw))?.display(sensor, 0L, config)?.text
    private fun row(raw: String) = EntityContent.rowSecondary(JSONObject(raw))?.display(sensor, 0L, config)?.text

    @Test fun missingAttributesInsertStateAtTheFirstMissingSlot() {
        assertEquals("Room · Warm · sensor.room", secondary("""{"state_content":["name","missing","other","entity-id"]}"""))
    }

    @Test fun explicitHiddenContentWinsOverTheOldLine() {
        for (hidden in listOf("false", "\"\"", "[]")) {
            assertNull(primary("""{"primary":$hidden,"name":"old"}"""))
            assertNull(row("""{"secondary":$hidden,"secondary_info":"label"}"""))
            assertNull(secondary("""{"secondary":$hidden,"state_content":"label"}"""))
        }
    }

    /** entity-time-format-config.ts: a row's old `format` is its `time_format`, unless it has one, an empty one too. */
    @Test fun theOldFormatOptionStillFormatsANewSecondary() {
        val state = sensor.copy(lastChanged = 1_700_000_000.0)
        fun row(options: String) = EntityContent.rowSecondary(JSONObject("""{"secondary":[{"type":"state","state":"last_changed"}]$options}"""))!!
            .display(state, 1_700_000_000_000L + 3_600_000L, config).text
        val date = row(""","time_format":"date"""")
        assertEquals(date, row(""","format":"date""""))
        assertEquals(date, row(""","format":"relative","time_format":"date""""))
        assertEquals(row(""), row(""","format":"date","time_format":"""""))
        assertEquals(false, date == row(""))
    }

    @Test fun newAndResavedTilesKeepTheSameContent() {
        assertEquals("Room", primary("{}"))
        assertEquals("Room North", primary("""{"name":[{"type":"entity"},{"type":"text","text":"North"}]}"""))
        assertEquals("  New  ", primary("""{"name":"old","primary":"  New  "}"""))
        assertEquals("old", primary("""{"name":"old","primary":null}"""))
        // A null somebody wrote: each key as Home Assistant's own code reads it.
        for (raw in listOf("""{"primary":null}""", """{"primary":null,"name":null}""", """{"primary":null,"hide_state":true}""")) assertNull(raw, primary(raw))
        assertEquals("Room", primary("""{"name":null}"""))
        assertEquals("Warm", secondary("""{"secondary":null}"""))
        assertEquals("North", secondary("""{"secondary":null,"state_content":"label"}"""))
        assertNull(secondary("""{"secondary":null,"hide_state":true}"""))
        assertNull(row("""{"secondary":null,"secondary_info":"label"}"""))
        assertNull(secondary("""{"hide_state":true}"""))
        assertEquals("North", secondary("""{"hide_state":true,"secondary":[{"type":"attribute","attribute":"label"}]}"""))
        assertEquals("Warm", secondary("""{"state_content":[]}"""))
        val previous = secondary("""{"state_content":["name","state","label","entity-id"]}""")
        val saved = secondary("""{"secondary":[{"type":"name","name":"entity"},{"type":"state"},
            {"type":"attribute","attribute":"label"},{"type":"entity_id"}]}""")
        assertEquals("Room · Warm · North · sensor.room", previous)
        assertEquals(previous, saved)
    }

    @Test fun rowNameExpandsItsConfigurationButTileStateNameUsesTheEntity() {
        assertEquals("My sensor · North", row("""{"secondary_info":["name","label"],"name":"My sensor"}"""))
        assertEquals("Room · North", secondary("""{"state_content":["name","label"],"name":"My sensor"}"""))
        assertEquals("North", row("""{"secondary_info":"name","secondary":[{"type":"attribute","attribute":"label"}]}"""))
        assertEquals("Warm", row("""{"secondary_info":[]}"""))
        assertNull(row("""{"secondary_info":"none"}"""))
        assertNull(row("{}"))
        assertEquals("Position", row("""{"secondary_info":"position","secondary":"Position"}"""))
    }

    @Test fun literalEdgesControlSpacingEvenWhenTheTextIsTrimmed() {
        fun line(vararg words: String): String? {
            val parts = JSONArray()
            for (word in words) parts.put(if (word == "#") JSONObject().put("type", "state")
                else JSONObject().put("type", "text").put("text", word))
            return secondary(JSONObject().put("secondary", parts).toString())
        }
        assertEquals("Temp: Warm", line("Temp:", "#"))
        assertEquals("Room · Warm!", line("Room", "#", "!"))
        assertEquals("(Warm)", line("(", "#", ")"))
        assertEquals("☀️ Warm", line("☀️", "#"))
        assertEquals("🌡 Warm", line("🌡", "#"))
        assertEquals("Warm now", line("#", " now "))
        assertEquals("Warm · now", line("#", "   ", "now"))
        assertEquals("חדר · Warm", line("חדר", "#"))
    }

    @Test fun onlyMissingAttributesAndUnsupportedVariantsTriggerFallback() {
        assertEquals("Warm", secondary("""{"state_content":"remaining_time"}"""))
        assertEquals("Warm · North", secondary("""{"state_content":["state","missing","label"]}"""))
        assertEquals("North", secondary("""{"state_content":["missing","label","remaining_time"]}"""))
        assertEquals("", secondary("""{"state_content":"area_name"}"""))
        assertEquals("Warm", secondary("""{"state_content":["missing","state"]}"""))
        val light = EntityState("light.desk", "off", mapOf("brightness" to 0))
        assertEquals(secondary("""{"state_content":"state"}""", light), secondary("{}", light))
        assertEquals("override", secondary("""{"secondary":[{"type":"attribute","attribute":"state"}]}""",
            sensor.copy(attributes = mapOf("state" to "override"))))
    }

    @Test fun aTimestampDoesNotSuppressTheFallbackState() {
        val raw = JSONObject("""{"state_content":["last-changed","missing"]}""")
        val content = requireNotNull(EntityContent.tileSecondary(raw, "sensor"))
        val shown = content.display(sensor.copy(lastChanged = 60.0), 120000, config)
        assertTrue(shown.text, shown.text.endsWith(" · Warm"))
        assertEquals(1000L, shown.tickMs)
        assertEquals("Warm", content.display(sensor, 120000, config).text)
        val fixed = requireNotNull(EntityContent.rowSecondary(JSONObject("""{"secondary_info":"last-updated","time_format":"date"}""")))
        assertNull(fixed.display(sensor.copy(lastUpdated = 60.0), 120000, config).tickMs)
    }

    @Test fun changingStateReusesTheSameLineAndStopsTheTimer() {
        val line = requireNotNull(EntityContent.tileSecondary(JSONObject(), "timer"))
        val timer = EntityState("timer.tea", "active", mapOf("remaining" to "0:01:05", "finishes_at" to "1970-01-01T00:01:05Z"))
        val first = line.display(timer, 0, config)
        assertEquals("1:05", first.text)
        assertEquals(1000L, first.tickMs)
        assertEquals("1:04", line.display(timer, 1000, config).text)
        assertNull(line.display(timer.copy(state = "paused"), 1000, config).tickMs)
        assertNull(line.display(timer.copy(state = "idle"), 1000, config).tickMs)
        val update = EntityState("update.panel", "on", mapOf("in_progress" to true, "supported_features" to 4, "update_percentage" to 42))
        assertTrue(secondary("{}", update).orEmpty().contains("42"))
    }

    @Test fun aRegistryUpdateIsVisibleOnTheNextReadAndDeviceDoesNotRepeat() {
        val line = requireNotNull(EntityContent.tilePrimary(JSONObject("""{"primary":[{"type":"name","name":"device"},{"type":"name","name":"entity"}]}""")))
        val device = JSONObject().put("id", "lamp").put("name", "Hall")
        HaDisplay.applyDevices(JSONArray().put(device))
        val entry = JSONObject().put("ei", sensor.entityId).put("di", "lamp")
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(entry)))
        assertEquals("Hall", line.display(sensor, 0, config).text)
        HaDisplay.applyDevices(JSONArray().put(device.put("name_by_user", "Hall Lamp")))
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(entry.put("en", "Level"))))
        assertEquals("Hall Lamp Level", line.display(sensor, 0, config).text)
        assertEquals("Explicit", primary("""{"primary":"Explicit"}"""))
    }

    @Test fun anEmptyAttributeIsAbsentAndATypoIsNotAnAttribute() {
        val state = sensor.copy(attributes = mapOf("empty" to "", "typo" to "wrong"))
        assertEquals("Warm", secondary("""{"secondary":[{"type":"attribute","attribute":"empty"}]}""", state))
        assertEquals("sensor.room", secondary("""{"secondary":[{"type":"name","name":"bad"},{"type":"state","state":"typo"},{"type":"entity_id"}]}""", state))
        assertEquals("Warm", secondary("""{"secondary":[{"type":"state"},{"type":"attribute","attribute":"empty"}]}""", state))
    }

    @Test fun dateOnlyUsesTheProfileDayAndKeepsItsUtcCalendarFields() {
        HaLocale.applyConfig(JSONObject().put("time_zone", "America/Los_Angeles"))
        HaLocale.set(FrontendLocale(language = "en", timeZone = "server"), notify = false)
        val now = java.time.Instant.parse("2027-01-16T07:59:59Z").toEpochMilli()
        for (state in listOf(
            EntityState("date.trip", "2027-01-15", emptyMap()),
            EntityState("sensor.trip", "2027-01-15", mapOf("device_class" to "date")),
            EntityState("input_datetime.trip", "2027-01-15", mapOf("has_date" to true, "has_time" to false)),
        )) {
            fun show(format: String, at: Long = now) = requireNotNull(EntityContent.tileSecondary(
                JSONObject().put("time_format", format), state.domain)).display(state, at, config)
            assertEquals("Today", show("relative").text)
            assertEquals(1000L, show("relative").tickMs)
            assertEquals("Yesterday", show("relative", now + 1000).text)
            assertEquals("January 15, 2027", show("date").text)
            assertEquals("1/15/2027", show("time").text)
            assertNull(show("date").tickMs)
        }
    }
}
