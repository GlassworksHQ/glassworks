/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StringBooleanTest {
    @Test fun tileLikeCardsUseTheSameVerticalFlagInMasonryAndSections() {
        for (type in listOf("home-summary", "shortcut", "alert", "toggle-group", "updates", "repairs", "discovered-devices", "area")) {
            fun card(value: Any) = LovelaceParser.parseCard(JSONObject().put("type", type).put("vertical", value)
                .put("entity", "binary_sensor.door").put("display_type", "compact"))
            for ((value, vertical) in listOf("true" to true, "" to false, 0 to false)) {
                fun weight(flag: Any) = HaCardSize.of(card(flag))
                assertEquals(type, weight(vertical), weight(value), 0.0)
                assertEquals(type, HaGridSize.of(card(vertical)), HaGridSize.of(card(value)))
            }
        }
    }

    @Test fun panelAndSubviewHandleExplicitTrueAndEmptyStrings() {
        val view = LovelaceParser.parseView(0, JSONObject("""{"panel":"true","subview":"true","cards":[]}"""))
        assertEquals("panel", view.type)
        assertTrue(view.subview)
        assertEquals("masonry", LovelaceParser.parseView(0, JSONObject("""{"panel":"","cards":[]}""")).type)
    }

    @Test fun anEmptyDisplayFlagOverridesTheBadgeDefault() {
        fun state(value: String): String? {
            val view = LovelaceParser.parseView(0, JSONObject("""{"badges":[{"type":"entity","entity":"sensor.room","show_state":"$value"}]}"""))
            return VitroView.badgeLines(view.badges.single(), null).second
        }
        assertEquals("…", state("true"))
        assertEquals(null, state(""))
    }
}
