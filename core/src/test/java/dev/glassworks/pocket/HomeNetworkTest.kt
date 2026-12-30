/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo

/** What the app takes for a network, and by what it knows one again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeNetworkTest {
    private fun ip(s: String) = InetAddress.getByName(s)
    private fun look(router: String = "192.0.2.1", phone: String = "192.0.2.57", bits: Int = 24, dns: String = "192.0.2.1", domain: String = "lan") =
        HomeNetwork.lookOf(listOf(ip(router)), listOf(ip(phone) to bits, ip("2001:db8::1234") to 64), listOf(ip(dns)), domain)

    @Test fun aNetworkIsKnownAgainWhateverAddressThePhoneHasThere() {
        assertEquals(look(), look(phone = "192.0.2.201"))
        assertEquals(look(domain = "LAN"), look(domain = "lan"))
    }

    @Test fun anotherRouterRangeNameServerOrDomainIsAnotherNetwork() {
        val all = listOf(look(), look(router = "192.0.2.254"), look(phone = "198.51.100.57"), look(bits = 25), look(dns = "192.0.2.53"), look(domain = "home"))
        assertEquals(all.size, all.toSet().size)
        assertEquals("the router's half stays with another name server", look()!!.substringBefore('.'), look(dns = "192.0.2.53")!!.substringBefore('.'))
        assertNotEquals(look()!!.substringBefore('.'), look(router = "192.0.2.254")!!.substringBefore('.'))
    }

    /** A provider hands out another range now and then, and a phone hears of IPv6 later than of IPv4. */
    @Test fun withIpv4WhatIpv6SaysDoesntCount() {
        fun look(vararg v6: String) = HomeNetwork.lookOf(listOf(ip("192.0.2.1")) + v6.map(::ip), listOf(ip("192.0.2.57") to 24), listOf(ip("192.0.2.1")) + v6.map(::ip), "lan")
        assertEquals(look(), look("fe80::1"))
        assertEquals(look("2001:db8:1::1"), look("2001:db8:2::1"))
        fun only(router: String) = HomeNetwork.lookOf(listOf(ip(router)), listOf(ip("2001:db8::57") to 64), listOf(ip(router)), "")
        assertNotEquals("with IPv6 alone it's all there is", only("fe80::1"), only("fe80::2"))
    }

    @Test fun aConnectionIsAnotherOneWithAnotherVpnOrAfterAStart() {
        val all = listOf(HomeNetwork.whichOf(100, null, 7), HomeNetwork.whichOf(100, 101, 7), HomeNetwork.whichOf(100, 102, 7), HomeNetwork.whichOf(null, 101, 7), HomeNetwork.whichOf(103, null, 7), HomeNetwork.whichOf(100, null, 8))
        assertEquals(all.size, all.toSet().size)
    }

    @Test fun itSaysNothingOfTheNetworkItself() {
        val said = look()!!
        assertTrue(said, Regex("[0-9a-f]{16}[.][0-9a-f]{16}").matches(said))
        assertNull("nothing to know it by", HomeNetwork.lookOf(emptyList(), listOf(ip("2001:db8::1") to 64), listOf(ip("192.0.2.1")), ""))
    }

    /** As Android: of the routes that lead to an address, the one that says most of it counts. */
    @Test fun aVpnCarriesWhatItsClosestRouteSays() {
        fun via(vararg r: HomeNetwork.Route) = HomeNetwork(any = true, vpn = true, routes = r.toList())
        val all = HomeNetwork.Route("0.0.0.0", 0)
        val tail = HomeNetwork.Route("100.64.0.0", 10)
        assertTrue(via(tail).carries("100.127.255.255"))
        assertFalse(via(tail).carries("100.128.0.0"))
        assertTrue(via(HomeNetwork.Route("100.101.102.103", 32)).carries("100.101.102.103"))
        assertFalse(via(HomeNetwork.Route("100.101.102.103", 32)).carries("100.101.102.104"))
        assertTrue(via(all).carries("100.64.0.1"))
        assertFalse(via(all, tail.copy(through = false)).carries("100.64.0.1"))
        assertTrue(via(tail.copy(through = false), HomeNetwork.Route("100.64.0.0", 16)).carries("100.64.0.1"))
        assertFalse("a name", via(all).carries("harbour.example"))
        assertFalse("ambiguous literal", via(all).carries("192.0.2.010"))
        assertFalse("conflicting routes", via(all, all.copy(through = false)).carries("192.0.2.10"))
        assertFalse("off", via(all).copy(vpn = false).carries("100.64.0.1"))
    }

    private val app = RuntimeEnvironment.getApplication()

    @Suppress("DEPRECATION")
    @Test fun neitherOfTwoWifisUnderTheVpnIdentifiesTheHouse() {
        val cm = shadowOf(app.getSystemService(ConnectivityManager::class.java))
        val wifi = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, NetworkInfo.State.CONNECTED)
        fun add(id: Int, vpn: Boolean = false): android.net.Network {
            val network = ShadowNetwork.newInstance(id)
            cm.addNetwork(network, wifi)
            cm.setNetworkCapabilities(network, ShadowNetworkCapabilities.newInstance().also {
                shadowOf(it).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                if (vpn) shadowOf(it).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            })
            return network
        }
        val active = add(1, vpn = true)
        cm.setActiveNetworkInfo(wifi)
        add(3)
        val one = HomeNetwork.now(app)
        assertTrue(one.vpn && one.local)
        assertEquals(active, one.active)
        add(4)
        val both = HomeNetwork.now(app)
        assertTrue(both.vpn)
        assertEquals(one.active, both.active)
        assertFalse(both.local)
        assertNull(both.look)
        assertNotEquals(one.which, both.which)
    }

    /** What Android says of the network that's in use. */
    private fun on(vararg transports: Int, portal: Boolean = false): HomeNetwork {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        for (t in transports) shadowOf(caps).addTransportType(t)
        if (portal) shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        return HomeNetwork.now(app)
    }

    @Test fun aHouseHasAWifiOrACable() {
        assertTrue(on(NetworkCapabilities.TRANSPORT_WIFI).run { any && local && !vpn && !portal })
        assertTrue(on(NetworkCapabilities.TRANSPORT_ETHERNET).local)
        assertFalse(on(NetworkCapabilities.TRANSPORT_CELLULAR).local)
        assertTrue(on(NetworkCapabilities.TRANSPORT_CELLULAR).any)
        assertTrue(on(NetworkCapabilities.TRANSPORT_VPN, NetworkCapabilities.TRANSPORT_WIFI).vpn)
        assertTrue(on(NetworkCapabilities.TRANSPORT_WIFI, portal = true).portal)
    }
}
