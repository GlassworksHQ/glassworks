/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.auth.OAuth
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.engine.vitro.data.HaFrontend
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.blockDashboardFocus

/**
 * History, Activity, To-do lists, Calendar and a media card's player's media show over the native view on the page's session (#1736).
 * Home Assistant draws other panels.
 */
internal object NativePanels {
    /** HA's breakpoint for its narrow layout (`home-assistant-main`: `(max-width: 870px)`), CSS px. */
    const val NARROW_MAX_CSS = 870f

    /** Check a navigation without applying the initial stored selection a second time. */
    fun frontendReason(
        url: String, widthCss: Float, nowMs: Long = dev.glassworks.engine.vitro.VitroClock.now(),
        words: (String) -> String = { HaText.ui(it) },
    ): String? {
        if (TodoRoute.parse(url) != null || calendarRoute(url) || MediaRoute.parse(url) != null) return null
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

    /** Claim a panel navigation on the current Home Assistant session. */
    fun open(
        view: VitroView, url: String, widthCss: Float, origin: String?, storage: RecorderStorage, shown: () -> Unit,
        toFrontend: (String) -> Unit, moved: (String) -> Any?, back: () -> Unit,
        allowed: (panel: String) -> Boolean = { false },
    ): Boolean {
        if (origin == null || OAuth.origin(url) != origin || view.session?.haBase?.let(OAuth::origin) != origin) return false
        val media = MediaRoute.parse(url)
        if (media != null) {
            // Home Assistant's page for any other way in: the sidebar, More Info, a link.
            val ours = media.player == view.session?.browsedPlayer && allowed("media-browser") &&
                view.showMediaPanel(media) { FrontendUrls.pathOn(origin, it)?.let(toFrontend) }
            if (ours) shown() else close(view)
            return ours
        }
        if (calendarRoute(url) || TodoRoute.parse(url) != null) {
            val calendar = calendarRoute(url)
            if (!allowed(if (calendar) "calendar" else "todo")) return false
            val frontend = { path: String -> FrontendUrls.pathOn(origin, path)?.let(toFrontend); Unit }
            val opened = if (calendar) view.showCalendarPanel(url, frontend) else view.showTodoPanel(url, frontend) { moved(it) }
            if (!opened) return false
            shown()
            return true
        }
        if (!HistoryQuery.isHistory(url) && !HistoryQuery.isLogbook(url)) return false
        val w = widthCss.takeIf { it > 0f } ?: view.viewport.widthCss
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

    /** Whether [url] is on [view]'s active Home Assistant session's origin. */
    private fun sameOrigin(view: VitroView, url: String) =
        OAuth.origin(url)?.let { it == view.session?.haBase?.let(OAuth::origin) } == true

    /** Whether [url] is a folder this page browsed, for Back from Home Assistant's page. */
    fun browsed(view: VitroView, url: String) =
        sameOrigin(view, url) && MediaRoute.parse(url)?.player?.let { it == view.session?.browsedPlayer } == true

    /** Forgets the browsed player once neither [currentUrl] nor [history] holds any of its folders (#5512). */
    fun forgetBrowsedIfGone(view: VitroView, currentUrl: String?, history: Iterable<String>) {
        val session = view.session ?: return
        if (session.browsedPlayer == null) return
        if (currentUrl != null && browsed(view, currentUrl)) return
        if (history.any { browsed(view, it) }) return
        session.browsedPlayer = null
    }

    /** Whether the native panel shows over [view]. */
    fun isOpen(view: VitroView): Boolean = view.nativePanel != null

    /** Closes the native panel over [view], if one shows. */
    fun close(view: VitroView): Boolean = view.closeNativePanel()

    /** Whether [child] is part of the page under the native panel of [view], with nothing of it to be seen. */
    fun occludes(view: VitroView, child: View): Boolean {
        if (child !== view.shell && child !== view.backdrop && child !== view.overlayLayer) return false
        // The page stands beside a docked sidebar, as the panel does: it's never under the sidebar.
        val panel = view.nativePanel?.takeIf { it.hidesPage } ?: return false
        return panel.left <= child.left && panel.top <= child.top && panel.right >= child.right && panel.bottom >= child.bottom
    }

    /**
     * [close], except when [url] is another folder of the player the media page over [view] shows, on the same Home Assistant:
     * [open] moves it there. One that waits for Home Assistant's page to cover it is done, and a new one opens.
     */
    fun closeUnlessItMoves(view: VitroView, url: String) {
        val media = view.nativePanel as? MediaPanelView
        if (media == null || media.leaving || !sameOrigin(view, url) || MediaRoute.parse(url)?.player != media.player) close(view)
    }
}

/** The native panel on screen over this view, or null. */
internal abstract class NativePanelView(ctx: VitroCardContext) : LinearLayout(ctx.context) {
    abstract val sidebarPath: String
    open fun rebuildForLocale(ctx: VitroCardContext): NativePanelView? = null
    abstract fun sidebar(owner: VitroView, docked: Boolean)
    abstract fun applyBottomCover(area: android.graphics.Rect?)
    abstract fun stop()
    abstract val isLoading: Boolean

    /** Nothing of the page shows through it: a theme can give it a see-through `primary-background-color`. */
    val hidesPage: Boolean
        get() = visibility == View.VISIBLE && alpha >= 1f && (background as? ColorDrawable)?.let { Color.alpha(it.color) == 255 } == true

    /** What Labs calls the page, where it isn't a dashboard's. */
    open val pageName: String? get() = null

    /** This user's panels came, or changed. */
    open fun accessChanged(allowed: Boolean) = Unit

    /** Home Assistant's page takes over. This one stays until that one covers it. */
    var leaving = false
        protected set

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (leaving && visibility != VISIBLE && changedView !== this) {
            stop()
            post { (parent as? VitroView)?.let { if (it.nativePanel === this) it.closeNativePanel() } }
        }
    }
}

internal val VitroView.nativePanel: NativePanelView?
    get() {
        for (i in childCount - 1 downTo 0) (getChildAt(i) as? NativePanelView)?.let { return it }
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
    val ctx: VitroCardContext = cardContext(headerTheme(), viewIndex = -1) ?: return false
    val panel = if (query.isLogbook) LogbookPanelView(ctx, query, onFrontend, onNavigate, onBack, wide, reroute, worker = worker)
        else HistoryPanelView(ctx, query, onFrontend, onNavigate, onBack, wide, reroute, worker)
    panel.saveSources = saveSources
    mountPanel(panel)
    return true
}

internal fun VitroView.mountPanel(panel: NativePanelView) {
    closeNativePanel()
    closeMoreInfo()
    popUps.reset()
    addView(panel, indexOfChild(sidebar), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    blockDashboardFocus(sidebar.open)
    panel.applyBottomCover(bottomCover.area)
    sidebar.selectionChanged()
}

/** Closes the native panel, if one shows: the view under it is on screen again. True when one did. */
internal fun VitroView.closeNativePanel(): Boolean {
    val panel = nativePanel ?: return false
    panel.stop()
    removeView(panel)
    blockDashboardFocus(sidebar.open)
    sidebar.selectionChanged()
    return true
}
