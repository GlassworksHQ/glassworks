/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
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
import dev.glassworks.engine.vitro.compat.IslandScripts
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
     * only composites it. Drawn on the root, it was shaded again on every frame. A solid color stays the root's.
     * Internal so VitroViewRouting.kt can reach it; VitroView owns it.
     */
    internal val backdrop = View(context).apply { setLayerType(LAYER_TYPE_HARDWARE, null) }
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
     * and the connection banner. Holds one frame per built view, shown and hidden with it like [contentHost].
     */
    val overlayLayer: FrameLayout = FrameLayout(context).apply {
        clipChildren = false
        clipToPadding = false
    }
    /** Internal so VitroViewRouting.kt and VitroIslandHost.kt can reach it; VitroView owns it. */
    internal val overlayFrames = HashMap<Int, FrameLayout>()

    /**
     * Pinned cards collected while [buildViewTree] runs, with their layout params in the overlay.
     * Internal so VitroViewRouting.kt and VitroViewBuilders.kt can reach it; VitroView owns it.
     */
    internal var pendingPinned: MutableList<Pair<View, FrameLayout.LayoutParams>>? = null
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
    /**
     * The built views, in the order they were last shown, the one shown last at the end ([trimViewCache]). Internal
     * so VitroViewRouting.kt, VitroSliceScheduler.kt and VitroIslandHost.kt can reach it; VitroView owns it.
     */
    internal val viewCache = LinkedHashMap<Int, View>()

    /**
     * Cached views that hold a dead island ([islandPagesGone]): built again, not shown from the cache, next time.
     * Internal so VitroViewRouting.kt and VitroIslandHost.kt can reach it; VitroView owns it.
     */
    internal val staleViews = HashSet<Int>()

    /**
     * For each cached view, the scripts its islands could load when it was built ([IslandScripts]).
     * Internal so VitroViewRouting.kt and VitroIslandHost.kt can reach it; VitroView owns it.
     */
    internal val builtScripts = HashMap<Int, IslandScripts>()

    /**
     * For each cached view, what [finishBuild] reports about its config and scripts, worked out at its build, not
     * again each time its tab is shown. Internal so VitroViewRouting.kt and VitroIslandHost.kt can reach it.
     */
    internal val builtReports = HashMap<Int, BuiltViewReport>()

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
    var darkMode: Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    var hideHeader: Boolean = true
        set(v) {
            if (field == v) return
            field = v
            updateTabVisibility()
            // Subviews draw their back row only while the header shows: drop the cached ones, rebuild the current.
            val views = dashboard?.views ?: return
            viewCache.keys.filter { views.getOrNull(it)?.subview == true && it != currentViewIndex }.forEach { idx ->
                dropView(idx, keepIslands = false)
            }
            if (views.getOrNull(currentViewIndex)?.subview == true) renderView(currentViewIndex, forceRebuild = true)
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
            val held = resourceHold
            resourceHold = null
            if (held != null) mainHandler.removeCallbacks(held.timeout)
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

    /**
     * How long a first build waits for the resources' answer ([resourcesKnown]; 0: it doesn't). The engine sets it.
     * They're asked before the dashboard's config, but a dashboard that loads Bubble Card hears them only after the
     * modules check ([dev.glassworks.engine.vitro.data.BubbleModules]: a command, a subscription and a file), and the
     * config lands first. Without the wait, a view of Bubble cards that only an island draws went to HA's frontend
     * ("no Lovelace resource loads Bubble Card's script") and came back once they landed (tablet Vitro run 3). Past
     * the wait it builds with what it has, and the answer rebuilds it.
     */
    var holdFirstBuildForResourcesMs: Long = 0

    /**
     * A first build waiting for the resources ([holdFirstBuildForResourcesMs]): its view, its config, its timer.
     * Internal so VitroViewRouting.kt can reach it; VitroView owns it.
     */
    internal class ResourceHold(val index: Int, val config: DashboardConfig, val timeout: Runnable)

    /** Internal so VitroViewRouting.kt can reach it; VitroView owns it. */
    internal var resourceHold: ResourceHold? = null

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
     * The view whose cards [buildViewTree] is building (Clarity's card registry).
     * Internal so VitroViewRouting.kt, VitroSliceScheduler.kt and VitroViewBuilders.kt can reach it; VitroView owns it.
     */
    internal var buildingIndex = -1

    /**
     * The cards below a masonry view's first screen, in config order, collected while [buildViewTree] runs:
     * [renderView] hands them to a [SlicedBuild]. Null outside a build.
     * Internal so VitroViewRouting.kt and VitroViewBuilders.kt can reach it; VitroView owns it.
     */
    internal var pendingSteps: MutableList<CardStep>? = null

    /**
     * Runs [task] once the next frame has been drawn, or, [afterFrames], once the first screen has been drawn and drawn
     * again (the first chunk: what the first screen does on its next pass, a graph sized now, an image, comes before
     * any card below it), and returns what cancels it. One chunk a frame: a frame callback runs before its frame's
     * layout and draw, and the ordinary message it sends ([chunkMessage]) runs after them, so every chunk leaves the
     * next frame its turn (an asynchronous message would pass the frame's barrier and starve it: on the S1, only 39 of
     * 106 chunks back to back had a frame between them), and lays out only the cards its chunk placed. Tests give their
     * own.
     */
    internal var postSlice: (Runnable, Boolean) -> (() -> Unit) = { task, afterFrames ->
        fun send() = mainHandler.sendMessage(chunkMessage(task))
        val choreographer = android.view.Choreographer.getInstance()
        val second = android.view.Choreographer.FrameCallback {
            // An animation callback runs before the frame's layout and draw: what follows, up to the chunk, is them.
            frameWorkStartedAt = sliceClock()
            send()
        }
        val first = android.view.Choreographer.FrameCallback { choreographer.postFrameCallback(second) }
        choreographer.postFrameCallback(if (afterFrames) first else second)
        val cancel = {
            choreographer.removeFrameCallback(first)
            choreographer.removeFrameCallback(second)
            mainHandler.removeCallbacks(task)
        }
        cancel
    }

    /**
     * When the frame before the next chunk began its layout and draw ([postSlice]), on [sliceClock]; -1 when unknown
     * (tests that post their own chunks). [restBudget] reads it once.
     */
    internal var frameWorkStartedAt = -1L

    /** The message a chunk runs in: an ordinary one, which a pending frame's barrier holds back ([postSlice]). */
    internal fun chunkMessage(task: Runnable): android.os.Message = android.os.Message.obtain(mainHandler, task)

    /**
     * The view build still adding cards ([SlicedBuild]), or null.
     * Internal so VitroViewRouting.kt, VitroSliceScheduler.kt and VitroIslandHost.kt can reach it; VitroView owns it.
     */
    internal var building: SlicedBuild? = null

    /**
     * View [index]'s first screen has been drawn while its cards below it are still being added ([SlicedBuild]): the
     * dashboard is on screen, ahead of [onMetrics] at the build's end. A view built in one pass says nothing here.
     */
    var onFirstScreenDrawn: ((index: Int) -> Unit)? = null

    /** Told the cards each chunk made, in the order it made them (tests); nothing keeps them here. */
    internal var onChunk: ((List<View>) -> Unit)? = null

    /**
     * How many chunks this view has run ([runSlice]). Tests.
     * Its setter is internal so VitroSliceScheduler.kt can set it; VitroView owns it.
     */
    internal var chunksRun = 0
        internal set

    /**
     * The clock a chunk's budget is read on ([SLICE_BUDGET_MS], [REST_SLICE_BUDGET_MS]). Tests set one that moves: Robolectric's stands still
     * while the main thread works, so every view builds there in one slice, as before.
     */
    internal var sliceClock: () -> Long = { SystemClock.uptimeMillis() }

    /** The view on screen is still adding its cards ([SlicedBuild]). Tests. */
    internal val buildInProgress: Boolean get() = building != null


    /**
     * The card layers of the view being built ([cacheCardAsLayer]); null outside a build.
     * Internal so VitroViewRouting.kt, VitroSliceScheduler.kt and VitroCardBuilder.kt can reach it; VitroView owns it.
     */
    internal var buildingLayers: CardLayerBudget? = null
    var onViewSelected: ((ViewConfig) -> Unit)? = null

    /**
     * Island cards' page losses ([islandPagesGone]), by card (its config's text): when each happened, the last
     * [MAX_ISLAND_LOSSES] kept. Main thread.
     * Internal so VitroIslandHost.kt can reach it; VitroView owns it.
     */
    internal val islandLosses = HashMap<String, ArrayDeque<Long>>()

    /**
     * Island cards given up for (their config's text) and why: each page died [MAX_ISLAND_LOSSES] times within
     * [ISLAND_LOSS_WINDOW_MS] (a card that crashes its content process, or a view whose islands the system keeps
     * killing). Their views go to HA's frontend, one page for all of it, until another Home Assistant
     * ([resetForServer]). A card edited since is another card, and gets its own chances.
     * Internal so VitroIslandHost.kt can reach it; VitroView owns it.
     */
    internal val gaveUpIslands = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * The views a given-up island card was in ([viewKey]) and why: they go to HA's frontend whatever the card's config
     * held when it ran (an auto-entities child carries the entity it matched, which the view's own config doesn't).
     * Internal so VitroIslandHost.kt can reach it; VitroView owns it.
     */
    internal val gaveUpViews = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * Shows a view Vitro doesn't draw ([fallbackReason]: a strategy, a built-in card or row it has no renderer for, a
     * custom card an island found drawing with HA's own elements) in Home Assistant's own frontend, with the reason.
     * Such a view is never built: no empty page and no island for a card the island can't draw. Null builds every view
     * as it is (a view with no page).
     */
    var onWebView: ((ViewConfig, String) -> Unit)? = null

    /**
     * What [view]'s config says with the dashboard's island scripts: its island pages, and its Bubble reason.
     * Internal so VitroIslandHost.kt can reach it; VitroView owns it.
     */
    internal class ScriptVerdict(val scripts: IslandScripts, val islands: Int, val bubble: String?)

    /**
     * [ScriptVerdict]s by view config (its identity; a new dashboard's configs are new objects, and [setDashboard] lets
     * the old ones go). Both answers follow from the config and the scripts alone, so a view's are worked out once per
     * script list, not on every open ([fallbackReason] runs on each). Main thread.
     * Internal so VitroIslandHost.kt can reach it; VitroView owns it.
     */
    internal val scriptVerdicts = java.util.IdentityHashMap<ViewConfig, ScriptVerdict>()

    /**
     * The origin of the Home Assistant this dashboard is from, or null while none: an `iframe` card of a page on it goes
     * to HA's frontend ([WebFallback.haIframeReason]). The engine sets it.
     */
    var haOrigin: () -> String? = { null }

    /**
     * The most island pages one view opens on this device ([IslandBudget]): a view with more goes to HA's frontend.
     * Tests set it.
     */
    internal var islandBudget: Int = IslandBudget.forDevice(context)

    /**
     * An island found its [card] drawing with elements of HA's frontend it lacks ([tags]), in the custom cards [owners]
     * (the island's own card, or one inside it). Remembered for the session ([IslandFrontend]), so every view with such
     * a card goes to HA's frontend from now on, without drawing it again: the view on screen now, through [onWebView]
     * as any view Vitro doesn't draw, and another when it's opened. Their built trees go, islands and all: they never
     * show again. Without a page ([onWebView] null) it's only remembered, and the view stays as it is. [resources]: the
     * scripts the island was built with (a report that lands after the dashboard changed is about those).
     */
    fun cardNeedsFrontend(card: CardConfig, tags: List<String>, owners: List<String>, resources: List<LovelaceResource> = resourcesList) {
        for (type in owners.ifEmpty { listOf(card.type) }) {
            if (IslandFrontend.record(resources, type, tags)) {
                Log.i(TAG, "Island ${card.type}: $type draws with ${tags.joinToString()}, which only HA's frontend has")
            }
        }
        // An inner card that doesn't go to an island where it stands alone (a native type) would blame no card: the
        // island's own card, then, so its view still leaves.
        if (WebFallback.cardReason(card) { learnedReason(it, resources) } == null) IslandFrontend.record(resources, card.type, tags)
        leaveForFrontend()
    }

    /**
     * An island's [card] answered `getCardSize()` with [size] ([IslandCardSizes]). A masonry view places its cards by
     * those sizes, as HA's does: the view on screen is laid out again (its islands kept) when the answer moves a card
     * to another column or changes how many columns stay, and other built masonry views with the card are when next
     * shown. A view that places its cards the same stays as it is.
     */
    fun islandCardSize(card: CardConfig, size: Double, generation: Int = serverGeneration) {
        // A size an island of another Home Assistant reported, queued before [resetForServer]: not this one's card.
        if (generation != serverGeneration) return
        val cfg = dashboard
        val width = (resources.displayMetrics.widthPixels / dp).toInt()
        fun holds(v: ViewConfig) = v.cards.any { root -> holdsCard(root, card.raw.toString()) }
        val masonry = cfg?.views?.withIndex()?.filter { (i, v) -> viewCache[i] != null && isMasonry(v) && holds(v) }.orEmpty()
        // A read-only look at the states: this probe isn't a build, and mustn't note guesses for one in progress.
        val before = masonry.associate { (i, v) -> i to HaMasonry.place(v.cards, width, ::peekState).let { (p, n) -> p.toList() to n } }
        if (!IslandCardSizes.record(card.raw, size)) return
        for ((i, v) in masonry) {
            val after = HaMasonry.place(v.cards, width, ::peekState).let { (p, n) -> p.toList() to n }
            if (after == before[i]) continue
            Log.i(TAG, "View '${v.path ?: i}': ${card.type} weighs $size (its getCardSize): its masonry columns are placed again")
            if (i == currentViewIndex && webViewIndex == null) renderView(i, forceRebuild = true, pushHistory = false) else staleViews += i
        }
    }

    /**
     * Which Home Assistant the islands' reports are about: [resetForServer] moves it on, and a report made under an
     * older one ([islandCardSize]) is dropped (Sourcery on #952). The engine reads it as it builds each card's context.
     */
    @Volatile var serverGeneration: Int = 0
        private set

    /** A tab tap is about to switch views: the page records where it was, in the same history as its loads. */
    var onTabNavigation: (() -> Unit)? = null

    /**
     * The owning page's back (its one history of loads and tabs): true when it went back. A subview's back arrow
     * uses it, so the arrow and the host's back key walk the same history. Null on a view with no page.
     */
    var pageBack: (() -> Boolean)? = null
    var onThemeResolved: ((ResolvedTheme) -> Unit)? = null
    var contextFactory: ((ResolvedTheme) -> VitroCardContext)? = null

    /**
     * Visibility re-checks for `time` and `user` conditions, run just after each minute boundary.
     * Internal so VitroCardBuilder.kt can reach it; VitroView owns it.
     */
    internal val periodicChecks = LinkedHashSet<() -> Unit>()
    /** Internal so VitroCardBuilder.kt can reach it; VitroView owns it. */
    internal val periodicTick = object : Runnable {
        override fun run() {
            periodicChecks.toList().forEach { it() }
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
        holding?.cancel?.invoke()
        holding = null
        waited.clear()
        stateRebuilds.values.forEach { it() }
        stateRebuilds.clear()
        scriptVerdicts.clear()
        closeMoreInfo()
        dashboard = null
        viewBackStack.clear()
        // Another Home Assistant: no island of this one's carries over, nor what its islands' losses decided.
        dropBuiltViews(keepIslands = false)
        closePooledIslands()
        islandLosses.clear()
        gaveUpIslands.clear()
        gaveUpViews.clear()
        serverGeneration++
        IslandCardSizes.clear()
        resourceHold?.let { mainHandler.removeCallbacks(it.timeout) }
        resourceHold = null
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
        setBackgroundColor(neutralBackground)
    }

    fun setThemes(catalog: ThemeCatalog) {
        if (catalog == themeCatalog) return
        val before = themeInputs(themeCatalog, darkMode, userThemeName)
        themeCatalog = catalog
        // A theme the dashboard doesn't use changed (or was added): nothing on it looks different.
        if (before != null && before == themeInputs(catalog, darkMode, userThemeName)) return
        rebuildForTheme()
    }

    /** Applies the user's selected Home Assistant theme (`frontend/get_user_data` `core.selectedTheme`). */
    fun setUserTheme(themeName: String?, dark: Boolean?) {
        val nextTheme = themeName?.takeIf { it.isNotBlank() && it != "Backend-selected" }
        val nextDark = dark ?: darkMode
        if (nextTheme == userThemeName && nextDark == darkMode) return
        val before = themeInputs(themeCatalog, darkMode, userThemeName)
        userThemeName = nextTheme
        darkMode = nextDark
        // Another name for the theme already in force (a theme Home Assistant doesn't have, and the default): no change.
        if (before != null && before == themeInputs(themeCatalog, darkMode, userThemeName)) return
        rebuildForTheme()
    }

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
        holding?.cancel?.invoke()
        holding = null
        waited.clear()
        stateRebuilds.values.forEach { it() }
        stateRebuilds.clear()
        scriptVerdicts.clear()
        dashboard = config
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

    /** The view on screen's scrolling container, if it scrolls (a panel view doesn't). */
    internal fun currentScroll(): ScrollView? = viewCache[currentViewIndex] as? ScrollView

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
        val cardCtx by lazy { contextFactory?.invoke(ThemeResolver.resolve(themeCatalog, darkMode, userThemeName)) }
        // Clarity times the sheet itself; everyone else gets HA's dialog where the sheet would draw a different one
        // (for the connected HA's release: get_config's version, as every other gate reads it, else the themes').
        // Only a cover's dialog depends on the release.
        if (inFrontend != null && trace == null && view != null) {
            val haVersion = if (entityId.substringBefore('.') != "cover") null
            else cardCtx?.haConfig()?.optString("version")?.takeIf { it.isNotEmpty() } ?: themeCatalog.haVersion
            MoreInfoRoute.handOff(entityId, store[entityId], haVersion)?.let { reason ->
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
        val cardCtx = contextFactory?.invoke(theme)?.withFontFamily(VitroFonts.familyFor(theme)) ?: return
        var sheetRef: MoreInfoSheet? = null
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

    /**
     * How long a view's first build waits for its first states (0: it doesn't). The engine sets it: the dashboard's
     * entities are subscribed once per connection, the view on screen's first, so this waits only for the first view
     * after a connection (later views find their states in the store), and its states usually land within a round
     * trip. Past the wait it builds
     * anyway, and a card that guessed without state is built again when it lands ([rebuildWhenStatesLand]).
     */
    var holdFirstBuildForStatesMs: Long = 0

    /**
     * A view's first build waiting for its states, and what ends the wait (its listener and timer).
     * Internal so VitroViewRouting.kt can reach it; VitroView owns it.
     */
    internal class Wait(val index: Int, val cancel: () -> Unit)

    /**
     * The wait in progress. Each wait is its own object: a late callback of an older wait never ends a newer one.
     * Internal so VitroViewRouting.kt can reach it; VitroView owns it.
     */
    internal var holding: Wait? = null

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
    val currentViewBuilt: Boolean get() = resourceHold == null && viewCache[currentViewIndex] != null && building?.index != currentViewIndex

    /**
     * True when the view on screen has a tree on screen, its cards all added or still being added ([SlicedBuild]):
     * Clarity's harness counts it past HA's launch screen, as HA's masonry view is once its columns are there.
     */
    internal val currentViewOnScreen: Boolean get() = resourceHold == null && viewCache[currentViewIndex] != null

    /**
     * The page is gone: a view waiting for its first states isn't built later (a late build would make cards, and
     * islands, nothing shows), and no guessed view is built again.
     */
    fun cancelPendingBuilds() {
        cancelBuild(dropPartial = false)
        holding?.cancel?.invoke()
        holding = null
        resourceHold?.let { mainHandler.removeCallbacks(it.timeout) }
        resourceHold = null
        stateRebuilds.values.forEach { it() }
        stateRebuilds.clear()
    }

    /**
     * Views of this dashboard that have waited once: past the wait (states or not), they build.
     * Internal so VitroViewRouting.kt can reach it; VitroView owns it.
     */
    internal val waited = HashSet<Int>()

    /**
     * Per view index: the listener waiting for the states its build guessed at.
     * Internal so VitroViewRouting.kt can reach it; VitroView owns it.
     */
    internal val stateRebuilds = HashMap<Int, () -> Unit>()

    // ---- Islands: one browser page per island card, open only while the card is built

    /**
     * Islands a rebuild gave up ([WebIslandCardView.handOff]), by card key, until the build takes them back.
     * Internal so VitroIslandHost.kt can reach it; VitroView owns it.
     */
    internal val islandPool = HashMap<String, ArrayDeque<WebIslandCardView.Island>>()

    /**
     * Whether the page shows the dashboard, not the fallback's page in its place: islands run only while it does.
     * The engine's page sets it.
     */
    var dashboardShown: Boolean = true
        set(v) {
            if (field == v) return
            field = v
            updateIslandsShown()
        }

    /**
     * Whether the activity is in front (started): behind another app no island runs, and none is made active there.
     * The engine's page sets it from the activity's lifecycle.
     */
    var activityShown: Boolean = true
        set(v) {
            if (field == v) return
            field = v
            updateIslandsShown()
        }

    /**
     * Each cached tree's hidden state as its cards last heard it ([updateCardsHidden]); a new tree's are shown.
     * Internal so VitroIslandHost.kt can reach it; VitroView owns it.
     */
    internal val cardsHidden = java.util.WeakHashMap<View, Boolean>()

    /** The page is gone: every island closes, and nothing is built again. */
    fun closeIslands() {
        cancelPendingBuilds()
        dropBuiltViews(keepIslands = false)
        closePooledIslands()
    }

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
        // Panel view: single full-viewport card (e.g. custom:mirror-home-card, custom:tablet-home-card).
        if (view.type == "panel" && view.cards.isNotEmpty()) {
            val card = view.cards.first()
            // In a full-viewport frame: the cached-view switch shows and hides the frame, the card's conditions the
            // card inside it, so returning to the view can't undo a hidden card.
            val frame = FrameLayout(context).apply {
                addView(wrapVisibility(card, buildCard(card, ctx, fillViewport = true), ctx), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
            // A panel subview keeps its back arrow while the header shows; the card fills the rest.
            if (!view.subview || hideHeader) return frame
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(subviewBackRow(view, ctx, px(ctx.theme.viewPaddingDp)), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            }
        }

        val scroll = ViewportCull.Scroller(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        // Masonry columns draw only the cards near the viewport: the render thread walks only those ([ViewportCull]).
        // The scroller holds its culling, and nothing else does: a view dropped or rebuilt takes it along.
        if (ScrollPath.cull) {
            val cull = ViewportCull(scroll)
            scroll.cull = cull
            scroll.setOnScrollChangeListener { _, _, _, _, _ -> cull.onScrolled() }
            // The scroller's size; the columns tell their own layouts ([ViewportCull.columns]).
            scroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> cull.onLayout() }
        }
        val widthDp = (resources.displayMetrics.widthPixels / dp).toInt()
        val outerPad = px(ctx.theme.viewPaddingDp)

        val layoutCard = view.layoutCardType
        val container: View = when {
            view.type == "sections" && view.sections.isNotEmpty() -> buildSectionsLayout(view, ctx, widthDp)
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
                        clarity?.cardBuilt(buildingIndex, view.cards.indexOfFirst { it === child }, child, v)
                        startCamerasEarly(v)
                    }
                }
            }, widthDp)
            else -> buildMasonryLayout(view.cards, ctx, widthDp)
        }
        // layout-card's views draw no badges.
        val withBadges = if (view.badges.isNotEmpty() && layoutCard == null) {
            // A sections view's badges are its `hui-view-header`: `padding-top: var(--row-gap)` over 36 px badges,
            // then the sections' own row-gap padding (parity case view-string-badges, #1014).
            val sections = view.type == "sections" && view.sections.isNotEmpty()
            val rowGap = ThemeResolver.parseDimensionDp(ctx.theme.vars["ha-view-sections-row-gap"], 24f)
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(buildBadgeBar(view.badges, ctx, fixedHeight = sections), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = if (sections) px(rowGap) else px(8f)
                    bottomMargin = if (sections) 0 else px(8f)
                })
                addView(container, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        } else {
            container
        }
        // HA's subview back arrow is part of its toolbar, so a hidden header (the kiosk's) hides it too.
        val body = if (view.subview && !hideHeader) {
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(subviewBackRow(view, ctx, outerPad), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(withBadges, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        } else {
            withBadges
        }
        scroll.addView(body, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return scroll
    }

    /**
     * Which cards get their own hardware layer, read once per process from the device's RAM ([CardLayers.forDevice]).
     * Tests set it.
     */
    internal var cardLayers: CardLayers = CardLayers.forDevice(context)

    /**
     * Each card [cacheCardAsLayer] looks after, with its budget and its layer rule: run again when content inside the
     * card starts or stops spilling past it ([cardSpillChanged]), which no resize tells.
     *
     * The check is held weakly, by the card's own layout listener ([cacheCardAsLayer]) as long as the card lives: a
     * [WeakHashMap] entry whose value reaches its key never goes, and a check's budget reaches the view's whole tree
     * ([CardLayerBudget.roots]), the scroller and its culling with it. A built-again view would keep the old one.
     * Internal so VitroCardBuilder.kt can reach it; VitroView owns it.
     */
    internal val layerChecks = java.util.WeakHashMap<View, java.lang.ref.WeakReference<LayerCheck>>()

    /** Internal so VitroCardBuilder.kt can reach it; VitroView owns it. */
    internal class LayerCheck(val budget: CardLayerBudget, val want: (View, Int, Int) -> Int)

    /** The layer budget [card] counts against, if [cacheCardAsLayer] looks after it (tests). */
    internal fun cardLayerBudgetOf(card: View): CardLayerBudget? = layerChecks[card]?.get()?.budget

    /** Which cards a view draws through their own hardware layer ([cacheCardAsLayer]). */
    internal enum class CardLayers {
        /** Every card (that casts no shadow): devices with RAM to spare, 2 GiB and up. */
        ALL,

        /** Only big cards: 2 GB and less, such as the S1 and the Mirror. */
        BIG;

        companion object {
            /**
             * Total RAM from which every card gets a layer: 2 GiB. `MemTotal` reads below a device's nominal size, so
             * a 2 GB panel stays on the big-card rule: on the S1 (2.07 GB) every card's layer cost about 11 MB more
             * PSS than no layers, 17 MB of it GPU memory (2026-11-24), over the 8 MB it could take then. Tablets (the Pixel
             * Tablet reads 7.8 GB) layer every card.
             */
            const val ALL_MIN_TOTAL_MEM = 2_147_483_648L

            fun forTotalMem(bytes: Long): CardLayers = if (bytes >= ALL_MIN_TOTAL_MEM) ALL else BIG

            @Volatile private var deviceMode: CardLayers? = null

            /** [forTotalMem] for this device, read once per process (`ActivityManager.MemoryInfo.totalMem`). */
            fun forDevice(context: Context): CardLayers = deviceMode ?: run {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                val total = am?.let { m -> android.app.ActivityManager.MemoryInfo().also { m.getMemoryInfo(it) }.totalMem } ?: 0L
                forTotalMem(total).also { deviceMode = it }
            }
        }
    }

    /**
     * One built view's card layers and the bytes they take ([layerBytes]), against [limit] ([cacheCardAsLayer]). A card claims its
     * layer's bytes when it's laid out at a size that wants one, and gets it only if every layer of the view still fits.
     * A card that leaves the view ([roots]: its tree and its pinned cards) or loses its layer ([liftLayersAbove]) gives
     * its share back. Main thread.
     */
    internal class CardLayerBudget(val limit: Long) {
        private val held = LinkedHashMap<View, Long>()

        /** The view's tree and its pinned cards' frame, once built: a card under neither has left the view. */
        val roots = ArrayList<View>(2)

        /** The bytes the view's layers take now. */
        val used: Long get() = held.values.sum()

        /** [card] wants a layer of [w] x [h] px ([layerBytes]): true when it fits beside the others (its own earlier share replaced). */
        fun claim(card: View, w: Int, h: Int): Boolean {
            held.remove(card)
            held.keys.retainAll { it.layerType == View.LAYER_TYPE_HARDWARE && (roots.isEmpty() || inView(it)) }
            val bytes = layerBytes(w, h)
            if (used + bytes > limit) return false
            held[card] = bytes
            return true
        }

        /** [card] draws without a layer: its share is free. */
        fun release(card: View) {
            held.remove(card)
        }

        /** Whether [card] holds a share now. */
        fun holds(card: View): Boolean = held.containsKey(card)

        private fun inView(v: View): Boolean = generateSequence(v) { it.parent as? View }.any { p -> roots.any { it === p } }
    }

    /** Tests: a card of their own for a config (one that throws), before Vitro's; null for Vitro's. */
    internal var testCards: ((CardConfig, VitroCardContext) -> View?)? = null

    /**
     * Card-scoped custom properties in force while building the current card's children.
     * Internal so VitroCardBuilder.kt can reach it; VitroView owns it.
     */
    internal var inheritedCardVars: Map<String, String> = emptyMap()

    // ---- Periodic visibility re-checks (`time` and `user` conditions) ----

    /**
     * Seconds of the day that `time` conditions start or end at off the minute (`08:00:30`), per check.
     * Internal so VitroCardBuilder.kt can reach it; VitroView owns it.
     */
    internal val checkBoundaries = HashMap<() -> Unit, List<Int>>()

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
        /**
         * Takes every hardware layer off the views between [island] and the VitroView holding it ([cacheCardAsLayer]):
         * an island attached into a card that already has a layer (an auto-entities or conditional child made later,
         * in a card whose size doesn't change) would otherwise stay blank under it. Main thread; nothing outside a
         * VitroView (a More Info sheet's island) is touched.
         */
        internal fun liftLayersAbove(island: View) {
            val above = ArrayList<View>()
            var p = island.parent
            while (p is View && p !is VitroView) {
                above += p
                p = p.parent
            }
            if (p !is VitroView) return
            for (v in above) if (v.layerType == View.LAYER_TYPE_HARDWARE) v.setLayerType(View.LAYER_TYPE_NONE, null)
        }

        /** HA's `CONNECTION_LOST_TOAST_ID`, and how long a drop lasts before its toast shows. */
        private const val CONNECTION_LOST_TOAST = "connection-lost"
        private const val CONNECTION_LOST_DELAY_MS = 1_000L

        /**
         * How long a rebuilt view keeps scrolling back to where it was while its islands report their heights.
         * Internal so VitroViewRouting.kt can reach it; VitroView owns it.
         */
        internal const val RESTORE_SCROLL_MS = 5_000L

        /**
         * How long a masonry build goes on past its first screen before that screen is drawn ([SlicedBuild]): HA's
         * `_createColumns` waits for the next render once more than 16 ms went by since its slice began
         * (`hui-masonry-view.ts`).
         */
        internal const val SLICE_BUDGET_MS = 16L

        /**
         * The longest chunk of cards below a masonry view's first screen ([SlicedBuild]): with the frame that lays its
         * cards out, under the 50 ms a task may wait before the main thread counts as busy (RAIL's input budget, which
         * Clarity's main-thread probe uses too). One card that takes longer is still made whole.
         */
        internal const val REST_SLICE_BUDGET_MS = 24L

        /** A chunk and the frame before it together: under Clarity's 50 ms, less a margin for the frame's own jitter ([restBudget]). */
        internal const val FRAME_TARGET_MS = 44L

        /** The least a chunk gets however long its frame was ([restBudget]): one card or a few, not a frame each. */
        internal const val MIN_REST_SLICE_MS = 8L

        /**
         * How far down a masonry view its first pass builds ([buildMasonryLayout]), as a share of the viewport's height:
         * HA's card sizes only estimate a card's height, so a little more than the screen, not to leave its foot empty.
         */
        internal const val FIRST_SCREEN_SHARE = 1.25

        /**
         * A card that takes long to make, so a chunk starts with it ([runSlice]): a graph, a map, a logbook, a calendar
         * or a forecast, an entities card of many rows (a 20-row one took 54-91 ms on the S1), or a stack or grid
         * holding one: each type's spec says which (CardSpec.heavy). It reads nothing of the view.
         */
        internal fun isHeavyCard(card: CardConfig): Boolean =
            CardSpecs[card.type]?.heavy?.invoke(card) ?: card.childCards.any(::isHeavyCard)

        /** Whether a card is drawn through a hardware layer: never when it casts a shadow, which the layer's bounds would clip. */
        internal fun cardLayerWanted(themeElevationDp: Float, viewElevation: Float): Boolean =
            themeElevationDp == 0f && viewElevation == 0f

        /**
         * [v] or a card inside it (a stack, a grid) lets its content spill past its edges, as HA's `ha-card` does
         * ([CardSurface.contentSpills]): a hardware layer is the card's size and would cut what spills.
         */
        internal fun spillsPastCard(v: View): Boolean =
            (v as? CardSurface)?.contentSpills == true ||
                // layout-card's grid and columns are `overflow: visible` boxes: a `1fr` track at its card's min-content, or
                // a column wider than the card, paints past it (HA: layout-card at 150 px holding a 254 px tile).
                v is SpillsPastEdges ||
                (v is android.view.ViewGroup && (0 until v.childCount).any { spillsPastCard(v.getChildAt(it)) })

        /** [card] or a card inside it (a stack, a grid) plays a camera live (`camera_view: live`). */
        internal fun playsLiveVideo(card: CardConfig): Boolean =
            card.raw.optString("camera_view") == "live" || card.childCards.any(::playsLiveVideo)

        /** The share of the dashboard's area from which a card gets its own layer. */
        internal const val BIG_CARD_SHARE = 0.07f

        internal fun isBigCard(w: Int, h: Int, rootW: Int, rootH: Int): Boolean =
            rootW > 0 && rootH > 0 && w.toLong() * h >= BIG_CARD_SHARE * rootW.toLong() * rootH

        /**
         * A card layer's GPU memory: RGBA 8888 at the size Skia allocates it, each side rounded up as its approximate fit
         * does (`GrResourceProvider::MakeApprox`). A 348 x 314 entities card takes 512 x 512, 1 MB: measured on Android 10,
         * 16 layers held 16.3 MB.
         */
        internal fun layerBytes(w: Int, h: Int): Long = approxSide(w).toLong() * approxSide(h) * 4

        /** Skia's approximate fit: at least 16, the next power of two up to 1024, then the next half step of one. */
        internal fun approxSide(px: Int): Int {
            val v = maxOf(16, px)
            if (v and (v - 1) == 0) return v
            val ceil = Integer.highestOneBit(v) shl 1
            if (v <= 1024) return ceil
            val mid = (ceil shr 1) + (ceil shr 2)
            return if (v <= mid) mid else ceil
        }

        /**
         * What a view's card layers may take on a 2 GB panel ([CardLayers.BIG]): 16 MB, under half of HWUI's GPU cache at
         * the S1's 1440 x 720 (about 50 MB, [HWUI_CACHE_BYTES_PER_PIXEL]), the margin [CardLayers.ALL] keeps too, so Skia
         * keeps room for its masks and atlases (#960: layers filling the cache at 36 MB made the S1's scroll frames three
         * times slower). Every card's layer was too much there (816b3b4de measured 17 MB of GPU memory). At 8 MB the
         * Shelly Wall Display XL (1280 x 800 px, 2 GB) spent it on heavy's first 11 big cards, and its render thread
         * drew every other card on each scroll frame: 51.8 to 53.2 fps with a p95 of 33.3 ms. At 16 MB, 58.6 fps with a p95 of 16.7 ms
         * (2026-12-04, Clarity's heavy view, 3 runs each); the S1 stayed at its 60 fps ceiling. A smaller
         * screen gets less ([cardLayerBudgetBytes]).
         */
        internal const val BIG_LAYER_BUDGET_BYTES = 16L * 1024 * 1024

        /**
         * HWUI's GPU cache per pixel of the display (Android 10's `SURFACE_SIZE_MULTIPLIER`, 12 x 4 bytes; later versions
         * allow more): about 50 MB at 1440 x 720, shared by every layer, mask, glyph atlas and image the app draws.
         */
        internal const val HWUI_CACHE_BYTES_PER_PIXEL = 48L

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
        internal const val MAX_CACHED_VIEWS = 3
        /** Internal so VitroViewRouting.kt can reach it; VitroView owns it. */
        internal const val MAX_BACK_STACK = 16

        /** How many times an island card's page may die within [ISLAND_LOSS_WINDOW_MS] before it is given up for. */
        internal const val MAX_ISLAND_LOSSES = 2
        internal const val ISLAND_LOSS_WINDOW_MS = 5 * 60_000L
    }
}
