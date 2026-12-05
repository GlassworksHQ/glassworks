/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.cards.IslandCard
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.BubbleFallback
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.compat.IslandFrontend
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.ui.VitroView.Companion.ISLAND_LOSS_WINDOW_MS
import dev.glassworks.engine.vitro.ui.VitroView.Companion.MAX_ISLAND_LOSSES
import dev.glassworks.engine.vitro.ui.VitroView.Companion.TAG
import dev.glassworks.engine.vitro.ui.VitroView.ScriptVerdict

/**
 * Why [view] went to HA's frontend this session after its islands kept failing ([gaveUpViews]), or null. Any thread:
 * Settings → Labs reads it for each view of the dashboard.
 */
internal fun VitroView.gaveUpReason(view: ViewConfig): String? = if (gaveUpViews.isEmpty()) null else gaveUpViews[viewKey(view)]

/**
 * Why [view] goes to HA's frontend for a card an island learned this session needs HA's own elements, or that kept
 * failing ([learnedReason]), or null. Any thread, as [gaveUpReason]: what it reads are concurrent maps.
 */
internal fun VitroView.learnedViewReason(view: ViewConfig, resources: List<LovelaceResource> = resourcesList): String? =
    if (IslandFrontend.isEmpty && gaveUpIslands.isEmpty()) null else WebFallback.viewReason(view) { learnedReason(it, resources) }

/** A view of this dashboard, as [gaveUpViews] keys it: its place and its config. */
internal fun VitroView.viewKey(view: ViewConfig): String = "${view.index}:${view.raw}"

/**
 * Why [view] goes to HA's frontend now: its own reason ([ViewConfig.webFallbackReason]), a card in it that an
 * island found drawing with Home Assistant's own elements this session ([IslandFrontend]), a row auto-entities
 * matches now that Vitro doesn't draw natively ([WebFallback.matchedRowsReason]), an `iframe` card of a page on
 * this Home Assistant at its full address ([haOrigin]), or more island pages than this device runs in one view
 * ([islandBudget]). Null: Vitro draws it.
 */
internal fun VitroView.fallbackReason(view: ViewConfig): String? =
    view.webFallbackReason ?: (if (gaveUpViews.isEmpty()) null else gaveUpViews[viewKey(view)])
        ?: (if (IslandFrontend.isEmpty && gaveUpIslands.isEmpty()) null else WebFallback.viewReason(view) { learnedReason(it, resourcesList) })
        ?: WebFallback.matchedRowsReason(view, IslandScripts.of(resourcesList), store.ordered(), store::get)
        ?: WebFallback.haIframeReason(view, haOrigin())
        ?: scriptVerdict(view).let { v -> IslandBudget.reason(v.islands, islandBudget) ?: v.bubble }

internal fun VitroView.scriptVerdict(view: ViewConfig): ScriptVerdict {
    val scripts = IslandScripts.of(resourcesList)
    scriptVerdicts[view]?.let { if (it.scripts == scripts) return it }
    return ScriptVerdict(scripts, IslandBudget.islandCount(view, scripts), BubbleFallback.reason(view, scripts))
        .also { scriptVerdicts[view] = it }
}

/**
 * What this session learned about [card] with [resources]: its island page kept dying ([islandPagesGone]), or,
 * for a card that goes to an island, it needs HA's frontend ([IslandFrontend]).
 */
internal fun VitroView.learnedReason(card: CardConfig, resources: List<LovelaceResource>): String? {
    if (gaveUpIslands.isNotEmpty()) gaveUpIslands[card.raw.toString()]?.let { return it }
    if (CardRouter.tier(card, IslandScripts.of(resources)) != CardTier.WEB_ISLAND) return null
    return IslandFrontend.reason(resources, card.type)
}

/**
 * An island's [card] threw on something its page doesn't have and drew nothing ([reason] says what): remembered for
 * the session as [cardNeedsFrontend] does, so every view with such a card goes to HA's frontend from now on.
 */
internal fun VitroView.cardFailedInIsland(card: CardConfig, reason: String, resources: List<LovelaceResource> = resourcesList) {
    if (IslandFrontend.recordReason(resources, card.type, reason)) Log.w(TAG, "Island ${card.type}: handed to HA's frontend: $reason")
    leaveForFrontend()
}

/**
 * A native auto-entities [card] matched a row Vitro doesn't draw natively ([reason]): the views whose matches now
 * need HA's frontend ([WebFallback.matchedRowsReason]) leave, the one on screen included. Posted, since the card
 * reports from its own build. Nothing is remembered: the view is decided again from the states each time it's
 * shown, so one whose matches are all native again comes back to Vitro.
 */
internal fun VitroView.matchedNeedFrontend(card: CardConfig, reason: String) {
    Log.i(TAG, "${card.type}: $reason")
    mainHandler.post { leaveForFrontend() }
}

/** A view [buildViewTree] lays out as masonry (its last case): not a panel, sections, sidebar or layout-card view. */
internal fun VitroView.isMasonry(v: ViewConfig): Boolean =
    !(v.type == "panel" && v.cards.isNotEmpty()) && !(v.type == "sections" && v.sections.isNotEmpty()) &&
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
        if (fallbackReason(view) != null) dropView(index, keepIslands = false)
    }
    cfg.views.getOrNull(currentViewIndex)?.let { view ->
        if (fallbackReason(view) != null) renderView(currentViewIndex, forceRebuild = false, pushHistory = false)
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
        island.handOff()?.let { islandPool.getOrPut(it.key) { ArrayDeque() }.addLast(it) }
    }
}

/** Drops built view [index] and its pinned cards. */
internal fun VitroView.dropView(index: Int, keepIslands: Boolean) {
    // A view still adding its cards adds none once it's dropped.
    if (scheduler.building?.index == index) scheduler.cancelBuild(dropPartial = false)
    viewCache.staleViews -= index
    // A tree built while the page was out of the window was never attached: what it listens to ends here.
    viewCache.remove(index)?.let { retireIslands(it, keepIslands); contentHost.removeView(it); releaseBuildListeners(it) }
    viewCache.overlayFrames.remove(index)?.let { retireIslands(it, keepIslands); overlayLayer.removeView(it); releaseBuildListeners(it) }
    viewCache.builtScripts.remove(index)
    viewCache.builtReports.remove(index)
    clarity?.keepCards(viewCache.keys)
}

/** Drops every built view and the pinned cards. */
internal fun VitroView.dropBuiltViews(keepIslands: Boolean) {
    scheduler.cancelBuild(dropPartial = false)
    viewCache.staleViews.clear()
    viewCache.values.forEach { retireIslands(it, keepIslands) }
    viewCache.overlayFrames.values.forEach { retireIslands(it, keepIslands) }
    val dropped = viewCache.values + viewCache.overlayFrames.values
    viewCache.clear()
    clarity?.keepCards(viewCache.keys)
    viewCache.builtScripts.clear()
    viewCache.builtReports.clear()
    contentHost.removeAllViews()
    clearOverlay()
    dropped.forEach(::releaseBuildListeners)
}

/** The island an earlier build of [card] gave up, for its new build to take, or null. */
internal fun VitroView.adoptIsland(key: String): WebIslandCardView.Island? {
    val queue = islandPool[key] ?: return null
    val island = queue.removeFirstOrNull()
    if (queue.isEmpty()) islandPool.remove(key)
    return island
}

internal fun VitroView.closePooledIslands() {
    if (islandPool.isEmpty()) return
    val left = islandPool.values.flatten()
    islandPool.clear()
    left.forEach { it.close() }
}

/**
 * Each island runs only while its view is on screen ([WebIslandCardView.setShown]): the current view's, while the
 * dashboard shows and the activity is in front. A hidden view's islands keep their page but stop painting.
 */
internal fun VitroView.updateIslandsShown() {
    val onScreen = dashboardShown && activityShown
    for ((index, root) in viewCache) {
        val shown = onScreen && index == currentViewIndex && root.visibility == VISIBLE
        // A card its visibility conditions hide (GONE inside the view) pauses too.
        islandsIn(root).forEach { it.setShown(shown && visibleWithin(it as View, root)) }
    }
    for ((index, frame) in viewCache.overlayFrames) {
        val shown = onScreen && index == currentViewIndex && frame.visibility == VISIBLE
        islandsIn(frame).forEach { it.setShown(shown) }
    }
}

/**
 * The cards of a cached view that isn't shown stop rendering live changes, as HA renders only the view on screen,
 * and catch up as it shows again, before it draws ([CardSurface.setViewHidden]). Its pinned cards follow it.
 * Only a tree whose state changed is walked.
 */
internal fun VitroView.updateCardsHidden() {
    fun follow(root: View) {
        val hidden = root.visibility != VISIBLE
        if ((viewCache.cardsHidden[root] ?: false) == hidden) return
        viewCache.cardsHidden[root] = hidden
        forEachCard(root) { it.setViewHidden(hidden) }
    }
    viewCache.values.forEach(::follow)
    viewCache.overlayFrames.values.forEach(::follow)
}

/**
 * The live cameras of a card just built ([card], with its visibility conditions) start now, while the rest of the
 * view builds, if the connection knows their capabilities ([PictureCardView.startEarly]). Only those the build
 * shows, while the dashboard is on screen: a hidden card opens no stream, as in HA.
 */
internal fun VitroView.startCamerasEarly(card: View) {
    if (!dashboardShown || !activityShown || card.visibility != VISIBLE) return
    forEachCard(card) { c -> if (c is PictureCardView && visibleWithin(c, card)) c.startEarly() }
}

internal fun VitroView.forEachCard(v: View, action: (CardSurface) -> Unit) {
    if (v is CardSurface) action(v)
    if (v is android.view.ViewGroup) for (i in 0 until v.childCount) forEachCard(v.getChildAt(i), action)
}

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
    for ((index, root) in viewCache) {
        val dead = islandsIn(root) + (viewCache.overlayFrames[index]?.let { islandsIn(it) } ?: emptyList())
        for (card in dead.filter { it.holds(pages) }.map { it.islandConfig }) {
            lost.getOrPut(card.raw.toString()) { card to HashSet() }.second += index
        }
    }
    for ((card, views) in lost.values) {
        val reason = countIslandLoss(card, now) ?: continue
        gaveUp = true
        for (index in views) dashboard?.views?.getOrNull(index)?.let { gaveUpViews[viewKey(it)] = reason }
    }
    val pooled = islandPool.values.flatten().filter { it.page in pages }
    for (island in pooled) {
        islandPool[island.key]?.remove(island)
        if (islandPool[island.key]?.isEmpty() == true) islandPool.remove(island.key)
        island.close()
    }
    val hit = HashSet<Int>()
    for ((index, root) in viewCache) {
        val dead = islandsIn(root).filter { it.holds(pages) }
        val pinned = viewCache.overlayFrames[index]?.let { islandsIn(it).filter { card -> card.holds(pages) } }.orEmpty()
        (dead + pinned).forEach { it.release() }
        if (dead.isNotEmpty() || pinned.isNotEmpty()) hit += index
    }
    // A card given up for sends its views to HA's frontend, the one on screen included: nothing reopens for it.
    if (gaveUp && onWebView != null) {
        val current = dashboard?.views?.getOrNull(currentViewIndex)
        val currentLeaves = current != null && fallbackReason(current) != null
        leaveForFrontend()
        hit.retainAll(viewCache.keys)
        if (currentLeaves) hit -= currentViewIndex
    }
    for (index in hit) {
        if (index == currentViewIndex) renderView(index, forceRebuild = true, pushHistory = false)
        // A hidden view keeps its tree, live islands and all, and is built again when it's shown: they're handed
        // over then, and only the dead card opens a new page.
        else viewCache.staleViews += index
    }
}

/** Counts a loss of [card]'s page at [now]; the reason when that gives the card up ([gaveUpIslands]), else null. */
internal fun VitroView.countIslandLoss(card: CardConfig, now: Long): String? {
    val key = card.raw.toString()
    // Given up already, yet built again (its view's key changed): its view goes now.
    gaveUpIslands[key]?.let { return it }
    val times = islandLosses.getOrPut(key) { ArrayDeque() }
    times.addLast(now)
    while (times.isNotEmpty() && now - times.first() > ISLAND_LOSS_WINDOW_MS) times.removeFirst()
    while (times.size > MAX_ISLAND_LOSSES) times.removeFirst()
    if (times.size < MAX_ISLAND_LOSSES) return null
    islandLosses.remove(key)
    val reason = "a `${card.type}` card whose island page stopped $MAX_ISLAND_LOSSES times in a row"
    gaveUpIslands[key] = reason
    Log.w(TAG, "Island ${card.type}: its page stopped $MAX_ISLAND_LOSSES times within ${ISLAND_LOSS_WINDOW_MS / 60_000} min; handing it to HA's frontend")
    return reason
}
