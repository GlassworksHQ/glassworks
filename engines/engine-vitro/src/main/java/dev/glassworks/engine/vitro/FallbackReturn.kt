/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.auth.OAuth
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * Where HA's frontend, in the fallback page, goes that takes the page back to Vitro ([VitroEngine]'s fallback host):
 * a dashboard Vitro draws ([handsBack]) or HA's back arrow on a page Vitro opened ([haBackArrow]). Pure decisions over
 * URLs; the engine passes in what it knows of its pages.
 */
internal object FallbackReturn {
    /**
     * True when [url], where Home Assistant's frontend went, is a dashboard of the page's Home Assistant ([proxyOrigin])
     * that Vitro draws itself. Not one HA's frontend had to draw ([isWebDashboard]), a sign-in's return, edit mode,
     * nor HA's Home panel ([HomeDashboardStrategy.webOnly]: a loop).
     */
    fun handsBack(url: String, proxyOrigin: String?, isWebDashboard: (String) -> Boolean): Boolean {
        val origin = OAuth.origin(url) ?: return false
        if (!VitroCardContext.sameOrigin(origin, proxyOrigin) || !LovelaceParser.isDashboardUrl(url)) return false
        // HA's own More Info dialog over the view (a script's fields): it stays HA's until the dialog closes.
        if (inFrontendWorkflow(url) || HomeDashboardStrategy.webOnly(url, null, handBack = true)) return false
        return !isWebDashboard(url)
    }

    /**
     * True when HA's back arrow left [opened], the page Vitro opened in the fallback with one (`historyBack`, as the
     * Home panel's summaries open `/light?historyBack=1`). HA's `goBack()` finds no history in the fallback's fresh page
     * (`history.state.from`), so it navigates to `/`, which HA's router sends to the user's default panel
     * (`getDefaultPanelUrlPath`: their own, the system's, else `home`). That's Back, to the view Vitro drew before, not
     * the default panel, natively or in the fallback. So: HA's page went from [opened] ([from], still that page) to a
     * dashboard's root (`/`, `/home`, `/wall`; a view, like an area HA's page opened, stays HA's), and [history] holds a
     * page Vitro draws ([drawsNatively]) to go back to. A page opened without `historyBack` has no arrow: HA's router
     * replacing it is no Back ([handsBack]'s loop).
     */
    fun haBackArrow(
        opened: String?, from: String?, url: String, proxyOrigin: String?, history: Collection<String>, drawsNatively: (String) -> Boolean,
    ): Boolean {
        if (opened == null) return false
        val query = runCatching { java.net.URI(opened).rawQuery }.getOrNull().orEmpty()
        if (query.split('&').none { it == "historyBack" || it.startsWith("historyBack=") }) return false
        if (from != null && !samePath(from, opened)) return false
        if (!isRoot(url, proxyOrigin) || samePath(url, opened)) return false
        return history.any(drawsNatively)
    }

    /**
     * [url] is a dashboard's root on the page's Home Assistant ([proxyOrigin]): where HA's router sends `/`. Not a view,
     * nor a root with HA's dialog or editor over it ([inFrontendWorkflow]): that's HA's page, open on something.
     */
    fun isRoot(url: String, proxyOrigin: String?): Boolean {
        val origin = OAuth.origin(url) ?: return false
        if (!VitroCardContext.sameOrigin(origin, proxyOrigin) || !LovelaceParser.isDashboardUrl(url)) return false
        return LovelaceParser.parseRoute(url).second.isNullOrEmpty() && !inFrontendWorkflow(url)
    }

    /** [a] and [b] are the same path on the same origin (queries and fragments aside). */
    private fun samePath(a: String, b: String): Boolean = runCatching {
        val x = java.net.URI(a)
        val y = java.net.URI(b)
        VitroCardContext.sameOrigin(OAuth.origin(a), OAuth.origin(b)) && x.path.orEmpty().trimEnd('/') == y.path.orEmpty().trimEnd('/')
    }.getOrDefault(false)

    /**
     * A sign-in callback, HA's dashboard editor or its More Info dialog (a script's fields) on the page at [url]: the
     * user is in the middle of something there, which neither a hand-back nor a reconnect's retry may reload.
     */
    fun inFrontendWorkflow(url: String): Boolean = FrontendLinks.queryParams(url).any { (k, v) ->
        k == "auth_callback" || (k == "edit" && v == "1") || (k == "more-info-entity-id" && v.isNotEmpty())
    }
}

/** Back steps a page keeps. */
private const val MAX_HISTORY = 50

/** Records [url] for back; a wall panel runs for months, so only the last [MAX_HISTORY] are kept. */
internal fun ArrayDeque<String>.rememberPage(url: String) {
    addLast(url)
    while (size > MAX_HISTORY) removeFirst()
}
