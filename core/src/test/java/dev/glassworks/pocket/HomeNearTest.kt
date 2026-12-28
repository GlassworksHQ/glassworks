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
    private fun home(id: String, vararg networks: String, haId: String? = null) = Home(id, address = HomeAddress("http://homeassistant.local:8123", "manual"), networks = networks.toList(), haId = haId)
    private fun wifi(look: String?, which: Long = 1) = HomeNetwork(any = true, local = true, look = look, which = which)
    private val mobile = HomeNetwork(any = true, which = 9)
    private val minute = 60_000L

    private val away = HomeAddress("https://outside.example", "manual", checked = true)
    private fun here(homes: List<Home>, net: HomeNetwork, current: String? = null, vararg heard: String) = HomeNear.here(homes, homes.firstOrNull { it.id == current }, net, heard.toSet())?.let { it.home.id to it.open }

    @Test fun aLocalNameUsesTheSameRoutedIpAsTheDashboard() {
        val h = home("house", "one").copy(vpnHome = true)
        val other = home("cabin", "two")
        val vpn = wifi("one").copy(vpn = true, routes = listOf(HomeNetwork.Route("192.0.2.0", 24)))
        assertFalse(HomeNear.here(listOf(h), null, vpn, emptySet())!!.open)
        val address = "http://192.0.2.10:8123"
        assertTrue(HomeNear.here(listOf(h), null, vpn, emptySet()) { address }!!.open)
        assertNull(HomeNear.here(listOf(h, other), h, vpn, setOf(other.id)) { address })
    }

    @Test fun theHomeWhoseNetworkThisIs() {
        val homes = listOf(home("a", "one"), home("b", "two", "both"), home("c", "both")).map { it.copy(alternatives = listOf(HomeRoute(Where.AWAY, away))) }
        assertEquals("a" to true, here(homes, wifi("one")))
        assertEquals("two on one network: the one open last", "b" to true, here(homes, wifi("both")))
        assertNull("which stays", here(homes, wifi("both"), "b"))
        assertNull(here(homes, wifi("cafe")))
        assertNull(here(homes, wifi(null)))
        assertNull(here(homes, mobile))
    }

    /** A router at 192.168.1.1 is in many houses and cafés: another home's sign-in doesn't go out over http for that alone. */
    @Test fun aLookAloneOpensNoHomeOverPlainHttp() {
        val plain = home("a", "one")
        assertEquals("someone has to say so", "a" to false, here(listOf(plain), wifi("one")))
        assertEquals("or its own id", "a" to true, here(listOf(plain), wifi("one"), null, "a"))
        assertEquals("sure on this connection", "a" to true, here(listOf(plain.copy(sure = 1)), wifi("one")))
        assertEquals("with an address for outside it starts there", "a" to true, here(listOf(plain.copy(alternatives = listOf(HomeRoute(Where.AWAY, away)))), wifi("one")))
        assertEquals("one that isn't checked yet is none", "a" to false, here(listOf(plain.copy(alternatives = listOf(HomeRoute(Where.AWAY, away.copy(checked = false))))), wifi("one")))
        val https = Home("a", address = HomeAddress("https://ha.example", "manual"), baseAt = Where.AT_HOME, networks = listOf("one"))
        assertEquals("https proves itself", "a" to true, here(listOf(https), wifi("one")))
    }

    /** At a Wi-Fi's own sign-in page there's no way in yet, and once it's done with, there would be one over http. */
    @Test fun withNoWayInNothingOpensByItself() {
        val portal = wifi("one").copy(portal = true)
        val plain = home("a", "one")
        for (h in listOf(plain, plain.copy(alternatives = listOf(HomeRoute(Where.AWAY, away))))) assertEquals("$h", "a" to false, here(listOf(h), portal))
        assertEquals("nor when it's heard", "a" to false, here(listOf(plain), portal, null, "a"))
        assertEquals("sure on this connection, that page counts for nothing", "a" to true, here(listOf(plain.copy(sure = 1)), portal))
        assertEquals("heard where it has never been, with no address for outside", "a" to false, here(listOf(plain), wifi("cafe"), null, "a"))
        val stranger = plain.copy(stranger = 1)
        assertEquals("someone else has its address here", "a" to false, here(listOf(stranger), wifi("one"), null, "a"))
        assertEquals("which https doesn't mind", "a" to true, here(listOf(stranger.copy(alternatives = listOf(HomeRoute(Where.AWAY, away)))), wifi("one"), null, "a"))
    }

    /** Two houses with the same router: what's announced there says which one it is. */
    @Test fun whatIsAnnouncedCountsForMoreThanALook() {
        val homes = listOf(home("house", "same"), home("cabin", "same"))
        assertNull("the open one, for all that's known", here(homes, wifi("same"), "house"))
        assertEquals("cabin" to true, here(homes, wifi("same"), "house", "cabin"))
        assertNull("both are here", here(homes, wifi("same"), "house", "cabin", "house"))
        assertNull("sure to be here", here(listOf(homes[0].copy(sure = 1), homes[1]), wifi("same"), "house", "cabin"))
    }

    @Test fun theHomeWhoseHomeAssistantIsAnnounced() {
        val found = home("b", "two").copy(address = HomeAddress("http://192.0.2.10:8123", "mdns", id = "panels"))
        val homes = listOf(home("a", "one", haId = "ours"), found)
        fun said(id: String?) = HomeNear.announced(homes, HaService(id, "Harbour House", listOf("http://192.0.2.66:8123")))?.id
        assertEquals("a", said("ours"))
        assertEquals("one a wall panel found", "b", said("panels"))
        assertNull(said("another"))
        assertNull(said(null))
    }

    /** It would take the next network for its own and send its sign-in out there: an id that anyone may announce mustn't open it. */
    @Test fun aHomeWithNoNetworkYetIsNotOpenedByAnAnnouncement() {
        fun said(h: Home) = HomeNear.announced(listOf(h), HaService("ours", "Harbour House", listOf("http://192.0.2.66:8123")))
        val old = home("a", haId = "ours").copy(used = true)
        assertNull(said(old))
        assertEquals("a", said(old.copy(networks = listOf("one")))?.id)
        assertEquals("nothing goes out over http from this one", "a", said(old.copy(address = HomeAddress("https://harbour.example", "manual")))?.id)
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
