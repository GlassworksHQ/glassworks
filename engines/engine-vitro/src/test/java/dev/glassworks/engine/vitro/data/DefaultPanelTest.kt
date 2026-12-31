/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which panel Home Assistant's root opens, by its frontend's own rule ([DefaultPanel], `src/data/panel.ts`). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DefaultPanelTest {
    private fun panels(overview: Boolean = false, vararg paths: String): HaPanels {
        val result = JSONObject().put("lovelace", JSONObject().put("component_name", "lovelace").put("config", if (overview) JSONObject() else JSONObject.NULL))
        for (path in paths) result.put(path, JSONObject().put("component_name", if ('-' in path) "lovelace" else path))
        return HaPanels.parse(JSONObject().put("success", true).put("result", result))!!
    }

    @Test fun theUsersDefaultComesBeforeTheSystemsAndTheBrowsers() {
        assertEquals("dashboard-mine", DefaultPanel.chosen("dashboard-mine", "dashboard-all") { "\"map\"" })
        assertEquals("dashboard-all", DefaultPanel.chosen(null, "dashboard-all") { "\"map\"" })
        assertEquals("dashboard-all", DefaultPanel.chosen("", "dashboard-all") { null })
        assertEquals("the browser keeps it as JSON", "map", DefaultPanel.chosen(null, null) { "\"map\"" })
        assertEquals("home", DefaultPanel.chosen(null, "") { "" })
        assertEquals("home", DefaultPanel.chosen(null, null) { null })
    }

    @Test fun aDefaultOfOnlySlashesIsNoChoiceEvenIfAnnouncedAsAPanel() {
        for (root in listOf("/", "///")) {
            assertEquals("dashboard-all", DefaultPanel.chosen(root, "dashboard-all") { null })
            assertEquals("map", DefaultPanel.chosen(null, root) { "map" })
            assertEquals("home", DefaultPanel.chosen(null, null) { root })
            assertEquals("home", DefaultPanel.resolve(root, panels(false, "home", root), running = true).path)
        }
    }

    @Test fun itMayBeAnyPanelTheUserHas() {
        val panels = panels(overview = false, "home", "energy", "map", "my-panel", "dashboard-wall")
        for (path in listOf("home", "energy", "map", "my-panel", "dashboard-wall")) {
            assertEquals(DefaultPanel.Answer(path, settled = true), DefaultPanel.resolve(path, panels, running = false))
        }
    }

    @Test fun aPanelTheUserDoesNotHaveIsHome() {
        val panels = panels(overview = false, "home", "dashboard-wall")
        assertEquals("deleted, or for administrators only", DefaultPanel.Answer("home", settled = true, gone = true), DefaultPanel.resolve("dashboard-gone", panels, running = true))
        assertEquals("it may still come", DefaultPanel.Answer("home", settled = false, gone = true), DefaultPanel.resolve("dashboard-gone", panels, running = false))
    }

    @Test fun overviewWithoutADashboardOfItsOwnIsHome() {
        assertEquals("home", DefaultPanel.resolve("lovelace", panels(overview = false, "home"), running = true).path)
        assertEquals("lovelace", DefaultPanel.resolve("lovelace", panels(overview = true, "home"), running = true).path)
    }

    @Test fun overviewIsLeftWhenThereIsNoHomeOrNoAnswer() {
        assertEquals("lovelace", DefaultPanel.resolve("home", panels(overview = false, "map"), running = true).path)
        assertEquals(DefaultPanel.Answer("lovelace", settled = false, gone = true), DefaultPanel.resolve("dashboard-wall", null, running = true))
    }
}
