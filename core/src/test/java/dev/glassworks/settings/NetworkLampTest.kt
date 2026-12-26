/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.platform.WifiLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Network page's lamp (#4449): the signal in a word, and no word Android didn't give a reason for. */
class NetworkLampTest {
    private fun wifi(rssi: Int?, name: String? = "Example Wi-Fi") = NetworkLamp.say(wired = false, link = WifiLink(name, rssi, null, "192.0.2.40"), up = true)

    @Test fun theSignalIsAWordAndTheLampAsHigh() {
        assertEquals(LampSays.Said("Example Wi-Fi · −52 dBm", "Strong", 0.9f), wifi(-52))
        assertEquals(listOf("Strong", "Good", "Good", "Weak"), listOf(-60, -61, -72, -73).map { wifi(it).word })
        assertTrue(wifi(-52).level > wifi(-65).level && wifi(-65).level > wifi(-85).level)
        assertEquals("the lamp stands still while the signal only wavers", wifi(-52).level, wifi(-55).level, 0f)
    }

    @Test fun whatAndroidHidesIsLeftOut() {
        assertEquals("−52 dBm", wifi(-52, name = null).label)
        assertEquals(LampSays.Said("Example Wi-Fi", "Connected"), wifi(null))
        assertEquals("on a network that says nothing about itself", LampSays.Said("", "Connected"), NetworkLamp.say(wired = false, link = null, up = true))
    }

    @Test fun underAVpnTheCableCounts() {
        val cable = NetworkLamp.Link(cable = true)
        val wifi = NetworkLamp.Link(wifi = true)
        val vpn = NetworkLamp.Link(vpn = true)
        fun wired(active: NetworkLamp.Link, vararg all: NetworkLamp.Link) = NetworkLamp.wired(active) { all.toList() }
        assertTrue(wired(cable, cable, wifi))
        assertFalse("both up, the traffic over Wi-Fi", wired(wifi, cable, wifi))
        assertTrue("a VPN that says nothing", wired(vpn, vpn, cable))
        assertTrue("a VPN that says so", wired(vpn.copy(cable = true)))
        assertFalse("a VPN over Wi-Fi", wired(vpn, vpn, wifi) || wired(vpn.copy(wifi = true), vpn, wifi, cable))
    }

    @Test fun aCableIsFullAndNoNetworkIsOut() {
        assertEquals("also with Wi-Fi beside it", LampSays.Said("Wired", "Connected"), NetworkLamp.say(wired = true, link = WifiLink("Example Wi-Fi", -80, null, null), up = true))
        val none = NetworkLamp.say(wired = false, link = null, up = false)
        assertEquals("Not connected", none.word)
        assertFalse(none.lit)
    }
}
