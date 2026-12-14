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
            for ((k, v) in txt(me)) setAttribute(k, v)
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

        /** One TXT string's limit: its key, "=" and value, in bytes (RFC 6763 6.1; NsdServiceInfo refuses more). */
        const val TXT_MAX = 255

        /**
         * This panel's TXT record. Its own addresses go in `a`: a resolve gives one host address, which can be an
         * IPv6 link-local one with no way to use it (S1 runs, #2289), so the record names the ones to call. The name
         * is cut to fit in bytes, not characters: 64 emoji are 256.
         */
        fun txt(me: PeerRecord): Map<String, String> = buildMap {
            put("v", "1")
            put("id", me.id)
            put("name", fit(me.name, TXT_MAX - "name=".length))
            put("fp", me.fp)
            PeerRecord.publishable(me.addresses).takeIf { it.isNotEmpty() }?.let { put("a", it.joinToString(",")) }
        }

        /** [s] cut to at most [maxBytes] of UTF-8, never in the middle of a character. */
        fun fit(s: String, maxBytes: Int): String {
            var bytes = 0
            val out = StringBuilder()
            var i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                val n = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
                if (bytes + n > maxBytes) break
                bytes += n
                out.appendCodePoint(cp)
                i += Character.charCount(cp)
            }
            return out.toString()
        }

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
            // Global IPv6 ones stay: the directory keeps those on this panel's own /64s (an IPv6-only LAN).
            val addresses = candidates.filter { !linkLocal6(it) && (PanelDirectory.isLocal(it) || PanelDirectory.prefix64(it) != null) }.take(3)
            if (addresses.isEmpty()) return null
            val text = listOf(PeerRecord.PREFIX + PeerRecord.VERSION, attrs["id"] ?: return null,
                java.net.URLEncoder.encode(attrs["name"] ?: return null, "UTF-8").replace("+", "%20"),
                addresses.joinToString(","), port.toString(), attrs["fp"] ?: return null).joinToString(" ")
            return PeerRecord.parse(text)
        }

        private fun linkLocal6(a: String) = ':' in a && a.lowercase().let { it.startsWith("fe8") || it.startsWith("fe9") || it.startsWith("fea") || it.startsWith("feb") }
    }
}
