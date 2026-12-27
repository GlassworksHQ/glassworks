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

    @Test fun oneThatHomeAssistantMakesItselfHasNone() {
        assertNull(of("""{"strategy":{"type":"original-states"}}"""))
        assertNull(of("""{"views":[{"strategy":{"type":"area"}}]}"""))
        assertNull(of("""{"views":[]}"""))
    }
}
