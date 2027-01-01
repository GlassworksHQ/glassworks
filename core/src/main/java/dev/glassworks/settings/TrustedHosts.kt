/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import java.net.Inet6Address
import java.net.InetAddress
import java.util.Locale

/**
 * The hosts in what someone typed under Trusted HTTP addresses. Gecko and [dev.glassworks.engine.TrustedPages] compare hosts on
 * any port, so of a whole address (`http://192.0.2.20:8080/stream`) only `192.0.2.20` counts. Gecko compares letter by letter
 * with the address as it writes it: in lower case, and IPv6 in its shortest form.
 */
object TrustedHosts {
    private val BETWEEN = Regex("[,;\\s]+")
    private val NAME = Regex("[A-Za-z0-9_]([A-Za-z0-9_.-]*[A-Za-z0-9_])?")
    private val IPV6 = Regex("\\[[0-9A-Fa-f:.]+]")

    /** Each typed address's host, in order and once, or null when one of them isn't an address. This is what gets saved. */
    fun parse(typed: String): List<String>? =
        typed.split(BETWEEN).filter { it.isNotEmpty() }.map { host(it) ?: return null }.distinct()

    /**
     * The hosts in what was saved. A version before this one saved anything, and trusted only what was a host by itself: still so,
     * or an update would trust more than before. Saved again in the dialog, a whole address counts.
     */
    fun saved(value: String): List<String> = value.split(',').map { it.trim() }.filter { NAME.matches(it) || IPV6.matches(it) }.distinct()

    private fun host(address: String): String? {
        val authority = address.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
        if (authority.startsWith("[")) return (authority.substringBefore(']') + "]").takeIf(IPV6::matches)?.let(::shortest)
        val port = authority.substringAfter(':', "")
        if (port.any { !it.isDigit() }) return null
        return authority.substringBefore(':').takeIf(NAME::matches)?.lowercase(Locale.ROOT)
    }

    /** `[2001:DB8:0:0::1]` as `[2001:db8::1]` (RFC 5952), or null when it isn't an address. Nothing is looked up: it's a number. */
    private fun shortest(ipv6: String): String? {
        val bytes = runCatching { InetAddress.getByName(ipv6) as? Inet6Address }.getOrNull()?.address ?: return null
        val parts = (0 until 16 step 2).map { ((bytes[it].toInt() and 0xff) shl 8) or (bytes[it + 1].toInt() and 0xff) }
        var from = -1
        var length = 1 // a single zero isn't worth shortening
        for (i in parts.indices) {
            val n = parts.drop(i).takeWhile { it == 0 }.size
            if (n > length) { from = i; length = n }
        }
        fun hex(some: List<Int>) = some.joinToString(":") { it.toString(16) }
        return if (from < 0) "[${hex(parts)}]" else "[${hex(parts.take(from))}::${hex(parts.drop(from + length))}]"
    }
}
