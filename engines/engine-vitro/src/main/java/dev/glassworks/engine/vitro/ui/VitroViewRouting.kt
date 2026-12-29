/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.View.GONE
import android.view.View.OnAttachStateChangeListener
import android.view.View.OnLayoutChangeListener
import android.view.View.VISIBLE
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams
import android.widget.ScrollView
import dev.glassworks.engine.CardInBrowser
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.CompatChecker
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.fonts.WebFonts
import dev.glassworks.engine.vitro.logCardType
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.NATIVE_VIEW_TYPES
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeBackground
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.LayerPool.CardLayerBudget
import dev.glassworks.engine.vitro.ui.VitroView.Companion.MAX_BACK_STACK
import dev.glassworks.engine.vitro.ui.VitroView.Companion.RESTORE_SCROLL_MS
import dev.glassworks.engine.vitro.ui.VitroView.Companion.TAG
import dev.glassworks.web.HaPageData
import org.json.JSONArray
import org.json.JSONObject

internal fun VitroView.redrawForFonts() {
    // Only the view on screen redraws (and so asks for fonts), and only for its own dashboard's fonts: a redraw
    // sets the loader up for this view, which would take it away from the view that asked. Another view catches
    // up when it's attached again.
    val mine = fontsFor ?: return
    if (!isAttachedToWindow || !WebFonts.isConfiguredFor(mine.first, mine.second)) {
        fontsStale = true
        return
    }
    rebuildForFonts()
}

/** Builds the current view again, which also sets the font loader up for this view's dashboard. */
internal fun VitroView.rebuildForFonts() {
    fontsStale = false
    header.clear()
    sidebar.refresh()
    openSheet?.rebuildForFonts()
    val cfg = dashboard ?: return
    if (cfg.views.getOrNull(currentViewIndex) == null) return
    val run = {
        // HA's page re-renders in place: the view stays where it was scrolled.
        val scrolledTo = currentScroll()?.scrollY ?: 0
        dropBuiltViews(keepIslands = true, rebuilding = true)
        renderView(currentViewIndex, forceRebuild = true, inPlace = true)
        if (scrolledTo > 0) currentScroll()?.let { scrollOnLayout(it, scrolledTo) }
    }
    if (scheduler.hasDeferredRebuild) return
    if (coverLiveIslandsForRebuild()) scheduler.deferRebuild(replace = false, run) else run()
}

/**
 * The theme changed: the native cards are built again in it, and each island keeps its page, restyled to the
 * new theme over its bridge ([WebIslandCardView.handOff]).
 */
internal fun VitroView.rebuildForTheme() {
    val run = {
        // HA's page re-renders in place: the view stays where it was scrolled.
        val scrolledTo = currentScroll()?.scrollY ?: 0
        keptViews.rememberAll()
        dropBuiltViews(keepIslands = true, rebuilding = true)
        // HA's frontend shows the view now, in its own theme: the native one behind it is built as it opens.
        if (webViewIndex != null) closePooledIslands()
        else {
            dashboard?.let { renderView(currentViewIndex, forceRebuild = true, inPlace = true) }
            if (scrolledTo > 0) currentScroll()?.let { scrollOnLayout(it, scrolledTo) }
        }
    }
    if (scheduler.hasDeferredRebuild) return
    if (coverLiveIslandsForRebuild()) scheduler.deferRebuild(replace = false, run) else run()
}

/** Drops the previous dashboard's views and builds [index], covering live islands one frame ahead when on screen. */
internal fun VitroView.rebuildDashboard(index: Int) {
    val run = {
        dropBuiltViews(keepIslands = true)
        header.clear()
        renderView(index, forceRebuild = true)
    }
    if (isAttachedToWindow && (scheduler.hasDeferredRebuild || coverLiveIslandsForRebuild())) scheduler.deferRebuild(replace = true, run)
    else run()
}

/**
 * Scrolls [scroll] to [y] as it's laid out: before that it has no content to scroll, and the content grows later
 * (a masonry view's later chunks, an island reporting its height), so each layout scrolls on (clamped to the
 * content there is) until [y] is reached. It stops then, when anything else moved the scroll since (the user), when
 * the scroll view leaves the window (its tree replaced), or [RESTORE_SCROLL_MS] after the last layout: a view still
 * being built lays out at each chunk, so it waits for the whole build.
 */
internal fun VitroView.scrollOnLayout(scroll: ScrollView, y: Int) {
    val scroller = scroll as? ViewportCull.Scroller
    scroller?.cancelRestore?.invoke()
    lateinit var stop: () -> Unit
    val timeout = Runnable { stop() }
    val listener = object : OnLayoutChangeListener {
        var placed = -1

        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
            if (placed >= 0 && v.scrollY != placed) return stop()
            v.scrollTo(0, y)
            placed = v.scrollY
            if (placed >= y) return stop()
            v.removeCallbacks(timeout)
            v.postDelayed(timeout, RESTORE_SCROLL_MS)
        }
    }
    val detach = object : OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) = stop()
    }
    stop = {
        scroller?.cancelRestore = null
        scroll.removeOnLayoutChangeListener(listener)
        scroll.removeOnAttachStateChangeListener(detach)
        scroll.removeCallbacks(timeout)
    }
    scroller?.cancelRestore = stop
    scroll.addOnLayoutChangeListener(listener)
    scroll.addOnAttachStateChangeListener(detach)
    scroll.postDelayed(timeout, RESTORE_SCROLL_MS)
}

/**
 * What the dashboard's look is made of in [catalog]: for each theme its header, views and cards ask for, the theme Home
 * Assistant picks for it in [dark] mode and that theme's definition. Equal inputs draw the same dashboard. Null
 * without a dashboard.
 */
internal fun VitroView.themeInputs(catalog: ThemeCatalog, dark: Boolean, userTheme: String?): List<Any?>? {
    val cfg = dashboard ?: return null
    // The toolbar and subview Back row follow the page even if every view specifies a theme.
    val asked = linkedSetOf(userTheme)
    fun cardThemes(json: Any?) {
        when (json) {
            is org.json.JSONObject -> json.keys().forEach { k ->
                val v = json.opt(k)
                if (k == "theme" && v is String) asked += v else cardThemes(v)
            }
            is org.json.JSONArray -> for (i in 0 until json.length()) cardThemes(json.opt(i))
        }
    }
    for (v in cfg.views) {
        asked += v.theme ?: userTheme
        v.cards.forEach { cardThemes(it.raw) }
        v.badges.forEach { cardThemes(it.raw) }
        v.allSections.forEach { section -> section.cards.forEach { cardThemes(it.raw) } }
        v.header.card?.let { cardThemes(it.raw) }
        v.footer.card?.let { cardThemes(it.raw) }
    }
    // The HA release too: its base theme changes with it (a cover's active color in 2026.12), but not with a patch.
    return listOf<Any?>(dark, HaRelease.drawnBy(catalog.haVersion), catalog.profile?.primaryColor, catalog.profile?.accentColor) + asked.map { name ->
        val picked = ThemeResolver.pickedName(catalog, dark, name)
        picked to catalog.themes[picked]
    }
}

/** [card]'s state now, or null: [stateForBuild] without noting a missing one (no build is waiting on it). */
internal fun VitroView.peekState(card: CardConfig): EntityState? = card.entity?.let { store[it] }

/**
 * The build's look at [card]'s state; one that hasn't arrived yet is noted, so the view is built again when it
 * lands. An entity HA has said it doesn't have ([EntityStore.isMissing]) isn't a guess: HA's frontend draws the
 * view without it too, and when HA adds it later each card takes it in place, as a hass update does, keeping what
 * it drew before (a logbook's rows, a button row's layout). Built again whole, every card on the view was drawn
 * fresh instead: on the device run's transition screens, one entity coming back redrew every other card's change
 * from scratch (the `t-*` cards of exp/vitro's run 46804049500).
 */
internal fun VitroView.stateForBuild(card: CardConfig): EntityState? {
    val id = card.entity ?: return null
    return store[id] ?: run {
        if (!store.isMissing(id) && !scheduler.loading.inPlace(scheduler.buildingIndex, card)) guessedStates += id
        null
    }
}

/**
 * A view tree produced by [buildView] before [showView] presents it: its root view, any cards deferred to sliced
 * chunks ([CardStep]), the layer budget those chunks share, and the clock reading from the start of the build.
 */
internal class BuiltView(
    val root: View,
    val steps: List<CardStep>,
    val layers: CardLayerBudget,
    val clockAtStart: Long,
)

/** Resolves [viewCfg]'s effective theme against the dashboard's theme catalog, mode and user theme. */
internal fun VitroView.resolveViewTheme(viewCfg: ViewConfig): ResolvedTheme = viewTheme(viewCfg)

/**
 * Builds view [index]'s tree and attaches it to [contentHost] (and any pinned cards to [overlayLayer]) under [theme],
 * without changing history, selection, header, backdrop, global font, or visibility of the view currently on screen.
 * When [index] is not [currentViewIndex], the built tree and its overlay start `GONE` with cards marked hidden so they
 * do not cover the active view or render live updates until [showView] reveals them. Returns null when the page has no
 * [session] yet.
 */
internal fun VitroView.buildView(
    index: Int,
    viewCfg: ViewConfig,
    theme: ResolvedTheme,
    iconWeb: List<IconWebCard> = emptyList(),
): BuiltView? {
    val clockAtStart = scheduler.sliceClock()
    // The view's body font rides on the cards' context, not only on VitroFonts.family: a card that builds a
    // child later (auto-entities' refresh) while another view is shown still gets this view's font.
    val hashes = popUps.linkHashes(viewCfg)
    val baseCtx = cardContext(theme, index, viewCfg.type)?.withFontFamily(VitroFonts.familyFor(theme)) ?: return null
    val cardCtx = if (hashes.isEmpty() && iconWeb.isEmpty()) baseCtx else VitroCardContext(
        baseCtx.session,
        baseCtx.scope.copy(
            popUpHashes = hashes,
            build = if (iconWeb.isEmpty()) baseCtx.scope.build else baseCtx.scope.build.copy(iconWebCards = iconWeb.map { it.card }),
        ),
    )
    val pinned = ArrayList<Pair<View, FrameLayout.LayoutParams>>()
    scheduler.pendingPinned = pinned
    val deferred = ArrayList<CardStep>()
    scheduler.pendingSteps = deferred
    guessedStates.clear()
    // The view's old tree, if it has one, goes first: its islands wait for this build to take them back.
    dropView(index, keepIslands = true)
    viewCache.staleViews -= index
    scheduler.buildingIndex = index
    val layers = CardLayerBudget(layerPool.budgetBytes())
    layerPool.buildingLayers = layers
    val foreground = index == currentViewIndex
    if (foreground) clarity?.buildStarted(index)
    val split = if (foreground) buildSplit else null
    val passFrom = split?.now() ?: 0L
    android.os.Trace.beginSection("Vitro first pass")
    val built = try {
        buildViewForSize(viewCfg, cardCtx)
    } finally {
        android.os.Trace.endSection()
        if (split != null) split.firstPassNs += split.now() - passFrom
        scheduler.pendingPinned = null
        scheduler.pendingSteps = null
        scheduler.buildingIndex = -1
        layerPool.buildingLayers = null
    }
    layers.roots += built
    viewCache[index] = built
    viewCache.builtScripts[index] = IslandScripts.of(cardCtx.resources)
    if (iconWeb.isEmpty()) viewCache.builtIconWeb.remove(index) else viewCache.builtIconWeb[index] = iconWeb
    if (!foreground) {
        built.visibility = GONE
        viewCache.cardsHidden[built] = true
        forEachCard(built) { it.setViewHidden(true) }
    }
    contentHost.addView(built, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    if (pinned.isNotEmpty()) {
        val frame = PinnedFrame(context, { bottomCover.area }) { footerLiftedIn(built) }
        pinned.forEach { (v, lp) -> frame.addView(v, lp) }
        layers.roots += frame
        viewCache.overlayFrames[index] = frame
        if (!foreground) {
            frame.visibility = GONE
            viewCache.cardsHidden[frame] = true
            forEachCard(frame) { it.setViewHidden(true) }
        }
        overlayLayer.addView(frame, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }
    trimViewCache(keep = index)
    keptViews.built(index)
    return BuiltView(built, deferred, layers, clockAtStart)
}

/**
 * Presents a built (or cached) view tree [viewRoot] for view [index] on screen: toggles [contentHost] and
 * [overlayLayer] visibility, updates card/island active state, restores typed fields, and finishes the build or hands
 * remaining cards to [BuildScheduler.startSliced].
 */
internal fun VitroView.showView(
    index: Int,
    viewCfg: ViewConfig,
    theme: ResolvedTheme,
    scrollImageBg: Boolean,
    t0: Long,
    viewRoot: View,
    cached: Boolean,
    built: BuiltView? = null,
) {
    keptViews.shown(index)
    typedFields.shown(index)
    // Keep-alive cache: toggle visibility instead of destroying built native views. Pinned cards follow their view.
    for (i in 0 until contentHost.childCount) {
        val child = contentHost.getChildAt(i)
        child.visibility = if (child === viewRoot) VISIBLE else GONE
    }
    if (scrollImageBg) applyBackdrop(theme, viewRoot)
    val activeOverlay = viewCache.overlayFrames[index]
    for (i in 0 until overlayLayer.childCount) {
        val child = overlayLayer.getChildAt(i)
        child.visibility = if (child === activeOverlay) VISIBLE else GONE
    }
    // Shown again while it's still adding its cards: its build goes on, and finishes the view ([finishBuild]).
    if (cached && scheduler.building?.index == index) {
        updateIslandsShown()
        updateCardsHidden()
        return
    }
    val steps = built?.steps.orEmpty()
    if (steps.isEmpty()) {
        finishBuild(index, viewCfg, t0, cached = cached)
        return
    }
    typedFields.putBack(index)
    // The first screen is on screen; the cards below it follow ([SlicedBuild]), while 16 ms of the build are left
    // now, the rest once that screen is drawn.
    updateIslandsShown()
    updateCardsHidden()
    scheduler.startSliced(
        index,
        viewCfg,
        t0,
        steps,
        built?.layers ?: CardLayerBudget(layerPool.budgetBytes()),
        firstSliceFrom = built?.clockAtStart ?: scheduler.sliceClock(),
    )
}

/** [inPlace]: the view on screen is built again as it was, for a theme or a width: nobody opened it. */
internal fun VitroView.renderView(index: Int, forceRebuild: Boolean, pushHistory: Boolean = true, inPlace: Boolean = false, freshVisit: Boolean = false) {
    if (scheduler.hasDeferredRebuild) {
        keptViews.rememberAll()
        dropBuiltViews(keepIslands = true, rebuilding = inPlace)
        header.clear()
    }
    // Nothing to build: no island a rebuild gave up waits for it.
    val cfg = dashboard ?: return closePooledIslands()
    val viewCfg = cfg.views.getOrNull(index) ?: return closePooledIslands()
    // A view still adding its cards stops unless it's the one shown again as it is: no card is added to a view
    // that's left. Another view's half-built tree goes; a rebuild of the same view takes its islands back below.
    scheduler.building?.let { b ->
        if (b.index != index || forceRebuild || index in viewCache.staleViews) scheduler.cancelBuild(dropPartial = b.index != index)
    }
    // Whether the view goes to HA's frontend, and which of its cards go to islands, is decided once the resources
    // are known: the decision made then is the one that stands. The connecting screen stays meanwhile.
    if (scheduler.holdForResources(index, cfg)) {
        // The view the page waits on is the current one: a rebuild meanwhile (the user's light or dark choice, a
        // theme, the header) renders it, not the index before, which would take the wait over (Greptile on #952).
        // Whether it goes to HA's frontend is still decided once the resources are known.
        currentViewIndex = index
        for (i in 0 until contentHost.childCount) contentHost.getChildAt(i).visibility = GONE
        for (i in 0 until overlayLayer.childCount) overlayLayer.getChildAt(i).visibility = GONE
        updateIslandsShown()
        updateCardsHidden()
        return
    }
    scheduler.routeLog.onResourcesReady(this, cfg)
    // Before anything is selected or built: the page leaves for HA's frontend, and this view stays as it was. No
    // build follows, so no island a rebuild gave up waits for one.
    val previousIcons = viewCache.builtIconWeb[index].orEmpty()
    val route = if (inPlace && webViewIndex == null) null else iconSetRoute(viewCfg, IslandScripts.of(resourcesList))
    val iconWeb = route?.islands ?: previousIcons
    onWebView?.let { show ->
        fallbackDecision(viewCfg, iconRoute = route, builtIcons = iconWeb)?.let { decision ->
            scheduler.cancelBuild(dropPartial = true)
            closePooledIslands()
            webViewIndex = index
            show(viewCfg, decision)
            return
        }
    }
    if (onViewLink?.invoke(viewCfg) == true) {
        scheduler.cancelBuild(dropPartial = true)
        closePooledIslands()
        webViewIndex = index
        return
    }
    val fromWeb = webViewIndex != null
    webViewIndex = null
    val t0 = SystemClock.elapsedRealtime()
    val prev = currentViewIndex
    if (pushHistory && !forceRebuild && prev != index && cfg.views.getOrNull(prev) != null) {
        viewBackStack.addLast(prev)
        while (viewBackStack.size > MAX_BACK_STACK) viewBackStack.removeFirst()
    }
    // hui-root restores on popstate. A fresh visit includes subviews and a return from HA's page,
    // where currentViewIndex still names the last native view.
    if (freshVisit && (prev != index || fromWeb)) keptViews.startAtTop(index, viewCache.viewKey(viewCfg))
    currentViewIndex = index
    hideStatus()

    val theme = resolveViewTheme(viewCfg)
    VitroFonts.family = VitroFonts.familyFor(theme)
    val scrollBg = theme.background.hasScrollingLayers
    if (!scrollBg) applyBackdrop(theme)
    val iconWebChanged = !previousIcons.sameCards(iconWeb)
    val candidate = if (forceRebuild || iconWebChanged || index in viewCache.staleViews) null else viewCache[index]
    val rebuildGrid = candidate != null && sectionsIn(candidate)?.prepareToShow?.invoke() == false
    val cached = if (rebuildGrid) null else candidate
    val scrollShare = if (rebuildGrid) currentScroll()?.scrollShare() else null
    // The title can be the first (or only) text asking for a face from a dashboard stylesheet.
    var fontsChanged = false
    if (cached == null) session?.let {
        WebFonts.configure(it.haBase, resourcesList, HaPageData.cacheDir(context))
        val nextFonts = it.haBase to resourcesList
        fontsChanged = fontsFor != nextFonts
        fontsFor = nextFonts
    }
    refreshHeader(selectionOnly = !fontsChanged)
    onThemeResolved?.invoke(theme)
    onViewSelected?.invoke(viewCfg)

    // A pending subview's temporary toolbar is the only toolbar directly in the host. Once
    // built, its own frame contains the Back row. A navigation away drops the temporary one too.
    if (contentHost.getChildAt(0) is SubviewToolbar) contentHost.removeViewAt(0)
    // A first build waits for the view's states, as HA's frontend renders a view's cards once hass has them.
    // Only a first build waits: a stale view (a dead island, [islandPagesGone]) still has its tree, and builds now.
    if (cached == null && viewCache[index] == null && scheduler.holdForStates(index, viewCfg)) {
        if (scrollBg) applyBackdrop(theme)
        // The previous view's cards don't stay on screen (and tappable) under this view's tab while it waits.
        for (i in 0 until contentHost.childCount) contentHost.getChildAt(i).visibility = GONE
        for (i in 0 until overlayLayer.childCount) overlayLayer.getChildAt(i).visibility = GONE
        if (viewCfg.subview) cardContext(theme, index, viewCfg.type)?.let { ctx ->
            contentHost.addView(subviewBackRow(viewCfg, ctx), 0, LayoutParams(MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        updateIslandsShown()
        updateCardsHidden()
        return
    }
    val built: BuiltView?
    val viewRoot: View
    if (cached != null) {
        // Shown again, it's the view shown last: [trimViewCache] evicts the one shown longest ago, not the one built first.
        viewCache.shownAgain(index, cached)
        built = null
        viewRoot = cached
    } else {
        // dropView notes the returning grid's fields before showView normally switches the field tracker.
        if (rebuildGrid) typedFields.shown(index)
        built = buildView(index, viewCfg, theme, iconWeb) ?: return closePooledIslands()
        viewRoot = built.root
        if (scrollShare != null) currentScroll()?.restoreScrollShare(scrollShare)
    }
    showView(index, viewCfg, theme, scrollBg, t0, viewRoot, cached = cached != null, built = built)
}

/**
 * The view [index] is built (or shown from the cache, [cached]): the islands no card took back close, only its
 * islands run, and its metrics are reported, which is when the page counts it ready. A first build also listens
 * for the states it guessed at ([BuildScheduler.rebuildWhenStatesLand]). [slices]: how many slices a masonry build took
 * ([SlicedBuild]), and the longest of them.
 */
internal fun VitroView.finishBuild(index: Int, viewCfg: ViewConfig, t0: Long, cached: Boolean, slices: Int = 1, longestSliceMs: Long = -1) {
    if (!cached) {
        scheduler.rebuildWhenStatesLand(index, guessedStates.toSet())
    }
    // First the view's own fields: what [KeptViews] has is for a view that wasn't on screen as it went.
    typedFields.finished(index, built = !cached)
    if (!cached) keptViews.finished(index)
    // Islands the build didn't take back (their card is gone or changed) close; only this view's islands run.
    closePooledIslands()
    updateIslandsShown()
    updateCardsHidden()
    popUps.shown(viewCfg, rebuilt = !cached)

    val elapsed = SystemClock.elapsedRealtime() - t0
    // The report follows the tree on screen: a cached tree keeps the card-mod state it was built with. Its config and
    // scripts are the ones it was built with, so a tab shown again from the cache reports what its build worked out.
    val scripts = viewCache.builtScripts[index] ?: IslandScripts.of(resourcesList)
    val iconWeb = viewCache.builtIconWeb[index].orEmpty()
    val report = viewCache.builtReports[index]?.takeIf { it.view === viewCfg && it.scripts === scripts }
        ?: BuiltViewReport(viewCfg, scripts, bubbleWebCards(viewCfg), iconWeb).also { if (viewCache[index] != null) viewCache.builtReports[index] = it }
    val metrics = VitroMetrics(
        viewTitle = viewCfg.title,
        viewType = viewCfg.type,
        buildTimeMs = elapsed,
        nativeCoreCards = report.tiers[CardTier.NATIVE_CORE] ?: 0,
        nativeHacsCards = report.tiers[CardTier.NATIVE_HACS] ?: 0,
        webIslandCards = report.tiers[CardTier.WEB_ISLAND] ?: 0,
        subscribedEntities = CardRouter.referencedEntities(viewCfg).size,
        cacheHit = cached,
        islands = report.islands,
        viewIndex = index,
        islandCards = report.islandCards,
    )
    lastMetrics = metrics
    val sliced = if (slices > 1) ", slices=$slices, longest slice=$longestSliceMs ms" else ""
    Log.i(
        TAG,
        "View '${index + 1}' (${metrics.viewType.takeIf { it in NATIVE_VIEW_TYPES } ?: "unknown"}) built in ${metrics.buildTimeMs} ms " +
            "(cache=${metrics.cacheHit}, core=${metrics.nativeCoreCards}, hacs=${metrics.nativeHacsCards}, " +
            "islands=${metrics.webIslandCards}, entities=${metrics.subscribedEntities}$sliced)",
    )
    if (!cached) report.logIslands()
    onMetrics?.invoke(metrics)
    if (dev.glassworks.platform.Platform.hasHardwareShapeShadows && isAttachedToWindow) {
        android.os.Looper.myQueue().addIdleHandler {
            if (isAttachedToWindow) {
                val t = headerTheme()
                val dialogDp = cardContext(t, viewIndex = -1)?.dp ?: context.resources.displayMetrics.density
                dev.glassworks.engine.vitro.cards.DialogShadow.prewarm(t.dark, dialogDp, dev.glassworks.engine.vitro.cards.DialogCorners.dialog(t) * dialogDp)
            }
            false
        }
    }
}

/**
 * What [finishBuild] reports about [view] built with [scripts]: its cards by tier, and those that run in an island
 * page, with why. Both are the config's and the scripts' alone, so one is kept for each cached view
 * ([VitroView.builtReports]). [themed]: the Bubble cards the theme it was built in makes web cards ([ThemedBubbles]).
 */
internal class BuiltViewReport(
    val view: ViewConfig,
    val scripts: IslandScripts,
    themed: List<ThemedBubbles.Web> = emptyList(),
    iconWeb: List<IconWebCard> = emptyList(),
) {
    private val extraIcons = iconWeb.filter { ic -> themed.none { it.card === ic.card } }
    val tiers: Map<CardTier, Int> = CardRouter.tierCounts(view, scripts, themed.map { it.card } + extraIcons.map { it.card })
    private val pages = CompatChecker.islands(view, scripts, iframes = true)

    /** The cards that fall back to an island (not the `iframe` cards Vitro draws), with why. */
    private val fallbacks = pages.filter { it.verdict.type != "iframe" || !it.verdict.isNative }
    val islands: List<String> = fallbacks.map { "${it.path}: ${it.verdict.reasons.joinToString("; ")}" }

    /** The checker's full paths and reasons can include titles, entity ids and option values. */
    fun logIslands() {
        fallbacks.forEachIndexed { i, entry ->
            Log.i(TAG, "Island ${i + 1}: ${logCardType(entry.verdict.type)}")
        }
    }

    /** Every card that runs in an island page, `iframe` cards too (Settings → Labs). */
    val islandCards: List<CardInBrowser> =
        pages.map { CardInBrowser(it.path, it.verdict.reasons.joinToString("; ")) } +
            themed.map { it.inBrowser } +
            extraIcons.map { it.inBrowser }
}

/**
 * Keeps at most [ViewCache.MAX_CACHED_VIEWS] built views alive, evicting the one shown longest ago that is not [keep]:
 * [viewCache] is in the order the views were last shown ([renderView] moves a view shown from it to the end).
 */
internal fun VitroView.trimViewCache(keep: Int) {
    while (true) {
        val oldest = viewCache.nextToEvict(keep, keptViews.home()) ?: return
        keptViews.drop(oldest)
    }
}

internal fun VitroView.clearOverlay() {
    viewCache.overlayFrames.clear()
    overlayLayer.removeAllViews()
}

internal fun VitroView.applyBackdrop(theme: ResolvedTheme, viewRoot: View? = null) =
    backdropController.apply(theme, viewRoot)
