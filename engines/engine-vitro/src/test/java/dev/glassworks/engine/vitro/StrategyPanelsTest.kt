/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.ShownStrategyPanel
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
    @Test fun onlyNotRunningWaitsForAnUnlistedPanel() {
        for (state in listOf("NOT_RUNNING", "STARTING", "RUNNING", "STOPPING", "FINAL_WRITE")) {
            val panel = ShownStrategyPanel()
            val config = JSONObject().put("state", state)
            val waiting = state == "NOT_RUNNING"
            assertEquals(state, if (waiting) "starting" else HaDashboardClient.CONFIG_NOT_FOUND,
                panel.unlistedError("light", config, true))
            panel.delivered("light")
            assertEquals(state, if (waiting) null else HaDashboardClient.CONFIG_NOT_FOUND,
                panel.unlistedError("light", config, true))
            assertEquals(state, waiting, panel.takeWait("light", panelsKnown = true, coreKnown = true))
        }
    }

    /** Another user, or a page handed to Home Assistant's: what the old page waited for brings nothing. */
    @Test fun aPageThatIsGoneWaitsForNothing() {
        for ((what, gone) in listOf<Pair<String, ShownStrategyPanel.() -> Unit>>("another user" to { clear() }, "failed" to { failed("light") })) {
            val panel = ShownStrategyPanel()
            panel.delivered("light")
            assertNull(panel.unlistedError("light", JSONObject().put("state", "NOT_RUNNING"), true))
            panel.gone()
            assertFalse(what, panel.takeWait("light", panelsKnown = true, coreKnown = true))
        }
    }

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
        assertEquals("energy", StrategyPanels.of(StrategyPanels.config("energy"), "energy"))
    }

    @Test fun bareAndHistoryBackPanelsAreNativeExceptOlderEnergy() {
        for (p in listOf("light", "climate", "security", "maintenance")) {
            assertFalse(StrategyPanels.webOnly("http://192.0.2.10:8123/$p"))
            assertFalse(StrategyPanels.webOnly("http://192.0.2.10:8123/$p?historyBackish=1"))
            assertFalse(StrategyPanels.webOnly("http://192.0.2.10:8123/$p?historyBack=1"))
            assertFalse(StrategyPanels.webOnly("http://192.0.2.10:8123/$p?a=b&historyBack"))
            assertFalse(StrategyPanels.historyBack("http://192.0.2.10:8123/$p"))
            assertFalse(StrategyPanels.historyBack("http://192.0.2.10:8123/$p?historyBackish=1"))
            assertTrue(StrategyPanels.historyBack("http://192.0.2.10:8123/$p?historyBack=1"))
            assertTrue(StrategyPanels.historyBack("http://192.0.2.10:8123/$p?a=b&historyBack"))
            // Other dashboards aren't the panel's.
            assertFalse(StrategyPanels.webOnly("http://192.0.2.10:8123/lovelace/$p"))
            assertFalse(StrategyPanels.webOnly("http://192.0.2.10:8123/${p}s"))
        }
        val supported = JSONObject("""{"version":"2026.12.2","components":["energy"]}""")
        val older = JSONObject("""{"version":"2026.11.3","components":["energy"]}""")
        val url = "http://192.0.2.10:8123/energy"
        assertFalse(StrategyPanels.webOnly(url, supported))
        assertFalse(StrategyPanels.webOnly("$url?historyBackish=1", supported))
        assertFalse(StrategyPanels.webOnly("$url/electricity", supported))
        assertFalse(StrategyPanels.webOnly("$url?historyBack=1&backPath=/home", supported))
        assertFalse(StrategyPanels.webOnly("$url/electricity?a=b&historyBack", supported))
        assertTrue(StrategyPanels.webOnly(url, older))
        assertTrue(StrategyPanels.webOnly("$url?historyBack=1&backPath=/home", older))
        // Cold start before get_config arrives stays native until config confirms the release.
        assertFalse(StrategyPanels.webOnly(url, null))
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
