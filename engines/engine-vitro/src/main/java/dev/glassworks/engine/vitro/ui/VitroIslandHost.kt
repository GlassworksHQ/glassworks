/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.SystemClock
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.cards.IframeCardView
import dev.glassworks.engine.vitro.cards.IslandCard
import dev.glassworks.engine.vitro.cards.IslandLoad
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.AttributeValues
import dev.glassworks.engine.vitro.compat.IslandFrontend
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.NewerCards
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.ownIconColors
import dev.glassworks.i18n.Catalog

private val T = Catalog("vitro")

/**
 * Why [view] went to HA's frontend this session after its islands kept failing ([IslandCoordinator.gaveUpViews]), or
 * null. Any thread: Settings → Labs reads it for each view of the dashboard.
 */
internal fun VitroView.gaveUpReason(view: ViewConfig): String? = islands.gaveUpReason(view)

/**
 * Why [view] goes to HA's frontend for a card an island learned this session needs HA's own elements, or that kept
 * failing ([IslandCoordinator.learnedReason]), or null. Any thread, as [gaveUpReason]: what it reads are concurrent maps.
 */
internal fun VitroView.learnedViewReason(view: ViewConfig, resources: List<LovelaceResource> = resourcesList): String? =
    learnedDecision(view, resources)?.reason

private fun VitroView.learnedDecision(view: ViewConfig, resources: List<LovelaceResource>) =
    if (IslandFrontend.isEmpty && SvgFallback.isEmpty && islands.gaveUpIslands.isEmpty()) null
    else SvgFallback.backgroundReason(view.raw)?.let { WebFallback.Decision(it) }
        ?: WebFallback.viewDecision(view) { islands.learnedReason(it, resources) }

/**
 * Why [view] goes to HA's frontend now: its own reason ([ViewConfig.webFallbackReason]), every entity it needs when
 * this Home Assistant's are too many to follow ([VitroView.entityReason]), a card in it that an
 * island found drawing with Home Assistant's own elements this session ([IslandFrontend]), a row auto-entities
 * matches now that Vitro doesn't draw natively ([WebFallback.matchedRowsReason]), an `iframe` card of a page on
 * this Home Assistant at its full address ([haOrigin]), or more island pages than this device runs in one view
 * ([IslandCoordinator.islandBudget]). Null: Vitro draws it.
 */
internal fun VitroView.fallbackReason(view: ViewConfig, opening: Boolean = true): String? = fallbackDecision(view, opening)?.reason

/**
 * [opening]: false for a view that's built already, which what an attribute holds now doesn't send away ([AttributeValues]).
 * [iconRoute] is shared by the budget check and the build. In place, keep the current tree's islands.
 */
internal fun VitroView.fallbackDecision(
    view: ViewConfig,
    opening: Boolean = true,
    iconRoute: IconSetRoute? = if (opening) iconSetRoute(view, IslandScripts.of(resourcesList)) else null,
    builtIcons: List<IconWebCard> = iconRoute?.islands.orEmpty(),
): WebFallback.Decision? {
    val scripts = IslandScripts.of(resourcesList)
    // An open panel can learn about a new meter on reconnect, after the original panel read.
    val energy = session?.energyResources
    if (energy != null) {
        if (header.isEnergyPanel) return WebFallback.Decision(HaText.ui("panel.energy"))
        popUps.openCardReason(view)?.let { return WebFallback.Decision(it) }
    }
    return view.webFallback
        ?: NewerCards.decision(view, session?.haConfig?.invoke(), energy)
        ?: view.iconColors.fixed.firstNotNullOfOrNull { iconColorDecision(view, it.cards, it.colors) }
        ?: iconRoute?.fallback
        ?: analogFaceThemeDecision(view)
        ?: layoutGridDecision(view)
        ?: entityReason(view)?.let { WebFallback.Decision(it) }
        ?: islands.gaveUpDecision(view)
        ?: learnedDecision(view, resourcesList)
        ?: (if (opening) AttributeValues.reason(view, store::get) else null)?.let { WebFallback.Decision(it) }
        ?: (if (view.hasAutoEntities) matchedDecision(view, scripts) else null)
        ?: WebFallback.haIframeDecision(view, haOrigin())
        ?: islands.scriptVerdict(view, resourcesList).let { v ->
            val themed = bubbleWebCards(view, v.bubbles)
            val iconIslands = builtIcons.count { ic -> themed.none { it.card === ic.card } }
            webCardReason(v.islands, themed.size, v.scripts, iconIslands)
                ?: v.bubble?.let { WebFallback.Decision(it, "custom:bubble-card") }
        }
}

/** [NewerCards], for a view that isn't open yet. */
internal fun VitroView.newerCardReason(view: ViewConfig): String? = NewerCards.decision(view, session?.haConfig?.invoke(), session?.energyResources)?.reason

/** Cheap config check first. Only inspect generated cards when some possible color needs the browser. */
private fun VitroView.matchedDecision(view: ViewConfig, scripts: IslandScripts): WebFallback.Decision? {
    val suspect = view.iconColors.generated.any {
        // A template can be incomplete until it has its rows. asRefused would strip the card_mod
        // of an entities card with no entities yet. Check that style on the actual matches instead.
        it.cards.any { card -> CardRouter.generatesCards(card) } ||
            it.cards.last().asRefused() != null || iconColorDecision(view, it.cards, it.colors) != null
    }
    val inspect: ((List<CardConfig>) -> WebFallback.Decision?)? = if (!suspect) null else { path ->
        val colors = path.last().ownIconColors()
        if (colors.isEmpty()) null else iconColorDecision(view, path, colors)
    }
    return WebFallback.matchedRowsDecision(view, scripts, store.ordered(), store::get, inspect)
}

private fun VitroView.iconColorDecision(
    view: ViewConfig,
    around: List<CardConfig>,
    colors: Map<String, String>,
): WebFallback.Decision? {
    var scope = IconColorScope(viewTheme(view))
    val resolve = themes()::card
    for ((index, card) in around.withIndex()) {
        scope = scope.child(card, around.getOrNull(index - 1), resolve)
    }
    return scope.decision(colors)
}

/**
 * Sends the view to HA's frontend when an analog clock's effective theme or ancestor `custom:mod-card` paints the
 * face with an unsupported background (including `var(--x, url(...))` whose fallback wins on the effective theme).
 */
private fun VitroView.analogFaceThemeDecision(view: ViewConfig): WebFallback.Decision? {
    val clocks = WebFallback.analogClockCards(view)
    if (clocks.isEmpty()) return null
    for ((override, card, inheritedCss) in clocks) {
        val parent = viewTheme(view)
        val theme = override?.let { themes().card(parent, it) } ?: parent
        if (WebFallback.hasUnsupportedAnalogFaceBackground(card, theme.vars, inheritedCss, deferUnresolvedVar = false)) {
            return WebFallback.Decision(T("vitro.fallback.analogFaceBackground"), "clock")
        }
    }
    return null
}

/** An island's [card] threw on something its page doesn't have ([IslandCoordinator.cardFailedInIsland]). */
internal fun VitroView.cardFailedInIsland(card: CardConfig, reason: String, resources: List<LovelaceResource> = resourcesList) =
    islands.cardFailedInIsland(card, reason, resources)

/** A native auto-entities [card] matched a row Vitro doesn't draw natively ([IslandCoordinator.matchedNeedFrontend]). */
internal fun VitroView.matchedNeedFrontend(card: CardConfig, reason: String) = islands.matchedNeedFrontend(card, reason)

/** An SVG picture this view's cards may hold is one Vitro doesn't draw as HA does (#1804): see [IslandCoordinator.svgNeedsFrontend]. */
internal fun VitroView.svgNeedsFrontend(url: String, reason: String) = islands.svgNeedsFrontend(url, reason)

/** A view [buildViewTree] lays out as masonry (its last case): not a panel, sections, sidebar or layout-card view. */
internal fun VitroView.isMasonry(v: ViewConfig): Boolean =
    v.type != "panel" && !v.isSectionsLayout &&
        v.type != "sidebar" && v.layoutCardType == null

/** True when [card], or a card inside it, has the config [raw]. */
internal fun VitroView.holdsCard(card: CardConfig, raw: String): Boolean =
    card.raw.toString() == raw || CardRouter.producedCards(card, perEntity = false).any { holdsCard(it.value, raw) }

/**
 * The views that go to HA's frontend now ([fallbackReason]) leave: built ones go, islands and all (they never show
 * again), and the view on screen goes through [onWebView]. Without a page ([onWebView] null) nothing changes.
 */
internal fun VitroView.leaveForFrontend() {
    val cfg = dashboard ?: return
    if (onWebView == null) return
    for (index in viewCache.keys.toList()) {
        val view = cfg.views.getOrNull(index) ?: continue
        if (fallbackReason(view, opening = false) != null) dropView(index, keepIslands = false)
    }
    cfg.views.getOrNull(currentViewIndex)?.let { view ->
        if (fallbackReason(view, opening = false) != null) renderView(currentViewIndex, forceRebuild = false, pushHistory = false)
    }
}

/** Whether [v] and every view above it up to [root] are VISIBLE. */
internal fun VitroView.visibleWithin(v: View, root: View): Boolean {
    var cur: View? = v
    while (cur != null && cur !== root) {
        if (cur.visibility != VISIBLE) return false
        cur = cur.parent as? View
    }
    return true
}

/** The island cards in [root]'s tree: web islands and iframe cards. */
internal fun VitroView.islandsIn(root: View, into: MutableList<IslandCard> = ArrayList()): MutableList<IslandCard> {
    if (root is IslandCard) {
        into += root
    } else if (root is android.view.ViewGroup) {
        for (i in 0 until root.childCount) islandsIn(root.getChildAt(i), into)
    }
    return into
}

/** The islands of [root], a tree leaving the view: kept for the rebuild under way ([keepIslands]), or closed. */
internal fun VitroView.retireIslands(root: View, keepIslands: Boolean) {
    for (island in islandsIn(root)) {
        if (!keepIslands) {
            island.release()
            continue
        }
        island.handOff()?.let { islands.pool(it) }
    }
}

/** Drops built view [index] and its pinned cards. */
internal fun VitroView.dropView(index: Int, keepIslands: Boolean) {
    if (index == currentViewIndex) typedFields.note()
    forgetView(index, keepIslands).forEach {
        // A tree built while the page was out of the window was never attached: what it listens to ends here.
        (it.parent as? android.view.ViewGroup)?.removeView(it)
        releaseBuildListeners(it)
    }
}

/** Built view [index] is no longer one: its web cards end, and its trees, still on the page, are the caller's to take off. */
internal fun VitroView.forgetView(index: Int, keepIslands: Boolean): List<View> {
    // A view still adding its cards adds none once it's dropped.
    if (scheduler.building?.index == index) scheduler.cancelBuild(dropPartial = false)
    scheduler.forgetStateRebuild(index)
    viewCache.staleViews -= index
    viewCache.preparedNative.remove(index)
    viewCache.preparedViews -= index
    viewCache.preparedBytes.remove(index)
    viewCache.viewGates.remove(index)
    viewCache.unfinished.remove(index)
    if (viewCache.preparedFontWaiters.remove(index)) viewCache.lostFontWaiter = true
    val trees = listOfNotNull(viewCache.remove(index), viewCache.overlayFrames.remove(index))
    trees.forEach { retireIslands(it, keepIslands) }
    viewCache.builtScripts.remove(index)
    viewCache.builtIconWeb.remove(index)
    viewCache.builtReports.remove(index)
    clarity?.keepCards(viewCache.keys)
    return trees
}

/**
 * Covers live, visible islands on the active view ahead of a rebuild so their native covers paint before
 * [dropBuiltViews] detaches their surfaces. Returns false when no uncovered island is live on screen
 * (native-only views, detached views, behind HA's frontend, or all islands already covered).
 */
internal fun VitroView.coverLiveIslandsForRebuild(): Boolean {
    if (!isAttachedToWindow || !dashboardShown || !activityShown || webViewIndex != null) return false
    val active = ArrayList<IslandLoad>()
    fun collect(root: View?) {
        if (root == null || root.visibility != VISIBLE) return
        for (island in islandsIn(root)) {
            if (!visibleWithin(island as View, root)) continue
            val pv = (island as? WebIslandCardView)?.islandPageView ?: (island as? IframeCardView)?.islandPageView ?: continue
            IslandLoad.of(pv)?.let { active += it }
        }
    }
    collect(viewCache[currentViewIndex])
    collect(viewCache.overlayFrames[currentViewIndex])
    collect(popUps.content)
    if (active.none { it.isLiveUncovered() }) return false
    active.forEach { it.coverForRebuild() }
    return true
}

/** Drops every built view and the pinned cards. */
internal fun VitroView.dropBuiltViews(keepIslands: Boolean, rebuilding: Boolean = false) {
    scheduler.cancelDeferredRebuild()
    dev.glassworks.engine.vitro.cards.ChartLabels.drop()
    typedFields.note()
    idlePreparer.stop()
    idlePreparer.forgetSizes()
    scheduler.cancelBuild(dropPartial = false)
    scheduler.forgetStateRebuilds()
    viewCache.staleViews.clear()
    viewCache.preparedNative.clear()
    viewCache.preparedViews.clear()
    viewCache.preparedBytes.clear()
    viewCache.viewGates.clear()
    viewCache.unfinished.clear()
    viewCache.preparedFontWaiters.clear()
    viewCache.lostFontWaiter = false
    viewCache.shownWaitsForFont = false
    viewCache.lastPreparedFontAskCount = VitroFonts.loadingAskCount
    viewCache.values.forEach { retireIslands(it, keepIslands) }
    viewCache.overlayFrames.values.forEach { retireIslands(it, keepIslands) }
    val dropped = viewCache.values + viewCache.overlayFrames.values
    viewCache.clear()
    clarity?.keepCards(viewCache.keys)
    viewCache.builtScripts.clear()
    val keep = if (rebuilding) viewCache.builtIconWeb[currentViewIndex] else null
    viewCache.builtIconWeb.clear()
    if (keep != null) viewCache.builtIconWeb[currentViewIndex] = keep
    viewCache.builtReports.clear()
    contentHost.removeAllViews()
    clearOverlay()
    dropped.forEach(::releaseBuildListeners)
}

/** The island an earlier build of [card] gave up, for its new build to take, or null. */
internal fun VitroView.adoptIsland(key: String): WebIslandCardView.Island? = islands.adopt(key)

internal fun VitroView.closePooledIslands() = islands.closePooled()

/**
 * Each island runs only while its view is on screen ([WebIslandCardView.setShown]): the current view's, while the
 * dashboard shows and the activity is in front. A hidden view's islands keep their page but stop painting.
 */
internal fun VitroView.updateIslandsShown() {
    val onScreen = dashboardShown && activityShown
    for ((index, root) in viewCache) {
        if (index in viewCache.preparedNative) continue
        val shown = onScreen && index == currentViewIndex && root.visibility == VISIBLE
        // A card its visibility conditions hide (GONE inside the view) pauses too.
        islandsIn(root).forEach { it.setShown(shown && visibleWithin(it as View, root)) }
    }
    for ((index, frame) in viewCache.overlayFrames) {
        if (index in viewCache.preparedNative) continue
        val shown = onScreen && index == currentViewIndex && frame.visibility == VISIBLE
        // A pinned island hidden in its frame (its tab's box) pauses too.
        islandsIn(frame).forEach { it.setShown(shown && visibleWithin(it as View, frame)) }
    }
    popUps.content?.let { c -> islandsIn(c).forEach { it.setShown(onScreen && visibleWithin(it as View, c)) } }
}

/**
 * The cards of a cached view that isn't shown stop rendering live changes, as HA renders only the view on screen,
 * and catch up as it shows again, before it draws ([CardSurface.setViewHidden]). A panel view's layers go
 * meanwhile ([LayerPool.follow]). Its pinned cards follow it. No view
 * is shown while HA's frontend has the page ([dashboardShown]), the activity is behind (the screen off all night,
 * [activityShown]) or the screensaver covers it ([DashboardCover]): every tree's cards wait then. Only a tree whose state changed is walked.
 */
internal fun VitroView.updateCardsHidden() {
    val onScreen = nativeShown || dashboardShown && drawingCurrent
    fun follow(root: View) {
        val hidden = !onScreen || root.visibility != VISIBLE
        if ((viewCache.cardsHidden[root] ?: false) == hidden) return
        viewCache.cardsHidden[root] = hidden
        setWaiting(root, hidden)
        layerPool.follow(root, hidden)
    }
    viewCache.values.forEach(::follow)
    viewCache.overlayFrames.values.forEach(::follow)
    popUps.content?.let(::follow)
    OpenWindows.follow(this)
    followWaitingLayouts()
}

/** Cards that wait for their layout get it while someone can see their page: nothing covers it and the screen is on ([ViewportCull.follow]). */
internal fun VitroView.followWaitingLayouts() {
    val seen = nativeShown && !cover.hides
    for (root in viewCache.values + listOfNotNull(popUps.content)) {
        (((root as? SubviewFrame)?.scroll ?: root) as? ViewportCull.Scroller)?.cull?.follow(!seen || root.visibility != VISIBLE)
    }
}

/**
 * The live cameras of a card just built ([card], with its visibility conditions) start now, while the rest of the
 * view builds, if the connection knows their capabilities ([PictureCardView.startEarly]). Only those the build
 * shows, while the dashboard is on screen: a hidden card opens no stream, as in HA.
 */
internal fun VitroView.startCamerasEarly(card: View) {
    if (!dashboardShown || !activityShown || cover.mediaAsleep || (scheduler.buildingIndex >= 0 && scheduler.buildingIndex != currentViewIndex) || card.visibility != VISIBLE) return
    forEachCard(card) { c -> if (c is PictureCardView && visibleWithin(c, card)) c.startEarly() }
}

internal fun VitroView.forEachCard(v: View, action: (CardSurface) -> Unit) {
    if (v is CardSurface) action(v)
    if (v is android.view.ViewGroup) for (i in 0 until v.childCount) forEachCard(v.getChildAt(i), action)
}

/** Reload tries given-up island cards and their views again (#1549), each once ([IslandCoordinator.retryGiveUps]). */
internal fun VitroView.retryIslandGiveUps() = islands.retryGiveUps()

/**
 * The content of island [pages] went away (a crashed or killed content process): they draw nothing again. A dead
 * page waiting in the pool closes, so no build takes it. A card that holds one closes it, and its view is built
 * again with its other islands handed over alive: the view on screen now, a hidden view when it's shown.
 */
internal fun VitroView.islandPagesGone(pages: Set<Page>) {
    if (pages.isEmpty()) return
    // Each card whose page died counts a loss: one that keeps dying is given up for, and goes to HA's frontend.
    var gaveUp = false
    val now = SystemClock.elapsedRealtime()
    // Each dead card once, with the views it was in.
    val lost = LinkedHashMap<String, Pair<CardConfig, MutableSet<Int>>>()
    // The open pop-up's, which stand over a view but not in it.
    val inPopUp = popUps.content?.let { islandsIn(it).filter { card -> card.holds(pages) } }.orEmpty()
    popUps.over?.let { over -> inPopUp.map { it.islandConfig }.forEach { lost.getOrPut(it.raw.toString()) { it to HashSet() }.second += over } }
    for ((index, root) in viewCache) {
        val dead = islandsIn(root) + (viewCache.overlayFrames[index]?.let { islandsIn(it) } ?: emptyList())
        for (card in dead.filter { it.holds(pages) }.map { it.islandConfig }) {
            lost.getOrPut(card.raw.toString()) { card to HashSet() }.second += index
        }
    }
    for ((card, views) in lost.values) {
        val reason = islands.countIslandLoss(card, now) ?: continue
        gaveUp = true
        for (index in views) dashboard?.views?.getOrNull(index)?.let { islands.giveUpView(it, card, reason) }
    }
    islands.closePooledIn(pages)
    val hit = HashSet<Int>()
    inPopUp.forEach { it.release() }
    if (inPopUp.isNotEmpty()) popUps.over?.let { hit += it }
    for ((index, root) in viewCache) {
        val dead = islandsIn(root).filter { it.holds(pages) }
        val pinned = viewCache.overlayFrames[index]?.let { islandsIn(it).filter { card -> card.holds(pages) } }.orEmpty()
        (dead + pinned).forEach { it.release() }
        if (dead.isNotEmpty() || pinned.isNotEmpty()) hit += index
    }
    // A card given up for sends its views to HA's frontend, the one on screen included: nothing reopens for it.
    if (gaveUp && onWebView != null) {
        val current = dashboard?.views?.getOrNull(currentViewIndex)
        val currentLeaves = current != null && fallbackReason(current, opening = false) != null
        leaveForFrontend()
        hit.retainAll(viewCache.keys)
        if (currentLeaves) hit -= currentViewIndex
    }
    buildAgain(hit)
}

/** The views (and the open pop-up's) that hold one of [cards] are built again: their other islands are handed over alive. */
internal fun VitroView.buildAgainWith(cards: Collection<View>) {
    val hit = HashSet<Int>()
    fun holds(root: View?) = root != null && islandsIn(root).any { island -> cards.any { it === island } }
    for ((index, root) in viewCache) if (holds(root) || holds(viewCache.overlayFrames[index])) hit += index
    if (holds(popUps.content)) popUps.over?.let { hit += it }
    buildAgain(hit)
}

private fun VitroView.buildAgain(views: Set<Int>) {
    for (index in views) {
        // It comes back scrolled as it is, with the text typed in it, now or when it's shown.
        keptViews.remember(index)
        if (index == currentViewIndex) renderView(index, forceRebuild = true, pushHistory = false, inPlace = true)
        // A hidden view keeps its tree, live islands and all, and is built again when it's shown: they're handed
        // over then, and only the dead card opens a new page.
        else viewCache.staleViews += index
    }
}
