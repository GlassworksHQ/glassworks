/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Overview's headline before the panel is in Home Assistant, and its Engine and log words. */
class NotAddedYetTest {
    private fun status(connected: Boolean, seen: Boolean, skipped: Boolean = false, base: String? = "http://homeassistant.local:8123") = PanelStatus("Glassworks Panel", "Android", "1.3", 0L, base,
        listOf(AppManage.haTile(base, connected, seen, signInMissing = false, skipped = skipped)), emptyList(), emptyList(), emptyList())
    private fun health(connected: Boolean, seen: Boolean, skipped: Boolean = false) = PanelHealth(status(connected, seen, skipped))

    /** Skipped in setup, it's a choice: only Home Assistant's own line says it isn't there. */
    @Test fun skippedInSetupIsNothingLeftToDo() {
        val skipped = health(connected = false, seen = false, skipped = true)
        assertEquals("Everything's working", skipped.headline)
        assertTrue(skipped.allFine)
        assertEquals(null, skipped.toAdd)
        assertEquals("Not added yet", status(connected = false, seen = false, skipped = true).tiles.single().value)
        assertEquals("added later and lost, it's a problem like any other", "Reconnecting to Home Assistant", health(connected = false, seen = true, skipped = true).headline)
    }

    @Test fun itSaysWhereItsAdded() {
        val add = health(connected = false, seen = false).toAdd!!
        assertEquals("Home Assistant · Not added yet", add.title)
        assertEquals("Home Assistant › Settings › Devices & services › Add, next to Glassworks Panel", add.detail)
        fun page(s: PanelStatus) = ManageOverview(s, null, ManageOverview.Screen.DRAWN, "csrf").html("", "", "") { _, _ -> "" }
        val page = page(status(connected = false, seen = false))
        assertTrue(page, "href=\"http://homeassistant.local:8123/config/integrations/dashboard\">Open Home Assistant<" in page)
        assertFalse("no address, no link", "integrations/dashboard" in page(status(connected = false, seen = false, base = null)))
        for (s in listOf(status(connected = true, seen = true), status(connected = false, seen = false, skipped = true))) assertFalse("integrations/dashboard" in page(s))
    }

    @Test fun theHeadlineSaysWhatIsMissing() {
        val new = health(connected = false, seen = false)
        assertEquals("Add it to Home Assistant", new.headline)
        assertTrue("nothing is wrong", new.fine)
        assertFalse("but it isn't all done", new.allFine)
        assertEquals("Everything's working", health(connected = true, seen = true).headline)
        assertTrue(health(connected = true, seen = true).allFine)
    }

    @Test fun anEngineBeforeItsFirstVersionGoesByItsName() {
        assertEquals("Vitro", AppManage.engineTile("Vitro 0.0.1 (experimental)").value)
        assertEquals("GeckoView 159", AppManage.engineTile("GeckoView 159.0").value)
    }
}
