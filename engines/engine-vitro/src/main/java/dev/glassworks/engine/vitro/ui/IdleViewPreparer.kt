/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import dev.glassworks.engine.vitro.cards.HaMotion
import dev.glassworks.engine.vitro.compat.CompatWarmup
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.icons.IconSets
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.panels.nativePanel
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Prepares eligible unbuilt views of the current dashboard off-screen once the shown view is finished and the panel
 * has been idle for [IDLE_DELAY_MS]. Each off-screen build runs in small slices ([BuildScheduler.OFFSCREEN_SLICE_BUDGET_MS])
 * with incremental off-screen layout after each slice, pauses immediately on touch, scroll, key, typing, dialog, or
 * navigation, and never starts while the screen is off, the screensaver is covering the dashboard, a sheet or dialog
 * is open, or memory is tight.
 *
 * Directly linked views come first, in order of past opens and then reading order. Neighboring tabs follow, then the
 * other views. Views with web cards come after all of these, in the same order: only their native cards are built ahead,
 * so none of them holds the place of a view without one. [Budget] limits how many wait and how much they take together,
 * and each one's size is checked after every layout. A rejected candidate leaves the slot free for the next one. A linked view may take the place of one
 * further down the list, never that of a visited view. A view waits as long as it takes: it goes when memory runs
 * low, when something it was built from changes, or for a likelier one. Main thread only.
 */
internal class IdleViewPreparer(private val owner: VitroView) {
    internal data class MemorySnapshot(
        val availMem: Long,
        val threshold: Long,
        val totalMem: Long,
        val lowMemory: Boolean,
    )

    internal data class Budget(val maxViews: Int, val maxBytes: Long)

    /** How a view that can wait is built: its cards that go to the web for their icons, and all that open a page ([webCards]). */
    private class Route(val icons: IconSetRoute, val web: Set<CardConfig>)

    private inner class PlanCache(
        val dashboard: DashboardConfig,
        val currentIndex: Int,
        val resources: List<LovelaceResource>,
        val userId: String?,
        val dark: Boolean,
        val userTheme: String?,
        val themeCatalog: ThemeCatalog,
        val hasWebFallback: Boolean,
        val openVersion: Int,
        val order: List<Int>,
        /** Linked views 0, neighboring tabs 1, the others 2. */
        val tiers: Map<Int, Int>,
    ) {
        fun tier(index: Int): Int = (tiers[index] ?: return Int.MAX_VALUE) + if (hasWeb(index)) WEB_TIER else 0

        /** Whether [index] has web cards: by its route, or as it was built when this plan hasn't checked it yet. */
        fun hasWeb(index: Int) = (routes[index]?.web ?: owner.viewCache.preparedNative[index]?.web).orEmpty().isNotEmpty()

        /** Where [index] comes: every view without web cards goes before one with them. */
        fun place(index: Int) = order.indexOf(index) + if (hasWeb(index)) order.size else 0
        private val inputs = HashMap<Int, ViewConfig>()
        fun idleView(index: Int) = inputs.getOrPut(index) { owner.idleInputs(dashboard.views[index], routes[index]?.web.orEmpty()) }

        fun hasInputs(index: Int) = index in inputs

        val icons = IconSets.routingSnapshot
        /** An absent index has not been checked yet. A null route rules it out for this plan: the next navigation makes another. */
        val routes = HashMap<Int, Route?>()

        fun forget(index: Int) {
            routes -= index
            inputs -= index
        }
    }

    /** Device memory source; tests replace it to exercise headroom and low-memory paths deterministically. */
    internal var memoryInfo: () -> MemorySnapshot = ::readMemoryInfo

    /** Monotonic clock for low-memory cooldown; tests replace it. */
    internal var clock: () -> Long = SystemClock::uptimeMillis

    /** Optional timing hook `(phase, viewIndex, durationNs)` used by emulator/panel probes; null in production. */
    internal var onTiming: ((String, Int, Long) -> Unit)? = null

    /** Background runner for class/locale/config warmup during the idle wait; tests may replace. */
    internal var runWarmup: ((() -> Unit) -> Unit) = { task -> CompatWarmup.afterWarmup(Runnable(task)) }

    /** How many times [onIdleTick] has fired (tests: zero after preparation finishes). */
    internal var ticksRun: Int = 0
        private set

    /** How many times the ranked priority order was recomputed (tests: cached across touches). */
    internal var planBuilds: Int = 0
        private set

    private val memory = PreparedViewMemory(owner) { clock() }
    internal fun estimateTreeBytes(index: Int, includeLayers: Boolean = true): Long = memory.estimateTreeBytes(index, includeLayers)
    private val tick = Runnable { onIdleTick() }

    /** Looks again after memory was short, on a panel nobody touches. */
    private val retry = Runnable { scheduleLater(IDLE_DELAY_MS) }
    private var scheduled = false
    private var waitingForDrops = false
    private var stepCancel: (() -> Unit)? = null
    private var stateWaitCancel: (() -> Unit)? = null
    private var pendingBuildIndex = -1
    private var activeTouch = false
    private var cooldownUntil = 0L
    private val openCounts = HashMap<String, Int>()
    private var openVersion = 0
    private var planCache: PlanCache? = null
    private var preparedUserId: String? = null
    private var warmedDashboard: DashboardConfig? = null

    /** Cards that asked for a browser page as they were prepared, against their route, and views whose frame did. */
    private val askedForPage: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())

    /** Whether an idle check or frame-paced prepare step is currently queued (tests). */
    internal val isScheduled: Boolean get() = scheduled || stepCancel != null

    /** Current view finished building or showing: start the idle countdown. */
    fun onViewFinished(index: Int) {
        if (index != owner.currentViewIndex) return
        scheduleLater(IDLE_DELAY_MS)
    }

    /** Touch event at [VitroView.dispatchTouchEvent]: stop off-screen slices immediately; reschedule after release. */
    fun onTouch(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activeTouch = false
                pauseOffscreen()
                scheduleLater(IDLE_DELAY_MS)
            }
            else -> {
                activeTouch = true
                pauseOffscreen()
                cancelTick()
            }
        }
    }

    /** Scroll, key, or wheel input: pause any off-screen slice at once and push the idle timer back. */
    fun onUserActivity() {
        pauseOffscreen()
        if (activeTouch) cancelTick() else scheduleLater(IDLE_DELAY_MS)
    }

    /** Navigation to [index] began: cancel pending idle tick and track open frequency for ordering. */
    fun onNavigate(index: Int, inPlace: Boolean) {
        cancelTick()
        if (inPlace) return
        val view = owner.dashboard?.views?.getOrNull(index) ?: return
        val key = owner.viewCache.viewKey(view)
        openCounts[key] = (openCounts[key] ?: 0) + 1
        openVersion++
    }

    /** Dashboard/activity visibility, screensaver, sheet, or drawer state changed. */
    fun onScreenStateChanged() {
        pauseOffscreen()
        scheduleLater(IDLE_DELAY_MS)
    }

    /** Checked at the start of every off-screen slice so typing, dialogs, or cover changes pause mid-build. */
    fun mayContinueOffscreen(): Boolean =
        canScheduleNow(allowActiveOffscreen = true) && blockedFor() == null

    /** Called when [BuildScheduler.runSlice] pauses an off-screen build due to temporary activity (typing/dialog). */
    fun onOffscreenPaused() {
        if (canScheduleNow()) scheduleLater(if (blockedFor() == ANIMATION_WAIT_MS) ANIMATION_WAIT_MS else IDLE_DELAY_MS)
    }

    /** A prepared view was dropped (e.g. guessed states or a web font arrived): schedule another pass once idle. */
    fun onPreparedDropped() {
        if (canScheduleNow()) scheduleLater(IDLE_DELAY_MS)
    }

    /** A burst of window resizes restarts a dropped stack only after the last size has settled. */
    fun onViewportResized() {
        owner.shelf.onViewportResized()
        if (scheduled) retryTick(IDLE_DELAY_MS)
    }

    /** A visited view went after its time ([KeptViews]): it can wait again, smaller, not drawn yet. */
    fun onVisitedDropped() = scheduleLater(IDLE_DELAY_MS)

    /** An intermediate off-screen slice placed cards: lay out only the newly added cards incrementally. */
    fun onPreparedSlice(index: Int) {
        val timing = onTiming
        val t0 = if (timing != null) System.nanoTime() else 0L
        owner.trackOffscreenFontAsks(index) { preLayoutPrepared(index, cull = false) }
        checkCardMemory(index)
        if (timing != null) timing("preLayout", index, System.nanoTime() - t0)
    }

    /** [card] of prepared view [index] is a web card after all: the view is prepared again with the card left for its opening. */
    fun onPageRefused(index: Int, card: CardConfig?) {
        val view = owner.dashboard?.views?.getOrNull(index)
        val again = card != null && askedForPage.add(card)
        if (!again && view != null) askedForPage += view
        planCache?.forget(index)
        owner.keptViews.drop(index)
        scheduleLater(NEXT_VIEW_DELAY_MS)
    }

    fun checkCardMemory(index: Int) {
        if (!memory.measure(index, currentBudget())) scheduleLater(NEXT_VIEW_DELAY_MS)
    }

    /** An off-screen prepared view finished all of its slices. */
    fun onPreparedFinished(index: Int) {
        val timing = onTiming
        val t0 = if (timing != null) System.nanoTime() else 0L
        owner.trackOffscreenFontAsks(index) { preLayoutPrepared(index, cull = true) }
        if (timing != null) timing("preLayout", index, System.nanoTime() - t0)
        memory.measure(index, currentBudget())
        if (canScheduleNow()) scheduleLater(NEXT_VIEW_DELAY_MS)
    }

    /**
     * Measures and lays out [index] while it stays `GONE`. Called incrementally after each off-screen slice so each
     * pass measures only newly added cards while earlier cards hit Android's measure cache; on finish ([cull]), also
     * runs [ViewportCull.update] so off-screen cards are already skipped on the first visible frame.
     */
    private fun preLayoutPrepared(index: Int, cull: Boolean) {
        if (index !in owner.viewCache.preparedViews) return
        val root = owner.viewCache[index] ?: return
        val host = owner.contentHost
        val w = host.width - host.paddingLeft - host.paddingRight
        val h = host.height - host.paddingTop - host.paddingBottom
        if (w <= 0 || h <= 0) return
        root.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        root.layout(host.paddingLeft, host.paddingTop, host.paddingLeft + w, host.paddingTop + h)
        owner.viewCache.overlayFrames[index]?.let { frame ->
            val ow = owner.overlayLayer.width
            val oh = owner.overlayLayer.height
            if (ow > 0 && oh > 0) {
                frame.measure(
                    View.MeasureSpec.makeMeasureSpec(ow, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(oh, View.MeasureSpec.EXACTLY),
                )
                frame.layout(0, 0, ow, oh)
            }
        }
        if (cull) {
            val scroll = root as? ViewportCull.Scroller ?: (root as? SubviewFrame)?.scroll as? ViewportCull.Scroller
            scroll?.cull?.update()
        }
    }

    /** Memory pressure reported: stop preparing and hold off for [LOW_MEMORY_COOLDOWN_MS]. */
    fun onLowMemory() {
        stop()
        planCache = null
        cooldownUntil = clock() + LOW_MEMORY_COOLDOWN_MS
        retryIn(LOW_MEMORY_COOLDOWN_MS)
    }

    private fun retryIn(delayMs: Long) {
        owner.mainHandler.removeCallbacks(retry)
        owner.mainHandler.postDelayed(retry, delayMs)
    }

    /** Cancel any scheduled tick and pause any active off-screen build. */
    fun stop() {
        activeTouch = false
        owner.mainHandler.removeCallbacks(retry)
        cancelTick()
        pauseOffscreen()
    }

    /** A newly known user can change both the eligible tabs and the cards inside them. */
    fun onUserChanged() {
        owner.shelf.clear()
        // A new plan may already have been requested while older trees are still cached.
        val previous = if (owner.viewCache.preparedViews.isEmpty()) (planCache ?: return).userId else preparedUserId
        val roleChanged = owner.viewCache.preparedNative.values.any { it.admin != owner.isAdminForBuild() }
        if (!roleChanged && previous == owner.currentUserId()) return
        planCache = null
        openCounts.clear()
        invalidatePrepared()
    }

    /** Pages come out another size now, so one that was too large may fit. */
    fun forgetSizes() {
        memory.clear()
        askedForPage.clear()
    }

    /** Drop partial trees too, before a tap can promote one built for another user or window. */
    fun invalidatePrepared() {
        owner.shelf.clear()
        forgetSizes()
        // Which sections show can go by the columns.
        planCache = null
        cancelTick()
        pauseOffscreen()
        for (index in owner.viewCache.preparedViews.toList()) owner.keptViews.drop(index)
        scheduleLater(IDLE_DELAY_MS)
    }

    /** A pending rebuild invalidates even a fully prepared tree before navigation can reuse it. */
    fun discardForRebuild() {
        stop()
        for (index in owner.viewCache.preparedViews.toList()) owner.dropView(index, keepIslands = false)
    }

    /** New server or dashboard: drop per-dashboard open frequency counts while keeping any memory cooldown. */
    fun reset() {
        stop()
        openCounts.clear()
        openVersion++
        warmedDashboard = null
        forgetSizes()
        preparedUserId = null
        planCache = null
    }

    internal fun currentBudget(): Budget {
        if (clock() < cooldownUntil) return Budget(0, 0L)
        val snap = memoryInfo()
        if (snap.lowMemory) return Budget(0, 0L)
        val headroom = (snap.availMem - snap.threshold).coerceAtLeast(0L)
        val (maxViews, capBytes) = when {
            snap.totalMem <= LOW_RAM_BYTES -> LOW_RAM_MAX_VIEWS to LOW_RAM_CAP_BYTES
            snap.totalMem <= MID_RAM_BYTES -> MAX_VIEWS to MID_RAM_CAP_BYTES
            else -> MAX_VIEWS to DEFAULT_CAP_BYTES
        }
        val maxBytes = (headroom / 4L).coerceAtMost(capBytes)
        return if (maxBytes < MIN_VIEW_BYTES) Budget(0, 0L) else Budget(maxViews, maxBytes)
    }

    private fun cancelTick() {
        owner.mainHandler.removeCallbacks(tick)
        scheduled = false
        waitingForDrops = false
        stepCancel?.invoke()
        stepCancel = null
        stateWaitCancel?.invoke()
        stateWaitCancel = null
        pendingBuildIndex = -1
    }

    private fun postStep(action: () -> Unit) {
        stepCancel?.invoke()
        stepCancel = null
        if (!canScheduleNow()) return
        stepCancel = owner.scheduler.postSlice(Runnable {
            stepCancel = null
            if (!canScheduleNow()) return@Runnable
            val pace = owner.scheduler.offscreenPace
            if (pace.shouldYield(pace.takeFrameSpent())) {
                postStep(action)
                return@Runnable
            }
            action()
        }, false)
    }

    private fun pauseOffscreen() {
        if (owner.scheduler.building?.foreground == false) owner.scheduler.pauseBuild()
    }

    private fun scheduleLater(delayMs: Long) {
        cancelTick()
        val cooldown = cooldownUntil - clock()
        if (cooldown > 0) return retryIn(cooldown)
        if (!canScheduleNow()) return
        val cfg = owner.dashboard ?: return
        val cached = planCache?.takeIf { matches(it, cfg) }
        if (cached != null && isPlanSatisfied(cached)) return
        if (delayMs >= IDLE_DELAY_MS) {
            val warmViews = warmedDashboard !== cfg
            warmedDashboard = cfg
            IdleWarmup.warmIdle(cfg, owner.currentViewIndex, warmViews, runWarmup)
        }
        scheduled = true
        owner.mainHandler.postDelayed(tick, delayMs)
    }

    /** Nothing left to try. A full [Budget] isn't asked for here: this runs with every scroll, and a tick finds out. */
    private fun isPlanSatisfied(plan: PlanCache): Boolean = plan.order.all { index ->
        if (index in owner.viewCache.preparedViews) index !in owner.viewCache.unfinished && plan.routes[index] != null
        else index in owner.viewCache || (index in plan.routes && plan.routes[index] == null)
    }

    private fun canScheduleNow(allowActiveOffscreen: Boolean = false): Boolean {
        val cfg = owner.dashboard ?: return false
        if (cfg.views.size <= 1) return false
        if (owner.session == null || !owner.resourcesKnown) return false
        if (!owner.isAttachedToWindow || !owner.dashboardShown || !owner.activityShown) return false
        if (owner.cover.covered || owner.cover.dark || owner.cover.assistCovering) return false
        if (owner.webViewIndex != null || owner.sheetOpen || owner.nativePanel != null || owner.sidebar.open) return false
        if (activeTouch || owner.session?.stateDraws?.fingerOn == true) return false
        if (owner.scheduler.awaitingOtherViewsStates) return false
        if (owner.scheduler.hasDeferredRebuild || owner.scheduler.resourceHold != null || owner.scheduler.isHoldingForStates) return false
        val b = owner.scheduler.building
        if (b != null && (!allowActiveOffscreen || b.foreground)) return false
        if (clock() < cooldownUntil) return false
        return true
    }

    /**
     * When to look again while something is in the way, or null. Typing and a graph's turn pass by themselves. A menu or a
     * dialog can stay open for hours: closing it says so ([onScreenStateChanged], from the page's menu and the window's
     * focus), and the few that take no focus are looked for now and then.
     */
    private fun blockedFor(): Long? = when {
        owner.header.menu.open || OpenDialogs.any(owner) || OpenWindows.holdsCards(owner) -> BLOCKED_CHECK_MS
        owner.scheduler.graphWaiting || owner.typedWithin(IDLE_DELAY_MS) -> IDLE_DELAY_MS
        HaMotion.hasActive -> ANIMATION_WAIT_MS
        else -> null
    }

    private fun retryTick(delayMs: Long) {
        cancelTick()
        scheduled = true
        owner.mainHandler.postDelayed(tick, delayMs)
    }

    /** Dismantling a dropped tree waits for the builder. Let it finish before reserving another tree. */
    private fun waitForDrops(): Boolean {
        waitingForDrops = owner.keptViews.hasPendingDrops
        return waitingForDrops
    }

    fun onDropsFinished() {
        if (waitingForDrops) scheduleLater(NEXT_VIEW_DELAY_MS)
    }

    private fun onIdleTick() {
        scheduled = false
        ticksRun++
        if (!canScheduleNow()) return
        if (waitForDrops()) return
        val settles = memory.settledAt - clock()
        if (settles > 0 && !memoryInfo().lowMemory) return retryTick(settles)
        // Android has nothing to spare: the panel may be left alone until it has.
        if (currentBudget().maxViews == 0) retryIn(LOW_MEMORY_COOLDOWN_MS) else owner.mainHandler.removeCallbacks(retry)
        // Only prepare once the currently shown view has finished building.
        if (owner.currentViewIndex !in owner.viewCache || owner.currentViewIndex in owner.viewCache.unfinished) return
        blockedFor()?.let { return retryTick(it) }
        val cfg = owner.dashboard ?: return
        val timing = onTiming
        val planT0 = if (timing != null) System.nanoTime() else 0L
        val hadPlan = planCache?.let { matches(it, cfg) } == true
        val plan = cachedPlan(cfg)
        if (!keepPrepared(cfg, plan)) return scheduleLater(NEXT_VIEW_DELAY_MS)
        val pending = owner.viewCache.preparedViews
            .filter { it in owner.viewCache.unfinished && it in owner.viewCache.preparedNative }.minByOrNull(plan::place)
        if (pending != null) {
            if (timing != null) timing("plan", owner.currentViewIndex, System.nanoTime() - planT0)
            val unfinished = owner.viewCache.unfinished.getValue(pending)
            owner.scheduler.startOffscreenSliced(pending, cfg.views[pending], unfinished, firstSliceFrom = null, deferFirstSlice = false)
            return
        }
        if (!hadPlan) {
            if (timing != null) timing("plan", owner.currentViewIndex, System.nanoTime() - planT0)
            postStep { scanNextCandidate(cfg, plan, 0) }
            return
        }
        scanNextCandidate(cfg, plan, 0, planT0)
    }

    /**
     * Checks the waiting views against [plan] and the memory there is now, the least likely one first, so that's the
     * one to go. False once one left, or before a second one [plan] hasn't checked yet: the rest wait for the next tick.
     */
    private fun keepPrepared(cfg: DashboardConfig, plan: PlanCache): Boolean {
        val budget = currentBudget()
        var checked = false
        for (index in owner.viewCache.preparedViews.sortedByDescending(plan::place)) {
            if (index !in owner.viewCache.preparedNative) continue
            if (index !in plan.routes) {
                if (checked) return false
                checked = true
            }
            // An icon set that was read, or that nobody can read, changes which cards are web cards.
            if (index !in plan.tiers || !isStaticallyEligible(plan, cfg, index) || plan.routes[index]?.web != owner.viewCache.preparedNative[index]?.web) {
                owner.keptViews.drop(index)
                return false
            }
            // A finished one was measured after its last layout, and nothing changes it while it waits.
            if (!memory.measure(index, budget, again = index in owner.viewCache.unfinished)) return false
        }
        return true
    }

    /** The waiting views that make room for [next]: only ones of a lower tier. Null when that isn't enough. */
    private fun roomFor(next: Int, plan: PlanCache, budget: Budget): List<Int>? {
        val leave = ArrayList<Int>()
        val lower = owner.viewCache.preparedViews.filter { plan.tier(it) > plan.tier(next) }.sortedByDescending(plan::place)
        for (victim in listOf(null) + lower) {
            if (victim != null) leave += victim
            if (memory.fits(next, budget, leave)) return leave
        }
        return null
    }

    /**
     * Scans [plan] from [startCursor] for the next eligible candidate, evaluating at most one unexamined view per
     * frame so large dashboards never block the main thread, then yields a frame before [runPendingBuild]. A view with
     * web cards is passed over until the scan has been through all of them ([withWeb]).
     */
    private fun scanNextCandidate(
        cfg: DashboardConfig,
        plan: PlanCache,
        startCursor: Int,
        inheritedT0: Long = 0L,
        waitingForStates: MutableList<Int>? = null,
        withWeb: Boolean = false,
    ) {
        if (!canScheduleNow()) return
        if (owner.dashboard !== cfg || planCache !== plan) return
        if (!matches(plan, cfg)) return scheduleLater(IDLE_DELAY_MS)
        blockedFor()?.let { return retryTick(it) }
        val budget = currentBudget()
        if (budget.maxViews <= 0 || budget.maxBytes < MIN_VIEW_BYTES) return
        val timing = onTiming
        val t0 = if (inheritedT0 != 0L) inheritedT0 else if (timing != null) System.nanoTime() else 0L

        var evaluated = false
        var picked: Int? = null
        var waited = waitingForStates
        var i = startCursor
        while (i < plan.order.size) {
            val c = plan.order[i]
            i++
            if (c in owner.viewCache || withWeb && c in plan.routes && !plan.hasWeb(c)) continue
            if (roomFor(c, plan, budget) == null) continue
            val wasRouted = c in plan.routes
            val ok = isStaticallyEligible(plan, cfg, c)
            val later = ok && !withWeb && plan.hasWeb(c)
            // Both the route and what the ready cards read take a walk over the page.
            if (!wasRouted || ok && !later && !plan.hasInputs(c)) evaluated = true
            val viewCfg = if (ok && !later) plan.idleView(c) else null
            val held = ok && viewCfg != null && owner.scheduler.wouldHoldForStates(c, viewCfg)
            if (held) (waited ?: ArrayList<Int>().also { waited = it }).add(c)
            if (!ok || viewCfg == null || held) {
                if (evaluated && i < plan.order.size) {
                    if (timing != null) timing("plan", owner.currentViewIndex, System.nanoTime() - t0)
                    val nextCursor = i
                    val carried = waited
                    postStep { scanNextCandidate(cfg, plan, nextCursor, waitingForStates = carried, withWeb = withWeb) }
                    return
                }
                continue
            }
            picked = c
            break
        }
        if (timing != null) timing("plan", owner.currentViewIndex, System.nanoTime() - t0)
        val target = picked
        if (target == null) {
            if (!withWeb && plan.order.any { it !in owner.viewCache && plan.hasWeb(it) }) {
                val carried = waited
                return postStep { scanNextCandidate(cfg, plan, 0, waitingForStates = carried, withWeb = true) }
            }
            if (!waited.isNullOrEmpty()) watchMissingStates(plan, waited)
            return
        }
        pendingBuildIndex = target
        postStep { runPendingBuild(cfg, plan, target) }
    }

    /** Wakes preparation once any view skipped for missing states becomes ready, without polling at rest. */
    private fun watchMissingStates(plan: PlanCache, indices: List<Int>) {
        stateWaitCancel?.invoke()
        stateWaitCancel = null
        val store = owner.store
        val missing = LinkedHashSet<String>()
        var needsAll = false
        for (idx in indices) {
            val v = plan.idleView(idx)
            if (CardRouter.followsAllEntities(v)) needsAll = true
            for (id in CardRouter.referencedEntities(v)) if (!store.isSettled(id)) missing += id
        }
        // A state can arrive between slices of the scan. Run the readiness check even with no IDs left to watch.
        val queued = AtomicBoolean(false)
        lateinit var cancel: () -> Unit
        val check = Runnable {
            queued.set(false)
            if (stateWaitCancel !== cancel || owner.dashboard !== plan.dashboard) return@Runnable
            if (indices.none { idx -> !owner.scheduler.wouldHoldForStates(idx, plan.idleView(idx)) }) return@Runnable
            cancel()
            if (canScheduleNow()) scheduleLater(NEXT_VIEW_DELAY_MS)
        }
        fun trigger() { if (queued.compareAndSet(false, true)) owner.mainHandler.post(check) }
        val unsubs = missing.map { id -> store.subscribe(id) { trigger() } } +
            listOfNotNull(if (needsAll) store.subscribeSnapshot { trigger() } else null)
        cancel = {
            if (stateWaitCancel === cancel) stateWaitCancel = null
            unsubs.forEach { it() }
            owner.mainHandler.removeCallbacks(check)
        }
        stateWaitCancel = cancel
        trigger()
    }

    /** Builds the lightweight shell of [target] on its own frame, then yields before the first off-screen slice. */
    private fun runPendingBuild(cfg: DashboardConfig, plan: PlanCache, target: Int) {
        if (pendingBuildIndex != target) return
        pendingBuildIndex = -1
        if (!canScheduleNow()) return
        if (owner.dashboard !== cfg || planCache !== plan || target in owner.viewCache) return
        if (!matches(plan, cfg)) return scheduleLater(IDLE_DELAY_MS)
        blockedFor()?.let { return retryTick(it) }
        val budget = currentBudget()
        if (budget.maxViews <= 0 || budget.maxBytes < MIN_VIEW_BYTES) return
        val leave = roomFor(target, plan, budget) ?: return
        val route = plan.routes[target] ?: return
        // One with web cards may turn out not worth a place: nobody leaves for it until that's known.
        if (route.web.isEmpty()) leave.forEach(owner.keptViews::drop)
        if (waitForDrops()) return

        val viewCfg = cfg.views.getOrNull(target) ?: return
        if (owner.scheduler.wouldHoldForStates(target, plan.idleView(target))) return scheduleLater(NEXT_VIEW_DELAY_MS)
        val theme = owner.resolveViewTheme(viewCfg)
        val timing = onTiming
        val buildT0 = if (timing != null) System.nanoTime() else 0L
        preparedUserId = plan.userId
        memory.starts(target, budget)
        val built = owner.buildView(target, viewCfg, theme, iconWeb = route.icons.islands, sliceAll = true, nativeOnly = true, web = route.web) ?: return
        if (timing != null) timing("buildView", target, System.nanoTime() - buildT0)
        if (owner.viewCache.preparedNative[target]?.pageRefused == true) return onPageRefused(target, card = null)
        val unfinished = owner.viewCache.unfinished[target]
        if (route.web.isNotEmpty()) {
            if (opensWithoutReadyCard(viewCfg, route, unfinished)) {
                plan.routes[target] = null
                owner.keptViews.drop(target)
                return scheduleLater(NEXT_VIEW_DELAY_MS)
            }
            leave.forEach(owner.keptViews::drop)
            // The next look goes on with this one.
            if (leave.isNotEmpty() && waitForDrops()) return
        }
        if (!memory.measure(target, currentBudget())) return scheduleLater(NEXT_VIEW_DELAY_MS)
        if (unfinished != null) {
            owner.scheduler.startOffscreenSliced(target, viewCfg, unfinished, firstSliceFrom = built.clockAtStart, deferFirstSlice = true)
        } else {
            onPreparedFinished(target)
        }
    }

    /** The slots are planned, and no card is made yet: what the first screen would show of [route]'s ready cards. */
    private fun opensWithoutReadyCard(view: ViewConfig, route: Route, unfinished: UnfinishedBuild?): Boolean {
        val first = unfinished?.refreshScreen?.invoke() ?: return false
        return owner.cardsAhead(view, route.web).none { first[it] == true }
    }

    internal fun rankedCandidates(cfg: DashboardConfig): List<Int> {
        val plan = cachedPlan(cfg)
        plan.order.forEach { isStaticallyEligible(plan, cfg, it) }
        return plan.order.sortedBy(plan::place).filter { c ->
            val pausedPrepared = c in owner.viewCache.preparedViews && c in owner.viewCache.unfinished
            if (c in owner.viewCache && !pausedPrepared) return@filter false
            if (!isStaticallyEligible(plan, cfg, c)) return@filter false
            !owner.scheduler.wouldHoldForStates(c, plan.idleView(c))
        }
    }

    private fun matches(cache: PlanCache, cfg: DashboardConfig): Boolean =
        cache.dashboard === cfg &&
            cache.currentIndex == owner.currentViewIndex &&
            cache.resources === owner.resourcesList &&
            cache.icons === IconSets.routingSnapshot &&
            cache.userId == owner.currentUserId() &&
            cache.dark == owner.darkMode &&
            cache.userTheme == owner.userThemeName &&
            cache.themeCatalog === owner.themeCatalog &&
            cache.hasWebFallback == (owner.onWebView != null) &&
            cache.openVersion == openVersion

    private fun cachedPlan(cfg: DashboardConfig): PlanCache {
        planCache?.takeIf { matches(it, cfg) }?.let { return it }
        planBuilds++
        val tiers = priorityOrder(cfg)
        return PlanCache(
            dashboard = cfg,
            currentIndex = owner.currentViewIndex,
            resources = owner.resourcesList,
            userId = owner.currentUserId(),
            dark = owner.darkMode,
            userTheme = owner.userThemeName,
            themeCatalog = owner.themeCatalog,
            hasWebFallback = owner.onWebView != null,
            openVersion = openVersion,
            order = tiers.keys.toList(),
            tiers = tiers,
        ).also { planCache = it }
    }

    /** Every other view by how likely it opens next, with its tier ([PlanCache.tiers]). */
    private fun priorityOrder(cfg: DashboardConfig): LinkedHashMap<Int, Int> {
        val out = LinkedHashMap<Int, Int>()
        val current = owner.currentViewIndex
        val shown = cfg.views.getOrNull(current) ?: return out
        fun add(index: Int, tier: Int) {
            if (index != current && index in cfg.views.indices && index !in out) out[index] = tier
        }
        owner.linkedViewIndices(cfg, shown).sortedByDescending { openCount(cfg, it) }.forEach { add(it, 0) }
        for (away in 1 until cfg.views.size) for (index in listOf(current + away, current - away)) {
            if (cfg.views.getOrNull(index)?.subview == false) add(index, 1)
        }
        cfg.views.indices.sortedByDescending { openCount(cfg, it) }.forEach { add(it, 2) }
        return out
    }

    private fun openCount(cfg: DashboardConfig, index: Int): Int {
        val view = cfg.views.getOrNull(index) ?: return 0
        return openCounts[owner.viewCache.viewKey(view)] ?: 0
    }

    private fun isStaticallyEligible(plan: PlanCache, cfg: DashboardConfig, index: Int): Boolean {
        if (index !in plan.routes) plan.routes[index] = eligibleRoute(cfg, index)
        return plan.routes[index] != null
    }

    private fun eligibleRoute(cfg: DashboardConfig, index: Int): Route? {
        if (index == owner.currentViewIndex) return null
        val view = cfg.views.getOrNull(index) ?: return null
        if (!view.visibleTo(owner.currentUserId()) || view in askedForPage || !owner.canPrepare(view)) return null
        val route = owner.iconSetRoute(view, IslandScripts.of(owner.resourcesList))
        // The app always sets onWebView. Only native-only test hosts skip this check for sections.
        val checkFallback = owner.onWebView != null || view.type == "masonry"
        if (checkFallback && owner.fallbackDecision(view, iconRoute = route, builtIcons = route.islands) != null) return null
        val web = owner.webCards(view, route, askedForPage)
        if (web.isNotEmpty() && !owner.canPrepare(view, web)) return null
        return Route(route, web)
    }

    private fun readMemoryInfo(): MemorySnapshot {
        val am = owner.context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return MemorySnapshot(0L, 0L, 0L, lowMemory = true)
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return MemorySnapshot(info.availMem, info.threshold, info.totalMem, info.lowMemory)
    }

    companion object {
        /** Quiet time after the view finishes or user activity stops before off-screen preparation begins. */
        const val IDLE_DELAY_MS = 2_000L

        /** How often to look for a menu or dialog that closed without the page hearing of it. */
        const val BLOCKED_CHECK_MS = 5 * 60_000L

        /** Short yield between finishing one prepared view and starting the next. */
        const val NEXT_VIEW_DELAY_MS = 100L

        /** Short backoff while a foreground card transition ([HaMotion]) is in flight. */
        const val ANIMATION_WAIT_MS = 250L

        /** Pause after [onLowMemory] before idle preparation may start again. */
        const val LOW_MEMORY_COOLDOWN_MS = 30 * 60_000L

        /** Above 1.2 GB the bytes decide, and this only ends the list: six light pages take about 25 MiB of the 64 or 90. */
        const val MAX_VIEWS = 6
        const val DEFAULT_CAP_BYTES = 90L shl 20
        const val MID_RAM_BYTES = 2_200L shl 20
        const val MID_RAM_CAP_BYTES = 64L shl 20
        const val LOW_RAM_BYTES = 1_200L shl 20
        const val LOW_RAM_MAX_VIEWS = 2
        const val LOW_RAM_CAP_BYTES = 32L shl 20

        const val MIN_VIEW_BYTES = 4L shl 20

        /** Past the last tier of the views without web cards ([PlanCache.tiers]). */
        private const val WEB_TIER = 3
    }
}
