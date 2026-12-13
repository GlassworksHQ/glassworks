/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.VitroFailures
import dev.glassworks.engine.vitro.cards.LiveCameraFeed
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.MoreInfoRoute
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.fonts.WebFonts
import dev.glassworks.engine.vitro.clarity.BuildSplit
import dev.glassworks.engine.vitro.clarity.VitroClarity
import dev.glassworks.engine.vitro.compat.CompatChecker
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.compat.IslandCardSizes
import dev.glassworks.engine.vitro.compat.IslandFrontend
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.CardModStyle
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.CardInBrowser
import dev.glassworks.ui.Inter

/** Snapshot of Vitro's rendering telemetry for the currently active view. */
data class VitroMetrics(
    val viewTitle: String = "",
    val viewType: String = "",
    val buildTimeMs: Long = 0L,
    val nativeCoreCards: Int = 0,
    val nativeHacsCards: Int = 0,
    val webIslandCards: Int = 0,
    val subscribedEntities: Int = 0,
    val cacheHit: Boolean = false,
    /** Every card in the view that falls back to an island, with why (`CompatChecker`). */
    val islands: List<String> = emptyList(),
    /** The view's place in its dashboard; -1 before a view is built. */
    val viewIndex: Int = -1,
    /** Every card in the view that runs in an island page, `iframe` cards too, with where and why (Settings → Labs). */
    val islandCards: List<CardInBrowser> = emptyList(),
)

/**
 * Root native Android dashboard view for Vitro.
 *
 * Maintains a keep-alive cache of built views so view switches happen in ~16 ms instead of
 * tearing down and recreating cards, renders HA Sections / Masonry / Panel layouts directly
 * using native Views & Canvas, and only allocates [WebIslandCardView] when a view actually
 * contains an unrecognized `custom:*` card.
 */
class VitroView(
    context: Context,
    /** Internal so VitroViewRouting.kt, VitroViewBuilders.kt, VitroCardBuilder.kt and VitroIslandHost.kt can reach it; VitroView owns it. */
    internal val store: EntityStore,
    /** The page's own color: what shows before (and between) Home Assistants' themes. */
    private val neutralBackground: Int,
) : FrameLayout(context) {
    /** Internal so VitroViewRouting.kt, VitroViewBuilders.kt and VitroCardBuilder.kt can reach it; VitroView owns it. */
    internal val dp = resources.displayMetrics.density
    /** Internal so VitroViewBuilders.kt and VitroCardBuilder.kt can reach it; VitroView owns it. */
    internal fun px(v: Float) = (v * dp).toInt()


    private val shell = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    /**
     * The theme's backdrop when it is a picture (gradients, layers, an image): its own view under everything, on a
     * hardware layer, so the GPU rasterizes it once per size or theme and every later frame (a live value changing)
     * only composites it. Drawn on the root, it was shaded again on every frame. A solid color stays on the root with
     * this view hidden and unlayered. Internal so VitroViewRouting.kt can reach it; VitroView owns it.
     */
    internal val backdrop = View(context).apply { visibility = GONE }
    private val tabScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        visibility = GONE
    }
    private val tabBar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    /** Internal so VitroViewRouting.kt and VitroIslandHost.kt can reach it; VitroView owns it. */
    internal val contentHost = FrameLayout(context)

    /**
     * Viewport-pinned cards (`card_mod` `position: fixed`), above the scrolling content and below the More-Info sheet
     * and the connection banner. Holds one frame per built view ([ViewCache.overlayFrames]), shown and hidden with it like [contentHost].
     */
    val overlayLayer: FrameLayout = FrameLayout(context).apply {
        clipChildren = false
        clipToPadding = false
    }
    private val statusLabel = TextView(context).apply {
        textSize = 14f
        setTextColor(0xFFA1A1AA.toInt())
        gravity = Gravity.CENTER
        cssTypeface = VitroFonts.typeface(context, Inter.REGULAR, 14f)
    }

    /** One top-bar tab and the dashboard view it opens. */
    private class TabEntry(val viewIndex: Int, val label: TextView, val icon: MdiIconView?, val indicator: View, val tab: View)

    private val tabs = ArrayList<TabEntry>()
    private var moreInfo: MoreInfoSheet? = null

    /** The entity the open More Info sheet shows (to open it again in a new language). */
    private var moreInfoEntityId: String? = null
    /** The built views, in the order they were last shown, and what goes with each ([ViewCache]). Main thread. */
    internal val viewCache = ViewCache()

    /**
     * Views the user came from, newest last; [goBack] pops it. Capped at [MAX_BACK_STACK].
     * Internal so VitroViewRouting.kt and VitroViewBuilders.kt can reach it; VitroView owns it.
     */
    internal val viewBackStack = ArrayDeque<Int>()

    /**
     * HA's `notification-manager`: the toasts HA's frontend shows over the page (an update that failed after its dialog
     * closed, a tap with nothing to do, the connection lost), over the view and any sheet.
     */
    private val toasts = HaToastHost(context) { ThemeResolver.resolve(themeCatalog, darkMode, userThemeName) }

    /** HA's `disconnect-toast-mixin`: the connection-lost toast waits a second, so a quick reconnect shows nothing. */
    private val connectionLostToast = Runnable {
        toasts.show(HaToast(connectionLostMessage ?: HaText.ui("ui.notification_toast.connection_lost"), durationMs = -1L, id = CONNECTION_LOST_TOAST))
    }
    private var connectionLostMessage: String? = null

    var dashboard: DashboardConfig? = null
        private set
    /** Its setter is internal so VitroViewRouting.kt can set it; VitroView owns it. */
    var currentViewIndex: Int = 0
        internal set
    var themeCatalog: ThemeCatalog = ThemeCatalog()
        private set
    var userThemeName: String? = null
        private set
    /** Follows Android's night mode, like Home Assistant's own auto light/dark; callers can still override it. */
    var darkMode: Boolean = androidDark()
    var hideHeader: Boolean = true
        set(v) {
            if (field == v) return
            field = v
            // Only the tabs follow it: a subview keeps HA's toolbar either way (subviewBackRow, #1001), so no view rebuilds.
            updateTabVisibility()
        }
    /**
     * The dashboard's Lovelace resources. Islands load them into their page, and a card-mod-only fallback routes on
     * whether card-mod is among them, so a change rebuilds the cached views and the current one. The island server
     * reads it on its own threads (the folders its proxy forwards).
     */
    @Volatile var resourcesList: List<LovelaceResource> = emptyList()
        set(v) {
            val firstAnswer = !resourcesKnown
            resourcesKnown = true
            val held = scheduler.takeResourceHold()
            // A list equals another with the same resources; whether Bubble's modules apply changes the routes too.
            if (field == v && (field as? LovelaceResourceList)?.bubbleModules == (v as? LovelaceResourceList)?.bubbleModules) {
                // The first answer is what a held first build waited for, even when it's the empty list it assumed.
                if (firstAnswer && held != null && dashboard === held.config) renderView(held.index, forceRebuild = false, pushHistory = false)
                return
            }
            field = v
            // The islands load the resources into their page: new resources need new pages, pooled ones too.
            dropBuiltViews(keepIslands = false)
            closePooledIslands()
            // The view the page is on: the one a first build held for this answer, or the one that went to HA's
            // frontend (never the index before it, which the page never showed: tablet Vitro run 3 built it behind HA).
            val index = held?.takeIf { dashboard === it.config }?.index ?: webViewIndex ?: currentViewIndex
            dashboard?.let { renderView(index, forceRebuild = true, pushHistory = held == null) }
        }

    /**
     * Whether Home Assistant has answered for this server's Lovelace resources ([resourcesList] set since
     * [resetForServer]). Until then nothing that routes on them is decided: which cards go to an island, and whether a
     * view goes to HA's frontend ([holdFirstBuildForResourcesMs]).
     * Its setter is internal so VitroViewRouting.kt can set it; VitroView owns it.
     */
    @Volatile var resourcesKnown: Boolean = false
        internal set

    /** When each view's build runs, and the build in progress ([BuildScheduler]). Main thread. */
    internal val scheduler = BuildScheduler(this)

    /** How long a first build waits for the resources' answer ([BuildScheduler.holdFirstBuildForResourcesMs]). The engine sets it. */
    var holdFirstBuildForResourcesMs: Long
        get() = scheduler.holdFirstBuildForResourcesMs
        set(v) {
            scheduler.holdFirstBuildForResourcesMs = v
        }

    /**
     * The view the page last handed to HA's frontend ([onWebView]), until a view is built again.
     * Internal so VitroViewRouting.kt can reach it; VitroView owns it.
     */
    internal var webViewIndex: Int? = null
    /** Its setter is internal so VitroViewRouting.kt can set it; VitroView owns it. */
    var lastMetrics: VitroMetrics = VitroMetrics()
        internal set

    var onMetrics: ((VitroMetrics) -> Unit)? = null

    /**
     * Clarity's native harness while a Clarity run shows its reference dashboard ([VitroClarity], started by the
     * engine); null otherwise, and then every hook below is one null check.
     */
    internal var clarity: VitroClarity? = null
        private set

    /**
     * Where the view Clarity opens now goes in its build ([BuildSplit]): set by [VitroClarity] for one view open, null
     * otherwise, and then every hook that times the build is one null check.
     */
    internal var buildSplit: BuildSplit? = null

    /**
     * Gives the view Clarity's harness ([VitroClarity]), or takes it away (null). A harness learns each view's cards as
     * the view is built, so the views built before it (cached) are dropped: the load that attaches it renders its view
     * next (a tab-like switch or a new dashboard), built with the harness there, and none is measured without its cards.
     * Only when a harness attaches; tab switches within its run keep the cache.
     */
    internal fun attachClarity(c: VitroClarity?) {
        clarity = c
        if (c == null || viewCache.isEmpty()) return
        // The render that follows takes the islands back (the same cards), or closes them.
        dropBuiltViews(keepIslands = true)
    }

    /**
     * View [index]'s first screen has been drawn while its cards below it are still being added ([SlicedBuild]): the
     * dashboard is on screen, ahead of [onMetrics] at the build's end. A view built in one pass says nothing here.
     */
    var onFirstScreenDrawn: ((index: Int) -> Unit)? = null

    /** The view on screen is still adding its cards ([SlicedBuild]). Tests. */
    internal val buildInProgress: Boolean get() = scheduler.buildInProgress

    var onViewSelected: ((ViewConfig) -> Unit)? = null

    /**
     * Shows a view Vitro doesn't draw ([fallbackReason]: a strategy, a built-in card or row it has no renderer for, a
     * custom card an island found drawing with HA's own elements) in Home Assistant's own frontend, with the reason.
     * Such a view is never built: no empty page and no island for a card the island can't draw. Null builds every view
     * as it is (a view with no page).
     */
    var onWebView: ((ViewConfig, String) -> Unit)? = null

    /** The engine knows when a panel needs HA's editor. Prefer that reason over a generic strategy handoff. */
    internal var panelFrontendReason: ((ViewConfig) -> String?)? = null

    /**
     * The origin of the Home Assistant this dashboard is from, or null while none: an `iframe` card of a page on it goes
     * to HA's frontend ([WebFallback.haIframeReason]). The engine sets it.
     */
    var haOrigin: () -> String? = { null }

    /**
     * Why a view goes to HA's frontend for the entities it follows, or null: one that needs every entity, once this
     * Home Assistant's states are too many to follow at once (more than the socket takes in one message). The engine
     * sets it. Any thread.
     */
    @Volatile var entityReason: (ViewConfig) -> String? = { null }

    /**
     * The island cards' state across builds, and what the view learns from their reports ([IslandCoordinator]). Main
     * thread, but for what it says.
     */
    internal val islands = IslandCoordinator(this, IslandBudget.forDevice(context))

    /**
     * The most island pages one view opens on this device ([IslandCoordinator.islandBudget]): a view with more goes to
     * HA's frontend. Tests set it.
     */
    internal var islandBudget: Int
        get() = islands.islandBudget
        set(v) {
            islands.islandBudget = v
        }

    /**
     * An island found its [card] drawing with elements of HA's frontend it lacks ([tags]), in the custom cards [owners]
     * (the island's own card, or one inside it). Remembered for the session ([IslandFrontend]), so every view with such
     * a card goes to HA's frontend from now on, without drawing it again: the view on screen now, through [onWebView]
     * as any view Vitro doesn't draw, and another when it's opened. Their built trees go, islands and all: they never
     * show again. Without a page ([onWebView] null) it's only remembered, and the view stays as it is. [resources]: the
     * scripts the island was built with (a report that lands after the dashboard changed is about those).
     */
    fun cardNeedsFrontend(card: CardConfig, tags: List<String>, owners: List<String>, resources: List<LovelaceResource> = resourcesList) =
        islands.cardNeedsFrontend(card, tags, owners, resources)

    /**
     * An island's [card] answered `getCardSize()` with [size] ([IslandCardSizes]). A masonry view places its cards by
     * those sizes, as HA's does: the view on screen is laid out again (its islands kept) when the answer moves a card
     * to another column or changes how many columns stay, and other built masonry views with the card are when next
     * shown. A view that places its cards the same stays as it is.
     */
    fun islandCardSize(card: CardConfig, size: Double, generation: Int = serverGeneration) = islands.islandCardSize(card, size, generation)

    /**
     * Which Home Assistant the islands' reports are about ([IslandCoordinator.serverGeneration]): [resetForServer]
     * moves it on. The engine reads it as it builds each card's context.
     */
    val serverGeneration: Int get() = islands.serverGeneration

    /** A tab tap is about to switch views: the page records where it was, in the same history as its loads. */
    var onTabNavigation: (() -> Unit)? = null

    /**
     * The owning page's back (its one history of loads and tabs): true when it went back. A subview's back arrow
     * uses it, so the arrow and the host's back key walk the same history. Null on a view with no page.
     */
    var pageBack: (() -> Boolean)? = null

    /** The dashboard's root path on its Home Assistant (`/wall-test`, HA's `route.prefix`): [subviewBack]'s fallback. */
    var dashboardRoot: () -> String? = { null }

    /**
     * The url path of the dashboard whose config this view draws: the one on screen, even once the page has gone to
     * another (a theme change rebuilds it there). [subviewBackRow] draws the Lights panel's header by it.
     */
    var drawnDashboard: () -> String? = { null }
    var onThemeResolved: ((ResolvedTheme) -> Unit)? = null

    /**
     * The page's [VitroSession] for the Home Assistant it shows: every view build, More Info sheet and backdrop makes
     * its cards' contexts on it ([cardContext]). The engine sets it when the page's origin changes, and clears it when
     * the page goes. Main thread.
     */
    var session: VitroSession? = null

    /**
     * The page's walk generation (the engine's, bumped with each dashboard config): a view build records it in its
     * [ViewBuildTag], so an island's walk of `hass.states` reported after a new config is dropped. The engine sets it.
     */
    var walkGen: () -> Int = { 0 }

    /**
     * The context the cards of view [viewIndex] (-1: none, as More Info's) are built in, in [theme]: on the [session],
     * with the view's build tag ([ViewBuildTag]: the resources, the walk and the server now) and its [viewType]. Null
     * without a session (no page, or one that's gone): nothing builds then.
     */
    internal fun cardContext(theme: ResolvedTheme, viewIndex: Int, viewType: String? = null): VitroCardContext? {
        val s = session ?: return null
        val build = ViewBuildTag(resourcesList, viewIndex, walkGen(), serverGeneration)
        return VitroCardContext(s, CardScope(context, theme, build, viewType = viewType))
    }

    /**
     * Visibility re-checks for `time` and `user` conditions, run just after each minute boundary.
     * Internal so VitroCardBuilder.kt can reach it; VitroView owns it.
     */
    internal val periodicChecks = LinkedHashSet<PeriodicCheck>()
    /** Internal so VitroCardBuilder.kt can reach it; VitroView owns it. */
    internal val periodicTick = object : Runnable {
        override fun run() {
            runPeriodicChecks(catchUp = false)
            scheduleTick()
        }
    }

    /**
     * A web font arrived (or the stylesheets changed what a drawn family resolves to): text drawn in the fallback
     * meanwhile draws again, as the browser swaps a `font-display: swap` font in. Weakly held: the font loader lives
     * as long as the process.
     */
    private val fontListener: () -> Unit = run {
        val self = java.lang.ref.WeakReference(this)
        lateinit var listener: () -> Unit
        listener = {
            val view = self.get()
            if (view == null) WebFonts.removeListener(listener) else view.redrawForFonts()
        }
        listener
    }

    /**
     * A font arrived while this view wasn't on screen: it draws again when it's attached.
     * Internal so VitroViewRouting.kt can reach it; VitroView owns it.
     */
    internal var fontsStale = false

    /**
     * The server and resources this view last set the font loader up for.
     * Internal so VitroViewRouting.kt can reach it; VitroView owns it.
     */
    internal var fontsFor: Pair<String, List<LovelaceResource>>? = null

    init {
        WebFonts.addListener(fontListener)
        MdiIcons.init(context)
        // Keyboard focus and HA's roles for every control, while TalkBack or a keyboard is there to use them.
        VitroAccess.install(this)
        setBackgroundColor(neutralBackground)
        addView(backdrop, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        tabScroll.addView(tabBar, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        shell.addView(tabScroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        shell.addView(contentHost, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(shell, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(overlayLayer, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(statusLabel, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(toasts, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    /** While Clarity opens a view, its measure passes and their time ([BuildSplit]); one null check otherwise. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val split = buildSplit ?: return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val from = split.now()
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        split.measures++
        split.measureNs += split.now() - from
    }

    /** As [onMeasure], for its layout passes. */
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val split = buildSplit ?: return super.onLayout(changed, left, top, right, bottom)
        val from = split.now()
        super.onLayout(changed, left, top, right, bottom)
        split.layouts++
        split.layoutNs += split.now() - from
    }

    /**
     * HA's toasts sit above its dialogs: a layer added over the view after the toasts (a More Info sheet opened while
     * one shows) goes under them, so a toast on screen stays in sight until it closes.
     */
    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        if (child !== toasts && toasts.parent === this && indexOfChild(toasts) != childCount - 1) toasts.bringToFront()
    }

    /**
     * The connection to HA dropped ([message]: HA's "Connection lost. Reconnecting…") or came back (null): HA's toast
     * for it, shown a second after the drop until the connection is back, as `disconnect-toast-mixin` does.
     */
    fun setConnectionBanner(message: String?) {
        removeCallbacks(connectionLostToast)
        if (message.isNullOrBlank()) {
            connectionLostMessage = null
            toasts.show(HaToast("", durationMs = 0L, id = CONNECTION_LOST_TOAST))
            return
        }
        connectionLostMessage = message
        postDelayed(connectionLostToast, CONNECTION_LOST_DELAY_MS)
    }

    /** Shows [toast] as HA's frontend shows a toast (`showToast`), over the view and any sheet. Main thread. */
    fun showToast(toast: HaToast) = toasts.show(toast)

    /** The toasts showing (tests). */
    internal val toastMessages: List<String> get() = toasts.messages

    /**
     * Back navigation for the host's back key: closes the More-Info sheet first, then returns to the view the user
     * came from. False when there is nothing to go back to.
     */
    fun goBack(): Boolean {
        if (closeMoreInfo()) return true
        if (viewBackStack.isEmpty()) return false
        val prev = viewBackStack.removeLast()
        renderView(prev, forceRebuild = false, pushHistory = false)
        return true
    }

    fun showStatus(message: String) {
        statusLabel.text = message
        statusLabel.visibility = VISIBLE
    }

    fun hideStatus() {
        statusLabel.visibility = GONE
    }

    /**
     * A different Home Assistant server: forget the previous one's dashboard, views and resources, so none of it is
     * rebuilt with the new server's resources before the new dashboard arrives.
     */
    fun resetForServer() {
        scheduler.forgetWaits()
        islands.forgetVerdicts()
        closeMoreInfo()
        dashboard = null
        viewBackStack.clear()
        viewCache.forgetViewState()
        // Another Home Assistant: no island of this one's carries over, nor what its islands' losses decided.
        dropBuiltViews(keepIslands = false)
        closePooledIslands()
        islands.forgetServer()
        IslandCardSizes.clear()
        scheduler.dropResourceHold()
        webViewIndex = null
        resourcesList = emptyList()
        // Another server's resources are its own answer's: none is known until it comes.
        resourcesKnown = false
        // Nothing of the old server stays on screen while the new one connects: not its tabs, not its backdrop, and
        // a backdrop image still loading from it doesn't land afterwards.
        tabBar.removeAllViews()
        tabs.clear()
        tabScroll.visibility = GONE
        backdropGeneration++
        backdrop.background = null
        backdrop.visibility = GONE
        backdrop.setLayerType(LAYER_TYPE_NONE, null)
        setBackgroundColor(neutralBackground)
        themeBackdropOnly = false
    }

    /** The user's theme backdrop shows while no dashboard is on screen yet ([showThemeBackdrop]). */
    private var themeBackdropOnly = false

    /**
     * Paints the user's theme's backdrop while no dashboard is on screen yet, as a warm start's early frames do from
     * the themes it kept: a theme or a choice that arrives before the dashboard paints it again. The dashboard's views
     * paint their own once one is set. Main thread.
     */
    fun showThemeBackdrop() {
        if (dashboard != null) return
        themeBackdropOnly = true
        applyBackdrop(ThemeResolver.resolve(themeCatalog, darkMode, userThemeName))
    }

    fun setThemes(catalog: ThemeCatalog) {
        if (catalog == themeCatalog) return
        val before = themeInputs(themeCatalog, darkMode, userThemeName)
        themeCatalog = catalog
        if (dashboard == null && themeBackdropOnly) showThemeBackdrop()
        // A theme the dashboard doesn't use changed (or was added): nothing on it looks different.
        if (before != null && before == themeInputs(catalog, darkMode, userThemeName)) return
        rebuildForTheme()
    }

    /** Applies the user's selected Home Assistant theme (`frontend/get_user_data` `core.selectedTheme`). */
    fun setUserTheme(themeName: String?, dark: Boolean?) {
        val nextTheme = themeName?.takeIf { it.isNotBlank() && it != "Backend-selected" }
        // No `dark` is HA's auto: Android's mode now, never the one an earlier (or kept) choice forced.
        val nextDark = dark ?: androidDark()
        if (nextTheme == userThemeName && nextDark == darkMode) return
        val before = themeInputs(themeCatalog, darkMode, userThemeName)
        userThemeName = nextTheme
        darkMode = nextDark
        if (dashboard == null && themeBackdropOnly) showThemeBackdrop()
        // Another name for the theme already in force (a theme Home Assistant doesn't have, and the default): no change.
        if (before != null && before == themeInputs(themeCatalog, darkMode, userThemeName)) return
        rebuildForTheme()
    }

    private fun androidDark() =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /** The language, formats and time zone the built views were drawn with. */
    private var drawnLocale: Triple<FrontendLocale, String, Long>? = null

    /** How many times [setLocale] built the dashboard again (tests: a reconnect with nothing changed builds nothing). */
    internal var localeRebuilds = 0
        private set

    /**
     * The user's language or formats changed ([HaLocale]): every text, number, date and time was written with the
     * old ones, so the view is built again, as a theme change does. Each island's page loads again too: its `hass.locale`
     * and `<html lang>` are written into the page when it loads, and its bridge carries no locale, so a kept page would
     * stay in the old language. A language change is rare; a reconnect never gets here, as strings installed again
     * unchanged keep [HaText.version] as it was ([HaFrontend]).
     */
    fun setLocale(locale: FrontendLocale, timeZone: String, strings: Long) {
        val next = Triple(locale, timeZone, strings)
        if (next == drawnLocale) return
        drawnLocale = next
        if (dashboard == null) return
        localeRebuilds++
        // An open More Info sheet built its words once: it opens again in the new language.
        val reopen = moreInfoEntityId?.takeIf { moreInfo != null }
        // HA's page re-renders in place: the view stays where it was scrolled.
        val scrolledTo = currentScroll()?.scrollY ?: 0
        closeMoreInfo()
        dropBuiltViews(keepIslands = false)
        dashboard?.let { renderView(currentViewIndex, forceRebuild = true) }
        if (scrolledTo > 0) currentScroll()?.let { scrollOnLayout(it, scrolledTo) }
        reopen?.let { openMoreInfo(it) }
    }

    fun setDashboard(config: DashboardConfig, initialViewPath: String?) {
        moreInfoRequest++
        drawnLocale = Triple(HaLocale.current, HaLocale.timeZone().id, HaText.version)
        scheduler.forgetWaits()
        islands.forgetVerdicts()
        dashboard = config
        themeBackdropOnly = false
        viewBackStack.clear()
        // An island whose card is in the new config the same as before keeps its page.
        dropBuiltViews(keepIslands = true)
        val idx = resolveViewIndex(config, initialViewPath)
        rebuildTabs(config)
        renderView(idx, forceRebuild = true)
    }

    fun navigateToView(viewPath: String?): Boolean {
        val cfg = dashboard ?: return false
        val idx = resolveViewIndex(cfg, viewPath)
        renderView(idx, forceRebuild = false)
        return true
    }

    /** A more-info sheet is open, or still closing. */
    internal val moreInfoOpen: Boolean
        get() = moreInfo != null || (0 until childCount).any { getChildAt(it) is MoreInfoSheet }

    /** The loading or connecting status covers the view. */
    internal val statusShowing: Boolean get() = statusLabel.visibility == VISIBLE

    /** The view on screen's scrolling container, if it scrolls (a panel view doesn't); a subview's is under its toolbar. */
    internal fun currentScroll(): ScrollView? = viewCache[currentViewIndex].let { it as? ScrollView ?: (it as? SubviewFrame)?.scroll }

    /** The view on screen's culling (tests and measures); null with [ScrollPath.cull] off. */
    internal fun currentCull(): ViewportCull? = (currentScroll() as? ViewportCull.Scroller)?.cull

    /** Opens the view at [path] as its tab does (the page's history and location follow). False with no dashboard. */
    internal fun openViewAsTab(path: String): Boolean {
        val cfg = dashboard ?: return false
        val idx = resolveViewIndex(cfg, path)
        if (idx != currentViewIndex) onTabNavigation?.invoke()
        renderView(idx, forceRebuild = false)
        return true
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val c = clarity ?: return super.dispatchTouchEvent(ev)
        val handled = super.dispatchTouchEvent(ev)
        c.touched(ev)
        return handled
    }

    /**
     * Makes More Info modal, as HA's dialog is: while it's open, the dashboard (tabs, cards, pinned cards) takes no
     * keyboard focus and is hidden from TalkBack, and both come back when it closes.
     */
    private fun blockDashboardFocus(block: Boolean) {
        val mode = if (block) FOCUS_BLOCK_DESCENDANTS else FOCUS_AFTER_DESCENDANTS
        val a11y = if (block) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_AUTO
        for (v in listOf(shell, overlayLayer)) {
            v.descendantFocusability = mode
            v.importantForAccessibility = a11y
        }
    }

    /**
     * The connection to Home Assistant is up again: an open More Info sheet renews what it streams, and live cameras
     * (the cards' and the sheet's) try again what failed while it was down.
     */
    fun connectionRestored() {
        moreInfo?.takeIf { !it.isDismissed }?.reconnected()
        LiveCameraFeed.connectionRestored(store)
    }

    /**
     * Counts More Info requests: a script's fields lookup ([openMoreInfo]) acts only if no newer request came, nor a
     * close or a new dashboard, meanwhile.
     */
    private var moreInfoRequest = 0

    fun closeMoreInfo(): Boolean {
        moreInfoRequest++
        val sheet = moreInfo ?: return false
        moreInfo = null
        sheet.dismiss()
        return true
    }

    /** The open More Info sheet, if any (the parity harness compares its surface, #885). */
    internal val openSheet: MoreInfoSheet? get() = moreInfo

    /** The header and Lovelace's Assist action open the same panel or HA dialog over this view. */
    internal var onAssist: ((Boolean, String) -> Unit)? = null

    fun openAssist(startListening: Boolean = false, pipelineId: String = "last_used") {
        onAssist?.invoke(startListening, pipelineId)
    }

    fun openMoreInfo(entityId: String) = openMoreInfo(entityId, null)

    /**
     * Opens More Info for an entity in Home Assistant's own frontend, over the view on screen (its URL's
     * `more-info-entity-id`), with the reason Vitro's sheet can't show it as HA does ([MoreInfoRoute]), or a script
     * with fields, whose form only HA's dialog has. Its last argument is the dialog's view (`more-info-view`:
     * `history` for an Activity entry on the History tab), or null for its default. Null (a view with no page): Vitro's
     * sheet, for every entity, whose Run then never starts such a script, and whose Activity entries open nothing.
     */
    var onMoreInfoInFrontend: ((ViewConfig, String, String, String?) -> Unit)? = null

    /**
     * HA's own More Info dialog for [entityId], on its view [moreInfoView] (null: its default), in HA's frontend over the
     * view on screen ([onMoreInfoInFrontend]), for what only it has ([reason]: a logbook card entry's detail). Closes
     * an open sheet first. False when there's no page for it (no [onMoreInfoInFrontend], no view): nothing happens.
     */
    internal fun moreInfoInFrontend(entityId: String, moreInfoView: String?, reason: String): Boolean {
        val inFrontend = onMoreInfoInFrontend ?: return false
        val shown = dashboard?.views?.getOrNull(currentViewIndex) ?: return false
        closeMoreInfo()
        inFrontend(shown, entityId, reason, moreInfoView)
        return true
    }

    /** [trace]: what Clarity's harness follows of the sheet ([MoreInfoSheet.Trace]). */
    internal fun openMoreInfo(entityId: String, trace: MoreInfoSheet.Trace?) {
        val inFrontend = onMoreInfoInFrontend
        val view = dashboard?.views?.getOrNull(currentViewIndex)
        // One card context for the decisions below, resolved (theme included) only when one of them needs it.
        val cardCtx by lazy { cardContext(ThemeResolver.resolve(themeCatalog, darkMode, userThemeName), viewIndex = -1) }
        // Clarity times the sheet itself; everyone else gets HA's dialog where the sheet would draw a different one.
        if (inFrontend != null && trace == null && view != null) {
            MoreInfoRoute.handOff(entityId, store[entityId], store)?.let { reason ->
                closeMoreInfo()
                inFrontend(view, entityId, "More Info: $reason", null)
                return
            }
        }
        // A script with fields (its `get_services` entry): its form is in HA's dialog alone (#926's Run finds the same).
        if (inFrontend != null && entityId.substringBefore('.') == "script") {
            val ctx = cardCtx ?: return
            val request = ++moreInfoRequest
            dev.glassworks.engine.vitro.cards.EntityRowControls.scriptHasFields(ctx, entityId) { fields ->
                // Another entity's More Info, a close or a new dashboard since: this answer is stale.
                if (request != moreInfoRequest) return@scriptHasFields
                val shown = dashboard?.views?.getOrNull(currentViewIndex)
                if (fields == true && shown != null) {
                    closeMoreInfo()
                    inFrontend(shown, entityId, "More Info of a script with fields", null)
                } else {
                    showMoreInfo(entityId, trace)
                }
            }
            return
        }
        showMoreInfo(entityId, trace)
    }

    private fun showMoreInfo(entityId: String, trace: MoreInfoSheet.Trace?) {
        closeMoreInfo()
        moreInfoEntityId = entityId
        // HA's dialogs live outside the view: a view's `theme` never reaches them, the user's theme does (#885).
        val theme = ThemeResolver.resolve(themeCatalog, darkMode, userThemeName)
        // Its fonts are the user theme's too, as a view's cards get their own theme's.
        val cardCtx = cardContext(theme, viewIndex = -1)?.withFontFamily(VitroFonts.familyFor(theme)) ?: return
        var sheetRef: MoreInfoSheet? = null
        // A sheet that throws as it's built or opened (it guards itself once open, MoreInfoGuardFrame) opens nothing:
        // it's reported as a card's failure is, and the dashboard stays as it was.
        try {
            val sheet = MoreInfoSheet(cardCtx) {
                sheetRef?.let {
                    removeView(it)
                    if (moreInfo === it) moreInfo = null
                }
                // The dashboard takes keyboard focus again once no sheet is over it.
                if (moreInfo == null) blockDashboardFocus(false)
            }
            sheetRef = sheet
            sheet.trace = trace
            // What only HA's dialog has (an Activity entry's detail): its dialog, on the same view, over this one.
            if (onMoreInfoInFrontend != null) sheet.inFrontend = { id, moreInfoView, reason ->
                val shown = dashboard?.views?.getOrNull(currentViewIndex)
                val inFrontend = onMoreInfoInFrontend
                if (shown != null && inFrontend != null && moreInfo === sheet) {
                    closeMoreInfo()
                    inFrontend(shown, id, reason, moreInfoView.takeIf { it != "info" })
                }
            }
            // Keys stay in the sheet, as in HA's modal dialog: nothing behind it takes focus while it's open.
            blockDashboardFocus(true)
            sheet.show(entityId)
            moreInfo = sheet
            addView(sheet, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        } catch (e: Exception) {
            dev.glassworks.engine.vitro.VitroFailures.report("build", dev.glassworks.engine.vitro.cards.MoreInfoGuardFrame.TYPE, e)
            sheetRef?.let { s -> runCatching { s.dismiss() }; if (s.parent === this) removeView(s) }
            if (moreInfo === sheetRef) moreInfo = null
            moreInfoEntityId = null
            blockDashboardFocus(false)
        }
    }

    private fun resolveViewIndex(config: DashboardConfig, path: String?): Int = config.viewIndex(path, currentUserId())

    /**
     * The signed-in Home Assistant user's id (`auth/current_user`), or null while it isn't known. A view's `visible`
     * reads it: which tabs show ([applyTabVisibility]) and which view a dashboard opens on ([resolveViewIndex]).
     */
    var currentUserId: () -> String? = { null }

    /** The signed-in user changed (it arrived, or another one signed in): the tabs follow their views' `visible`. */
    fun userChanged() = applyTabVisibility(currentViewIndex)

    /**
     * HA's `hui-root` tab rules, outside edit mode: a view hidden from the signed-in user ([ViewConfig.tabHiddenFor]:
     * `visible: false`, or a `visible` list of other users) has no tab, unless it's the view on screen (reached by its
     * path). Subviews have none at all ([rebuildTabs]).
     */
    private fun applyTabVisibility(selected: Int) {
        val views = dashboard?.views ?: return
        val userId = currentUserId()
        for (t in tabs) {
            val hidden = t.viewIndex != selected && views.getOrNull(t.viewIndex)?.tabHiddenFor(userId) == true
            t.tab.visibility = if (hidden) GONE else VISIBLE
        }
    }

    /**
     * HA's toolbar behind the view tabs (`hui-root`'s `.header`, frontend 20261125.1): `--app-header-background-color`,
     * with no fallback of its own. HA's theme sets it to `--sidebar-background-color`, which it sets to
     * `--card-background-color`: the theme variable, never the card-only `--ha-card-background` or a card-mod style, so
     * a theme with transparent cards keeps its toolbar (Greptile on #952). Past those, HA's own card background.
     */
    internal fun headerBackground(theme: dev.glassworks.engine.vitro.theme.ResolvedTheme): Int =
        listOf("app-header-background-color", "sidebar-background-color", "card-background-color")
            .firstNotNullOfOrNull { ThemeResolver.parseColor(theme.vars[it]) }
            ?: if (theme.dark) 0xFF1C1C1C.toInt() else 0xFFFFFFFF.toInt()

    private fun rebuildTabs(config: DashboardConfig) {
        tabBar.removeAllViews()
        tabs.clear()
        val theme = ThemeResolver.resolve(themeCatalog, darkMode)
        tabScroll.setBackgroundColor(headerBackground(theme))
        // Like HA, subviews have no tab: they are reached by navigation and come back with their back arrow. A view
        // hidden from this user gets one, shown only while it's on screen ([applyTabVisibility]).
        config.views.forEachIndexed { idx, v ->
            if (v.subview) return@forEachIndexed
            val tab = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                tag = idx
                setOnClickListener {
                    if (idx != currentViewIndex) onTabNavigation?.invoke()
                    renderView(idx, forceRebuild = false)
                }
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(16f), px(12f), px(16f), px(9.5f))
            }
            // HA's hui-root: an icon alone for a view with one, its title too only with `show_icon_and_title`.
            val content = v.tab { HaText.ui("ui.panel.lovelace.views.unnamed_view") }
            tab.contentDescription = content.label
            val icon = content.icon?.let { name ->
                MdiIconView(context).apply { setIcon(name, theme.secondaryTextColor) }.also {
                    val gap = if (content.text != null) px(6f) else 0
                    row.addView(it, LinearLayout.LayoutParams(px(18f), px(18f)).apply { marginEnd = gap })
                }
            }
            val label = TextView(context).apply {
                text = content.text
                visibility = if (content.text == null) GONE else VISIBLE
                textSize = 13f
                cssTypeface = VitroFonts.typeface(context, Inter.MEDIUM, 13f)
                includeFontPadding = false
            }
            row.addView(label, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            tab.addView(row, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            val indicator = View(context).apply { visibility = INVISIBLE }
            tab.addView(indicator, LinearLayout.LayoutParams(MATCH_PARENT, (2.5f * dp).toInt().coerceAtLeast(1)))
            tabBar.addView(tab, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            tabs += TabEntry(idx, label, icon, indicator, tab)
        }
        applyTabVisibility(currentViewIndex)
        updateTabVisibility()
    }

    private fun updateTabVisibility() {
        val count = dashboard?.views?.count { !it.subview } ?: 0
        tabScroll.visibility = if (!hideHeader && count > 1) VISIBLE else GONE
    }

    /** Internal so VitroViewRouting.kt can reach it; VitroView owns it. */
    internal fun highlightTab(selected: Int, theme: ResolvedTheme) {
        // The strip itself follows the theme too (a light/dark switch, a cached view's own theme).
        tabScroll.setBackgroundColor(headerBackground(theme))
        applyTabVisibility(selected)
        for (t in tabs) {
            val active = t.viewIndex == selected
            val color = if (active) theme.primaryColor else theme.secondaryTextColor
            t.label.setTextColor(color)
            t.icon?.tintColor = color
            t.indicator.setBackgroundColor(theme.primaryColor)
            t.indicator.visibility = if (active) VISIBLE else INVISIBLE
        }
    }

    /**
     * Entities a build chose a card's class or size for without their state (it hadn't arrived yet).
     * Internal so VitroViewRouting.kt can reach it; VitroView owns it.
     */
    internal val guessedStates = HashSet<String>()

    /** How long a view's first build waits for its first states ([BuildScheduler.holdFirstBuildForStatesMs]). The engine sets it. */
    var holdFirstBuildForStatesMs: Long
        get() = scheduler.holdFirstBuildForStatesMs
        set(v) {
            scheduler.holdFirstBuildForStatesMs = v
        }

    /**
     * The main thread's handler: a view's own post() waits until it's attached to a window, which a page built
     * before it's shown (or in a test) may not be yet.
     * Internal so VitroViewRouting.kt and VitroIslandHost.kt can reach it; VitroView owns it.
     */
    internal val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * True when the view on screen has been built: not waiting for its first states, nor still adding its cards
     * ([SlicedBuild]). The page counts it ready then.
     */
    val currentViewBuilt: Boolean
        get() = scheduler.resourceHold == null && viewCache[currentViewIndex] != null && scheduler.building?.index != currentViewIndex

    /**
     * True when the view on screen has a tree on screen, its cards all added or still being added ([SlicedBuild]):
     * Clarity's harness counts it past HA's launch screen, as HA's masonry view is once its columns are there.
     */
    internal val currentViewOnScreen: Boolean get() = scheduler.resourceHold == null && viewCache[currentViewIndex] != null

    /**
     * The page is gone: a view waiting for its first states isn't built later (a late build would make cards, and
     * islands, nothing shows), and no guessed view is built again.
     */
    fun cancelPendingBuilds() = scheduler.cancelPending()

    // ---- Islands: one browser page per island card, open only while the card is built

    /**
     * Whether the page shows the dashboard, not the fallback's page in its place: islands run only while it does, and
     * the native cards render live changes only while it does, catching up as it shows again ([updateCardsHidden]).
     * The engine's page sets it.
     */
    var dashboardShown: Boolean = true
        set(v) {
            if (field == v) return
            field = v
            updateIslandsShown()
            updateCardsHidden()
            followPeriodicChecks()
        }

    /**
     * Whether the activity is in front (started): behind another app, or with the screen off, no island runs, none is
     * made active there, and no native card renders a live change or ticks a timer of its own; each catches up as the
     * activity starts again, before it draws ([updateCardsHidden]). The engine's page sets it from the activity's lifecycle.
     */
    var activityShown: Boolean = true
        set(v) {
            if (field == v) return
            field = v
            updateIslandsShown()
            updateCardsHidden()
            followPeriodicChecks()
        }

    /** True while [drawCurrent] draws the dashboard with the activity behind: its cards are brought up to date for it. */
    internal var drawingCurrent = false
        private set

    /**
     * Runs [draw] (a capture of the page, a notification's backdrop) with the cards on screen current: with the activity
     * behind, they wait ([updateCardsHidden]), so they catch up first and wait again after. Islands are left as they are.
     */
    fun drawCurrent(draw: () -> Unit) {
        if (activityShown || !dashboardShown) return draw()
        drawingCurrent = true
        try {
            updateCardsHidden()
            // The `time` and `user` conditions as they are now, too: their checks wait with the activity behind.
            runPeriodicChecks(catchUp = true)
            draw()
        } finally {
            drawingCurrent = false
            updateCardsHidden()
        }
    }

    /** The page is gone: every island closes, and nothing is built again. */
    fun closeIslands() = islands.closeAll()

    /**
     * Overlay [FrameLayout.LayoutParams] for a pinned card: gravity from its offsets/transform, margins in dp. Its
     * height is the card-mod `height`, else, for `position: fixed` on a card whose own `ha-card` is `height: 100%`
     * ([fillsHeight]), the viewport's: the viewport is a fixed box's containing block, so HA draws such a card as tall
     * as the screen (a tile pinned with `bottom: 24px` runs from 24 px above the top to 24 px above the bottom, its
     * content centered). Otherwise the card's own height.
     */
    internal fun pinnedLayoutParams(mod: CardModStyle, fillsHeight: Boolean = false): FrameLayout.LayoutParams {
        val viewportW = if (width > 0) width else resources.displayMetrics.widthPixels
        val viewportH = if (height > 0) height else resources.displayMetrics.heightPixels
        fun length(raw: String?, extent: Int): Int? {
            val v = raw?.trim()?.lowercase() ?: return null
            Regex("""^(-?[\d.]+)%$""").matchEntire(v)?.let { m ->
                return m.groupValues[1].toFloatOrNull()?.let { (it / 100f * extent).toInt() }
            }
            Regex("""^(-?[\d.]+)(px|dp)?$""").matchEntire(v)?.let { m ->
                return m.groupValues[1].toFloatOrNull()?.let { px(it) }
            }
            Regex("""^(-?[\d.]+)r?em$""").matchEntire(v)?.let { m ->
                return m.groupValues[1].toFloatOrNull()?.let { px(it * 16f) }
            }
            return null
        }
        val horizontal = when {
            mod.fixedCenterX -> Gravity.CENTER_HORIZONTAL
            // Both insets with a width: `left` wins, as CSS resolves it in a left-to-right page.
            mod.fixedLeft == null && mod.fixedRight != null -> Gravity.END
            else -> Gravity.START
        }
        val vertical = when {
            mod.fixedCenterY -> Gravity.CENTER_VERTICAL
            mod.fixedTop == null && mod.fixedBottom != null -> Gravity.BOTTOM
            else -> Gravity.TOP
        }
        val w = length(mod.fixedWidth, viewportW)?.takeIf { it > 0 } ?: WRAP_CONTENT
        val h = length(mod.fixedHeight, viewportH)?.takeIf { it > 0 }
            ?: if (fillsHeight && mod.fixedToViewport && mod.fixedHeight?.trim()?.lowercase() != "auto") viewportH else WRAP_CONTENT
        return FrameLayout.LayoutParams(w, h, horizontal or vertical).apply {
            if (!mod.fixedCenterY) {
                topMargin = length(mod.fixedTop, viewportH) ?: 0
                bottomMargin = length(mod.fixedBottom, viewportH) ?: 0
            }
            if (!mod.fixedCenterX) {
                marginStart = length(mod.fixedLeft, viewportW) ?: 0
                marginEnd = length(mod.fixedRight, viewportW) ?: 0
            }
        }
    }

    /**
     * Bumped by every backdrop change, so an image that loads after a newer backdrop doesn't replace it.
     * Internal so VitroViewRouting.kt can reach it; VitroView owns it.
     */
    internal var backdropGeneration = 0

    /** Internal so VitroViewRouting.kt can reach it; VitroView owns it. */
    internal fun buildViewTree(view: ViewConfig, ctx: VitroCardContext): View {
        // Panel view: single full-width card. A full-viewport island (custom panel card or iframe) fills the viewport
        // and manages its own scrolling, while a native card or container (such as `custom:mod-card` wrapping a stack)
        // keeps its content height inside a scroller so tall panels scroll instead of clipping, as HA's hui-panel-view does.
        if (view.type == "panel" && view.cards.isNotEmpty()) {
            val card = view.cards.first()
            val built = buildCard(card, ctx, fillViewport = true)
            val wrapped = wrapVisibility(card, built, ctx)
            // In a full-viewport frame or panel scroller: the cached-view switch shows and hides the container, the
            // card's conditions the card inside it, so returning to the view can't undo a hidden card.
            val frame: FrameLayout = if (built.unwrapMarginFrame() is dev.glassworks.engine.vitro.cards.IslandCard) {
                FrameLayout(context).apply { addView(wrapped, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
            } else {
                PanelScrollView(context).apply {
                    // hui-empty-state-card sets both :host and ha-card to height: 100%. Keep tall content scrollable.
                    isFillViewport = card.hasPanelEmptyState()
                    isVerticalScrollBarEnabled = false
                    addView(wrapped, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
            }
            // A panel subview keeps HA's toolbar, its back arrow, header hidden or not (#1001); the card fills the rest.
            if (!view.subview) return frame
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(subviewBackRow(view, ctx), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            }
        }

        val scroll = ViewportCull.Scroller(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        // Columns and grid sections draw only the cards near the viewport: the render thread walks only those ([ViewportCull]).
        // The scroller holds its culling, and nothing else does: a view dropped or rebuilt takes it along.
        if (ScrollPath.cull) {
            val cull = ViewportCull(scroll)
            scroll.cull = cull
            scroll.setOnScrollChangeListener { _, _, _, _, _ -> cull.onScrolled() }
            // The scroller's size; the columns and grid sections tell their own layouts ([ViewportCull.columns]).
            scroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> cull.onLayout() }
        }
        val widthDp = (resources.displayMetrics.widthPixels / dp).toInt()

        val layoutCard = view.layoutCardType
        val container: View = when {
            view.isSectionsLayout -> buildSectionsView(view, ctx, widthDp)
            view.type == "sidebar" -> buildSidebarLayout(view.cards, ctx, widthDp)
            // layout-card as the view's own layout: the same layouts as the card, with the view's `layout:`.
            layoutCard != null -> LayoutCardView(ctx, layoutViewCard(view), { child ->
                // A pinned card (card-mod `position: fixed`) goes to the overlay. Its host stays in the layout as an
                // empty slot, as in HA: a grid cell, or a place (and its card size) in the column placement.
                // A hidden card's slot goes with it.
                if (pinIfFixed(child, ctx)) {
                    wrapVisibility(child, LayoutCardView.PinnedSlot(context), ctx)
                } else {
                    wrapVisibility(child, buildCard(child, ctx, false), ctx).also { v ->
                        // Clarity sees each card by its index in the view's config (a layout-break builds nothing).
                        clarity?.cardBuilt(scheduler.buildingIndex, view.cards.indexOfFirst { it === child }, child, v)
                        startCamerasEarly(v)
                    }
                }
            }, widthDp)
            else -> buildMasonryLayout(view.cards, ctx, widthDp)
        }
        // layout-card's views draw no badges, and a sections view draws its own in its header ([buildSectionsView]).
        val withBadges = if (view.badges.isNotEmpty() && layoutCard == null && !view.isSectionsLayout) {
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(buildBadgeBar(view.badges, ctx), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = px(8f)
                    bottomMargin = px(8f)
                })
                addView(container, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        } else {
            container
        }
        scroll.addView(withBadges, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // A subview keeps HA's toolbar, its back arrow, even with the kiosk's header hidden (#1001): fixed, as HA's.
        return if (view.subview) SubviewFrame(context, subviewBackRow(view, ctx), scroll) else scroll
    }

    /** The cards' hardware layers and their budget ([LayerPool]). Main thread. */
    internal val layerPool = LayerPool(context)

    /** Tests: a card of their own for a config (one that throws), before Vitro's; null for Vitro's. */
    internal var testCards: ((CardConfig, VitroCardContext) -> View?)? = null

    // ---- Periodic visibility re-checks (`time` and `user` conditions) ----

    /**
     * Seconds of the day that `time` conditions start or end at off the minute (`08:00:30`), per check.
     * Internal so VitroCardBuilder.kt can reach it; VitroView owns it.
     */
    internal val checkBoundaries = HashMap<PeriodicCheck, List<Int>>()

    /** Asks for the window's surface again when Android dropped it and the screen stopped changing (#1318). */
    private val surfaceRecovery = SurfaceRecovery(this)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        surfaceRecovery.attach()
        tidyMoreInfo()
        scheduleTick()
        // Back on screen after fonts changed elsewhere, or after another dashboard took the font loader (which drops
        // the loads this view was waiting for, with no notice): build again, taking the loader back.
        val retired = fontsFor?.let { !WebFonts.isConfiguredFor(it.first, it.second) } == true
        if (fontsStale || retired) rebuildForFonts()
    }

    override fun onDetachedFromWindow() {
        surfaceRecovery.detach()
        removeCallbacks(periodicTick)
        super.onDetachedFromWindow()
        // A detach can cut a sheet's exit short (its animation is cancelled, so it never calls back): finish it here.
        tidyMoreInfo()
    }

    /**
     * Removes every More Info sheet that's closed or closing and sets the dashboard's focus and TalkBack state from
     * whether a live sheet is still open. Safe to run any number of times.
     */
    private fun tidyMoreInfo() {
        if (moreInfo?.isDismissed == true) moreInfo = null
        for (i in childCount - 1 downTo 0) {
            val child = getChildAt(i)
            if (child is MoreInfoSheet && child !== moreInfo && child.isDismissed) removeViewAt(i)
        }
        blockDashboardFocus(moreInfo != null)
    }

    companion object {
        /** HA's `CONNECTION_LOST_TOAST_ID`, and how long a drop lasts before its toast shows. */
        private const val CONNECTION_LOST_TOAST = "connection-lost"
        private const val CONNECTION_LOST_DELAY_MS = 1_000L

        /**
         * How long a rebuilt view keeps scrolling back to where it was while its islands report their heights.
         * Internal so VitroViewRouting.kt can reach it; VitroView owns it.
         */
        internal const val RESTORE_SCROLL_MS = 5_000L

        /**
         * How far down a masonry or sections view its first pass builds ([buildMasonryLayout], [sectionSlices]), as a share
         * of the viewport's height: HA's card sizes only estimate a card's height, so a little more than the screen, not
         * to leave its foot empty.
         */
        internal const val FIRST_SCREEN_SHARE = 1.25

        /** [card] or a card inside it (a stack, a grid) plays a camera live (`camera_view: live`). */
        internal fun playsLiveVideo(card: CardConfig): Boolean =
            card.raw.optString("camera_view") == "live" || card.childCards.any(::playsLiveVideo)

        /** Internal so VitroViewRouting.kt and VitroIslandHost.kt can reach it; VitroView owns it. */
        internal const val TAG = "Glassworks.Vitro"
        /** Internal so VitroCardBuilder.kt can reach it; VitroView owns it. */
        internal const val PERIODIC_CHECK_MS = 60_000L
        /** Internal so VitroCardBuilder.kt can reach it; VitroView owns it. */
        internal const val DEFAULT_FADE_MS = 300L

        /** A badge's text: `name · state` when the name shows, else the formatted state (`21.5 °C`, `Closed`). */
        fun badgeText(badge: CardConfig, s: EntityState?): String {
            val raw = badge.raw
            val configured = badge.name(s)?.ifEmpty { null }
            val name = configured ?: s?.displayName ?: badge.entity.orEmpty()
            val showName = raw.optBoolean("show_name", configured != null)
            val showState = raw.optBoolean("show_state", true)
            val state = s?.formattedState() ?: "…"
            return when {
                showName && showState -> "$name · $state"
                showName -> name
                else -> state
            }
        }

        /**
         * A badge's two lines as HA 2026 draws them: `(name, state)`. The name is null unless `show_name` is on
         * (or a `name` is set); the state is null when `show_state: false`.
         */
        fun badgeLines(badge: CardConfig, s: EntityState?): Pair<String?, String?> {
            val raw = badge.raw
            val configured = badge.name(s)?.ifEmpty { null }
            val showName = raw.optBoolean("show_name", configured != null)
            val showState = raw.optBoolean("show_state", true)
            val name = if (showName) configured ?: s?.displayName ?: badge.entity.orEmpty() else null
            // `show_state: false` hides the state even when no name shows (an icon-only badge).
            val state = if (showState) s?.formattedState() ?: "…" else null
            return name to state
        }

        /** HA's badge icon colors: green for home and locked, red for unlocked, sensor blue, grey when inactive. */
        fun badgeIconColor(theme: ResolvedTheme, s: EntityState?): Int {
            if (s == null) return theme.stateIconColor
            return when (s.domain) {
                "person", "device_tracker" -> if (s.state == "home") HOME_GREEN else theme.stateInactiveColor
                "lock" -> when (s.state) {
                    "locked" -> HOME_GREEN
                    "unlocked", "open" -> UNLOCKED_RED
                    else -> theme.stateIconColor
                }
                "binary_sensor" -> if (s.state == "on") theme.activeColor("binary_sensor") else theme.stateInactiveColor
                "sensor" -> SENSOR_BLUE
                else -> if (s.isActive) theme.activeColor(s.domain) else theme.stateIconColor
            }
        }

        const val HOME_GREEN = 0xFF4CAF50.toInt()
        const val UNLOCKED_RED = 0xFFF44336.toInt()
        const val SENSOR_BLUE = 0xFF03A9F4.toInt()
        /** Internal so VitroViewRouting.kt can reach it; VitroView owns it. */
        internal const val MAX_BACK_STACK = 16
    }
}

/** Vertical scroller for a native panel view's single card so tall content scrolls instead of clipping at the viewport. */
internal class PanelScrollView(context: Context) : android.widget.ScrollView(context)
