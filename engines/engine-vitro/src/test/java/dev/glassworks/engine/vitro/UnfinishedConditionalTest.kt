/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.HaConfigErrors
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** What a conditional card or row with conditions HA refuses is ([ConditionsError]), and which conditions go to HA's own page. */
class UnfinishedConditionalTest {
    private fun card(conditions: String) = LovelaceParser.parseCard(JSONObject("""{"type": "conditional", "conditions": $conditions, "card": {"type": "tile", "entity": "light.a"}}"""))

    @Test fun aConditionalCardWithAnUnfinishedConditionIsAnErrorCard() {
        for ((conditions, error) in listOf(
            """[{"entity": "light.a", "state": "on"}]""" to null,
            """[]""" to null,
            """[{"condition": "state", "entity": "light.a"}]""" to "Conditions are invalid",
            """[{"entity": "light.a", "state": "on"}, {"condition": "user"}]""" to "Conditions are invalid",
            """[{"condition": "time", "after": "25:00"}]""" to "Conditions are invalid",
            // What's in a group isn't looked at.
            """[{"condition": "not", "conditions": [{"condition": "state", "entity": "light.a"}]}]""" to null,
            """[{"entity": "light.a", "state": "on"}, null]""" to "right-hand side of 'in' should be an object, got null",
            "null" to "No conditions configured",
            """{"entity": "light.a", "state": "on"}""" to "Conditions need to be an array",
        )) assertEquals(conditions, error, HaConfigErrors.of(card(conditions)))
        // A card's own `visibility` isn't checked: it stays hidden, as in HA.
        assertEquals(null, HaConfigErrors.of(LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.a", "visibility": [{"condition": "user"}]}"""))))
    }

    @Test fun soIsARow() {
        val row = EntityRowConfig.parse(JSONObject("""{"type": "conditional", "conditions": [{"condition": "state", "entity": "light.a"}], "row": {"entity": "light.a"}}"""))
        assertEquals("Conditions are invalid", row?.name)
    }

    /** A registry ID of digits alone, or with an `e` among them, reads as a number, and is none (#4122). */
    @Test fun aRegistryIdThatReadsAsANumberIsStillOne() {
        fun native(entity: String) = NativeOptions.cardReasons("tile", JSONObject("{\"type\": \"tile\", \"entity\": \"light.a\", \"visibility\": [{\"condition\": \"state\", \"entity\": $entity, \"state\": \"on\"}]}")).isEmpty()
        for (id in listOf("12345678901234567890123456789012", "123456789012345678901234567890e1")) {
            assertEquals(false, native("\"$id\""))
            assertEquals("in a list", false, native("[\"light.a\", \"$id\"]"))
        }
        assertEquals("a number itself is no ID", listOf(true, true), listOf(native("42"), native("[\"light.a\", 42]")))
    }

    /** Only HA can look an entity up by its registry ID (#4122): its own page draws the card. */
    @Test fun aConditionThatNamesItsEntityByRegistryIdGoesToHomeAssistantsPage() {
        val id = "0123456789abcdef0123456789abcdef"
        fun native(condition: String) = NativeOptions.cardReasons("tile", JSONObject().put("type", "tile").put("entity", "light.a").put("visibility", JSONArray("[$condition]"))).isEmpty()
        for (own in listOf(""""entity": "light.a"""", """"entity": null""", """"entity": ["light.a", "light.b"]""", """"entity": "light.a, light.b"""", """"entity_id": "light.a"""", """"entity": "light.${id}x"""", """"entity": "light.$id"""")) {
            assertEquals(own, true, native("""{"condition": "state", $own, "state": "on"}"""))
            assertEquals(own, true, native("""{"condition": "numeric_state", $own, "above": 1}"""))
        }
        for (named in listOf(""""entity": "$id"""", """"entity_id": "$id"""", """"entity": "light.a, $id"""", """"entity": "$id,light.a"""", """"entity": ["light.a", "$id"]""")) {
            assertEquals(named, false, native("""{"condition": "state", $named, "state": "on"}"""))
            assertEquals(named, false, native("""{"condition": "not", "conditions": [{"condition": "numeric_state", $named, "above": 1}]}"""))
        }
    }
}
