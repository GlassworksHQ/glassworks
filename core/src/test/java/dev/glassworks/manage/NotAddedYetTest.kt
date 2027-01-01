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
    private fun health(connected: Boolean, seen: Boolean) = PanelHealth(PanelStatus("Glassworks Panel", "Android", "1.3", 0L, null,
        listOf(AppManage.haTile("http://homeassistant.local:8123", connected, seen, signInMissing = false)), emptyList(), emptyList(), emptyList()))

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
