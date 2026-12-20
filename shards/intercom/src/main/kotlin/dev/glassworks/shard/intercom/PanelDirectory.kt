/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import java.net.InetAddress

/**
 * The other panels this one can call and take calls from (#2289), merged by panel id from three sources:
 * - **paired** by hand ([Paired]): the key the person confirmed is the trust anchor; only the address follows the
 *   other sources when the same id shows up there;
 * - **Home Assistant** (the peer entities, read through the panel's sign-in): authenticated, so it wins over DNS-SD
 *   on both the fingerprint and the addresses; a disagreement is logged once per panel;
 * - **this network** (DNS-SD): trusted on its published fingerprint alone (local-network trust).
 *
 * Only local addresses count (RFC 1918, link-local, unique local IPv6): a panel never rings for the internet.
 * Thread-safe.
 */
class PanelDirectory(private val me: () -> String, private val log: (String) -> Unit = {}) {
    enum class Via { NETWORK, HOME_ASSISTANT, PAIRED }

    /** A panel paired by hand, as kept in the shard's prefs. */
    data class Paired(val id: String, val name: String, val publicKey: ByteArray, val addresses: List<String>, val port: Int) {
        val fp: String get() = Identity.fingerprint(publicKey)
    }

    /** A panel as the Call list, the allowlist and Home Assistant's name target see it. */
    data class Entry(val id: String, val name: String, val addresses: List<String>, val port: Int, val fp: String, val via: Set<Via>)

    private var network: List<PeerRecord> = emptyList()
    private var ha: List<PeerRecord> = emptyList()
    private var paired: List<Paired> = emptyList()
    private val disagreed = HashSet<String>()

    @Synchronized fun network(records: List<PeerRecord>) { network = records }
    @Synchronized fun homeAssistant(records: List<PeerRecord>) { ha = records }
    @Synchronized fun paired(list: List<Paired>) { paired = list }

    /** Panels removed by hand: never listed or trusted again, however they're found, until they're paired again. */
    @Volatile private var revoked: Set<String> = emptySet()
    @Synchronized fun revoked(ids: Set<String>) { revoked = ids }

    /** Every other panel, by name. */
    @Synchronized fun entries(): List<Entry> {
        val mine = me()
        val ids = (paired.map { it.id } + ha.map { it.id } + network.map { it.id }).distinct().filter { it != mine && it !in revoked }
        return ids.mapNotNull(::entry).sortedBy { it.name.lowercase() }
    }

    private fun entry(id: String): Entry? {
        val p = paired.firstOrNull { it.id == id }
        val h = ha.firstOrNull { it.id == id }
        val n = network.firstOrNull { it.id == id }
        if (h != null && n != null && h.fp != n.fp && disagreed.add(id)) {
            log("panel ${id.take(4)}…: Home Assistant and this network publish different keys; trusting Home Assistant's")
        }
        val via = buildSet {
            if (p != null) add(Via.PAIRED)
            if (h != null) add(Via.HOME_ASSISTANT)
            if (n != null) add(Via.NETWORK)
        }
        val source = h ?: n
        val addresses = (source?.addresses ?: p?.addresses).orEmpty().filter(::local)
        if (addresses.isEmpty()) return null
        return Entry(
            id = id,
            name = source?.name ?: p!!.name,
            addresses = addresses,
            port = source?.port ?: p!!.port,
            fp = p?.fp ?: h?.fp ?: n!!.fp,
            via = via,
        )
    }

    /** The fingerprint to trust for [id], or null for a panel we don't know. */
    @Synchronized fun trustedFp(id: String): String? = entries().firstOrNull { it.id == id }?.fp

    /** Whether a call from [id] may come from [address]: one of that panel's local addresses. */
    @Synchronized fun from(id: String, address: String): Boolean =
        local(address) && entries().firstOrNull { it.id == id }?.addresses?.any { same(it, address) } == true

    /** What Home Assistant's `target` names: one panel, several with that name, or none. */
    sealed class Found {
        data class One(val entry: Entry) : Found()
        data class Several(val names: List<String>) : Found()
        object None : Found()
    }

    @Synchronized fun byName(name: String): Found {
        val all = entries()
        val exact = all.filter { it.name == name.trim() }
        val matches = exact.ifEmpty { all.filter { it.name.equals(name.trim(), ignoreCase = true) } }
        return when (matches.size) {
            0 -> Found.None
            1 -> Found.One(matches.single())
            else -> Found.Several(matches.map { it.name })
        }
    }

    /** Paired panels whose address another source now knows differently: what to save again. */
    @Synchronized fun pairedToRefresh(): List<Paired> = paired.mapNotNull { p ->
        val now = (ha.firstOrNull { it.id == p.id } ?: network.firstOrNull { it.id == p.id }) ?: return@mapNotNull null
        val addresses = now.addresses.filter(::local)
        if (addresses.isEmpty() || (addresses == p.addresses && now.port == p.port)) null
        else p.copy(addresses = addresses, port = now.port)
    }

    /** The /64 prefixes of this panel's own global IPv6 addresses ([own]). */
    @Volatile private var ownPrefixes: Set<String> = emptySet()

    /** This panel's addresses now: a global IPv6 address on one of their /64s is on this LAN too. */
    fun own(addresses: List<String>) {
        ownPrefixes = addresses.mapNotNull(::prefix64).toSet()
    }

    /**
     * Whether [address] is on this panel's network: [isLocal], or a global IPv6 address on one of this panel's own
     * /64s. An IPv6-only LAN numbers its panels with global addresses (SLAAC), and they're as local as RFC 1918.
     */
    fun local(address: String): Boolean = isLocal(address) || prefix64(address)?.let { it in ownPrefixes } == true

    companion object {
        /** The first 64 bits of an IPv6 address, as hex; null for anything else. */
        fun prefix64(address: String): String? {
            val a = parse(address) ?: return null
            if (a.address.size != 16) return null
            return a.address.copyOfRange(0, 8).joinToString("") { "%02x".format(it) }
        }

        /** RFC 1918, IPv4 link-local, IPv6 link-local and unique local addresses. */
        fun isLocal(address: String): Boolean {
            val a = parse(address) ?: return false
            return a.isSiteLocalAddress || a.isLinkLocalAddress ||
                (a.address.size == 16 && (a.address[0].toInt() and 0xfe) == 0xfc)
        }

        /** Whether two address literals are the same address: compared as bytes, so `2001:db8::1` is `2001:DB8:0::1`. */
        fun same(a: String, b: String): Boolean {
            val x = parse(a) ?: return normal(a) == normal(b)
            return x == parse(b)
        }

        /** An address as a literal, without an IPv6 zone. Never looks a name up. */
        fun normal(address: String): String = address.substringBefore('%').trim()

        private fun parse(address: String): InetAddress? {
            val a = normal(address)
            if (a.isEmpty() || !a.all { it.isDigit() || it in "abcdefABCDEF.:" }) return null
            return runCatching { InetAddress.getByName(a) }.getOrNull()
        }
    }
}
