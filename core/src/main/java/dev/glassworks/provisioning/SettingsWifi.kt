/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.provisioning

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.util.Log
import dev.glassworks.improv.WifiProvisioner
import dev.glassworks.net.HappyEyeballs
import dev.glassworks.net.WifiChange

/**
 * A Wi-Fi change from the settings (#660) on the device: [WifiChange.Radio] over Improv's provisioner
 * ([ImprovController], the one every join goes through), Home Assistant's address for [reaches], and the setup hotspot
 * for [armHotspot]. Main thread, but for the Home Assistant probe, which runs on a thread of its own.
 */
class SettingsWifiRadio(
    private val context: Context,
    private val main: Handler,
    /** Home Assistant's address, null while the panel has none, "" when one is set that can't be read ([dev.glassworks.KioskPrefs.haToReach]). */
    private val haAddress: () -> String?,
    private val armHotspot: () -> Unit,
    /** This boot, told from any other ([dev.glassworks.VitroSentinel.bootId]). */
    private val bootId: () -> String? = { null },
    /** The setup hotspot is on or starting: it has the radio on most devices, and someone may be setting the panel up. */
    private val hotspotOn: () -> Boolean = { false },
    /** Connects over one network, and looks names up there. */
    private val connector: (Network) -> HappyEyeballs = { net ->
        HappyEyeballs(resolve = { net.getAllByName(it).toList() }, connectOne = { s, a, t -> net.bindSocket(s); s.connect(a, t) })
    },
) : WifiChange.Radio {
    private val p: WifiProvisioner? get() = ImprovController.provisioner

    override fun block(): WifiChange.Block? {
        val p = p ?: return WifiChange.Block.NOT_READY
        return when (runCatching { p.switchBlock() }.getOrDefault(WifiProvisioner.SwitchBlock.NO_LOCATION)) {
            null -> null
            WifiProvisioner.SwitchBlock.SUGGESTIONS_ONLY -> WifiChange.Block.SUGGESTIONS_ONLY
            WifiProvisioner.SwitchBlock.NO_OVERLAY -> WifiChange.Block.NO_OVERLAY
            WifiProvisioner.SwitchBlock.NO_LOCATION -> WifiChange.Block.NO_LOCATION
        }
    }

    override fun current(): WifiChange.Network? = runCatching { p?.onNetwork() }.getOrNull()?.let { WifiChange.Network(it.name, it.netId, it.security) }

    override fun on(): Boolean = !hotspotOn() && runCatching { p?.isWifiOn }.getOrNull() == true

    override fun before(name: String): WifiChange.Before? = runCatching { p?.before(name) }.getOrNull()?.let { WifiChange.Before(it.kept, it.off) }

    /** Names from the last scan, strongest first; asks for a new scan when read, for the next look. */
    override fun nearby(): List<String> {
        val p = p ?: return emptyList()
        val now = current()?.name
        val list = runCatching { p.scan() }.getOrDefault(emptyList())
            .sortedByDescending { it.rssi }.map { it.ssid }.distinct().filter { it != now }.take(NEARBY_MAX)
        p.requestScan()
        return list
    }

    override fun saved(): List<String> = p?.savedElsewhere().orEmpty()

    override fun forget(name: String): WifiChange.Forgot = when (p?.forget(name)) {
        WifiProvisioner.Forgot.DONE -> WifiChange.Forgot.DONE
        WifiProvisioner.Forgot.UNTIL_RESTART -> WifiChange.Forgot.UNTIL_RESTART
        WifiProvisioner.Forgot.REFUSED -> WifiChange.Forgot.REFUSED
        WifiProvisioner.Forgot.IN_USE -> WifiChange.Forgot.IN_USE
        WifiProvisioner.Forgot.BUSY -> WifiChange.Forgot.BUSY
        WifiProvisioner.Forgot.UNKNOWN, null -> WifiChange.Forgot.UNKNOWN
    }

    override fun inRange(name: String): Boolean {
        val p = p ?: return false
        val seen = runCatching { p.scan() }.getOrDefault(emptyList()).any { it.ssid == name }
        if (!seen) p.requestScan()
        return seen
    }

    override fun boot(): String? = bootId()

    override fun join(name: String, password: String, done: (WifiChange.Joined) -> Unit) {
        if (!ImprovController.joinFromSettings(name, password) { done(joined(it, secured = password.isNotEmpty())) }) done(WifiChange.Joined.Failed(WifiChange.Why.NO_CONNECTION))
    }

    override fun useSaved(to: WifiChange.Network, done: (WifiChange.Joined) -> Unit) {
        val at = WifiProvisioner.OnNetwork(to.name, to.id, to.security)
        val secured = before(to.name)?.kept.orEmpty().any { it != "OPEN" && it != "OWE" }
        if (!ImprovController.useSavedFromSettings(at) { done(joined(it, secured)) }) done(WifiChange.Joined.Failed(WifiChange.Why.NO_CONNECTION))
    }

    private fun joined(o: WifiProvisioner.Outcome, secured: Boolean): WifiChange.Joined = when (o) {
        is WifiProvisioner.Outcome.Connected -> WifiChange.Joined.Ok
        is WifiProvisioner.Outcome.Failed -> joined(o.reason, secured)
    }

    override fun cancel() { p?.cancel() }

    override fun goBack(p: WifiChange.Pending, done: (Boolean) -> Unit) {
        val to = p.previous.let { WifiProvisioner.OnNetwork(it.name, it.id, it.security) }
        if (!ImprovController.goBackFromSettings(to, before(p)) { o -> done(o is WifiProvisioner.Outcome.Connected) }) done(false)
    }

    override fun settle(p: WifiChange.Pending, stays: Boolean): Boolean = this.p?.settle(before(p), stays) == true

    private fun before(p: WifiChange.Pending) = WifiProvisioner.Before(p.target, p.before.kept, p.before.off)

    /**
     * Home Assistant's port answers a connection at its address, over Wi-Fi: reachable. A connection, not a request, so a
     * certificate the app doesn't trust (Home Assistant on https with its own) doesn't read as out of reach. The socket
     * is Wi-Fi's own, so an answer over Ethernet or mobile data says nothing about the new network. Without an address
     * yet, being on Wi-Fi is enough: there is nothing else to reach. A set address that can't be read is out of reach.
     */
    override fun reaches(done: (Boolean) -> Unit) {
        val net = wifiNetwork() ?: return done(false)
        // Android's Uri: java.net.URI reads no host with an underscore in it.
        val uri = android.net.Uri.parse(haAddress() ?: return done(true))
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: return done(false)
        val port = if (uri.port > 0) uri.port else if (uri.scheme.equals("https", ignoreCase = true)) 443 else 80
        Thread({
            val ok = runCatching { connector(net).connect(host, port, CONNECT_MS).close(); true }
                .onFailure { Log.i(TAG, "Wi-Fi change: Home Assistant didn't answer (${it.javaClass.simpleName})") }
                .getOrDefault(false)
            main.post { done(ok) }
        }, "gw-wifi-change-ha").apply { isDaemon = true; start() }
    }

    /**
     * The Wi-Fi network the panel is on, also while another one (Ethernet, mobile data) is Android's default. Not a VPN
     * over it, which lists Wi-Fi's transport too: Home Assistant answering through that says nothing about this network.
     */
    private fun wifiNetwork(): Network? = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION") // allNetworks: as NetworkUp
        cm.allNetworks.firstOrNull { n ->
            cm.getNetworkCapabilities(n)?.let { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) } == true
        }
    }.getOrNull()

    override fun armHotspot() = armHotspot.invoke()

    companion object {
        private const val TAG = "Glassworks.Wifi"
        private const val NEARBY_MAX = 12
        private val PASSWORDS = setOf(
            WifiProvisioner.WRONG_PASSWORD, WifiProvisioner.UNUSABLE_PASSWORD, WifiProvisioner.PSK_PASSWORD,
            WifiProvisioner.SAE_PASSWORD, WifiProvisioner.WEP_KEY,
        )
        private const val CONNECT_MS = 4_000

        /** The provisioner's failure reasons as a change's [WifiChange.Joined]; [secured]: the network has a password. */
        fun joined(reason: String, secured: Boolean): WifiChange.Joined = when {
            reason == "superseded" -> WifiChange.Joined.Superseded
            reason == "cancelled" -> WifiChange.Joined.Failed(WifiChange.Why.TIMED_OUT)
            // An authentication failure, a password Android refuses, or one that doesn't fit the network's security.
            reason in PASSWORDS -> WifiChange.Joined.Failed(WifiChange.Why.PASSWORD)
            reason == WifiProvisioner.KEPT_PASSWORD -> WifiChange.Joined.Failed(WifiChange.Why.KEPT_PASSWORD)
            reason == WifiProvisioner.TIMED_OUT && secured -> WifiChange.Joined.Failed(WifiChange.Why.MAYBE_PASSWORD)
            else -> WifiChange.Joined.Failed(WifiChange.Why.NO_CONNECTION)
        }
    }
}

/** [WifiChange.Store] in its own file, `wifi_change.xml`: a factory reset (which clears `kiosk.xml`) keeps a change's way back. */
class WifiChangeStore(context: Context) : WifiChange.Store {
    private val sp = context.applicationContext.getSharedPreferences("wifi_change", Context.MODE_PRIVATE)

    override fun load(): WifiChange.Pending? {
        val target = sp.getString(TARGET, null) ?: return null
        val prev = sp.getString(PREVIOUS, null) ?: return null
        return WifiChange.Pending(
            target, WifiChange.Network(prev, sp.getInt(PREVIOUS_ID, -1), sp.getString(PREVIOUS_SECURITY, null)),
            WifiChange.Before(sp.getStringSet(KEPT, null).orEmpty().toSet(), sp.getStringSet(OFF, null).orEmpty().toSet()),
            WifiChange.Step.entries.firstOrNull { it.name == sp.getString(STEP, null) } ?: WifiChange.Step.TRYING,
            WifiChange.Why.entries.firstOrNull { it.name == sp.getString(WHY, null) },
            sp.getString(OTHER, null),
            sp.getString(BOOT, null),
        )
    }

    // commit(), not apply(): the panel may restart at any point from here.
    override fun save(p: WifiChange.Pending?): Boolean = sp.edit().apply {
        for (k in listOf(TARGET, PREVIOUS, PREVIOUS_ID, PREVIOUS_SECURITY, KEPT, OFF, STEP, WHY, OTHER, BOOT)) remove(k)
        if (p != null) {
            putString(TARGET, p.target).putString(PREVIOUS, p.previous.name).putInt(PREVIOUS_ID, p.previous.id)
            putString(PREVIOUS_SECURITY, p.previous.security).putStringSet(KEPT, p.before.kept).putStringSet(OFF, p.before.off)
            putString(STEP, p.step.name).putString(WHY, p.why?.name).putString(OTHER, p.other).putString(BOOT, p.boot)
        }
    }.commit()

    override fun choice(): WifiChange.Choice? {
        fun network(k: String) = sp.getString(k, null)?.let { WifiChange.Network(it, sp.getInt(k + ID, -1), sp.getString(k + SECURITY, null)) }
        return WifiChange.Choice(network(CHOSEN) ?: return null, network(LEFT) ?: return null, sp.getString(CHOSEN_BOOT, null))
    }

    override fun choose(c: WifiChange.Choice?): Boolean = sp.edit().apply {
        for ((k, n) in listOf(CHOSEN to c?.target, LEFT to c?.previous)) {
            if (n == null) remove(k).remove(k + ID).remove(k + SECURITY)
            else putString(k, n.name).putInt(k + ID, n.id).putString(k + SECURITY, n.security)
        }
        putString(CHOSEN_BOOT, c?.boot)
    }.commit()

    private companion object {
        const val CHOSEN = "chosen"
        const val LEFT = "left"
        const val CHOSEN_BOOT = "chosen_boot"
        const val ID = "_id"
        const val SECURITY = "_security"
        const val TARGET = "target"
        const val PREVIOUS = "previous"
        const val PREVIOUS_ID = "previous_id"
        const val PREVIOUS_SECURITY = "previous_security"
        const val KEPT = "kept"
        const val OFF = "off"
        const val STEP = "step"
        const val WHY = "why"
        const val OTHER = "other"
        const val BOOT = "boot"
    }
}
