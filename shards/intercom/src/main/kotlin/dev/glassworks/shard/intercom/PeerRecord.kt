/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * What a panel publishes about itself (#2289), in its Home Assistant peer entity and, as TXT records, over DNS-SD:
 * `intercom-peer/v1 <id> <name> <addresses> <port> <fp>`, the name percent-encoded, the addresses comma-separated.
 * Home Assistant keeps a state to 255 characters, which this fits.
 */
data class PeerRecord(
    val id: String,
    val name: String,
    val addresses: List<String>,
    val port: Int,
    /** The identity key's fingerprint ([Identity.fingerprint]). */
    val fp: String,
) {
    fun format(): String = listOf(PREFIX + VERSION, id, enc(name), addresses.joinToString(","), port.toString(), fp).joinToString(" ")

    companion object {
        const val PREFIX = "intercom-peer/"
        const val VERSION = "v1"
        private val ADDRESS = Regex("^[0-9A-Fa-f.:]{2,45}$")
        private val FP = Regex("^[A-Za-z0-9_-]{43}$")

        /** A published value, or null when it isn't one this version reads (another shard's, a newer format, junk). */
        fun parse(value: String): PeerRecord? {
            val parts = value.trim().split(' ')
            if (parts.size != 6 || parts[0] != PREFIX + VERSION) return null
            val id = parts[1]; val name = parts[2]; val addrs = parts[3]; val port = parts[4]; val fp = parts[5]
            if (!Identity.ID.matches(id) || !FP.matches(fp)) return null
            val p = port.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val list = addrs.split(',').filter { ADDRESS.matches(it) }
            if (list.isEmpty()) return null
            val decoded = runCatching { URLDecoder.decode(name, "UTF-8") }.getOrNull()?.takeIf { it.isNotBlank() && it.length <= 64 } ?: return null
            return PeerRecord(id, decoded, list, p, fp)
        }

        private fun enc(s: String) = URLEncoder.encode(s.take(64), "UTF-8").replace("+", "%20")
    }
}
