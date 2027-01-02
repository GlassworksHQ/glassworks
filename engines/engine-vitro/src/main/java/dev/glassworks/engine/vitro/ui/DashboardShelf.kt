/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.MAX_DASHBOARD_ENTITIES
import dev.glassworks.engine.vitro.MAX_RUNTIME_ENTITIES
import dev.glassworks.engine.vitro.compat.AttributeValues
import dev.glassworks.engine.vitro.compat.IslandFrontend
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.StrategyStamp
import dev.glassworks.engine.vitro.data.StrategyToken
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CoreRules
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.EnergyPanel
import dev.glassworks.engine.vitro.model.HomeOverviewStrategy
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.model.StrategyPanels
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import org.json.JSONObject

/** [KeptViews] holds it, as what else is kept of views nobody looks at. */
internal val VitroView.shelf: DashboardShelf get() = keptViews.shelf

internal data class ShelfKey(val origin: String, val dashboardPath: String?)

/**
 * Single-entry cross-dashboard shelf: holds the last-left built native view (`GONE`) for [KEEP_MS] with live
 * subscriptions kept open, card renders paused, and GPU layers parked (`0 KB`). Shares half of [IdleViewPreparer]'s
 * memory budget so linked views are never crowded out, and reuses [VitroView.showView] and [LayerPool.CardLayerBudget]
 * directly on shelve and restore. Main thread only.
 *
 * Generated strategy panels ([StrategyPanels.SHELVABLE]: Home, Lights, Climate, Security, Maintenance; Energy stays
 * off the shelf) carry a generation-time [StrategyToken] validated both on shelve and on return. Known limits within
 * the 2-minute window (reconciled on the background refetch after return):
 * - Entities without a registry entry (YAML groups/templates) added or structurally altered with no registry event are
 *   caught immediately for Home (which follows every state), but not for Lights/Climate/Security/Maintenance (which
 *   follow only their own entities, matching Home Assistant's frontend).
 * - Energy preference edits (`energy/save_prefs`) have no HA push event: edits on this panel (`/config/energy` or
 *   session energy reads) evict Home/Maintenance immediately, while edits from another browser reconcile on refetch.
 */
internal class DashboardShelf(private val owner: VitroView) {
    internal class Meta(
        val viewGate: CardGate?, val layerBudget: LayerPool.CardLayerBudget?, val scripts: IslandScripts?,
        val iconWeb: List<IconWebCard>, val report: BuiltViewReport?, val themeCatalog: ThemeCatalog, val estimatedBytes: Long,
    )

    internal data class Stamp(
        val locale: Triple<FrontendLocale, String, Long>, val user: Pair<String?, String?>, val isAdmin: Boolean,
        val unitSystem: String?, val resources: List<LovelaceResource>, val bubbleModules: Boolean,
        val viewportWidthPx: Int, val viewportHeightPx: Int, val dark: Boolean, val userTheme: String?,
        /** Written on cards as they're built: the home's currency and its name. */
        val home: Pair<String?, String?>,
    ) {
        val userId: String? get() = user.first
    }

    internal class Entry(
        val key: ShelfKey, val config: DashboardConfig, val viewIndex: Int, val walkGen: Int,
        val followsAll: Boolean, val walkedView: Boolean, entities: Set<String>, runtimeEntities: Set<String>,
        val tree: View, val overlay: FrameLayout?, val meta: Meta, val stamp: Stamp,
    ) {
        val strategyStamp: StrategyStamp? get() = config.strategyToken?.stamp
        val roots: List<View> get() = listOfNotNull(tree, overlay)
        var entities: Set<String> = entities
            private set
        var runtimeEntities: Set<String> = runtimeEntities
            private set

        /** It can't come back as it is ([CardGate.outdated]), and goes with the next message. */
        var outdated = false

        /** One of its cards asks for [id], beyond the config. It asks once, so it's followed now and when it's back. True when that's new. */
        fun follow(id: String): Boolean {
            if (followsAll || id in entities || !CoreRules.isCoreEntityId(id) || !hasPlaceFor(id)) return false
            entities = entities + id
            runtimeEntities = runtimeEntities + id
            return true
        }

        /** What the config names, in every view, takes none of the places: as on screen (`DashboardEntities.watchRuntime`). Only read once they may be full. */
        private val named by lazy(LazyThreadSafetyMode.NONE) { CardRouter.dashboardEntities(config, MAX_DASHBOARD_ENTITIES).orEmpty() }

        private fun hasPlaceFor(id: String) = runtimeEntities.size < MAX_RUNTIME_ENTITIES || id in named ||
            runtimeEntities.count { it !in named } < MAX_RUNTIME_ENTITIES
    }

    internal var held: Entry? = null
        private set
    internal var restoring = false
        private set
    internal var onEvicted: (() -> Unit)? = null
    internal var onDropped: ((Entry) -> Unit)? = null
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
    fun onViewportResized() = evictIf {
        it.stamp.viewportWidthPx != owner.viewport.widthPx || it.stamp.viewportHeightPx != owner.viewport.heightPx
    }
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
        panels: Map<String, String>? = null, resolvedToken: StrategyToken? = null,
        watchStrategy: (StrategyToken, Boolean) -> Boolean = { _, _ -> true },
    ): Boolean {
        VitroThreads.assertMain("DashboardShelf.shelveCurrent")
        val config = owner.dashboard ?: return false
        val idx = owner.currentViewIndex
        val viewCfg = config.views.getOrNull(idx) ?: return false
        val vc = owner.viewCache
        val sch = owner.scheduler
        val token = (resolvedToken ?: config.strategyToken).takeIf { config.strategyPanel in StrategyPanels.SHELVABLE }
        val isShelvableStrategy = config.strategyPanel in StrategyPanels.SHELVABLE && token != null
        val isSavedDashboard = config.strategyPanel == null && config.homeAccess == null
        if (owner.clarity != null || owner.webViewIndex != null || !owner.currentViewBuilt ||
            (!isSavedDashboard && !isShelvableStrategy) || key.dashboardPath == EnergyPanel.PANEL ||
            idx in vc.unfinished || idx in vc.preparedViews || idx in vc.staleViews || idx in sch.stateRebuilds ||
            sch.isHoldingForStates || sch.resourceHold != null || sch.hasDeferredRebuild ||
            sch.building?.index == idx || sch.loading.waits[idx]?.pending?.isNotEmpty() == true ||
            owner.drawnLocale != Triple(HaLocale.current, HaLocale.timeZone().id, HaText.wording)
        ) return false
        // A generated page must still match the hour, config, panels and words it was made with.
        if (token != null && token.stamp != StrategyStamp.capture(owner.session?.haConfig?.invoke() ?: JSONObject(), panels)) {
            return false
        }

        val followsAll = walkedView || CardRouter.followsAllEntities(viewCfg)
        if (followsAll && !clientFollowsAll) return false
        val tree = vc[idx]?.takeIf { it.parent === owner.contentHost } ?: return false
        // Each web card is a browser page of its own, 24 MB and more, which no estimate here counts. The next dashboard
        // takes over the page of a card they share ([VitroView.adoptIsland]); the others close, as they always have.
        if (listOfNotNull(tree, vc.overlayFrames[idx]).any { owner.islandsIn(it).isNotEmpty() }) return false
        val allEntities = if (followsAll) emptySet() else CardRouter.referencedEntities(viewCfg) + runtimeEntities
        if (!followsAll && allEntities.size + incomingBudgetCount > MAX_DASHBOARD_ENTITIES) return false

        val bytes = owner.idlePreparer.estimateTreeBytes(idx, includeLayers = false)
        val maxBytes = maxShelfBytes()
        if (maxBytes <= 0L || bytes > maxBytes) {
            dropHeld(notify = false)
            return false
        }
        if (token != null && !watchStrategy(token, followsAll)) {
            dropHeld(notify = false)
            return false
        }
        dropHeld(notify = false)
        letGoOfFinger()

        vc.remove(idx)
        val overlay = vc.overlayFrames.remove(idx)
        vc.preparedNative.remove(idx)
        vc.preparedBytes.remove(idx)
        val meta = Meta(
            vc.viewGates.remove(idx), vc.layerBudgets.remove(idx), vc.builtScripts.remove(idx),
            vc.builtIconWeb.remove(idx).orEmpty(), vc.builtReports.remove(idx), owner.themeCatalog, bytes,
        )
        // Before GONE: what Home Assistant pushes (a calendar, a logbook, templates) goes on. What's asked for by the clock
        // (energy, statistics) rests, and is asked for once as the dashboard is back.
        meta.viewGate?.setShelved(true)
        val storedConfig = if (token != null && token !== config.strategyToken) config.copy(strategyToken = token) else config
        val entry = Entry(
            key, storedConfig, idx, walkGen, followsAll, walkedView, allEntities, runtimeEntities,
            tree, overlay, meta, currentStamp(owner.currentUserId()),
        )
        // Posted: a card says it in the middle of its own build.
        meta.viewGate?.onOutdated = {
            entry.outdated = true
            owner.mainHandler.post { evictIf { it === entry } }
        }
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

    fun peekValid(
        key: ShelfKey, viewPath: String?, userId: String?,
        panels: Map<String, String>? = held?.strategyStamp?.panels,
        connection: Int? = held?.config?.strategyToken?.connection,
        isStrategyFresh: (StrategyToken) -> Boolean = { true },
    ): Entry? {
        VitroThreads.assertMain("DashboardShelf.peekValid")
        val e = held?.takeIf { it.key == key } ?: return null
        val viewCfg = e.config.views.getOrNull(e.viewIndex)
        val valid = viewCfg != null && !e.outdated && e.config.viewIndex(viewPath, userId) == e.viewIndex &&
            e.tree.parent === owner.contentHost && (e.overlay == null || e.overlay.parent === owner.overlayLayer) &&
            e.stamp == currentStamp(userId) && (e.meta.themeCatalog === owner.themeCatalog || e.meta.themeCatalog == owner.themeCatalog) &&
            strategyStillValid(e, panels, connection, isStrategyFresh) &&
            fallbackStillClear(viewCfg)
        if (!valid) {
            dropHeld(notify = true)
            return null
        }
        return e
    }

    internal fun evictStaleStrategy(panels: Map<String, String>?) = evictIf { e ->
        e.strategyStamp != null && e.strategyStamp != StrategyStamp.capture(owner.session?.haConfig?.invoke() ?: JSONObject(), panels)
    }

    internal fun evictStrategy(token: StrategyToken) = evictIf { it.config.strategyToken === token }

    internal fun evictForEnergyPrefs(digest: String) = evictIf { e ->
        e.config.strategyToken?.energyPrefsDigest?.let { it != digest } == true
    }

    internal fun evictEnergyDependent() = evictIf { e -> e.config.strategyToken?.energyPrefsDigest != null }

    fun completeRestore(e: Entry, beforeSwap: () -> Unit) {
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
        // As when it was built anew: coming from another dashboard, a view starts at its top ([ViewCache.forgetViewState]).
        owner.keptViews.startAtTop(idx, owner.viewCache.viewKey(viewCfg))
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
        // First: what moved as it was left gets its layer back as its cards go on ([LayerPool.follow]).
        val layered = m.layerBudget?.unpark().orEmpty()
        m.viewGate?.beginReturn()
        owner.showView(idx, viewCfg, theme, scrollBg, t0, e.tree, cached = true)
        // A pop-up or sheet it was left from covered its cameras, and closed when they were on the shelf already.
        owner.updateCamerasCovered()
        m.viewGate?.setShelved(false)
        owner.runPeriodicChecks(catchUp = true)
        owner.layerPool.backAgain(layered)
    }

    /**
     * A finger still on the page lets go, as it does when a dashboard's cards leave the page: a slider nobody sees any more
     * would send where the finger lifts.
     */
    private fun letGoOfFinger() {
        if (owner.session?.stateDraws?.fingerOn != true) return
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        owner.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    private fun dropHeld(notify: Boolean) {
        val e = held ?: return
        held = null
        owner.mainHandler.removeCallbacks(expireTask)
        // Close gate before clearing shelved so WhileShown feeds stop without re-opening.
        e.meta.viewGate?.hide()
        e.meta.viewGate?.setShelved(false)
        for (root in e.roots) {
            owner.retireIslands(root, keepIslands = false)
            (root.parent as? ViewGroup)?.removeView(root)
            releaseBuildListeners(root)
        }
        onDropped?.invoke(e)
        if (notify) onEvicted?.invoke()
    }

    private fun currentStamp(userId: String?) = Stamp(
        Triple(HaLocale.current, HaLocale.timeZone().id, HaText.wording),
        userId to owner.session?.haUser?.invoke()?.optString("name", "")?.ifEmpty { null }, owner.isAdminForBuild(),
        owner.session?.haConfig?.invoke()?.optJSONObject("unit_system")?.toString(), owner.resourcesList,
        (owner.resourcesList as? LovelaceResourceList)?.bubbleModules == true, owner.viewport.widthPx, owner.viewport.heightPx,
        owner.darkMode, owner.userThemeName,
        owner.session?.haConfig?.invoke().let { it?.text("currency") to it?.text("location_name") },
    )

    private fun strategyStillValid(
        e: Entry, panels: Map<String, String>?, connection: Int?, isStrategyFresh: (StrategyToken) -> Boolean,
    ): Boolean {
        val token = e.config.strategyToken ?: return e.config.strategyPanel !in StrategyPanels.SHELVABLE
        if (!isStrategyFresh(token) || token.stamp != StrategyStamp.capture(owner.session?.haConfig?.invoke() ?: JSONObject(), panels)) return false
        if (e.config.homeAccess?.matches(owner.session?.haUser?.invoke(), connection) == false) return false
        val alerts = token.alertStrategy ?: return true
        return HomeOverviewStrategy.alertSeverities(
            alerts,
            { owner.store[it] != null },
            { owner.store[it]?.attributes?.get("device_class") },
        ) == token.alertSeverities
    }

    private fun fallbackStillClear(viewCfg: ViewConfig): Boolean =
        AttributeValues.reason(viewCfg, owner.store::get) == null &&
            ((viewCfg.webFallback == null && !viewCfg.hasAutoEntities &&
                owner.session?.energyResources == null && IslandFrontend.isEmpty && SvgFallback.isEmpty &&
                owner.islands.gaveUpIslands.isEmpty() && owner.islands.gaveUpDecision(viewCfg) == null &&
                owner.entityReason(viewCfg) == null) ||
                owner.fallbackDecision(viewCfg, opening = false, forCurrentDashboard = false) == null)

    companion object {
        internal const val KEEP_MS = 2 * 60_000L
    }
}
