/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.AutoEntitiesFilter
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Edge cases of `custom:auto-entities` sorting, pass-through rows, value matching, and translated states (#3370). */
class AutoEntitiesParityEdgeCasesTest {
    private fun store(vararg items: EntityState): EntityStore = EntityStore().apply {
        items.forEach { putLocal(it) }
    }

    private fun ids(raw: String, st: EntityStore): List<String> =
        AutoEntitiesFilter.evaluate(JSONObject(raw), st.ordered(), st::get).map { it.entityId }

    @Test
    fun sortWithoutMethodOrNoneNeverReversesAndIgnoresCountZero() {
        val st = store(
            EntityState("light.c", "on", emptyMap()),
            EntityState("light.a", "on", emptyMap()),
            EntityState("light.b", "on", emptyMap()),
        )
        // Without method, reverse does nothing (main.ts skips get_sorter).
        assertEquals(
            listOf("light.c", "light.a", "light.b"),
            ids("""{"filter":{"include":[{"domain":"light"}]},"sort":{"reverse":true}}""", st),
        )
        // method: none returns 0 for every pair, so reverse also preserves input order.
        assertEquals(
            listOf("light.c", "light.a", "light.b"),
            ids("""{"filter":{"include":[{"domain":"light"}]},"sort":{"method":"none","reverse":true}}""", st),
        )
        // count: 0 with no first is falsy in JS (`if (sort.count || sort.first)`), so all items stay.
        assertEquals(
            listOf("light.c", "light.a", "light.b"),
            ids("""{"filter":{"include":[{"domain":"light"}]},"sort":{"count":0}}""", st),
        )
        // count: 0 with truthy first slices to empty (`slice(1, 1 + 0)`).
        assertEquals(
            emptyList<String>(),
            ids("""{"filter":{"include":[{"domain":"light"}]},"sort":{"first":1,"count":0}}""", st),
        )
        assertNull(WebFallback.cardReason(LovelaceParser.parseCard(JSONObject("""{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"domain":"light"}]},"sort":{"reverse":true,"count":0}}"""))))
        assertNull(WebFallback.cardReason(LovelaceParser.parseCard(JSONObject("""{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"domain":"light"}]},"sort":{"method":"none","reverse":true}}"""))))
    }

    @Test
    fun sortReverseKeepsTiesStableAndNumericComparesNonNumbersAsStrings() {
        val st = store(
            EntityState("light.first", "on", emptyMap(), lastChanged = 100.0),
            EntityState("light.second", "on", emptyMap(), lastChanged = 100.0),
            EntityState("switch.alpha", "on", emptyMap(), lastChanged = 200.0),
            EntityState("switch.beta", "on", emptyMap(), lastChanged = 200.0),
        )
        // Domain reverse: switches before lights, but ties keep input order (alpha before beta, first before second).
        assertEquals(
            listOf("switch.alpha", "switch.beta", "light.first", "light.second"),
            ids("""{"filter":{"include":[{"state":"on"}]},"sort":{"method":"domain","reverse":true}}""", st),
        )
        // last_changed reverse: 200 before 100, ties keep input order (alpha before beta, first before second).
        assertEquals(
            listOf("switch.alpha", "switch.beta", "light.first", "light.second"),
            ids("""{"filter":{"include":[{"state":"on"}]},"sort":{"method":"last_changed","reverse":true}}""", st),
        )
        // numeric: true on non-numeric strings compares them lexicographically (sort.ts:11-26), and numeric values sort before non-numeric.
        val mixed = store(
            EntityState("sensor.z_text", "zebra", emptyMap()),
            EntityState("sensor.a_text", "apple", emptyMap()),
            EntityState("sensor.num_10", "10", emptyMap()),
            EntityState("sensor.num_2", "2", emptyMap()),
        )
        assertEquals(
            listOf("sensor.num_2", "sensor.num_10", "sensor.a_text", "sensor.z_text"),
            ids("""{"filter":{"include":[{"domain":"sensor"}]},"sort":{"method":"state","numeric":true}}""", mixed),
        )
        assertEquals(
            listOf("sensor.a_text", "sensor.num_10", "sensor.num_2", "sensor.z_text"),
            ids("""{"filter":{"include":[{"domain":"sensor"}]},"sort":{"method":"entity_id","numeric":true}}""", mixed),
        )
        assertNull(WebFallback.cardReason(LovelaceParser.parseCard(JSONObject("""{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"domain":"light"}]},"sort":{"method":"last_changed","reverse":true}}"""))))
        assertNull(WebFallback.cardReason(LovelaceParser.parseCard(JSONObject("""{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"domain":"sensor"}]},"sort":{"method":"entity_id","numeric":true}}"""))))
    }

    @Test
    fun entitiesAndIncludePassThroughSectionAndDividerRows() {
        val st = store(
            EntityState("light.desk", "on", emptyMap()),
            EntityState("light.hall", "off", emptyMap()),
        )
        val raw = JSONObject(
            """{
                "type": "custom:auto-entities",
                "card": {"type": "entities"},
                "entities": [
                    {"type": "section", "label": "Manual"},
                    "light.hall",
                    {"type": "divider"}
                ],
                "filter": {
                    "include": [{"domain": "light", "state": "on"}],
                    "exclude": [{"entity_id": "light.never"}]
                }
            }""",
        )
        val matches = AutoEntitiesFilter.evaluate(raw, st.ordered(), st::get)
        assertEquals(4, matches.size)
        assertEquals("section", matches[0].passthrough?.getString("type"))
        assertEquals("Manual", matches[0].passthrough?.getString("label"))
        assertEquals("light.hall", matches[1].entityId)
        assertEquals("divider", matches[2].passthrough?.getString("type"))
        assertEquals("light.desk", matches[3].entityId)

        val inner = AutoEntitiesFilter.innerCard(raw, matches)
        val innerEntities = inner.raw.getJSONArray("entities")
        assertEquals(4, innerEntities.length())
        assertEquals("section", innerEntities.getJSONObject(0).getString("type"))
        assertEquals("light.hall", innerEntities.getString(1))
        assertEquals("divider", innerEntities.getJSONObject(2).getString("type"))
        assertEquals("light.desk", innerEntities.getString(3))

        // Only section/divider rows count as hidden/empty for show_empty: false (`main.ts:289-290`).
        val onlyHeaders = AutoEntitiesFilter.evaluate(
            JSONObject("""{"entities":[{"type":"section","label":"Empty"},{"type":"divider"}],"filter":{"include":[{"domain":"switch"}]}}"""),
            st.ordered(),
            st::get,
        )
        assertEquals(2, onlyHeaders.size)
        org.junit.Assert.assertTrue(onlyHeaders.all { it.isHiddenRow() })

        // Compat: native for divider/section in entities, still falls back on unsupported row types.
        assertNull(WebFallback.cardReason(LovelaceParser.parseCard(raw)))
        org.junit.Assert.assertNotNull(
            WebFallback.cardReason(
                LovelaceParser.parseCard(
                    JSONObject("""{"type":"custom:auto-entities","card":{"type":"entities"},"entities":[{"type":"custom:unknown-row"}]}"""),
                ),
            ),
        )
    }
}
