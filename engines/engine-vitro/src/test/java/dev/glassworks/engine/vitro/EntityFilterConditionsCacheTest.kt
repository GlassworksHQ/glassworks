/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.EntityFilterConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The entity-filter card's settled card (its masonry size, [EntityFilterConfig.settledCard]) runs again whenever a
 * state it reads changes. Each entity's aimed conditions are parsed once per config, as the entities card's own row
 * filter does, and still evaluated against the states of each run (#1658).
 */
class EntityFilterConditionsCacheTest {
    private val config = """{"type": "entity-filter", "entities": ["light.a", "light.b"],
        "conditions": [{"condition": "state", "state": "on"}]}"""

    private fun shown(card: dev.glassworks.engine.vitro.model.CardConfig): List<String> {
        val list = card.raw.optJSONArray("entities") ?: return emptyList()
        return (0 until list.length()).map { list.optJSONObject(it)?.optString("entity") ?: list.optString(it) }
    }

    @Test fun eachEntitysConditionsAreParsedOncePerConfigAndEvaluatedEachRun() {
        val outer = LovelaceParser.parseCard(JSONObject(config))
        val states = mutableMapOf(
            "light.a" to EntityState("light.a", "on", emptyMap()),
            "light.b" to EntityState("light.b", "off", emptyMap()),
        )
        val before = EntityFilterConfig.conditionParsesForTests
        assertEquals(listOf("light.a"), shown(EntityFilterConfig.settledCard(outer, january = false) { states[it] }))
        assertEquals("one parse per entity", 2, EntityFilterConfig.conditionParsesForTests - before)
        // A state changes: the next run sees it, with the conditions it already has.
        states["light.b"] = EntityState("light.b", "on", emptyMap())
        assertEquals(listOf("light.a", "light.b"), shown(EntityFilterConfig.settledCard(outer, january = false) { states[it] }))
        assertEquals("no parse on a later run", 2, EntityFilterConfig.conditionParsesForTests - before)
        // Another config (an equal one too) has its own: nothing carries across cards.
        val other = LovelaceParser.parseCard(JSONObject(config.replace("\"on\"", "\"off\"")))
        assertEquals(emptyList<String>(), shown(EntityFilterConfig.settledCard(other, january = false) { states[it] }))
        assertEquals(4, EntityFilterConfig.conditionParsesForTests - before)
    }
}
