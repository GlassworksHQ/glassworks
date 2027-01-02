/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.StrategyToken
import dev.glassworks.engine.vitro.data.panelListed
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.StrategyPanels
import dev.glassworks.engine.vitro.scripts.ScriptCards
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.ShelfKey
import dev.glassworks.engine.vitro.ui.ViewBuildTag
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.dropBuiltViews
import dev.glassworks.engine.vitro.ui.isAdminForBuild
import dev.glassworks.engine.vitro.ui.leaveForFrontend
import dev.glassworks.engine.vitro.ui.shelf

/** Coordinates [VitroEngine]'s route, client access, and walk-generation state with [VitroView.shelf]. */
internal class VitroShelfHost(
    private val vitroView: VitroView, private val entities: DashboardEntities, private val client: () -> HaDashboardClient?,
    private val disposed: () -> Boolean, private val displayedDashboard: () -> Pair<String?, String?>?,
    private val setDisplayedDashboard: (Pair<String?, String?>?) -> Unit, private val setLastNativeUrl: (String?) -> Unit,
    private val currentUserId: () -> String?, private val getWalkGen: () -> Int, private val setWalkGen: (Int) -> Unit,
    private val publishLabs: () -> Unit, private val onRestoredReady: () -> Unit,
) {
    private val shelf = vitroView.shelf

    /**
     * Views of the shown dashboard (by index) where a web island walked `hass.states`: they follow every entity,
     * as HA's frontend hands a card every state, also when shown again from the cache (the island asks only once).
     * Cleared with the dashboard.
     */
    internal val walkedViews: MutableSet<Int> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())

    /** The config on screen is Home Assistant's answer, not the one kept from the last start or one edited since. */
    internal var configConfirmed = false
    private var nextWalkGen = 0
    val restoring: Boolean get() = shelf.restoring

    init {
        shelf.onEvicted = { entities.onShelvedEntitiesChanged() }
        shelf.onDropped = { entry -> entry.config.strategyToken?.let { client()?.strategyShelf()?.stop(it) } }
    }

    /**
     * A web island on view [viewIndex] of dashboard config [generation] walked `hass.states`: that view follows
     * every entity. On the main thread.
     */
    fun followAllForIsland(viewIndex: Int, generation: Int = getWalkGen()) {
        // -1: an island outside any view (More Info's), which no view's subscription follows for.
        if (disposed() || viewIndex < 0) return
        // A card with scripts on the shelf asks for all of them only now: what's kept there doesn't follow them, so it's made anew.
        if (generation != getWalkGen()) {
            if (ScriptCards.on) shelf.evictIf { it.walkGen == generation && it.viewIndex == viewIndex && !it.followsAll }
            return
        }
        if (!walkedViews.add(viewIndex)) return
        if (client()?.everyEntityTooLarge == true) return vitroView.leaveForFrontend()
        if (viewIndex == vitroView.currentViewIndex) entities.followAllOnActiveView()
    }

    /** A card of [view] asks for [id], which its config doesn't name: on the view on screen, or on the shelf. */
    fun watchEntity(view: ViewBuildTag, id: String) {
        if (view.walkGen == getWalkGen()) return entities.watchRuntime(id, view.viewIndex)
        val kept = shelf.held?.takeIf { it.walkGen == view.walkGen && it.viewIndex == view.viewIndex } ?: return
        if (kept.follow(id)) entities.onShelvedEntityAdded()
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

    private fun HaDashboardClient.canShelvePath(path: String?): Boolean = when {
        path == HomeDashboardStrategy.PANEL -> panels()?.components?.get(path) == HomeDashboardStrategy.PANEL
        path in StrategyPanels.SINGLE -> panelListed(path!!)
        else -> isPanel(path)
    }

    private fun shelveOutgoing(outgoing: Pair<String?, String?>?, budget: Int): Boolean {
        val origin = outgoing?.first ?: return false
        val c = client()?.takeIf { it.accessKnown() && it.mayOpen(outgoing.second) && it.canShelvePath(outgoing.second) } ?: return false
        val idx = vitroView.currentViewIndex
        val cfg = vitroView.dashboard
        val resolvedToken = c.strategyShelf().latestToken(cfg?.strategyPanel, cfg?.source) ?: cfg?.strategyToken
        return shelf.shelveCurrent(
            ShelfKey(origin, outgoing.second), getWalkGen(), idx in walkedViews,
            entities.runtimeEntitiesFor(idx), entities.selectedFollowsAll && !c.everyEntityTooLarge, budget,
            panels = c.panels()?.components,
            resolvedToken = resolvedToken,
            watchStrategy = { token, followsAll ->
                c.strategyShelf().watch(token, followsAll) { vitroView.mainHandler.post { shelf.evictStrategy(token) } }
            },
        )
    }

    fun tryRestore(
        origin: String, dashPath: String?, viewPath: String?, pageUrl: String, editable: Boolean,
    ): Boolean {
        val c = client() ?: return false
        if (!c.accessKnown() || !c.mayOpen(dashPath) || !c.canShelvePath(dashPath)) {
            shelf.evict(ShelfKey(origin, dashPath))
            return false
        }
        val entry = shelf.peekValid(
            ShelfKey(origin, dashPath), viewPath, currentUserId(),
            panels = c.panels()?.components, connection = c.connection,
            isStrategyFresh = { c.strategyShelf().isFresh(it) },
        ) ?: return false
        val viewCfg = entry.config.views[entry.viewIndex]
        if ('#' in pageUrl && FrontendLinks.targetsView(pageUrl, viewCfg, entry.config, currentUserId(), dashPath) &&
            !vitroView.popUps.draws(viewCfg, pageUrl) &&
            FrontendLinks.opensPopUp(pageUrl, viewCfg, IslandScripts.of(vitroView.resourcesList))
        ) return false
        val outgoing = displayedDashboard()
        val shelveOut = configConfirmed && !editable && outgoing != null && outgoing != (origin to dashPath)
        val restoredToken = entry.config.strategyToken
        shelf.completeRestore(entry) {
            vitroView.popUps.reset()
            OpenWindows.leave(vitroView)
            if (shelveOut) shelveOutgoing(outgoing, incomingBudget(entry.config, viewPath))
            if (restoredToken != null) {
                c.seedStrategySettings(restoredToken)
                c.strategyShelf().stop(restoredToken)
            }
            vitroView.viewCache.forgetViewState()
            vitroView.dropBuiltViews(keepIslands = false, keepShelf = true)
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
        val panelsNow = c.panels()?.components
        // Gone from the panels: an integration can register it again with another config, and no `lovelace_updated` says so.
        if (displayedDashboard()?.let { c.canShelvePath(it.second) } == false) configConfirmed = false
        shelf.evictIf { e ->
            !c.mayOpen(e.key.dashboardPath) || !c.canShelvePath(e.key.dashboardPath) || e.stamp.isAdmin != admin ||
                e.strategyStamp?.let { it.panels != panelsNow } == true
        }
    }

    fun evictStaleStrategy() = shelf.evictStaleStrategy(client()?.panels()?.components)

    fun onEnergyPrefs(prefs: EnergyPrefs?) = shelf.evictForEnergyPrefs(StrategyToken.energyDigest(prefs?.raw))

    fun onFallbackUrl(url: String) {
        val path = runCatching { java.net.URI(url).path }.getOrNull().orEmpty()
        if (path == "/config/energy" || path.startsWith("/config/energy/")) shelf.evictEnergyDependent()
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
