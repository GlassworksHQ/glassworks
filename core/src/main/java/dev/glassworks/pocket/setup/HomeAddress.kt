/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import dev.glassworks.auth.OAuth
import dev.glassworks.discovery.HaUrls
import java.net.URI

/** The address someone types for their Home Assistant, and where it may answer. Pure. */
internal object HomeAddress {
    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    private val HOME_NAMES = listOf(".local", ".lan", ".home", ".home.arpa", ".internal", ".localdomain", ".fritz.box")

    /**
     * The addresses to try for [typed], in order, or none when it can't be one. Home Assistant's own port, 8123, is
     * tried where none was given. A bare name out on the internet is tried over https alone: over plain http anyone on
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

    /** A name or an address that only means something on the home's own network. */
    fun atHome(host: String): Boolean =
        IPV4.matches(host) || host.startsWith("[") || '.' !in host || HOME_NAMES.any { host.endsWith(it, ignoreCase = true) }

    /** [url] as someone would say it: "homeassistant.local". */
    fun shown(url: String): String = runCatching { URI(url).host }.getOrNull().orEmpty().ifEmpty { url }
}
