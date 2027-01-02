/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.net.Uri
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.OAuth
import dev.glassworks.engine.vitro.compat.VitroSupport
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.DashboardConfigRead
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaOversize
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.EnergyPanel
import dev.glassworks.engine.vitro.model.StrategyPanels
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.ImageBody
import org.json.JSONObject

// VitroEngine's URL helpers, out of VitroEngine.kt (its file ratchet, VitroGodFileRatchetTest): what a URL may say in
// logcat ([forLog]), whether two URLs are one page ([samePage], [landsOn]), a view's URL ([buildViewUrl]), and where
// Overview goes when HA sends it to its Home panel ([homeInstead]).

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

/** Even a syntactically valid custom element name can contain private text. */
internal fun logCardType(type: String): String = when {
    type in VitroSupport.CORE_CARD_TYPES || type in VitroSupport.HACS_CARD_TYPES -> type
    type.startsWith("custom:") -> "custom:other"
    else -> "unknown"
}

// batches.mjs numbers screens and device.mjs appends a/b or -<index> when splitting a batch.
private val HARNESS_SCREEN = Regex("""https?://…/vitro-harness/b[0-9]{3,}(?:[ab]|-[0-9]+)*+(?:\?…)?""")

/** A dashboard can have the same path as a test batch. Only the instrumentation run opts in. */
internal fun logDestination(url: String, parity: Boolean): String =
    if (parity) forLog(url).takeIf(HARNESS_SCREEN::matches) ?: "…" else "…"

/** HA can send arbitrary text as the error code. Keep only codes the dashboard reader and warm start recognize. */
internal fun logDashboardError(code: String): String = when (code) {
    HaDashboardClient.DISCONNECTED, HaDashboardClient.SEND_FAILED,
    HaDashboardClient.CONFIG_NOT_FOUND, DashboardConfigRead.UNREADABLE, HaOversize.CODE -> code
    else -> "other"
}

/** Keep the card type and screen together for culprits.mjs. The rest of the reason can contain dashboard data. */
internal fun fallbackLog(url: String, decision: WebFallback.Decision?, parity: Boolean = false): String {
    val destination = logDestination(url, parity)
    if (decision == null) return "Routing non-dashboard URL to fallback engine: $destination"
    val card = decision.cardType?.let { "`${logCardType(it)}`" } ?: "this view"
    return "Vitro doesn't draw $card; Home Assistant's frontend shows $destination"
}

/**
 * HA passes navigation_path to history.pushState or replaceState. Resolve against the view on screen
 * at the tap. A query alone keeps the path, and a fragment alone keeps both path and query.
 * A declared fragment on a relative path, a query or alone still uses the frontend for its listeners. Dynamic
 * actions can reach us here.
 */
internal fun navigationPath(raw: String, pageUrl: String?): String? {
    val target = ImageBody.browserUrl(raw)
    if (target.isEmpty() || target.startsWith("//") || NAV_SCHEME.containsMatchIn(target)) return null
    val path = target.substringBefore('#').substringBefore('?')
    val page = pageUrl?.let(Uri::parse)
    val current = page?.encodedPath.orEmpty().ifEmpty { "/" }
    if (path.isEmpty()) {
        if (current.startsWith("//")) return null
        val query = if (target.startsWith('#')) page?.encodedQuery?.let { "?$it" }.orEmpty() else ""
        return current + query + target
    }
    val absolute = if (path.startsWith('/')) path else current.substringBeforeLast('/') + "/" + path
    val parts = absolute.drop(1).split('/')
    val result = mutableListOf<String>()
    for ((index, part) in parts.withIndex()) {
        // The browser recognizes encoded dots too. A final dot segment leaves a directory slash.
        when (part.replace("%2e", ".", ignoreCase = true)) {
            "." -> Unit
            ".." -> if (result.isNotEmpty()) result.removeAt(result.lastIndex)
            else -> { result.add(part); continue }
        }
        if (index == parts.lastIndex) result.add("")
    }
    val rooted = result.joinToString("/", prefix = "/")
    return if (rooted.startsWith("//")) null else rooted + target.substring(path.length)
}

private val NAV_SCHEME = Regex("""^[A-Za-z][A-Za-z0-9+.-]*:""")

/** Card URLs outside HTTP(S) stay paths on HA, including other schemes such as `/javascript:…`. */
internal fun cardActionUrl(origin: String?, path: String): String? =
    if (path.startsWith("http://") || path.startsWith("https://")) path else FrontendUrls.pathOn(origin, path)

/** Decodes valid `%XX` UTF-8 byte runs without changing `+` or failing on stray `%` characters. */
internal fun decodePercentRuns(raw: String): String {
    if ('%' !in raw) return raw
    val out = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
        if (raw[i] == '%' && i + 2 < raw.length && raw[i + 1].isHex() && raw[i + 2].isHex()) {
            val bytes = java.io.ByteArrayOutputStream()
            while (i + 2 < raw.length && raw[i] == '%' && raw[i + 1].isHex() && raw[i + 2].isHex()) {
                bytes.write(raw.substring(i + 1, i + 3).toInt(16))
                i += 3
            }
            out.append(bytes.toString("UTF-8"))
        } else {
            out.append(raw[i++])
        }
    }
    return out.toString()
}

private fun Char.isHex(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

private fun containsHost(text: String, host: String): Boolean {
    var idx = text.indexOf(host)
    while (idx >= 0) {
        val after = idx + host.length
        val next = if (after < text.length) text[after] else '\u0000'
        if (next !in 'a'..'z' && next !in '0'..'9' && next != '.' && next != '-') return true
        idx = text.indexOf(host, idx + 1)
    }
    return false
}

/** Matches an island page's own HA-stripped path (`/__vitro/island/<id>`) ahead of a query, fragment, or end. */
private val ISLAND_PAGE_PATH = Regex("""^/__vitro/island/[^/?#]+(?=[?#]|$)""")

/**
 * Rewrites a URL on the island server's own loopback origin (e.g. from `hass.hassUrl('/local/x.pdf')`), a leading
 * capability prefix (`/<cap>/lovelace/1`), or an island page's own path (`/<cap>/__vitro/island/<id>#lights` or
 * `?edit=1`) to its plain HA path or query/fragment before checking for accidental leaks (#3506). Add-on ingress
 * loopback URLs stay unchanged so Supervisor's `ingress_session` cookie on `127.0.0.1` still applies.
 */
internal fun stripIslandOrigin(raw: String, server: VitroIslandServer?): String {
    var s = raw.trim()
    if (s.isEmpty() || server == null) return s
    val o = server.origin
    if (o != null && s.startsWith(o, ignoreCase = true)) {
        val rest = s.substring(o.length)
        if (rest.isEmpty()) return "/"
        if (rest[0] == '/' || rest[0] == '?' || rest[0] == '#') {
            s = if (rest[0] == '/') rest else "/$rest"
        }
    }
    s = server.withoutCap(s)
    ISLAND_PAGE_PATH.find(s)?.let { return s.substring(it.range.last + 1) }
    return s
}

/**
 * True when [raw] accidentally carries the island server's loopback origin, internal `__vitro/` path, or capability
 * token (raw, case-folded, or percent-encoded) outside the island (#3506). This prevents accidental leaks rather than
 * acting as a security boundary (cards run in the same page as the token).
 */
internal fun islandLeaks(raw: String, server: VitroIslandServer?): Boolean {
    val s = raw.trim()
    if (s.isEmpty()) return false
    val d1 = decodePercentRuns(s)
    val d2 = decodePercentRuns(d1)
    val host = server?.origin?.lowercase()?.removePrefix("http://")?.removePrefix("https://")
    val ingressHost = server?.ingressOrigin?.lowercase()?.removePrefix("http://")?.removePrefix("https://")
    val cap = server?.capPath?.removePrefix("/")?.lowercase().orEmpty()
    for (form in arrayOf(s.lowercase(), d1.lowercase(), d2.lowercase())) {
        if ("__vitro/" in form) return true
        if (host != null && containsHost(form, host)) return true
        if (ingressHost != null && containsHost(form, ingressHost)) return true
        if (cap.isNotEmpty() && cap in form) return true
    }
    return false
}

/**
 * Like [islandLeaks], except an add-on ingress page (`<ingressOrigin>/api/hassio_ingress/…`) is allowed to keep its
 * loopback origin (for the `ingress_session` cookie) while its path, query, and fragment are still checked for leaks.
 */
internal fun isLeakyTarget(raw: String, server: VitroIslandServer?): Boolean {
    val s = raw.trim()
    val ingress = server?.ingressOrigin
    if (ingress != null && s.startsWith("$ingress/api/hassio_ingress/", ignoreCase = true)) {
        return islandLeaks(s.substring(ingress.length), server)
    }
    return islandLeaks(s, server)
}

/**
 * Destination to open via `navigateInPlace` when an island document tries to load [url], or null to drop it.
 * Proxied HA documents on the island origin become plain HA paths; add-on ingress pages stay on the ingress loopback
 * origin so their `ingress_session` cookie still applies; other HTTP(S) URLs pass through unless leaky (#3506).
 */
internal fun islandLoadTarget(url: String, server: VitroIslandServer): String? {
    val haPath = server.haPath(url)
    if (haPath != null) return haPath.takeUnless { islandLeaks(it, server) }
    if (!url.startsWith("http://") && !url.startsWith("https://")) return null
    return url.takeUnless { isLeakyTarget(it, server) }
}

/**
 * Strips the island server's own origin / leading capability prefix from a card `action` payload's `navigation_path`
 * or `url_path`, returning null if either becomes empty or still accidentally carries an island address or capability.
 */
internal fun sanitizeIslandAction(action: JSONObject, server: VitroIslandServer?): JSONObject? {
    val copy = JSONObject(action.toString())
    for (key in arrayOf("navigation_path", "url_path")) {
        val raw = copy.text(key).orEmpty()
        if (raw.isEmpty()) continue
        val clean = stripIslandOrigin(raw, server)
        if (clean.isEmpty() || isLeakyTarget(clean, server)) return null
        if (clean != raw) copy.put(key, clean)
    }
    return copy
}

/**
 * Resolves an island `navigate` message's [raw] path against the current [pageUrl], turning an island-origin URL,
 * leading capability prefix, or island page path into an HA target first and dropping accidental leaks.
 */
internal fun islandNavigateTarget(raw: String, pageUrl: String?, server: VitroIslandServer?): String? {
    val clean = stripIslandOrigin(raw, server)
    if (clean.isEmpty() || isLeakyTarget(clean, server)) return null
    if (clean.startsWith("http://") || clean.startsWith("https://")) return clean
    return navigationPath(clean, pageUrl)?.takeUnless { islandLeaks(it, server) }
}

/**
 * A fragment on the native view updates its location without adding a Back entry for the same view.
 * The signed-in host adds [FrontendUrls.FLAG] on redirect, but selecting a tab drops it. Compare all
 * other query parameters verbatim, in order. Views handed to HA still use the frontend's hash listeners.
 */
internal fun sameDocumentFragment(current: String?, target: String): Boolean {
    if (current == null || '#' !in target) return false
    val from = current.substringBefore('#')
    val to = target.substringBefore('#')
    if (from == to) return true
    fun query(url: String) = url.substringAfter('?', "").split('&').filterNot { it == FrontendUrls.FLAG }.joinToString("&")
    return from.substringBefore('?') == to.substringBefore('?') && query(from) == query(to)
}

/** [a] and [b] are the same page (scheme, host, port and path), whatever their queries. */
internal fun samePage(a: String, b: String): Boolean {
    fun key(u: String) = u.substringBefore('#').substringBefore('?').trimEnd('/')
    return key(a) == key(b)
}

/**
 * Whether [target] opens what [current] shows: the same page, or the same view of [dashboard], the dashboard on screen
 * ([shown]: its origin and path). `/home` lands on `/home/0` when that view is the Home panel's first: Back to it would
 * open the page on screen again, and again (#1858 review).
 */
internal fun landsOn(target: String, current: String?, shown: Pair<String?, String?>?, dashboard: DashboardConfig?, userId: String?): Boolean {
    current ?: return false
    if (samePage(current, target)) return true
    if (shown == null || dashboard == null) return false
    val (dash, view) = LovelaceParser.parseRoute(target)
    val (curDash, curView) = LovelaceParser.parseRoute(current)
    if ((OAuth.origin(target) to dash) != shown || (OAuth.origin(current) to curDash) != shown) return false
    return dashboard.viewIndex(view, userId) == dashboard.viewIndex(curView, userId)
}

/** The view of [dashboard] that [target] (the address the panel is set to) opens, or null when it's on another one than [shown]. */
internal fun viewOf(target: String?, shown: Pair<String?, String?>?, dashboard: DashboardConfig?, userId: String?): Int? {
    val (dash, view) = LovelaceParser.parseRoute(target ?: return null)
    return if ((OAuth.origin(target) to dash) == shown) dashboard?.viewIndex(view, userId) else null
}

/**
 * [url], or the Home panel's (`/home`, [HomeDashboardStrategy.sentHome]) when it's Overview on [overviewHome]: the origin
 * whose Home Assistant sent Overview there, having no config for it and no `lovelace` dashboard (#1855).
 */
internal fun homeInstead(url: String, overviewHome: String?): String =
    url.takeUnless { overviewHome != null && OAuth.origin(it) == overviewHome && LovelaceParser.isDashboardUrl(it) && LovelaceParser.parseRoute(it).first == null }
        ?: HomeDashboardStrategy.sentHome(url) ?: url

/**
 * The address of the view at [viewPath] (its `path`, else its index) of the dashboard at [dashPath] on [origin]. The
 * single-view summary panels have no path for their view and preserve the original search string (such as `?historyBack=1`).
 * Energy keeps the view and the original search string.
 */
internal fun buildViewUrl(origin: String?, dashPath: String?, viewPath: String, currentUrl: String? = null): String? {
    if (origin.isNullOrBlank()) return null
    val search = if (dashPath in StrategyPanels.ALL) currentUrl?.substringBefore('#')?.substringAfter('?', "") else null
    val suffix = if (search.isNullOrEmpty()) "" else "?$search"
    val view = dashboardViewPath(dashPath, viewPath)
    // What an address has below the view it opens is a sidebar panel's (2027.1), and stays while that view does.
    val below = currentUrl?.takeIf { '/' in view && OAuth.origin(it) == OAuth.origin(origin) }?.let(::addressPath)?.takeIf { it.startsWith("$view/") }
    return "${origin.trimEnd('/')}/${below ?: view}$suffix"
}

/** [url]'s path as written, without the slashes around it: `wall-test/living/logs`. */
internal fun addressPath(url: String): String =
    url.substringBefore('#').substringBefore('?').substringAfter("://", "").substringAfter('/', "").trim('/')

internal fun dashboardViewPath(dashPath: String?, viewPath: String): String {
    if (dashPath != null && dashPath in StrategyPanels.SINGLE) return dashPath
    val dash = dashPath?.takeIf { it.isNotBlank() } ?: "lovelace"
    // This path comes from the dashboard config. Keep existing escapes when rebuilding the page address.
    val segment = Uri.encode(viewPath, ";:@&=+$,%")
    return "$dash/$segment"
}
