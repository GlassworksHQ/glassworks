/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.os.Handler
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.ViewConfig

/**
 * Coordinates the dashboard's `subscribe_entities` scope on [VitroEngine]'s page.
 *
 * Every entity of the dashboard (up to [MAX_DASHBOARD_ENTITIES]) is still followed once per connection, so later view
 * switches ask HA for nothing and wait for no snapshot. On a cold dashboard open (or switching to another dashboard),
 * however, the active view's own entities (plus sidebar items and runtime lookups) go out first, and the remaining
 * views' `subscribe_entities` waits until:
 * - the active view finishes building, draws its final frame, and settles ([USABLE_SETTLE_MS]), OR
 * - the user switches to another view (asks immediately, with the tapped view's entities prioritized first), OR
 * - [HARD_LIMIT_MS] passes since deferral started (covers errors, offline starts, or a view that never settles).
 *
 * While other views' entities are deferred or waiting for their first snapshot, [setAwaitingOtherViews] is true so
 * idle view preparation (#4802 Part C) starts only after the second snapshot lands. Main thread except [armEarlyDeferral],
 * which posts onto [main].
 */
internal class DashboardEntities(
    private val main: Handler,
    private val store: EntityStore,
    private val client: () -> HaDashboardClient?,
    private val disposed: () -> Boolean,
    private val sidebarEntities: () -> Set<String>,
    private val isAttached: () -> Boolean,
    private val postOnAnimation: (Runnable) -> Unit,
    private val setAwaitingOtherViews: (awaiting: Boolean, notify: Boolean) -> Unit,
    private val usableSettleMs: Long = USABLE_SETTLE_MS,
    private val hardLimitMs: Long = HARD_LIMIT_MS,
) {
    /** The selected view's own entities, and whether it follows every entity. */
    private var selectedRefs: Set<String> = emptySet()
    private var selectedFollowsAll = false

    /**
     * Every entity the shown dashboard references, in all its views and subviews ([CardRouter.dashboardEntities]):
     * null above [MAX_DASHBOARD_ENTITIES], where each view follows only its own. Computed for [dashboardEntitiesFor].
     */
    private var dashboardEntities: Set<String>? = null
    private var dashboardEntitiesFor: DashboardConfig? = null

    /**
     * Entities a web island of the shown dashboard looked up at runtime (`hass.states[id]`), beyond what its config
     * names: subscribed with the selected view, so their changes reach the island. Bounded; cleared with the dashboard.
     */
    private val runtimeEntities = LinkedHashSet<String>()
    private var runtimeResubscribe = false

    /** Whether the next [onViewSelected] with a new [DashboardConfig] should defer other views' entities. */
    private var deferNextConfig = true

    /** Dashboard whose non-active-view entities are currently deferred; null once released or when none exist. */
    private var deferredFor: DashboardConfig? = null
    private var deferredViewIndex = -1

    /** Fallback state from [armEarlyDeferral] in case [onViewSelected] never runs before [hardLimitMs]. */
    private var deferredClient: HaDashboardClient? = null
    private var deferredFallbackAll: Set<String>? = null
    private var deferredFallbackFirst: Set<String> = emptySet()

    private var settleGeneration = 0
    private var hardLimitArmed = false
    private var snapshotWatch: (() -> Unit)? = null
    private var awaitingIds: Set<String> = emptySet()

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
     * posts onto [main] to arm the hard limit before `showConfig` even runs (so a resource hold or error still
     * releases within [hardLimitMs]).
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
            deferredFor = config
            deferredViewIndex = viewIndex
            deferredClient = forClient
            deferredFallbackAll = all
            deferredFallbackFirst = first
            cancelSettle()
            armHardLimit()
            clearSnapshotWatch()
            setAwaitingOtherViews(true, false)
        }
    }

    /** Called in `showConfig` right before `vitroView.setDashboard` for a new [DashboardConfig]. */
    fun onDashboardConfig(anotherDashboard: Boolean) {
        runtimeEntities.clear()
        deferNextConfig = anotherDashboard || dashboardEntitiesFor == null || deferredFor != null
    }

    /** Called from `vitroView.onViewSelected` whenever a view is selected (or rebuilt). */
    fun onViewSelected(view: ViewConfig, dashboard: DashboardConfig?, walkedViews: Set<Int>) {
        selectedFollowsAll = CardRouter.followsAllEntities(view) || view.index in walkedViews
        selectedRefs = if (selectedFollowsAll) emptySet() else CardRouter.referencedEntities(view)
        if (dashboard !== dashboardEntitiesFor) {
            val prevDeferred = deferredFor
            dashboardEntitiesFor = dashboard
            dashboardEntities = dashboard?.let { CardRouter.dashboardEntities(it, MAX_DASHBOARD_ENTITIES) }
            val extra = extraEntities()
            val all = dashboardEntities
            val hasRest = !selectedFollowsAll && all != null && all.any { it !in selectedRefs && it !in extra }
            val shouldDefer = hasRest && (deferNextConfig || prevDeferred === dashboard)
            deferNextConfig = false
            if (shouldDefer && dashboard != null) {
                if (prevDeferred !== dashboard) {
                    deferredFor = dashboard
                    deferredViewIndex = view.index
                    deferredClient = client()
                    deferredFallbackAll = null
                    deferredFallbackFirst = emptySet()
                    cancelSettle()
                    armHardLimit()
                    clearSnapshotWatch()
                    setAwaitingOtherViews(true, false)
                } else {
                    deferredViewIndex = view.index
                    deferredFallbackAll = null
                    deferredFallbackFirst = emptySet()
                    cancelSettle()
                }
            } else {
                cancelTimers()
                deferredFor = null
                deferredFallbackAll = null
                deferredFallbackFirst = emptySet()
                if (!selectedFollowsAll && all != null) watchSecondSnapshot(all)
                else clearAwaiting(notify = true)
            }
            subscribeSelected()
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
                clearAwaiting(notify = true)
            } else if (view.index != deferredViewIndex) {
                cancelTimers()
                deferredFor = null
                deferredFallbackAll = null
                deferredFallbackFirst = emptySet()
                subscribeSelected()
                dashboardEntities?.let(::watchSecondSnapshot) ?: clearAwaiting(notify = true)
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
        val gen = ++settleGeneration
        main.removeCallbacks(usableReleaseTask)
        val afterFrame = Runnable {
            if (disposed() || gen != settleGeneration || deferredFor !== deferred) return@Runnable
            main.postDelayed(usableReleaseTask, usableSettleMs)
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
            clearAwaiting(notify = true)
        }
        subscribeSelected()
    }

    /** Called when an island or card reads an entity at runtime (`hass.states[id]`). */
    fun watchRuntime(id: String) {
        if (disposed() || selectedFollowsAll || id in selectedRefs ||
            (!restDeferred && dashboardEntities?.contains(id) == true) ||
            runtimeEntities.size >= MAX_RUNTIME_ENTITIES
        ) return
        if (!runtimeEntities.add(id) || runtimeResubscribe) return
        runtimeResubscribe = true
        main.postDelayed(runtimeResubscribeTask, RUNTIME_RESUBSCRIBE_MS)
    }

    /** Called when `vitroView.sidebar.onEntitiesChanged` fires. */
    fun onSidebarEntitiesChanged() {
        subscribeSelected(replace = true)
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
        val first = if (extra.isEmpty()) selectedRefs else selectedRefs + extra
        when {
            selectedFollowsAll -> c.followEntities(null)
            all != null && !restDeferred -> c.followEntities(all + extra, first = first, additive = !replace)
            else -> c.followEntities(first, first = first, additive = if (replace) false else (additive || all != null))
        }
    }

    /** Page left the native dashboard or closed: cancel all timers and snapshot watchers without notifying. */
    fun cancel() {
        cancelTimers()
        main.removeCallbacks(runtimeResubscribeTask)
        runtimeResubscribe = false
        deferredFor = null
        deferredViewIndex = -1
        deferredClient = null
        deferredFallbackAll = null
        deferredFallbackFirst = emptySet()
        clearAwaiting(notify = false)
    }

    /** New client or server: cancel pending work and drop the previous server's dashboard scope. */
    fun reset() {
        cancel()
        selectedRefs = emptySet()
        selectedFollowsAll = false
        dashboardEntities = null
        dashboardEntitiesFor = null
        runtimeEntities.clear()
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

        if (dashboardEntitiesFor === wasDeferred) {
            subscribeSelected(additive = true)
            dashboardEntities?.let(::watchSecondSnapshot) ?: clearAwaiting(notify = true)
        } else if (fallbackAll != null && fallbackClient != null && client() === fallbackClient) {
            val extra = extraEntities()
            val first = if (extra.isEmpty()) fallbackFirst else fallbackFirst + extra
            fallbackClient.followEntities(fallbackAll + extra, first = first, additive = true)
            watchSecondSnapshot(fallbackAll)
        } else {
            clearAwaiting(notify = true)
        }
    }

    private fun watchSecondSnapshot(all: Set<String>) {
        clearSnapshotWatch()
        if (all.isEmpty() || allAnswered(all)) {
            setAwaitingOtherViews(false, true)
            return
        }
        awaitingIds = all
        setAwaitingOtherViews(true, false)
        var unsub: (() -> Unit)? = null
        val check = Runnable {
            val mine = unsub ?: return@Runnable
            if (snapshotWatch !== mine) return@Runnable
            if (disposed()) {
                clearSnapshotWatch()
                return@Runnable
            }
            if (allAnswered(awaitingIds)) {
                clearSnapshotWatch()
                setAwaitingOtherViews(false, true)
            }
        }
        unsub = store.subscribeSnapshot { main.post(check) }
        snapshotWatch = unsub
        // Snapshot may have landed between followEntities() and subscribeSnapshot().
        if (allAnswered(all)) {
            clearSnapshotWatch()
            setAwaitingOtherViews(false, true)
        }
    }

    private fun allAnswered(ids: Set<String>): Boolean =
        ids.all { store[it] != null || store.isMissing(it) }

    private fun extraEntities(): Set<String> {
        val sidebar = sidebarEntities()
        return when {
            runtimeEntities.isEmpty() -> sidebar
            sidebar.isEmpty() -> runtimeEntities
            else -> runtimeEntities + sidebar
        }
    }

    private fun armHardLimit() {
        if (hardLimitArmed) return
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

    private fun clearSnapshotWatch() {
        snapshotWatch?.invoke()
        snapshotWatch = null
        awaitingIds = emptySet()
    }

    private fun clearAwaiting(notify: Boolean) {
        clearSnapshotWatch()
        setAwaitingOtherViews(false, notify)
    }

    companion object {
        /** Quiet settle after the active view's final draw frame (past Clarity's 500 ms free window). */
        internal const val USABLE_SETTLE_MS = 600L

        /** Upper bound on deferring other views' entities if the active view errors, starts offline, or never settles. */
        internal const val HARD_LIMIT_MS = 5_000L
    }
}
