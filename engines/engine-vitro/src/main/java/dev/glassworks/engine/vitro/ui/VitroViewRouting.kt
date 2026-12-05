/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.Rect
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
import dev.glassworks.engine.vitro.fonts.WebFonts
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.theme.CssBackground
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeBackground
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.LayerPool.CardLayerBudget
import dev.glassworks.engine.vitro.ui.VitroView.Companion.MAX_BACK_STACK
import dev.glassworks.engine.vitro.ui.VitroView.Companion.MAX_CACHED_VIEWS
import dev.glassworks.engine.vitro.ui.VitroView.Companion.RESTORE_SCROLL_MS
import dev.glassworks.engine.vitro.ui.VitroView.Companion.SLICE_BUDGET_MS
import dev.glassworks.engine.vitro.ui.VitroView.Companion.TAG
import dev.glassworks.engine.vitro.ui.VitroView.ResourceHold
import dev.glassworks.engine.vitro.ui.VitroView.Wait
import kotlin.math.hypot
import org.json.JSONArray
import org.json.JSONObject

/**
 * True when view [index]'s first build waits for the resources' answer: none yet for this server, and the view
 * isn't built. Past [holdFirstBuildForResourcesMs] it builds without them.
 */
internal fun VitroView.holdForResources(index: Int, cfg: DashboardConfig): Boolean {
    if (resourcesKnown || holdFirstBuildForResourcesMs <= 0 || viewCache[index] != null) return false
    resourceHold?.let { h ->
        if (h.index == index && h.config === cfg) return true
        mainHandler.removeCallbacks(h.timeout)
    }
    lateinit var hold: ResourceHold
    hold = ResourceHold(index, cfg, Runnable {
        if (resourceHold !== hold) return@Runnable
        resourceHold = null
        // No answer in time (a Home Assistant that never sends one): built as if it had none, from now on.
        resourcesKnown = true
        Log.w(TAG, "No Lovelace resources after $holdFirstBuildForResourcesMs ms: building without them")
        if (dashboard === cfg) renderView(index, forceRebuild = false, pushHistory = false)
    })
    resourceHold = hold
    mainHandler.postDelayed(hold.timeout, holdFirstBuildForResourcesMs)
    return true
}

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
    val cfg = dashboard ?: return
    if (cfg.views.getOrNull(currentViewIndex) == null) return
    dropBuiltViews(keepIslands = true)
    renderView(currentViewIndex, forceRebuild = true)
}

/**
 * The theme changed: the native cards are built again in it, and each island keeps its page, restyled to the
 * new theme over its bridge ([WebIslandCardView.handOff]).
 */
internal fun VitroView.rebuildForTheme() {
    dropBuiltViews(keepIslands = true)
    dashboard?.let { renderView(currentViewIndex, forceRebuild = true) }
}

/**
 * Scrolls [scroll] to [y] as it's laid out: before that it has no content to scroll, and the content grows later
 * (a masonry view's later chunks, an island reporting its height), so each layout scrolls on (clamped to the
 * content there is) until [y] is reached. It stops then, when anything else moved the scroll since (the user), when
 * the scroll view leaves the window (its tree replaced), or [RESTORE_SCROLL_MS] after the last layout: a view still
 * being built lays out at each chunk, so it waits for the whole build.
 */
internal fun VitroView.scrollOnLayout(scroll: ScrollView, y: Int) {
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
        scroll.removeOnLayoutChangeListener(listener)
        scroll.removeOnAttachStateChangeListener(detach)
        scroll.removeCallbacks(timeout)
    }
    scroll.addOnLayoutChangeListener(listener)
    scroll.addOnAttachStateChangeListener(detach)
    scroll.postDelayed(timeout, RESTORE_SCROLL_MS)
}

/**
 * What the dashboard's look is made of in [catalog]: for each theme its views and cards ask for, the theme Home
 * Assistant picks for it in [dark] mode and that theme's definition. Equal inputs draw the same dashboard. Null
 * without a dashboard.
 */
internal fun VitroView.themeInputs(catalog: ThemeCatalog, dark: Boolean, userTheme: String?): List<Any?>? {
    val cfg = dashboard ?: return null
    val asked = LinkedHashSet<String?>()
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
        v.sections.forEach { section -> section.cards.forEach { cardThemes(it.raw) } }
    }
    // The HA release too: its base theme changes with it (a cover's active color in 2026.12).
    return listOf<Any?>(dark, catalog.haVersion) + asked.map { name ->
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
    return store[id] ?: run { if (!store.isMissing(id)) guessedStates += id; null }
}

/**
 * True when the first build of view [index] waits: one of its entities isn't known yet (no state, and HA hasn't
 * said it doesn't exist). Views share entities (a dashboard's header cards), so one known entity says little: a
 * view built with most of its states missing renders, and lays out, every card again as they land. It's built
 * once every entity is known (HA's first event for the subscription that asked for them), or after
 * [holdFirstBuildForStatesMs].
 */
internal fun VitroView.holdForStates(index: Int, viewCfg: ViewConfig): Boolean {
    if (holdFirstBuildForStatesMs <= 0 || index in waited) return false
    holding?.let { if (it.index == index) return true }
    holding?.cancel?.invoke()
    holding = null
    val refs = CardRouter.referencedEntities(viewCfg)
    // A view that picks its entities at run time (auto-entities) names none of them: it waits for HA's answer for
    // every entity, as HA's frontend draws a view once hass has every state. Built before, it matches nothing.
    val all = CardRouter.followsAllEntities(viewCfg)
    fun known() = refs.all { store[it] != null || store.isMissing(it) } && (!all || store.answeredAll)
    if ((refs.isEmpty() && !all) || known()) return false
    val config = dashboard
    lateinit var timeout: Runnable
    lateinit var mine: Wait
    fun release() {
        if (holding !== mine) return
        holding = null
        mine.cancel()
        waited += index
        if (dashboard === config && currentViewIndex == index && viewCache[index] == null) {
            renderView(index, forceRebuild = false, pushHistory = false)
        }
    }
    timeout = Runnable { release() }
    // One check queued at a time: a snapshot tells hundreds of entities at once, on the socket's thread.
    val checkQueued = java.util.concurrent.atomic.AtomicBoolean(false)
    val check = Runnable {
        checkQueued.set(false)
        if (known()) release()
    }
    fun queueCheck() {
        if (checkQueued.compareAndSet(false, true)) mainHandler.post(check)
    }
    // Each unknown entity's listener hears its state land, and HA's answer that it doesn't exist (markSnapshot).
    val unsubs = refs.filter { store[it] == null }.map { id -> store.subscribe(id) { queueCheck() } } +
        listOfNotNull(if (all) store.subscribeSnapshot { queueCheck() } else null)
    mine = Wait(index) {
        unsubs.forEach { it() }
        mainHandler.removeCallbacks(timeout)
        mainHandler.removeCallbacks(check)
    }
    holding = mine
    mainHandler.postDelayed(timeout, holdFirstBuildForStatesMs)
    // States that landed between the check above and the listeners (the store is written on another thread).
    queueCheck()
    return true
}

/**
 * HA re-renders when hass updates; a Mushroom card's class and grid rows follow its entity's features, which a
 * view's first build can come before (its states hadn't landed, or the wait ran out). When any of [ids] lands, the
 * view [index] is built again, once: now if it's on screen, else its cached tree is dropped for the next visit.
 */
internal fun VitroView.rebuildWhenStatesLand(index: Int, ids: Set<String>) {
    stateRebuilds.remove(index)?.invoke()
    if (ids.isEmpty()) return
    val config = dashboard
    var unsub: (() -> Unit)? = null
    fun rebuild() {
        val mine = unsub ?: return
        if (stateRebuilds[index] !== mine) return
        stateRebuilds.remove(index)
        mine()
        if (dashboard !== config) return
        if (currentViewIndex == index) {
            renderView(index, forceRebuild = true, pushHistory = false)
        } else {
            dropView(index, keepIslands = false)
        }
    }
    unsub = store.subscribeAny { changed ->
        if (changed.none { it in ids }) return@subscribeAny
        mainHandler.post { rebuild() }
    }
    stateRebuilds[index] = unsub
    // A state that landed while the view was being built (the store is written on the reader thread) reached
    // no listener: it counts as landing now.
    if (ids.any { store[it] != null }) mainHandler.post { rebuild() }
}

internal fun VitroView.renderView(index: Int, forceRebuild: Boolean, pushHistory: Boolean = true) {
    // Nothing to build: no island a rebuild gave up waits for it.
    val cfg = dashboard ?: return closePooledIslands()
    val viewCfg = cfg.views.getOrNull(index) ?: return closePooledIslands()
    // A view still adding its cards stops unless it's the one shown again as it is: no card is added to a view
    // that's left. Another view's half-built tree goes; a rebuild of the same view takes its islands back below.
    building?.let { b ->
        if (b.index != index || forceRebuild || index in staleViews) cancelBuild(dropPartial = b.index != index)
    }
    // Whether the view goes to HA's frontend, and which of its cards go to islands, is decided once the resources
    // are known: the decision made then is the one that stands. The connecting screen stays meanwhile.
    if (holdForResources(index, cfg)) {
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
    // Before anything is selected or built: the page leaves for HA's frontend, and this view stays as it was. No
    // build follows, so no island a rebuild gave up waits for one.
    onWebView?.let { show ->
        fallbackReason(viewCfg)?.let { reason ->
            cancelBuild(dropPartial = true)
            closePooledIslands()
            webViewIndex = index
            show(viewCfg, reason)
            return
        }
    }
    webViewIndex = null
    val t0 = SystemClock.elapsedRealtime()
    val prev = currentViewIndex
    if (pushHistory && !forceRebuild && prev != index && cfg.views.getOrNull(prev) != null) {
        viewBackStack.addLast(prev)
        while (viewBackStack.size > MAX_BACK_STACK) viewBackStack.removeFirst()
    }
    currentViewIndex = index
    hideStatus()

    val theme = ThemeResolver.resolve(themeCatalog, darkMode, viewCfg.theme ?: userThemeName, viewCfg.background)
    VitroFonts.family = VitroFonts.familyFor(theme)
    applyBackdrop(theme)
    highlightTab(index, theme)
    onThemeResolved?.invoke(theme)
    onViewSelected?.invoke(viewCfg)

    val cached = if (!forceRebuild && index !in staleViews) viewCache[index] else null
    // A first build waits for the view's states, as HA's frontend renders a view's cards once hass has them.
    // Only a first build waits: a stale view (a dead island, [islandPagesGone]) still has its tree, and builds now.
    if (cached == null && viewCache[index] == null && holdForStates(index, viewCfg)) {
        // The previous view's cards don't stay on screen (and tappable) under this view's tab while it waits.
        for (i in 0 until contentHost.childCount) contentHost.getChildAt(i).visibility = GONE
        for (i in 0 until overlayLayer.childCount) overlayLayer.getChildAt(i).visibility = GONE
        updateIslandsShown()
        updateCardsHidden()
        return
    }
    var steps: List<CardStep> = emptyList()
    var stepLayers: CardLayerBudget? = null
    val clockAtStart = sliceClock()
    val viewRoot = if (cached != null) {
        // Shown again, it's the view shown last: [trimViewCache] evicts the one shown longest ago, not the one built first.
        viewCache.remove(index)
        viewCache[index] = cached
        cached
    } else {
        // The view's body font rides on the cards' context, not only on VitroFonts.family: a card that builds a
        // child later (auto-entities' refresh) while another view is shown still gets this view's font.
        val cardCtx = contextFactory?.invoke(theme)?.withFontFamily(VitroFonts.familyFor(theme)) ?: return closePooledIslands()
        cardCtx.viewType = viewCfg.type
        // The fonts the dashboard's stylesheets declare: read only once a card draws a family Vitro doesn't have.
        WebFonts.configure(cardCtx.haBase, cardCtx.resources, context.cacheDir)
        fontsFor = cardCtx.haBase to cardCtx.resources
        val pinned = ArrayList<Pair<View, FrameLayout.LayoutParams>>()
        pendingPinned = pinned
        val deferred = ArrayList<CardStep>()
        pendingSteps = deferred
        guessedStates.clear()
        // The view's old tree, if it has one, goes first: its islands wait for this build to take them back.
        dropView(index, keepIslands = true)
        staleViews -= index
        buildingIndex = index
        val layers = CardLayerBudget(layerPool.budgetBytes())
        layerPool.buildingLayers = layers
        clarity?.buildStarted(index)
        val split = buildSplit
        val passFrom = split?.now() ?: 0L
        android.os.Trace.beginSection("Vitro first pass")
        val built = try {
            buildViewTree(viewCfg, cardCtx)
        } finally {
            android.os.Trace.endSection()
            if (split != null) split.firstPassNs += split.now() - passFrom
            pendingPinned = null
            pendingSteps = null
            buildingIndex = -1
            layerPool.buildingLayers = null
        }
        layers.roots += built
        steps = deferred
        stepLayers = layers
        viewCache[index] = built
        builtScripts[index] = IslandScripts.of(cardCtx.resources)
        contentHost.addView(built, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (pinned.isNotEmpty()) {
            val frame = FrameLayout(context).apply {
                clipChildren = false
                clipToPadding = false
            }
            pinned.forEach { (v, lp) -> frame.addView(v, lp) }
            layers.roots += frame
            overlayFrames[index] = frame
            overlayLayer.addView(frame, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        trimViewCache(keep = index)
        built
    }

    // Keep-alive cache: toggle visibility instead of destroying built native views. Pinned cards follow their view.
    for (i in 0 until contentHost.childCount) {
        val child = contentHost.getChildAt(i)
        child.visibility = if (child === viewRoot) VISIBLE else GONE
    }
    val activeOverlay = overlayFrames[index]
    for (i in 0 until overlayLayer.childCount) {
        val child = overlayLayer.getChildAt(i)
        child.visibility = if (child === activeOverlay) VISIBLE else GONE
    }
    // Shown again while it's still adding its cards: its build goes on, and finishes the view ([finishBuild]).
    if (cached != null && building?.index == index) {
        updateIslandsShown()
        updateCardsHidden()
        return
    }
    if (steps.isEmpty()) {
        finishBuild(index, viewCfg, t0, cached = cached != null)
        return
    }
    // The first screen is on screen; the cards below it follow ([SlicedBuild]), while 16 ms of the build are left
    // now, the rest once that screen is drawn.
    updateIslandsShown()
    updateCardsHidden()
    val b = SlicedBuild(this, index, viewCfg, t0, steps, stepLayers ?: CardLayerBudget(layerPool.budgetBytes()))
    building = b
    runSlice(b, start = clockAtStart, budgetMs = SLICE_BUDGET_MS)
}

/**
 * The view [index] is built (or shown from the cache, [cached]): the islands no card took back close, only its
 * islands run, and its metrics are reported, which is when the page counts it ready. A first build also listens
 * for the states it guessed at ([rebuildWhenStatesLand]). [slices]: how many slices a masonry build took
 * ([SlicedBuild]), and the longest of them.
 */
internal fun VitroView.finishBuild(index: Int, viewCfg: ViewConfig, t0: Long, cached: Boolean, slices: Int = 1, longestSliceMs: Long = -1) {
    if (!cached) rebuildWhenStatesLand(index, guessedStates.toSet())
    // Islands the build didn't take back (their card is gone or changed) close; only this view's islands run.
    closePooledIslands()
    updateIslandsShown()
    updateCardsHidden()

    val elapsed = SystemClock.elapsedRealtime() - t0
    // The report follows the tree on screen: a cached tree keeps the card-mod state it was built with. Its config and
    // scripts are the ones it was built with, so a tab shown again from the cache reports what its build worked out.
    val scripts = builtScripts[index] ?: IslandScripts.of(resourcesList)
    val report = builtReports[index]?.takeIf { it.view === viewCfg && it.scripts === scripts }
        ?: BuiltViewReport(viewCfg, scripts).also { if (viewCache[index] != null) builtReports[index] = it }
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
        "View '${metrics.viewTitle}' (${metrics.viewType}) built in ${metrics.buildTimeMs} ms " +
            "(cache=${metrics.cacheHit}, core=${metrics.nativeCoreCards}, hacs=${metrics.nativeHacsCards}, " +
            "islands=${metrics.webIslandCards}, entities=${metrics.subscribedEntities}$sliced)",
    )
    // The checker's answer for this view, once per build: why each island falls back.
    if (!cached) metrics.islands.forEach { Log.i(TAG, "Island $it") }
    onMetrics?.invoke(metrics)
}

/**
 * What [finishBuild] reports about [view] built with [scripts]: its cards by tier, and those that run in an island
 * page, with why. Both are the config's and the scripts' alone, so one is kept for each cached view
 * ([VitroView.builtReports]).
 */
internal class BuiltViewReport(val view: ViewConfig, val scripts: IslandScripts) {
    val tiers: Map<CardTier, Int> = CardRouter.tierCounts(view, scripts)
    private val pages = CompatChecker.islands(view, scripts, iframes = true)

    /** The cards that fall back to an island (not the `iframe` cards Vitro draws), with why. */
    val islands: List<String> = pages.filter { it.verdict.type != "iframe" || !it.verdict.isNative }
        .map { "${it.path}: ${it.verdict.reasons.joinToString("; ")}" }

    /** Every card that runs in an island page, `iframe` cards too (Settings → Labs). */
    val islandCards: List<CardInBrowser> = pages.map { CardInBrowser(it.path, it.verdict.reasons.joinToString("; ")) }
}

/**
 * Keeps at most [MAX_CACHED_VIEWS] built views alive, evicting the one shown longest ago that is not [keep]:
 * [viewCache] is in the order the views were last shown ([renderView] moves a view shown from it to the end).
 */
internal fun VitroView.trimViewCache(keep: Int) {
    while (viewCache.size > MAX_CACHED_VIEWS) {
        val oldest = viewCache.keys.firstOrNull { it != keep } ?: return
        dropView(oldest, keepIslands = false)
    }
}

internal fun VitroView.clearOverlay() {
    overlayFrames.clear()
    overlayLayer.removeAllViews()
}

internal fun VitroView.applyBackdrop(theme: ResolvedTheme) {
    val generation = ++backdropGeneration
    // A picture replaces the root's color, as it did when it was the root's own background.
    fun picture(d: android.graphics.drawable.Drawable) {
        background = null
        backdrop.background = d
    }
    fun color(c: Int) {
        backdrop.background = null
        setBackgroundColor(c)
    }
    when (val bg = theme.background) {
        is ThemeBackground.Solid -> color(bg.color)
        is ThemeBackground.LinearGradient -> picture(CssBackgroundDrawable(
            CssBackground(listOf(CssBackground.Linear(bg.angleDeg, bg.stops ?: bg.colors.map { CssBackground.Stop(it, null, null) })), null),
            dp,
        ))
        is ThemeBackground.RadialGradient -> picture(RadialBackdrop(bg.colors))
        is ThemeBackground.Layers -> picture(CssBackgroundDrawable(bg.css, dp))
        is ThemeBackground.ImageUrl -> {
            color(bg.fallbackColor)
            contextFactory?.invoke(theme)?.loadImage(bg.url) { bmp ->
                if (bmp != null && generation == backdropGeneration) picture(BitmapDrawable(resources, bmp))
            }
        }
    }
}

/** Radial backdrop whose radius follows its bounds, reaching the farthest corner like CSS `radial-gradient`. */
private class RadialBackdrop(colors: IntArray) : GradientDrawable(Orientation.TOP_BOTTOM, colors) {
    init {
        gradientType = RADIAL_GRADIENT
        setGradientCenter(0.5f, 0.5f)
    }

    override fun onBoundsChange(r: Rect) {
        gradientRadius = (hypot(r.width().toFloat(), r.height().toFloat()) / 2f).coerceAtLeast(1f)
        super.onBoundsChange(r)
    }
}
