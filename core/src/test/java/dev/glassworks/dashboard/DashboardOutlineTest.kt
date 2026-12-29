/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package dev.glassworks.dashboard

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Setup's picture of a dashboard follows what its opening view has. */
@RunWith(RobolectricTestRunner::class)
class DashboardOutlineTest {
    private fun of(json: String) = DashboardOutline.of(JSONObject(json))

    @Test fun eachSectionIsAColumnAndSmallTilesShareARow() = assertEquals(
        listOf("2og", "d", "pe"),
        of("""{"views":[{"type":"sections","sections":[
            {"cards":[{"type":"heading"},{"type":"tile"},{"type":"custom:mushroom-light-card"},{"type":"button"},{"type":"custom:mini-graph-card"}]},
            {"cards":[{"type":"thermostat"}]},{"cards":[{"type":"picture-entity"},{"type":"entities"}]},{"cards":[]}]}]}"""))

    @Test fun masonryFillsTheShortestColumn() = assertEquals(
        listOf("wm", "go", "o2"),
        of("""{"views":[{"subview":true,"cards":[{"type":"map"}]},{"cards":[{"type":"weather-forecast"},{"type":"history-graph"},{"type":"tile"},
            {"type":"horizontal-stack","cards":[{"type":"button"},{"type":"button"}]},{"type":"media-control"},{"type":"conditional","card":{"type":"tile"}}]}]}"""))

    @Test fun aHiddenViewIsNeverTheOpeningSketch() {
        val config = JSONObject("""{"views":[
            {"visible":false,"cards":[{"type":"picture"}]},
            {"visible":[{"user":"first"}],"cards":[{"type":"thermostat"}]},
            {"visible":[{"user":"second"}],"cards":[{"type":"history-graph"}]}]}""")
        assertNull(DashboardOutline.of(config))
        assertNull(DashboardOutline.of(config, "other"))
        assertEquals(listOf("d"), DashboardOutline.of(config, "first"))
        assertEquals(listOf("g"), DashboardOutline.of(config, "second"))
        assertEquals(listOf("o"), of("""{"views":[{"visible":true,"cards":[{"type":"tile"}]}]}"""))
    }

    @Test fun deepStacksAndLongColumnsHaveFiniteWorkAndOutput() {
        val cards = List(300) { """{"type":"tile"}""" }.joinToString(",")
        assertEquals(List(3) { "oooooo" }, of("""{"views":[{"cards":[$cards]}]}"""))
        var card = JSONObject().put("type", "tile")
        repeat(200) { card = JSONObject().put("type", "conditional").put("card", card) }
        val view = JSONObject().put("cards", org.json.JSONArray().put(card))
        assertNull(DashboardOutline.of(JSONObject().put("views", org.json.JSONArray().put(view))))
        assertNull(of("""{"views":[{"cards":[]}]}"""))
    }

    @Test fun oneThatHomeAssistantMakesItselfHasNone() {
        assertNull(of("""{"strategy":{"type":"original-states"}}"""))
        assertNull(of("""{"views":[{"strategy":{"type":"area"}}]}"""))
        assertNull(of("""{"views":[]}"""))
    }
}
