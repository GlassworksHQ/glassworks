/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.os.Handler
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CoreRules
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.ViewConfig

/**
 * Coordinates the dashboard's `subscribe_entities` scope on [VitroEngine]'s page.
 *
 * Every entity of the dashboard (up to [MAX_DASHBOARD_ENTITIES]) is still followed once per connection, so later view
 * switches ask HA for nothing and wait for no snapshot. On a cold dashboard open (or switching to a disjoint
 * dashboard), however, the active view's own entities (plus sidebar items and runtime lookups) go out first, and the
 * remaining views' `subscribe_entities` waits until:
 * - the active view finishes building and commits its final layout/draw frame on an authenticated connection, OR
 * - the user switches to another view (asks immediately, with the tapped view's entities prioritized first), OR
 * - the page leaves the dashboard for History/Logbook/fallback while the client is live (releases immediately), OR
 * - [HARD_LIMIT_MS] passes since authentication (or deferral when already authenticated).
 *
 * Deferral never shrinks a live subscription set: if the client already covers any entity of the remaining views
 * (e.g. after the hard limit fired during a resource hold, after returning from HA's editor, or switching between
 * dashboards with shared entities), deferral is skipped and the subscription stays live.
 *
 * While other views' entities are deferred or their `subscribe_entities` still awaits its first snapshot on the
 * current connection (ignoring stale states in [EntityStore]), [setAwaitingOtherViews] stays true so idle view
 * preparation (#4802 Part C) starts only after the second snapshot lands (or is refused). Main thread except
 * [armEarlyDeferral], which posts onto [main].
 */
internal class DashboardEntities(
    private val main: Handler,
    private val client: () -> HaDashboardClient?,
    private val disposed: () -> Boolean,
    private val sidebarEntities: () -> Set<String>,
    private val isAttached: () -> Boolean,
    private val postOnAnimation: (Runnable) -> Unit,
    private val setAwaitingOtherViews: (awaiting: Boolean, notify: Boolean) -> Unit,
    private val usableSettleMs: Long = USABLE_SETTLE_MS,
    private val hardLimitMs: Long = HARD_LIMIT_MS,
    private val connectionBanner: (String?) -> Unit = {},
    private val shelvedEntities: () -> Set<String> = { emptySet() },
    private val shelvedFollowsAll: () -> Boolean = { false },
) {
    /** The selected view's own entities, and whether it follows every entity. */
    private var selectedRefs: Set<String> = emptySet()
    internal var selectedFollowsAll = false
        private set

    /**
     * Every entity the shown dashboard references, in all its views and subviews ([CardRouter.dashboardEntities]):
     * null above [MAX_DASHBOARD_ENTITIES], where each view follows only its own. Computed for [dashboardEntitiesFor].
     */
    private var dashboardEntities: Set<String>? = null
    private var dashboardEntitiesFor: DashboardConfig? = null

    /**
     * Entities a web island or native panel looked up at runtime (`hass.states[id]`), beyond what the client already
     * follows: subscribed additively. Bounded; cleared with the dashboard.
     */
    private val runtimeEntities = LinkedHashSet<String>()
    // The wire subscription spans cached views. The reconnect notice only waits for the one on screen.
    private val runtimeByView = mutableMapOf<Int, MutableSet<String>>()
    private var selectedIndex = -1
    private val selectedRuntime: Set<String> get() = runtimeByView[selectedIndex].orEmpty()
    private var runtimeResubscribe = false

    /** Whether the next [onViewSelected] with a new [DashboardConfig] may defer other views' entities. */
    private var deferNextConfig = true

    /** Dashboard whose non-active-view entities are currently deferred; null once released or when none exist. */
    private var deferredFor: DashboardConfig? = null
    private var deferredViewIndex = -1

    /** Fallback state from [armEarlyDeferral] in case [onViewSelected] never runs before [hardLimitMs]. */
    private var deferredClient: HaDashboardClient? = null
    private var deferredFallbackAll: Set<String>? = null
    private var deferredFallbackFirst: Set<String> = emptySet()

    /** True when the initial view finished building from cache before the socket authenticated. */
    private var builtBeforeAuth = false

    private var settleGeneration = 0
    private var hardLimitArmed = false

    private val usableReleaseTask = Runnable { releaseRest() }
    private val hardLimitTask = Runnable {
        hardLimitArmed = false
        releaseRest()
    }
    private val runtimeResubscribeTask = Runnable {
        runtimeResubscribe = false
        if (!disposed()) subscribeSelected(additive = true)
    }

    /** True while this dashboard's other-views `subscribe_entities` has not been requested yet. */
    private val restDeferred: Boolean
        get() = deferredFor != null && (dashboardEntitiesFor == null || deferredFor === dashboardEntitiesFor)

    /**
     * Called from the socket/warm-cache thread after [followFirstView] subscribed only the initial view's entities:
     * posts onto [main] to record deferral before `showConfig` even runs (so a resource hold or error still releases
     * within [hardLimitMs] of authentication).
     */
    fun armEarlyDeferral(
        forClient: HaDashboardClient,
        config: DashboardConfig,
        viewIndex: Int,
        all: Set<String>,
        first: Set<String>,
    ) {
        main.post {
            if (disposed() || client() !== forClient || dashboardEntitiesFor != null) return@post
            val rest = all.filterTo(LinkedHashSet()) { it !in first }
            if (rest.isEmpty() || forClient.coversAny(rest)) return@post
            deferredFor = config
            deferredViewIndex = viewIndex
            deferredClient = forClient
            deferredFallbackAll = all
            deferredFallbackFirst = first
            builtBeforeAuth = false
            cancelSettle()
            armHardLimitIfAuthenticated()
            setAwaitingOtherViews(true, false)
        }
    }

    // Only a new snapshot counts. States from the previous connection remain visible and tappable.
    private enum class Reconnect { OFFLINE, WAITING }
    private var reconnect: Reconnect? = null
    private fun dismiss() {
        main.removeCallbacks(dismissTimeout)
        if (reconnect != null) connectionBanner(null)
        reconnect = null
    }
    private val dismissTimeout: Runnable = Runnable { dismiss() }

    /**
     * The states there are came to a client that's gone, as when Home Assistant refused its sign-in and the page tries again.
     * Null when there are none, or this client's are in; else what this client has answered for, until a view is on screen.
     */
    private var answeredSince: MutableSet<String>? = null

    /** The view on screen was made with the states of a client that's gone: shown as after a lost connection, until its own come. */
    private fun sayKept() {
        val answered = answeredSince ?: return
        answeredSince = null
        if (followsNoEntities() || selectedRefs.any { it in answered }) return
        onDisconnected()
        if (client()?.connection != null) awaitSnapshot()
    }

    /** The connection is back; its states aren't yet. */
    private fun awaitSnapshot() {
        reconnect = Reconnect.WAITING
        if (followsNoEntities()) dismiss() else main.postDelayed(dismissTimeout, 3_000L)
    }

    /** The connection went before the page had [drawn] anything, and isn't back. */
    private var lostEarly = false

    /** The dashboard is on screen: a loss from before that is shown now. True if there was one. */
    fun saysEarlyLoss(): Boolean = lostEarly.also { if (it) onDisconnected() }

    fun onDisconnected(drawn: Boolean = true) {
        lostEarly = !drawn
        if (!drawn) return
        main.removeCallbacks(dismissTimeout)
        reconnect = Reconnect.OFFLINE
        connectionBanner(HaText.ui("ui.notification_toast.connection_lost"))
    }

    private fun followsNoEntities() = !selectedFollowsAll && selectedRefs.isEmpty() && selectedRuntime.isEmpty()

    fun onSnapshot(ids: Set<String>) {
        if (ids.isEmpty()) answeredSince = null else answeredSince?.addAll(ids)
        if (reconnect != Reconnect.WAITING) return
        if (ids.isEmpty() || selectedFollowsAll || ids.any { it in selectedRefs || it in selectedRuntime }) dismiss()
    }

    /** Called on `main` when the current client authenticates (`WsListener.onConnected`). */
    fun onConnected(currentViewIndex: Int, currentViewBuilt: Boolean) {
        lostEarly = false
        if (disposed()) return
        if (reconnect == Reconnect.OFFLINE) awaitSnapshot()
        val deferred = deferredFor ?: return syncAwaitingFromClient()
        armHardLimitIfAuthenticated()
        if (builtBeforeAuth || (dashboardEntitiesFor === deferred && currentViewIndex == deferredViewIndex && currentViewBuilt)) {
            builtBeforeAuth = false
            scheduleUsableRelease(deferred)
        }
    }

    /** Called on `main` when every live `subscribe_entities` part on the current client has settled (snapshot or refusal). */
    fun onSnapshotsSettled() {
        if (disposed()) return
        if (deferredFor == null) syncAwaitingFromClient()
    }

    /** Called in `showConfig` right before `vitroView.setDashboard` for a new [DashboardConfig]. */
    fun onDashboardConfig(anotherDashboard: Boolean) {
        runtimeEntities.clear()
        runtimeByView.clear()
        deferNextConfig = anotherDashboard || dashboardEntitiesFor == null || deferredFor != null
    }

    /**
     * Called in `showConfig` when the config on screen is unchanged (`config.source == shown.source`, e.g. returning
     * from HA's editor via `edited.newer` or a reconnect) so `onViewSelected` is skipped: if the rest was still
     * waiting on a built view, make sure it settles or releases.
     */
    fun onUnchangedConfigShown(currentViewIndex: Int, currentViewBuilt: Boolean) {
        if (disposed()) return
        val deferred = deferredFor ?: return syncAwaitingFromClient()
        if (deferred !== dashboardEntitiesFor) return
        armHardLimitIfAuthenticated()
        if (currentViewIndex != deferredViewIndex) {
            releaseRest()
        } else if (currentViewBuilt) {
            onViewBuilt(currentViewIndex)
        }
    }

    fun runtimeEntitiesFor(viewIndex: Int): Set<String> = runtimeByView[viewIndex]?.toSet().orEmpty()

    fun onDashboardRestored(
        dashboard: DashboardConfig,
        view: ViewConfig,
        walked: Boolean,
        restoredRuntime: Set<String>,
    ) {
        reset()
        deferNextConfig = false
        dashboardEntitiesFor = dashboard
        dashboardEntities = CardRouter.dashboardEntities(dashboard, MAX_DASHBOARD_ENTITIES)
        if (restoredRuntime.isNotEmpty()) {
            // As [watchRuntime]: what the config names takes none of the places.
            restoredRuntime.filterTo(runtimeEntities) { dashboardEntities?.contains(it) != true }
            runtimeByView[view.index] = restoredRuntime.toMutableSet()
        }
        selectedIndex = view.index
        selectedFollowsAll = walked || CardRouter.followsAllEntities(view)
        selectedRefs = if (selectedFollowsAll) emptySet() else CardRouter.referencedEntities(view)
        subscribeSelected(additive = true)
        syncAwaitingFromClient()
    }

    fun onShelvedEntitiesChanged() {
        if (!disposed() && dashboardEntitiesFor != null) subscribeSelected(replace = true)
    }

    /** Called from `vitroView.onViewSelected` whenever a view is selected (or rebuilt). */
    fun onViewSelected(view: ViewConfig, dashboard: DashboardConfig?, walkedViews: Set<Int>) {
        selectedIndex = view.index
        selectedFollowsAll = CardRouter.followsAllEntities(view) || view.index in walkedViews
        selectedRefs = if (selectedFollowsAll) emptySet() else CardRouter.referencedEntities(view)
        if (reconnect == Reconnect.WAITING && followsNoEntities()) dismiss()
        sayKept()
        if (dashboard !== dashboardEntitiesFor) {
            val prevDeferred = deferredFor
            dashboardEntitiesFor = dashboard
            dashboardEntities = dashboard?.let { CardRouter.dashboardEntities(it, MAX_DASHBOARD_ENTITIES) }
            val extra = extraEntities()
            val first = if (extra.isEmpty()) selectedRefs else selectedRefs + extra
            val all = dashboardEntities
            val rest = all?.filterTo(LinkedHashSet()) { it !in first }.orEmpty()
            // Never defer when the client's scope already covers any entity in the remaining views (e.g. hard limit
            // already fired during a resource hold, return after an HA edit, or a dashboard sharing those entities):
            // deferring there would shrink a live subscription set and trigger an unnecessary resubscribe.
            val alreadyLive = rest.isNotEmpty() && client()?.coversAny(rest) == true
            val shouldDefer = !selectedFollowsAll && !shelvedFollowsAll() && rest.isNotEmpty() && !alreadyLive && (deferNextConfig || prevDeferred === dashboard)
            deferNextConfig = false
            if (shouldDefer && dashboard != null) {
                if (prevDeferred !== dashboard) {
                    deferredFor = dashboard
                    deferredViewIndex = view.index
                    deferredClient = client()
                    deferredFallbackAll = null
                    deferredFallbackFirst = emptySet()
                    builtBeforeAuth = false
                    cancelSettle()
                    armHardLimitIfAuthenticated()
                    setAwaitingOtherViews(true, false)
                } else {
                    deferredViewIndex = view.index
                    deferredFallbackAll = null
                    deferredFallbackFirst = emptySet()
                    cancelSettle()
                    armHardLimitIfAuthenticated()
                }
            } else {
                cancelTimers()
                deferredFor = null
                deferredFallbackAll = null
                deferredFallbackFirst = emptySet()
                builtBeforeAuth = false
            }
            subscribeSelected()
            if (deferredFor == null) syncAwaitingFromClient()
            return
        }

        // Same dashboard: tapping a different view releases the deferred rest immediately so the tapped view's
        // entities go out first (additive) and the remaining views follow without waiting.
        if (deferredFor != null && deferredFor === dashboard) {
            if (selectedFollowsAll) {
                cancelTimers()
                deferredFor = null
                deferredFallbackAll = null
                deferredFallbackFirst = emptySet()
                builtBeforeAuth = false
                subscribeSelected()
                syncAwaitingFromClient()
                return
            } else if (view.index != deferredViewIndex) {
                cancelTimers()
                deferredFor = null
                deferredFallbackAll = null
                deferredFallbackFirst = emptySet()
                builtBeforeAuth = false
                subscribeSelected()
                syncAwaitingFromClient()
                return
            } else {
                // Rebuilding the initial view (e.g. resources arrived, state rebuild): wait for the rebuilt view's
                // onMetrics before starting the settle countdown, keeping the original hard limit intact.
                cancelSettle()
            }
        }
        subscribeSelected()
    }

    /** Called from `vitroView.onMetrics` when view [viewIndex] finishes building (all slices done). */
    fun onViewBuilt(viewIndex: Int) {
        if (disposed()) return
        val deferred = deferredFor ?: return
        if (deferred !== dashboardEntitiesFor || viewIndex != deferredViewIndex) return
        if (client()?.connection == null) {
            // Cached config built before authentication: hold until onConnected() so slow connect keeps the deferral.
            builtBeforeAuth = true
            return
        }
        scheduleUsableRelease(deferred)
    }

    private fun scheduleUsableRelease(deferred: DashboardConfig) {
        val gen = ++settleGeneration
        main.removeCallbacks(usableReleaseTask)
        val afterFrame = Runnable {
            if (disposed() || gen != settleGeneration || deferredFor !== deferred) return@Runnable
            if (usableSettleMs <= 0L) releaseRest() else main.postDelayed(usableReleaseTask, usableSettleMs)
        }
        if (isAttached()) {
            postOnAnimation(Runnable {
                if (disposed() || gen != settleGeneration || deferredFor !== deferred) return@Runnable
                // Posting from inside postOnAnimation runs strictly after this VSync's measure/layout/draw pass.
                main.post(afterFrame)
            })
        } else {
            main.post(afterFrame)
        }
    }

    /** Called when an island on the active view walks `hass.states`. */
    fun followAllOnActiveView() {
        if (selectedFollowsAll) return
        selectedFollowsAll = true
        if (deferredFor != null) {
            cancelTimers()
            deferredFor = null
            deferredFallbackAll = null
            deferredFallbackFirst = emptySet()
            builtBeforeAuth = false
        }
        subscribeSelected()
        syncAwaitingFromClient()
    }

    /** Called when an island or native panel reads an entity at runtime (`hass.states[id]`). */
    fun watchRuntime(id: String, viewIndex: Int = selectedIndex) {
        if (disposed() || (viewIndex == selectedIndex && (selectedFollowsAll || id in selectedRefs)) ||
            !CoreRules.isCoreEntityId(id)
        ) return
        val covered = !restDeferred && dashboardEntities?.contains(id) == true
        if (!covered && id !in runtimeEntities && runtimeEntities.size >= MAX_RUNTIME_ENTITIES) return
        runtimeByView.getOrPut(viewIndex) { mutableSetOf() }.add(id)
        if (!covered && runtimeEntities.add(id)) resubscribeSoon()
    }

    /** A card on the shelf asked for one more of [shelvedEntities]. */
    fun onShelvedEntityAdded() {
        if (!disposed()) resubscribeSoon()
    }

    /** Once for all that are asked for meanwhile. */
    private fun resubscribeSoon() {
        if (runtimeResubscribe) return
        runtimeResubscribe = true
        main.postDelayed(runtimeResubscribeTask, RUNTIME_RESUBSCRIBE_MS)
    }

    /** A generated panel can change meters without changing the view. Free their slots before following replacements. */
    fun retainRuntime(ids: Set<String>) {
        runtimeByView.values.forEach { it.retainAll(ids) }
        if (runtimeEntities.retainAll(ids)) subscribeSelected(replace = true)
    }

    /** Called when `vitroView.sidebar.onEntitiesChanged` fires. */
    fun onSidebarEntitiesChanged() {
        if (dashboardEntitiesFor == null) {
            // Before onViewSelected runs (e.g. during a resource hold), subscribe sidebar entities additively so we
            // never drop the active view's early followFirstView subscription.
            val extra = extraEntities()
            if (extra.isNotEmpty()) {
                val first = deferredFallbackFirst + extra
                client()?.followEntities(first, first = first, additive = true)
            }
            return
        }
        subscribeSelected(replace = true)
    }

    /**
     * Leaving the native dashboard (History, Logbook, editor, fallback link). When [releaseRest] is true and a live
     * client exists, release any deferred entities immediately (and flush any pending runtime read) while keeping
     * awaiting synced with the client so the ready hook still fires once pending snapshots land. Refused/failed
     * dashboards cancel silently.
     */
    fun onLeaveDashboard(releaseRest: Boolean) {
        if (releaseRest && deferredFor != null && client() != null) {
            releaseRest()
        } else if (releaseRest && client() != null) {
            flushRuntimeResubscribe()
            syncAwaitingFromClient()
        } else {
            cancel()
        }
    }

    /**
     * Updates the current client's entity subscription.
     * While [restDeferred] is true, subscribes only the active view's entities plus [extraEntities] (sidebar +
     * runtime lookups) so the active view stays complete without pulling other views' states yet.
     */
    fun subscribeSelected(additive: Boolean = false, replace: Boolean = false) {
        val c = client() ?: return
        val all = dashboardEntities
        val extra = extraEntities()
        val base = if (dashboardEntitiesFor == null && selectedRefs.isEmpty()) deferredFallbackFirst else selectedRefs
        val first = if (extra.isEmpty()) base else base + extra
        when {
            selectedFollowsAll || shelvedFollowsAll() -> c.followEntities(null)
            all != null && !restDeferred -> c.followEntities(all + extra, first = first, additive = !replace)
            else -> c.followEntities(first, first = first, additive = if (replace) false else (additive || all != null))
        }
    }

    private fun flushRuntimeResubscribe() {
        if (!runtimeResubscribe) return
        runtimeResubscribe = false
        main.removeCallbacks(runtimeResubscribeTask)
        if (!disposed()) subscribeSelected(additive = true)
    }

    /** Page closed or abandoned without a native dashboard: cancel all timers silently without notifying. */
    fun cancel() {
        dismiss()
        cancelTimers()
        main.removeCallbacks(runtimeResubscribeTask)
        runtimeResubscribe = false
        deferredFor = null
        deferredViewIndex = -1
        deferredClient = null
        deferredFallbackAll = null
        deferredFallbackFirst = emptySet()
        builtBeforeAuth = false
        setAwaitingOtherViews(false, false)
    }

    /**
     * New client or server: cancel pending work and drop the previous server's dashboard scope. [keptStates]: the page still has
     * the states of the client before.
     */
    fun reset(keptStates: Boolean = false) {
        cancel()
        answeredSince = if (keptStates) mutableSetOf() else null
        lostEarly = false
        selectedIndex = -1
        selectedRefs = emptySet()
        selectedFollowsAll = false
        dashboardEntities = null
        dashboardEntitiesFor = null
        runtimeEntities.clear()
        runtimeByView.clear()
        deferNextConfig = true
    }

    private fun releaseRest() {
        if (disposed()) return
        val wasDeferred = deferredFor ?: return
        cancelTimers()
        val fallbackClient = deferredClient
        val fallbackAll = deferredFallbackAll
        val fallbackFirst = deferredFallbackFirst
        deferredFor = null
        deferredClient = null
        deferredFallbackAll = null
        deferredFallbackFirst = emptySet()
        builtBeforeAuth = false

        if (dashboardEntitiesFor === wasDeferred) {
            if (runtimeResubscribe) {
                runtimeResubscribe = false
                main.removeCallbacks(runtimeResubscribeTask)
            }
            subscribeSelected(additive = true)
            syncAwaitingFromClient()
        } else if (fallbackAll != null && fallbackClient != null && client() === fallbackClient) {
            if (runtimeResubscribe) {
                runtimeResubscribe = false
                main.removeCallbacks(runtimeResubscribeTask)
            }
            val extra = extraEntities()
            val first = if (extra.isEmpty()) fallbackFirst else fallbackFirst + extra
            fallbackClient.followEntities(fallbackAll + extra, first = first, additive = true)
            syncAwaitingFromClient()
        } else {
            syncAwaitingFromClient()
        }
    }

    private fun syncAwaitingFromClient() {
        val awaiting = deferredFor != null || client()?.hasPendingEntitySnapshots() == true
        setAwaitingOtherViews(awaiting, !awaiting)
    }

    private fun extraEntities(): Set<String> {
        val sidebar = sidebarEntities()
        val shelved = shelvedEntities()
        return when {
            runtimeEntities.isEmpty() && shelved.isEmpty() -> sidebar
            sidebar.isEmpty() && shelved.isEmpty() -> runtimeEntities
            else -> LinkedHashSet<String>(runtimeEntities.size + sidebar.size + shelved.size).apply {
                addAll(sidebar)
                addAll(runtimeEntities)
                addAll(shelved)
            }
        }
    }

    private fun armHardLimitIfAuthenticated() {
        if (hardLimitArmed || client()?.connection == null) return
        hardLimitArmed = true
        main.postDelayed(hardLimitTask, hardLimitMs)
    }

    private fun cancelSettle() {
        settleGeneration++
        main.removeCallbacks(usableReleaseTask)
    }

    private fun cancelTimers() {
        cancelSettle()
        if (hardLimitArmed) {
            hardLimitArmed = false
            main.removeCallbacks(hardLimitTask)
        }
    }

    companion object {
        /**
         * Extra settle after the active view's final layout/draw frame before releasing other views' entities.
         * Measured on the emulator (50/200 ms RTT): 0 ms (releasing right after the final draw frame commits)
         * preserves first-view usable time while avoiding the +196 ms blank wait a 600 ms delay added to a 0.3 s tap.
         */
        internal const val USABLE_SETTLE_MS = 0L

        /** Upper bound on deferring other views' entities after authentication if the active view never settles. */
        internal const val HARD_LIMIT_MS = 5_000L
    }
}
