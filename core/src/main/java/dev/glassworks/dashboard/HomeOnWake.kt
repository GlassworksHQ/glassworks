/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dashboard

import dev.glassworks.auth.FrontendUrls

/**
 * "Return to the dashboard on wake" ([dev.glassworks.KioskPrefs.homeOnWake], off by default): when the screen comes back
 * on after it was off, the page goes back to the panel's dashboard ([dev.glassworks.KioskPrefs.url]), so whoever walks
 * up next sees the dashboard and not the view, history or settings page the last person left open.
 *
 * It decides where to go, and nothing else: MainActivity says when the screen came back on, and leaves it alone while
 * something woke the screen to show itself (a notification's view, an urgent notification, a test's dashboard).
 * Pure JVM.
 */
object HomeOnWake {
    /**
     * Where the page should go now that the screen is back on: [home], or null to stay. Null when the page isn't
     * Home Assistant's frontend on the dashboard's origin (setup, sign-in, an address off Home Assistant: those
     * have their own way back), and when it is on the dashboard already: on [home], or on [landed], where the
     * frontend took [home] by itself ([lands]).
     *
     * [current] is the page's address now, [home] the dashboard's, [base] Home Assistant's.
     */
    fun target(current: String?, home: String, base: String?, landed: String? = null): String? {
        if (current == null || home.isEmpty()) return null
        if (!FrontendUrls.sameOrigin(current, home) || FrontendUrls.isAuthorizePage(current, base)) return null
        if (samePage(current, home)) return null
        if (landed != null && FrontendUrls.sameOrigin(landed, home) && samePage(current, landed)) return null
        return home
    }

    /**
     * Whether Home Assistant's frontend can have taken the dashboard to [url] by itself. It moves a dashboard with no
     * view in its address to its first view (`/dashboard-hall` → `/dashboard-hall/0`), and its root to the default
     * dashboard (`/` → `/lovelace/0`), so the page is rarely at [home] itself. MainActivity keeps the last such address
     * after it loads the dashboard or goes back to it, until someone touches the screen, and gives it to [target].
     */
    fun lands(url: String?, home: String, base: String?): Boolean {
        if (url == null || home.isEmpty()) return false
        if (!FrontendUrls.sameOrigin(url, home) || FrontendUrls.isAuthorizePage(url, base)) return false
        val h = path(home) ?: return false
        val p = path(url) ?: return false
        return h == "/" || p == h || p.startsWith("$h/")
    }

    /**
     * The same page: path and query, without the `external_auth=1` the app adds to every load, a trailing slash or a
     * fragment. Query parameters count in any order (HA's `?edit=1` is another page).
     */
    internal fun samePage(a: String, b: String): Boolean {
        val ka = key(a) ?: return false
        return ka == key(b)
    }

    private fun path(url: String): String? = runCatching {
        (java.net.URI(url).rawPath ?: "").trimEnd('/').ifEmpty { "/" }
    }.getOrNull()

    private fun key(url: String): String? = runCatching {
        val u = java.net.URI(url)
        val path = (u.rawPath ?: "").trimEnd('/').ifEmpty { "/" }
        val query = u.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() && it != FrontendUrls.FLAG }.sorted()
        if (query.isEmpty()) path else path + "?" + query.joinToString("&")
    }.getOrNull()
}
