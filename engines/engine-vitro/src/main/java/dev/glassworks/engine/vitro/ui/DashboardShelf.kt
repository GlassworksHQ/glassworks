/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.DashboardEntities
import dev.glassworks.engine.vitro.FrontendLinks
import dev.glassworks.engine.vitro.MAX_DASHBOARD_ENTITIES
import dev.glassworks.engine.vitro.compat.IslandFrontend
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.EnergyPanel
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog

internal data class ShelfKey(val origin: String, val dashboardPath: String?)

/**
 * Single-entry cross-dashboard shelf: holds the last-left built native view (`GONE`) for [KEEP_MS] with live
 * subscriptions kept open, card renders paused, and GPU layers parked (`0 KB`). Shares half of [IdleViewPreparer]'s
 * memory budget so linked views are never crowded out, and reuses [VitroView.showView] and [LayerPool.CardLayerBudget]
 * directly on shelve and restore. Main thread only.
 */
internal class DashboardShelf(private val owner: VitroView) {
    internal class Meta(
        val viewGate: CardGate?, val layerBudget: LayerPool.CardLayerBudget?, val scripts: IslandScripts?,
        val iconWeb: List<IconWebCard>, val report: BuiltViewReport?, val themeCatalog: ThemeCatalog, val estimatedBytes: Long,
    )

    internal data class Stamp(
        val locale: Triple<FrontendLocale, String, Long>, val userId: String?, val isAdmin: Boolean,
        val unitSystem: String?, val resources: List<LovelaceResource>, val bubbleModules: Boolean,
        val viewportWidthPx: Int, val dark: Boolean, val userTheme: String?, val release: Any?,
    )

    internal class Entry(
        val key: ShelfKey, val config: DashboardConfig, val viewIndex: Int, val walkGen: Int,
        val followsAll: Boolean, val walkedView: Boolean, val entities: Set<String>, val runtimeEntities: Set<String>,
        val tree: View, val overlay: FrameLayout?, val meta: Meta, val stamp: Stamp,
    ) {
        val roots: List<View> get() = listOfNotNull(tree, overlay)
    }

    internal var held: Entry? = null
        private set
    internal var restoring = false
        private set
    internal var onEvicted: (() -> Unit)? = null
    internal val totalBytes: Long get() = held?.meta?.estimatedBytes ?: 0L

    private var pinnedForSwap: Set<View> = emptySet()
    private val expireTask = Runnable { dropHeld(notify = true) }

    fun owns(view: View): Boolean = held?.let { it.tree === view || it.overlay === view } == true || view in pinnedForSwap
    fun shelvedFollowsAll(): Boolean = held?.followsAll == true
    fun shelvedEntities(): Set<String> = held?.entities.orEmpty()
    fun evict(key: ShelfKey) = evictIf { it.key == key }
    fun evictIf(predicate: (Entry) -> Boolean) {
        if (held?.let(predicate) == true) dropHeld(notify = true)
    }
    fun evictIfExceedsBudget(incoming: Int) = evictIf { !it.followsAll && it.entities.size + incoming > MAX_DASHBOARD_ENTITIES }
    fun onIslandPagesGone(pages: Set<Page>) = evictIf { e -> pages.isNotEmpty() && e.roots.any { r -> owner.islandsIn(r).any { it.holds(pages) } } }
    fun onViewportResized() = evictIf { it.stamp.viewportWidthPx != owner.viewport.widthPx }
    fun stopTimers() = owner.mainHandler.removeCallbacks(expireTask)

    fun clear() {
        owner.mainHandler.removeCallbacks(expireTask)
        dropHeld(notify = true)
    }

    internal fun maxShelfBytes(): Long {
        if (owner.idlePreparer.memoryInfo().totalMem <= 0L) return Long.MAX_VALUE
        val shared = owner.idlePreparer.currentBudget()
        if (shared.maxViews <= 0) return 0L
        val half = shared.maxBytes / 2L
        return if (half >= IdleViewPreparer.MIN_VIEW_BYTES) half else 0L
    }

    fun shelveCurrent(
        key: ShelfKey, walkGen: Int, walkedView: Boolean, runtimeEntities: Set<String>,
        clientFollowsAll: Boolean, incomingBudgetCount: Int,
    ): Boolean {
        VitroThreads.assertMain("DashboardShelf.shelveCurrent")
        val config = owner.dashboard ?: return false
        val idx = owner.currentViewIndex
        val viewCfg = config.views.getOrNull(idx) ?: return false
        val vc = owner.viewCache
        val sch = owner.scheduler
        if (owner.clarity != null || owner.webViewIndex != null || !owner.currentViewBuilt ||
            config.strategyPanel != null || config.homeAccess != null || key.dashboardPath == EnergyPanel.PANEL ||
            idx in vc.unfinished || idx in vc.preparedViews || idx in vc.staleViews || idx in sch.stateRebuilds ||
            sch.isHoldingForStates || sch.resourceHold != null || sch.hasDeferredRebuild ||
            sch.building?.index == idx || sch.loading.waits[idx]?.pending?.isNotEmpty() == true
        ) return false

        val followsAll = walkedView || CardRouter.followsAllEntities(viewCfg)
        if (followsAll && !clientFollowsAll) return false
        val tree = vc[idx]?.takeIf { it.parent === owner.contentHost } ?: return false
        val allEntities = if (followsAll) emptySet() else CardRouter.referencedEntities(viewCfg) + runtimeEntities
        if (!followsAll && allEntities.size + incomingBudgetCount > MAX_DASHBOARD_ENTITIES) return false

        val bytes = owner.idlePreparer.estimateTreeBytes(idx, includeLayers = false)
        val maxBytes = maxShelfBytes()
        if (maxBytes <= 0L || bytes > maxBytes) {
            dropHeld(notify = false)
            return false
        }
        dropHeld(notify = false)

        vc.remove(idx)
        val overlay = vc.overlayFrames.remove(idx)
        vc.preparedNative.remove(idx)
        vc.preparedBytes.remove(idx)
        val meta = Meta(
            vc.viewGates.remove(idx), vc.layerBudgets.remove(idx), vc.builtScripts.remove(idx),
            vc.builtIconWeb.remove(idx).orEmpty(), vc.builtReports.remove(idx), owner.themeCatalog, bytes,
        )
        // Mark gate shelved before GONE so WhileShown / Energy / Statistic keep live feeds open.
        meta.viewGate?.setShelved(true)
        val entry = Entry(
            key, config, idx, walkGen, followsAll, walkedView, allEntities, runtimeEntities,
            tree, overlay, meta, currentStamp(owner.currentUserId()),
        )
        for (root in entry.roots) {
            root.visibility = View.GONE
            vc.cardsHidden[root] = true
            setWaiting(root, true)
            owner.islandsIn(root).forEach { it.setShown(false) }
            owner.layerPool.follow(root, hidden = true)
        }
        meta.layerBudget?.park()
        held = entry
        owner.mainHandler.removeCallbacks(expireTask)
        owner.mainHandler.postDelayed(expireTask, KEEP_MS)
        return true
    }

    fun peekValid(key: ShelfKey, viewPath: String?, userId: String?): Entry? {
        VitroThreads.assertMain("DashboardShelf.peekValid")
        val e = held?.takeIf { it.key == key } ?: return null
        val viewCfg = e.config.views.getOrNull(e.viewIndex)
        val valid = viewCfg != null && e.config.viewIndex(viewPath, userId) == e.viewIndex &&
            e.tree.parent === owner.contentHost && (e.overlay == null || e.overlay.parent === owner.overlayLayer) &&
            e.stamp == currentStamp(userId) && (e.meta.themeCatalog === owner.themeCatalog || e.meta.themeCatalog == owner.themeCatalog) &&
            fallbackStillClear(viewCfg)
        if (!valid) {
            dropHeld(notify = true)
            return null
        }
        return e
    }

    fun completeRestore(e: Entry, freshVisit: Boolean, beforeSwap: () -> Unit) {
        VitroThreads.assertMain("DashboardShelf.completeRestore")
        val t0 = SystemClock.elapsedRealtime()
        held = null
        owner.mainHandler.removeCallbacks(expireTask)
        pinnedForSwap = e.roots.toSet()
        try {
            beforeSwap()
        } finally {
            pinnedForSwap = emptySet()
        }
        val idx = e.viewIndex
        val viewCfg = e.config.views[idx]
        val m = e.meta
        owner.resetDashboardHeader(e.config)
        owner.currentViewIndex = idx
        owner.webViewIndex = null
        owner.hideStatus()
        owner.viewCache[idx] = e.tree
        e.overlay?.let { owner.viewCache.overlayFrames[idx] = it }
        m.viewGate?.let { owner.viewCache.viewGates[idx] = it }
        m.layerBudget?.let { owner.viewCache.layerBudgets[idx] = it }
        m.scripts?.let { owner.viewCache.builtScripts[idx] = it }
        if (m.iconWeb.isNotEmpty()) owner.viewCache.builtIconWeb[idx] = m.iconWeb
        m.report?.let { owner.viewCache.builtReports[idx] = it }
        if (freshVisit) owner.keptViews.startAtTop(idx, owner.viewCache.viewKey(viewCfg))
        owner.onViewLink?.invoke(viewCfg)

        val theme = owner.resolveViewTheme(viewCfg)
        VitroFonts.family = VitroFonts.familyFor(theme)
        val scrollBg = theme.background.hasScrollingLayers
        if (!scrollBg) owner.applyBackdrop(theme)
        owner.refreshHeader(selectionOnly = true)
        owner.onThemeResolved?.invoke(theme)
        restoring = true
        try {
            owner.onViewSelected?.invoke(viewCfg)
        } finally {
            restoring = false
        }
        owner.showView(idx, viewCfg, theme, scrollBg, t0, e.tree, cached = true)
        m.viewGate?.setShelved(false)
        owner.runPeriodicChecks(catchUp = true)
        m.layerBudget?.unpark()?.forEach(owner.layerPool::again)
    }

    private fun dropHeld(notify: Boolean) {
        val e = held ?: return
        held = null
        owner.mainHandler.removeCallbacks(expireTask)
        // Close gate before clearing shelved so WhileShown / Energy feeds stop without re-opening.
        e.meta.viewGate?.hide()
        e.meta.viewGate?.setShelved(false)
        for (root in e.roots) {
            owner.retireIslands(root, keepIslands = false)
            (root.parent as? ViewGroup)?.removeView(root)
            releaseBuildListeners(root)
        }
        if (notify) onEvicted?.invoke()
    }

    private fun currentStamp(userId: String?) = Stamp(
        Triple(HaLocale.current, HaLocale.timeZone().id, HaText.version), userId, owner.isAdminForBuild(),
        owner.session?.haConfig?.invoke()?.optJSONObject("unit_system")?.toString(), owner.resourcesList,
        (owner.resourcesList as? LovelaceResourceList)?.bubbleModules == true, owner.viewport.widthPx,
        owner.darkMode, owner.userThemeName, HaRelease.drawnBy(owner.themeCatalog.haVersion),
    )

    private fun fallbackStillClear(viewCfg: ViewConfig): Boolean =
        (viewCfg.webFallback == null && !viewCfg.hasAutoEntities && !owner.header.isEnergyPanel &&
            owner.session?.energyResources == null && IslandFrontend.isEmpty && SvgFallback.isEmpty &&
            owner.islands.gaveUpIslands.isEmpty() && owner.entityReason(viewCfg) == null) ||
            owner.fallbackDecision(viewCfg, opening = false) == null

    companion object {
        internal const val KEEP_MS = 2 * 60_000L
    }
}

/** Coordinates [VitroEngine]'s route, client access, and walk-generation state with [VitroView.shelf]. */
internal class VitroShelfHost(
    private val vitroView: VitroView, private val entities: DashboardEntities, private val client: () -> HaDashboardClient?,
    private val disposed: () -> Boolean, private val displayedDashboard: () -> Pair<String?, String?>?,
    private val setDisplayedDashboard: (Pair<String?, String?>?) -> Unit, private val setLastNativeUrl: (String?) -> Unit,
    private val currentUserId: () -> String?, private val getWalkGen: () -> Int, private val setWalkGen: (Int) -> Unit,
    private val publishLabs: () -> Unit, private val onRestoredReady: () -> Unit,
) {
    private val shelf = vitroView.shelf
    internal val walkedViews: MutableSet<Int> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
    internal var configConfirmed = false
    private var nextWalkGen = 0
    val restoring: Boolean get() = shelf.restoring

    init {
        shelf.onEvicted = { entities.onShelvedEntitiesChanged() }
    }

    fun followAllForIsland(viewIndex: Int, generation: Int = getWalkGen()) {
        if (disposed() || viewIndex < 0 || generation != getWalkGen() || !walkedViews.add(viewIndex)) return
        if (client()?.everyEntityTooLarge == true) return vitroView.leaveForFrontend()
        if (viewIndex == vitroView.currentViewIndex) entities.followAllOnActiveView()
    }

    fun beforeConfigSwap(
        outgoing: Pair<String?, String?>?, incoming: DashboardConfig, viewPath: String?,
        another: Boolean, editable: Boolean, kept: Boolean,
    ) {
        if (another) {
            val budget = incomingBudget(incoming, viewPath)
            if (!(configConfirmed && !editable && shelveOutgoing(outgoing, budget))) {
                shelf.evictIfExceedsBudget(budget)
            }
        }
        configConfirmed = !kept
        walkedViews.clear()
        setWalkGen(++nextWalkGen)
    }

    private fun incomingBudget(incoming: DashboardConfig, viewPath: String?): Int =
        CardRouter.dashboardEntities(incoming, MAX_DASHBOARD_ENTITIES)?.size
            ?: incoming.views.getOrNull(incoming.viewIndex(viewPath, currentUserId()))?.let { view ->
                if (CardRouter.followsAllEntities(view)) MAX_DASHBOARD_ENTITIES else CardRouter.referencedEntities(view).size
            }
            ?: MAX_DASHBOARD_ENTITIES

    private fun shelveOutgoing(outgoing: Pair<String?, String?>?, budget: Int): Boolean {
        val origin = outgoing?.first ?: return false
        val c = client()?.takeIf { it.accessKnown() && it.mayOpen(outgoing.second) && it.isPanel(outgoing.second) } ?: return false
        val idx = vitroView.currentViewIndex
        return shelf.shelveCurrent(
            ShelfKey(origin, outgoing.second), getWalkGen(), idx in walkedViews,
            entities.runtimeEntitiesFor(idx), entities.selectedFollowsAll && !c.everyEntityTooLarge, budget,
        )
    }

    fun tryRestore(
        origin: String, dashPath: String?, viewPath: String?, pageUrl: String,
        freshVisit: Boolean, editable: Boolean,
    ): Boolean {
        val c = client() ?: return false
        if (c.metadata.missedRefetch || !c.accessKnown() || !c.mayOpen(dashPath) || !c.isPanel(dashPath)) {
            shelf.evict(ShelfKey(origin, dashPath))
            return false
        }
        val entry = shelf.peekValid(ShelfKey(origin, dashPath), viewPath, currentUserId()) ?: return false
        val viewCfg = entry.config.views[entry.viewIndex]
        if ('#' in pageUrl && FrontendLinks.targetsView(pageUrl, viewCfg, entry.config, currentUserId(), dashPath) &&
            !vitroView.popUps.draws(viewCfg, pageUrl) &&
            FrontendLinks.opensPopUp(pageUrl, viewCfg, IslandScripts.of(vitroView.resourcesList))
        ) return false
        val outgoing = displayedDashboard()
        val shelveOut = configConfirmed && !editable && outgoing != null && outgoing != (origin to dashPath)
        shelf.completeRestore(entry, freshVisit) {
            vitroView.popUps.reset()
            OpenWindows.leave(vitroView)
            if (shelveOut) shelveOutgoing(outgoing, incomingBudget(entry.config, viewPath))
            vitroView.dropBuiltViews(keepIslands = false, keepShelf = true)
            vitroView.viewCache.forgetViewState()
            setDisplayedDashboard(origin to dashPath)
            setLastNativeUrl(pageUrl)
            configConfirmed = true
            walkedViews.clear()
            if (entry.walkedView) walkedViews += entry.viewIndex
            setWalkGen(entry.walkGen)
            entities.onDashboardRestored(entry.config, viewCfg, entry.walkedView, entry.runtimeEntities)
            c.claimDashboard(dashPath)
        }
        publishLabs()
        onRestoredReady()
        return true
    }

    fun evictInaccessible() {
        val c = client()?.takeIf { it.accessKnown() } ?: return
        val admin = vitroView.isAdminForBuild()
        shelf.evictIf { e -> !c.mayOpen(e.key.dashboardPath) || !c.isPanel(e.key.dashboardPath) || e.stamp.isAdmin != admin }
    }

    fun evictFollowsAll() = shelf.evictIf { it.followsAll }

    fun evict(origin: String?, urlPath: String?, invalidateDisplayed: Boolean = false) {
        if (origin != null) shelf.evict(ShelfKey(origin, urlPath))
        if (invalidateDisplayed && displayedDashboard() == (origin to urlPath)) configConfirmed = false
    }

    fun reset() {
        configConfirmed = false
        shelf.clear()
    }
}
