/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.web.HaPageData
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** HA's display data: number formatting, icons and state labels, as HA's frontend computes them. */
class HaDisplayTest {
    @After
    fun reset() = HaDisplay.reset()

    @Test
    fun areaUsesTheEntityThenItsDeviceThenOnlyTheImmediateParent() {
        HaDisplay.applyRegistry(JSONObject("""{"entities":[
            {"ei":"sensor.own","di":"child","ai":"office"},
            {"ei":"sensor.child","di":"child"},
            {"ei":"sensor.inherited","di":"probe"},
            {"ei":"sensor.orphan","di":"orphan"},
            {"ei":"sensor.grandchild","di":"leaf"}
        ]}"""))
        HaDisplay.applyDevices(org.json.JSONArray("""[
            {"id":"hub","area_id":"hall"},
            {"id":"child","area_id":"study","parent_device_id":"hub"},
            {"id":"probe","parent_device_id":"hub","area_id":null},
            {"id":"orphan","parent_device_id":"absent"},
            {"id":"leaf","parent_device_id":"probe"}
        ]"""))
        assertEquals("office", HaDisplay.areaOf("sensor.own"))
        assertEquals("study", HaDisplay.areaOf("sensor.child"))
        assertEquals("hall", HaDisplay.areaOf("sensor.inherited"))
        assertNull(HaDisplay.areaOf("sensor.orphan"))
        assertNull(HaDisplay.areaOf("sensor.grandchild"))
    }

    @Test
    fun inheritedAreaMembershipKeepsRegistryOrderAndExcludesHiddenAndCategorizedEntities() {
        HaDisplay.applyRegistry(JSONObject("""{"entities":[
            {"ei":"sensor.z","di":"probe"},
            {"ei":"sensor.hidden","di":"probe","hb":true},
            {"ei":"sensor.diagnostic","di":"probe","ec":0},
            {"ei":"sensor.config","di":"probe","ec":1},
            {"ei":"sensor.elsewhere","di":"probe","ai":"office"},
            {"ei":"sensor.a","ai":"hall"}
        ],"entity_categories":{"0":"diagnostic","1":"config"}}"""))
        HaDisplay.applyDevices(org.json.JSONArray("""[
            {"id":"probe","parent_device_id":"hub"},{"id":"hub","area_id":"hall"}
        ]"""))
        assertEquals(listOf("sensor.z", "sensor.a"), HaDisplay.areaEntityIds("hall"))
        HaDisplay.applyDevices(org.json.JSONArray("""[{"id":"probe","parent_device_id":"hub"}]"""))
        assertEquals(listOf("sensor.a"), HaDisplay.areaEntityIds("hall"))
    }

    @Test
    fun areaMembershipFollowsRegistryReplacementAndDisconnect() {
        HaDisplay.connectionTo("http://homeassistant.local:8123")
        assertTrue(HaDisplay.areaEntityIds("hall").isEmpty())
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"light.a","ai":"hall"},{"ei":"light.b","di":"lamp"}]}"""))
        val first = HaDisplay.areaEntityIds("hall")
        assertEquals(listOf("light.a"), first)
        HaDisplay.applyDevices(org.json.JSONArray("""[{"id":"lamp","area_id":"hall"}]"""))
        assertEquals(listOf("light.a", "light.b"), HaDisplay.areaEntityIds("hall"))
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"light.b","di":"lamp"},{"ei":"light.a","ai":"hall"}]}"""))
        assertEquals(listOf("light.b", "light.a"), HaDisplay.areaEntityIds("hall"))
        HaDisplay.applyDevices(org.json.JSONArray("""[{"id":"lamp","area_id":"study"}]"""))
        assertEquals(listOf("light.a"), HaDisplay.areaEntityIds("hall"))
        assertEquals(listOf("light.b"), HaDisplay.areaEntityIds("study"))
        HaDisplay.connectionTo(null)
        assertTrue(HaDisplay.areaEntityIds("hall").isEmpty())
        assertEquals(listOf("light.a"), first)
    }

    @Test
    fun concurrentAreaReadsSeeWholeDeviceSnapshots() {
        val ids = List(200) { "light.l$it" }
        val entities = ids.joinToString { """{"ei":"$it","di":"lamp"}""" }
        HaDisplay.applyRegistry(JSONObject("""{"entities":[$entities]}"""))
        val hall = org.json.JSONArray("""[{"id":"lamp","area_id":"hall"}]""")
        val empty = org.json.JSONArray()
        val writer = java.util.concurrent.FutureTask {
            repeat(500) {
                HaDisplay.applyDevices(hall)
                HaDisplay.applyDevices(empty)
            }
        }
        Thread(writer).start()
        try {
            repeat(500) {
                val snapshot = HaDisplay.areaEntityIds("hall")
                assertTrue(snapshot.isEmpty() || snapshot == ids)
            }
        } finally {
            writer.get()
        }
        assertTrue(HaDisplay.areaEntityIds("hall").isEmpty())
    }

    @Test
    fun numbersFollowHaFormatNumber() {
        // The string's own decimals stay; a whole step and value drop them; the registry's precision wins.
        assertEquals("1.0", HaDisplay.formatState("1.0", null, 0.1))
        assertEquals("20", HaDisplay.formatState("20.0", null, 5.0))
        assertEquals("0", HaDisplay.formatState("0.0", 0, null))
        assertEquals("20.6", HaDisplay.formatState("20.55", 1, null))
        assertEquals("1,234.5", HaDisplay.formatState("1234.5", null, null))
        // ha-control-number-buttons formats the value: up to two decimals, trailing zeros dropped.
        assertEquals("1", HaDisplay.formatValue(1.0))
        assertEquals("0.9", HaDisplay.formatValue(0.9))
    }

    @Test
    fun formattedStateUsesTheRegistryAndTranslations() {
        HaDisplay.applyRegistry(JSONObject("""{"entities": [
            {"ei": "sensor.lux", "pl": "esphome", "dp": 0},
            {"ei": "select.pipeline", "pl": "esphome", "tk": "pipeline"}]}"""))
        HaDisplay.applyTranslations(JSONObject("""{"resources": {
            "component.esphome.entity.select.pipeline.state.preferred": "Preferred",
            "component.binary_sensor.entity_component.occupancy.state.on": "Detected"}}"""), true, listOf("select", "binary_sensor"))
        assertEquals("0\u00A0lx", EntityState("sensor.lux", "0.0", mapOf("unit_of_measurement" to "lx")).formattedState())
        assertEquals("Preferred", EntityState("select.pipeline", "preferred", emptyMap()).formattedState())
        // An option with no translation shows as HA shows it: as is.
        assertEquals("presence", EntityState("select.mode", "presence", emptyMap()).formattedState())
        assertEquals("Detected", EntityState("binary_sensor.p", "on", mapOf("device_class" to "occupancy")).formattedState())
    }

    @Test
    fun defaultEntityNameStopsAtTheFirstMissingNameLink() {
        // computeEntityNameDisplay → computeEntityEntryNameParts, frontend 20261028.5 and 20261125.1.
        HaDisplay.applyRegistry(JSONObject("""{"entities": [
            {"ei":"climate.room","di":"room","en":"Thermostat"},
            {"ei":"sensor.temp","di":"room","en":"Temperature","np":"device"},
            {"ei":"light.main","di":"room"},
            {"ei":"sensor.loose","en":"Humidity"}]}"""))
        HaDisplay.applyDevices(org.json.JSONArray("""[
            {"id":"room","name":"Living Room","parent_device_id":"hub","next_name_part":"parent_device"},
            {"id":"hub","name":"Home"}]"""))
        assertEquals("Thermostat", HaDisplay.deviceEntityName("climate.room"))
        assertEquals("Home Living Room Temperature", HaDisplay.deviceEntityName("sensor.temp"))
        assertEquals("Living Room", HaDisplay.deviceEntityName("light.main"))
        assertEquals("Humidity", HaDisplay.deviceEntityName("sensor.loose"))
    }

    @Test
    fun tileNamesJoinTheDeviceAndTheEntity() {
        HaDisplay.applyRegistry(JSONObject("""{"entities": [
            {"ei": "light.sunset", "di": "d1", "np": "device", "en": "Sunset"},
            {"ei": "light.ball", "di": "d2"},
            {"ei": "light.strip", "di": "d3", "np": "device", "en": "Accent"},
            {"ei": "switch.desk", "di": "d4", "np": "device", "en": "Desktop"},
            {"ei": "sensor.fridge", "di": "d5", "np": "device", "en": "Fridge temperature"},
            {"ei": "light.hall", "di": "d6", "en": "hall"},
            {"ei": "light.loose"}]}"""))
        HaDisplay.applyDevices(org.json.JSONArray("""[
            {"id": "d1", "name": "ZG-305Z", "name_by_user": "Sunset Lamp"},
            {"id": "d2", "name": "Ball Lamp", "name_by_user": null},
            {"id": "d3", "name": "LED Strip"},
            {"id": "d4", "name": "Desk"},
            {"id": "d5", "name": "Fridge"},
            {"id": "d6", "name": "Hall"}]"""))
        assertEquals("Sunset Lamp Sunset", HaDisplay.deviceEntityName("light.sunset"))
        assertEquals("Ball Lamp", HaDisplay.deviceEntityName("light.ball"))
        assertEquals("LED Strip Accent", HaDisplay.deviceEntityName("light.strip"))
        // The entity's own name stays whole: no device-name prefix is cut off it ("Desk" + "Desktop").
        assertEquals("Desk Desktop", HaDisplay.deviceEntityName("switch.desk"))
        // As hass.formatEntityName: "Fridge" + "Fridge temperature" stays "Fridge Fridge temperature".
        assertEquals("Fridge Fridge temperature", HaDisplay.deviceEntityName("sensor.fridge"))
        // Without the link the entity keeps its own spelling, even when only the case differs.
        assertEquals("hall", HaDisplay.deviceEntityName("light.hall"))
        assertNull(HaDisplay.deviceEntityName("light.loose"))
    }

    @Test
    fun iconsComeFromTheIntegrationThenTheDomain() {
        assertNull(HaDisplay.icon(EntityState("binary_sensor.p", "on", mapOf("device_class" to "occupancy"))))
        HaDisplay.applyRegistry(JSONObject("""{"entities": [{"ei": "select.pipeline", "pl": "esphome", "tk": "pipeline"}]}"""))
        HaDisplay.applyIcons(JSONObject("""{"resources": {
            "binary_sensor": {"occupancy": {"default": "mdi:home-outline", "state": {"on": "mdi:home"}}},
            "sensor": {"battery": {"default": "mdi:battery", "range": {"0": "mdi:battery-outline", "50": "mdi:battery-50"}}},
            "select": {"_": {"default": "mdi:format-list-bulleted"}}}}"""), true, listOf("binary_sensor", "sensor", "select"))
        HaDisplay.applyIcons(JSONObject("""{"resources": {"esphome": {"select": {"pipeline": {"default": "mdi:filter-outline"}}}}}"""), false, listOf("esphome"))
        assertEquals("mdi:home", HaDisplay.icon(EntityState("binary_sensor.p", "on", mapOf("device_class" to "occupancy"))))
        assertEquals("mdi:home-outline", HaDisplay.icon(EntityState("binary_sensor.p", "off", mapOf("device_class" to "occupancy"))))
        assertEquals("mdi:battery-50", HaDisplay.icon(EntityState("sensor.b", "72", mapOf("device_class" to "battery"))))
        assertEquals("mdi:filter-outline", MdiIcons.resolveIconName(null, EntityState("select.pipeline", "preferred", emptyMap())))
        assertEquals("mdi:format-list-bulleted", MdiIcons.resolveIconName(null, EntityState("select.other", "a", emptyMap())))
        // The card's icon and the state's own icon still come first.
        assertEquals("mdi:star", MdiIcons.resolveIconName("mdi:star", EntityState("select.pipeline", "preferred", emptyMap())))
    }

    @Test
    fun aDateHelpersIconFollowsWhatItHas() {
        fun icon(vararg has: Pair<String, Any?>) = MdiIcons.resolveIconName(null, EntityState("input_datetime.a", "unknown", has.toMap()))
        assertEquals("mdi:calendar", icon("has_date" to true, "has_time" to false))
        assertEquals("mdi:clock", icon("has_date" to false, "has_time" to true))
        assertEquals("mdi:calendar-clock", icon("has_date" to true, "has_time" to true))
        // The domain's own, for an entity made up to ask for it (the logbook's causes, the History panel's filter).
        assertEquals("mdi:calendar-clock", icon())
        assertEquals("mdi:counter", MdiIcons.resolveIconName(null, EntityState("counter.a", "3", emptyMap())))
    }

    @Test
    fun aNewConnectionToTheSameHomeAssistantKeepsItsDataButAsksForTheWordsAgain() {
        // A8: names stay on screen across a reconnect; another Home Assistant's never carry over.
        HaDisplay.connectionTo("http://homeassistant.local:8123")
        HaDisplay.applyDevices(org.json.JSONArray("""[{"id": "d1", "name": "Ball Lamp"}]"""))
        HaDisplay.applyAreas(org.json.JSONArray("""[{"area_id": "hall", "name": "Hall"}]"""))
        HaDisplay.applyTranslations(JSONObject("""{"resources": {"component.light.entity_component._.state.on": "An"}}"""), true, listOf("light"))
        HaDisplay.applyIcons(JSONObject("{}"), true, listOf("light"))
        assertEquals(setOf<String>(), HaDisplay.missingFor(listOf("light.lamp")).first)

        HaDisplay.connectionTo("http://homeassistant.local:8123")
        assertEquals("Ball Lamp", HaDisplay.deviceName("d1"))
        assertEquals("asked for again", setOf("light"), HaDisplay.missingFor(listOf("light.lamp")).first)

        assertTrue("the areas are still this Home Assistant's", HaDisplay.areasIn)
        HaDisplay.connectionTo("http://192.0.2.20:8123")
        assertNull(HaDisplay.deviceName("d1"))
        assertFalse("its areas aren't known yet, so none is missing", HaDisplay.areasIn)
    }

    @Test
    fun anotherHomeAtTheSameAddressShowsNoneOfTheLastOnesNames() {
        val setSpace = HaPageData::class.java.methods.single { it.name.startsWith("setSpace") }
        val address = "http://homeassistant.local:8123"
        try {
            HaDisplay.connectionTo(address)
            HaDisplay.applyDevices(org.json.JSONArray("""[{"id": "d1", "name": "Ball Lamp"}]"""))
            val names = HaConfirmDialog.ServiceNames.of(address)
            assertSame(names, HaConfirmDialog.ServiceNames.of(address))
            setSpace.invoke(HaPageData, "made-up-home")
            HaDisplay.connectionTo(address)
            assertNull(HaDisplay.deviceName("d1"))
            assertNotSame("nor its services in a confirmation", names, HaConfirmDialog.ServiceNames.of(address))
        } finally {
            setSpace.invoke(HaPageData, "")
            HaDisplay.reset()
            HaConfirmDialog.ServiceNames.reset()
        }
    }
}
