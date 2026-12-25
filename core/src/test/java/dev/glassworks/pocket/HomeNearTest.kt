/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import dev.glassworks.discovery.HaService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which home the phone is at, and how long what someone chose counts. */
class HomeNearTest {
    private fun home(id: String, vararg networks: String, haId: String? = null) = Home(id, addresses = listOf(HomeAddress("http://homeassistant.local:8123", "manual")), networks = networks.toList(), haId = haId)
    private fun wifi(look: String?, which: Long = 1) = HomeNetwork(any = true, local = true, look = look, which = which)
    private val mobile = HomeNetwork(any = true, which = 9)
    private val minute = 60_000L

    @Test fun theHomeWhoseNetworkThisIs() {
        val homes = listOf(home("a", "one"), home("b", "two", "both"), home("c", "both"))
        assertEquals("a", HomeNear.at(homes, wifi("one"))?.id)
        assertEquals("two on one network: the one open last", "b", HomeNear.at(homes, wifi("both"))?.id)
        assertNull(HomeNear.at(homes, wifi("cafe")))
        assertNull(HomeNear.at(homes, wifi(null)))
        assertNull(HomeNear.at(homes, mobile))
    }

    @Test fun theHomeWhoseHomeAssistantIsAnnounced() {
        val found = home("b").copy(addresses = listOf(HomeAddress("http://192.0.2.10:8123", "mdns", id = "panels")))
        val homes = listOf(home("a", haId = "ours"), found)
        fun said(id: String?) = HomeNear.announced(homes, HaService(id, "Harbour House", listOf("http://192.0.2.66:8123")))?.id
        assertEquals("a", said("ours"))
        assertEquals("one a wall panel found", "b", said("panels"))
        assertNull(said("another"))
        assertNull(said(null))
    }

    @Test fun whatSomeoneChoseCountsUntilTheyreOnAnotherWifi() {
        val here = Picked("one", 1, seen = 0)
        assertTrue(HomeNear.holds(here, wifi("one"), 600 * minute))
        assertTrue("on the way", HomeNear.holds(here, mobile, 600 * minute))
        assertTrue(HomeNear.holds(here, HomeNetwork(any = false), minute))
        assertTrue("the Wi-Fi was gone for a moment", HomeNear.holds(here, wifi("one", which = 2), 4 * minute))
        assertFalse("home again", HomeNear.holds(here, wifi("one", which = 2), 6 * minute))
        assertFalse(HomeNear.holds(here, wifi("two", which = 2), minute))
        assertFalse(HomeNear.holds(null, mobile, 0))
        assertFalse("chosen on the way: somewhere by now", HomeNear.holds(Picked(null, 9, 0), wifi("one"), minute))
    }
}
