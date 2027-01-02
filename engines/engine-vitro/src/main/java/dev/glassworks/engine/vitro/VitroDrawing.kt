/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.CardInBrowser
import dev.glassworks.engine.Drawing
import dev.glassworks.engine.ViewDrawing
import dev.glassworks.engine.vitro.compat.BubbleFallback
import dev.glassworks.engine.vitro.compat.CompatChecker
import dev.glassworks.engine.vitro.compat.CompatEntry
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.icons.IconSets
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.scripts.ScriptCards
import dev.glassworks.engine.vitro.ui.VitroMetrics

/**
 * What Vitro tells Settings → Labs about the page ([dev.glassworks.engine.Engine.drawing]): the view on screen as it
 * was built, with its islands, or why HA's frontend shows the page; and each view of the dashboard as its config says.
 */
internal object VitroDrawing {
    /** What a page that isn't a dashboard is called on the Labs page. */
    const val NOT_A_DASHBOARD = "Not a dashboard"
    /** Why: the part after "Vitro doesn't draw". */
    const val PAGES = "pages other than dashboards"
    /** What a dashboard Vitro leaves whole to HA's frontend is called there. */
    const val THIS_DASHBOARD = "This dashboard"

    /** A page that isn't one of the panel's Home Assistant dashboards (HA's settings, a card's link). */
    val NOT_A_DASHBOARD_PAGE = ViewDrawing(NOT_A_DASHBOARD, frontend = PAGES)

    /** Why a whole dashboard goes to HA's frontend, after "Vitro doesn't draw" (a strategy's has its own, [WebFallback.dashboardReason]). */
    const val ADMIN_ONLY = "a dashboard only administrators can open, so Home Assistant picks what this user sees"
    const val NO_CONFIG = "a dashboard Home Assistant has no saved config for"
    fun configFailed(code: String) = "a dashboard whose config Home Assistant couldn't read ($code)"
    const val EVERY_ENTITY = "a card that needs every entity, and this Home Assistant has more than Vitro can load at once"

    /** [view]'s name as people know it: its title, else its path, else its place. */
    fun name(view: ViewConfig): String = view.title.ifBlank { view.path?.ifBlank { null } ?: "View ${view.index + 1}" }

    /** The view [metrics] reports as built: drawn by Vitro, with the cards that run in island pages. */
    fun built(view: ViewConfig?, metrics: VitroMetrics): ViewDrawing =
        ViewDrawing(
            view?.let(::name) ?: metrics.viewTitle.ifBlank { "View ${metrics.viewIndex + 1}" },
            islands = metrics.islandCards.map { it.copy(why = plain(it.why)) },
            subview = view?.subview == true,
            hidden = view?.hidden == true,
        )

    /** Vitro leaves the view at [index] of the dashboard on screen to HA's frontend, for [reason]. */
    fun frontend(view: ViewConfig, reason: String) =
        ViewDrawing(name(view), frontend = plain(reason), subview = view.subview, hidden = view.hidden)

    /**
     * [view] as its config says Vitro draws it, from the same reasons the view's build reads ([dev.glassworks.engine.vitro.ui.fallbackReason]),
     * except what only the running dashboard knows: the rows auto-entities matches now, an icon set that can't be read, and
     * a custom card an island found drawing with HA's own elements. Those show once the view is open. [learned]: what this
     * page knows beyond the config ([dev.glassworks.engine.vitro.ui.ViewChecks], and what the session learned). Any thread.
     */
    fun planned(view: ViewConfig, scripts: IslandScripts, budget: Int, haOrigin: String?, learned: (ViewConfig) -> String?): ViewDrawing {
        val frontend = view.webFallbackReason ?: learned(view) ?: WebFallback.haIframeReason(view, haOrigin)
            ?: IslandBudget.reason(view, scripts, budget) ?: BubbleFallback.reason(view, scripts)
        if (frontend != null) return ViewDrawing(name(view), frontend = plain(frontend), subview = view.subview, hidden = view.hidden)
        return ViewDrawing(name(view), islands = CompatChecker.islands(view, scripts, iframes = true).map(::card), subview = view.subview, hidden = view.hidden)
    }

    /** An island card for Labs: where it sits, and why in words without the checker's Markdown. */
    fun card(entry: CompatEntry) = CardInBrowser(entry.path, plain(entry.verdict.reasons.joinToString("; ")))

    /** [reason] as Labs shows it: the checker writes names in Markdown code spans (`` `map` ``), which a settings row shows raw. */
    fun plain(reason: String): String = reason.replace("`", "")

    /**
     * Labs includes subviews and `visible: false` views even though they have no tab. Views hidden from [userId] by a
     * per-user `visible` list stay off the list unless already on screen. Keep [shown] at [shownIndex] and compute
     * the other routes when Labs first reads the list ([planned]).
     */
    fun of(
        shown: ViewDrawing?, shownIndex: Int, dashboard: DashboardConfig?, userId: String?,
        scripts: IslandScripts, budget: Int, haOrigin: String?, learned: (ViewConfig) -> String?,
    ): Drawing {
        val shownView = dashboard?.views?.firstOrNull { it.index == shownIndex }
        val current = if (shown != null && shownView != null) {
            shown.copy(subview = shownView.subview, hidden = shownView.tabHiddenFor(userId))
        } else shown
        return Drawing(current, IconSets::unreadSets, ScriptCards.provider != null) {
            dashboard?.views.orEmpty()
                .filter { v -> (v.index == shownIndex && current != null) || !v.hiddenFromUser(userId) }
                .map { v -> if (v.index == shownIndex && current != null) current else planned(v, scripts, budget, haOrigin, learned) }
        }
    }
}
