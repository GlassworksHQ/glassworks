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
import org.junit.Assert.assertFalse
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

    private fun say(
        summary: String, s: HomeSummaries.Sources = src(), alerts: List<AlertEntity> = emptyList(),
        exclusions: HomeSummaries.Exclusions? = null,
    ) =
        HomeSummaries.state(summary, alerts, s, exclusions = exclusions,
            localize = { key, n -> if (n == null) HaText.ui(key) else HaText.ui(key, "count" to n, language = "en") },
            formatDegrees = { HaFormat.formatNumber(it, options = HaFormat.NumberOptions(1, 1)) })

    private fun with(id: String, state: String) = home.map { if (it.entityId == id) it.copy(state = state) else it }

    @Test fun januaryFollowsHiddenGroupMembersAndChargingSensorsWithoutCountingThem() {
        val exclusions = HomeSummaries.Exclusions(setOf("light.middle", "binary_sensor.remote_charging"))
        val group = src(listOf(
            st("light.outer", "on", "entity_id" to listOf("light.middle")),
            st("light.middle", "on", "entity_id" to listOf("light.inner")), st("light.inner", "off"),
        ))
        assertEquals("All off", say("light", group, exclusions = exclusions))
        val hiddenMember = HomeSummaries.Exclusions(setOf("light.inner", "light.middle"))
        assertEquals("1 on", say("light", group, exclusions = hiddenMember))
        val charging = src(with("binary_sensor.remote_charging", "on"))
        assertFalse(say("maintenance", charging, exclusions = exclusions).contains("low battery"))
        assertTrue(say("maintenance", exclusions = exclusions).contains("1 low battery"))
    }

    @Test fun januaryLeavesAnActiveWarningOnSecurityAndOffTheAlertsCard() {
        val alerts = listOf(AlertEntity("binary_sensor.garage_door", null))
        val exclude = HomeSummaries.Exclusions(setOf("lock.front_door", "alarm_control_panel.home"))
        assertEquals("1 active alert", say("alerts", alerts = alerts))
        assertEquals("", say("alerts", alerts = alerts, exclusions = exclude))
        assertEquals("1 warning", say("security", alerts = alerts, exclusions = exclude))
    }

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

    /** A home of 2,000 entities, a hundred of them low batteries on devices of their own, half of which charge (diagnostic, as such a sensor often is). */
    private val large = (0 until 100).flatMap {
        listOf(st("sensor.battery_$it", "5", "device_class" to "battery"), st("binary_sensor.charging_$it", if (it % 2 == 0) "on" else "off", "device_class" to "battery_charging"))
    } + (0 until 1_800).map { st("sensor.power_$it", "$it", "device_class" to "power") }
    private val largeRegistry = large.associate { s ->
        val n = s.entityId.substringAfterLast('_')
        s.entityId to when {
            "battery" in s.entityId -> entry(device = "dev-$n")
            "charging" in s.entityId -> entry(category = "diagnostic", device = "dev-$n")
            else -> entry()
        }
    }

    /** The registry, which counts how often somebody walks through it. */
    private class Walked(private val all: Map<String, HaDisplay.Entry>) : Map<String, HaDisplay.Entry> by all {
        var walks = 0
        override val entries get() = all.entries.also { walks++ }
        override val keys get() = all.keys.also { walks++ }
        override val values get() = all.values.also { walks++ }
    }

    /** #4654: none walks through the registry, but for the one time that sorts it by device, however many low batteries there are. */
    @Test fun aSummaryReadsOnlyWhatItCounts() {
        val byId = large.associateBy { it.entityId }
        val ids = large.map { it.entityId }
        val walked = Walked(largeRegistry)
        val entries = HaDisplay.Entries(walked)
        var read = 0
        fun live() = HomeSummaries.Sources(ids, { id -> read++; byId[id] }, entries, areas)
        for (summary in HomeSummaries.ALL - "maintenance") {
            read = 0
            say(summary, live())
            assertEquals("$summary: the registry", 0, walked.walks)
            assertTrue("$summary: $read states read", read <= large.count { it.entityId.startsWith("binary_sensor.") } * 2)
        }
        repeat(3) {
            read = 0
            assertEquals("50 low batteries", say("maintenance", live()))
            assertEquals("once, not for each battery or each time", 1, walked.walks)
            assertTrue("$read states read for ${ids.size}", read < 2 * ids.size + 10 * 100)
            assertEquals(200, HomeSummaries.maintenanceEntities(live()).size)
        }
    }

    /** The summaries' own reading of a filter is that of HA's rule in full ([dev.glassworks.engine.vitro.model.HomeEntityFilters]). */
    @Test fun aFilterMatchesAsTheFullRuleDoes() {
        val filters = HomeSummaries.LIGHT + HomeSummaries.SECURITY + HomeSummaries.MEDIA_PLAYERS + HomeSummaries.MAINTENANCE + HomeSummaries.PERSONS + HomeSummaries.Filter()
        val domains = listOf("light", "camera", "alarm_control_panel", "lock", "cover", "binary_sensor", "sensor", "media_player", "person", "light_group")
        var matched = 0
        for (domain in domains) for (dc in listOf<Any?>(null, "", "battery", "door", "tamper", "problem", "none", false, 7)) for (e in listOf(null, entry(), entry(hidden = true), entry(category = "diagnostic"), entry(category = "config"))) {
            val s = st("$domain.a", "on", "device_class" to dc)
            val full = dev.glassworks.engine.vitro.model.HomeEntityFilters.Registries(
                listOfNotNull(e).associate { s.entityId to dev.glassworks.engine.vitro.model.HomeEntityFilters.Entity(s.entityId, hidden = it.hidden, category = it.category) }, emptyMap(), emptyList(), emptyList(),
            )
            for (f in filters) {
                val want = dev.glassworks.engine.vitro.model.HomeEntityFilters.filter(f.entityFilter, full, { dc }, { true })(s.entityId)
                assertEquals("$domain, $dc, $e, $f", want, HomeSummaries.matches(f, s, src(listOf(s), listOfNotNull(e).associateBy { s.entityId })))
                if (want) matched++
            }
        }
        assertTrue("$matched", matched > 100)
    }

    /** HA's `findBatteryChargingEntity` takes the device's first charging sensor in the registry's order, a hidden or diagnostic one too. */
    @Test fun theFirstChargingSensorOfTheDeviceCounts() {
        fun charger(id: String, state: String) = st("binary_sensor.$id", state, "device_class" to "battery_charging")
        val battery = st("sensor.b", "5", "device_class" to "battery")
        val states = listOf(battery, charger("z", "on"), charger("a", "off"))
        fun reg(vararg order: String) = order.associateWith { entry(device = "d", category = "diagnostic", hidden = it.startsWith("binary")) }
        assertEquals("All good", say("maintenance", src(states, reg("sensor.b", "binary_sensor.z", "binary_sensor.a"))))
        assertEquals("1 low battery", say("maintenance", src(states, reg("binary_sensor.a", "sensor.b", "binary_sensor.z"))))
        assertEquals("one without a state is passed over", "All good", say("maintenance", src(states, reg("binary_sensor.gone", "sensor.b", "binary_sensor.z"))))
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
