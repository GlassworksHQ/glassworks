/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

// VitroEngine's URL helpers, out of VitroEngine.kt (its file ratchet, VitroGodFileRatchetTest): what a URL may say in
// logcat ([forLog]), whether two URLs are one page ([samePage]), and a view's URL ([buildViewUrl]).

private val LOG_QUERY = Regex("""[?#][^\s"'<>]*""")

/** The island server's capability, a path segment of 32 hex digits (`VitroIslandServer.capPath`). */
private val LOG_CAPABILITY = Regex("""/[0-9a-fA-F]{32}(?![0-9a-zA-Z])""")
private val LOG_PROXIED = Regex("""/(api|local|hacsfiles|static|auth|__vitro/island|__vitro/ws)/[^\s?#"'<>]*""")

private val LOG_AUTHORITY = Regex("""\b([a-z][a-z0-9+.-]*://)[^/\s?#"'<>]+""", RegexOption.IGNORE_CASE)
private val LOG_IPV4 = Regex("""(?<![\d.])\d{1,3}(?:\.\d{1,3}){3}(?::\d+)?(?![\d.])""")
private val LOG_IPV6 = Regex("""(?<![0-9a-z:])(?:[0-9a-f]{0,4}:){2,7}[0-9a-f]{0,4}(?![0-9a-z:])""", RegexOption.IGNORE_CASE)
private val LOG_HOST = Regex("""(?<![\w.-])(?:[a-z0-9-]+\.)+[a-z][a-z0-9-]*(?::\d+)?(?![\w.-])""", RegexOption.IGNORE_CASE)

/**
 * [text] as it may go to logcat: no query or fragment (an OAuth `state`, a camera token), not the island
 * proxy's capability, no path below the proxied prefixes (entity ids, slot ids, resource names), and no Home
 * Assistant address (an origin, a host name or an IP a connection error names).
 */
internal fun forLog(text: String): String =
    text.replace(LOG_QUERY, "?…").replace(LOG_CAPABILITY, "/…").replace(LOG_PROXIED) { "/${it.groupValues[1]}/…" }
        .replace(LOG_AUTHORITY) { "${it.groupValues[1]}…" }
        .replace(LOG_IPV4, "…").replace(LOG_IPV6, "…").replace(LOG_HOST, "…")

/** [a] and [b] are the same page (scheme, host, port and path), whatever their queries. */
internal fun samePage(a: String, b: String): Boolean {
    fun key(u: String) = u.substringBefore('#').substringBefore('?').trimEnd('/')
    return key(a) == key(b)
}

internal fun buildViewUrl(origin: String?, dashPath: String?, viewPath: String): String? {
    if (origin.isNullOrBlank()) return null
    val dash = dashPath?.takeIf { it.isNotBlank() } ?: "lovelace"
    return "${origin.trimEnd('/')}/$dash/$viewPath"
}
