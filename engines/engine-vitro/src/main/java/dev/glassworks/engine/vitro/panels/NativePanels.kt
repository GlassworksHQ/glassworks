/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import dev.glassworks.auth.OAuth
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.engine.vitro.data.HaFrontend
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView

/**
 * The pages of HA's frontend that Vitro draws itself, other than dashboards (#1736): HA's History and Logbook panels in their narrow
 * and wide layouts with the sources pane. A page shows over the native view, as More Info's sheet does, on
 * the page's session; any other page stays HA's frontend's.
 */
internal object NativePanels {
    /** Home leaves area views and Other devices unexpanded for admins, so HA can open the registry dialog in place. */
    fun frontendReason(view: ViewConfig, isAdmin: Boolean): String? {
        if (!isAdmin || !view.strategy) return null
        val strategy = view.raw.optJSONObject("strategy") ?: return null
        if (!strategy.optBoolean("home_panel")) return null
        return when (strategy.opt("type")) {
            "home-other-devices" -> "Home's Other devices view (HA opens Assign area in place for admins)"
            "home-area" -> "Home's area view (HA opens Edit area in place for admins)"
            else -> null
        }
    }

    /** HA's breakpoint for its narrow layout (`home-assistant-main`: `(max-width: 870px)`), CSS px. */
    const val NARROW_MAX_CSS = 870f

    /** Check a navigation without applying the initial stored selection a second time. */
    fun frontendReason(
        url: String, widthCss: Float, nowMs: Long = dev.glassworks.engine.vitro.VitroClock.now(),
        words: (String) -> String = { HaText.ui(it) },
    ): String? {
        if (!HistoryQuery.isHistory(url) && !HistoryQuery.isLogbook(url)) return "not a panel Vitro draws"
        return frontendReason(HistoryQuery.of(url, nowMs), widthCss, words)
    }

    fun frontendReason(q: HistoryQuery, widthCss: Float, words: (String) -> String = { HaText.ui(it) }): String? {
        if (q.targets.keys.any { it != "entity_id" }) return "the ${panelName(q)} panel's device, area, floor or label targets"
        // The Logbook with nothing picked streams the whole home's activity: over a day of it (thousands of rows an hour
        // on a busy home, about 1.5 KB each, LogbookStreamProbe) is HA's frontend's, before anything streams. Picked
        // entities stay native at any length (LogbookPanelView's budget is the net under them).
        if (q.isLogbook && q.targetCount == 0 && q.endMs - q.startMs > HOME_WIDE_MAX_MS) return "the whole home's logbook over more than a day"
        if (widthCss > NARROW_MAX_CSS && HaFrontend.CONFIG_KEYS.any { words(it).isEmpty() }) return "the sources pane's words (HA's config fragment) not loaded yet"
        if (q.foreignDate) return "a ${panelName(q)} date outside the ECMAScript format, which the browser reads its own way"
        return null
    }

    /** A home-wide Logbook range longer than this is HA's frontend's ([frontendReason]): a day. */
    const val HOME_WIDE_MAX_MS = 24L * 3_600_000L

    private fun panelName(q: HistoryQuery) = if (q.isLogbook) "Logbook" else "History"

    /** Claim a recorder navigation. Until the read completes neither panel has issued a query. */
    fun open(
        view: VitroView, url: String, widthCss: Float, origin: String?, storage: RecorderStorage, shown: () -> Unit,
        toFrontend: (String) -> Unit, moved: (String) -> Any?, back: () -> Unit,
    ): Boolean {
        if (!HistoryQuery.isHistory(url) && !HistoryQuery.isLogbook(url)) return false
        if (origin == null || OAuth.origin(url) != origin || view.session?.haBase?.let(OAuth::origin) != origin) return false
        val w = widthCss.takeIf { it > 0f } ?: view.resources.displayMetrics.let { it.widthPixels / it.density }
        val now = dev.glassworks.engine.vitro.VitroClock.now()
        val initial = HistoryQuery.of(url, now)
        if (initial.foreignDate || initial.targets.keys.any { it != "entity_id" }) return false
        storage.mount(origin) { prefs ->
            val query = prefs?.applyTo(initial)
            if (query == null || frontendReason(query, w) != null ||
                !view.showRecorderPanel(url, now, { FrontendUrls.pathOn(origin, it)?.let(toFrontend) }, { moved(it) }, back, wide = w > NARROW_MAX_CSS,
                    query = query, reroute = { path -> frontendReason(origin + path, w) },
                    saveSources = { edit, done -> storage.write(origin, edit, done) })) {
                toFrontend(url)
            } else shown()
        }
        return true
    }

    /** Whether the native panel shows over [view]. */
    fun isOpen(view: VitroView): Boolean = view.nativePanel != null

    /** Closes the native panel over [view], if one shows. */
    fun close(view: VitroView): Boolean = view.closeNativePanel()
}

/** The native panel on screen over this view, or null. */
internal val VitroView.nativePanel: RecorderPanelView?
    get() {
        for (i in childCount - 1 downTo 0) (getChildAt(i) as? RecorderPanelView)?.let { return it }
        return null
    }

/**
 * Shows HA's History or Logbook panel for [url] over this view (#1736), in its theme, on its session. False without a session
 * (nothing to read the history with): the caller hands the page to HA's frontend then.
 */
internal fun VitroView.showRecorderPanel(
    url: String, nowMs: Long, onFrontend: (String) -> Unit, onNavigate: (String) -> Unit, onBack: () -> Unit, wide: Boolean = false,
    reroute: (path: String) -> String? = { null },
    query: HistoryQuery = HistoryQuery.of(url, nowMs),
    worker: java.util.concurrent.Executor = LogbookPanelView.WORKER,
    saveSources: (RecorderEdit, (RecorderPreferences?) -> Unit) -> Unit = { _, done -> done(null) },
): Boolean {
    val ctx: VitroCardContext = cardContext(ThemeResolver.resolve(themeCatalog, darkMode, userThemeName), viewIndex = -1) ?: return false
    closeNativePanel()
    closeMoreInfo()
    popUps.reset()
    val panel = if (query.isLogbook) LogbookPanelView(ctx, query, onFrontend, onNavigate, onBack, wide, reroute, worker = worker)
        else HistoryPanelView(ctx, query, onFrontend, onNavigate, onBack, wide, reroute, worker)
    panel.saveSources = saveSources
    addView(panel, indexOfChild(sidebar), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    panel.applyBottomCover(bottomCover.area)
    sidebar.refresh()
    return true
}

/** Closes the native panel, if one shows: the view under it is on screen again. True when one did. */
internal fun VitroView.closeNativePanel(): Boolean {
    val panel = nativePanel ?: return false
    panel.stop()
    removeView(panel as View)
    sidebar.refresh()
    return true
}
