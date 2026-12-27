/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.AutoEntitiesFilter
import dev.glassworks.engine.vitro.cards.CompiledAutoEntities
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.HaConfigErrors
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Edge cases of `custom:auto-entities` sorting, pass-through rows, value matching, and translated states (#3370). */
class AutoEntitiesParityEdgeCasesTest {
    private fun store(vararg items: EntityState): EntityStore = EntityStore().apply {
        items.forEach { putLocal(it) }
    }

    private fun ids(raw: String, st: EntityStore): List<String> =
        AutoEntitiesFilter.evaluate(JSONObject(raw), st.ordered(), st::get).map { it.entityId }

    @Test
    fun numericSortingUsesTheLeadingNumberAfterJavaScriptWhitespace() {
        val st = store(
            EntityState("sensor.high", "9", emptyMap()),
            EntityState("sensor.low", "\uFEFF2.5 kWh", emptyMap()),
        )
        assertEquals(
            listOf("sensor.low", "sensor.high"),
            ids("""{"filter":{"include":[{"domain":"sensor"}]},"sort":{"method":"state","numeric":true}}""", st),
        )
    }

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
        // As text "0" is truthy, and `+` joins a text to the start: slice(0, "00"), slice(0, "02"), slice(1, "12").
        fun counted(sort: String) = ids("""{"filter":{"include":[{"domain":"light"}]},"sort":$sort}""", st)
        assertEquals(emptyList<String>(), counted("""{"count":"0"}"""))
        assertEquals(emptyList<String>(), ids("""{"filter":{"include":[{"domain":"light","sort":{"count":"0"}}]}}""", st))
        assertEquals(listOf("light.c", "light.a"), counted("""{"count":"2"}"""))
        assertEquals(listOf("light.a", "light.b"), counted("""{"first":1,"count":"2"}"""))
        assertEquals(listOf("light.a"), counted("""{"first":1,"count":1}"""))
        assertEquals("from the end", listOf("light.c", "light.a"), counted("""{"count":-1}"""))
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
        assertEquals("light.hall", innerEntities.getJSONObject(1).getString("entity"))
        assertEquals("divider", innerEntities.getJSONObject(2).getString("type"))
        assertEquals("light.desk", innerEntities.getJSONObject(3).getString("entity"))

        // Two cards take ids alone.
        for (type in listOf("calendar", "toggle-group")) {
            val ids = AutoEntitiesFilter.innerCard(JSONObject(raw.toString()).put("card", JSONObject().put("type", type)), matches).raw.getJSONArray("entities")
            assertEquals(type, "light.desk", ids.get(3))
        }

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

    @Test
    fun matchValueFollowsAutoEntitiesMatchTsSemantics() {
        val nowMs = 1_795_694_400_000L // 2026-11-26T12:00:00Z
        val clock = { nowMs }

        // $$ JSON.stringify prefix (arrays, objects, globs over stringified values, booleans).
        assertTrue(AutoEntitiesFilter.matchValue("\$\$[1,2]", listOf(1, 2), clock))
        assertTrue(AutoEntitiesFilter.matchValue("\$\$*office*", mapOf("room" to "home office"), clock))
        assertTrue(AutoEntitiesFilter.matchValue("\$\$true", true, clock))
        assertFalse(AutoEntitiesFilter.matchValue("\$\$[1,2]", listOf(1, 3), clock))

        // N m/h/d ago timestamp diffs against `now`.
        val fiveMinAgo = "2026-11-26T11:55:00Z"
        val threeHoursAgo = "2026-11-26T09:00:00Z"
        val twoDaysAgo = "2026-11-24T12:00:00Z"
        assertTrue(AutoEntitiesFilter.matchValue("< 10 m ago", fiveMinAgo, clock))
        assertFalse(AutoEntitiesFilter.matchValue("> 10 m ago", fiveMinAgo, clock))
        assertTrue(AutoEntitiesFilter.matchValue("> 2 h ago", threeHoursAgo, clock))
        assertFalse(AutoEntitiesFilter.matchValue("< 2 h ago", threeHoursAgo, clock))
        assertTrue(AutoEntitiesFilter.matchValue("> 1 d ago", twoDaysAgo, clock))
        assertFalse(AutoEntitiesFilter.matchValue("< 1 d ago", twoDaysAgo, clock))

        // `!=` and `!`: auto-entities checks `startsWith("!=")` then `startsWith("!")` sequentially, so `!= 5`
        // runs `parseFloat("= 5") = NaN` and `x != NaN` is true for every value (match.ts:75,81).
        assertTrue(AutoEntitiesFilter.matchValue("!= 5", "5", clock))
        assertTrue(AutoEntitiesFilter.matchValue("!= 5", "10", clock))
        assertFalse(AutoEntitiesFilter.matchValue("!5", "5", clock))
        assertTrue(AutoEntitiesFilter.matchValue("!5", "10", clock))

        // Leading space suppresses operator startsWith and falls back to strict string equality.
        assertFalse(AutoEntitiesFilter.matchValue(" < 5", "2", clock))
        assertTrue(AutoEntitiesFilter.matchValue(" < 5", " < 5", clock))

        // Strict `===` for numbers and booleans (no string coercion).
        assertTrue(AutoEntitiesFilter.matchValue(5, 5, clock))
        assertFalse(AutoEntitiesFilter.matchValue(5, "5", clock))
        assertTrue(AutoEntitiesFilter.matchValue(true, true, clock))
        assertFalse(AutoEntitiesFilter.matchValue(true, "on", clock))

        // Duplicate attribute keys (`brightness 1`, `brightness 2`) strip everything from the first space.
        val st = store(
            EntityState("light.dim", "on", mapOf("brightness" to 80)),
            EntityState("light.bright", "on", mapOf("brightness" to 240)),
        )
        assertEquals(
            listOf("light.dim"),
            ids("""{"filter":{"include":[{"attributes":{"brightness 1":"> 10","brightness 2":"< 200"}}]}}""", st),
        )

        // Invalid regex under `not:` still matches nothing.
        assertEquals(
            emptyList<String>(),
            ids("""{"filter":{"include":[{"domain":"light","not":{"entity_id":"/[unclosed/"}}]}}""", st),
        )

        // Compat: widened autoEntitiesValue accepts !=, $$, m ago, booleans and numbers natively.
        assertNull(WebFallback.cardReason(LovelaceParser.parseCard(JSONObject("""{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"domain":"light","name":"!= Kitchen"}]}}"""))))
        assertNull(WebFallback.cardReason(LovelaceParser.parseCard(JSONObject("""{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"attributes":{"rgb_color":"$$[255,0,0]","last_seen":"< 10 m ago"}}]}}"""))))
        assertNull(WebFallback.cardReason(LovelaceParser.parseCard(JSONObject("""{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"domain":"sensor","entity_id":"/[a-z]+/"}]}}"""))))
    }

    @Test
    fun stateFilterMatchesBothRawAndTranslatedStateAndIncludePassThroughStaysNative() {
        val st = store(
            EntityState("light.desk", "on", emptyMap()),
            EntityState("light.hall", "off", emptyMap()),
            EntityState("binary_sensor.front_door", "on", mapOf("device_class" to "door")),
            EntityState("binary_sensor.back_door", "off", mapOf("device_class" to "door")),
            EntityState("sensor.room_temp", "21.5", mapOf("unit_of_measurement" to "°C")),
        )
        // Raw state still matches.
        assertEquals(
            listOf("light.desk"),
            ids("""{"filter":{"include":[{"domain":"light","state":"on"}]}}""", st),
        )
        // Translated state matches ("On", "/^On$/", binary_sensor door "Open"/"Closed", formatted unit "21.5 °C").
        assertEquals(
            listOf("light.desk"),
            ids("""{"filter":{"include":[{"domain":"light","state":"On"}]}}""", st),
        )
        assertEquals(
            listOf("light.desk"),
            ids("""{"filter":{"include":[{"domain":"light","state":"/^On$/"}]}}""", st),
        )
        assertEquals(
            listOf("binary_sensor.front_door"),
            ids("""{"filter":{"include":[{"domain":"binary_sensor","state":"Open"}]}}""", st),
        )
        assertEquals(
            listOf("binary_sensor.back_door"),
            ids("""{"filter":{"include":[{"domain":"binary_sensor","state":"Closed"}]}}""", st),
        )
        assertEquals(
            listOf("sensor.room_temp"),
            ids("""{"filter":{"include":[{"domain":"sensor","state":"*°C"}]}}""", st),
        )
        // Compat: translated state patterns and filter.include section/divider rows stay native; unknown row falls back.
        assertNull(WebFallback.cardReason(LovelaceParser.parseCard(JSONObject("""{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"type":"section","label":"Open"},{"type":"divider"},{"domain":"binary_sensor","state":"Open"},{"domain":"light","state":"/^On$/"}]}}"""))))
        org.junit.Assert.assertNotNull(
            WebFallback.cardReason(
                LovelaceParser.parseCard(
                    JSONObject("""{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"type":"custom:unknown-row"}]}}"""),
                ),
            ),
        )
    }

    @Test
    fun uniqueTreatsEmptyOptionsAsNull() {
        val st = store(
            EntityState("light.desk", "on", emptyMap()),
            EntityState("light.hall", "on", emptyMap()),
        )
        // Object entry `{entity: light.desk}` has empty options `{}` while include match has null options.
        assertEquals(
            listOf("light.desk", "light.hall"),
            ids(
                """{"entities":[{"entity":"light.desk"}],"filter":{"include":[{"domain":"light"}]},"unique":true}""",
                st,
            ),
        )
        // Include rule with explicit `options: {}` also deduplicates against null options.
        assertEquals(
            listOf("light.desk", "light.hall"),
            ids(
                """{"filter":{"include":[{"domain":"light","options":{}},{"domain":"light"}]},"unique":true}""",
                st,
            ),
        )
        // Distinct non-empty options still stay separate under unique: true.
        assertEquals(
            listOf("light.desk", "light.hall", "light.desk", "light.hall"),
            ids(
                """{"filter":{"include":[{"domain":"light","options":{"name":"A"}},{"domain":"light"}]},"unique":true}""",
                st,
            ),
        )
    }

    @Test
    fun agoHandlesNullAsEpochZeroAndJsDateFormatsAndCaseSensitiveUnits() {
        val nowMs = 1_796_299_200_000L // 2026-12-03T12:00:00Z
        val clock = { nowMs }
        val st = store(
            EntityState("automation.never_run", "on", mapOf("last_triggered" to null)),
            EntityState("automation.missing_attr", "on", emptyMap()),
            EntityState("automation.recent", "on", mapOf("last_triggered" to "2026-12-03T11:55:00Z")),
            EntityState("sensor.date_only", "ok", mapOf("last_cleaned" to "2026-12-01")),
            EntityState("sensor.space_offset", "ok", mapOf("last_cleaned" to "2026-12-01 10:00:00+00:00")),
            EntityState("sensor.compact_offset", "ok", mapOf("last_cleaned" to "2026-12-01T10:00:00+0100")),
            EntityState("sensor.no_offset", "ok", mapOf("last_cleaned" to "2026-12-01T10:00:00")),
            EntityState("sensor.not_a_date", "ok", mapOf("last_cleaned" to "never")),
        )
        // `null` -> new Date(null) = 1970 (matches > 1 d ago); missing (undefined) -> NaN (never matches).
        val autoMatches = AutoEntitiesFilter.evaluate(
            JSONObject("""{"filter":{"include":[{"domain":"automation","attributes":{"last_triggered":"> 1 d ago"}}]}}"""),
            st.ordered(), st::get, clock,
        ).map { it.entityId }
        assertEquals(listOf("automation.never_run"), autoMatches)

        // All four JS date formats parse and match `> 1 d ago`; non-date text does not match.
        val cleanedMatches = AutoEntitiesFilter.evaluate(
            JSONObject("""{"filter":{"include":[{"domain":"sensor","attributes":{"last_cleaned":"> 1 d ago"}}]}}"""),
            st.ordered(), st::get, clock,
        ).map { it.entityId }
        assertEquals(
            listOf("sensor.date_only", "sensor.space_offset", "sensor.compact_offset", "sensor.no_offset"),
            cleanedMatches,
        )

        // Uppercase `H` and `D` fall through to minutes as in auto-entities `match.ts`.
        assertTrue(AutoEntitiesFilter.matchValue("> 2 H ago", "2026-12-03T11:55:00Z", clock))
        assertFalse(AutoEntitiesFilter.matchValue("> 2 h ago", "2026-12-03T11:55:00Z", clock))
        assertTrue(AutoEntitiesFilter.matchValue("> 2 D ago", "2026-12-03T11:55:00Z", clock))
        assertFalse(AutoEntitiesFilter.matchValue("> 2 d ago", "2026-12-03T11:55:00Z", clock))
    }

    @Test
    fun indexedAttributesMatchAndSortAndNotNullAndSlashJsonStringifyWork() {
        val st = store(
            EntityState("light.low", "on", mapOf("hs_color" to listOf(120, 20), "rgb_color" to listOf(10, 20, 100), "battery_level" to 80, "entity_picture" to "/api/camera_proxy/a")),
            EntityState("light.high", "on", mapOf("hs_color" to listOf(120, 65), "rgb_color" to listOf(10, 20, 40), "battery_level" to null, "entity_picture" to "/local/b.png")),
            EntityState("light.none", "on", mapOf("rgb_color" to listOf(10, 20, 200))),
        )
        // Indexed list attribute in filter.
        assertEquals(
            listOf("light.high"),
            ids("""{"filter":{"include":[{"attributes":{"hs_color:1":"> 30"}}]}}""", st),
        )
        // Indexed list attribute in sort.
        assertEquals(
            listOf("light.high", "light.low", "light.none"),
            ids("""{"filter":{"include":[{"domain":"light"}]},"sort":{"method":"attribute","attribute":"rgb_color:2","numeric":true}}""", st),
        )
        // `not` with an explicit null attribute matches entities whose attribute is non-null or missing.
        assertEquals(
            listOf("light.low", "light.none"),
            ids("""{"filter":{"include":[{"domain":"light","not":{"attributes":{"battery_level":null}}}]}}""", st),
        )
        // `$$` stringification must not escape `/` as `\/` (as Android's JSONObject.quote does).
        assertEquals(
            listOf("light.low"),
            ids("""{"filter":{"include":[{"attributes":{"entity_picture":"$$*/api/*"}}]}}""", st),
        )
    }

    @Test
    fun unsafeRegexesAndDynamicOptionsFallBackAndLongRegexInputsAreCapped() {
        val unsafeCases = listOf(
            """{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"state":"/^(a+)+$/"}]}}""",
            """{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"entity_id":"*(\\w+)+x"}]}}""",
            """{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"attributes":{"note":"/(a|aa)+$/"}}]}}""",
            """{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"not":{"state":"/(a+)+$/"}}]}}""",
            """{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"exclude":[{"or":[{"and":[{"name":"/(a*)*b/"}]}]}]}}""",
        )
        for (raw in unsafeCases) {
            assertTrue("expected HA frontend fallback for $raw", WebFallback.cardReason(LovelaceParser.parseCard(JSONObject(raw))) != null)
            // Custom inner card -> island fallback (CardCompat) instead of staying native.
            val customInner = JSONObject(raw).put("card", JSONObject().put("type", "custom:mushroom-entity-card"))
            val verdict = LovelaceParser.parseCard(customInner).compat
            assertFalse("expected island fallback for $customInner", verdict.isNative)
        }
        // Dynamic options (`this.entity_id` and `eval_js: true`) fall back to the web card / HA frontend (#3616).
        val dynamicCases = listOf(
            """{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"domain":"scene","options":{"tap_action":{"action":"call-service","service_data":{"entity_id":"this.entity_id"}}}}]}}""",
            """{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"domain":"light","options":{"eval_js":true,"name":"test"}}]}}""",
        )
        for (raw in dynamicCases) {
            assertTrue("expected HA frontend fallback for $raw", WebFallback.cardReason(LovelaceParser.parseCard(JSONObject(raw))) != null)
            val customInner = JSONObject(raw).put("card", JSONObject().put("type", "custom:mushroom-entity-card"))
            assertFalse("expected island fallback for $customInner", LovelaceParser.parseCard(customInner).compat.isNative)
        }
        // Safe regexes stay native.
        assertNull(
            WebFallback.cardReason(
                LovelaceParser.parseCard(
                    JSONObject("""{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"entity_id":"/^(light|switch)\\..+/","attributes":{"room":"*kitchen*"}}]}}"""),
                ),
            ),
        )
        // Input cap (4096 chars): long value does not match regex or glob.
        val longText = "a".repeat(AutoEntitiesFilter.MAX_REGEX_INPUT + 1)
        assertFalse(AutoEntitiesFilter.matchValue("/a+/", longText))
        assertFalse(AutoEntitiesFilter.matchValue("*a*", longText))
        assertTrue(AutoEntitiesFilter.matchValue("/a+/", "a".repeat(AutoEntitiesFilter.MAX_REGEX_INPUT)))
    }

    /** The rows are objects, and every card that lists ids draws them as it does plain ids. */
    @Test
    fun aMatchIsAnObjectEveryNativeCardReads() {
        val matches = listOf(AutoEntitiesFilter.Match("light.desk", null, null))
        for (type in listOf("entities", "glance", "history-graph", "statistics-graph", "logbook", "calendar", "toggle-group", "picture-glance", "map", "custom:bar-card", "custom:mini-graph-card")) {
            val card = JSONObject().put("type", type).put("image", "/local/a.png")
            val inner = AutoEntitiesFilter.innerCard(JSONObject().put("card", card), matches)
            val ids = dev.glassworks.engine.vitro.model.LovelaceParser.parseCard(JSONObject(card.toString()).put("entities", org.json.JSONArray(listOf("light.desk"))))
            assertEquals(type, dev.glassworks.engine.vitro.compat.WebFallback.matchedReason(ids), dev.glassworks.engine.vitro.compat.WebFallback.matchedReason(inner))
            assertEquals(type, ids.entities().map { it.entity }, inner.entities().map { it.entity })
        }
    }

    /** Both readings of a rule: the plain one, and the card's compiled one. */
    private fun both(raw: String, st: EntityStore): List<String> {
        val plain = ids(raw, st)
        val compiled = CompiledAutoEntities(JSONObject(raw)).evaluateIncremental(st, null, false, now = { 0L }).orEmpty().map { it.entityId }
        assertEquals("the card finds the same", plain, compiled)
        return plain
    }

    @Test
    fun anIntegrationIsTheEntitysPlatformInTheRegistry() {
        val st = store(
            EntityState("light.a", "on", emptyMap()),
            EntityState("sensor.b", "1", emptyMap()),
            EntityState("sensor.c", "2", emptyMap()),
            EntityState("sensor.unregistered", "3", emptyMap()),
        )
        val hue = """{"filter":{"include":[{"integration":"hue"}]}}"""
        val notHue = """{"filter":{"include":[{"not":{"integration":"hue"}}]}}"""
        try {
            assertEquals("nothing before the registry is in", emptyList<String>(), both(hue, st))
            HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"light.a","pl":"hue"},{"ei":"sensor.b","pl":"esphome"},{"ei":"sensor.c","pl":"hue"}]}"""))
            assertEquals(listOf("light.a", "sensor.c"), both(hue, st))
            assertEquals(listOf("sensor.c"), both("""{"filter":{"include":[{"integration":"hue","domain":"sensor"}]}}""", st))
            // `if (!ent) return false`: one that isn't in the registry has no integration, so `not` takes it.
            assertEquals(listOf("sensor.b", "sensor.unregistered"), both(notHue, st))
            assertEquals(listOf("sensor.b", "sensor.unregistered"), both("""{"filter":{"include":[{"entity_id":"*"}],"exclude":[{"integration":"hue"}]}}""", st))
        } finally {
            HaDisplay.reset()
        }
    }

    @Test
    fun aRuleAutoEntitiesDoesntKnowIsRefusedInAnEntryAndNeverMatchesDeeper() {
        fun error(filter: String) = HaConfigErrors.of("custom:auto-entities", JSONObject("""{"filter":$filter}"""))
        assertEquals("Unknown rule \"entity\" in exclude filter 1", error("""{"include":[{"domain":"light"}],"exclude":[{"state":"off"},{"entity":"light.a"}]}"""))
        assertEquals("include comes first", "Unknown rule \"entity\" in include filter 0", error("""{"include":[{"domain":"light","entity":"light.a"}],"exclude":[{"entity":"light.b"}]}"""))
        assertEquals("Unknown rule \"entity 2\" in include filter 0", error("""{"include":[{"entity 2":"light.a"}]}"""))
        // A rule it knows, drawn here or not, a second one of a kind, a row, and one deeper in are all fine.
        assertNull(error("""{"include":[{"area":"kitchen"},{"state 1":"> 1","state 2":"< 5"},{"type":"section","entity":"x"},{"or":[{"entity":"light.a"}]}]}"""))

        val st = store(EntityState("light.a", "on", emptyMap()), EntityState("light.b", "on", emptyMap()))
        assertEquals("its `not` is everything", listOf("light.a", "light.b"), both("""{"filter":{"include":[{"not":{"entity":"light.a"}}]}}""", st))
        assertEquals(listOf("light.b"), both("""{"filter":{"include":[{"or":[{"entity":"light.a"},{"entity_id":"light.b"}]}]}}""", st))
        assertEquals("nor with one it knows", emptyList<String>(), both("""{"filter":{"include":[{"or":[{"domain":"light","entity":"light.a"}]}]}}""", st))
    }

    @Test
    fun aWordAsTheSortSortsNothing() {
        val st = store(
            EntityState("light.a", "on", mapOf("friendly_name" to "Zoo")),
            EntityState("light.b", "on", mapOf("friendly_name" to "Attic")),
        )
        assertEquals(listOf("light.a", "light.b"), both("""{"filter":{"include":[{"domain":"light","sort":"name"}]},"sort":"name"}""", st))
        assertEquals(listOf("light.b", "light.a"), both("""{"filter":{"include":[{"domain":"light"}]},"sort":{"method":"name"}}""", st))
    }
}
