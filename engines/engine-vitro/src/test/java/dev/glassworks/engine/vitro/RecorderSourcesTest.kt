/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.RecorderFilters
import dev.glassworks.engine.vitro.panels.RecorderPreferences
import dev.glassworks.engine.vitro.panels.RecorderSources
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecorderSourcesTest {
    private val states = JSONArray("""[
        {"entity_id":"sensor.room","state":"2","attributes":{"device_class":"power","unit_of_measurement":"W"}},
        {"entity_id":"binary_sensor.door","state":"on","attributes":{"device_class":"door"}},
        {"entity_id":"binary_sensor.other","state":"off","attributes":{}},
        {"entity_id":"light.desk","state":"on","attributes":{}}
    ]""")

    @Test fun typeRowsSearchByLocalizedNameAndRevealOnlyMatchingClasses() {
        val types = dev.glassworks.engine.vitro.panels.RecorderTypes(states)
        val labels = mapOf("binary_sensor" to "Contact", "binary_sensor/door" to "Porte", "binary_sensor/none" to "Autre")
        fun rows(search: String, vararg expanded: String) = types.rows(search, expanded.toSet()) { labels[it] ?: it }
        assertEquals(listOf("binary_sensor", "light", "sensor"), rows("").map { it.key })
        assertTrue(!rows("").last().expandable)
        assertEquals(listOf("binary_sensor", "binary_sensor/door"), rows("PORte").map { it.key })
        assertTrue(rows("door").last().last)
        assertEquals(listOf("binary_sensor", "binary_sensor/door", "binary_sensor/none"),
            rows("contact", "binary_sensor").map { it.key })
    }

    @Test fun aSurvivingClassCanStillBeChosenWhenItsOnlySiblingDisappears() {
        val original = dev.glassworks.engine.vitro.panels.RecorderTypes(states)
        val current = original.refreshed(JSONArray().put(states.getJSONObject(1)))
        assertTrue(current.hasClass("binary_sensor/door"))
        assertTrue(!current.hasClass("binary_sensor/none"))
        // usedEntityTypes collapses a lone bucket to [] for HA's siblings.length check.
        // The in-flight tap is still valid, but must not select future unrelated classes.
        assertEquals(listOf("binary_sensor/door"), current.toggle(emptyList(), "binary_sensor/door"))
        assertEquals(emptyList<String>(), current.toggle(listOf("binary_sensor"), "binary_sensor/door"))
        val only = current.rows("", setOf("binary_sensor")) { it }.single()
        assertTrue(!only.expandable)
        assertTrue(current.rows("door", emptySet()) { it }.isEmpty())
    }

    @Test fun typeSelectionUsesAllSiblingsEvenDuringSearchAndDropsStaleKeys() {
        val types = dev.glassworks.engine.vitro.panels.RecorderTypes(states)
        val stale = listOf("light", "binary_sensor/stale")
        val domain = listOf("light", "binary_sensor")
        assertEquals(domain, types.toggle(stale, "binary_sensor"))
        assertEquals(listOf("light"), types.toggle(domain, "binary_sensor"))
        val partial = types.toggle(domain, "binary_sensor/door")
        assertEquals(listOf("light", "binary_sensor/none"), partial)
        assertEquals(domain, types.toggle(partial, "binary_sensor/door"))
        assertEquals(listOf("light"), types.toggle(partial, "binary_sensor/none"))
    }

    @Test fun integrationsUseTranslatedTitlesThenManifestNamesThenDomains() {
        val manifests = JSONArray("""[
            {"domain":"aux_input","name":"Audio","integration_type":"hub"},
            {"domain":"hue","name":"Philips Hue"},
            {"domain":"demo"},
            {"domain":"sensor","integration_type":"entity"},
            {"domain":"homeassistant","integration_type":"system"},
            {"domain":"board","integration_type":"hardware"}
        ]""")
        val titles = JSONObject().put("component.hue.title", "Ampoules")
        val list = dev.glassworks.engine.vitro.panels.RecorderIntegrations(manifests, titles, java.util.Locale.ENGLISH)
        assertEquals(listOf("Ampoules", "Audio", "demo"), list.rows("").map { it.label })
        assertEquals("hue", list.rows("PouLe").single().key)
        assertEquals("aux_input", list.rows("INPUT").single().key)
        assertTrue(list.rows("Philips").isEmpty())
        assertEquals(listOf("other", "hue"), list.toggle(listOf("other"), "hue"))
        assertTrue(list.toggle(listOf("hue"), "hue").isEmpty())
    }

    @Test fun allFiltersMustMatchWithRegistryPlatformBeforeEntitySource() {
        val filters = RecorderFilters(listOf("sensor/power", "binary_sensor/none", "light"), listOf("group"))
        val query = HistoryQuery.of("/history?entity_id=sensor.room,binary_sensor.unknown,binary_sensor.door,binary_sensor.other,light.desk", 0)
            .copy(filters = filters)
        val entities = JSONObject("""{"sensor.room":{"platform":"group"},"light.desk":{"platform":"demo"}}""")
        val sources = JSONObject("""{
            "binary_sensor.other":{"domain":"group"},"binary_sensor.door":{"domain":"group"},
            "binary_sensor.unknown":{"domain":"group"},"light.desk":{"domain":"group"}
        }""")
        assertEquals(listOf("sensor.room", "binary_sensor.other"), RecorderSources.resolve(query, states, entities, sources).ids)
    }

    @Test fun wholeHomeActivityUsesCompatibleStatesWhileExplicitTargetsAlwaysCount() {
        val filter = RecorderFilters(listOf("sensor", "binary_sensor"))
        val query = HistoryQuery.of("/logbook", 0).copy(filters = filter)
        val result = RecorderSources.resolve(query, states)
        assertEquals(listOf("binary_sensor.door", "binary_sensor.other"), result.ids)
        assertEquals(3, result.typeCount)
        val explicit = query.copy(targets = mapOf("entity_id" to listOf("sensor.room")))
        assertEquals(listOf("sensor.room"), RecorderSources.resolve(explicit, states).ids)
        assertTrue(RecorderSources.resolve(query.copy(panel = "/history"), states).ids.isEmpty())
    }

    @Test fun malformedItemsDoNotEraseValidSiblingItemsOrReadArbitraryKeys() {
        val values = JSONObject()
            .put("historyPickedValue", """{"entity_id":"light.desk","unexpected":["switch.other"]}""")
            .put("historySourceFilters", "not JSON")
            .put("logbookSourceFilters", """{"types":true,"causes":["other"]}""")
            .put("unrelated", """{"device_id":"ignored"}""")
        val prefs = RecorderPreferences.parse(values)
        val history = prefs.applyTo(HistoryQuery.of("/history", 0))
        assertEquals(mapOf("entity_id" to listOf("light.desk")), history.targets)
        assertEquals(RecorderFilters(), history.filters)
        val activity = prefs.applyTo(HistoryQuery.of("/logbook", 0))
        assertEquals(RecorderFilters(causes = listOf("other")), activity.filters)
        assertTrue(activity.targets.isEmpty())
    }

    @Test fun causeKeysDistinguishPeopleServiceAccountsAndServiceCalls() {
        val users = HaLogbook.Users(mapOf("alex" to "Alex", "bot" to "Bridge"), emptySet(), mapOf("alex" to "person.alex"))
        val row = LogbookEntry("light.a", null, null, "on", 1.0)
        fun key(e: LogbookEntry) = HaLogbook.causeKey(e, users) { null }
        assertEquals("user/alex", key(row.copy(contextUserId = "alex")))
        assertEquals("integration", key(row.copy(contextUserId = "bot")))
        assertEquals("other", key(row.copy(contextEventType = "call_service", contextDomain = "light")))
        assertEquals("other", key(row))
        assertEquals("script", key(row.copy(contextName = "Evening", contextEventType = "script_started", contextUserId = "alex")))
        assertEquals("automation", key(row.copy(contextName = "Away", contextEventType = "automation_triggered")))
    }
}
