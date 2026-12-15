/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

/**
 * Which paths are a dashboard's view, for a shard (#2489): what [dev.glassworks.shard.PanelControls.showView] may show
 * and what [dev.glassworks.shard.ShardEvent.ViewChanged] may say. An allowlist: the default dashboard (`lovelace`)
 * and the dashboards Home Assistant lists, never its own pages (settings, developer tools, add-ons, the profile, sign
 * in, its API, files), and nothing a browser would read another way (a query, a fragment, `..`, an escape).
 */
object ViewPaths {
    /** Home Assistant's own pages: refused even when a dashboard list says otherwise. */
    private val RESERVED = setOf(
        "config", "developer-tools", "hassio", "profile", "auth", "api", "local", "media", "media-browser",
        "_my_redirect", "onboarding", "static", "frontend_latest", "frontend_es5", "hacsfiles", "logout",
    )

    /** The default dashboard's path, which Home Assistant doesn't list. */
    const val DEFAULT = "lovelace"

    /** Letters, digits, `-`, `_` and `.` in each segment, as dashboards' and views' paths are. */
    private val SEGMENT = Regex("^[A-Za-z0-9_.-]{1,100}$")

    /** At most the dashboard and its view. */
    private const val MAX_SEGMENTS = 2

    /** Whether [path] is a view of the dashboard `lovelace` or one of [dashboards] (their url_paths). */
    fun allowed(path: String, dashboards: Collection<String>): Boolean {
        if (!path.startsWith("/") || path.length > 200) return false
        val segments = path.removePrefix("/").removeSuffix("/").split('/')
        if (segments.size > MAX_SEGMENTS) return false
        if (segments.any { !SEGMENT.matches(it) || it == "." || it == ".." }) return false
        val dashboard = segments.first()
        if (dashboard in RESERVED) return false
        return dashboard == DEFAULT || dashboard in dashboards
    }

    /**
     * The view [url] shows, as a path without its address, query or fragment, when it's [allowed]; null for anything
     * else: Home Assistant's own pages, or a URL that won't parse. The caller checks [url] is on the panel's own Home
     * Assistant.
     */
    fun of(url: String?, dashboards: Collection<String>): String? {
        if (url == null) return null
        val path = runCatching { java.net.URI(url).rawPath }.getOrNull()?.takeIf { it.length > 1 } ?: return null
        return path.removeSuffix("/").takeIf { allowed(it, dashboards) }
    }
}
