/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.model.HomeEntityFilters
import dev.glassworks.engine.vitro.model.HomeEntityFilters.Area
import dev.glassworks.engine.vitro.model.HomeEntityFilters.Device
import dev.glassworks.engine.vitro.model.HomeEntityFilters.Entity
import dev.glassworks.engine.vitro.model.HomeEntityFilters.EntityFilter
import dev.glassworks.engine.vitro.model.HomeEntityFilters.Floor
import dev.glassworks.engine.vitro.model.HomeEntityFilters.Registries
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Home overview's entity filters, area and floor hierarchy and other devices ([HomeEntityFilters]), as HA's
 * `entity_filter.ts`, `get_entity_context.ts`, `areas-floor-hierarchy.ts` and the overview strategy work them out at
 * frontend 20261125.1.
 */
class HomeEntityFiltersTest {
    /** A home: a lounge on the ground floor, a loft on a floor the registry doesn't have, a shed on none. */
    private val reg = Registries(
        entities = listOf(
            Entity("light.lounge_lamp", deviceId = "lamp"),
            Entity("light.loft", areaId = "loft"),
            Entity("sensor.shed_temp", deviceId = "shed_hub_child"),
            Entity("switch.plug", deviceId = "plug"),
            Entity("sensor.plug_power", deviceId = "plug", category = "diagnostic"),
            Entity("light.hidden", areaId = "lounge", hidden = true),
            Entity("automation.wake", deviceId = "plug", platform = "automation"),
            Entity("sensor.labelled", areaId = "lounge", labels = listOf("energy")),
            Entity("light.nowhere", areaId = "attic"),
            // Its own area, on a device in another: its own.
            Entity("light.shed_lamp", deviceId = "lamp", areaId = "shed"),
            // A child device with its own area, under a parent in another: the child's.
            Entity("sensor.lounge_child", deviceId = "lounge_child"),
        ).associateBy { it.entityId },
        devices = listOf(
            Device("lamp", areaId = "lounge"),
            Device("shed_hub", areaId = "shed"),
            Device("shed_hub_child", parentDeviceId = "shed_hub"),
            Device("plug"),
            Device("lounge_child", areaId = "lounge", parentDeviceId = "shed_hub"),
        ).associateBy { it.id },
        areas = listOf(Area("lounge", "ground"), Area("loft", "upstairs"), Area("shed")),
        floors = listOf(Floor("ground")),
    )

    /** `hass.states`: every registry entity, a light with no registry entry, and their device classes. */
    private val states = linkedMapOf<String, Any?>(
        "light.lounge_lamp" to null, "light.loft" to null, "sensor.shed_temp" to "temperature", "switch.plug" to "outlet",
        "sensor.plug_power" to "power", "light.hidden" to null, "automation.wake" to null, "sensor.labelled" to "",
        "light.nowhere" to null, "light.unregistered" to null,
    )

    private fun matching(f: EntityFilter): List<String> {
        val fn = HomeEntityFilters.filter(f, reg, { states[it] }, { it in states })
        return states.keys.filter(fn)
    }

    @Test fun anEntitysContextIsItsAreaElseItsDevicesElseItsParentDevicesWithTheAreasFloor() {
        val lamp = reg.context("light.lounge_lamp")
        assertEquals("lamp", lamp.device?.id)
        assertEquals("the device's area", "lounge", lamp.area?.id)
        assertEquals("ground", lamp.floor?.id)
        val shed = reg.context("sensor.shed_temp")
        assertEquals("the parent device's area", "shed", shed.area?.id)
        assertEquals("shed_hub", shed.parentDevice?.id)
        assertNull("on no floor", shed.floor)
        assertNull("a floor the registry doesn't have", reg.context("light.loft").floor)
        assertNull("an area the registry doesn't have", reg.context("light.nowhere").area)
        assertEquals("the entity's own area over its device's", "shed", reg.context("light.shed_lamp").area?.id)
        assertEquals("the child device's area over its parent's", "lounge", reg.context("sensor.lounge_child").area?.id)
        val none = reg.context("light.unregistered")
        assertTrue(none.entity == null && none.device == null && none.area == null)
    }

    @Test fun aFilterMatchesAsGenerateEntityFilterDoes() {
        assertEquals("a hidden entity never, nor one with no state",
            listOf("light.lounge_lamp", "light.loft", "light.nowhere", "light.unregistered"), matching(EntityFilter(domains = setOf("light"))))
        assertEquals(listOf("switch.plug"), matching(EntityFilter(domains = setOf("switch", "light"), hiddenDomains = setOf("light"))))
        assertEquals("no device class, or an empty one, is \"none\"", listOf("sensor.labelled"),
            matching(EntityFilter(domains = setOf("sensor"), deviceClasses = setOf("none"))))
        assertEquals("in no area (null), or an area the registry lacks",
            listOf("switch.plug", "sensor.plug_power", "automation.wake", "light.nowhere", "light.unregistered"),
            matching(EntityFilter(areas = setOf(null))))
        assertEquals(listOf("light.lounge_lamp", "sensor.labelled"), matching(EntityFilter(areas = setOf("lounge"))))
        assertEquals(listOf("light.lounge_lamp", "sensor.labelled"), matching(EntityFilter(floors = setOf("ground"))))
        assertEquals(listOf("switch.plug", "sensor.plug_power", "automation.wake"), matching(EntityFilter(devices = setOf("plug"))))
        assertEquals("a label needs a registry entry", listOf("sensor.labelled"), matching(EntityFilter(labels = setOf("energy"))))
        assertEquals("no category is \"none\"", listOf("sensor.plug_power"), matching(EntityFilter(categories = setOf("diagnostic"))))
        assertFalse("hidden platforms need a registry entry", "light.unregistered" in matching(EntityFilter(hiddenPlatforms = setOf("automation"))))
        assertFalse("automation.wake" in matching(EntityFilter(hiddenPlatforms = setOf("automation"))))
        assertTrue("switch.plug" in matching(EntityFilter(hiddenPlatforms = setOf("automation"))))
    }

    @Test fun aFiltersJsonReadsAsGenerateEntityFilterReadsIt() {
        val f = EntityFilter.of(JSONObject().put("domain", "").put("area", JSONObject.NULL).put("device", JSONArray().put("plug").put(JSONObject.NULL))
            .put("entity_category", "none").put("hidden_platform", JSONArray()))
        assertNull("an empty domain is no filter", f.domains)
        assertEquals(setOf<String?>(null), f.areas)
        assertEquals(setOf("plug", null), f.devices)
        assertNull("no floor key: no filter", f.floors)
        assertEquals(setOf("none"), f.categories)
        assertEquals("an empty list is a filter that hides nothing", emptySet<String>(), f.hiddenPlatforms)
        assertEquals(setOf("light"), EntityFilter.of(JSONObject().put("domain", "light")).domains)
        assertEquals("a null item equals no domain", setOf("light"), EntityFilter.of(JSONObject().put("domain", JSONArray().put("light").put(JSONObject.NULL))).domains)
        assertEquals("an object matches nothing", emptySet<String>(), EntityFilter.of(JSONObject().put("domain", JSONObject())).domains)
        // A Set's `has` is strict: a number or a boolean equals no string.
        assertEquals("true matches nothing", emptySet<String>(), EntityFilter.of(JSONObject().put("domain", true)).domains)
        assertEquals(emptySet<String>(), EntityFilter.of(JSONObject().put("domain", JSONArray().put(1).put(true))).domains)
        val one = EntityFilter.of(JSONObject().put("area", JSONArray().put(1).put(JSONObject.NULL)))
        assertEquals(setOf<String?>(null), one.areas)
        assertEquals(emptySet<String?>(), EntityFilter.of(JSONObject().put("area", 1)).areas)
        val numbered = Registries(mapOf("light.one" to Entity("light.one", areaId = "1")), emptyMap(), listOf(Area("1")), emptyList())
        val fn = HomeEntityFilters.filter(EntityFilter.of(JSONObject().put("area", JSONArray().put(1))), numbered, { null }, { true })
        assertFalse("area [1] doesn't match the area \"1\"", fn("light.one"))
        assertTrue(HomeEntityFilters.filter(EntityFilter.of(JSONObject().put("area", "1")), numbered, { null }, { true })("light.one"))
    }

    @Test fun findEntitiesListsEachFiltersMatchesInOrderOnce() {
        val ids = listOf("a.1", "b.1", "a.2", "b.2")
        assertEquals(listOf("b.1", "b.2", "a.1", "a.2"),
            HomeEntityFilters.findEntities(ids, listOf({ s: String -> s.startsWith("b") }, { s: String -> true })))
    }

    @Test fun theHierarchyIsEachFloorsAreasThenTheAreasOnNone() {
        val h = HomeEntityFilters.hierarchy(reg)
        assertEquals(listOf("ground" to listOf("lounge")), h.floors)
        assertEquals("an area on a floor the registry lacks is in neither list", listOf("shed"), h.areas)
        assertEquals(listOf("lounge", "shed"), h.areasOrder)
        assertEquals(listOf("ground"), h.floorOrder)
    }

    @Test fun areasAndFloorsKeepObjectValuesOrder() {
        val r = Registries(emptyMap(), emptyMap(), listOf(Area("b"), Area("10"), Area("a"), Area("2", "2")), listOf(Floor("up"), Floor("2")))
        assertEquals(listOf("2", "10", "b", "a"), r.areas.keys.toList())
        assertEquals(listOf("2", "up"), r.floors.keys.toList())
        assertEquals(listOf("2" to listOf("2"), "up" to emptyList()), HomeEntityFilters.hierarchy(r).floors)
    }

    @Test fun theDevicesTileShowsForAnAreaLessPrimaryEntityOfADevice() {
        fun has(r: Registries, ids: List<String>) = HomeEntityFilters.hasOtherDevices(ids, r, { states[it] }, { it in states })
        assertTrue("the plug's switch", has(reg, listOf("switch.plug")))
        assertFalse("in an area", has(reg, listOf("light.lounge_lamp")))
        assertFalse("diagnostic", has(reg, listOf("sensor.plug_power")))
        assertFalse("HA's own platform and domain", has(reg, listOf("automation.wake")))
        assertFalse("no device", has(reg, listOf("light.unregistered", "light.nowhere")))
        // HA's own lists: a domain only the domain rule hides, a platform only the platform rule does, on an area-less device.
        val own = Registries(
            listOf(Entity("sun.sun", deviceId = "d", platform = "sun"), Entity("sensor.phone_battery", deviceId = "d", platform = "mobile_app"),
                Entity("sensor.outdoor", deviceId = "d", platform = "met")).associateBy { it.entityId },
            mapOf("d" to Device("d")), emptyList(), emptyList(),
        )
        fun hasOwn(id: String) = HomeEntityFilters.hasOtherDevices(listOf(id), own, { null }, { true })
        assertFalse("sun is a hidden domain", hasOwn("sun.sun"))
        assertFalse("mobile_app is a hidden platform", hasOwn("sensor.phone_battery"))
        assertTrue("any other", hasOwn("sensor.outdoor"))
        assertEquals(
            listOf("ai_task", "automation", "configurator", "device_tracker", "event", "geo_location", "notify", "persistent_notification",
                "script", "sun", "tag", "todo", "zone", "assist_satellite", "conversation", "stt", "tts"),
            HomeEntityFilters.OTHER_DEVICES_FILTERS.single().hiddenDomains!!.toList(),
        )
        assertEquals(listOf("automation", "script", "hassio", "backup", "mobile_app", "zone", "person"),
            HomeEntityFilters.OTHER_DEVICES_FILTERS.single().hiddenPlatforms!!.toList())
        assertEquals(setOf<String?>(null), HomeEntityFilters.OTHER_DEVICES_FILTERS.single().areas)
    }

    /** As a panel reads HA's JSON ([AndroidJson]): a JSON null's `optString` is "null" there, not the fallback. */
    @Test fun registriesFromHassShapedJson() {
        fun o() = AndroidJson()
        val r = Registries.of(
            entities = o().put("light.a", o().put("entity_id", "light.a").put("device_id", "d").put("area_id", JSONObject.NULL)
                .put("hidden", true).put("entity_category", "config").put("platform", "hue").put("labels", JSONArray().put("x"))),
            devices = o().put("d", o().put("id", "d").put("area_id", "").put("parent_device_id", "p"))
                // HA's most common device: no area, no parent.
                .put("u", o().put("id", "u").put("area_id", JSONObject.NULL).put("parent_device_id", JSONObject.NULL)),
            areas = listOf(o().put("area_id", "k").put("floor_id", JSONObject.NULL), o().put("area_id", "f").put("floor_id", "g")),
            floors = listOf(o().put("floor_id", "g")),
        )
        val u = r.devices.getValue("u")
        assertNull("no area: none, not \"null\"", u.areaId)
        assertNull("no parent: none, not \"null\"", u.parentDeviceId)
        assertNull(r.deviceAreaId(u))
        assertEquals("an area on no floor is among the areas on none", listOf("k"), HomeEntityFilters.hierarchy(r).areas)
        assertEquals(listOf("g" to listOf("f")), HomeEntityFilters.hierarchy(r).floors)
        val e = r.entities.getValue("light.a")
        assertTrue(e.hidden)
        assertNull(e.areaId)
        assertEquals("config", e.category)
        assertEquals(listOf("x"), e.labels)
        assertNull("an empty area is none", r.devices.getValue("d").areaId)
        assertEquals("p", r.devices.getValue("d").parentDeviceId)
        assertNull(r.areas.getValue("k").floorId)
        assertEquals(listOf("g"), r.floors.keys.toList())
    }
}
