/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Region
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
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
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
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
import dev.glassworks.engine.vitro.theme.ProfileTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.ui.Inter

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

    private val surfaces = DashboardSurfaces()
    private val shell = object : LinearLayout(context) {
        init { orientation = VERTICAL }

        // A surface in the overlay above the dashboard doesn't need a walk through the cards below it.
        override fun gatherTransparentRegion(region: Region?): Boolean =
            surfaces.canSkip(this, region) || super.gatherTransparentRegion(region)
    }

    /**
     * The theme's backdrop when it is a picture (gradients, layers, an image): its own view under everything, on a
     * hardware layer, so the GPU rasterizes it once per size or theme and every later frame (a live value changing)
     * only composites it. Drawn on the root, it was shaded again on every frame. A solid color stays on the root with
     * this view hidden and unlayered. Internal so VitroViewRouting.kt can reach it; VitroView owns it.
     */
    internal val backdrop = View(context).apply { visibility = GONE }
    internal val header = DashboardHeader(this)
    internal val sidebar = DashboardSidebar(this)
    /** Internal so VitroViewRouting.kt and VitroIslandHost.kt can reach it; VitroView owns it. */
    internal val contentHost = SafeAreaHost(context) { sidebar.inset }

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

    internal val insetViews = listOf(backdrop, shell, overlayLayer, statusLabel)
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

    /** The toast layer over the dashboard and sheets, for device parity dumps (#2213). */
    internal val toastsHost: HaToastHost get() = toasts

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
    private var selectedTheme: ProfileTheme? = null
    private var warningTheme: ProfileTheme? = null
    private var preferredDark: Boolean? = null
    private var effectiveDark = androidDark()

    /** A theme can force a mode without changing the system preference for the next theme. */
    var darkMode: Boolean
        get() = effectiveDark
        set(value) {
            preferredDark = value
            effectiveDark = value
        }
    var hideHeader: Boolean = true
        set(v) {
            if (field == v) return
            field = v
            // A subview keeps its Back button (#1001). Rebind its actions without rebuilding its cards.
            refreshHeader()
        }
    @Volatile private var loadedResources: List<LovelaceResource> = emptyList()

    /**
     * The dashboard's Lovelace resources. Islands load them into their page, and a card-mod-only fallback routes on
     * whether card-mod is among them, so a change rebuilds the cached views and the current one. The island server
     * reads it on its own threads (the folders its proxy forwards).
     */
    var resourcesList: List<LovelaceResource>
        get() = loadedResources
        set(v) {
            val firstAnswer = !resourcesKnown
            resourcesKnown = true
            val held = scheduler.takeResourceHold()
            // A list equals another with the same resources; whether Bubble's modules apply changes the routes too.
            if (loadedResources == v && (loadedResources as? LovelaceResourceList)?.bubbleModules == (v as? LovelaceResourceList)?.bubbleModules) {
                // The first answer is what a held first build waited for, even when it's the empty list it assumed.
                if (firstAnswer && held != null && dashboard === held.config) renderView(held.index, forceRebuild = false, pushHistory = false)
                return
            }
            loadedResources = v
            scheduler.routeLog.invalidate()
            // The islands load the resources into their page: new resources need new pages, pooled ones too.
            dropBuiltViews(keepIslands = false)
            closePooledIslands()
            // The view the page is on: the one a first build held for this answer, or the one that went to HA's
            // frontend (never the index before it, which the page never showed: tablet Vitro run 3 built it behind HA).
            val index = held?.takeIf { dashboard === it.config }?.index ?: webViewIndex ?: currentViewIndex
            dashboard?.let { renderView(index, forceRebuild = true, pushHistory = held == null) }
        }

    /** Re-enter the bounded first-build wait. Even a timeout must not reuse the previous scripts. */
    internal fun awaitFreshResources() {
        scheduler.routeLog.invalidate()
        scheduler.dropResourceHold()
        dropBuiltViews(keepIslands = false)
        closePooledIslands()
        loadedResources = emptyList()
        resourcesKnown = false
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
    var onWebView: ((ViewConfig, WebFallback.Decision) -> Unit)? = null
    internal var onViewLink: ((ViewConfig) -> Boolean)? = null

    /** The Bubble Card pop-up open over the view, if any. */
    internal val popUps = PopUpHost(this)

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
        set(value) {
            field = value
            value?.stateDraws?.sheetOpen = { moreInfo != null || popUps.sheet != null }
        }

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
        return VitroCardContext(s, CardScope(context, theme, build, viewType = viewType, sidebarOpen = { sidebar.docked }, sidebarDock = { sidebar.dock }))
    }

    private val screenChecks = LinkedHashSet<Runnable>()
    internal fun addScreenCheck(check: Runnable) { screenChecks += check }
    internal fun removeScreenCheck(check: Runnable) { screenChecks -= check }
    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        screenChecks.toList().forEach { it.run() }
    }

    /** Time and user conditions also re-check just after each minute boundary. */
    internal val periodicChecks = LinkedHashSet<PeriodicCheck>()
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
        shell.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        shell.addView(contentHost, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(shell, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(overlayLayer, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(statusLabel, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(sidebar, LayoutParams(MATCH_PARENT, MATCH_PARENT, android.view.Gravity.START))
        addView(toasts, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    /** Remember surfaces in the requesting branch while Android propagates the request up to the window. */
    override fun requestTransparentRegion(child: View?) {
        surfaces.requested(child)
        super.requestTransparentRegion(child)
    }

    /** Android keeps asking after a surface leaves. An empty region then needs no dashboard walk. */
    override fun gatherTransparentRegion(region: Region?): Boolean =
        surfaces.canSkip(this, region) || super.gatherTransparentRegion(region)

    /** Live viewport height from the current measure pass, so sticky footer `25dvh` caps never read a stale [height]. */
    internal var measuredViewportHeightPx: Int = 0
        private set

    /** While Clarity opens a view, its measure passes and their time ([BuildSplit]); one null check otherwise. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mh = MeasureSpec.getSize(heightMeasureSpec)
        if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED && mh > 0) measuredViewportHeightPx = mh
        val previous = sidebar.inset
        sidebar.prepare(MeasureSpec.getSize(widthMeasureSpec))
        if (sidebar.inset != previous) {
            for (child in insetViews + listOfNotNull(popUps.sheet)) {
                val lp = child.layoutParams as LayoutParams
                lp.marginStart = sidebar.inset
                lp.resolveLayoutDirection(layoutDirection)
                child.forceLayout()
            }
        }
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
     * Back closes the open menu or More Info sheet first, then returns to the view the user
     * came from. False when there is nothing to go back to.
     */
    fun goBack(): Boolean {
        if (header.menu.close() || backFromMoreInfo() || popUps.close()) return true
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
        sidebar.reset()
        scheduler.forgetWaits()
        islands.forgetVerdicts()
        closeMoreInfo()
        popUps.reset()
        dashboard = null
        viewBackStack.clear()
        viewCache.forgetViewState()
        // Another Home Assistant: no island of this one's carries over, nor what its islands' losses decided.
        awaitFreshResources()
        islands.forgetServer()
        IslandCardSizes.clear()
        webViewIndex = null
        // Nothing of the old server stays on screen while the new one connects: not its tabs, not its backdrop, and
        // a backdrop image still loading from it doesn't land afterwards.
        header.clear()
        themeCatalog = ThemeCatalog()
        userThemeName = null
        selectedTheme = null
        warningTheme = null
        preferredDark = null
        effectiveDark = androidDark()
        session?.let(MediaSourceResolver::clear)
        backdropController.clear()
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

    fun setThemes(catalog: ThemeCatalog) = updateTheme(catalog)

    fun setUserTheme(themeName: String?, dark: Boolean?) = setUserTheme(ProfileTheme(themeName, dark))

    fun setUserTheme(theme: ProfileTheme) {
        selectedTheme = theme
        updateTheme(themeCatalog)
    }

    // themes-mixin.ts:101-113. These colors belong to the current server state, never the saved profile.
    internal fun applyThemeConfig(config: org.json.JSONObject) {
        val warning = when {
            config.optBoolean("recovery_mode") -> ProfileTheme("default", null, "#db4437", "#ffca28")
            config.optBoolean("safe_mode") -> ProfileTheme("default", null, "#e48629", "#db4437")
            else -> null
        }
        if (warning == warningTheme) return
        warningTheme = warning
        updateTheme(themeCatalog)
    }

    private fun updateTheme(themes: ThemeCatalog) {
        val profile = warningTheme?.copy(dark = selectedTheme?.dark) ?: selectedTheme
        val catalog = themes.copy(profile = profile)
        // themes-mixin.ts picks the theme before restricting its mode. A theme may arrive after the
        // preference, so resolve both again when either changes. Auto follows Android, even after a forced mode.
        val preferred = profile?.dark ?: preferredDark ?: androidDark()
        val name = profile?.name?.takeIf { it.isNotBlank() && it != "Backend-selected" }
        val picked = ThemeResolver.pickedName(catalog, preferred, name)
        val definition = catalog.themes[picked]
        val nextDark = when {
            definition == null -> preferred
            !definition.hasDark -> false
            !definition.hasLight -> true
            else -> preferred
        }
        // A one-mode backend theme stays selected even when its mode differs from the preference.
        val nextName = if (preferred != nextDark) picked else name
        if (catalog == themeCatalog && nextDark == darkMode && nextName == userThemeName) return
        val before = themeInputs(themeCatalog, darkMode, userThemeName)
        themeCatalog = catalog
        userThemeName = nextName
        effectiveDark = nextDark
        if (dashboard == null && themeBackdropOnly) showThemeBackdrop()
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
        val parents = moreInfo?.parents
        // HA's page re-renders in place: the view stays where it was scrolled.
        val scrolledTo = currentScroll()?.scrollY ?: 0
        closeMoreInfo()
        dropBuiltViews(keepIslands = false)
        dashboard?.let { renderView(currentViewIndex, forceRebuild = true) }
        if (scrolledTo > 0) currentScroll()?.let { scrollOnLayout(it, scrolledTo) }
        reopen?.let {
            backToParents = parents
            openMoreInfo(it)
        }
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
        header.clear()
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

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        session?.stateDraws?.acted()
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) Attention.touched()
        session?.stateDraws?.touched(ev.actionMasked != MotionEvent.ACTION_UP && ev.actionMasked != MotionEvent.ACTION_CANCEL)
        popUps.onTouch(ev)
        dev.glassworks.engine.vitro.cards.MiniGraphTouch.onTouch(ev)
        val c = clarity ?: return super.dispatchTouchEvent(ev)
        val handled = super.dispatchTouchEvent(ev)
        c.touched(ev)
        return handled
    }

    /**
     * The connection to Home Assistant is up again: an open More Info sheet renews what it streams, and live cameras
     * (the cards' and the sheet's) try again what failed while it was down.
     */
    fun connectionRestored() {
        sidebar.connectionRestored()
        header.readResourceMode(reconnected = true)
        moreInfo?.takeIf { !it.isDismissed }?.reconnected()
        LiveCameraFeed.connectionRestored(store)
    }

    /** A new request, close or dashboard change invalidates pending script field lookups in [openMoreInfo]. */
    private var moreInfoRequest = 0

    internal fun backFromMoreInfo() = moreInfo?.exitCameraFullscreen() == true || closeMoreInfo()

    /** The parents of the dialog about to open, when it's one the user goes back to ([MoreInfoSheet.parents]). */
    private var backToParents: List<String>? = null

    fun closeMoreInfo(): Boolean {
        moreInfoRequest++
        backToParents = null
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
    internal fun openMoreInfo(entityId: String, trace: MoreInfoSheet.Trace?, onRoute: ((Boolean, () -> Unit) -> Unit)? = null) {
        val inFrontend = onMoreInfoInFrontend
        val view = dashboard?.views?.getOrNull(currentViewIndex)
        fun route(toFrontend: Boolean, open: () -> Unit) = onRoute?.invoke(toFrontend, open) ?: open()
        fun handOff(v: ViewConfig, reason: String, target: (ViewConfig, String, String, String?) -> Unit) = route(true) {
            closeMoreInfo()
            target(v, entityId, reason, null)
        }
        fun openNative() = route(false) { showMoreInfo(entityId, trace) }
        // One card context for the decisions below, resolved (theme included) only when one of them needs it.
        val cardCtx by lazy { cardContext(ThemeResolver.resolve(themeCatalog, darkMode, userThemeName), viewIndex = -1) }
        // Clarity times the sheet itself; everyone else gets HA's dialog where the sheet would draw a different one.
        if (inFrontend != null && trace == null && view != null) {
            val talk = entityId.startsWith("camera.") && session?.canTalk == true
            MoreInfoRoute.handOff(entityId, store[entityId], store, talk, session?.haConfig)?.let { return handOff(view, "More Info: $it", inFrontend) }
        }
        // HA renders the script's form and any Markdown description from get_services.
        if (inFrontend != null && entityId.substringBefore('.') == "script") {
            val ctx = cardCtx ?: return openNative()
            val request = ++moreInfoRequest
            dev.glassworks.engine.vitro.cards.EntityRowControls.scriptService(ctx, entityId) { _, service ->
                // Another entity's More Info, a close or a new dashboard since: this answer is stale.
                if (request != moreInfoRequest) return@scriptService
                val shown = dashboard?.views?.getOrNull(currentViewIndex)
                val reason = dev.glassworks.engine.vitro.cards.MoreInfoScriptPresenter.handOffReason(service)
                if (reason != null && shown != null) handOff(shown, reason, inFrontend) else openNative()
            }
            return
        }
        openNative()
    }

    private fun showMoreInfo(entityId: String, trace: MoreInfoSheet.Trace?) {
        // `_handleMoreInfoEvent`: opened from a dialog (a group's member), that one is a step back from this.
        val before = moreInfo
        val parents = backToParents ?: before?.let { it.parents + listOfNotNull(moreInfoEntityId?.takeIf { id -> id != entityId }) }.orEmpty()
        moreInfo = null
        closeMoreInfo()
        moreInfoEntityId = entityId
        // HA's dialogs live outside the view: a view's `theme` never reaches them, the user's theme does (#885).
        val theme = ThemeResolver.resolve(themeCatalog, darkMode, userThemeName)
        // Its fonts are the user theme's too, as a view's cards get their own theme's.
        val cardCtx = cardContext(theme, viewIndex = -1)?.withFontFamily(VitroFonts.familyFor(theme)) ?: return before?.dismiss() ?: Unit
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
            sheet.parents = parents
            sheet.onParent = {
                backToParents = parents.dropLast(1)
                openMoreInfo(parents.last())
            }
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
        } finally {
            // Last, so that what this one follows too (the member that was tapped) stays all along.
            before?.dismiss()
        }
    }

    private fun resolveViewIndex(config: DashboardConfig, path: String?): Int = config.viewIndex(path, currentUserId())

    /**
     * The signed-in Home Assistant user's id (`auth/current_user`), or null while it isn't known. A view's `visible`
     * reads it: which tabs show ([DashboardHeader]) and which view a dashboard opens on ([resolveViewIndex]).
     */
    var currentUserId: () -> String? = { null }

    /** The signed-in user changed (it arrived, or another one signed in): the tabs follow their views' `visible`. */
    fun userChanged() = refreshHeader()

    /** get_panels title for hui-root when the first view has no title. */
    internal var panelTitle: () -> String? = { null }

    internal fun applyKiosk(config: org.json.JSONObject) {
        header.hideSidebar = config.optBoolean("hideSidebar", true)
        sidebar.refresh()
        hideHeader = config.optBoolean("hideHeader", true)
        header.requestLayout()
    }

    internal fun refreshHeader() {
        sidebar.refresh()
        header.menu.close()
        header.requestLayout()
        contentHost.requestLayout()
        (viewCache[currentViewIndex] as? SubviewFrame)?.getChildAt(0)?.requestLayout()
        // During the initial state wait the Back row sits directly in the host.
        (contentHost.getChildAt(0) as? SubviewToolbar)?.requestLayout()
        val cfg = dashboard
        if (hideHeader || cfg == null) {
            header.visibility = GONE
            return
        }
        header.readResourceMode()
        header.show(cfg, currentViewIndex, headerTheme())
    }

    // hui-root.ts (20261125.1) sets the view theme on hui-view-container, a sibling of .header.
    internal fun headerTheme(): ResolvedTheme = ThemeResolver.resolve(themeCatalog, darkMode, userThemeName)

    /**
     * HA's toolbar behind the view tabs (`hui-root`'s `.header`, frontend 20261125.1): `--app-header-background-color`,
     * with no fallback of its own. HA's theme sets it to `--sidebar-background-color`, which it sets to
     * `--card-background-color`: the theme variable, never the card-only `--ha-card-background` or a card-mod style, so
     * a theme with transparent cards keeps its toolbar (Greptile on #952). Past those, HA's own card background.
     */
    internal fun headerBackground(theme: dev.glassworks.engine.vitro.theme.ResolvedTheme): Int =
        theme.headerSurface()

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
    internal val backdropController = ViewBackdropController(this)

    /** Internal so VitroViewRouting.kt can reach it; VitroView owns it. */
    internal fun buildViewTree(view: ViewConfig, ctx: VitroCardContext): View {
        // Panel view: single full-width card. A full-viewport island (custom panel card or iframe) fills the viewport
        // and manages its own scrolling, while a native card or container (such as `custom:mod-card` wrapping a stack)
        // keeps its content height inside a scroller so tall panels scroll instead of clipping, as HA's hui-panel-view does.
        if (view.type == "panel" && view.cards.isNotEmpty()) {
            val card = view.cards.first()
            val built = buildCard(card, ctx.forPanel(card.type), fillViewport = true)
            val wrapped = wrapVisibility(card, built, ctx)
            // In a full-viewport frame or panel scroller: the cached-view switch shows and hides the container, the
            // card's conditions the card inside it, so returning to the view can't undo a hidden card.
            val frame: FrameLayout = if (built.unwrapMarginFrame() is dev.glassworks.engine.vitro.cards.IslandCard) {
                IslandPanelFrame(context).apply { addView(wrapped, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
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
        val widthDp = (resources.displayMetrics.widthPixels / dp).toInt()

        val layoutCard = view.layoutCardType
        val container: View = when {
            view.isSectionsLayout -> buildSectionsView(view, ctx)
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
        // Columns and grid sections draw only the cards near the viewport: the render thread walks only those ([ViewportCull]).
        // The scroller holds its culling, and nothing else does: a view dropped or rebuilt takes it along.
        val sectionsView = container as? SectionsViewLayout
        val cull = if (ScrollPath.cull) ViewportCull(scroll).also { scroll.cull = it } else null
        if (cull != null || sectionsView?.footer != null) {
            scroll.setOnScrollChangeListener { _, _, _, _, _ ->
                cull?.onScrolled()
                sectionsView?.updateStickyFooter()
            }
            scroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                cull?.onLayout()
                sectionsView?.updateStickyFooter()
            }
        }
        // layout-card's views draw no badges, and a sections view draws its own in its header ([buildSectionsView]).
        val withBadges = if (view.badges.isNotEmpty() && layoutCard == null && !view.isSectionsLayout) {
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                // hui-masonry-view's `hui-view-badges`: on as many rows as they need, 8 px under the top (4 and 4) and 8
                // over the first card (4 and the card's own 4, which the cards' container has above them).
                addView(buildBadgeBar(view.badges, ctx, wrap = true), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(8f) })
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

    /**
     * Numbers that wait go with whatever frame comes next ([StateDraws.frame]). One that needs a new layout holds the frame
     * back until it's laid out, so no frame shows a text in the place of the one before.
     */
    private val drawTogether = android.view.ViewTreeObserver.OnPreDrawListener {
        session?.stateDraws?.frame() != true || !isLayoutRequested
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        surfaceRecovery.attach()
        viewTreeObserver.addOnPreDrawListener(drawTogether)
        backdropController.reattach()
        tidyMoreInfo()
        scheduleTick()
        // Back on screen after fonts changed elsewhere, or after another dashboard took the font loader (which drops
        // the loads this view was waiting for, with no notice): build again, taking the loader back.
        val retired = fontsFor?.let { !WebFonts.isConfiguredFor(it.first, it.second) } == true
        if (fontsStale || retired) rebuildForFonts()
    }

    override fun onDetachedFromWindow() {
        backdropController.releaseForDetach()
        scheduler.routeLog.invalidate(replan = false)
        surfaceRecovery.detach()
        viewTreeObserver.removeOnPreDrawListener(drawTogether)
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

        /**
         * A card something moves in for as long as it shows (the energy distribution's dots, clock-weather-card's icons),
         * unless Android's animations are off. On a layer of its own the whole card would be drawn into it again for each frame: such a card keeps
         * what stands still in it on a layer instead ([dev.glassworks.engine.vitro.cards.EnergyFlowView]).
         */
        internal fun keepsMoving(card: CardConfig, context: Context): Boolean =
            movesInside(card, context) && dev.glassworks.engine.vitro.cards.AnimatorScale.animating(context)

        private fun movesInside(card: CardConfig, context: Context): Boolean = card.type == "energy-distribution" ||
            (card.type == "clock" && card.raw.text("clock_style") == "analog" &&
                (card.raw.optBoolean("show_seconds", false) ||
                    dev.glassworks.engine.vitro.cards.ClockDate.of(card.raw.opt("date_format"))?.isLong == true)) ||
            (card.type == "custom:clock-weather-card" && dev.glassworks.engine.vitro.cards.ClockWeatherCardModel.moves(card.raw, dev.glassworks.engine.vitro.cards.MeteoconView.allMove(context))) ||
            card.childCards.any { movesInside(it, context) }

        /** Internal so VitroViewRouting.kt and VitroIslandHost.kt can reach it; VitroView owns it. */
        internal const val TAG = "Glassworks.Vitro"
        /** Internal so VitroCardBuilder.kt can reach it; VitroView owns it. */
        internal const val PERIODIC_CHECK_MS = 60_000L
        /** Internal so VitroCardBuilder.kt can reach it; VitroView owns it. */
        internal const val DEFAULT_FADE_MS = 300L

        /** Internal so VitroViewRouting.kt can reach it; VitroView owns it. */
        internal const val MAX_BACK_STACK = 16
    }
}
