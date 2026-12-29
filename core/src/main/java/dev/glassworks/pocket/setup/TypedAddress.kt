/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import dev.glassworks.auth.OAuth
import dev.glassworks.discovery.HaUrls
import dev.glassworks.i18n.Catalog
import java.net.InetAddress
import java.net.URI

/** The address someone types for their Home Assistant, and where it may answer. Pure. */
internal object TypedAddress {
    private val T = Catalog("onboarding")

    /** Check the original input before origin parsing drops the path. Keep bare names bare and never echo user info. */
    fun serverPart(typed: String): String? {
        val text = typed.trim()
        val bare = !text.startsWith("http://", true) && !text.startsWith("https://", true)
        val uri = runCatching { URI(if (bare) "http://$text" else text) }.getOrNull() ?: return null
        if ((uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") && uri.rawQuery == null && uri.rawFragment == null) return null
        val host = uri.rawAuthority?.substringAfterLast('@') ?: return null
        if (bare && host.endsWith(':')) return null // A different scheme, such as ftp://.
        return if (bare) host else "${uri.scheme}://$host"
    }

    fun serverHint(typed: String) = serverPart(typed)?.let { T("onboarding.serverAddress", "address" to it) }

    fun serverCandidates(typed: String) = if (serverPart(typed) == null) candidates(typed) else emptyList()

    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    private val HOME_NAMES = listOf(".local", ".lan", ".home", ".home.arpa", ".internal", ".localdomain", ".fritz.box")

    /**
     * The addresses to try for [typed], in order, or none when it can't be one. Home Assistant's own port, 8123, is
     * tried where none was given. A bare name or address out on the internet is tried over https alone: over plain http anyone on
     * the way could read the password, so that takes typing "http://".
     */
    fun candidates(typed: String): List<String> {
        val text = typed.trim()
        val origin = HaUrls.normalize(text) ?: return emptyList()
        val uri = URI(origin)
        val host = uri.host
        val scheme = text.substringBefore("://", "").lowercase()
        val port = runCatching { URI(if (scheme.isEmpty()) ("http://" + text) else text).port }.getOrDefault(-1)
        fun at(scheme: String, port: Int) = scheme + "://" + host + if (port > 0) ":$port" else ""
        val ha = HaUrls.DEFAULT_PORT
        val all = when {
            scheme.isNotEmpty() -> listOf(at(scheme, port)) + if (port > 0) emptyList() else listOf(at(scheme, ha))
            atHome(host) && port > 0 -> listOf(at("http", port), at("https", port))
            atHome(host) -> listOf(at("http", ha), at("https", ha), at("http", 0))
            port > 0 -> listOf(at("https", port))
            else -> listOf(at("https", 0), at("https", ha))
        }
        return all.mapNotNull(OAuth::origin).distinct()
    }

    /** A name or an address that only means something on the home's own network, or on a VPN into it. */
    fun atHome(host: String): Boolean {
        if (IPV4.matches(host) || host.startsWith("[")) {
            // A literal: Java reads it and asks no DNS server.
            val at = runCatching { InetAddress.getByName(host.removeSurrounding("[", "]")) }.getOrNull() ?: return false
            val b = at.address.map { it.toInt() and 0xff }
            return at.isLoopbackAddress || at.isLinkLocalAddress || at.isSiteLocalAddress ||
                (b.size == 4 && b[0] == 100 && b[1] in 64..127) || // carrier-grade NAT's range, which Tailscale uses too
                (b.size == 16 && b[0] and 0xfe == 0xfc) // unique local
        }
        return '.' !in host || HOME_NAMES.any { host.endsWith(it, ignoreCase = true) }
    }

    /** Only a network's own mDNS knows it, which Android asks from 12 on ([dev.glassworks.platform.PlatformApi.resolvesLocalNames]). */
    fun localName(url: String): Boolean = shown(url).endsWith(".local", ignoreCase = true)

    /** [url] as someone would say it: "homeassistant.local". */
    fun shown(url: String): String = runCatching { URI(url).host }.getOrNull().orEmpty().ifEmpty { url }
}
