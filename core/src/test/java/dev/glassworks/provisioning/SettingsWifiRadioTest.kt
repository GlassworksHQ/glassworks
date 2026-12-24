/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.provisioning

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import dev.glassworks.KioskPrefs
import dev.glassworks.net.HappyEyeballs
import dev.glassworks.net.WifiChange
import java.net.ConnectException
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * A Wi-Fi change (#660) keeps the new network only when Home Assistant answers over Wi-Fi itself: an answer over Ethernet
 * or mobile data would keep a network that can't reach it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class SettingsWifiRadioTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val cm = app.getSystemService(ConnectivityManager::class.java)
    private val asked = ArrayList<Network>()
    private var answers = true

    private fun on(vararg transports: Int): List<Network> = onEach(*transports.map { listOf(it) }.toTypedArray())

    private fun onEach(vararg networks: List<Int>): List<Network> {
        shadowOf(cm).clearAllNetworks()
        return networks.mapIndexed { i, t ->
            ShadowNetwork.newInstance(200 + i).also { n ->
                shadowOf(cm).addNetwork(n, null)
                shadowOf(cm).setNetworkCapabilities(n, ShadowNetworkCapabilities.newInstance().also { c -> t.forEach { shadowOf(c).addTransportType(it) } })
            }
        }
    }

    private fun reaches(base: String?): Boolean {
        val radio = SettingsWifiRadio(app, Handler(Looper.getMainLooper()), haAddress = { base }, armHotspot = {}, connector = { net ->
            asked += net
            HappyEyeballs(resolve = { listOf(InetAddress.getByName("192.0.2.10")) }, connectOne = { _, _, _ -> if (!answers) throw ConnectException("no") })
        })
        var got: Boolean? = null
        radio.reaches { got = it }
        val end = System.nanoTime() + 5_000_000_000L
        while (got == null && System.nanoTime() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        return got ?: error("no answer")
    }

    @Test fun homeAssistantIsAskedOverWifiAlsoWithAnotherNetworkUp() {
        val (_, wifi) = on(NetworkCapabilities.TRANSPORT_ETHERNET, NetworkCapabilities.TRANSPORT_WIFI)
        assertTrue(reaches("http://homeassistant.local:8123"))
        assertEquals(listOf(wifi), asked)
        answers = false
        assertEquals(false, reaches("http://homeassistant.local:8123"))
    }

    @Test fun ethernetAloneNeverKeepsAChange() {
        on(NetworkCapabilities.TRANSPORT_ETHERNET)
        assertEquals(false, reaches("http://homeassistant.local:8123"))
        assertEquals("nor without an address yet", false, reaches(null))
        assertTrue(asked.isEmpty())
    }

    /** A VPN over Wi-Fi lists Wi-Fi's transport too, and may come first. */
    @Test fun aVpnIsNotTheWifiNetwork() {
        val (_, wifi) = onEach(listOf(NetworkCapabilities.TRANSPORT_VPN, NetworkCapabilities.TRANSPORT_WIFI), listOf(NetworkCapabilities.TRANSPORT_WIFI))
        assertTrue(reaches("http://homeassistant.local:8123"))
        assertEquals(listOf(wifi), asked)
    }

    /** java.net.URI reads no host from a name with an underscore: that isn't "no address yet". */
    @Test fun aSetAddressIsAlwaysAsked() {
        on(NetworkCapabilities.TRANSPORT_WIFI)
        answers = false
        assertEquals(false, reaches("http://home_assistant:8123"))
        assertEquals("asked, not skipped", 1, asked.size)
        answers = true
        assertEquals(true, reaches("http://home_assistant:8123"))
        assertEquals("set, and nothing reads it", false, reaches(""))
        val prefs = KioskPrefs(app)
        assertEquals("nothing set or found", null, prefs.haToReach)
        prefs.urlSetting = "http://home_assistant:8123/lovelace/panel"
        assertEquals("http://home_assistant:8123", prefs.haToReach)
        prefs.urlSetting = "not an address"
        assertEquals("", prefs.haToReach)
    }

    /** What a restart needs is all there after one, and nothing of an earlier change is. */
    @Test fun theSavedChangeSurvivesARestart() {
        val full = WifiChange.Pending("Garden Shed", WifiChange.Network("Brightside Home", 3, "PSK"), WifiChange.Before(setOf("OPEN"), setOf("Attic")),
            WifiChange.Step.OTHER, WifiChange.Why.PASSWORD, "Studio", "count:7")
        assertTrue(WifiChangeStore(app).save(full))
        assertEquals(full, WifiChangeStore(app).load())
        val plain = WifiChange.Pending("Studio", WifiChange.Network("Attic", 0))
        assertTrue(WifiChangeStore(app).save(plain))
        assertEquals(plain, WifiChangeStore(app).load())
        assertTrue(WifiChangeStore(app).save(null))
        assertEquals(null, WifiChangeStore(app).load())
        val choice = WifiChange.Choice(WifiChange.Network("Studio", 4, "SAE"), WifiChange.Network("Attic", 0), "count:7")
        assertTrue(WifiChangeStore(app).choose(choice))
        assertTrue("a change of its own", WifiChangeStore(app).save(plain) && WifiChangeStore(app).save(null))
        assertEquals(choice, WifiChangeStore(app).choice())
        assertTrue(WifiChangeStore(app).choose(null))
        assertEquals(null, WifiChangeStore(app).choice())
    }

    @Test fun withoutAnAddressBeingOnWifiIsEnough() {
        on(NetworkCapabilities.TRANSPORT_WIFI)
        assertEquals(true, reaches(null))
    }
}
