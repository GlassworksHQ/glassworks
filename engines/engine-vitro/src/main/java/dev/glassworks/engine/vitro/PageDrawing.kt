/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.auth.OAuth
import dev.glassworks.engine.Drawing
import dev.glassworks.engine.ViewDrawing
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.panels.nativePanel
import dev.glassworks.engine.vitro.scripts.ScriptCards
import dev.glassworks.engine.vitro.ui.DashboardThemes
import dev.glassworks.engine.vitro.ui.VitroMetrics
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.fallbackReason
import dev.glassworks.engine.vitro.ui.gaveUpReason
import dev.glassworks.engine.vitro.ui.learnedViewReason
import dev.glassworks.engine.vitro.ui.viewChecks

/**
 * What a page of Vitro's shows and who draws it, for Settings → Labs ([dev.glassworks.engine.Engine.drawing]): the native
 * view last built, or what HA's frontend shows in its place. [user]: the signed-in user's id. [onPanelsHa]: whether an address
 * is on the panel's own Home Assistant. [displayed]: the dashboard on screen, its origin and path. Main thread.
 */
internal class PageDrawing(
    private val vitroView: VitroView,
    private val dashboards: FrontendDashboards,
    private val user: () -> String?,
    private val onPanelsHa: (String) -> Boolean,
    private val displayed: () -> Pair<String?, String?>?,
) {
    /** The native view last built ([VitroView.onMetrics]) and its place, shown again when HA's frontend hands the page back. */
    private var nativeDrawn: ViewDrawing? = null
    private var nativeIndex = -1

    /**
     * What the fallback shows in the dashboard's place, and why ([frontend]), or null while the native view shows.
     * [frontendIndex]: the view of the dashboard on screen it is, or -1 for a page or a dashboard Vitro leaves whole.
     */
    private var frontendDrawn: ViewDrawing? = null
    private var frontendIndex = -1

    /** What Settings → Labs shows ([Engine.drawing]). Made on the main thread when the page changes, read on any. */
    @Volatile var drawing: Drawing = Drawing(null, cardScripts = ScriptCards.provider != null)
        private set

    /** The native view [m] tells of was built. */
    fun built(m: VitroMetrics) {
        nativeDrawn = VitroDrawing.built(vitroView.dashboard?.views?.firstOrNull { it.index == m.viewIndex }, m)
        nativeIndex = m.viewIndex
        publish()
    }

    /** Another dashboard comes: the view last built was the old one's. Shown from the next [publish]. */
    fun forgetNative() {
        nativeDrawn = null
        nativeIndex = -1
    }

    /** HA's frontend has the page, for [why]; [index]: the view it draws, or -1. */
    fun frontend(why: ViewDrawing, index: Int) {
        frontendDrawn = why
        frontendIndex = index
        publish()
    }

    /** The native view has the page again. */
    fun native() {
        if (frontendDrawn != null || drawing.shown !== nativeDrawn) {
            frontendDrawn = null
            publish()
        }
    }

    /** A new [drawing] from what the page shows now. Main thread. */
    fun publish() {
        val front = frontendDrawn
        val panelName = if (front == null) vitroView.nativePanel?.pageName else null
        if (panelName != null) {
            drawing = Drawing(ViewDrawing(panelName), cardScripts = ScriptCards.provider != null)
            return
        }
        val index = if (front != null) frontendIndex else nativeIndex
        // A dashboard HA's frontend draws whole, or a page that isn't one, has no views of Vitro's to list.
        val dashboard = if (front != null && frontendIndex < 0) null else vitroView.dashboard
        val view = vitroView
        // Labs asks later, on a thread of its own, so with themes of its own.
        val (catalog, dark, profile) = Triple(view.themeCatalog, view.darkMode, view.userThemeName)
        val env = view.viewport.mediaEnv()
        val checks by lazy { DashboardThemes(catalog, dark, profile, env).let { own -> view.viewChecks { own } } }
        drawing = VitroDrawing.of(
            front ?: nativeDrawn, index, dashboard, user(), IslandScripts.of(view.resourcesList), view.islandBudget,
            runCatching { view.haOrigin() }.getOrNull(),
        ) { v -> checks.decision(v)?.reason ?: view.gaveUpReason(v) ?: view.learnedViewReason(v) }
    }

    /**
     * HA's frontend went to [url] and keeps the page (it isn't handed back to Vitro): Labs says what it shows now, not
     * why the page first went there ([frontendAt]).
     */
    fun followFrontend(url: String) {
        val (drawn, index) = frontendAt(url) ?: return
        if (drawn == frontendDrawn && index == frontendIndex) return
        frontendDrawn = drawn
        frontendIndex = index
        publish()
    }

    /**
     * What HA's frontend shows at [url], with the place of the view in the dashboard on screen (or -1): a page that
     * isn't one of the panel's dashboards, a dashboard Vitro leaves whole, or a view of the dashboard on screen Vitro
     * sends there. Null keeps what Labs says: a dialog or the editor over the page, or a place Vitro can't tell.
     */
    private fun frontendAt(url: String): Pair<ViewDrawing, Int>? {
        if (FallbackReturn.inFrontendWorkflow(url)) return null
        val origin = OAuth.origin(url)
        if (origin == null || !LovelaceParser.isDashboardUrl(url) || !onPanelsHa(url)) return VitroDrawing.NOT_A_DASHBOARD_PAGE to -1
        val (dash, view) = LovelaceParser.parseRoute(url)
        dashboards.why(origin to dash)?.let { return wholeDashboard(it) to -1 }
        if (displayed() != (origin to dash)) return null
        val d = vitroView.dashboard ?: return null
        val v = d.views.getOrNull(d.viewIndex(view, user())) ?: return null
        return vitroView.fallbackReason(v)?.let { VitroDrawing.frontend(v, it) to v.index }
    }
}

/** A dashboard Vitro leaves whole to HA's frontend, for [reason]. */
internal fun wholeDashboard(reason: String) = ViewDrawing(VitroDrawing.THIS_DASHBOARD, frontend = VitroDrawing.plain(reason))
