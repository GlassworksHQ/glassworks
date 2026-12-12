/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import dev.glassworks.auth.OAuth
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

    /**
     * Why HA's frontend shows [url] rather than a native panel, or null when Vitro draws it. HA's History and Logbook panels at
     * any [widthCss] (its sources pane beside the results wider than [NARROW_MAX_CSS], once HA's words for the pane are
     * in), and only for entity targets: a device, area, floor or label resolves through registries the native panel
     * doesn't read yet. A date
     * outside ECMAScript's format ([HistoryQuery.foreignDate]) is the browser's to read. Targets HA's frontend has
     * shown ([frontendTargets]; null: unknown, so they count as shown) are its too: its stored source filters
     * ([FrontendHistoryTargets]) may apply to them, which Vitro can't see; so is a URL without targets once it has
     * shown any (HA opens that on its stored targets).
     */
    fun frontendReason(
        url: String, widthCss: Float, frontendTargets: FrontendHistoryTargets? = null,
        nowMs: Long = dev.glassworks.engine.vitro.VitroClock.now(), words: (String) -> String = { HaText.ui(it) },
    ): String? {
        if (!HistoryQuery.isHistory(url) && !HistoryQuery.isLogbook(url)) return "not a panel Vitro draws"
        val q = HistoryQuery.of(url, nowMs)
        if (q.targets.keys.any { it != "entity_id" }) return "the ${panelName(q)} panel's device, area, floor or label targets"
        // The Logbook with nothing picked streams the whole home's activity: over a day of it (thousands of rows an hour
        // on a busy home, about 1.5 KB each, LogbookStreamProbe) is HA's frontend's, before anything streams. Picked
        // entities stay native at any length (LogbookPanelView's budget is the net under them).
        if (q.isLogbook && q.targetCount == 0 && q.endMs - q.startMs > HOME_WIDE_MAX_MS) return "the whole home's logbook over more than a day"
        if (widthCss > NARROW_MAX_CSS && HaFrontend.CONFIG_KEYS.any { words(it).isEmpty() }) return "the sources pane's words (HA's config fragment) not loaded yet"
        if (q.foreignDate) return "a ${panelName(q)} date outside the ECMAScript format, which the browser reads its own way"
        if (frontendTargets?.shown(url, q) != false) return "targets HA's frontend showed, which its stored sources may narrow or fill in"
        return null
    }

    /** A home-wide Logbook range longer than this is HA's frontend's ([frontendReason]): a day. */
    const val HOME_WIDE_MAX_MS = 24L * 3_600_000L

    private fun panelName(q: HistoryQuery) = if (q.isLogbook) "Logbook" else "History"

    /**
     * HA's frontend is at [url] (the fallback page's location): a History or Logbook page's targets go in [view]'s app's
     * record.
     */
    fun sawFrontend(view: View, url: String) {
        if (HistoryQuery.isHistory(url) || HistoryQuery.isLogbook(url)) FrontendHistoryTargets.of(view.context).saw(url)
    }

    /**
     * Shows [url] natively over [view] when Vitro draws it at [widthCss] ([frontendReason]), and [url], the view's
     * session and the page's client ([origin]: null without one) are on one Home Assistant: true then. Another HA's
     * History page would read this one's recorder through this one's session. [toFrontend] opens a path in HA's
     * frontend, [moved] takes the panel's new path (replacing the page's location), [back] is the back arrow.
     */
    fun open(
        view: VitroView, url: String, widthCss: Float, origin: String?, toFrontend: (String) -> Any?, moved: (String) -> Any?, back: () -> Unit,
    ): Boolean {
        if (origin == null || OAuth.origin(url) != origin || view.session?.haBase?.let(OAuth::origin) != origin) return false
        // Not laid out yet (the panel's first page): the screen's width, which the page will have.
        val w = widthCss.takeIf { it > 0f } ?: view.resources.displayMetrics.let { it.widthPixels / it.density }
        val now = dev.glassworks.engine.vitro.VitroClock.now()
        return frontendReason(url, w, FrontendHistoryTargets.of(view.context), now) == null &&
            view.showRecorderPanel(url, now, { toFrontend(it) }, { moved(it) }, back, wide = w > NARROW_MAX_CSS,
                reroute = { path -> frontendReason(origin + path, w, FrontendHistoryTargets.of(view.context)) })
    }

    /** Whether the native panel shows over [view]. */
    fun isOpen(view: VitroView): Boolean = view.nativePanel != null

    /** Closes the native panel over [view], if one shows. */
    fun close(view: VitroView): Boolean = view.closeNativePanel()
}

/** The native panel on screen over this view, or null. */
internal val VitroView.nativePanel: RecorderPanelView?
    get() = (0 until childCount).map { getChildAt(it) }.filterIsInstance<RecorderPanelView>().lastOrNull()

/**
 * Shows HA's History or Logbook panel for [url] over this view (#1736), in its theme, on its session. False without a session
 * (nothing to read the history with): the caller hands the page to HA's frontend then.
 */
internal fun VitroView.showRecorderPanel(
    url: String, nowMs: Long, onFrontend: (String) -> Unit, onNavigate: (String) -> Unit, onBack: () -> Unit, wide: Boolean = false,
    reroute: (path: String) -> String? = { null },
    logbookWorker: java.util.concurrent.Executor = LogbookPanelView.WORKER,
): Boolean {
    val ctx: VitroCardContext = cardContext(ThemeResolver.resolve(themeCatalog, darkMode, userThemeName), viewIndex = -1) ?: return false
    closeNativePanel()
    closeMoreInfo()
    val query = HistoryQuery.of(url, nowMs)
    val panel = if (query.isLogbook) LogbookPanelView(ctx, query, onFrontend, onNavigate, onBack, wide, reroute, worker = logbookWorker)
        else HistoryPanelView(ctx, query, onFrontend, onNavigate, onBack, wide, reroute)
    addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    return true
}

/** Closes the native panel, if one shows: the view under it is on screen again. True when one did. */
internal fun VitroView.closeNativePanel(): Boolean {
    val panel = nativePanel ?: return false
    panel.stop()
    removeView(panel as View)
    return true
}
