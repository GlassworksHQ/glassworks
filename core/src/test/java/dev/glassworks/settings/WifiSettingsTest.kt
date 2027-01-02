/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.improv.WifiProvisioner
import dev.glassworks.net.WifiChange
import dev.glassworks.net.WifiChange.Last
import dev.glassworks.net.WifiChange.State
import dev.glassworks.net.WifiChange.Why
import dev.glassworks.pane.copyKey
import dev.glassworks.provisioning.SettingsWifiRadio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the Wi-Fi row says (#660), on both surfaces: the network now, where a change goes and the way back, and how it
 * ended. And how the provisioner's failure reasons read as a change's. Illustrative names.
 */
class WifiSettingsTest {
    private val home = WifiChange.Network("Brightside Home", 3)

    @Test fun theRowSaysWhereItIsWhereItGoesAndHowItEnded() {
        assertEquals("Brightside Home", WifiSettings.detail(State.Idle(), "Brightside Home", connected = true))
        assertEquals("Not connected", WifiSettings.detail(State.Idle(), null, connected = false))
        assertEquals("Joining Garden Shed. If it doesn't work, the panel goes back to Brightside Home within 2 minutes",
            WifiSettings.detail(State.Joining("Garden Shed", home, 0), "Brightside Home", true))
        assertEquals("Back on Brightside Home. Garden Shed didn't work: Home Assistant didn't answer there",
            WifiSettings.detail(State.Idle(Last.Back("Garden Shed", "Brightside Home", Why.NO_HOME_ASSISTANT)), "Brightside Home", true))
        assertTrue(WifiSettings.detail(State.Idle(Last.Stuck("Garden Shed", "Brightside Home", Why.NO_CONNECTION)), null, false).contains("Set up Wi-Fi again"))
        assertEquals("Joining a network sent from Bluetooth, Kiln or the setup page instead of Garden Shed", WifiSettings.detail(State.Waiting("Garden Shed", home), null, false))
        assertEquals("Garden Shed", WifiSettings.detail(State.Idle(Last.Joined("Garden Shed")), "Garden Shed", true))
    }

    @Test fun aChangeThatIsntSavedSaysSo() {
        assertTrue(WifiSettings.detail(State.Idle(Last.Joined("Garden Shed", saved = false)), "Garden Shed", true).startsWith("On Garden Shed, but Android couldn't save it"))
    }

    /** The words say 2 minutes: so must the state machine. */
    @Test fun thePromisedTimeIsTheRealOne() {
        assertEquals(2 * 60_000L, WifiChange.BUDGET_MS)
        for (text in listOf(WifiSettings.HINT, WifiSettings.SWITCHING, WifiSettings.detail(State.Joining("Garden Shed", home, 0), null, false))) assertTrue(text, "within 2 minutes" in text)
    }

    @Test fun theProvisionersReasonsReadAsAChanges() {
        assertEquals(WifiChange.Joined.Failed(Why.PASSWORD), SettingsWifiRadio.joined("wrong password (authentication failed)", secured = true))
        assertEquals(WifiChange.Joined.Failed(Why.PASSWORD), SettingsWifiRadio.joined("WPA/WPA2 passwords are 8-63 printable ASCII characters (or 64 hex digits)", secured = true))
        assertEquals(WifiChange.Joined.Failed(Why.PASSWORD), SettingsWifiRadio.joined(WifiProvisioner.WEP_KEY, secured = true))
        assertEquals(WifiChange.Joined.Failed(Why.PASSWORD), SettingsWifiRadio.joined(WifiProvisioner.UNUSABLE_PASSWORD, secured = true))
        assertEquals("no location isn't a password problem", WifiChange.Joined.Failed(Why.NO_CONNECTION), SettingsWifiRadio.joined(WifiProvisioner.NO_LOCATION, secured = true))
        assertEquals("the S1 only says it timed out after a wrong password", WifiChange.Joined.Failed(Why.MAYBE_PASSWORD), SettingsWifiRadio.joined("timed out", secured = true))
        assertEquals(WifiChange.Joined.Failed(Why.KEPT_PASSWORD), SettingsWifiRadio.joined(WifiProvisioner.KEPT_PASSWORD, secured = true))
        assertEquals("an open network has none to get wrong", WifiChange.Joined.Failed(Why.NO_CONNECTION), SettingsWifiRadio.joined("timed out", secured = false))
        assertTrue(WifiSettings.detail(State.GoingBack("Garden Shed", home, Why.MAYBE_PASSWORD), null, false), "maybe because of a wrong password" in WifiSettings.detail(State.GoingBack("Garden Shed", home, Why.MAYBE_PASSWORD), null, false))
        assertEquals(WifiChange.Joined.Superseded, SettingsWifiRadio.joined("superseded", secured = true))
        assertEquals(WifiChange.Joined.Failed(Why.TIMED_OUT), SettingsWifiRadio.joined("cancelled", secured = true))
    }

    @Test fun offlineOnPanelOffersSetUpWifiAction() {
        var opened = false
        val offline = WifiSettings.items(change = null, connected = { false }, setup = { opened = true })
        val action = offline.single() as dev.glassworks.pane.SettingsItem.Action
        assertEquals("Set up Wi-Fi", action.title)
        assertEquals("Open", action.label)
        assertEquals(WifiSettings.SETUP, action.copyKey)
        var doneErr: String? = "unset"
        action.run { doneErr = it }
        assertTrue(opened)
        assertEquals(null, doneErr)

        assertTrue("hidden while online", WifiSettings.items(change = null, connected = { true }, setup = { opened = true }).isEmpty())
        assertTrue("omitted on Manage (no setup callback)", WifiSettings.items(change = null, connected = { false }, setup = null).isEmpty())
    }

    /** Android 10 and 11 only take suggestions: offline, the way to setup stands alone, without a line that the app can't change Wi-Fi. */
    @Test fun offlineTheWayToSetupIsntContradicted() {
        val change = change(WifiChange.Block.SUGGESTIONS_ONLY)
        val rows = WifiSettings.items(change, connected = { false }, setup = {})
        assertEquals(listOf(WifiSettings.SETUP), rows.map { it.copyKey })
        assertTrue("on Manage the line is all there is", WifiSettings.items(change, connected = { false }, setup = null).single() is dev.glassworks.pane.SettingsItem.Info)
    }

    /** On a network that works but is the wrong one, the panel offers no Wi-Fi setup: Change has to be there, behind the same PIN. */
    @Test fun aWorkingNetworkCanAlwaysBeChanged() {
        val change = change(null)
        // Without the setup row's opener (the app gives none while a network is up), and with it.
        for (setup in listOf<(() -> Unit)?>(null, {})) {
            val items = WifiSettings.items(change, connected = { true }, setup = setup)
            assertTrue("Change is offered", items.filterIsInstance<dev.glassworks.pane.SettingsItem.Wifi>().single().open())
            assertTrue("no setup row", items.none { it.copyKey == WifiSettings.SETUP })
        }
    }

    private fun change(block: WifiChange.Block?) = WifiChange(object : WifiChange.Radio {
        override fun block() = block
        override fun current() = home
        override fun on() = true
        override fun inRange(name: String) = true
        override fun boot(): String? = null
        override fun useSaved(to: WifiChange.Network, done: (WifiChange.Joined) -> Unit) {}
        override fun before(name: String) = WifiChange.Before()
        override fun settle(p: WifiChange.Pending, stays: Boolean) = true
        override fun join(name: String, password: String, done: (WifiChange.Joined) -> Unit) {}
        override fun cancel() {}
        override fun goBack(p: WifiChange.Pending, done: (Boolean) -> Unit) {}
        override fun reaches(done: (Boolean) -> Unit) {}
        override fun armHotspot() {}
    }, object : WifiChange.Store {
        override fun load(): WifiChange.Pending? = null
        override fun choice(): WifiChange.Choice? = null
        override fun choose(c: WifiChange.Choice?) = true
        override fun save(p: WifiChange.Pending?) = true
        }, clock = { 0L }, schedule = { _, _ -> {} })
}
