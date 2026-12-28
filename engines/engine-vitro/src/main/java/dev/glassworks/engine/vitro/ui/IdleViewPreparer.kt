/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.ActivityManager
import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import dev.glassworks.engine.vitro.cardActionUrl
import dev.glassworks.engine.vitro.compat.CompatWarmup
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.navigationPath
import dev.glassworks.engine.vitro.panels.nativePanel
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Prepares eligible unbuilt views of the current dashboard off-screen once the shown view is finished and the panel
 * has been idle for [IDLE_DELAY_MS]. Each off-screen build runs in small slices ([BuildScheduler.OFFSCREEN_SLICE_BUDGET_MS])
 * with incremental off-screen layout after each slice, pauses immediately on touch, scroll, key, typing, dialog, or
 * navigation, and never starts while the screen is off, the screensaver is covering the dashboard, a sheet or dialog
 * is open, or memory is tight.
 *
 * Views with web islands or iframes, `panel` views, and `layout-card` views (unsliced first pass) are excluded in this
 * version; native sliced views are ordered by direct navigate links from the shown view (most-opened first, then
 * reading order), neighbor tabs, and remaining views. The byte budget gates starting another view (so a single large
 * view may exceed the remaining estimate by its own size). Prepared views live in [ViewCache.preparedViews], never
 * evict visited views, drop first under memory pressure (starting a [LOW_MEMORY_COOLDOWN_MS] pause), and schedule zero
 * callbacks once all eligible views are built or the budget cannot be improved. Main thread only.
 */
internal class IdleViewPreparer(private val owner: VitroView) {
    internal data class MemorySnapshot(
        val availMem: Long,
        val threshold: Long,
        val totalMem: Long,
        val lowMemory: Boolean,
    )

    internal data class Budget(val maxViews: Int, val maxBytes: Long)

    internal data class Candidate(val index: Int, val tier: Int)

    private class PlanCache(
        val dashboard: DashboardConfig,
        val currentIndex: Int,
        val resources: List<LovelaceResource>,
        val userId: String?,
        val dark: Boolean,
        val userTheme: String?,
        val themeCatalog: ThemeCatalog,
        val hasWebFallback: Boolean,
        val openVersion: Int,
        val order: List<Candidate>,
        val tierByIndex: Map<Int, Int>,
        /** Populated lazily per view index so dashboards with many views only inspect what the budget needs. */
        val staticEligible: HashMap<Int, Boolean> = HashMap(),
    )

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

    private val tick = Runnable { onIdleTick() }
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
        canScheduleNow(allowActiveOffscreen = true) && !isTemporarilyBlocked()

    /** Called when [BuildScheduler.runSlice] pauses an off-screen build due to temporary activity (typing/dialog). */
    fun onOffscreenPaused() {
        if (canScheduleNow()) scheduleLater(IDLE_DELAY_MS)
    }

    /** A prepared view was dropped (e.g. guessed states or a web font arrived): schedule another pass once idle. */
    fun onPreparedDropped() {
        if (canScheduleNow()) scheduleLater(IDLE_DELAY_MS)
    }

    /** An intermediate off-screen slice placed cards: lay out only the newly added cards incrementally. */
    fun onPreparedSlice(index: Int) {
        val timing = onTiming
        val t0 = if (timing != null) System.nanoTime() else 0L
        preLayoutPrepared(index, cull = false)
        if (timing != null) timing("preLayout", index, System.nanoTime() - t0)
    }

    /** An off-screen prepared view finished all of its slices. */
    fun onPreparedFinished(index: Int) {
        val timing = onTiming
        val t0 = if (timing != null) System.nanoTime() else 0L
        preLayoutPrepared(index, cull = true)
        if (timing != null) timing("preLayout", index, System.nanoTime() - t0)
        owner.viewCache.preparedBytes[index] = estimateTreeBytes(index)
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
    }

    /** Cancel any scheduled tick and pause any active off-screen build. */
    fun stop() {
        activeTouch = false
        cancelTick()
        pauseOffscreen()
    }

    /** A newly known user can change both the eligible tabs and the cards inside them. */
    fun onUserChanged() {
        // A new plan may already have been requested while older trees are still cached.
        val previous = if (owner.viewCache.preparedViews.isEmpty()) (planCache ?: return).userId else preparedUserId
        if (previous == owner.currentUserId()) return
        planCache = null
        openCounts.clear()
        invalidatePrepared()
    }

    /** Drop partial trees too, before a tap can promote one built for another user or window. */
    fun invalidatePrepared() {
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
            snap.totalMem <= MID_RAM_BYTES -> MID_RAM_MAX_VIEWS to MID_RAM_CAP_BYTES
            else -> DEFAULT_MAX_VIEWS to DEFAULT_CAP_BYTES
        }
        val maxBytes = (headroom / 4L).coerceAtMost(capBytes)
        return if (maxBytes < MIN_VIEW_BYTES) Budget(0, 0L) else Budget(maxViews, maxBytes)
    }

    /** Rough memory estimate of built view [index] from its view count, cards, layers, and bitmaps. */
    internal fun estimateTreeBytes(index: Int): Long {
        var views = 0
        var cards = 0
        var bitmapBytes = 0L
        var layerBytes = 0L
        fun walk(v: View?) {
            if (v == null) return
            views++
            if (v is CardSurface) cards++
            if (v.layerType == View.LAYER_TYPE_HARDWARE && v.width > 0 && v.height > 0) {
                layerBytes += v.width.toLong() * v.height.toLong() * 4L
            }
            bitmapBytes += drawableBytes(v.background)
            if (v is ImageView) bitmapBytes += drawableBytes(v.drawable)
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(owner.viewCache[index])
        walk(owner.viewCache.overlayFrames[index])
        val estimated = BASE_TREE_BYTES + views * PER_VIEW_BYTES + cards * PER_CARD_BYTES + layerBytes + bitmapBytes
        return estimated.coerceAtLeast(MIN_VIEW_BYTES)
    }

    private fun drawableBytes(d: android.graphics.drawable.Drawable?): Long {
        val bmp = (d as? BitmapDrawable)?.bitmap ?: return 0L
        return if (bmp.isRecycled) 0L else bmp.allocationByteCount.toLong()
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
            action()
        }, false)
    }

    private fun pauseOffscreen() {
        if (owner.scheduler.building?.foreground == false) owner.scheduler.pauseBuild()
    }

    private fun scheduleLater(delayMs: Long) {
        cancelTick()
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

    /** True when every view already evaluated as statically eligible in [plan] is built and finished (and no view remains unexamined). */
    private fun isPlanSatisfied(plan: PlanCache): Boolean =
        plan.order.all { c ->
            val ok = plan.staticEligible[c.index] ?: return false
            !ok || (c.index in owner.viewCache && c.index !in owner.viewCache.unfinished)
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

    private fun isTemporarilyBlocked(): Boolean =
        owner.header.menu.open || OpenDialogs.any(owner) || OpenWindows.holdsCards(owner) || owner.typedWithin(IDLE_DELAY_MS)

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
        // Only prepare once the currently shown view has finished building.
        if (owner.currentViewIndex !in owner.viewCache || owner.currentViewIndex in owner.viewCache.unfinished) return
        if (isTemporarilyBlocked()) {
            scheduleLater(IDLE_DELAY_MS)
            return
        }
        val cfg = owner.dashboard ?: return
        val budget = currentBudget()
        if (budget.maxViews <= 0 || budget.maxBytes < MIN_VIEW_BYTES) return

        val timing = onTiming
        val planT0 = if (timing != null) System.nanoTime() else 0L

        // 1. Resume any already-started unfinished prepared view first (costs no new view slot).
        val unfinishedPrepared = owner.viewCache.preparedViews.filter { it in owner.viewCache.unfinished }
        if (unfinishedPrepared.isNotEmpty()) {
            val target = if (unfinishedPrepared.size == 1) {
                unfinishedPrepared[0]
            } else {
                val plan = cachedPlan(cfg)
                unfinishedPrepared.minByOrNull { plan.tierByIndex[it] ?: Int.MAX_VALUE } ?: unfinishedPrepared[0]
            }
            val viewCfg = cfg.views.getOrNull(target)
            val unfinished = owner.viewCache.unfinished[target]
            if (timing != null) timing("plan", owner.currentViewIndex, System.nanoTime() - planT0)
            if (viewCfg != null && unfinished != null) {
                owner.scheduler.startOffscreenSliced(target, viewCfg, unfinished, firstSliceFrom = null, deferFirstSlice = false)
            }
            return
        }

        // 2. If the ranked plan is cold, compute priorityOrder on this frame and yield before eligibility checks.
        val hadPlan = planCache?.let { matches(it, cfg) } == true
        val plan = cachedPlan(cfg)
        if (!hadPlan) {
            if (timing != null) timing("plan", owner.currentViewIndex, System.nanoTime() - planT0)
            postStep { scanNextCandidate(cfg, plan, 0) }
            return
        }
        scanNextCandidate(cfg, plan, 0, planT0)
    }

    /**
     * Scans [plan] from [startCursor] for the next eligible candidate, evaluating at most one unexamined view per
     * frame so large dashboards never block the main thread, then yields a frame before [runPendingBuild].
     */
    private fun scanNextCandidate(
        cfg: DashboardConfig,
        plan: PlanCache,
        startCursor: Int,
        inheritedT0: Long = 0L,
        waitingForStates: MutableList<Int>? = null,
    ) {
        if (!canScheduleNow()) return
        if (owner.dashboard !== cfg || planCache !== plan) return
        if (isTemporarilyBlocked()) {
            scheduleLater(IDLE_DELAY_MS)
            return
        }
        val budget = currentBudget()
        if (budget.maxViews <= 0 || budget.maxBytes < MIN_VIEW_BYTES) return
        val timing = onTiming
        val t0 = if (inheritedT0 != 0L) inheritedT0 else if (timing != null) System.nanoTime() else 0L

        refreshPreparedBytes()
        val hasRoom = owner.viewCache.preparedViews.size < budget.maxViews &&
            usedPreparedBytes() + MIN_VIEW_BYTES <= budget.maxBytes
        val worstPreparedTier = if (hasRoom) Int.MAX_VALUE else {
            owner.viewCache.preparedViews
                .filter { it != owner.currentViewIndex }
                .maxOfOrNull { plan.tierByIndex[it] ?: Int.MAX_VALUE } ?: 0
        }
        if (!hasRoom && worstPreparedTier == 0) {
            if (timing != null) timing("plan", owner.currentViewIndex, System.nanoTime() - t0)
            return
        }

        var evaluated = false
        var picked: Candidate? = null
        var waited = waitingForStates
        var i = startCursor
        while (i < plan.order.size) {
            val c = plan.order[i]
            i++
            if (!hasRoom && c.tier >= worstPreparedTier) break
            if (c.index in owner.viewCache) continue
            val wasCached = c.index in plan.staticEligible
            val ok = isStaticallyEligible(plan, cfg, c.index)
            if (!wasCached) evaluated = true
            val viewCfg = if (ok) cfg.views.getOrNull(c.index) else null
            val held = ok && viewCfg != null && owner.scheduler.wouldHoldForStates(c.index, viewCfg)
            if (held) (waited ?: ArrayList<Int>().also { waited = it }).add(c.index)
            if (!ok || viewCfg == null || held) {
                if (evaluated && i < plan.order.size) {
                    if (timing != null) timing("plan", owner.currentViewIndex, System.nanoTime() - t0)
                    val nextCursor = i
                    val carried = waited
                    postStep { scanNextCandidate(cfg, plan, nextCursor, waitingForStates = carried) }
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
            if (!waited.isNullOrEmpty()) watchMissingStates(cfg, waited)
            return
        }
        pendingBuildIndex = target.index
        postStep { runPendingBuild(cfg, plan, target) }
    }

    /** Wakes preparation once any view skipped for missing states becomes ready, without polling at rest. */
    private fun watchMissingStates(cfg: DashboardConfig, indices: List<Int>) {
        stateWaitCancel?.invoke()
        stateWaitCancel = null
        val store = owner.store
        val missing = LinkedHashSet<String>()
        var needsAll = false
        for (idx in indices) {
            val v = cfg.views.getOrNull(idx) ?: continue
            if (CardRouter.followsAllEntities(v)) needsAll = true
            for (id in CardRouter.referencedEntities(v)) if (store[id] == null && !store.isMissing(id)) missing += id
        }
        // A state can arrive between slices of the scan. Run the readiness check even with no IDs left to watch.
        val queued = AtomicBoolean(false)
        lateinit var cancel: () -> Unit
        val check = Runnable {
            queued.set(false)
            if (stateWaitCancel !== cancel || owner.dashboard !== cfg) return@Runnable
            if (indices.none { idx -> cfg.views.getOrNull(idx)?.let { !owner.scheduler.wouldHoldForStates(idx, it) } == true }) return@Runnable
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
    private fun runPendingBuild(cfg: DashboardConfig, plan: PlanCache, target: Candidate) {
        if (pendingBuildIndex != target.index) return
        pendingBuildIndex = -1
        if (!canScheduleNow()) return
        if (owner.dashboard !== cfg || planCache !== plan || target.index in owner.viewCache) return
        if (isTemporarilyBlocked()) {
            scheduleLater(IDLE_DELAY_MS)
            return
        }
        val budget = currentBudget()
        if (budget.maxViews <= 0 || budget.maxBytes < MIN_VIEW_BYTES) return
        refreshPreparedBytes()
        if (!ensureRoomFor(target, plan.tierByIndex, budget) || waitForDrops()) return

        val viewCfg = cfg.views.getOrNull(target.index) ?: return
        val theme = owner.resolveViewTheme(viewCfg)
        val timing = onTiming
        val buildT0 = if (timing != null) System.nanoTime() else 0L
        if (owner.viewCache.preparedViews.isEmpty()) preparedUserId = plan.userId
        val built = owner.buildView(target.index, viewCfg, theme, sliceAll = true) ?: return
        if (timing != null) timing("buildView", target.index, System.nanoTime() - buildT0)
        owner.viewCache.preparedBytes[target.index] = estimateTreeBytes(target.index)
        val unfinished = owner.viewCache.unfinished[target.index]
        if (unfinished != null) {
            owner.scheduler.startOffscreenSliced(target.index, viewCfg, unfinished, firstSliceFrom = built.clockAtStart, deferFirstSlice = true)
        } else {
            onPreparedFinished(target.index)
        }
    }

    private fun refreshPreparedBytes() {
        for (idx in owner.viewCache.preparedViews) {
            if (idx !in owner.viewCache.preparedBytes) owner.viewCache.preparedBytes[idx] = estimateTreeBytes(idx)
        }
    }

    private fun usedPreparedBytes(): Long =
        owner.viewCache.preparedViews.sumOf { owner.viewCache.preparedBytes[it] ?: MIN_VIEW_BYTES }

    /**
     * Ensures room under [budget] for [next]. Only unshown prepared views of a strictly lower priority tier are ever
     * evicted; visited views are never touched.
     */
    private fun ensureRoomFor(next: Candidate, tierByIndex: Map<Int, Int>, budget: Budget): Boolean {
        while (owner.viewCache.preparedViews.size >= budget.maxViews || usedPreparedBytes() + MIN_VIEW_BYTES > budget.maxBytes) {
            val victim = owner.viewCache.preparedViews
                .filter { it != owner.currentViewIndex && it != next.index }
                .map { idx -> idx to (tierByIndex[idx] ?: Int.MAX_VALUE) }
                .filter { (_, tier) -> tier > next.tier }
                .maxByOrNull { (_, tier) -> tier }
                ?.first ?: return false
            owner.keptViews.drop(victim)
        }
        return true
    }

    internal fun rankedCandidates(cfg: DashboardConfig): List<Candidate> {
        val plan = cachedPlan(cfg)
        return plan.order.filter { c ->
            val pausedPrepared = c.index in owner.viewCache.preparedViews && c.index in owner.viewCache.unfinished
            if (c.index in owner.viewCache && !pausedPrepared) return@filter false
            if (!isStaticallyEligible(plan, cfg, c.index)) return@filter false
            val viewCfg = cfg.views.getOrNull(c.index) ?: return@filter false
            !owner.scheduler.wouldHoldForStates(c.index, viewCfg)
        }
    }

    private fun matches(cache: PlanCache, cfg: DashboardConfig): Boolean =
        cache.dashboard === cfg &&
            cache.currentIndex == owner.currentViewIndex &&
            cache.resources === owner.resourcesList &&
            cache.userId == owner.currentUserId() &&
            cache.dark == owner.darkMode &&
            cache.userTheme == owner.userThemeName &&
            cache.themeCatalog === owner.themeCatalog &&
            cache.hasWebFallback == (owner.onWebView != null) &&
            cache.openVersion == openVersion

    private fun cachedPlan(cfg: DashboardConfig): PlanCache {
        planCache?.takeIf { matches(it, cfg) }?.let { return it }
        planBuilds++
        val order = priorityOrder(cfg)
        val tierByIndex = HashMap<Int, Int>(order.size)
        for (c in order) tierByIndex[c.index] = c.tier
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
            order = order,
            tierByIndex = tierByIndex,
        ).also { planCache = it }
    }

    /** Ranks every view on [cfg] except [VitroView.currentViewIndex] by priority tier, including already-cached views. */
    private fun priorityOrder(cfg: DashboardConfig): List<Candidate> {
        val out = ArrayList<Candidate>()
        val seen = HashSet<Int>()
        seen += owner.currentViewIndex
        val shown = cfg.views.getOrNull(owner.currentViewIndex)

        // Tier 0: direct navigate targets from the shown view (most opened first, then reading order).
        if (shown != null) {
            val linked = linkedViewIndices(cfg, shown)
                .filter { it !in seen }
                .sortedByDescending { openCount(cfg, it) }
            for (idx in linked) {
                if (seen.add(idx)) out += Candidate(idx, tier = 0)
            }
        }

        // Tier 1: neighbor visible tabs next to the current view (+1, -1, +2, -2, ...).
        val count = cfg.views.size
        for (dist in 1 until count) {
            for (idx in intArrayOf(owner.currentViewIndex + dist, owner.currentViewIndex - dist)) {
                if (idx !in 0 until count || idx in seen) continue
                val viewCfg = cfg.views[idx]
                if (!viewCfg.subview) {
                    seen += idx
                    out += Candidate(idx, tier = 1)
                }
            }
        }

        // Tier 2: any remaining views on this dashboard (most opened first, then config order).
        val rest = (0 until count)
            .filter { it !in seen }
            .sortedByDescending { openCount(cfg, it) }
        for (idx in rest) {
            if (seen.add(idx)) out += Candidate(idx, tier = 2)
        }
        return out
    }

    private fun openCount(cfg: DashboardConfig, index: Int): Int {
        val view = cfg.views.getOrNull(index) ?: return 0
        return openCounts[owner.viewCache.viewKey(view)] ?: 0
    }

    private fun isStaticallyEligible(plan: PlanCache, cfg: DashboardConfig, index: Int): Boolean =
        plan.staticEligible.getOrPut(index) { computeStaticEligible(cfg, index) }

    private fun computeStaticEligible(cfg: DashboardConfig, index: Int): Boolean {
        if (index == owner.currentViewIndex) return false
        val viewCfg = cfg.views.getOrNull(index) ?: return false
        if (viewCfg.type == "panel" || viewCfg.layoutCardType != null) return false
        if (!viewCfg.visibleTo(owner.currentUserId())) return false
        if (owner.onWebView != null && owner.fallbackDecision(viewCfg, icons = true) != null) return false
        if (hasWebCards(viewCfg)) return false
        return true
    }

    private fun hasWebCards(viewCfg: ViewConfig): Boolean {
        val verdict = owner.islands.scriptVerdict(viewCfg, owner.resourcesList)
        return verdict.islands > 0 || owner.bubbleWebCards(viewCfg, verdict.bubbles).isNotEmpty()
    }

    private fun linkedViewIndices(cfg: DashboardConfig, shown: ViewConfig): List<Int> {
        val rawPaths = LinkedHashSet<String>()
        fun walk(node: Any?) {
            when (node) {
                is JSONObject -> {
                    val action = node.text("action")
                    if (action == "navigate") {
                        node.text("navigation_path")?.takeIf { it.isNotBlank() }?.let { rawPaths += it }
                    } else if (node.text("type") == "area") {
                        val tap = node.optJSONObject("tap_action")?.text("action")
                        if (tap.isNullOrEmpty() || tap == "navigate") {
                            node.text("navigation_path")?.takeIf { it.isNotBlank() }?.let { rawPaths += it }
                        }
                    }
                    val keys = node.keys()
                    while (keys.hasNext()) walk(node.opt(keys.next()))
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) walk(node.opt(i))
                }
            }
        }
        shown.header.card?.let { walk(it.raw) }
        shown.badges.forEach { walk(it.raw) }
        CardRouter.viewRoots(shown).forEach { walk(it.card.raw) }
        shown.footer.card?.let { walk(it.raw) }
        if (shown.subview) shown.backPath?.takeIf { it.isNotBlank() }?.let { rawPaths += it }

        val pageUrl = owner.session?.pageUrl?.invoke()
        val result = LinkedHashSet<Int>()
        for (raw in rawPaths) {
            val resolved = navigationPath(raw, pageUrl) ?: continue
            if ('#' in resolved || '?' in resolved) continue
            val idx = sameDashboardViewIndex(cfg, resolved, pageUrl) ?: continue
            result += idx
        }
        return result.toList()
    }

    private fun sameDashboardViewIndex(cfg: DashboardConfig, resolved: String, pageUrl: String?): Int? {
        val origin = owner.haOrigin() ?: owner.session?.haBase ?: return null
        val targetUrl = cardActionUrl(origin, resolved) ?: return null
        if (!LovelaceParser.isDashboardUrl(targetUrl)) return null
        if (HomeDashboardStrategy.webOnly(targetUrl, owner.session?.haConfig?.invoke())) return null
        val (targetDash, targetViewPath) = LovelaceParser.parseRoute(targetUrl)
        val currentDash = if (owner.dashboardRoot() != null) owner.drawnDashboard()
        else pageUrl?.let { LovelaceParser.parseRoute(it).first } ?: owner.drawnDashboard()
        if (targetDash != currentDash) return null
        val userId = owner.currentUserId()
        val index = cfg.viewIndex(targetViewPath, userId)
        val viewCfg = cfg.views.getOrNull(index) ?: return null
        if (!viewCfg.visibleTo(userId)) return null
        return index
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

        /** Short yield between finishing one prepared view and starting the next. */
        const val NEXT_VIEW_DELAY_MS = 100L

        /** Pause after [onLowMemory] before idle preparation may start again. */
        const val LOW_MEMORY_COOLDOWN_MS = 30 * 60_000L

        const val DEFAULT_MAX_VIEWS = 4
        const val DEFAULT_CAP_BYTES = 90L shl 20
        const val MID_RAM_BYTES = 2_200L shl 20
        const val MID_RAM_MAX_VIEWS = 3
        const val MID_RAM_CAP_BYTES = 64L shl 20
        const val LOW_RAM_BYTES = 1_200L shl 20
        const val LOW_RAM_MAX_VIEWS = 2
        const val LOW_RAM_CAP_BYTES = 32L shl 20

        const val MIN_VIEW_BYTES = 4L shl 20
        private const val BASE_TREE_BYTES = 2L shl 20
        private const val PER_VIEW_BYTES = 4L shl 10
        private const val PER_CARD_BYTES = 64L shl 10
    }
}
