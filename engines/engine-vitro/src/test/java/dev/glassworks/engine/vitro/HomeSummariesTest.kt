/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.HomeSummaries
import dev.glassworks.engine.vitro.model.HomeSummaries.AlertEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What HA's `home-summary` card says under each summary (`hui-home-summary-card.ts` `_computeSummaryState`, frontend
 * 20261125.1), worked out from HA's own filters as Vitro's port does. The home is the parity case
 * `home-summary-home`'s, whose HA-drawn reference says the same.
 */
class HomeSummariesTest {
    private fun st(id: String, state: String, vararg attrs: Pair<String, Any?>) = EntityState(id, state, mapOf(*attrs))
    private fun entry(hidden: Boolean = false, category: String? = null, device: String? = null) =
        HaDisplay.Entry(platform = "demo", translationKey = null, displayPrecision = null, icon = null, deviceId = device,
            categorized = category != null, hidden = hidden, category = category)
    private fun area(temperature: String?) = HaDisplay.Area("Room", null, null, temperature, null)

    private val home = listOf(
        st("light.living_lamp", "on"), st("light.hall", "off"), st("light.spot", "on"),
        st("light.downstairs", "on", "entity_id" to listOf("light.living_lamp", "light.hall")),
        st("sensor.living_temperature", "21.5", "device_class" to "temperature"),
        st("sensor.bedroom_temperature", "19", "device_class" to "temperature"),
        st("lock.front_door", "unlocked"), st("lock.back_door", "locked"), st("alarm_control_panel.home", "disarmed"),
        st("binary_sensor.garage_door", "on", "device_class" to "garage_door"),
        st("binary_sensor.hall_smoke", "on", "device_class" to "smoke"),
        st("binary_sensor.alarm_tamper", "off", "device_class" to "tamper"),
        st("media_player.living_room", "playing"), st("media_player.kitchen", "idle"),
        st("sensor.remote_battery", "12", "device_class" to "battery"),
        st("binary_sensor.remote_charging", "off", "device_class" to "battery_charging"),
        st("sensor.thermostat_battery", "80", "device_class" to "battery"),
        st("sensor.door_battery", "unavailable", "device_class" to "battery"),
        st("binary_sensor.leak", "on", "device_class" to "problem"),
        st("person.alex", "home"), st("person.sam", "not_home"),
    )
    private val registry = home.associate { it.entityId to entry() } + mapOf(
        "light.spot" to entry(hidden = true),
        "binary_sensor.alarm_tamper" to entry(category = "diagnostic"),
        "sensor.remote_battery" to entry(device = "dev-remote"),
        "binary_sensor.remote_charging" to entry(device = "dev-remote"),
    )
    private val areas = listOf(area("sensor.living_temperature"), area("sensor.bedroom_temperature"), area(null))

    private fun src(states: List<EntityState> = home, reg: Map<String, HaDisplay.Entry> = registry, a: List<HaDisplay.Area> = areas) =
        HomeSummaries.Sources(states, reg, a)

    private fun say(summary: String, s: HomeSummaries.Sources = src(), alerts: List<AlertEntity> = emptyList()) =
        HomeSummaries.state(summary, alerts, s,
            localize = { key, n -> if (n == null) HaText.ui(key) else HaText.ui(key, "count" to n, language = "en") },
            formatDegrees = { HaFormat.formatNumber(it, options = HaFormat.NumberOptions(1, 1)) })

    private fun with(id: String, state: String) = home.map { if (it.entityId == id) it.copy(state = state) else it }

    @Test fun aJsonNullSeverityOrEntityIsNoValue() {
        // `{severity: null}`: the default severity, not the text "null" (an active warning then counts as one). The
        // tests' org.json (json.org's) reads a null as the fallback; Android's, on the panels, as "null": AndroidJson
        // reads it as Android's does.
        val parsed = HomeSummaries.alertEntities(org.json.JSONArray()
            .put(AndroidJson().put("entity", "binary_sensor.garage_door").put("severity", org.json.JSONObject.NULL))
            .put(AndroidJson().put("entity", org.json.JSONObject.NULL)))
        assertEquals(listOf(AlertEntity("binary_sensor.garage_door", null), AlertEntity("", null)), parsed)
        val open = src(home + st("binary_sensor.garage_door", "on", "device_class" to "garage_door"))
        assertTrue(say("security", open, parsed).contains("1 warning"))
    }

    @Test fun theLightsOnCountAGroupOnceAndLeaveAHiddenLightOut() {
        // light.downstairs lists the lamp: the group goes (filterGroupsWithListedMembers); light.spot is hidden.
        assertEquals("1 on", say("light"))
        assertEquals("All off", say("light", src(with("light.living_lamp", "off"))))
        // A group whose members aren't listed stays: its bulbs hidden, it counts.
        val hiddenBulbs = registry + mapOf("light.living_lamp" to entry(hidden = true), "light.hall" to entry(hidden = true))
        assertEquals("1 on", say("light", src(reg = hiddenBulbs)))
    }

    @Test fun climateIsTheAreasTemperatureRangeWithOneDecimal() {
        assertEquals("19.0 - 21.5°", say("climate"))
        assertEquals("one value: no range", "21.5°", say("climate", src(with("sensor.bedroom_temperature", "21.5"))))
        // `parseFloat(state) || NaN`: a sensor at 0 counts as none, as in HA; one that isn't a number too.
        assertEquals("21.5°", say("climate", src(with("sensor.bedroom_temperature", "0"))))
        assertEquals("21.5°", say("climate", src(with("sensor.bedroom_temperature", "unknown"))))
        assertEquals("no area sensor, no line", "", say("climate", src(a = listOf(area(null)))))
    }

    @Test fun securityPutsWarningsBeforeTheLocksAndTheAlarm() {
        val warning = listOf(AlertEntity("binary_sensor.garage_door", "warning"))
        assertEquals("1 warning, 1 unlocked", say("security", alerts = warning))
        assertEquals("1 unlocked", say("security"))
        val locked = with("lock.front_door", "locked")
        assertEquals("an alarm disarmed, every lock locked", "1 disarmed", say("security", src(locked)))
        val armed = locked.map { if (it.entityId == "alarm_control_panel.home") it.copy(state = "armed_away") else it }
        assertEquals("All secure", say("security", src(armed)))
        assertEquals("a warning alone says only that", "1 warning", say("security", src(armed), warning))
        // The smoke detector's default severity is `alert`, not `warning`: not counted here.
        assertEquals("All secure", say("security", src(armed), listOf(AlertEntity("binary_sensor.hall_smoke", null))))
        val noLocks = home.filterNot { it.entityId.startsWith("lock.") || it.entityId.startsWith("alarm_control_panel.") }
        assertEquals("no lock or alarm, no warning: no line", "", say("security", src(noLocks)))
    }

    @Test fun maintenanceListsLowProblemAndUnavailableBatteries() {
        assertEquals("1 low battery, 1 problem, 1 unavailable device", say("maintenance"))
        // The remote's device is charging: its low battery isn't an issue.
        val charging = with("binary_sensor.remote_charging", "on")
        assertEquals("1 problem, 1 unavailable device", say("maintenance", src(charging)))
        val fine = charging.map {
            when (it.entityId) { "binary_sensor.leak" -> it.copy(state = "off"); "sensor.door_battery" -> it.copy(state = "60"); else -> it }
        }
        assertEquals("All good", say("maintenance", src(fine)))
        // A battery level on no device is low whatever charges.
        val noDevice = registry + ("sensor.remote_battery" to entry())
        assertEquals("1 low battery, 1 problem, 1 unavailable device", say("maintenance", src(charging, noDevice)))
    }

    @Test fun mediaPeopleAndAlertsCountWhatIsActive() {
        assertEquals("1 playing", say("media_players"))
        assertEquals("No media playing", say("media_players", src(with("media_player.living_room", "paused"))))
        assertEquals("1 person home", say("persons"))
        assertEquals("2 people home", say("persons", src(with("person.sam", "home"))))
        assertEquals("No one home", say("persons", src(with("person.alex", "away"))))
        val smoke = listOf(AlertEntity("binary_sensor.hall_smoke", null), AlertEntity("lock.back_door", null))
        assertEquals("the lock is locked: one alert active", "1 active alert", say("alerts", alerts = smoke))
        assertEquals("2 active alerts", say("alerts", src(with("lock.back_door", "jammed")), smoke))
        assertEquals("none active: no line", "", say("alerts", src(with("binary_sensor.hall_smoke", "off")), smoke.take(1)))
    }

    @Test fun theFiltersMatchAsHaEntityFilterDoes() {
        val s = src()
        // `device_class || "none"`; an entity with no registry entry is of category "none".
        val noClass = HomeSummaries.Filter(setOf("cover"), setOf("none"), setOf("none"))
        val cover = st("cover.blind", "open")
        assertTrue(HomeSummaries.matches(noClass, cover, HomeSummaries.Sources(listOf(cover), emptyMap(), emptyList())))
        // The diagnostic tamper sensor is a security entity through its own filter, not the `none` one.
        assertEquals(listOf("binary_sensor.garage_door", "binary_sensor.hall_smoke"),
            HomeSummaries.findEntities(s, listOf(HomeSummaries.SECURITY[4])))
        assertTrue("binary_sensor.alarm_tamper" in HomeSummaries.findEntities(s, HomeSummaries.SECURITY))
        assertTrue("light.spot" !in HomeSummaries.findEntities(s, HomeSummaries.LIGHT))
    }

    @Test fun labelsAreHaPanelsAndHomeListsNames() {
        assertEquals("Lights", HomeSummaries.label("light") { HaText.ui(it) })
        assertEquals("Presence", HomeSummaries.label("persons") { HaText.ui(it) })
        assertEquals("Alerts", HomeSummaries.label("alerts") { HaText.ui(it) })
    }

    @Test fun parseFloatReadsTheNumberAtTheStartAsJavaScriptDoes() {
        assertEquals(21.5, HomeSummaries.jsParseFloat(" 21.5 °C"), 0.0)
        assertEquals(21.5, HomeSummaries.jsParseFloat("\uFEFF21.5 °C"), 0.0)
        assertTrue(HomeSummaries.jsParseFloat("\u001C21.5").isNaN())
        assertEquals(Double.POSITIVE_INFINITY, HomeSummaries.jsParseFloat("Infinity"), 0.0)
        assertEquals(Double.NEGATIVE_INFINITY, HomeSummaries.jsParseFloat("-Infinity ms"), 0.0)
        assertEquals(12.0, HomeSummaries.jsParseFloat("12\u0661"), 0.0)
        assertEquals(19.0, HomeSummaries.jsParseFloat("19"), 0.0)
        assertTrue(HomeSummaries.jsParseFloat("unknown").isNaN())
        assertEquals(-3.0, HomeSummaries.jsParseFloat("-3e0x"), 0.0)
        assertEquals(0.5, HomeSummaries.jsParseFloat(".5"), 0.0)
    }
}
