/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.glassworks.platform.NetworkUp
import dev.glassworks.platform.WifiLink

/** What stands over the Network page's lamp (Uplight, #4449): how strong the Wi-Fi is, the lamp as high; full on a cable. */
internal object NetworkLamp {
    fun of(context: Context): LampSays.Said = say(
        wired = runCatching { wired(context) }.getOrDefault(false),
        link = runCatching { WifiLink.of(context) }.getOrNull(),
        up = NetworkUp.now(context),
    )

    /** The panel's traffic goes over a cable. */
    private fun wired(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.activeNetwork?.let(cm::getNetworkCapabilities)?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
    }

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
