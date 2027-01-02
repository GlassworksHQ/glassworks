/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.ComponentCallbacks2
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.Page
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.engine.vitro.fonts.WebFonts
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.OpenDialogs
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.VitroMetrics
import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildView
import dev.glassworks.engine.vitro.ui.linkedViewIndices
import dev.glassworks.engine.vitro.ui.needsParts
import dev.glassworks.engine.vitro.ui.renderView
import dev.glassworks.engine.vitro.ui.resolveViewTheme
import dev.glassworks.engine.vitro.ui.sheetOpen
import dev.glassworks.engine.vitro.ui.typedWithin
import dev.glassworks.testing.RepoFiles
import dev.glassworks.web.HaPageData
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class IdleViewPreparerTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun makeVitro(
        store: EntityStore,
        pageUrl: () -> String? = { "${FakeHaServer.BASE}/lovelace/home" },
        userId: () -> String? = { "alice" },
        haUser: () -> JSONObject = { JSONObject().put("id", "alice").put("name", "Alice").put("is_admin", true) },
        haConfig: () -> JSONObject = { JSONObject() },
        memory: () -> IdleViewPreparer.MemorySnapshot = {
            IdleViewPreparer.MemorySnapshot(
                availMem = 2_048L shl 20,
                threshold = 256L shl 20,
                totalMem = 4_096L shl 20,
                lowMemory = false,
            )
        },
        fetchHistory: (List<String>, Int, (Map<String, List<HistoryPoint>>) -> Unit) -> Unit = { _, _, done -> done(emptyMap()) },
        callWs: (JSONObject, (Boolean, Any?, JSONObject?) -> Unit) -> Unit = { _, done -> done(false, null, null) },
        subscribeWs: (JSONObject, (JSONObject) -> Unit, (JSONObject?) -> Unit) -> () -> Unit = { _, _, _ -> {} },
        islandServer: VitroIslandServer? = null,
        openIslandPage: ((String) -> Page?)? = null,
        watchEntity: (String) -> Unit = {},
    ): VitroView {
        val vv = VitroView(activity, store, Color.BLACK)
        vv.currentUserId = userId
        vv.haOrigin = { FakeHaServer.BASE }
        vv.resourcesList = emptyList()
        vv.idlePreparer.memoryInfo = memory
        vv.session = VitroSession(
            haBase = FakeHaServer.BASE,
            store = store,
            accessToken = { FakeHaServer.TOKEN },
            knownUserId = userId,
            haUser = haUser,
            haConfig = haConfig,
            pageUrl = pageUrl,
            callService = { _, _, _, _ -> },
            callWs = callWs,
            navigate = { path -> vv.navigateToView(path.substringAfterLast('/')) },
            openMoreInfo = {},
            fetchHistory = fetchHistory,
            subscribeTemplate = { _, _ -> {} },
            subscribeWs = subscribeWs,
            islandServer = islandServer,
            openIslandPage = openIslandPage,
            watchEntity = watchEntity,
        )
        activity.setContentView(vv, FrameLayout.LayoutParams(1024, 600))
        vv.measure(
            View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
        )
        vv.layout(0, 0, 1024, 600)
        return vv
    }

    private fun navButton(name: String, path: String): JSONObject =
        JSONObject()
            .put("type", "button")
            .put("name", name)
            .put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", path))

    private fun markdownCard(title: String): JSONObject =
        JSONObject().put("type", "markdown").put("title", title).put("content", "Body for $title")

    private fun masonryView(path: String, title: String, cards: List<JSONObject>, extra: JSONObject.() -> Unit = {}): JSONObject {
        val arr = JSONArray()
        cards.forEach { arr.put(it) }
        return JSONObject().put("path", path).put("title", title).put("type", "masonry").put("cards", arr).apply(extra)
    }

    private fun dashboard(views: List<JSONObject>) = LovelaceParser.parseDashboard(
        JSONObject().put("views", JSONArray().apply { views.forEach { put(it) } }),
    )

    private fun collectTexts(v: View, out: MutableList<String> = ArrayList()): List<String> {
        if (v is TextView && v.text != null) out += v.text.toString()
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) collectTexts(v.getChildAt(i), out)
        }
        return out
    }

    private fun findFirstEditText(v: View): EditText? {
        if (v is EditText) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) findFirstEditText(v.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun findScrollView(v: View): ScrollView? {
        if (v is ScrollView) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) findScrollView(v.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun idleMs(ms: Long) {
        ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
    }

    // ---- 1. Idle timing, immediate pause on input, resume & promotion ----

    private fun waitingForOtherViews(): VitroView {
        val vv = makeVitro(EntityStore())
        vv.scheduler.setAwaitingOtherViewsStates(true)
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Rooms", "/lovelace/rooms"))),
            masonryView("rooms", "Rooms", listOf(markdownCard("Kitchen"))),
        )), null)
        return vv
    }

    @Test fun warmingWaitsForTheOtherViewsSnapshotEvenWhenNoCardWouldWait() {
        val vv = waitingForOtherViews()
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertFalse(vv.idlePreparer.isScheduled)
        assertFalse(vv.idlePreparer.mayContinueOffscreen())
        assertNull(vv.viewCache[1])
    }

    @Test fun theOtherViewsSnapshotStartsWarmingWithoutAnotherTap() {
        val vv = waitingForOtherViews()
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        vv.scheduler.setAwaitingOtherViewsStates(false)
        idleMs(1)
        assertTrue(vv.idlePreparer.isScheduled)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertTrue(1 in vv.viewCache.preparedViews)
        assertFalse(1 in vv.viewCache.unfinished)
    }

    @Test fun deferredRebuildDiscardsPreparedViewsAndBlocksNewPreparation() {
        val vv = makeVitro(EntityStore())
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Rooms", "/lovelace/rooms"))),
            masonryView("rooms", "Rooms", listOf(markdownCard("Kitchen"))),
        )), null)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertTrue(1 in vv.viewCache.preparedViews)
        val frames = ArrayDeque<android.view.Choreographer.FrameCallback>()
        vv.scheduler.postFrame = { frames.addLast(it) }
        vv.scheduler.deferRebuild(replace = false) { vv.idlePreparer.onScreenStateChanged() }
        assertNull(vv.viewCache[1])
        assertFalse(vv.currentViewBuilt)
        vv.idlePreparer.onScreenStateChanged()
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertTrue(vv.scheduler.hasDeferredRebuild)
        assertNull(vv.viewCache[1])
        repeat(2) { frames.removeFirst().doFrame(0) }
        assertFalse(vv.scheduler.hasDeferredRebuild)
        assertTrue(vv.currentViewBuilt)
    }

    @Test fun waitsTwoSecondsBeforePreparingAndDoesNotAffectCurrentView() {
        val store = EntityStore()
        val vv = makeVitro(store)
        val metrics = ArrayList<VitroMetrics>()
        val selected = ArrayList<String>()
        val themes = ArrayList<String>()
        vv.onMetrics = { metrics += it }
        vv.onViewSelected = { selected += (it.path ?: it.title) }
        vv.onThemeResolved = { themes += it.name }

        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Rooms", "/lovelace/rooms"))),
                masonryView("rooms", "Rooms", listOf(markdownCard("Kitchen"))),
            ),
        )
        vv.setDashboard(dash, null)
        idleMs(50)
        assertEquals(1, metrics.size)
        assertEquals(listOf("home"), selected)
        assertEquals(1, themes.size)
        val initialFont = VitroFonts.family
        assertNull(vv.viewCache[1])

        // Still nothing before IDLE_DELAY_MS (2,000 ms).
        idleMs(IdleViewPreparer.IDLE_DELAY_MS - 100)
        assertNull(vv.viewCache[1])

        // Once 2 s elapses, view 1 is prepared and pre-laid-out off-screen without touching history/selection/metrics/font/theme.
        idleMs(200)
        assertNotNull(vv.viewCache[1])
        assertTrue(1 in vv.viewCache.preparedViews)
        assertEquals(View.GONE, vv.viewCache[1]?.visibility)
        assertTrue("Prepared view must be pre-measured/laid out while GONE", (vv.viewCache[1]?.width ?: 0) > 0)
        assertEquals(0, vv.currentViewIndex)
        assertTrue(vv.viewBackStack.isEmpty())
        assertEquals(1, metrics.size)
        assertEquals(listOf("home"), selected)
        assertEquals(1, themes.size)
        assertEquals(initialFont, VitroFonts.family)

        // Opening the prepared view shows it immediately and fires metrics/selection once.
        vv.navigateToView("rooms")
        idleMs(50)
        assertEquals(1, vv.currentViewIndex)
        assertFalse(1 in vv.viewCache.preparedViews)
        assertEquals(View.VISIBLE, vv.viewCache[1]?.visibility)
        assertEquals(2, metrics.size)
        assertTrue(metrics.last().cacheHit)
        assertEquals(listOf("home", "rooms"), selected)
        assertEquals(listOf(0), vv.viewBackStack.toList())
    }

    @Test fun touchAndScrollPauseOffscreenSlicesImmediatelyAndResumeAfterIdle() {
        val store = EntityStore()
        val vv = makeVitro(store)
        var clock = 0L
        vv.scheduler.sliceClock = { clock += 5L; clock }
        val pendingSlices = ArrayDeque<Runnable>()
        vv.scheduler.postSlice = { task, _ ->
            pendingSlices.addLast(task)
            val cancel = { pendingSlices.remove(task); Unit }
            cancel
        }

        val cards = (1..20).map { markdownCard("Item $it") }
        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Heavy", "/lovelace/heavy")) + List(20) { markdownCard("Home $it") }),
                masonryView("heavy", "Heavy", cards),
            ),
        )
        vv.setDashboard(dash, null)
        while (pendingSlices.isNotEmpty()) pendingSlices.removeFirst().run()

        // After 2 s idle + frame-paced plan/scan/build/first-slice steps, view 1 is mid-slice with steps left.
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        while (pendingSlices.isNotEmpty() && (vv.viewCache[1] == null || vv.scheduler.building == null)) {
            pendingSlices.removeFirst().run()
        }
        assertNotNull(vv.viewCache[1])
        assertTrue(1 in vv.viewCache.preparedViews)
        assertTrue(1 in vv.viewCache.unfinished)
        assertNotNull(vv.scheduler.building)
        // Run one card slice so we're mid-build with remaining steps.
        if (pendingSlices.isNotEmpty()) pendingSlices.removeFirst().run()
        val stepsBeforeTouch = vv.viewCache.unfinished[1]!!.steps.size
        assertTrue("Expected unfinished steps during sliced prep", stepsBeforeTouch > 0)

        // Finger down immediately pauses off-screen slicing and cancels pending slice callbacks.
        val down = MotionEvent.obtain(100L, 100L, MotionEvent.ACTION_DOWN, 50f, 50f, 0)
        vv.dispatchTouchEvent(down)
        down.recycle()
        assertNull("Off-screen build must pause immediately on ACTION_DOWN", vv.scheduler.building)
        assertTrue("Pending slice callback must be cancelled on touch", pendingSlices.isEmpty())
        assertEquals(stepsBeforeTouch, vv.viewCache.unfinished[1]!!.steps.size)

        // While finger is down, advancing time does NOT resume preparation.
        idleMs(5_000)
        assertNull(vv.scheduler.building)
        assertEquals(stepsBeforeTouch, vv.viewCache.unfinished[1]!!.steps.size)

        // Finger up ALONE (without manual onUserActivity) schedules a fresh 2 s idle countdown and resumes.
        val up = MotionEvent.obtain(100L, 200L, MotionEvent.ACTION_UP, 50f, 50f, 0)
        vv.dispatchTouchEvent(up)
        up.recycle()
        assertFalse("fingerOn must clear before IdleViewPreparer schedules", vv.session?.stateDraws?.fingerOn == true)
        assertTrue("ACTION_UP alone must reschedule idle preparation", vv.idlePreparer.isScheduled)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS - 200)
        assertNull(vv.scheduler.building)

        // Once 2 s passes after ACTION_UP alone, the SAME unfinished view resumes and finishes all remaining cards.
        val sameRoot = vv.viewCache[1]
        idleMs(300)
        assertNotNull("Off-screen build must resume after ACTION_UP + 2 s idle", vv.scheduler.building)
        val scroll = checkNotNull(vv.currentScroll())
        scroll.scrollTo(0, 100)
        assertTrue(scroll.scrollY > 0)
        assertNull(vv.scheduler.building)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 200)
        assertNotNull(vv.scheduler.building)
        while (pendingSlices.isNotEmpty()) pendingSlices.removeFirst().run()
        assertSame(sameRoot, vv.viewCache[1])
        assertNull(vv.viewCache.unfinished[1])
        assertTrue(1 in vv.viewCache.preparedViews)
        assertTrue(collectTexts(vv.viewCache[1]!!).contains("Item 20"))
    }

    // ---- 2. Candidate ordering (links by frequency -> reading order -> neighbor tabs -> others) ----

    @Test fun preparesLinkedViewsThenNeighboringTabsThenTheRest() {
        val store = EntityStore()
        val vv = makeVitro(store)
        val dash = dashboard(
            listOf(
                masonryView(
                    "home",
                    "Home",
                    listOf(
                        navButton("Sub B", "/lovelace/sub-b"),
                        navButton("Sub A", "/lovelace/sub-a"),
                    ),
                ),
                masonryView("tab1", "Tab 1", listOf(markdownCard("Tab 1"))),
                masonryView("tab2", "Tab 2", listOf(markdownCard("Tab 2"))),
                masonryView("sub-a", "Sub A", listOf(markdownCard("Sub A"))) { put("subview", true) },
                masonryView("sub-b", "Sub B", listOf(markdownCard("Sub B"))) { put("subview", true) },
                masonryView("sub-c", "Sub C", listOf(markdownCard("Sub C"))) { put("subview", true) },
            ),
        )
        vv.setDashboard(dash, null)

        // The links in reading order, then the tabs beside this one, then the subview nothing here links to.
        assertEquals(listOf(4, 3, 1, 2, 5), vv.idlePreparer.rankedCandidates(dash))

        // Open Sub A (index 3) twice -> Sub A outranks Sub B on Home.
        vv.idlePreparer.onNavigate(3, inPlace = false)
        vv.idlePreparer.onNavigate(3, inPlace = false)
        assertEquals(listOf(3, 4, 1, 2, 5), vv.idlePreparer.rankedCandidates(dash))
    }

    // ---- 3. Memory budget, RAM tiers, low-memory priority & cooldown ----

    @Test fun respectsMemoryHeadroomAndDeviceRamCaps() {
        val store = EntityStore()
        var snap = IdleViewPreparer.MemorySnapshot(
            availMem = 2_048L shl 20,
            threshold = 256L shl 20,
            totalMem = 4_096L shl 20,
            lowMemory = false,
        )
        val vv = makeVitro(store, memory = { snap })
        val views = (0..6).map { i -> masonryView("v$i", "View $i", listOf(markdownCard("Card $i"), navButton("Next", "/lovelace/v${i + 1}"), navButton("More", "/lovelace/v${i + 2}"))) }
        vv.setDashboard(dashboard(views), null)

        val hi = vv.idlePreparer.currentBudget()
        assertEquals(6, hi.maxViews)
        assertEquals(90L shl 20, hi.maxBytes)

        snap = IdleViewPreparer.MemorySnapshot(512L shl 20, 64L shl 20, 1_024L shl 20, lowMemory = false)
        val lo = vv.idlePreparer.currentBudget()
        assertEquals(2, lo.maxViews)
        assertEquals(32L shl 20, lo.maxBytes)

        // The 2 GB class includes the S1 Plus.
        snap = IdleViewPreparer.MemorySnapshot(800L shl 20, 128L shl 20, 2_048L shl 20, lowMemory = false)
        val mid = vv.idlePreparer.currentBudget()
        assertEquals(6, mid.maxViews)
        assertEquals(64L shl 20, mid.maxBytes)

        // Tight headroom: quarter < MIN_VIEW_BYTES -> 0 views.
        snap = IdleViewPreparer.MemorySnapshot(72L shl 20, 64L shl 20, 2_048L shl 20, lowMemory = false)
        assertEquals(0, vv.idlePreparer.currentBudget().maxViews)

        // lowMemory flag -> 0 views.
        snap = IdleViewPreparer.MemorySnapshot(1_024L shl 20, 64L shl 20, 4_096L shl 20, lowMemory = true)
        assertEquals(0, vv.idlePreparer.currentBudget().maxViews)

        snap = IdleViewPreparer.MemorySnapshot(512L shl 20, 64L shl 20, 1_024L shl 20, lowMemory = false)
        vv.idlePreparer.onViewFinished(0)
        idleMs(5_000)
        assertEquals(setOf(1, 2), vv.viewCache.preparedViews)
        assertFalse("A full budget leaves nothing scheduled", vv.idlePreparer.isScheduled)

        // More memory: the next idle time adds views up to the new limit and keeps the ones waiting.
        val first = vv.viewCache.getValue(1)
        snap = IdleViewPreparer.MemorySnapshot(2_048L shl 20, 256L shl 20, 4_096L shl 20, lowMemory = false)
        vv.idlePreparer.onUserActivity()
        idleMs(6_000)
        assertEquals(setOf(1, 2, 3, 4, 5, 6), vv.viewCache.preparedViews)
        assertSame(first, vv.viewCache[1])

        // Less: the least likely views go first.
        snap = IdleViewPreparer.MemorySnapshot(512L shl 20, 64L shl 20, 1_024L shl 20, lowMemory = false)
        vv.idlePreparer.onNavigate(0, inPlace = false)
        vv.idlePreparer.onViewFinished(0)
        idleMs(6_000)
        assertEquals(setOf(1, 2), vv.viewCache.preparedViews)
        assertSame(first, vv.viewCache[1])
    }

    @Test fun lowMemoryDropsPreparedViewsFirstAndEnforcesCooldown() {
        val store = EntityStore()
        var nowMs = 1_000L
        val vv = makeVitro(store)
        vv.idlePreparer.clock = { nowMs }
        val views = (0..4).map { i -> masonryView("v$i", "View $i", listOf(markdownCard("Card $i"), navButton("Next", "/lovelace/v${i + 1}"), navButton("More", "/lovelace/v${i + 2}"))) }
        vv.setDashboard(dashboard(views), null)

        // Visit view 1 so view 1 is visited, then return to view 0.
        vv.navigateToView("v1")
        vv.navigateToView("v0")
        idleMs(5_000)
        assertTrue(2 in vv.viewCache.preparedViews)
        assertTrue(1 in vv.viewCache && 1 !in vv.viewCache.preparedViews)

        // Low memory triggers cooldown and drops prepared views before visited ones.
        vv.mainHandler.post {
            @Suppress("DEPRECATION")
            vv.keptViews.lowMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        }
        repeat(5) { ShadowLooper.idleMainLooper() }
        assertTrue("Prepared views must be dropped under low memory", vv.viewCache.preparedViews.isEmpty())
        assertEquals(0, vv.idlePreparer.currentBudget().maxViews)

        // Within 30-minute cooldown, idle does not prepare anything.
        nowMs += IdleViewPreparer.LOW_MEMORY_COOLDOWN_MS - 1_000L
        vv.idlePreparer.onViewFinished(0)
        idleMs(5_000)
        assertTrue(vv.viewCache.preparedViews.isEmpty())

        // After 30 minutes, preparation resumes.
        nowMs += 2_000L
        vv.idlePreparer.onViewFinished(0)
        idleMs(5_000)
        assertTrue(vv.viewCache.preparedViews.isNotEmpty())
    }

    @Test fun evictsUnlinkedPreparedViewNeverVisitedToPrepareDirectLink() {
        val store = EntityStore()
        // Cap at 1 prepared view via headroom (quarter = 6 MiB, fits 1 view of >= 4 MiB).
        val vv = makeVitro(
            store,
            memory = { IdleViewPreparer.MemorySnapshot(88L shl 20, 64L shl 20, 4_096L shl 20, lowMemory = false) },
        )
        val dash = dashboard(
            listOf(
                masonryView("v0", "V0", listOf(navButton("Open v1", "/lovelace/v1"), markdownCard("V0"))),
                masonryView("v1", "V1", listOf(markdownCard("V1"))),
                masonryView("v2", "V2", listOf(navButton("Go V4", "/lovelace/v4"))),
                masonryView("v3", "V3", listOf(markdownCard("V3"))),
                masonryView("v4", "V4", listOf(markdownCard("V4"))) { put("subview", true) },
            ),
        )
        vv.setDashboard(dash, null)
        // On v0, idle prepares linked tab v1 (filling the 1-view prepared cap).
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertEquals(setOf(1), vv.viewCache.preparedViews)

        val old = checkNotNull(vv.viewCache[1])
        vv.idlePreparer.onTiming = { phase, index, _ ->
            if (phase == "buildView" && index == 4) assertFalse("the old tree must leave first", old.isAttachedToWindow)
        }
        // Navigate to v2 (which directly links to subview v4). v0 is visited; v1 is still an unshown prepared view.
        vv.navigateToView("v2")
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertTrue("Direct link v4 must be prepared", 4 in vv.viewCache.preparedViews)
        assertFalse("Unlinked v1 must make room for the new link", 1 in vv.viewCache)
        assertTrue("Visited v0 must never be evicted for a prepared view", 0 in vv.viewCache && 0 !in vv.viewCache.preparedViews)
    }

    // ---- 4. Screen/cover/sheet gating & exclusions ----

    @Test fun doesNotPrepareWhenScreenOffCoveredFallbackOrSheetOpen() {
        val store = EntityStore()
        val vv = makeVitro(store)
        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Sub", "/lovelace/sub"))),
                masonryView("sub", "Sub", listOf(markdownCard("Sub"))),
            ),
        )
        vv.setDashboard(dash, null)

        // Screen off / activity behind.
        vv.activityShown = false
        idleMs(5_000)
        assertNull(vv.viewCache[1])

        // Screensaver covering dashboard.
        vv.activityShown = true
        vv.cover.set(true)
        idleMs(5_000)
        assertNull(vv.viewCache[1])

        // Fallback shown (dashboardShown = false).
        vv.cover.set(false)
        vv.dashboardShown = false
        idleMs(5_000)
        assertNull(vv.viewCache[1])

        store.putLocal(EntityState("light.sheet", "on", emptyMap()))
        vv.dashboardShown = true
        vv.openMoreInfo("light.sheet")
        assertTrue(vv.sheetOpen)
        idleMs(5_000)
        assertNull(vv.viewCache[1])
        vv.closeMoreInfo()
        idleMs(500)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 200)
        assertNotNull(vv.viewCache[1])
        assertTrue(1 in vv.viewCache.preparedViews)
    }

    @Test fun excludesHiddenViewsWebCardsFallbackHashesQueriesOtherDashboardsAndMissingStates() {
        val store = EntityStore()
        store.putLocal(EntityState("light.ready", "on", emptyMap()))
        val vv = makeVitro(store)
        vv.holdFirstBuildForStatesMs = 5_000L
        vv.onWebView = { _, _ -> }

        val dash = dashboard(
            listOf(
                masonryView(
                    "home",
                    "Home",
                    listOf(
                        navButton("OtherDash", "/other-dash/foreign"),
                        navButton("Query", "/lovelace/query?tab=1"),
                        navButton("Hash", "/lovelace/hash#popup"),
                        navButton("Hidden", "/lovelace/hidden"),
                        navButton("Web", "/lovelace/web"),
                        navButton("Iframe", "/lovelace/frame"),
                        navButton("Missing", "/lovelace/missing"),
                        navButton("Fallback", "/lovelace/fallback"),
                        navButton("Good", "/lovelace/good"),
                    ),
                ),
                masonryView("hidden", "Hidden", listOf(markdownCard("Secret"))) {
                    put("visible", JSONArray().put(JSONObject().put("user", "bob")))
                },
                masonryView("web", "Web", listOf(JSONObject().put("type", "custom:unknown-widget"))),
                masonryView("frame", "Frame", listOf(JSONObject().put("type", "iframe").put("url", "https://example.com"))),
                masonryView("missing", "Missing", listOf(JSONObject().put("type", "tile").put("entity", "light.not_arrived"))),
                masonryView("fallback", "Fallback", listOf(navButton("StrayPopUp", "#living"))),
                masonryView("good", "Good", listOf(JSONObject().put("type", "tile").put("entity", "light.ready"))),
                masonryView("foreign", "Foreign", listOf(markdownCard("Foreign"))),
                masonryView("query", "Query", listOf(markdownCard("Query"))),
                masonryView("hash", "Hash", listOf(markdownCard("Hash"))),
            ),
        )
        vv.setDashboard(dash, null)
        assertEquals(listOf(2, 3, 4, 5, 6), vv.linkedViewIndices(dash, dash.views.first()))
        idleMs(5_000)

        assertNull("Hidden view must not be prepared", vv.viewCache[1])
        assertNull("Web-card view must not be prepared", vv.viewCache[2])
        assertNull("Iframe view must not be prepared", vv.viewCache[3])
        assertNull("View waiting for missing states must not be prepared", vv.viewCache[4])
        assertNull("Frontend-fallback view must not be prepared", vv.viewCache[5])
        assertNotNull("Eligible native view must be prepared", vv.viewCache[6])
        assertTrue(6 in vv.viewCache.preparedViews)
    }

    // ---- 5. Hidden-card fetch & subscription holds ----

    @Test fun preparedViewHoldsMiniGraphHistoryAndAdminAndAlarmSubscriptionsUntilShown() {
        val store = EntityStore()
        store.putLocal(EntityState("sensor.temp", "21.5", emptyMap()))
        store.putLocal(EntityState("alarm_control_panel.home", "disarmed", mapOf("code_format" to "number")))
        val historyCalls = ArrayList<List<String>>()
        val wsCalls = ArrayList<String>()
        val wsSubs = ArrayList<String>()

        val vv = makeVitro(
            store,
            fetchHistory = { ids, _, done -> historyCalls += ids; done(emptyMap()) },
            callWs = { msg, done -> wsCalls += msg.optString("type"); done(false, null, null) },
            subscribeWs = { msg, _, _ -> wsSubs += msg.optString("type"); {} },
        )

        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Data", "/lovelace/data"))),
                masonryView(
                    "data",
                    "Data",
                    listOf(
                        JSONObject().put("type", "custom:mini-graph-card").put("entities", JSONArray().put("sensor.temp")),
                        JSONObject().put("type", "updates"),
                        JSONObject().put("type", "repairs"),
                        JSONObject().put("type", "alarm-panel").put("entity", "alarm_control_panel.home"),
                    ),
                ),
            ),
        )
        vv.setDashboard(dash, null)
        vv.buildHiddenForTest(1)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)

        // View 1 is prepared off-screen, yet ZERO history fetches or WS calls/subscriptions ran while hidden!
        assertNotNull(vv.viewCache[1])
        assertTrue(1 in vv.viewCache.preparedViews)
        assertTrue("Expected 0 history fetches while hidden, got $historyCalls", historyCalls.isEmpty())
        assertTrue("Expected 0 WS calls while hidden, got $wsCalls", wsCalls.isEmpty())
        assertTrue("Expected 0 WS subscriptions while hidden, got $wsSubs", wsSubs.isEmpty())

        // Opening the prepared view opens its view gate and triggers all held fetches/subscriptions!
        vv.navigateToView("data")
        idleMs(200)
        assertTrue("Mini-graph must fetch history on first show", historyCalls.any { "sensor.temp" in it })
        assertTrue("Admin repairs must fetch on first show", "repairs/list_issues" in wsCalls)
        assertTrue("Admin updates must subscribe on first show", "render_template" in wsSubs)
        assertTrue("Alarm panel must query default code on first show", "config/entity_registry/get" in wsCalls)
    }

    // ---- 6. Zero CPU / callbacks at rest (1 hour) ----

    @Test fun zeroWorkAtRestForOneHourAfterAllEligibleViewsPrepared() {
        val store = EntityStore()
        val vv = makeVitro(store)
        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Sub", "/lovelace/sub"))),
                masonryView("sub", "Sub", listOf(markdownCard("Sub"))),
            ),
        )
        vv.setDashboard(dash, null)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertNotNull(vv.viewCache[1])
        assertTrue(1 in vv.viewCache.preparedViews)
        assertFalse("No idle timer should remain scheduled once done", vv.idlePreparer.isScheduled)
        assertNull(vv.scheduler.building)

        val ticksBefore = vv.idlePreparer.ticksRun
        val chunksBefore = vv.scheduler.chunksRun
        idleMs(60 * 60_000L)
        assertEquals("Zero idle ticks during 1 hour at rest", ticksBefore, vv.idlePreparer.ticksRun)
        assertEquals("Zero build slices during 1 hour at rest", chunksBefore, vv.scheduler.chunksRun)
        assertTrue("An unopened view waits as long as it takes", 1 in vv.viewCache.preparedViews)
    }

    @Test fun cachesPlanAcrossTouchesUntilDashboardResourcesOrUserChange() {
        val store = EntityStore()
        var userId = "alice"
        val vv = makeVitro(store, userId = { userId })
        val views = (0 until 24).map { i -> masonryView("v$i", "View $i", listOf(markdownCard("Card $i"), navButton("Next", "/lovelace/v${i + 1}"), navButton("More", "/lovelace/v${i + 2}"))) }
        vv.setDashboard(dashboard(views), null)

        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 1_500L)
        assertEquals(setOf(1, 2, 3, 4, 5, 6), vv.viewCache.preparedViews)
        val buildsAfterFill = vv.idlePreparer.planBuilds
        assertEquals("Plan should be computed once before touches", 1, buildsAfterFill)

        // Repeated touches and 2 s idle periods must NOT recompute the 24-view plan!
        repeat(3) { i ->
            val t = 100L + i * 5_000L
            val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 20f, 20f, 0)
            vv.dispatchTouchEvent(down)
            down.recycle()
            val up = MotionEvent.obtain(t, t + 50, MotionEvent.ACTION_UP, 20f, 20f, 0)
            vv.dispatchTouchEvent(up)
            up.recycle()
            idleMs(IdleViewPreparer.IDLE_DELAY_MS + 200L)
        }
        assertEquals("Repeated touches must reuse cached plan", buildsAfterFill, vv.idlePreparer.planBuilds)

        val first = checkNotNull(vv.viewCache[1])
        vv.userChanged()
        assertSame(first, vv.viewCache[1])
        assertFalse(vv.idlePreparer.isScheduled)
        userId = "bob"
        vv.userChanged()
        assertTrue(vv.viewCache.preparedViews.isEmpty())
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 200L)
        assertEquals("User change must invalidate cached plan", buildsAfterFill + 1, vv.idlePreparer.planBuilds)
        vv.resourcesList = listOf(LovelaceResource("/local/example.js", "module"))
        vv.idlePreparer.onUserActivity()
        idleMs(3_000)
        assertEquals(buildsAfterFill + 2, vv.idlePreparer.planBuilds)
        vv.setDashboard(dashboard(views), null)
        idleMs(3_000)
        assertEquals(buildsAfterFill + 3, vv.idlePreparer.planBuilds)
    }

    // ---- 7. Astra's 5 off-screen build invariants ----

    @Test fun unfinishedOffscreenBuildFinishesLowerCardsWhenOpened() {
        val store = EntityStore()
        val vv = makeVitro(store)
        var clock = 0L
        vv.scheduler.sliceClock = { clock += 5L; clock }
        val pendingSlices = ArrayDeque<Runnable>()
        vv.scheduler.postSlice = { task, _ ->
            pendingSlices.addLast(task)
            val cancel = { pendingSlices.remove(task); Unit }
            cancel
        }

        val cards = (1..20).map { markdownCard("Card $it") }
        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Long", "/lovelace/long"))),
                masonryView("long", "Long", cards),
            ),
        )
        vv.setDashboard(dash, null)
        while (pendingSlices.isNotEmpty()) pendingSlices.removeFirst().run()

        // Start off-screen preparation, pause after 1 slice while lower cards remain in ViewCache.unfinished.
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        while (pendingSlices.isNotEmpty() && vv.viewCache[1] == null) pendingSlices.removeFirst().run()
        while (pendingSlices.isNotEmpty() && collectTexts(vv.viewCache.getValue(1)).none { it == "Card 1" }) {
            pendingSlices.removeFirst().run()
        }
        assertTrue("Card 1" in collectTexts(vv.viewCache.getValue(1)))
        assertNotNull(vv.viewCache[1])
        assertTrue(1 in vv.viewCache.unfinished)
        val builtRoot = vv.viewCache[1]!!

        // Open the partially prepared view: it promotes first screen and finishes all 20 cards.
        vv.navigateToView("long")
        while (pendingSlices.isNotEmpty()) pendingSlices.removeFirst().run()
        idleMs(50)
        assertSame(builtRoot, vv.viewCache[1])
        assertNull(vv.viewCache.unfinished[1])
        val texts = collectTexts(builtRoot)
        assertTrue("First card must be present", texts.contains("Card 1"))
        assertTrue("Last lower card must be built after promotion", texts.contains("Card 20"))
        for (i in 1..20) assertEquals(1, texts.count { it == "Card $i" })
    }

    @Test fun trimViewCacheNeverEvictsVisitedOrVisibleViewsForPreparedView() {
        val store = EntityStore()
        val vv = makeVitro(store)
        val views = (0..5).map { i -> masonryView("v$i", "View $i", listOf(markdownCard("Card $i"), navButton("Next", "/lovelace/v${i + 1}"), navButton("More", "/lovelace/v${i + 2}"))) }
        vv.setDashboard(dashboard(views), null)

        // Visit 3 views (filling MAX_CACHED_VIEWS = 3).
        vv.navigateToView("v1")
        vv.navigateToView("v2")
        assertEquals(setOf(0, 1, 2), vv.viewCache.keys.toSet())

        // Idle prepares v3, v4, v5 — none of the 3 visited views (0, 1, 2) may be evicted!
        idleMs(5_000)
        assertTrue(0 in vv.viewCache)
        assertTrue(1 in vv.viewCache)
        assertTrue(2 in vv.viewCache)
        assertTrue(3 in vv.viewCache.preparedViews)

    }

    @Test fun preparedViewRestoresDroppedScrollAndDraftsOnShowNotWhileHidden() {
        val store = EntityStore()
        store.putLocal(EntityState("todo.shopping", "0", mapOf("supported_features" to 1)))
        val vv = makeVitro(store)
        val cards = listOf(
            JSONObject().put("type", "todo-list").put("entity", "todo.shopping"),
        ) + (1..20).map { markdownCard("Row $it") }
        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(markdownCard("Home"))),
                masonryView("form", "Form", cards),
            ),
        )
        vv.setDashboard(dash, null)

        // Visit form, type draft and scroll, leave, then drop it via KeptViews.
        vv.navigateToView("form")
        idleMs(100)
        val formRoot = vv.viewCache[1]!!
        findFirstEditText(formRoot)!!.setText("unsent note")
        val scroll = findScrollView(formRoot)!!
        scroll.scrollTo(0, 320)
        val expectedScroll = scroll.scrollY
        assertTrue("Expected non-zero scroll before drop", expectedScroll > 0)
        vv.navigateToView("home")
        vv.keptViews.drop(1)
        idleMs(100)
        assertNull(vv.viewCache[1])
        assertEquals(expectedScroll, vv.viewCache.droppedScrolls["form"])
        assertTrue(vv.viewCache.droppedDrafts["form"]?.values?.contains("unsent note") == true)

        // Wait for idle prep + > 5 s hidden: dropped scroll and drafts must NOT be consumed while hidden!
        vv.buildHiddenForTest(1)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 6_000L)
        assertNotNull(vv.viewCache[1])
        assertTrue(1 in vv.viewCache.preparedViews)
        assertEquals(expectedScroll, vv.viewCache.droppedScrolls["form"])
        assertTrue(vv.viewCache.droppedDrafts["form"]?.values?.contains("unsent note") == true)

        // Now open the prepared view: draft restores immediately on show and droppedScrolls is consumed!
        vv.navigateToView("form")
        idleMs(100)
        val newRoot = vv.viewCache[1]!!
        assertEquals("unsent note", findFirstEditText(newRoot)!!.text.toString())
        assertEquals(expectedScroll, findScrollView(newRoot)!!.scrollY)
        assertNull(vv.viewCache.droppedScrolls["form"])
        assertNull(vv.viewCache.droppedDrafts["form"])
    }

    @Test fun offscreenBuildGuessedStatesDoNotInterfereWithVisibleView() {
        val store = EntityStore()
        val vv = makeVitro(store)
        fun sectionsView(path: String, title: String, card: JSONObject): JSONObject =
            JSONObject().put("path", path).put("title", title).put("type", "sections")
                .put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray().put(card))))
        val dash = dashboard(
            listOf(
                sectionsView("home", "Home", JSONObject().put("type", "tile").put("entity", "light.home_only")
                    .put("tap_action", navButton("Open sub", "/lovelace/sub").getJSONObject("tap_action"))),
                sectionsView("sub", "Sub", JSONObject().put("type", "tile").put("entity", "light.sub_only")),
            ),
        )
        vv.setDashboard(dash, null)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertNotNull(vv.viewCache[1])
        assertTrue(1 in vv.viewCache.preparedViews)

        val homeRootBefore = vv.viewCache[0]
        val subRootBefore = vv.viewCache[1]

        // When home's guessed entity lands, home rebuilds cleanly (its state rebuild wasn't wiped by sub's build).
        store.putLocal(EntityState("light.home_only", "on", emptyMap()))
        idleMs(100)
        assertTrue("Home view must rebuild when its own guessed entity lands", vv.viewCache[0] !== homeRootBefore)
        assertSame(subRootBefore, vv.viewCache[1])

        // When sub's guessed entity lands, sub rebuilds too (its per-build guessedStates registered when finished).
        store.putLocal(EntityState("light.sub_only", "on", emptyMap()))
        idleMs(100)
        assertNull(vv.viewCache[1])
        idleMs(3_000)
        assertTrue(1 in vv.viewCache.preparedViews)
        assertTrue(vv.viewCache[1] !== subRootBefore)
    }

    @Test fun offscreenIframeStaysPausedAndPooledIslandsClose() {
        val store = EntityStore()
        val server = VitroIslandServer(haBase = { FakeHaServer.BASE }, accessToken = { FakeHaServer.TOKEN })
        server.ensureStarted()
        val activePages = ArrayList<Pair<String, Boolean>>()
        val closedPages = ArrayList<String>()
        var pageSeq = 0
        try {
            val vv = makeVitro(
                store,
                islandServer = server,
                openIslandPage = { url ->
                    val id = "page-${++pageSeq}"
                    object : Page {
                        override val view: View = View(activity)
                        override fun load(url: String) {}
                        override fun reload() {}
                        override fun goBack() {}
                        override fun restart() {}
                        override fun post(message: JSONObject) {}
                        override fun setActive(active: Boolean) { activePages += id to active }
                        override fun close() { closedPages += id }
                    }
                },
            )
            val dash = dashboard(
                listOf(
                    masonryView("home", "Home", listOf(markdownCard("Home"))),
                    masonryView("frame", "Frame", listOf(JSONObject().put("type", "iframe").put("url", "https://example.com"))),
                ),
            )
            vv.setDashboard(dash, null)
            idleMs(50)

            // Directly invoke buildView off-screen on the iframe view (as shared off-screen build infrastructure):
            val theme = vv.resolveViewTheme(dash.views[1])
            val built = vv.buildView(1, dash.views[1], theme)
            assertNotNull(built)
            assertTrue(1 in vv.viewCache.preparedViews)
            assertEquals("Off-screen iframe must be paused (setActive(false))", false, activePages.last().second)

            // Rebuilding off-screen without the iframe closes the pooled page immediately.
            val noIframe = masonryView("frame", "Frame", listOf(markdownCard("Plain")))
            val replacedDash = dashboard(
                listOf(
                    masonryView("home", "Home", listOf(markdownCard("Home"))),
                    noIframe,
                ),
            )
            vv.buildView(1, replacedDash.views[1], vv.resolveViewTheme(replacedDash.views[1]))
            assertEquals("Pooled island page must close after off-screen rebuild", listOf("page-1"), closedPages)

            // Rebuild with iframe off-screen again and open it: it becomes active on first show.
            vv.buildView(1, dash.views[1], theme)
            assertEquals(false, activePages.last().second)
            vv.navigateToView("frame")
            idleMs(50)
            assertEquals("Shown iframe must become active (setActive(true))", true, activePages.last().second)
        } finally {
            server.stop()
        }
    }

    // ---- 8. Opus review coverage: mid-build pauses, camera/energy holds, layouts, theme/size/user, low-mem order ----

    @Test fun preparesPanelButExcludesLayoutCardAndStaleVisitedViews() {
        val store = EntityStore()
        val vv = makeVitro(store)
        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Open panel", "/lovelace/panel"), navButton("Open lc", "/lovelace/lc"), navButton("Open visited", "/lovelace/visited"), navButton("Open eligible", "/lovelace/eligible"), markdownCard("Home"))),
                JSONObject().put("path", "panel").put("title", "Panel").put("type", "panel")
                    .put("cards", JSONArray().put(markdownCard("Panel Card"))),
                JSONObject().put("path", "lc").put("title", "LC").put("type", "custom:grid-layout")
                    .put("cards", JSONArray().put(markdownCard("LC Card"))),
                masonryView("visited", "Visited", listOf(markdownCard("Visited"))),
                masonryView("eligible", "Eligible", listOf(markdownCard("Eligible"))),
            ),
        )
        vv.setDashboard(dash, null)
        // Visit view 3 and mark it stale: idle preparer must NOT rebuild a stale visited view.
        vv.navigateToView("visited")
        val visitedRoot = vv.viewCache[3]!!
        vv.navigateToView("home")
        vv.viewCache.staleViews += 3

        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 1_000L)
        assertTrue("Native panel view is ready", 1 in vv.viewCache.preparedViews)
        assertNull("layout-card view must be excluded from idle preparation", vv.viewCache[2])
        assertSame(visitedRoot, vv.viewCache[3])
        assertTrue("Stale visited view must stay marked stale, not rebuilt off-screen", 3 in vv.viewCache.staleViews)
        assertNotNull("Eligible masonry view must still be prepared", vv.viewCache[4])
        assertTrue(4 in vv.viewCache.preparedViews)
    }

    @Test fun pausesDuringActiveBuildForScreenOffScreensaverSheetDialogAndTyping() {
        val store = EntityStore()
        store.putLocal(EntityState("todo.home", "0", mapOf("supported_features" to 1)))
        store.putLocal(EntityState("light.sheet", "on", emptyMap()))
        val vv = makeVitro(store)
        var clock = 0L
        vv.scheduler.sliceClock = { clock += 5L; clock }
        val pendingSlices = ArrayDeque<Runnable>()
        vv.scheduler.postSlice = { task, _ ->
            pendingSlices.addLast(task)
            val cancel = { pendingSlices.remove(task); Unit }
            cancel
        }
        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Open heavy", "/lovelace/heavy"), JSONObject().put("type", "todo-list").put("entity", "todo.home"))),
                masonryView("heavy", "Heavy", (1..24).map { markdownCard("Card $it") }),
            ),
        )
        vv.setDashboard(dash, null)
        while (pendingSlices.isNotEmpty()) pendingSlices.removeFirst().run()

        // Start off-screen build of view 1 (advance frame-paced plan/scan/build steps).
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        while (pendingSlices.isNotEmpty() && vv.scheduler.building == null) pendingSlices.removeFirst().run()
        assertNotNull(vv.scheduler.building)

        // 1. Screen off DURING build pauses immediately; turning back on resumes after 2 s.
        vv.activityShown = false
        assertNull("Screen off during build must pause immediately", vv.scheduler.building)
        vv.activityShown = true
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        assertNotNull("Build must resume after activityShown=true", vv.scheduler.building)

        // 2. Screensaver DURING build pauses immediately; uncovering resumes after 2 s.
        vv.cover.set(true)
        assertNull("Screensaver during build must pause immediately", vv.scheduler.building)
        vv.cover.set(false)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        assertNotNull("Build must resume after screensaver lifts", vv.scheduler.building)

        // 3. Sheet open DURING build pauses immediately; closing resumes after exit + 2 s.
        vv.openMoreInfo("light.sheet")
        assertNull("Open sheet during build must pause immediately", vv.scheduler.building)
        assertFalse("Open sheet must not leave an idle tick scheduled", vv.idlePreparer.isScheduled)
        vv.closeMoreInfo()
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertNotNull("Build must resume after sheet closes", vv.scheduler.building)

        // 4. Open dialog DURING build pauses the next slice and reschedules until dismissed.
        val dialog = Dialog(activity)
        dialog.setContentView(View(activity))
        dialog.show()
        OpenDialogs.add(dialog.window!!)
        assertTrue(OpenDialogs.any(vv))
        if (pendingSlices.isNotEmpty()) pendingSlices.removeFirst().run()
        assertNull("Open dialog during build must pause on next slice", vv.scheduler.building)
        assertTrue("Paused by open dialog must reschedule tick", vv.idlePreparer.isScheduled)
        dialog.dismiss()
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        assertNotNull("Build must resume after dialog dismisses", vv.scheduler.building)

        // 5. Typing DURING build pauses the next slice and reschedules until typing stops for 2 s.
        val edit = findFirstEditText(vv.viewCache[0]!!) as TypingField
        edit.requestFocus()
        edit.onCreateInputConnection(EditorInfo())!!.commitText("hello", 1)
        assertTrue("Soft-keyboard typing must mark typedWithin", vv.typedWithin(IdleViewPreparer.IDLE_DELAY_MS))
        if (pendingSlices.isNotEmpty()) pendingSlices.removeFirst().run()
        assertNull("Typing during build must pause on next slice", vv.scheduler.building)
        assertTrue("Paused by typing must reschedule tick", vv.idlePreparer.isScheduled)
        // After 2 s without further typing, preparation resumes and finishes.
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 200)
        assertNotNull("Build must resume once typing stops", vv.scheduler.building)
        while (pendingSlices.isNotEmpty()) pendingSlices.removeFirst().run()
        assertNull(vv.viewCache.unfinished[1])
        assertTrue(collectTexts(vv.viewCache[1]!!).contains("Card 24"))
    }

    @Test fun preparedViewHoldsLiveCameraCapabilitiesAndEnergyFetchesUntilShown() {
        val store = EntityStore()
        store.putLocal(EntityState("camera.front", "idle", mapOf("supported_features" to 2, "entity_picture" to "/api/camera_proxy/camera.front")))
        val wsCalls = ArrayList<String>()
        val vv = makeVitro(
            store,
            haConfig = { JSONObject().put("time_zone", "UTC") },
            callWs = { msg, done -> wsCalls += msg.optString("type"); done(false, null, null) },
        )
        showWindow(vv)
        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Media", "/lovelace/media"))),
                masonryView(
                    "media",
                    "Media",
                    listOf(
                        JSONObject().put("type", "picture-entity").put("entity", "camera.front").put("camera_view", "live"),
                        JSONObject().put("type", "home-summary").put("summary", "energy"),
                        JSONObject().put("type", "energy-distribution"),
                    ),
                ),
            ),
        )
        vv.setDashboard(dash, null)
        vv.buildHiddenForTest(1)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertNotNull(vv.viewCache[1])
        assertTrue(1 in vv.viewCache.preparedViews)
        assertFalse("Live camera must NOT fetch capabilities while hidden", "camera/capabilities" in wsCalls)
        assertFalse("Energy cards must NOT fetch energy prefs while hidden", "energy/get_prefs" in wsCalls)

        // Opening the prepared view starts both camera capabilities and energy collection.
        vv.navigateToView("media")
        idleMs(300)
        assertTrue("Live camera must fetch capabilities on show", "camera/capabilities" in wsCalls)
        assertTrue("Energy cards must fetch energy prefs on show", "energy/get_prefs" in wsCalls)
    }

    @Test fun promoteFirstScreenMarksCardsHiddenWhenScreensaverIsCovering() {
        val store = EntityStore()
        for (i in 1..8) store.putLocal(EntityState("light.cov_$i", "off", mapOf("friendly_name" to "Cov $i")))
        val vv = makeVitro(store)
        var clock = 0L
        vv.scheduler.sliceClock = { clock += 10L; clock }
        val pendingSlices = ArrayDeque<Runnable>()
        vv.scheduler.postSlice = { task, _ ->
            pendingSlices.addLast(task)
            val cancel = { pendingSlices.remove(task); Unit }
            cancel
        }
        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Open sub", "/lovelace/sub"), markdownCard("Home"))),
                masonryView("sub", "Sub", (1..8).map { i -> JSONObject().put("type", "tile").put("entity", "light.cov_$i") }),
            ),
        )
        vv.setDashboard(dash, null)
        while (pendingSlices.isNotEmpty()) pendingSlices.removeFirst().run()

        // Start off-screen build so some firstScreen steps remain unfinished.
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        while (pendingSlices.isNotEmpty() && vv.viewCache[1] == null) pendingSlices.removeFirst().run()
        assertTrue(vv.viewCache.unfinished[1]?.steps?.any { it.firstScreen } == true)

        // Put screensaver up, then open view 1 (promoting remaining first-screen cards while covered).
        vv.cover.set(true)
        vv.navigateToView("sub")
        val root = vv.viewCache[1]!!
        assertEquals(true, vv.viewCache.cardsHidden[root])

        // Update promoted entities while screensaver covers: promoted cards must stay paused (still show "Cov N").
        for (i in 1..8) store.putLocal(EntityState("light.cov_$i", "on", mapOf("friendly_name" to "Updated $i")))
        idleMs(100)
        val textsWhileCovered = collectTexts(root)
        assertFalse("Promoted cards must stay paused while screensaver covers", textsWhileCovered.any { it.startsWith("Updated ") })

        // Uncovering resumes cards and renders the new names.
        vv.cover.set(false)
        idleMs(100)
        val textsAfterUncover = collectTexts(root)
        assertTrue("Promoted cards must catch up after screensaver lifts", textsAfterUncover.any { it.startsWith("Updated ") })
    }

    @Test fun pausedThenOpenedWorksForSectionsAndSidebarViews() {
        val store = EntityStore()
        val vv = makeVitro(store)
        var clock = 0L
        vv.scheduler.sliceClock = { clock += 5L; clock }
        val pendingSlices = ArrayDeque<Runnable>()
        vv.scheduler.postSlice = { task, _ ->
            pendingSlices.addLast(task)
            val cancel = { pendingSlices.remove(task); Unit }
            cancel
        }
        val secCards = JSONArray().apply { for (i in 1..16) put(markdownCard("Sec $i")) }
        val sectionsView = JSONObject().put("path", "sec").put("title", "Sections").put("type", "sections")
            .put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", secCards)))
        val sideCards = JSONArray().apply { for (i in 1..16) put(markdownCard("Side $i")) }
        val sidebarView = JSONObject().put("path", "side").put("title", "Sidebar").put("type", "sidebar")
            .put("cards", sideCards)

        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Sec", "/lovelace/sec"), navButton("Side", "/lovelace/side"))),
                sectionsView,
                sidebarView,
            ),
        )
        vv.setDashboard(dash, null)
        while (pendingSlices.isNotEmpty()) pendingSlices.removeFirst().run()

        // Pause sections view halfway, then open it -> finishes all 16 cards.
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        while (pendingSlices.isNotEmpty() && vv.viewCache[1] == null) pendingSlices.removeFirst().run()
        assertTrue(1 in vv.viewCache.unfinished)
        val secRoot = vv.viewCache[1]!!
        vv.navigateToView("sec")
        while (pendingSlices.isNotEmpty()) pendingSlices.removeFirst().run()
        assertSame(secRoot, vv.viewCache[1])
        assertNull(vv.viewCache.unfinished[1])
        assertTrue(collectTexts(secRoot).contains("Sec 16"))

        // Return home, pause sidebar view halfway, then open it -> finishes all 16 cards.
        vv.navigateToView("home")
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        vv.buildHiddenForTest(2)
        while (pendingSlices.isNotEmpty() && vv.viewCache[2] == null) pendingSlices.removeFirst().run()
        assertTrue(2 in vv.viewCache.unfinished)
        val sideRoot = vv.viewCache[2]!!
        vv.navigateToView("side")
        while (pendingSlices.isNotEmpty()) pendingSlices.removeFirst().run()
        assertSame(sideRoot, vv.viewCache[2])
        assertNull(vv.viewCache.unfinished[2])
        assertTrue(collectTexts(sideRoot).contains("Side 16"))
    }

    @Test fun lowMemoryDropsPreparedHomeAndDropsPreparedBeforeVisited() {
        val store = EntityStore()
        val vv = makeVitro(store)
        vv.keptViews.home = { 1 }
        val dash = dashboard(
            listOf(
                masonryView("v0", "V0", listOf(navButton("Open home", "/lovelace/home"), markdownCard("V0"))),
                masonryView("home", "Home", listOf(markdownCard("Home"))),
                masonryView("v2", "V2", listOf(markdownCard("V2"))),
            ),
        )
        vv.setDashboard(dash, null)
        // Visit v2, return to v0 -> v2 is visited, v1 (home, never shown!) gets prepared off-screen.
        vv.navigateToView("v2")
        vv.navigateToView("v0")
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertTrue("Home view (index 1) should be prepared off-screen", 1 in vv.viewCache.preparedViews)
        assertTrue("Visited v2 should be cached", 2 in vv.viewCache && 2 !in vv.viewCache.preparedViews)

        val detached = mutableListOf<Int>()
        for (i in listOf(1, 2)) {
            vv.viewCache.getValue(i).addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) { detached += i }
            })
        }
        vv.mainHandler.post {
            @Suppress("DEPRECATION")
            vv.keptViews.lowMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        }
        ShadowLooper.idleMainLooper()
        idleMs(200)
        assertEquals(listOf(1, 2), detached)
        assertNull("Prepared unshown home view must drop under low memory", vv.viewCache[1])
        assertTrue(1 !in vv.viewCache.preparedViews)
    }

    @Config(qualifiers = "w1024dp-h600dp-land-mdpi")
    @Test fun preparedViewMatchesFreshBuildAfterThemeSizeAndUserChanges() {
        val store = EntityStore()
        var userId = "alice"
        val vv = makeVitro(store, userId = { userId }, haUser = { JSONObject().put("id", userId) })
        fun gated(name: String, condition: String) =
            markdownCard(name).put("visibility", JSONArray().put(JSONObject(condition)))
        val narrow = gated("Narrow", """{"condition":"screen","media_query":"(max-width: 900px)"}""")
        val personal = gated("Personal", """{"condition":"user","users":["bob"]}""")
        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Open sub", "/lovelace/sub"), markdownCard("Home"))),
                masonryView("sub", "Sub", listOf(narrow, personal)),
            ),
        )
        fun visibleTexts(v: View): List<String> = when {
            v.visibility != View.VISIBLE -> emptyList()
            v is TextView -> listOf(v.text.toString())
            v is ViewGroup -> (0 until v.childCount).flatMap { visibleTexts(v.getChildAt(it)) }
            else -> emptyList()
        }
        fun visibleTextsOfChildren(root: View): List<String> {
            root as ViewGroup
            return (0 until root.childCount).flatMap { visibleTexts(root.getChildAt(it)) }
        }
        vv.setDashboard(dash, null)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertTrue(1 in vv.viewCache.preparedViews)

        // Theme change drops prepared views and rebuilds cleanly when shown.
        vv.setUserTheme(null, dark = !vv.darkMode)
        assertTrue("Theme change must drop old prepared views", vv.viewCache.preparedViews.isEmpty())
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertTrue(1 in vv.viewCache.preparedViews)

        val original = checkNotNull(vv.viewCache[1])
        assertFalse(visibleTextsOfChildren(original).any { it.contains("Narrow") || it.contains("Personal") })
        vv.layoutParams.width = 800
        vv.measure(
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
        )
        vv.layout(0, 0, 800, 600)
        assertNull(vv.viewCache[1])
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        val resized = checkNotNull(vv.viewCache[1])
        assertTrue(visibleTextsOfChildren(resized).any { it.contains("Narrow") })
        assertFalse(visibleTextsOfChildren(resized).any { it.contains("Personal") })
        userId = "bob"
        vv.userChanged()
        assertNull(vv.viewCache[1])
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        val prepared = checkNotNull(vv.viewCache[1])
        vv.navigateToView("sub")
        idleMs(100)
        assertSame(prepared, vv.viewCache[1])
        val preparedTexts = visibleTexts(prepared)
        assertTrue(preparedTexts.any { it.contains("Narrow") })
        assertTrue(preparedTexts.any { it.contains("Personal") })

        vv.renderView(1, forceRebuild = true, pushHistory = false, inPlace = true)
        idleMs(100)
        val freshTexts = visibleTexts(checkNotNull(vv.viewCache[1]))
        assertEquals(freshTexts, preparedTexts)
    }

    @Test fun separatesPlanBuildPrepSlicesPreLayoutAndFinalizationAcrossFrames() {
        val store = EntityStore()
        val vv = makeVitro(store)
        var clock = 0L
        vv.scheduler.sliceClock = { clock += 10L; clock }
        val pending = ArrayDeque<Runnable>()
        vv.scheduler.postSlice = { task, _ ->
            pending.addLast(task)
            val cancel = { pending.remove(task); Unit }
            cancel
        }
        val frameEvents = ArrayList<MutableList<String>>()
        var currentFrame = ArrayList<String>()
        vv.idlePreparer.onTiming = { phase, _, _ -> currentFrame += phase }

        val sec1 = JSONObject().put("type", "grid").put("cards", JSONArray().apply { for (i in 1..4) put(markdownCard("S1-$i")) })
        val sec2 = JSONObject().put("type", "grid").put("cards", JSONArray().apply { for (i in 1..4) put(markdownCard("S2-$i")) })
        val sectionsView = JSONObject().put("path", "sec").put("title", "Sections").put("type", "sections")
            .put("sections", JSONArray().put(sec1).put(sec2))
        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Sec", "/lovelace/sec"))),
                sectionsView,
            ),
        )
        vv.setDashboard(dash, null)
        while (pending.isNotEmpty()) pending.removeFirst().run()

        // Frame 0: cold plan ONLY (does not buildView yet).
        currentFrame = ArrayList()
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        frameEvents += currentFrame
        assertEquals(listOf("plan"), currentFrame)
        assertNull("Cold plan frame must not buildView in the same frame", vv.viewCache[1])
        assertEquals(1, pending.size)

        // Frame 1: scanNextCandidate ONLY (does not buildView yet).
        currentFrame = ArrayList()
        pending.removeFirst().run()
        frameEvents += currentFrame
        assertEquals(listOf("plan"), currentFrame)
        assertNull("Candidate scan frame must yield before buildView", vv.viewCache[1])
        assertEquals(1, pending.size)

        // Frame 2: buildView ONLY (lightweight section shells, prepSteps queued, no slice yet).
        currentFrame = ArrayList()
        pending.removeFirst().run()
        frameEvents += currentFrame
        assertEquals(listOf("buildView"), currentFrame)
        assertNotNull(vv.viewCache[1])
        assertTrue("Sections buildView must queue prepSteps", vv.viewCache.unfinished[1]!!.prepSteps.isNotEmpty())
        assertTrue("Sections buildView must defer card steps until prep completes", vv.viewCache.unfinished[1]!!.steps.isEmpty())

        // Run 1 prep step, then pause mid-prepSteps on touch and verify resume.
        currentFrame = ArrayList()
        pending.removeFirst().run()
        frameEvents += currentFrame
        assertTrue("First slice after sections buildView must be prepSlice", "prepSlice" in currentFrame)
        assertTrue(vv.viewCache.unfinished[1]!!.prepSteps.isNotEmpty())

        val down = MotionEvent.obtain(100L, 100L, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
        vv.dispatchTouchEvent(down)
        down.recycle()
        assertNull(vv.scheduler.building)
        assertTrue(pending.isEmpty())
        val up = MotionEvent.obtain(100L, 150L, MotionEvent.ACTION_UP, 10f, 10f, 0)
        vv.dispatchTouchEvent(up)
        up.recycle()
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        assertNotNull(vv.scheduler.building)

        // Pump remaining frames and assert NO frame ever combines a card slice with preLayout.
        var safety = 0
        while (pending.isNotEmpty() && safety++ < 200) {
            currentFrame = ArrayList()
            pending.removeFirst().run()
            frameEvents += currentFrame
        }
        assertNull(vv.viewCache.unfinished[1])
        assertTrue(1 in vv.viewCache.preparedViews)
        assertTrue(collectTexts(vv.viewCache[1]!!).contains("S2-4"))
        assertTrue("Expected at least one dedicated preLayout frame", frameEvents.any { "preLayout" in it })
        for (ev in frameEvents) {
            assertFalse("Card slice and preLayout must never share a frame: $ev", "slice" in ev && "preLayout" in ev)
            assertFalse("buildView and slice must never share a frame: $ev", "buildView" in ev && "slice" in ev)
        }
    }

    @Test fun openingSectionsViewMidPrepStepsFinishesPrepPinnedCardsAndFirstScreen() {
        val store = EntityStore()
        val vv = makeVitro(store)
        var clock = 0L
        vv.scheduler.sliceClock = { clock += 10L; clock }
        val pending = ArrayDeque<Runnable>()
        vv.scheduler.postSlice = { task, _ ->
            pending.addLast(task)
            val cancel = { pending.remove(task); Unit }
            cancel
        }
        val pinnedCard = markdownCard("Pinned Badge").put(
            "card_mod",
            JSONObject().put("style", ":host { position: fixed; bottom: 16px; right: 16px; }"),
        )
        val sec1 = JSONObject().put("type", "grid").put("cards", JSONArray().put(markdownCard("First Card")))
        val sec2 = JSONObject().put("type", "grid").put("cards", JSONArray().put(pinnedCard).put(markdownCard("Second Card")))
        val sectionsView = JSONObject().put("path", "sec").put("title", "Sections").put("type", "sections")
            .put("sections", JSONArray().put(sec1).put(sec2))
        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Sec", "/lovelace/sec"))),
                sectionsView,
            ),
        )
        vv.setDashboard(dash, null)
        while (pending.isNotEmpty()) pending.removeFirst().run()

        // Advance only through buildView so prepSteps are still completely unrun.
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        vv.buildHiddenForTest(1)
        while (pending.isNotEmpty() && vv.viewCache[1] == null) pending.removeFirst().run()
        val secRoot = vv.viewCache[1]!!
        assertTrue("prepSteps must still be pending right after buildView", vv.viewCache.unfinished[1]!!.prepSteps.isNotEmpty())
        assertNull("Pinned overlay frame does not exist before section 2 prep runs", vv.viewCache.overlayFrames[1])

        // Open view 1 immediately: promoteFirstScreen drains prepSteps, attaches pinned card, and builds cards.
        vv.navigateToView("sec")
        while (pending.isNotEmpty()) pending.removeFirst().run()
        assertSame(secRoot, vv.viewCache[1])
        assertNull(vv.viewCache.unfinished[1])
        assertTrue(collectTexts(secRoot).contains("First Card"))
        assertTrue(collectTexts(secRoot).contains("Second Card"))
        val overlay = vv.viewCache.overlayFrames[1]
        assertNotNull("Pinned card discovered during promoted prepSteps must be attached to overlay", overlay)
        assertEquals(View.VISIBLE, overlay!!.visibility)
        assertTrue(collectTexts(overlay).contains("Pinned Badge"))
    }

    @Test fun openingPreparedViewWhileNeedsFinalLayoutPendingFinishesCleanly() {
        val store = EntityStore()
        val vv = makeVitro(store)
        var clock = 0L
        vv.scheduler.sliceClock = { clock += 10L; clock }
        val pending = ArrayDeque<Runnable>()
        vv.scheduler.postSlice = { task, _ ->
            pending.addLast(task)
            val cancel = { pending.remove(task); Unit }
            cancel
        }
        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Sub", "/lovelace/sub"))),
                masonryView("sub", "Sub", (1..3).map { markdownCard("Card $it") }),
            ),
        )
        vv.setDashboard(dash, null)
        while (pending.isNotEmpty()) pending.removeFirst().run()

        // Pump frames until all card steps are done and ONLY the finalization frame (needsFinalLayout) remains.
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        var safety = 0
        while (pending.isNotEmpty() && vv.viewCache.unfinished[1]?.needsFinalLayout != true && safety++ < 50) {
            pending.removeFirst().run()
        }
        val unfinished = vv.viewCache.unfinished[1]
        assertNotNull("Expected unfinished entry waiting on finalization frame", unfinished)
        assertTrue(unfinished!!.needsFinalLayout)
        assertTrue(unfinished.steps.isEmpty())

        // Open the view before its finalization frame runs: showView must finish it synchronously and cleanly.
        val metrics = ArrayList<VitroMetrics>()
        vv.onMetrics = { metrics += it }
        val subRoot = vv.viewCache[1]!!
        vv.navigateToView("sub")
        assertSame(subRoot, vv.viewCache[1])
        assertNull(vv.viewCache.unfinished[1])
        assertFalse(unfinished.needsFinalLayout)
        assertFalse(1 in vv.viewCache.preparedViews)
        assertEquals(View.VISIBLE, subRoot.visibility)
        assertEquals(1, metrics.size)
        assertTrue(collectTexts(subRoot).contains("Card 3"))
    }

    @Test fun hiddenSectionSnapsGoneWhenOpenedBeforePrepStepsRun() {
        val store = EntityStore()
        store.putLocal(EntityState("input_boolean.admin_only", "off", emptyMap()))
        val vv = makeVitro(store)
        var clock = 0L
        vv.scheduler.sliceClock = { clock += 10L; clock }
        val pending = ArrayDeque<Runnable>()
        vv.scheduler.postSlice = { task, _ ->
            pending.addLast(task)
            val cancel = { pending.remove(task); Unit }
            cancel
        }
        val hiddenSec = JSONObject()
            .put("type", "grid")
            .put("visibility", JSONArray().put(JSONObject().put("condition", "state").put("entity", "input_boolean.admin_only").put("state", "on")))
            .put("cards", JSONArray().put(markdownCard("Admin Only")))
        val visibleSec = JSONObject()
            .put("type", "grid")
            .put("cards", JSONArray().put(markdownCard("Everyone")))
        val sectionsView = JSONObject().put("path", "sec").put("title", "Sections").put("type", "sections")
            .put("sections", JSONArray().put(hiddenSec).put(visibleSec))
        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Sec", "/lovelace/sec"))),
                sectionsView,
            ),
        )
        vv.setDashboard(dash, null)
        while (pending.isNotEmpty()) pending.removeFirst().run()

        // Advance only through buildView so prepSteps have not run yet, then open view 1 immediately.
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        vv.buildHiddenForTest(1)
        while (pending.isNotEmpty() && vv.viewCache[1] == null) pending.removeFirst().run()
        assertTrue(vv.viewCache.unfinished[1]!!.prepSteps.isNotEmpty())

        vv.navigateToView("sec")
        val secRoot = vv.viewCache[1]!!
        fun findSectionsLayout(v: View): SectionsViewLayout? {
            if (v is SectionsViewLayout) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) findSectionsLayout(v.getChildAt(i))?.let { return it }
            return null
        }
        val layout = findSectionsLayout(secRoot)!!
        val outerGrid = layout.content as HaGridLayout
        val firstSection = outerGrid.getChildAt(0)
        val secondSection = outerGrid.getChildAt(1)
        // Must snap straight to GONE (no 300 ms fade while VISIBLE), and applyColumns must count only the visible section.
        assertEquals("Hidden section must snap GONE immediately without fading", View.GONE, firstSection.visibility)
        assertEquals(View.VISIBLE, secondSection.visibility)
        assertEquals(1, layout.columnCount)
    }

    @Test fun retriesPreparationOnceMissingStatesArriveAndAfterGuessedStateDrop() {
        val store = EntityStore()
        store.putLocal(EntityState("light.home", "on", mapOf("friendly_name" to "Home")))
        val vv = makeVitro(store)
        vv.holdFirstBuildForStatesMs = 1_000L
        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Open late", "/lovelace/late"), JSONObject().put("type", "tile").put("entity", "light.home"))),
                masonryView("late", "Late", listOf(JSONObject().put("type", "tile").put("entity", "light.late_state"))),
            ),
        )
        vv.setDashboard(dash, null)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertNull("View waiting for missing state must not prepare yet", vv.viewCache[1])

        // No ticks fire while state stays missing (no polling at rest).
        val ticksBefore = vv.idlePreparer.ticksRun
        idleMs(60 * 60_000L)
        assertEquals("Missing state wait must not poll while idle", ticksBefore, vv.idlePreparer.ticksRun)

        // Once the missing state arrives, preparation wakes up and builds view 1 automatically.
        store.putLocal(EntityState("light.late_state", "on", mapOf("friendly_name" to "Late Light")))
        idleMs(500)
        assertNotNull("View must prepare once its missing state arrives", vv.viewCache[1])
        assertTrue(1 in vv.viewCache.preparedViews)

        // Part 2: a prepared view dropped by rebuildWhenStatesLand reschedules preparation automatically.
        val firstRoot = vv.viewCache[1]!!
        vv.scheduler.rebuildWhenStatesLand(1, setOf("light.guessed_later"))
        store.putLocal(EntityState("light.guessed_later", "on", emptyMap()))
        idleMs(50)
        assertNull("Prepared view must drop when guessed state lands", vv.viewCache[1])
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertNotNull("Dropped prepared view must re-prepare after idle", vv.viewCache[1])
        assertTrue(vv.viewCache[1] !== firstRoot)
        assertTrue(1 in vv.viewCache.preparedViews)
    }

    @Test fun preparedSubviewRestoresSavedScrollPositionAfterDrop() {
        val store = EntityStore()
        val vv = makeVitro(store)
        val longCards = ArrayList<JSONObject>()
        for (i in 1..24) longCards += markdownCard("Row $i")
        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Sub", "/lovelace/sub"))),
                masonryView("sub", "Sub", longCards) { put("subview", true) },
            ),
        )
        vv.setDashboard(dash, null)
        // Open subview, lay it out, and scroll down.
        vv.navigateToView("sub")
        idleMs(100)
        vv.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1024, 600)
        val firstScroll = vv.currentScroll()!!
        firstScroll.scrollTo(0, 200)
        assertEquals(200, firstScroll.scrollY)

        // Return home and drop subview (saving scrollY = 200), then let idle prep build & pre-layout it off-screen.
        vv.navigateToView("home")
        vv.keptViews.drop(1)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertNotNull(vv.viewCache[1])
        assertTrue(1 in vv.viewCache.preparedViews)

        // Back consumes the saved position only when the prepared subview becomes visible.
        assertTrue(vv.goBack())
        val restoredScroll = vv.currentScroll()!!
        assertTrue("Inner scroller must request layout so saved scrollY restores", restoredScroll.isLayoutRequested)
        vv.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1024, 600)
        assertEquals("Prepared subview must restore its saved scrollY", 200, restoredScroll.scrollY)

        // A new tap on the same link starts at the top, even with a saved position and a warm tree.
        vv.navigateToView("home")
        vv.keptViews.drop(1)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertTrue(1 in vv.viewCache.preparedViews)
        assertEquals(200, vv.viewCache.droppedScrolls["sub"])
        val prepared = vv.viewCache.getValue(1)
        vv.navigateToView("sub", freshVisit = true)
        idleMs(100)
        assertTrue(vv.viewCache[1] === prepared)
        assertEquals(0, vv.currentScroll()!!.scrollY)
        assertNull(vv.viewCache.droppedScrolls["sub"])
    }

    @Test fun webFontAskedOnlyByPreparedViewDropsPreparedWithoutRebuildingShown() = preparedFont(false)

    @Test fun aFontRequestedOnlyByAnEvictedTreeKeepsHomeAndVisitedDrafts() = preparedFont(true)

    @Test fun aFontFirstRequestedDuringHiddenLayoutLeavesHomeIntact() = preparedFont(false, measureOnly = true)

    private fun preparedFont(evict: Boolean, measureOnly: Boolean = false) {
        val realFetcher = WebFonts.fetcher
        val realExecutor = WebFonts.executor
        val realCheckExecutor = WebFonts.checkExecutor
        val realPost = WebFonts.postToMain
        val queued = ArrayList<Runnable>()
        val posted = ArrayList<Runnable>()
        val pacifico = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/fixtures/fonts/pacifico.ttf").readBytes()
        val sheet = "/local/idle-$evict-$measureOnly.css"
        val cssUrl = "${FakeHaServer.BASE}$sheet"
        val fontUrl = "${FakeHaServer.BASE}/local/subonly.ttf"
        val css = "@font-face { font-family: 'SubOnlyFont'; src: url('/local/subonly.ttf') format('truetype'); }".toByteArray()
        val served = mapOf(cssUrl to css, fontUrl to pacifico)
        fun drainFonts() {
            var guard = 0
            while (queued.isNotEmpty() || posted.isNotEmpty()) {
                check(++guard < 200)
                while (queued.isNotEmpty()) queued.removeAt(0).run()
                while (posted.isNotEmpty()) posted.removeAt(0).run()
            }
        }
        // Older Robolectric loopers can leave work counted after they stop. Only this fixture's jobs can finish here.
        val previousJobs = WebFonts.pending.getAndSet(0)
        try {
            WebFonts.reset()
            WebFonts.fetcher = WebFonts.Fetcher { url, max, _ ->
                served[url]?.takeIf { it.size <= max }?.let { WebFonts.Fetched(it, url) }
            }
            WebFonts.executor = Executor { queued += it }
            WebFonts.checkExecutor = Executor { queued += it }
            WebFonts.postToMain = { posted += it }

            val store = EntityStore()
            store.putLocal(EntityState("todo.shopping", "0", mapOf("supported_features" to 1)))
            val vv = makeVitro(store)
            vv.resourcesList = listOf(LovelaceResource(sheet, "css"))
            var measured = false
            if (measureOnly) vv.testCards = { config, context ->
                if (config.title != "Sub") null else object : View(context.context) {
                    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                        measured = true
                        VitroFonts.typeface(this.context, 400, 14f, fontFamily = "SubOnlyFont")
                        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                    }
                }
            }
            vv.setThemes(
                ThemeCatalog(
                    themes = mapOf(
                        "sub_font" to ThemeCatalog.ThemeDefinition(mapOf("ha-font-family-body" to "'SubOnlyFont', sans-serif")),
                    ),
                ),
            )
            val dash = dashboard(
                listOf(
                    masonryView("home", "Home", listOf(navButton("Open sub", "/lovelace/sub"), markdownCard("Home"))),
                    masonryView("sub", "Sub", listOf(markdownCard("Sub"))) { if (!measureOnly) put("theme", "sub_font") },
                    masonryView("form", "Form", listOf(JSONObject().put("type", "todo-list").put("entity", "todo.shopping"))),
                ),
            )
            vv.setDashboard(dash, null)
            // Drain initial stylesheet fetch so WebFonts knows the sheet doesn't declare Home's font.
            drainFonts()
            idleMs(50)
            vv.navigateToView("form")
            findFirstEditText(vv.viewCache.getValue(2))!!.setText("unsent note")
            vv.navigateToView("home")
            val homeRootBefore = vv.viewCache[0]!!

            // Prepare view 1 off-screen: it asks for 'SubOnlyFont' (queued in `queued`, not drained yet).
            idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
            assertNotNull(vv.viewCache[1])
            assertTrue(1 in vv.viewCache.preparedViews)
            if (measureOnly) assertTrue(measured)
            assertTrue("Prepared view must have queued SubOnlyFont fetch", queued.isNotEmpty())
            assertEquals(setOf(1), vv.viewCache.preparedFontWaiters)
            assertFalse("Only the prepared card asked for this face", vv.viewCache.shownWaitsForFont)
            assertEquals(vv.viewCache.lastPreparedFontAskCount, VitroFonts.loadingAskCount)
            assertSame(homeRootBefore, vv.viewCache[0])

            if (evict) vv.keptViews.drop(1)
            drainFonts()
            val home = vv.viewCache[0]
            assertNull("Prepared view waiting for the font must be dropped", vv.viewCache[1])
            vv.navigateToView("form")
            assertEquals("unsent note", findFirstEditText(vv.viewCache.getValue(2))!!.text.toString())
            assertSame(homeRootBefore, home)
        } finally {
            drainFonts()
            WebFonts.reset()
            WebFonts.fetcher = realFetcher
            WebFonts.executor = realExecutor
            WebFonts.checkExecutor = realCheckExecutor
            WebFonts.postToMain = realPost
            WebFonts.pending.addAndGet(previousJobs)
            VitroFonts.family = VitroFonts.HA_DEFAULT
            File(HaPageData.cacheDir(activity), "vitro-fonts").deleteRecursively()
        }
    }

    @Test fun preLayoutPreparedSubtractsContentHostSidePadding() {
        val store = EntityStore()
        val vv = makeVitro(store)
        val insets = android.view.WindowInsets.Builder()
            .setInsets(android.view.WindowInsets.Type.systemBars(), android.graphics.Insets.of(40, 0, 20, 0))
            .build()
        vv.dispatchApplyWindowInsets(insets)
        vv.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1024, 600)
        val dash = dashboard(
            listOf(
                masonryView("home", "Home", listOf(navButton("Open sub", "/lovelace/sub"), markdownCard("Home"))),
                masonryView("sub", "Sub", listOf(markdownCard("Padded"))),
            ),
        )
        vv.setDashboard(dash, null)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        val prepared = vv.viewCache[1]!!
        assertEquals(1024 - 40 - 20, prepared.width)
        assertEquals(40, prepared.left)
    }

    private fun assertSame(expected: Any?, actual: Any?) {
        assertTrue("Expected same instance", expected === actual)
    }

    private fun collectFrames(vv: VitroView): ArrayDeque<Runnable> {
        val frames = ArrayDeque<Runnable>()
        vv.scheduler.postSlice = { next, _ ->
            frames.addLast(next)
            val cancel = { frames.remove(next); Unit }
            cancel
        }
        return frames
    }

    @Test fun assistStopsAnActiveBuildAndDelaysTheNextSliceUntilIdle() {
        val vv = makeVitro(EntityStore())
        val frames = collectFrames(vv)
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Open next", "/lovelace/next"), markdownCard("Home"))),
            masonryView("next", "Next", List(25) { markdownCard("Card $it") }),
        )), null)
        while (frames.isNotEmpty()) frames.removeFirst().run()
        vv.cover.assistCovering = true
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 100)
        assertTrue(frames.isEmpty())
        vv.cover.assistCovering = false
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 100)
        while (frames.isNotEmpty() && vv.viewCache[1] == null) frames.removeFirst().run()
        assertEquals(false, vv.scheduler.building?.foreground)
        vv.cover.assistCovering = true
        assertNull(vv.scheduler.building)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 100)
        assertTrue(frames.isEmpty())
        vv.cover.assistCovering = false
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 100)
        while (frames.isNotEmpty()) frames.removeFirst().run()
        assertTrue(1 in vv.viewCache.preparedViews && 1 !in vv.viewCache.unfinished)
    }

    @Test fun aStateArrivingAfterTheScanButBeforeTheWatchWakesPreparation() {
        val store = EntityStore()
        val vv = makeVitro(store)
        vv.holdFirstBuildForStatesMs = 1_000L
        var plans = 0
        vv.idlePreparer.onTiming = { stage, _, _ ->
            // The first plan ranks the views. The second has just found a missing state.
            if (stage == "plan" && ++plans == 2) store.putLocal(EntityState("light.late", "on", emptyMap()))
        }
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Open late", "/lovelace/late"), markdownCard("Home"))),
            masonryView("late", "Late", listOf(JSONObject().put("type", "tile").put("entity", "light.late"))),
        )), null)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 1_000)
        assertTrue(plans >= 2)
        assertTrue(1 in vv.viewCache.preparedViews)
    }

    /** Opening doesn't wait for a state Home Assistant refused to give ([EntityStore.isSettled]), so preparing doesn't either. */
    @Test fun aRefusedReadHoldsNeitherPreparationNorThePreparedView() {
        val store = EntityStore()
        val subscription = Any()
        store.resetSnapshot(subscription)
        val vv = makeVitro(store)
        vv.holdFirstBuildForStatesMs = 1_000L
        val tile = JSONObject().put("type", "tile").put("entity", "light.refused")
        val gauge = JSONObject().put("type", "gauge").put("entity", "sensor.refused")
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Open room", "/lovelace/room"))),
            masonryView("room", "Room", listOf(tile, gauge)),
        )), null)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 1_000)
        assertNull("nothing is known yet", vv.viewCache[1])
        requireNotNull(store.recordFailure(setOf("light.refused", "sensor.refused"), subscription)).invoke()
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 1_000)
        assertTrue(1 in vv.viewCache.preparedViews)
        val tree = vv.viewCache[1]
        vv.navigateToView("room")
        assertSame(tree, vv.viewCache[1])
        assertFalse(vv.scheduler.isHoldingForStates)
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun deferredSectionTitleUsesTheSameFaceAsAFreshBuild() {
        val vv = makeVitro(EntityStore())
        fun font(family: String) = ThemeCatalog.ThemeDefinition(mapOf("ha-font-family-body" to family))
        vv.setThemes(ThemeCatalog(themes = mapOf("reading" to font("serif"), "code" to font("monospace"))))
        // Nonempty strings become heading cards. Zero stays on the grid as the plain title "0".
        val section = JSONObject().put("type", "grid").put("title", 0).put("cards", JSONArray().put(markdownCard("Card")))
        val config = dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Open rooms", "/lovelace/rooms"), markdownCard("Home"))) { put("theme", "reading") },
            JSONObject().put("path", "rooms").put("type", "sections").put("theme", "code").put("sections", JSONArray().put(section)),
        ))
        fun title(view: View): TextView? = when (view) {
            is TextView -> view.takeIf { it.text.toString() == "0" }
            is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { title(view.getChildAt(it)) }
            else -> null
        }
        try {
            vv.setDashboard(config, null)
            idleMs(IdleViewPreparer.IDLE_DELAY_MS + 1_000)
            assertEquals("serif", VitroFonts.family)
            assertEquals("0", config.views[1].sections.single().title)
            val prepared = checkNotNull(title(vv.viewCache.getValue(1))).typeface
            assertEquals("monospace", VitroFonts.familyFor(vv.resolveViewTheme(config.views[1])))
            vv.navigateToView("rooms")
            vv.renderView(1, forceRebuild = true)
            assertSame(checkNotNull(title(vv.viewCache.getValue(1))).typeface, prepared)
        } finally {
            VitroFonts.family = VitroFonts.HA_DEFAULT
        }
    }

    @Test fun hidingATallCardDuringPreparationBringsLaterCardsIntoTheFirstFrame() {
        val store = EntityStore()
        store.putLocal(EntityState("light.switch", "on", emptyMap()))
        val vv = makeVitro(store)
        val condition = JSONObject().put("condition", "state").put("entity", "light.switch").put("state", "on")
        val tall = JSONObject().put("type", "vertical-stack").put("cards", JSONArray(List(16) { markdownCard("Tall $it") }))
        val gated = JSONObject().put("type", "conditional").put("conditions", JSONArray().put(condition)).put("card", tall)
        val dash = dashboard(listOf(
            masonryView("home", "Home", listOf(markdownCard("Home"))),
            masonryView("next", "Next", List(3) { gated } + List(30) { markdownCard("Later $it") }),
        ))
        vv.setDashboard(dash, null)
        val next = dash.views[1]
        vv.buildView(1, next, vv.resolveViewTheme(next), sliceAll = true)
        assertFalse(vv.viewCache.unfinished.getValue(1).steps.last().firstScreen)
        store.putLocal(EntityState("light.switch", "off", emptyMap()))
        var clock = 0L
        vv.scheduler.sliceClock = { clock += 20L; clock }
        vv.navigateToView("next")
        val texts = collectTexts(vv.viewCache.getValue(1))
        assertTrue(texts.any { it.contains("Later 0") })
        assertFalse(texts.any { it.contains("Later 29") })
    }

    /** The first screen goes by the height there is as the page opens, on a page that keeps its tree: the keyboard, a bar. */
    private fun anotherHeightWhileHalfPrepared(from: Int, to: Int, sections: Boolean) {
        val vv = makeVitro(EntityStore())
        fun height(px: Int) {
            vv.layoutParams.height = px
            vv.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1024, px)
        }
        height(from)
        val cards = List(60) { markdownCard("Card $it") }
        val next = if (!sections) masonryView("next", "Next", cards) else {
            JSONObject().put("path", "next").put("type", "sections").put("max_columns", 1)
                .put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray(cards))))
        }
        val dash = dashboard(listOf(masonryView("home", "Home", listOf(markdownCard("Home"))), next))
        var clock = 0L
        vv.scheduler.sliceClock = { clock += 20L; clock }
        val frames = collectFrames(vv)
        vv.setDashboard(dash, null)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        vv.buildHiddenForTest(1)
        while (frames.isNotEmpty() && vv.viewCache.unfinished[1]?.prepSteps?.isEmpty() != true) frames.removeFirst().run()
        val tree = vv.viewCache.getValue(1)
        val planned = vv.viewCache.unfinished.getValue(1).steps.count { it.firstScreen }
        height(to)
        vv.navigateToView("next")
        assertTrue("the page isn't thrown away for it", tree === vv.viewCache[1])
        val shown = collectTexts(tree).count { it.startsWith("Card ") }

        val fresh = makeVitro(EntityStore())
        fresh.layoutParams.height = to
        fresh.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(to, View.MeasureSpec.EXACTLY))
        fresh.layout(0, 0, 1024, to)
        fresh.scheduler.sliceClock = { clock += 20L; clock }
        collectFrames(fresh)
        fresh.setDashboard(dash, null)
        fresh.idlePreparer.stop()
        fresh.navigateToView("next")
        val expected = collectTexts(fresh.viewCache.getValue(1)).count { it.startsWith("Card ") }
        assertNotEquals("the heights make a difference", planned, expected)
        assertEquals(expected, shown)
    }

    @Test fun aTallerScreenOpensAHalfPreparedMasonryPageWhole() = anotherHeightWhileHalfPrepared(from = 300, to = 1_000, sections = false)
    @Test fun aLowerScreenBuildsNoMoreOfAMasonryPageThanItShows() = anotherHeightWhileHalfPrepared(from = 1_000, to = 300, sections = false)
    @Test fun aTallerScreenOpensAHalfPreparedSectionsPageWhole() = anotherHeightWhileHalfPrepared(from = 300, to = 1_000, sections = true)

    /** A section that turns out hidden brings cards of the next one forward, as the last step of the page's frame. They wait too. */
    @Test fun cardsThatComeForwardForAHiddenSectionWaitWithTheirPage() {
        val store = EntityStore()
        store.putLocal(EntityState("light.switch", "on", emptyMap()))
        val vv = makeVitro(store)
        fun whenIts(state: String) = JSONArray().put(JSONObject().put("condition", "state").put("entity", "light.switch").put("state", state))
        fun section(cards: List<JSONObject>) = JSONObject().put("type", "grid").put("cards", JSONArray(cards))
        fun tile() = JSONObject().put("type", "tile").put("entity", "light.switch").put("visibility", whenIts("off"))
        val tall = section(List(32) { markdownCard("Tall $it") }).put("visibility", whenIts("on"))
        val dash = dashboard(listOf(
            masonryView("home", "Home", listOf(markdownCard("Home"))),
            JSONObject().put("path", "next").put("type", "sections").put("max_columns", 1).put("sections", JSONArray().put(tall).put(section(List(30) { tile() }))),
        ))
        var clock = 0L
        vv.scheduler.sliceClock = { clock += 20L; clock }
        val frames = collectFrames(vv)
        vv.setDashboard(dash, null)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        vv.buildHiddenForTest(1)
        // The plan is made with the first section shown. It hides before it's built.
        frames.removeFirst().run()
        store.putLocal(EntityState("light.switch", "off", emptyMap()))
        while (frames.isNotEmpty() && vv.viewCache.unfinished[1]?.prepSteps?.isEmpty() != true) frames.removeFirst().run()
        fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
        val cards = all(vv.viewCache.getValue(1)).filterIsInstance<CardSurface>()
        assertTrue("some came forward", cards.isNotEmpty())
        assertTrue("${cards.count { !it.paused }} of ${cards.size} don't wait", cards.all { it.paused && it.hiddenByView })
        idleMs(50)
        store.putLocal(EntityState("light.switch", "on", emptyMap()))
        assertTrue("nor do their conditions", org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).isIdle)
    }

    @Test fun aHiddenSectionMakesRoomForTheNextSectionBeforeOpening() {
        val store = EntityStore()
        store.putLocal(EntityState("light.switch", "on", emptyMap()))
        val vv = makeVitro(store)
        val condition = JSONObject().put("condition", "state").put("entity", "light.switch").put("state", "on")
        fun section(cards: List<JSONObject>) = JSONObject().put("type", "grid").put("cards", JSONArray(cards))
        val tall = section(List(32) { markdownCard("Tall $it") }).put("visibility", JSONArray().put(condition))
        val after = section(List(30) { markdownCard("Later $it") })
        val dash = dashboard(listOf(
            masonryView("home", "Home", listOf(markdownCard("Home"))),
            JSONObject().put("path", "next").put("type", "sections").put("max_columns", 1)
                .put("sections", JSONArray().put(tall).put(after)),
        ))
        var clock = 0L
        vv.scheduler.sliceClock = { clock += 20L; clock }
        val frames = collectFrames(vv)
        vv.setDashboard(dash, null)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        vv.buildHiddenForTest(1)
        while (frames.isNotEmpty() && vv.viewCache.unfinished[1]?.prepSteps?.isEmpty() != true) frames.removeFirst().run()
        assertTrue(vv.viewCache.unfinished.getValue(1).steps.isNotEmpty())
        store.putLocal(EntityState("light.switch", "off", emptyMap()))
        vv.navigateToView("next")
        val texts = collectTexts(vv.viewCache.getValue(1))
        assertTrue(texts.any { it.contains("Later 0") })
        assertFalse(texts.any { it.contains("Later 29") })
    }

    @Test fun aPreparedHomeVisitedBeforeTheLowMemoryDropRunsIsKept() {
        val vv = makeVitro(EntityStore())
        vv.keptViews.home = { 1 }
        vv.setDashboard(dashboard(listOf(
            masonryView("next", "Next", listOf(navButton("Open home", "/lovelace/home"), markdownCard("Next"))),
            masonryView("home", "Home", listOf(markdownCard("Home"))),
        )), null)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        val home = vv.viewCache.getValue(1)
        assertTrue(1 in vv.viewCache.preparedViews)
        vv.mainHandler.post {
            vv.keptViews.lowMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            vv.navigateToView("home")
            vv.navigateToView("next")
        }
        ShadowLooper.idleMainLooper()
        assertSame(home, vv.viewCache[1])
    }

    @Test fun aPersonTileWaitsForPromotionBeforeFollowingItsZones() {
        val store = EntityStore()
        store.putLocal(EntityState("person.alex", "home", mapOf("in_zones" to listOf("zone.test"))))
        val watches = mutableListOf<String>()
        val vv = makeVitro(store, watchEntity = { watches += it })
        val tile = JSONObject().put("type", "tile").put("entity", "person.alex")
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Open people", "/lovelace/people"), markdownCard("Home"))),
            masonryView("people", "People", listOf(tile, tile)),
        )), null)
        idleMs(3_000)
        assertTrue(1 in vv.viewCache.preparedViews)
        assertTrue(watches.isEmpty())
        vv.keptViews.drop(1)
        vv.idlePreparer.onUserActivity()
        idleMs(3_000)
        assertTrue(1 in vv.viewCache.preparedViews)
        assertTrue(watches.isEmpty())
        vv.navigateToView("people")
        assertEquals(1, watches.count { it == "zone.test" })
    }

    @Test fun anEmptyFilterDoesNotLeaveTheFirstScreenBlank() {
        val store = EntityStore()
        store.putLocal(EntityState("light.office", "off", emptyMap()))
        val vv = makeVitro(store)
        val filter = JSONObject("""{"type":"entity-filter","show_empty":false,"entities":["light.office"],
            "state_filter":["on"],"grid_options":{"rows":16}}""")
        fun section(cards: List<JSONObject>) = JSONObject().put("type", "grid").put("cards", JSONArray(cards))
        val controls = section(List(30) { markdownCard("Control $it") })
        val dash = dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Open next", "/lovelace/next"), markdownCard("Home"))),
            JSONObject().put("path", "next").put("type", "sections").put("max_columns", 1)
                .put("sections", JSONArray().put(section(listOf(filter))).put(controls)),
        ))
        var clock = 0L
        vv.scheduler.sliceClock = { clock += 20L; clock }
        val frames = collectFrames(vv)
        vv.setDashboard(dash, null)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 50)
        while (frames.isNotEmpty() && vv.viewCache.unfinished[1]?.prepSteps?.isEmpty() != true) frames.removeFirst().run()
        val prepared = vv.viewCache[1]
        assertNotNull(prepared)
        vv.navigateToView("next")
        assertTrue(prepared === vv.viewCache[1])
        assertTrue(collectTexts(vv.viewCache.getValue(1)).any { "Control 0" in it })
    }

    @Test fun aVisibleGraphCanDrawWhileTheNextTabIsStillPreparing() {
        val vv = makeVitro(EntityStore())
        val frames = collectFrames(vv)
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Open next", "/lovelace/next"), markdownCard("Home"))),
            masonryView("next", "Next", List(40) { markdownCard("Card $it") }),
        )), null)
        idleMs(3_000)
        while (frames.isNotEmpty() && vv.scheduler.building == null) frames.removeFirst().run()
        assertTrue(vv.scheduler.building?.foreground == false)
        var drawn = false
        vv.session!!.graphTurns.ask(vv.viewCache.getValue(0)) { drawn = true }
        idleMs(100)
        assertTrue(drawn)
        assertTrue(1 in vv.viewCache.unfinished)
        idleMs(3_000)
        while (frames.isNotEmpty()) frames.removeFirst().run()
        assertFalse(1 in vv.viewCache.unfinished)
    }

    @Test fun aGrowingFirstCandidateStopsBeforeFinishing() = oversizedCandidate(first = true)

    @Test fun afterVisitingTheFirstLinkTheSecondGetsItsOwnSizeCheck() = oversizedCandidate(first = false)

    private fun oversizedCandidate(first: Boolean) {
        var allowance = 6L
        val vv = makeVitro(EntityStore(), memory = {
            IdleViewPreparer.MemorySnapshot((64L + 4 * allowance) shl 20, 64L shl 20, 1024L shl 20, false)
        })
        var made = 0
        vv.testCards = { config, _ ->
            if (config.type == "button" && !config.raw.has("tap_action")) made++
            null
        }
        val heavy = masonryView("heavy", "Heavy", List(80) { JSONObject().put("type", "button").put("name", "Button $it") })
        val small = masonryView("small", "Small", listOf(navButton("Open heavy", "/lovelace/heavy")))
        val targets = if (first) listOf(heavy, small) else listOf(small, heavy)
        val links = targets.map { navButton(it.getString("title"), "/lovelace/" + it.getString("path")) }
        val home = masonryView("home", "Home", links)
        vv.setDashboard(dashboard(listOf(home) + targets), null)
        val index = if (first) 1 else 2
        idleMs(10_000)
        if (!first) {
            assertEquals(setOf(1), vv.viewCache.preparedViews)
            assertEquals(0, made)
            vv.navigateToView("small")
            idleMs(10_000)
        }
        assertTrue("built $made buttons", made in 1 until 80)
        assertNull(vv.viewCache[index])
        assertNotNull(vv.viewCache[3 - index])
        val before = made
        vv.idlePreparer.onUserActivity()
        idleMs(10_000)
        assertEquals(before, made)
        allowance = 32
        if (first) vv.navigateToView("small")
        vv.idlePreparer.onUserActivity()
        idleMs(10_000)
        assertTrue(made > before)
    }

    @Test fun headroomIsCheckedAgainAtTheFinalLayout() {
        var available = 256L
        val vv = makeVitro(EntityStore(), memory = {
            IdleViewPreparer.MemorySnapshot(available shl 20, 64L shl 20, 1024L shl 20, false)
        })
        vv.idlePreparer.onTiming = { phase, index, _ -> if (index == 1 && phase == "slice") available = 68L }
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Open next", "/lovelace/next"), markdownCard("Home"))),
            masonryView("next", "Next", listOf(markdownCard("Next"))),
        )), null)
        idleMs(4_000)
        assertEquals(68L, available)
        assertNull(vv.viewCache[1])
    }

    @Test fun controlsThatComeOnlineBeforePromotionAppearOnFirstShow() {
        val store = EntityStore()
        val cards = listOf("cover" to "position", "fan" to "percentage", "light" to "brightness").map { (type, control) ->
            val id = "$type.office"
            store.putLocal(EntityState(id, "unavailable", mapOf("supported_color_modes" to listOf("onoff"))))
            JSONObject().put("type", "custom:mushroom-$type-card").put("entity", id).put("show_${control}_control", true)
        }
        val vv = makeVitro(store)
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Open next", "/lovelace/next"), markdownCard("Home"))),
            masonryView("next", "Next", cards),
        )), null)
        idleMs(3_000)
        val prepared = vv.viewCache.getValue(1)
        store.putLocal(EntityState("cover.office", "open", mapOf("supported_features" to 4, "current_position" to 60)))
        store.putLocal(EntityState("fan.office", "on", mapOf("supported_features" to 1, "percentage" to 60)))
        store.putLocal(EntityState("light.office", "on", mapOf("supported_color_modes" to listOf("brightness"), "brightness" to 120)))
        idleMs(200)
        vv.navigateToView("next")
        assertTrue(prepared !== vv.viewCache[1])
        fun sliders(v: View): Int = when {
            v is dev.glassworks.engine.vitro.cards.HaHorizontalSliderView && v.isShown -> 1
            v is ViewGroup -> (0 until v.childCount).sumOf { sliders(v.getChildAt(it)) }
            else -> 0
        }
        assertEquals(3, sliders(vv.viewCache.getValue(1)))
    }

    @Test fun openingWithinTheGracePeriodDoesNotStartAnAlreadyHiddenAlarmCard() {
        val store = EntityStore()
        fun show(value: String) = store.putLocal(EntityState("light.switch", value, emptyMap()))
        show("on")
        store.putLocal(EntityState("alarm_control_panel.home", "disarmed", mapOf("code_format" to "number")))
        val requests = mutableListOf<String>()
        val vv = makeVitro(store,
            callWs = { message, done -> requests += message.getString("type"); done(false, null, null) },
            subscribeWs = { message, _, _ -> requests += message.getString("type"); {} },
        )
        val condition = JSONObject().put("condition", "state").put("entity", "light.switch").put("state", "on")
        val alarm = JSONObject().put("type", "alarm-panel").put("entity", "alarm_control_panel.home")
            .put("visibility", JSONArray().put(condition))
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf(markdownCard("Home"))),
            masonryView("next", "Next", listOf(alarm)),
        )), null)
        idleMs(3_000)
        vv.buildHiddenForTest(1)
        assertTrue(1 in vv.viewCache.preparedViews)
        show("off")
        idleMs(500)
        vv.navigateToView("next")
        idleMs(100)
        assertTrue(requests.toString(), requests.isEmpty())
        show("on")
        idleMs(100)
        assertTrue("config/entity_registry/get" in requests)
    }

    @Test fun aLinkedRoomWithBadgesAndNormalControlsCanBePreparedAndRebuiltOnCapabilityChange() {
        val store = EntityStore()
        val ids = listOf("light.room", "cover.room", "fan.room")
        for (id in ids) store.putLocal(EntityState(id, "off", mapOf("supported_features" to 0)))
        val vv = makeVitro(store)
        val room = JSONObject("""{"path":"room","type":"sections","subview":true,
            "badges":[{"type":"entity","entity":"light.room"}],
            "sections":[{"type":"grid","cards":[
            {"type":"heading","heading":"Room"},
            {"type":"tile","entity":"light.room","features":[{"type":"light-brightness"}]},
            {"type":"tile","entity":"cover.room","features":[{"type":"cover-position"}]},
            {"type":"tile","entity":"fan.room","features":[{"type":"fan-speed"}]},
            {"type":"entities","entities":["light.room","cover.room","fan.room"]}]}]}""")
        val home = masonryView("home", "Home", listOf(navButton("Room", "/lovelace/room")))
        val dash = dashboard(listOf(home, room))
        for (id in ids) {
            vv.setDashboard(dash, "home")
            idleMs(3_000)
            val prepared = vv.viewCache.getValue(1)
            assertFalse(1 in vv.viewCache.unfinished)
            val attributes = when (id) {
                "light.room" -> mapOf("supported_color_modes" to listOf("brightness"))
                "cover.room" -> mapOf("supported_features" to 4)
                else -> mapOf("supported_features" to 1)
            }
            store.putLocal(EntityState(id, "on", attributes))
            vv.navigateToView("room")
            assertTrue(id, prepared !== vv.viewCache.getValue(1))
        }
    }

    @Test fun skipsUnboundedWorkAndPreparesTheNextLink() {
        val vv = makeVitro(EntityStore())
        val pins = List(20) { markdownCard("Pin $it").put("card_mod", JSONObject().put("style", ":host { position: fixed; }")) }
        val rows = JSONObject().put("type", "glance").put("entities", JSONArray(List(50) { "sensor.item_$it" }))
        val built = mutableListOf<Int>()
        vv.idlePreparer.onTiming = { phase, index, _ -> if (phase == "buildView") built += index }
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf("pins", "rows", "next").map { navButton(it, "/lovelace/$it") }),
            masonryView("pins", "Pins", pins),
            masonryView("rows", "Rows", listOf(rows)),
            masonryView("next", "Next", listOf(markdownCard("Ready"))),
        )), null)
        idleMs(4_000)
        assertEquals(listOf(3), built)
        assertEquals(setOf(3), vv.viewCache.preparedViews)
    }

    @Test fun timedCardsDoNotRegisterChecksUntilOpened() {
        val vv = makeVitro(EntityStore())
        val card = markdownCard("Evening").put("visibility", JSONArray("""[{"condition":"time","after":"20:00","before":"22:00"}]"""))
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Room", "/lovelace/room"))),
            masonryView("room", "Room", listOf(card)),
        )), null)
        idleMs(10 * 60_000L)
        val root = vv.viewCache.getValue(1)
        assertTrue(vv.periodicChecks.isEmpty())
        vv.navigateToView("room")
        assertSame(root, vv.viewCache[1])
        assertEquals(1, vv.periodicChecks.size)
    }

    @Test fun linkedClaritySamplesUseTheSameEligibilityChecksAsThePlanner() {
        fun sample(name: String) = JSONObject(javaClass.classLoader!!.getResource("clarity/clarity-$name.json")!!.readText())
        val store = EntityStore()
        store.applyCompressedEvent(JSONObject().put("a", sample("states")), snapshotScope = emptySet())
        val vv = makeVitro(store)
        val source = sample("lovelace").getJSONArray("views")
        val links = (0 until source.length()).map { navButton("Sample $it", "/lovelace/sample$it") }
        val targets = links.indices.map { source.getJSONObject(it).put("path", "sample$it").put("subview", true) }
        val dash = dashboard(listOf(masonryView("home", "Home", links)) + targets)
        vv.setDashboard(dash, null)
        assertEquals(links.size, vv.linkedViewIndices(dash, dash.views.first()).size)
        assertEquals((1..7).toList(), vv.idlePreparer.rankedCandidates(dash))
        idleMs(6_000)
        assertEquals(setOf(1, 2, 3, 4, 5, 6), vv.viewCache.preparedViews)
    }

    @Test fun aChangeOfRoleDropsTheUnvisitedTreeEvenWhenTheIdIsUnchanged() {
        var admin = true
        val vv = makeVitro(EntityStore(), haUser = { JSONObject().put("id", "alice").put("is_admin", admin) })
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Room", "/lovelace/room"))),
            masonryView("room", "Room", listOf(markdownCard("Room"))),
        )), null)
        idleMs(3_000)
        val before = vv.viewCache.getValue(1)
        admin = false
        vv.userChanged()
        assertNull(vv.viewCache[1])
        idleMs(3_000)
        assertTrue(before !== vv.viewCache.getValue(1))
    }

    /** A card that picks its rows from all states waits for its page, beside cards that are ready. */
    @Test fun aFilterBesideReadyCardsPicksItsRowsAsThePageOpens() {
        val store = EntityStore()
        store.applyCompressedEvent(
            JSONObject("""{"a":{"light.one":{"s":"on","a":{"friendly_name":"One"}},"light.two":{"s":"off","a":{"friendly_name":"Two"}}}}"""), snapshotScope = emptySet(),
        )
        val vv = makeVitro(store)
        val filter = JSONObject("""{"type":"custom:auto-entities","card":{"type":"glance"},"filter":{"include":[{"domain":"light","state":"on"}]}}""")
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Lights", "/lovelace/lights"))),
            masonryView("lights", "Lights", listOf(markdownCard("Ready"), filter, markdownCard("After"))),
        )), null)
        idleMs(4_000)
        assertTrue(1 in vv.viewCache.preparedViews)
        val tree = vv.viewCache.getValue(1)
        assertTrue(collectTexts(tree).let { "Ready" in it && "After" in it && "One" !in it })
        store.putLocal(EntityState("light.one", "off", mapOf("friendly_name" to "One")))
        store.putLocal(EntityState("light.two", "on", mapOf("friendly_name" to "Two")))
        vv.navigateToView("lights")
        idleMs(1_000)
        assertSame(tree, vv.viewCache[1])
        assertTrue(collectTexts(tree).toString(), collectTexts(tree).let { "Two" in it && "One" !in it })
    }

    @Test fun aPlantAsksForItsSensorsOnlyWhenOpened() {
        val calls = mutableListOf<String>()
        val store = EntityStore()
        val sensors = mapOf("moisture" to "sensor.soil")
        store.putLocal(EntityState("plant.fern", "ok", mapOf("sensors" to sensors, "moisture" to 40)))
        val vv = makeVitro(store, watchEntity = { calls += it })
        val plant = JSONObject().put("type", "plant-status").put("entity", "plant.fern")
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Garden", "/lovelace/garden"))),
            masonryView("garden", "Garden", listOf(plant)),
        )), null)
        idleMs(3_000)
        assertTrue(calls.isEmpty())
        assertTrue(1 in vv.viewCache.preparedViews)
        vv.navigateToView("garden")
        assertEquals(listOf("sensor.soil"), calls)
    }

    @Test fun bothLinksWaitAndTheOtherOneStaysReadyAfterAVisit() {
        val vv = makeVitro(EntityStore())
        val links = listOf("a", "b").map { navButton(it, "/lovelace/$it") }
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", links),
            masonryView("a", "A", listOf(markdownCard("A"))) { put("subview", true) },
            masonryView("b", "B", listOf(markdownCard("B"))) { put("subview", true) },
        )), null)
        idleMs(4_000)
        assertEquals(setOf(1, 2), vv.viewCache.preparedViews)
        val b = vv.viewCache.getValue(2)
        val a = vv.viewCache.getValue(1)
        vv.navigateToView("a")
        vv.navigateToView("home")
        idleMs(4_000)
        assertSame(a, vv.viewCache[1])
        assertSame(b, vv.viewCache[2])
        assertEquals(setOf(2), vv.viewCache.preparedViews)
    }

    @Test fun activeForegroundHaMotionPausesOffscreenPreparation() {
        val vv = makeVitro(EntityStore())
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Rooms", "/lovelace/rooms"))),
            masonryView("rooms", "Rooms", listOf(markdownCard("Kitchen"))),
        )), null)
        val anim = checkNotNull(dev.glassworks.engine.vitro.cards.HaMotion.run(vv, 180L) {})
        assertTrue(dev.glassworks.engine.vitro.cards.HaMotion.movesOn(vv))
        assertFalse("off-screen prep pauses while a foreground transition runs", vv.idlePreparer.mayContinueOffscreen())
        anim.cancel()
        assertFalse(dev.glassworks.engine.vitro.cards.HaMotion.movesOn(vv))
        assertTrue(vv.idlePreparer.mayContinueOffscreen())
    }

    /** A gauge sweeps for a second per value: on a live power meter it never rests. */
    @Test fun aGaugeThatNeverRestsHoldsPreparationBackOnlyForAWhile() {
        val store = EntityStore()
        fun watts(n: Int) = store.putLocal(EntityState("sensor.power", "$n", mapOf("unit_of_measurement" to "W")))
        watts(0)
        val vv = makeVitro(store)
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Rooms", "/lovelace/rooms"), JSONObject().put("type", "gauge").put("entity", "sensor.power").put("max", 1000))),
            masonryView("rooms", "Rooms", List(12) { markdownCard("Kitchen $it") }),
        )), null)
        var waited = 0
        while (waited < 60_000 && (1 !in vv.viewCache || 1 in vv.viewCache.unfinished)) {
            watts(100 + waited / 900 % 2 * 500)
            idleMs(900)
            waited += 900
        }
        assertTrue("the other page is ready after $waited ms", waited <= 15_000)
    }

    /** Another window's, or one on a page that isn't shown: nobody's frame here waits for it. */
    @Test fun whatMovesElsewhereDoesntHoldPreparationBack() {
        val other = Robolectric.buildActivity(Activity::class.java).setup().get()
        val away = View(other).also(other::setContentView)
        checkNotNull(dev.glassworks.engine.vitro.cards.HaMotion.run(away, 600_000L) {})
        val vv = makeVitro(EntityStore())
        vv.setDashboard(dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Rooms", "/lovelace/rooms"))),
            masonryView("rooms", "Rooms", listOf(markdownCard("Kitchen"))),
        )), null)
        idleMs(IdleViewPreparer.IDLE_DELAY_MS + 500)
        assertTrue("prepared as if nothing moved", 1 in vv.viewCache.preparedViews && 1 !in vv.viewCache.unfinished)
    }

    /** A card pinned with `position: fixed` takes no column: with fewer cards than columns, the page isn't built again for that. */
    @Test fun aPinnedCardDoesntBuildThePageAgainAtEveryLayout() {
        val vv = makeVitro(EntityStore())
        // A page that builds itself again forever would never come back from here.
        var renders = 0
        vv.onThemeResolved = { check(++renders < 10) { "the page is built again and again" } }
        val pinned = markdownCard("Pinned").put("card_mod", JSONObject().put("style", "ha-card { position: fixed; bottom: 0; }"))
        vv.setDashboard(dashboard(listOf(masonryView("home", "Home", listOf(markdownCard("Kitchen"), pinned)))), null)
        val page = checkNotNull(vv.viewCache[0])
        assertTrue("it's pinned", vv.viewCache.overlayFrames.containsKey(0))
        repeat(5) {
            vv.requestLayout()
            vv.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1024, 600)
            idleMs(20)
            assertTrue("the same page after layout ${it + 1}", page === vv.viewCache[0])
        }
    }

    @Test fun offscreenFramePaceYieldsBusyFramesWithForwardProgressCap() {
        val vv = makeVitro(EntityStore())
        val pace = vv.scheduler.offscreenPace
        assertFalse("idle frame does not yield", pace.shouldYield(0L))
        assertFalse("2 ms frame does not yield", pace.shouldYield(2L))
        repeat(dev.glassworks.engine.vitro.ui.OffscreenFramePace.MAX_YIELDS) {
            assertTrue("busy frame yields", pace.shouldYield(dev.glassworks.engine.vitro.ui.OffscreenFramePace.FRAME_YIELD_MS))
        }
        assertFalse("caps consecutive yields for forward progress", pace.shouldYield(10L))
        assertEquals(4L, pace.budgetFor(2L))
    }

    @Test fun largeOffscreenMasonryViewChunksPrepStepsAndSplitsMediumEntitiesCards() {
        val store = EntityStore()
        for (i in 0 until 6) store.putLocal(EntityState("sensor.s$i", "21", mapOf("unit_of_measurement" to "C")))
        val threeRow = LovelaceParser.parseCard(JSONObject().put("type", "entities").put("entities", JSONArray(List(3) { "sensor.s$it" })))
        val fourRow = LovelaceParser.parseCard(JSONObject().put("type", "entities").put("entities", JSONArray(List(4) { "sensor.s$it" })))
        assertFalse(threeRow.needsParts())
        assertTrue(fourRow.needsParts())

        val vv = makeVitro(store)
        val bigCards = List(48) { markdownCard("Card $it") }
        val dash = dashboard(listOf(
            masonryView("home", "Home", listOf(navButton("Big", "/lovelace/big"))),
            masonryView("big", "Big", bigCards),
        ))
        vv.setDashboard(dash, null)
        val big = dash.views[1]
        vv.buildView(1, big, vv.resolveViewTheme(big), sliceAll = true)
        val unfinished = checkNotNull(vv.viewCache.unfinished[1])
        assertTrue("large off-screen masonry view queues prepSteps", unfinished.prepSteps.isNotEmpty())
        vv.navigateToView("big")
        assertTrue("opening mid-prep promotes first screen cleanly", collectTexts(vv.viewCache.getValue(1)).any { it.contains("Card 0") })
    }
}
