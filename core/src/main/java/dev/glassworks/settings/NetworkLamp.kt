/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.glassworks.platform.WifiLink

/** What stands over the Network page's lamp (Uplight, #4449): how strong the Wi-Fi is, the lamp as high; full on a cable. */
internal object NetworkLamp {
    /** The panel's traffic goes over a cable. */
    fun wired(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        fun link(c: NetworkCapabilities) = Link(
            cable = c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET), wifi = c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI), vpn = c.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
        )
        val active = cm.activeNetwork?.let(cm::getNetworkCapabilities)?.let(::link) ?: return false
        @Suppress("DEPRECATION") // allNetworks: a VPN doesn't say which networks are under it
        wired(active) { cm.allNetworks.mapNotNull(cm::getNetworkCapabilities).filter { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }.map(::link) }
    }.getOrDefault(false)

    /** What a network goes over, as Android tells it. */
    data class Link(val cable: Boolean = false, val wifi: Boolean = false, val vpn: Boolean = false)

    /** Whether [active] goes over a cable. A VPN that says nothing about it goes over one of [all], and Android takes the cable first. */
    fun wired(active: Link, all: () -> List<Link>): Boolean =
        active.cable || active.vpn && !active.wifi && all().any { it.cable && !it.vpn }

    /** [up]: on a network at all, also when Android tells nothing more about it. */
    fun say(wired: Boolean, link: WifiLink?, up: Boolean): LampSays.Said {
        val connected = settingsText("settings.wifi.connected")
        if (wired) return LampSays.Said(settingsText("settings.wifi.wired"), connected)
        if (link == null) return if (up) LampSays.Said("", connected) else LampSays.Said("", settingsText("settings.wifi.notConnected"), lit = false)
        val rssi = link.rssi ?: return LampSays.Said(link.ssid.orEmpty(), connected)
        val label = listOfNotNull(link.ssid, signal(rssi)).joinToString(" · ")
        return when {
            rssi >= STRONG -> LampSays.Said(label, settingsText("settings.wifi.strong"), 0.9f)
            rssi >= GOOD -> LampSays.Said(label, settingsText("settings.wifi.good"), 0.6f)
            else -> LampSays.Said(label, settingsText("settings.wifi.weak"), 0.25f)
        }
    }

    /** A signal as people read it, with a real minus. */
    fun signal(rssi: Int) = "$rssi dBm".replace('-', '−')

    /** In dBm. The lamp has a height for each word, not for each dBm: it would never stand still. */
    private const val STRONG = -60
    private const val GOOD = -72
}
