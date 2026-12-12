/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.model.StrategyPanels
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shared shell for the native Home summary panels ([StrategyPanels]). */
class StrategyPanelsTest {
    @Test fun onlyAPanelsOwnConfigAtItsPathIsThePanel() {
        assertEquals("light", StrategyPanels.of(StrategyPanels.config("light"), "light"))
        assertEquals("climate", StrategyPanels.of(StrategyPanels.config("climate"), "climate"))
        // A dashboard of the user's own that happens to use a strategy isn't the panel, nor a panel's config elsewhere.
        assertNull(StrategyPanels.of(StrategyPanels.config("light"), "lights"))
        assertNull(StrategyPanels.of(StrategyPanels.config("light"), "climate"))
        assertNull(StrategyPanels.of(StrategyPanels.config("climate"), "light"))
        assertNull(StrategyPanels.of(StrategyPanels.config("light"), null))
        assertNull(StrategyPanels.of(JSONObject().put("views", JSONArray()), "climate"))
        assertNull(StrategyPanels.of(StrategyPanels.config("climate").also { it.getJSONArray("views").put(JSONObject()) }, "climate"))
        assertEquals("security", StrategyPanels.of(StrategyPanels.config("security"), "security"))
        assertEquals("maintenance", StrategyPanels.of(StrategyPanels.config("maintenance"), "maintenance"))
        // Not a summary's panel Vitro draws (yet): no panel.
        assertNull(StrategyPanels.of(StrategyPanels.config("energy"), "energy"))
    }

    @Test fun withoutHistoryBackAPanelIsHAsToDraw() {
        // HA's header holds the sidebar's menu button there, which Vitro doesn't draw.
        for (p in listOf("light", "climate", "security", "maintenance")) {
            assertTrue(StrategyPanels.webOnly("http://192.0.2.10:8123/$p"))
            assertTrue(StrategyPanels.webOnly("http://192.0.2.10:8123/$p?historyBackish=1"))
            assertFalse(StrategyPanels.webOnly("http://192.0.2.10:8123/$p?historyBack=1"))
            assertFalse(StrategyPanels.webOnly("http://192.0.2.10:8123/$p?a=b&historyBack"))
            // Other dashboards aren't the panel's.
            assertFalse(StrategyPanels.webOnly("http://192.0.2.10:8123/lovelace/$p"))
            assertFalse(StrategyPanels.webOnly("http://192.0.2.10:8123/${p}s"))
        }
        assertFalse(StrategyPanels.webOnly("http://192.0.2.10:8123/energy"))
    }

    @Test fun aPanelHaDoesntListIsHAsToAnswer() {
        val listed = mapOf("light" to "light", "climate" to "climate")
        assertFalse(StrategyPanels.unlisted("climate", listed))
        assertTrue(StrategyPanels.unlisted("climate", mapOf("light" to "light")))
        // Listed at its path, but as another component: not the panel.
        assertTrue(StrategyPanels.unlisted("climate", mapOf("climate" to "lovelace")))
        assertTrue(StrategyPanels.unlisted("light", null))
        assertFalse(StrategyPanels.unlisted("lovelace", null))
    }
}
