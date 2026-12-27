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
import dev.glassworks.engine.vitro.compat.CompatChecker
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.navigationPath
import dev.glassworks.engine.vitro.panels.nativePanel
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import org.json.JSONArray
import org.json.JSONObject

/**
 * Prepares eligible unbuilt views of the current dashboard off-screen once the shown view is finished and the panel
 * has been idle for [IDLE_DELAY_MS]. Each off-screen build runs in small slices ([BuildScheduler.OFFSCREEN_SLICE_BUDGET_MS]),
 * pauses immediately on any touch, scroll, key, or navigation, and never starts while the screen is off, the
 * screensaver is covering the dashboard, a sheet or dialog is open, or memory is tight.
 *
 * Views with web islands or iframes are excluded until web-card page creation can be deferred cleanly; native views
 * are ordered by direct navigate links from the shown view (most-opened first, then reading order), neighbor tabs,
 * and remaining views. Prepared views live in [ViewCache.preparedViews], never evict visited views, drop first under
 * memory pressure (starting a [LOW_MEMORY_COOLDOWN_MS] pause), and schedule zero callbacks once the budget is full.
 * Main thread only.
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
        val staticEligible: Set<Int>,
    )

    /** Device memory source; tests replace it to exercise headroom and low-memory paths deterministically. */
    internal var memoryInfo: () -> MemorySnapshot = ::readMemoryInfo

    /** Monotonic clock for low-memory cooldown; tests replace it. */
    internal var clock: () -> Long = SystemClock::uptimeMillis

    /** Optional timing hook `(phase, viewIndex, durationNs)` used by emulator/panel probes; null in production. */
    internal var onTiming: ((String, Int, Long) -> Unit)? = null

    /** How many times [onIdleTick] has fired (tests: zero after preparation finishes). */
    internal var ticksRun: Int = 0
        private set

    /** How many times the ranked/eligible plan was recomputed (tests: cached across touches). */
    internal var planBuilds: Int = 0
        private set

    private val tick = Runnable { onIdleTick() }
    private var scheduled = false
    private var activeTouch = false
    private var cooldownUntil = 0L
    private val openCounts = HashMap<String, Int>()
    private var openVersion = 0
    private var planCache: PlanCache? = null

    /** Whether an idle check is currently queued on the main handler (tests). */
    internal val isScheduled: Boolean get() = scheduled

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
        if (!canScheduleNow()) {
            pauseOffscreen()
            cancelTick()
        } else {
            scheduleLater(IDLE_DELAY_MS)
        }
    }

    /** An off-screen prepared view finished all of its slices. */
    fun onPreparedFinished(index: Int) {
        val timing = onTiming
        val t0 = if (timing != null) System.nanoTime() else 0L
        preLayoutPrepared(index)
        if (timing != null) timing("preLayout", index, System.nanoTime() - t0)
        owner.viewCache.preparedBytes[index] = estimateTreeBytes(index)
        if (canScheduleNow()) scheduleLater(NEXT_VIEW_DELAY_MS)
    }

    /**
     * Measures, lays out, and runs [ViewportCull] once on a finished off-screen prepared view while it stays `GONE`.
     * Without this, revealing a heavy prepared view measures, lays out, and draws every card in the entire tree on
     * its first visible frame instead of only the visible band.
     */
    private fun preLayoutPrepared(index: Int) {
        if (index !in owner.viewCache.preparedViews) return
        val root = owner.viewCache[index] ?: return
        val w = owner.contentHost.width
        val h = owner.contentHost.height
        if (w <= 0 || h <= 0) return
        root.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, w, h)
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
        val scroll = root as? ViewportCull.Scroller ?: (root as? SubviewFrame)?.scroll as? ViewportCull.Scroller
        scroll?.cull?.update()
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

    /** New server or dashboard: drop per-dashboard open frequency counts while keeping any memory cooldown. */
    fun reset() {
        stop()
        openCounts.clear()
        openVersion++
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
    }

    private fun pauseOffscreen() {
        if (owner.scheduler.building?.foreground == false) owner.scheduler.pauseBuild()
    }

    private fun scheduleLater(delayMs: Long) {
        cancelTick()
        if (!canScheduleNow()) return
        val cfg = owner.dashboard ?: return
        val cached = planCache?.takeIf { matches(it, cfg) }
        if (cached != null && allStaticViewsBuilt(cached)) return
        scheduled = true
        owner.mainHandler.postDelayed(tick, delayMs)
    }

    private fun allStaticViewsBuilt(plan: PlanCache): Boolean =
        plan.staticEligible.all { idx ->
            idx in owner.viewCache && idx !in owner.viewCache.unfinished && idx !in owner.viewCache.staleViews
        }

    private fun canScheduleNow(): Boolean {
        val cfg = owner.dashboard ?: return false
        if (cfg.views.size <= 1) return false
        if (owner.session == null || !owner.resourcesKnown) return false
        if (!owner.isAttachedToWindow || !owner.dashboardShown || !owner.activityShown) return false
        if (owner.cover.covered || owner.cover.dark) return false
        if (owner.webViewIndex != null || owner.sheetOpen || owner.nativePanel != null || owner.sidebar.open) return false
        if (activeTouch || owner.session?.stateDraws?.fingerOn == true) return false
        if (owner.scheduler.resourceHold != null || owner.scheduler.isHoldingForStates) return false
        if (owner.scheduler.building != null) return false
        if (clock() < cooldownUntil) return false
        return true
    }

    private fun canPrepareNow(): Boolean {
        if (!canScheduleNow()) return false
        if (OpenDialogs.any(owner) || OpenWindows.holdsCards(owner)) return false
        if (owner.typedWithin(IDLE_DELAY_MS)) return false
        // Only prepare once the currently shown view has finished building.
        if (owner.currentViewIndex !in owner.viewCache || owner.currentViewIndex in owner.viewCache.unfinished) return false
        return true
    }

    private fun onIdleTick() {
        scheduled = false
        ticksRun++
        if (!canPrepareNow()) return
        val cfg = owner.dashboard ?: return
        val budget = currentBudget()
        if (budget.maxViews <= 0 || budget.maxBytes < MIN_VIEW_BYTES) return

        val timing = onTiming
        val planT0 = if (timing != null) System.nanoTime() else 0L
        val plan = cachedPlan(cfg)
        val ranked = plan.order.filter { it.index in plan.staticEligible && isDynamicallyEligible(cfg, it.index) }
        if (timing != null) timing("plan", owner.currentViewIndex, System.nanoTime() - planT0)
        if (ranked.isEmpty()) return

        // Resume any already-started unfinished prepared view in priority order before starting another.
        val resume = ranked.firstOrNull { it.index in owner.viewCache.preparedViews && it.index in owner.viewCache.unfinished }
        if (resume != null) {
            val viewCfg = cfg.views.getOrNull(resume.index) ?: return
            val unfinished = owner.viewCache.unfinished[resume.index] ?: return
            owner.scheduler.startOffscreenSliced(resume.index, viewCfg, unfinished, firstSliceFrom = null)
            return
        }

        val next = ranked.firstOrNull { it.index !in owner.viewCache || it.index in owner.viewCache.staleViews } ?: return
        refreshPreparedBytes()
        if (!ensureRoomFor(next, plan.order, budget)) return

        val viewCfg = cfg.views.getOrNull(next.index) ?: return
        val theme = owner.resolveViewTheme(viewCfg)
        val buildT0 = if (timing != null) System.nanoTime() else 0L
        val built = owner.buildView(next.index, viewCfg, theme, sliceAll = true) ?: return
        if (timing != null) timing("buildView", next.index, System.nanoTime() - buildT0)
        owner.viewCache.preparedBytes[next.index] = estimateTreeBytes(next.index)
        val unfinished = owner.viewCache.unfinished[next.index]
        if (unfinished != null) {
            owner.scheduler.startOffscreenSliced(next.index, viewCfg, unfinished, firstSliceFrom = built.clockAtStart)
        } else {
            onPreparedFinished(next.index)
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
    private fun ensureRoomFor(next: Candidate, ranked: List<Candidate>, budget: Budget): Boolean {
        val rankByIndex = ranked.associate { it.index to it.tier }
        while (owner.viewCache.preparedViews.size >= budget.maxViews || usedPreparedBytes() + MIN_VIEW_BYTES > budget.maxBytes) {
            val victim = owner.viewCache.preparedViews
                .filter { it != owner.currentViewIndex && it != next.index }
                .map { idx -> idx to (rankByIndex[idx] ?: Int.MAX_VALUE) }
                .filter { (_, tier) -> tier > next.tier }
                .maxByOrNull { (_, tier) -> tier }
                ?.first ?: return false
            owner.keptViews.drop(victim)
        }
        return true
    }

    internal fun rankedCandidates(cfg: DashboardConfig): List<Candidate> {
        val plan = cachedPlan(cfg)
        return plan.order.filter { it.index in plan.staticEligible && isDynamicallyEligible(cfg, it.index) }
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
        val eligible = HashSet<Int>(order.size)
        for (c in order) {
            if (isStaticallyEligible(cfg, c.index)) eligible += c.index
        }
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
            staticEligible = eligible,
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

    private fun isStaticallyEligible(cfg: DashboardConfig, index: Int): Boolean {
        if (index == owner.currentViewIndex) return false
        val viewCfg = cfg.views.getOrNull(index) ?: return false
        if (!viewCfg.visibleTo(owner.currentUserId())) return false
        if (owner.onWebView != null && owner.fallbackDecision(viewCfg, icons = true) != null) return false
        if (hasWebCards(viewCfg)) return false
        return true
    }

    private fun isDynamicallyEligible(cfg: DashboardConfig, index: Int): Boolean {
        val viewCfg = cfg.views.getOrNull(index) ?: return false
        val cached = owner.viewCache[index] != null && index !in owner.viewCache.staleViews
        val pausedPrepared = cached && index in owner.viewCache.preparedViews && index in owner.viewCache.unfinished
        if (cached && !pausedPrepared) return false
        if (owner.scheduler.wouldHoldForStates(index, viewCfg)) return false
        return true
    }

    private fun hasWebCards(viewCfg: ViewConfig): Boolean {
        val verdict = owner.islands.scriptVerdict(viewCfg, owner.resourcesList)
        if (verdict.islands > 0 || owner.bubbleWebCards(viewCfg, verdict.bubbles).isNotEmpty()) return true
        return CompatChecker.islands(viewCfg, verdict.scripts, iframes = true).isNotEmpty()
    }

    private fun linkedViewIndices(cfg: DashboardConfig, shown: ViewConfig): List<Int> {
        val rawPaths = LinkedHashSet<String>()
        fun walk(node: Any?) {
            when (node) {
                is JSONObject -> {
                    val action = node.optString("action")
                    if (action == "navigate") {
                        (node.opt("navigation_path") as? String)?.takeIf { it.isNotBlank() }?.let { rawPaths += it }
                    } else if (node.optString("type") == "area") {
                        val tap = node.optJSONObject("tap_action")?.optString("action")
                        if (tap.isNullOrEmpty() || tap == "navigate") {
                            (node.opt("navigation_path") as? String)?.takeIf { it.isNotBlank() }?.let { rawPaths += it }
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
