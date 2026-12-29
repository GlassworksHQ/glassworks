/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.MoreInfoRows
import dev.glassworks.engine.vitro.cards.MoreInfoRows.About
import dev.glassworks.engine.vitro.cards.MoreInfoRows.Row
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Who gets which of More Info's header actions (#2473), against `ha-more-info-dialog.ts` of 2026.10, 2026.11 and 2026.12. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoRowsTest {
    @After fun forget() = HaDisplay.applyDevices(JSONArray())

    private fun rows(about: About, admin: Boolean = true, hidden: Boolean = false) = MoreInfoRows.of(about, admin, hidden)

    @Test fun anAdministratorHasHomeAssistantsRowsWhereItsSidebarIs() {
        val last = listOf(Row.RELATED, Row.DETAILS)
        fun all(about: About) = rows(about).also { assertTrue("the gear", it.settings) }.groups
        assertEquals(listOf(listOf(Row.ADD_TO), last), all(About("sensor")))
        assertEquals(listOf(listOf(Row.SNAPSHOT), listOf(Row.ADD_TO), listOf(Row.DEVICE) + last), all(About("camera", device = true)))
        assertEquals(listOf(listOf(Row.ADD_TO), listOf(Row.EDIT_FAVORITES), listOf(Row.DEVICE) + last), all(About("light", favorites = true, device = true)))
        assertEquals(listOf(listOf(Row.ADD_TO), listOf(Row.SERVICE) + last), all(About("weather", device = true, service = true)))
        assertEquals(listOf(listOf(Row.ADD_TO), listOf(Row.EDIT) + last), all(About("automation", edit = "/config/automation/edit/1")))
    }

    /** As a panel is by default: nothing that leads into Home Assistant's settings. */
    @Test fun withoutASidebarNothingLeadsIntoTheSettings() {
        val everything = { domain: String -> About(domain, favorites = true, device = true, edit = "/config/x") }
        for (domain in listOf("light", "camera", "automation", "sensor")) {
            val r = rows(everything(domain), hidden = true)
            assertFalse(r.settings)
            assertEquals(domain, listOfNotNull(Row.SNAPSHOT.takeIf { domain == "camera" }, Row.DETAILS), r.groups.flatten())
        }
    }

    @Test fun directionsFollowTheSnapshotForBothAdminsAndMembers() {
        val camera = About("camera", directions = true)
        val first = listOf(Row.SNAPSHOT, Row.DIRECTIONS)
        assertEquals(first, rows(camera).groups.first())
        assertEquals(listOf(first), rows(camera, admin = false).groups)
        assertEquals(listOf(first, listOf(Row.DETAILS)), rows(camera, hidden = true).groups)
    }

    @Test fun anybodyElseHasOnlyACamerasSnapshot() {
        for (hidden in listOf(false, true)) for (domain in listOf("light", "camera", "script")) {
            val r = rows(About(domain, favorites = true, device = true, edit = "/config/x"), admin = false, hidden = hidden)
            assertFalse(r.settings)
            assertEquals(domain, listOfNotNull(Row.SNAPSHOT.takeIf { domain == "camera" }), r.groups.flatten())
        }
    }

    @Test fun onlyWhatHasAPageOfItsOwnCanBeEdited() {
        fun path(id: String, uniqueId: String? = null, vararg attributes: Pair<String, Any?>) = MoreInfoRows.editPath(EntityState(id, "on", attributes.toMap()), uniqueId)
        assertEquals("/config/automation/edit/1700000000000", path("automation.night", null, "id" to "1700000000000"))
        assertEquals("/config/scene/edit/a%20b%2Fc", path("scene.film", null, "id" to "a b/c"))
        assertNull("written in YAML without an id", path("automation.night", "x"))
        assertNull(path("scene.film", null, "id" to ""))
        assertEquals("/config/script/edit/goodnight", path("script.sleep", "goodnight", "id" to "other"))
        assertNull("not known yet, or not in the registry", path("script.sleep", null, "id" to "other"))
        assertEquals("/config/person/edit/ana", path("person.ana", null, "id" to "ana", "editable" to true))
        assertEquals("/config/person/edit/ana", path("person.ana", null, "id" to "ana"))
        assertNull("one from YAML", path("person.ana", null, "id" to "ana", "editable" to false))
        assertNull(path("person.ana", null, "id" to "ana", "editable" to "false"))
        assertNull("a helper's page isn't here", path("input_boolean.guests", "guests", "id" to "guests"))
        assertNull(path("light.desk", "desk", "id" to "desk"))
    }

    @Test fun aServiceIsToldFromADevice() {
        HaDisplay.applyDevices(JSONArray().put(JSONObject().put("id", "met").put("name", "Forecast").put("entry_type", "service"))
            .put(JSONObject().put("id", "lamp").put("name", "Lamp").put("entry_type", JSONObject.NULL)).put(JSONObject().put("id", "bare")))
        assertEquals(setOf("met"), HaDisplay.deviceRegistry.services)
    }
}
