/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.StrategyPanels
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.navigationPath

/**
 * A subview's way back, as HA's back arrow takes it (frontend 20261125.1 `hui-root.ts` `_goBack`): to the view's
 * `back_path` in place of the subview; else back through the page's history; else, with no history (the panel started
 * on the subview), to the dashboard's root in place of the subview, or, when the dashboard's first view is a subview
 * itself, to HA's root ([subviewRoot]).
 *
 * The arrow and the host's Back key both go this way (#1001). A kiosk hides HA's header, and the arrow with it, so the
 * Back key or gesture is then the only way out of a subview, and it must never do nothing there.
 * [navigateReplace]: HA's `navigate(path, {replace: true})`. False, and nothing happens, when the view on screen isn't
 * a subview.
 */
internal fun VitroView.subviewBack(navigateReplace: (String) -> Unit): Boolean {
    if (!onSubview) return false
    val views = dashboard?.views ?: return false
    val view = views.getOrNull(currentViewIndex)?.takeIf { it.subview } ?: return false
    val backPath = sameOriginPath(view.backPath, haOrigin(), session?.pageUrl())
    val pageBack = pageBack
    when {
        backPath != null -> navigateReplace(backPath)
        // A page's own history is the one back walks: this view's stack mirrors it, and replaying that after the
        // page's is exhausted would revisit views already gone back through.
        pageBack != null -> if (!pageBack()) navigateReplace(subviewRoot(views))
        viewBackStack.isNotEmpty() -> goBack()
        else -> navigateReplace(subviewRoot(views))
    }
    return true
}

/** The view on screen is a subview: Back always has somewhere to go ([subviewBack]). */
internal val VitroView.onSubview: Boolean
    get() = dashboard?.views?.getOrNull(currentViewIndex)?.subview == true &&
        (drawnDashboard() !in StrategyPanels.SINGLE || StrategyPanels.historyBack(session?.pageUrl().orEmpty()))

/**
 * HA's fallback: the dashboard's root only when its first view is a real one (`route.prefix`), else Home Assistant's
 * root, `navigate("/", {replace})`, which opens the user's default panel ([dev.glassworks.engine.vitro.RootPanel]). When
 * that's the dashboard on screen, whose first view is this subview, Back would open it again and never leave it: then,
 * or while the default isn't known, it's the Home panel.
 */
private fun VitroView.subviewRoot(views: List<ViewConfig>): String {
    if (views.firstOrNull()?.subview != true) return dashboardRoot() ?: HOME
    val root = haOrigin()?.let { sidebar.rootLeadsTo("$it/") } ?: return HOME
    return if (LovelaceParser.parseRoute(root).first == drawnDashboard()) HOME else "/"
}

private const val HOME = "/home"

/**
 * HA's `sanitizeNavigationPath` and the navigation after it, as a browser resolves the path: the path on Home
 * Assistant's origin that [path] names, else null (a `javascript:` or another site's URL), and then the arrow goes back
 * as if there were no `back_path`. HA keeps a path when `new URL(path, origin).origin` is HA's, then `navigate` puts it
 * in the history, which resolves a relative path against the current page. As in WHATWG's URL parser, tabs and newlines go, and
 * leading and trailing controls and spaces; `\` is `/`; a scheme is any case (`HTTP://`); and the controls left are
 * percent-encoded, never refused. The result is always a path (`/…`), which Vitro navigates to on HA's origin
 * ([dev.glassworks.web.FrontendUrls.pathOn] refuses a control character, so one left in would end Back with nothing
 * loaded).
 */
internal fun sameOriginPath(path: String?, origin: String?, pageUrl: String? = null): String? {
    val p = path?.filterNot { it == '\t' || it == '\n' || it == '\r' }?.trim { it <= ' ' }?.replace('\\', '/')
        ?.takeIf { it.isNotEmpty() } ?: return null
    val haScheme = origin?.substringBefore(':')?.lowercase()
    val scheme = SCHEME.find(p)?.value?.dropLast(1)?.lowercase()
    val afterScheme = scheme?.let { p.substring(it.length + 1) }
    val absolute = when {
        // HA's own scheme with no host (`http:view`) is also relative.
        scheme == haScheme && afterScheme?.startsWith("//") == false -> return navigationPath(afterScheme, pageUrl)
        scheme == "http" || scheme == "https" -> "$scheme:$afterScheme"
        scheme != null -> return null
        // Scheme-relative: HA's scheme, with the host the path names.
        p.startsWith("//") -> "${haScheme ?: return null}:$p"
        else -> return navigationPath(p, pageUrl)
    }
    if (!absolute.substringAfter(':').startsWith("//") || !VitroCardContext.sameOrigin(absolute, origin)) return null
    val afterHost = absolute.substringAfter("://")
    val at = afterHost.indexOfFirst { it == '/' || it == '?' || it == '#' }
    return percentEncoded(rooted(if (at < 0) "/" else afterHost.substring(at)))
}

/** [path] from HA's root: a `?` or `#` alone, or a path without a leading `/`, goes under `/`. */
private fun rooted(path: String): String = if (path.startsWith("/")) path else "/$path"

/**
 * WHATWG's path percent-encode set, but for `?` and `#`, which end the path: controls, space, `"`, `<`, `>`, `` ` ``,
 * `{` and `}`.
 */
private fun percentEncoded(path: String): String = buildString {
    for (c in path) {
        if (c.code < 0x20 || c.code == 0x7f || c in " \"<>`{}") append('%').append(HEX[c.code shr 4]).append(HEX[c.code and 15])
        else append(c)
    }
}

private const val HEX = "0123456789ABCDEF"

private val SCHEME = Regex("""^[A-Za-z][A-Za-z0-9+.-]*:""")
