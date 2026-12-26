/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import org.junit.Assert.assertEquals
import org.junit.Test

/** Aqara's WLAN page makes an S1 Plus forget its saved networks as it opens (2026-12-25): the app doesn't lead there. */
class WifiSettingsWayTest {
    private fun s1(before: Boolean, online: Boolean) = WifiSettingsWay.of(forgets = true, onlineBefore = before, online = online)

    @Test fun aPanelThatHasANetworkIsNeverSentToSettingsThatForgetIt() {
        assertEquals("offline for a while: its network may come back", WifiSettingsWay.SEND, s1(before = true, online = false))
        assertEquals(WifiSettingsWay.MENU, s1(before = true, online = true))
        assertEquals(WifiSettingsWay.MENU, s1(before = false, online = true))
    }

    @Test fun aNewPanelHasNothingToLose() = assertEquals(WifiSettingsWay.DEVICE, s1(before = false, online = false))

    @Test fun elsewhereItIsAndroidsSettings() {
        for (before in listOf(false, true)) for (online in listOf(false, true))
            assertEquals(WifiSettingsWay.DEVICE, WifiSettingsWay.of(forgets = false, onlineBefore = before, online = online))
    }
}
