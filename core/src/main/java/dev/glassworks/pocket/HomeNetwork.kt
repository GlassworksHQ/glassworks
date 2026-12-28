/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import dev.glassworks.platform.Platform
import dev.glassworks.platform.VpnRoutes
import java.net.Inet4Address
import java.net.InetAddress
import java.security.MessageDigest

/** What the phone is connected to, as far as that says in which house it is. */
data class HomeNetwork(
    /** Connected to anything at all. */
    val any: Boolean,
    /** Over a Wi-Fi or a cable, which a house has, and not over mobile data. */
    val local: Boolean = false,
    /**
     * What this Wi-Fi or cable looks like ([lookOf]), or null while it hasn't said. Two networks may look the same: with
     * this, nobody is told apart from someone who wants to be mistaken for them. With a VPN on, the same Wi-Fi has another
     * one: what's sent may go through the VPN then, and not to the house.
     */
    val look: String? = null,
    val vpn: Boolean = false,
    /** This Wi-Fi wants someone to sign in on a page of its own first. Until then that page answers for everyone. */
    val portal: Boolean = false,
    /** This connection, and with another VPN on another one. The same Wi-Fi is another one the next time, also after the phone was started again. */
    val which: Long = 0,
    /** Where a VPN takes what's sent over IPv4: many only carry some addresses, and leave the rest to the network under them. */
    val routes: List<Route> = emptyList(),
    /** As one of the homes has it ([HomeReach.seen]): another Home Assistant said here that it's the one at that home's address. */
    val stranger: Boolean = false,
    /** Android's active network at the time of this decision. Under a VPN this is the VPN itself. Never persisted. */
    internal val active: Network? = null,
) {
    /** To the first [bits] of [to], [through] the VPN or past it. */
    data class Route(val to: String, val bits: Int, val through: Boolean = true)

    /** Whether what's sent to the IPv4 address [ip] goes through the VPN: the route that says most of it decides, as in Android. */
    fun carries(ip: String): Boolean {
        if (!any || !vpn) return false
        fun number(s: String) = s.split('.').map { it.toIntOrNull()?.takeIf { n -> n.toString() == it } ?: -1 }
            .takeIf { it.size == 4 && it.all { n -> n in 0..255 } }?.fold(0) { all, part -> all shl 8 or part }
        val at = number(ip) ?: return false
        val matches = routes.filter { r ->
            r.bits in 0..32 && number(r.to)?.let { r.bits == 0 || (it xor at) ushr (32 - r.bits) == 0 } == true
        }
        val longest = matches.maxOfOrNull { it.bits } ?: return false
        return matches.none { it.bits == longest && !it.through }
    }

    /**
     * Hears when the phone is on another network, or this one changed, on the main thread: [now] as soon as Android says so,
     * and [changed] once it's settled.
     */
    class Watch(private val context: Context, private val now: () -> Unit, private val changed: () -> Unit) {
        private val main = Handler(Looper.getMainLooper())
        private val atOnce = Runnable { now() }
        private val tell = Runnable { changed() }
        private var callback: ConnectivityManager.NetworkCallback? = null

        fun start() {
            if (callback != null) return
            val heard = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = soon()
                override fun onLost(network: Network) = soon()
                override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = soon()
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = soon()
                /** Android let the app out again: while it doesn't (the battery saver, the background), there's no network to see at all. */
                override fun onBlockedStatusChanged(network: Network, blocked: Boolean) = soon()
            }
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
            runCatching { Platform.registerDefaultNetworkCallback(cm, heard) }.onSuccess { callback = heard }
        }

        /** Leaving the Wi-Fi, a phone is on none for a moment, and then on mobile data. */
        private fun soon() {
            main.removeCallbacks(atOnce); main.post(atOnce)
            main.removeCallbacks(tell); main.postDelayed(tell, SETTLED_MS)
        }

        fun stop() {
            callback?.let { c -> runCatching { context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(c) } }
            callback = null
            main.removeCallbacks(atOnce)
            main.removeCallbacks(tell)
        }
    }

    companion object {
        private const val SETTLED_MS = 1_200L
        private const val VPN = "+vpn"

        /** Replaceable in tests. */
        @Volatile internal var read: (Context) -> HomeNetwork = ::readNow

        fun now(context: Context): HomeNetwork = read(context)

        @Suppress("DEPRECATION") // allNetworks: there's no other way to ask at once
        private fun readNow(context: Context): HomeNetwork {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return HomeNetwork(any = false)
            return runCatching {
                val active = cm.activeNetwork ?: return HomeNetwork(any = false)
                val now = cm.getNetworkCapabilities(active) ?: return HomeNetwork(any = false)
                val vpn = now.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                fun house(c: NetworkCapabilities) = !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
                // During a handover Android can still list the old Wi-Fi. Neither one identifies the house then.
                val here = if (house(now)) active else if (vpn) cm.allNetworks.singleOrNull { n -> cm.getNetworkCapabilities(n)?.let(::house) == true } else null
                val caps = here?.let(cm::getNetworkCapabilities)
                HomeNetwork(
                    active = active,
                    any = true, local = here != null, look = here?.let(cm::getLinkProperties)?.let(::lookOf)?.let { if (vpn) "$it$VPN" else it }, vpn = vpn,
                    portal = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true, which = whichOf(here?.networkHandle, active.networkHandle.takeIf { vpn || here == null }, Platform.bootCount(context) ?: 0),
                    routes = if (vpn) cm.getLinkProperties(active)?.routes.orEmpty().filter { it.destination.address is Inet4Address }.map { Route(it.destination.address.hostAddress.orEmpty(), it.destination.prefixLength, VpnRoutes.leadsThrough(it)) } else emptyList(),
                )
            }.getOrDefault(HomeNetwork(any = false))
        }

        /** [HomeNetwork.which] from the handles of the house's network and of the VPN, or whatever else is in use, and how often the phone was started: Android counts its networks anew each time. */
        internal fun whichOf(house: Long?, other: Long?, boots: Int): Long = ((house ?: 0) * 31 + (other ?: 0)) * 31 + boots

        private fun lookOf(p: LinkProperties): String? = lookOf(
            gateways = p.routes.filter { it.isDefaultRoute }.mapNotNull { it.gateway },
            addresses = p.linkAddresses.map { it.address to it.prefixLength }, dns = p.dnsServers, domains = p.domains.orEmpty(),
        )

        /**
         * A network by its router, its range of addresses, its name servers and its domain, which any app may read. Only a
         * digest of them: the app never needs to know them again. Without the phone's own address, which changes. With IPv4,
         * IPv6's routers and name servers are left out: they change with the provider's range, and come in later. In two
         * parts, the router and the range first, then the name servers and the domain. Only a network with both the same
         * looks like the home's ([HomeReach.looks]).
         */
        internal fun lookOf(gateways: List<InetAddress>, addresses: List<Pair<InetAddress, Int>>, dns: List<InetAddress>, domains: String): String? {
            fun text(a: InetAddress) = a.hostAddress.orEmpty().substringBefore('%')
            val v4 = addresses.any { it.first is Inet4Address }
            fun List<InetAddress>.known() = filter { !v4 || it is Inet4Address }
            val routers = gateways.filter { !it.isAnyLocalAddress }.known().map(::text).sorted()
            val ranges = addresses.filter { it.first is Inet4Address }.map { (a, bits) -> "${range(a.address, bits)}/$bits" }.sorted()
            if (routers.isEmpty() && ranges.isEmpty()) return null
            return digest("$routers $ranges") + "." + digest("${dns.known().map(::text).sorted()} ${domains.lowercase()}")
        }

        private fun range(address: ByteArray, bits: Int): String =
            address.mapIndexed { i, b -> val left = (bits - 8 * i).coerceIn(0, 8); b.toInt() and 0xff and (0xff shl (8 - left)) and 0xff }.joinToString(".")

        private fun digest(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }
}
