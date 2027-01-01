/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

/**
 * The hosts in what someone typed under Trusted HTTP addresses. Gecko and [dev.glassworks.engine.TrustedPages] compare hosts on
 * any port, so of a whole address (`http://192.0.2.20:8080/stream`) only `192.0.2.20` counts.
 */
object TrustedHosts {
    private val BETWEEN = Regex("[,;\\s]+")
    private val NAME = Regex("[A-Za-z0-9_]([A-Za-z0-9_.-]*[A-Za-z0-9_])?")
    private val IPV6 = Regex("\\[[0-9A-Fa-f:.]+]")

    /** Each typed address's host, in order and once, or null when one of them isn't an address. */
    fun parse(typed: String): List<String>? =
        typed.split(BETWEEN).filter { it.isNotEmpty() }.map { host(it) ?: return null }.distinct()

    /** The hosts among what was saved, also by a version that took anything. */
    fun saved(value: String): List<String> = value.split(BETWEEN).filter { it.isNotEmpty() }.mapNotNull(::host).distinct()

    private fun host(address: String): String? {
        val authority = address.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
        if (authority.startsWith("[")) return (authority.substringBefore(']') + "]").takeIf(IPV6::matches)
        val port = authority.substringAfter(':', "")
        if (port.any { !it.isDigit() }) return null
        return authority.substringBefore(':').takeIf(NAME::matches)
    }
}
