/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.model.ViewConfig

/**
 * A subview's way back, as HA's back arrow takes it (frontend 20261125.1 `hui-root.ts` `_goBack`): to the view's
 * `back_path` in place of the subview; else back through the page's history; else, with no history (the panel started
 * on the subview), to the dashboard's root in place of the subview, or to `/` when the dashboard's first view is a
 * subview itself.
 *
 * The arrow and the host's Back key both go this way (#1001). A kiosk hides HA's header, and the arrow with it, so the
 * Back key or gesture is then the only way out of a subview, and it must never do nothing there.
 * [navigateReplace]: HA's `navigate(path, {replace: true})`. False, and nothing happens, when the view on screen isn't
 * a subview.
 */
internal fun VitroView.subviewBack(navigateReplace: (String) -> Unit): Boolean {
    val views = dashboard?.views ?: return false
    val view = views.getOrNull(currentViewIndex)?.takeIf { it.subview } ?: return false
    val backPath = sameOriginPath(view.backPath, haOrigin())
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
internal val VitroView.onSubview: Boolean get() = dashboard?.views?.getOrNull(currentViewIndex)?.subview == true

/** HA's fallback: the dashboard's root only when its first view is a real one (`route.prefix`), else `/`. */
private fun VitroView.subviewRoot(views: List<ViewConfig>): String =
    if (views.firstOrNull()?.subview == true) "/" else dashboardRoot() ?: "/"

/**
 * HA's `sanitizeNavigationPath`: [path] when it stays on Home Assistant's origin, else null (a `javascript:` or another
 * site's URL), and then the arrow goes back as if there were no `back_path`.
 */
internal fun sameOriginPath(path: String?, origin: String?): String? {
    val p = path?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return when {
        p.startsWith("http://", ignoreCase = true) || p.startsWith("https://", ignoreCase = true) ->
            p.takeIf { VitroCardContext.sameOrigin(it, origin) }
        p.startsWith("//") || p.startsWith("\\") -> null
        SCHEME.containsMatchIn(p) -> null
        else -> p
    }
}

private val SCHEME = Regex("""^[A-Za-z][A-Za-z0-9+.-]*:""")
