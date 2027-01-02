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
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.CardInBrowser
import dev.glassworks.engine.vitro.cards.HaMotion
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
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.LayerPool.CardLayerBudget
import dev.glassworks.engine.vitro.ui.VitroView.Companion.MAX_BACK_STACK
import dev.glassworks.engine.vitro.ui.VitroView.Companion.RESTORE_SCROLL_MS
import dev.glassworks.engine.vitro.ui.VitroView.Companion.TAG
import dev.glassworks.web.HaPageData
import org.json.JSONArray
import org.json.JSONObject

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

/** In place of [dev.glassworks.engine.vitro.data.HaText.wording]: a page built while [VitroView.setLocale] is still to come. No count of words is ever this. */
internal const val OTHER_WORDS = -1L

/**
 * Drops the previous dashboard's views and builds [index], covering live islands one frame ahead when on screen. An island whose card is
 * in the new config the same as before keeps its page. New words may still wait for a finger to go ([onceStill]): only
 * [VitroView.setLocale] is done with those, whatever builds the page meanwhile.
 */
internal fun VitroView.rebuildDashboard(index: Int) {
    val run = {
        dropBuiltViews(keepIslands = true, keepShelf = true)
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
        scroller?.restoreTargetY = 0
        scroll.removeOnLayoutChangeListener(listener)
        scroll.removeOnAttachStateChangeListener(detach)
        scroll.removeCallbacks(timeout)
    }
    scroller?.cancelRestore = stop
    scroller?.restoreTargetY = y
    scroll.addOnLayoutChangeListener(listener)
    scroll.addOnAttachStateChangeListener(detach)
    scroll.postDelayed(timeout, RESTORE_SCROLL_MS)
    // A pre-laid-out prepared subview may not lay out its inner scroller on visibility flip alone.
    scroll.requestLayout()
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
        if (!store.isMissing(id) && !scheduler.loading.inPlace(scheduler.buildingIndex, card)) scheduler.pendingGuessed?.add(id)
        null
    }
}

/**
 * A view tree produced by [buildView] before [showView] presents it: its root view, any cards deferred to sliced
 * chunks ([CardStep]), the layer budget those chunks share, the clock reading from the start of the build, and the
 * missing entities guessed while building it.
 */
internal class BuiltView(
    val root: View,
    val steps: List<CardStep>,
    val layers: CardLayerBudget,
    val clockAtStart: Long,
    val guessedStates: MutableSet<String> = HashSet(),
)

/** Resolves [viewCfg]'s effective theme against the dashboard's theme catalog, mode and user theme. */
internal fun VitroView.resolveViewTheme(viewCfg: ViewConfig): ResolvedTheme = viewTheme(viewCfg)

/**
 * Builds view [index]'s tree and attaches it to [contentHost] (and any pinned cards to [overlayLayer]) under [theme],
 * without changing history, selection, header, backdrop, global font, or visibility of the view currently on screen.
 * When [index] is not [currentViewIndex], the built tree and its overlay start `GONE` with cards marked hidden and
 * islands paused so they do not cover the active view or run until [showView] reveals them; visited views are never
 * evicted for it. With [sliceAll], every card (including the first screen) is deferred to [ViewCache.unfinished] so
 * off-screen builds run in small slices. With [nativeOnly], the [web] cards wait for the page to open. Returns null when the page has no [session] yet.
 */
internal fun VitroView.buildView(
    index: Int,
    viewCfg: ViewConfig,
    theme: ResolvedTheme,
    iconWeb: List<IconWebCard> = emptyList(),
    sliceAll: Boolean = false,
    nativeOnly: Boolean = false,
    web: Set<CardConfig> = emptySet(),
): BuiltView? {
    val clockAtStart = scheduler.sliceClock()
    val foreground = index == currentViewIndex
    val hashes = popUps.linkHashes(viewCfg)
    val baseCtx = cardContext(theme, index, viewCfg.type)?.withFontFamily(VitroFonts.familyFor(theme)) ?: return null
    val viewGate = CardGate(outer = null, shown = foreground, onEntity = if (foreground) null else { id -> baseCtx.watchEntity(id) })
    val scope = baseCtx.scope
    val routed = if (hashes.isEmpty() && iconWeb.isEmpty()) scope else scope.copy(
        popUpHashes = hashes,
        build = if (iconWeb.isEmpty()) scope.build else scope.build.copy(iconWebCards = iconWeb.map { it.card }),
    )
    val scoped = routed.withGate(viewGate)
    val cardCtx = if (scoped === scope) baseCtx else VitroCardContext(baseCtx.session, scoped)
    val pinned = ArrayList<Pair<View, FrameLayout.LayoutParams>>()
    scheduler.pendingPinned = pinned
    val deferred = ArrayList<CardStep>()
    scheduler.pendingSteps = deferred
    val prep = ArrayDeque<() -> Unit>()
    scheduler.pendingPrep = prep
    val guessed = HashSet<String>()
    scheduler.pendingGuessed = guessed
    scheduler.sliceAll = sliceAll
    // The view's old tree, if it has one, goes first: its islands wait for this build to take them back.
    dropView(index, keepIslands = true)
    baseCtx.session.cardModSizes.buildStarted(index)
    viewCache.staleViews -= index
    viewCache.viewGates[index] = viewGate
    if (nativeOnly && !foreground) viewCache.preparedNative[index] = PreparedViewInputs(isAdminForBuild(), cardCtx.scope.build, web)
    scheduler.buildingIndex = index
    val layers = layerPool.createBudget(allowSmall = foreground)
    layerPool.buildingLayers = layers
    if (foreground) clarity?.buildStarted(index)
    val split = if (foreground) buildSplit else null
    val passFrom = split?.now() ?: 0L
    android.os.Trace.beginSection("Vitro first pass")
    val refresh: FirstScreenPlan?
    val built = try {
        if (foreground) buildViewForSize(viewCfg, cardCtx) else trackOffscreenFontAsks(index) { buildViewForSize(viewCfg, cardCtx) }
    } finally {
        android.os.Trace.endSection()
        if (split != null) split.firstPassNs += split.now() - passFrom
        scheduler.pendingPinned = null
        scheduler.pendingSteps = null
        refresh = scheduler.pendingScreen
        scheduler.pendingScreen = null
        scheduler.pendingPrep = null
        scheduler.pendingGuessed = null
        scheduler.sliceAll = false
        scheduler.buildingIndex = -1
        layerPool.buildingLayers = null
    }
    layers.roots += built
    viewCache[index] = built
    viewCache.layerBudgets[index] = layers
    viewCache.builtScripts[index] = IslandScripts.of(cardCtx.resources)
    if (iconWeb.isEmpty()) viewCache.builtIconWeb.remove(index) else viewCache.builtIconWeb[index] = iconWeb
    if (!foreground) {
        viewCache.preparedViews += index
        built.visibility = GONE
        viewCache.cardsHidden[built] = true
        setWaiting(built, true)
    }
    fun attach() {
        contentHost.addView(built, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        attachPinnedCards(index, built, pinned, layers, foreground)
    }
    if (foreground) attach() else trackOffscreenFontAsks(index) { attach() }
    val unfinished = if (deferred.isNotEmpty() || prep.isNotEmpty()) {
        UnfinishedBuild(viewCfg, ArrayDeque(deferred), layers, guessed, prep, refreshScreen = refresh, tag = cardCtx.scope.build).also { viewCache.unfinished[index] = it }
    } else null
    if (unfinished != null && prep.isEmpty()) viewCache.preparedNative[index]?.partial?.begin(unfinished)
    if (foreground) {
        trimViewCache(keep = index)
    } else {
        updateIslandsShown()
        if (unfinished == null) {
            scheduler.rebuildWhenStatesLand(index, guessed.toSet())
            closePooledIslands()
        }
    }
    return BuiltView(built, deferred, layers, clockAtStart, guessed)
}

/** Attaches [pinned] cards for view [index] to its [PinnedFrame] in [overlayLayer], creating the frame on first pin. */
internal fun VitroView.attachPinnedCards(
    index: Int,
    built: View,
    pinned: List<Pair<View, FrameLayout.LayoutParams>>,
    layers: CardLayerBudget,
    foreground: Boolean,
) {
    if (pinned.isEmpty()) return
    val hiddenRoot = !foreground || viewCache.cardsHidden[built] == true
    val frame = viewCache.overlayFrames[index] ?: PinnedFrame(context, { bottomCover.area }) { footerLiftedIn(built) }.also { f ->
        layers.roots += f
        viewCache.overlayFrames[index] = f
        if (!foreground) {
            f.visibility = GONE
            viewCache.cardsHidden[f] = true
        } else if (hiddenRoot) {
            viewCache.cardsHidden[f] = true
        }
        overlayLayer.addView(f, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }
    val hide = hiddenRoot || viewCache.cardsHidden[frame] == true
    pinned.forEach { (v, lp) ->
        frame.addView(v, lp)
        if (hide) setWaiting(v, true)
    }
}

/**
 * Presents a built (or cached) view tree [viewRoot] for view [index] on screen: toggles [contentHost] and
 * [overlayLayer] visibility, restores scroll position and typed fields on first show, updates card/island active
 * state, and finishes the build or hands remaining cards to [BuildScheduler.startSliced].
 */
internal fun VitroView.showView(
    index: Int,
    viewCfg: ViewConfig,
    theme: ResolvedTheme,
    scrollBg: Boolean,
    t0: Long,
    viewRoot: View,
    cached: Boolean,
    built: BuiltView? = null,
    wasPrepared: Boolean = false,
) {
    keptViews.shown(index)
    typedFields.shown(index)
    // Keep-alive cache: toggle visibility instead of destroying built native views. Pinned cards follow their view.
    for (i in 0 until contentHost.childCount) {
        val child = contentHost.getChildAt(i)
        child.visibility = if (child === viewRoot) VISIBLE else GONE
    }
    layerPool.showBudget(viewCache.layerBudgets[index])
    // A scrolling panel background follows the card only if it fills the scroller and has no background of its own.
    val waitForPanel = scrollBg && wasPrepared && viewCfg.type == "panel" && viewCache.unfinished[index]?.steps?.isNotEmpty() == true
    if (scrollBg && !waitForPanel) applyBackdrop(theme, viewRoot)
    val activeOverlay = viewCache.overlayFrames[index]
    for (i in 0 until overlayLayer.childCount) {
        val child = overlayLayer.getChildAt(i)
        child.visibility = if (child === activeOverlay) VISIBLE else GONE
    }
    val inputs = viewCache.preparedNative.remove(index)
    // It's open: its web cards get their pages.
    inputs?.tag?.onPageRefused = null
    val partial = inputs?.partial
    // Every card may be in that was to be built ahead: the page has steps left again.
    partial?.resume(viewCache, index)
    val firstShow = !cached || wasPrepared
    if (firstShow) keptViews.built(index)
    if (wasPrepared) {
        if (viewCache.preparedFontWaiters.remove(index)) viewCache.shownWaitsForFont = true
        // Unpause cards and catch up time/filter checks before promoteFirstScreen; open the gate after cards are placed.
        updateCardsHidden()
        viewCache.viewGates[index]?.catchUpBeforeShow()
    }
    // Shown again while it's still adding its cards: its build goes on, and finishes the view ([finishBuild]).
    if (cached && scheduler.building?.index == index && scheduler.building?.foreground == true) {
        updateIslandsShown()
        updateCardsHidden()
        return
    }
    val unfinished = viewCache.unfinished[index]
    if (unfinished == null) {
        if (wasPrepared) viewCache.viewGates[index]?.show()
        val guessed = if (!cached) built?.guessedStates.orEmpty() else emptySet()
        finishBuild(index, viewCfg, t0, cached = cached, guessed = guessed, firstShow = firstShow)
        return
    }
    val clockAtPromote = built?.clockAtStart ?: scheduler.sliceClock()
    if (wasPrepared && (unfinished.prepSteps.isNotEmpty() || unfinished.steps.isNotEmpty())) {
        promoteFirstScreen(index, viewRoot, unfinished)
        if (viewCache[index] !== viewRoot) return
        if (waitForPanel) applyBackdrop(theme, viewRoot)
    }
    if (wasPrepared) viewCache.viewGates[index]?.show()
    if (unfinished.steps.isEmpty()) {
        unfinished.needsFinalLayout = false
        viewCache.unfinished.remove(index)
        finishBuild(
            index, viewCfg, t0, cached = false, slices = unfinished.slices.coerceAtLeast(1),
            longestSliceMs = unfinished.longestMs, guessed = unfinished.guessedStates, firstShow = true,
        )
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
        unfinished,
        firstSliceFrom = if (partial == null) clockAtPromote else null,
    )
}

/** Finishes any remaining section-prep steps and first-screen cards of a promoted off-screen build before its first frame. */
private fun VitroView.promoteFirstScreen(index: Int, viewRoot: View, unfinished: UnfinishedBuild) {
    if (unfinished.prepSteps.isNotEmpty()) {
        val prepPinned = ArrayList<Pair<View, FrameLayout.LayoutParams>>()
        val prepStepsOut = ArrayList<CardStep>()
        scheduler.buildingIndex = index
        layerPool.buildingLayers = unfinished.layers
        scheduler.pendingGuessed = unfinished.guessedStates
        scheduler.pendingPinned = prepPinned
        scheduler.pendingSteps = prepStepsOut
        scheduler.sliceAll = true
        val split = buildSplit
        val prepFrom = split?.now() ?: 0L
        android.os.Trace.beginSection("Vitro.promotePrep")
        try {
            // Snap visibility conditions during promoted prep so hidden sections don't fade out over 300 ms.
            HaMotion.settled {
                while (unfinished.prepSteps.isNotEmpty() && viewCache[index] === viewRoot) {
                    unfinished.prepSteps.removeFirst().invoke()
                }
            }
        } finally {
            android.os.Trace.endSection()
            if (split != null) split.firstPassNs += split.now() - prepFrom
            scheduler.buildingIndex = -1
            layerPool.buildingLayers = null
            scheduler.pendingGuessed = null
            scheduler.pendingPinned = null
            scheduler.pendingSteps = null
            scheduler.sliceAll = false
        }
        if (viewCache[index] !== viewRoot) {
            prepPinned.forEach { (v, _) ->
                releaseBuildListeners(v)
                releaseIslandsIn(v)
            }
            return
        }
        attachPinnedCards(index, viewRoot, prepPinned, unfinished.layers, foreground = true)
        if (prepStepsOut.isNotEmpty()) unfinished.steps.addAll(prepStepsOut)
    }
    var first: Map<CardConfig, Boolean>? = null
    val allMade = ArrayList<View>()
    while (viewCache[index] === viewRoot) {
        val made = ArrayList<Pair<CardStep, View>>()
        scheduler.buildingIndex = index
        layerPool.buildingLayers = unfinished.layers
        scheduler.pendingGuessed = unfinished.guessedStates
        val split = buildSplit
        val from = split?.now() ?: 0L
        android.os.Trace.beginSection("Vitro.promoteFirstScreen")
        try {
            first = unfinished.refreshScreen?.invoke()
            val iter = unfinished.steps.iterator()
            while (iter.hasNext() && viewCache[index] === viewRoot) {
                val step = iter.next()
                if (!(first?.get(step.card) ?: step.firstScreen)) continue
                iter.remove()
                made += step to step.finishCard()
            }
        } finally {
            android.os.Trace.endSection()
            if (split != null) split.firstPassNs += split.now() - from
            scheduler.buildingIndex = -1
            layerPool.buildingLayers = null
            scheduler.pendingGuessed = null
        }
        if (viewCache[index] !== viewRoot) {
            made.forEach { releaseBuildListeners(it.second); releaseIslandsIn(it.second) }
            return
        }
        var hidAny = false
        HaMotion.settled {
            for ((step, card) in made) {
                step.placeCard(card, viewCache.cardsHidden[viewRoot] == true)
                allMade += card
                if (card.visibility == GONE) hidAny = true
            }
        }
        if (!hidAny || unfinished.steps.isEmpty() || unfinished.refreshScreen == null) break
    }
    unfinished.partial?.opened({ first?.get(it) == true }, unfinished.steps)
    if (viewCache.cardsHidden[viewRoot] == true) {
        for (card in allMade) setWaiting(card, true)
    }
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
    val viewCfg = cfg.views.getOrNull(index) ?: return showWithoutViews()
    idlePreparer.onNavigate(index, inPlace)
    // A view still adding its cards stops unless it's the one shown again as it is: no card is added to a view
    // that's left. An off-screen build pauses (keeping its unfinished progress) unless this view is being force-rebuilt;
    // a foreground build for another view is cancelled and dropped.
    scheduler.building?.let { b ->
        if (!b.foreground) {
            if (b.index == index && (forceRebuild || index in viewCache.staleViews)) {
                scheduler.cancelBuild(dropPartial = false)
            } else {
                scheduler.pauseBuild()
            }
        } else if (b.index != index || forceRebuild || index in viewCache.staleViews) {
            scheduler.cancelBuild(dropPartial = b.index != index)
        }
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
    val inputs = viewCache.preparedNative[index]
    val outdated = inputs != null && (!inputs.matches(store, isAdminForBuild()) || inputs.stillFits?.invoke() == false || staleCardParts(index))
    // Nobody has seen it. If it's built now anyway, it waits for its states as a page opened for the first time does.
    if (inputs != null && (outdated || inputs.partial != null) && scheduler.wouldHoldForStates(index, viewCfg)) {
        dropView(index, keepIslands = false)
    } else if (outdated) {
        viewCache.staleViews += index
    }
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
    var wasPrepared = false
    if (cached != null) {
        wasPrepared = viewCache.preparedViews.remove(index)
        viewCache.preparedBytes.remove(index)
        // Shown again, it's the view shown last: [trimViewCache] evicts the one shown longest ago, not the one built first.
        viewCache.shownAgain(index, cached)
        if (wasPrepared) trimViewCache(keep = index)
        built = null
        viewRoot = cached
    } else {
        // dropView notes the returning grid's fields before showView normally switches the field tracker.
        if (rebuildGrid) typedFields.shown(index)
        built = buildView(index, viewCfg, theme, iconWeb) ?: return closePooledIslands()
        viewRoot = built.root
        if (scrollShare != null) currentScroll()?.restoreScrollShare(scrollShare)
    }
    showView(index, viewCfg, theme, scrollBg, t0, viewRoot, cached = cached != null, built = built, wasPrepared = wasPrepared)
}

/**
 * The view [index] is built (or shown from the cache, [cached]): the islands no card took back close, only its
 * islands run, and its metrics are reported, which is when the page counts it ready. A first build also listens
 * for the states it guessed at ([BuildScheduler.rebuildWhenStatesLand]). [slices]: how many slices a masonry build took
 * ([SlicedBuild]), and the longest of them.
 */
internal fun VitroView.finishBuild(
    index: Int,
    viewCfg: ViewConfig,
    t0: Long,
    cached: Boolean,
    slices: Int = 1,
    longestSliceMs: Long = -1,
    guessed: Set<String> = emptySet(),
    firstShow: Boolean = !cached,
) {
    if (guessed.isNotEmpty()) {
        scheduler.rebuildWhenStatesLand(index, guessed.toSet())
    }
    // First the view's own fields: what [KeptViews] has is for a view that wasn't on screen as it went.
    typedFields.finished(index, built = firstShow)
    if (firstShow) keptViews.finished(index)
    // Islands the build didn't take back (their card is gone or changed) close; only this view's islands run.
    closePooledIslands()
    updateIslandsShown()
    updateCardsHidden()
    popUps.shown(viewCfg, rebuilt = firstShow)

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
    if (firstShow) report.logIslands()
    onMetrics?.invoke(metrics)
    idlePreparer.onViewFinished(index)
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
        val oldest = viewCache.nextToEvict(keep, keptViews.home(), currentViewIndex) ?: return
        keptViews.drop(oldest)
    }
}

internal fun VitroView.clearOverlay() {
    viewCache.overlayFrames.clear()
    for (i in overlayLayer.childCount - 1 downTo 0) if (!shelf.owns(overlayLayer.getChildAt(i))) overlayLayer.removeViewAt(i)
}

internal fun VitroView.applyBackdrop(theme: ResolvedTheme, viewRoot: View? = null) =
    backdropController.apply(theme, viewRoot)

internal fun VitroView.wrapViewInScroller(view: ViewConfig, ctx: VitroCardContext, layoutCard: String?, container: View): View {
    val scroll = ViewportCull.Scroller(context).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
    }
    // Columns and grid sections draw only the cards near the viewport: the render thread walks only those ([ViewportCull]).
    // The scroller holds its culling, and nothing else does: a view dropped or rebuilt takes it along.
    val sectionsView = container as? SectionsViewLayout
    val cull = if (ScrollPath.cull) ViewportCull(scroll).also { scroll.cull = it } else null
    scroll.setOnScrollChangeListener { _, _, _, _, _ ->
        cull?.onScrolled()
        sectionsView?.updateStickyFooter()
        if (scroll === currentScroll()) { scheduler.hand.moved(); idlePreparer.onUserActivity() }
    }
    if (cull != null || sectionsView?.footer != null) {
        scroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            cull?.onLayout()
            sectionsView?.updateStickyFooter()
        }
    }
    // layout-card's views draw no badges, and a sections view draws its own in its header ([buildSectionsView]).
    val withBadges = if (view.badges.isNotEmpty() && layoutCard == null && !view.isSectionsLayout) {
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // hui-masonry-view's `hui-view-badges` (hui-sidebar-view's too), `margin: 4px 8px`: on as many rows as they
            // need, 8 px under the top (4 and 4) and 8 over the first card (4 and the card's own 4, which the cards' container has above them).
            addView(buildBadgeBar(view.badges, ctx, wrap = true, side = px(8f)), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(8f) })
            addView(container, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    } else {
        container
    }
    scroll.addView(withBadges, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    // A subview keeps HA's toolbar, its back arrow, even with the kiosk's header hidden (#1001): fixed, as HA's.
    return if (view.subview) SubviewFrame(context, subviewBackRow(view, ctx), scroll,
        banner = if (drawnDashboard() == dev.glassworks.engine.vitro.model.HomeDashboardStrategy.PANEL) HomeWelcomeBanner(context, this, inSubview = true) else null) else scroll
}
