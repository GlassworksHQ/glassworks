/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo

/**
 * The panels on this network (#2289): this panel announces itself over DNS-SD, and finds the others that do.
 * Multicast doesn't cross subnets; the Home Assistant directory and pairing by hand cover that.
 */
interface NetworkPanels {
    /** Announces [me] and starts finding others: [changed] gets every panel found so far, on each change. */
    fun start(me: PeerRecord, changed: (List<PeerRecord>) -> Unit)

    fun stop()
}

/**
 * [NetworkPanels] over Android's NsdManager: the service `_glassworks-intercom._udp` on the SIP port, named after
 * the panel, with TXT records `v=1`, `id`, `name` and `fp` (the identity key's fingerprint). Resolves one service at a
 * time (NsdManager refuses overlapping resolves before Android 14); a lost service drops out.
 */
class NsdNetworkPanels(context: Context, private val log: (String) -> Unit = {}) : NetworkPanels {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private val found = LinkedHashMap<String, PeerRecord>()
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var changed: (List<PeerRecord>) -> Unit = {}
    private var myId = ""

    @Synchronized override fun start(me: PeerRecord, changed: (List<PeerRecord>) -> Unit) {
        this.changed = changed
        myId = me.id
        val info = NsdServiceInfo().apply {
            serviceName = me.name.take(63)
            serviceType = TYPE
            port = me.port
            setAttribute("v", "1")
            setAttribute("id", me.id)
            setAttribute("name", me.name.take(64))
            setAttribute("fp", me.fp)
            // Its own addresses: a resolve gives one host address, which can be an IPv6 link-local one with no way
            // to use it (S1 runs, #2289), so the record names the ones to call.
            PeerRecord.publishable(me.addresses).takeIf { it.isNotEmpty() }?.let { setAttribute("a", it.joinToString(",")) }
        }
        val reg = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) = log("DNS-SD: couldn't announce this panel ($error)")
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) {}
        }
        registration = reg
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, reg) }.onFailure { log("DNS-SD: ${it.message}") }
        val disc = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, error: Int) = log("DNS-SD: couldn't look for panels ($error)")
            override fun onStopDiscoveryFailed(type: String, error: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) = enqueue(info)
            override fun onServiceLost(info: NsdServiceInfo) = lost(info.serviceName)
        }
        discovery = disc
        runCatching { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, disc) }.onFailure { log("DNS-SD: ${it.message}") }
    }

    @Synchronized override fun stop() {
        registration?.let { runCatching { nsd.unregisterService(it) } }
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        registration = null
        discovery = null
        queue.clear()
        found.clear()
    }

    @Synchronized private fun enqueue(info: NsdServiceInfo) {
        if (discovery == null) return
        queue.addLast(info)
        next()
    }

    @Synchronized private fun next() {
        if (resolving) return
        val info = queue.removeFirstOrNull() ?: return
        resolving = true
        @Suppress("DEPRECATION") // resolveService: the one call that works from API 26 to 34
        runCatching {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, error: Int) = resolved(null, info.serviceName)
                override fun onServiceResolved(info: NsdServiceInfo) = resolved(info, info.serviceName)
            })
        }.onFailure { resolved(null, info.serviceName) }
    }

    private fun resolved(info: NsdServiceInfo?, name: String) {
        val notify: List<PeerRecord>?
        synchronized(this) {
            resolving = false
            val record = info?.let(::record)
            notify = if (record != null && record.id != myId && found[name] != record) {
                found[name] = record
                found.values.toList()
            } else null
            next()
        }
        notify?.let(changed)
    }

    private fun lost(name: String) {
        val notify = synchronized(this) { found.remove(name)?.let { found.values.toList() } }
        notify?.let(changed)
    }

    companion object {
        const val TYPE = "_glassworks-intercom._udp"

        /** A resolved service as a [PeerRecord], or null when it isn't a v1 panel (another version, missing fields). */
        @Suppress("DEPRECATION") // host: the resolved address, from API 26 up
        fun record(info: NsdServiceInfo): PeerRecord? =
            record(info.attributes.mapValues { (_, v) -> v?.let { String(it, Charsets.UTF_8) } }, info.host?.hostAddress, info.port)

        /**
         * A record from a resolved service's TXT [attrs], its [host] address and [port]. The addresses it names
         * itself (`a`) come first; the resolved host only when it names none. An IPv6 link-local address is never
         * used: without its interface it can't be called, and a resolve may well hand one over.
         */
        fun record(attrs: Map<String, String?>, host: String?, port: Int): PeerRecord? {
            if (attrs["v"] != "1") return null
            val named = attrs["a"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            val candidates = named.ifEmpty { listOfNotNull(host?.substringBefore('%')) }
            val addresses = candidates.filter { PanelDirectory.isLocal(it) && !linkLocal6(it) }.take(3)
            if (addresses.isEmpty()) return null
            val text = listOf(PeerRecord.PREFIX + PeerRecord.VERSION, attrs["id"] ?: return null,
                java.net.URLEncoder.encode(attrs["name"] ?: return null, "UTF-8").replace("+", "%20"),
                addresses.joinToString(","), port.toString(), attrs["fp"] ?: return null).joinToString(" ")
            return PeerRecord.parse(text)
        }

        private fun linkLocal6(a: String) = ':' in a && a.lowercase().let { it.startsWith("fe8") || it.startsWith("fe9") || it.startsWith("fea") || it.startsWith("feb") }
    }
}
