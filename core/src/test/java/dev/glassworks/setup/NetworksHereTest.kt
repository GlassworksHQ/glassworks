/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import dev.glassworks.improv.ScannedNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The list of networks on the panel's own setup screen: when it scans, and what it says meanwhile. */
class NetworksHereTest {
    private var can = true
    private var off = false
    private var ready = true
    private var now = 1_000L
    private var changes = 0
    private val scans = mutableListOf<(List<WifiNetwork>) -> Unit>()
    private val here = NetworksHere({ can }, { off }, { done -> if (ready) scans += done; ready }, { now }, { changes++ })

    private fun net(name: String, rssi: Int = -50) = WifiNetwork(name, rssi, true, "WPA2")
    private fun names() = here.seen!!.list.map { it.ssid }

    @Test fun nothingIsScannedWhileNobodyLooks() {
        assertFalse(here.tick(false))
        assertNull(here.seen)
        assertEquals(0, scans.size)
    }

    @Test fun whereThePanelCantJoinByItselfThereIsNoList() {
        can = false
        here.tick(true)
        assertNull(here.seen)
        assertEquals("nor a scan", 0, scans.size)
    }

    @Test fun itLooksThenListsTheStrongestFirst() {
        assertTrue("null to looking is news", here.tick(true))
        assertEquals(Networks(looking = true), here.seen)
        assertFalse("the same again isn't", here.tick(true))
        scans.single()(listOf(net("Lighthouse", -70), net("Harbour", -40), net("Harbour", -80), net("")))
        assertEquals(listOf("Harbour", "Lighthouse"), names())
        assertFalse(here.seen!!.looking)
        assertEquals("the screen hears of it at once", 1, changes)
    }

    @Test fun nothingAroundIsAnAnswerToo() {
        here.tick(true)
        scans.single()(emptyList())
        assertEquals(Networks(), here.seen)
        here.tick(true)
        assertEquals("not looking for the first time again", Networks(), here.seen)
    }

    /** Android allows an app four scans in two minutes. */
    @Test fun itScansAgainAfterAWhileAndNeverTwiceAtOnce() {
        here.tick(true)
        now += 10 * NetworksHere.AGAIN_MS
        here.tick(true)
        assertEquals("the first one is still out", 1, scans.size)
        scans[0](listOf(net("Harbour")))
        here.tick(true)
        assertEquals(2, scans.size)
        scans[1](listOf(net("Harbour")))
        now += NetworksHere.AGAIN_MS - 1
        here.tick(true)
        assertEquals("too soon", 2, scans.size)
        now += 1
        here.tick(true)
        assertEquals(3, scans.size)
        assertTrue("four in two minutes at the most", NetworksHere.AGAIN_MS * 4 > 120_000)
    }

    @Test fun aNetworkThatStaysKeepsItsPlace() {
        assertEquals(listOf("B", "A", "C"), NetworksHere.merged(listOf(net("B", -50), net("gone"), net("A", -60)), listOf(net("A", -30), net("C", -40), net("B", -70))).map { it.ssid })
        assertEquals("as strong as it is now", -30, NetworksHere.merged(listOf(net("A", -60)), listOf(net("A", -30))).single().rssi)
    }

    @Test fun aScanThatCantStartYetIsAskedForAgainAtOnce() {
        ready = false
        here.tick(true)
        ready = true
        here.tick(true)
        assertEquals(1, scans.size)
        assertTrue(here.seen!!.looking)
    }

    @Test fun wifiOffSaysSoAndStartsAnew() {
        here.tick(true)
        scans[0](listOf(net("Harbour")))
        off = true
        assertTrue(here.tick(true))
        assertEquals(Networks(off = true), here.seen)
        assertEquals("nothing to scan with", 1, scans.size)
        off = false
        here.tick(true)
        assertEquals(Networks(looking = true), here.seen)
        assertEquals("at once", 2, scans.size)
    }

    @Test fun aLateAnswerDoesntListNetworksOnAPanelWhoseWifiIsOff() {
        here.tick(true)
        off = true
        here.tick(true)
        scans[0](listOf(net("Harbour")))
        assertEquals(Networks(off = true), here.seen)
        assertEquals(0, changes)
    }

    @Test fun whatANetworkAsksFor() {
        fun of(auth: String) = WifiNetwork.of(ScannedNetwork("Harbour", -50, auth))
        assertFalse(of("NO").secure)
        assertTrue(of("WPA2").secure)
        assertTrue("a user name too", of("WPA2 EAP").asksForUser)
        assertFalse("its password does as well", of("WPA2/WPA2 EAP").asksForUser)
        assertFalse(of("WPA2/WPA3").asksForUser)
        assertTrue(of("WPA2").tooShort("1234567"))
        assertFalse(of("WPA2").tooShort("12345678"))
        assertFalse("WPA3 alone has no least length", of("WPA3").tooShort("1"))
        assertFalse("nor has WEP this one", of("WEP").tooShort("12345"))
        assertFalse(WifiNetwork("Harbour", -50, true).tooShort("1"))
    }

    @Test fun theSetupPageGetsWhatItAlwaysGot() =
        assertEquals(setOf("ssid", "rssi", "secure"), net("Harbour").toJson().keys().asSequence().toSet())
}
