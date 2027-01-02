/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.camera.CameraKnowledge
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.camera.CameraStream
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.CameraStreamKind.HLS
import dev.glassworks.engine.vitro.camera.CameraStreamKind.WEB_RTC
import dev.glassworks.engine.vitro.camera.CameraVideoBudget
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.LiveCameraFeed
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.cards.PictureImageElement
import dev.glassworks.engine.vitro.cards.SwipeCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardColumn
import dev.glassworks.engine.vitro.ui.MasonryGap
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.TimeUnit

/**
 * End-to-end view-level tests for PR 2 (#4861):
 * - Off-screen camera cards open no stream after first layout, prefetch their snapshot, and wake in the wake band.
 * - On-screen-at-open cameras still start early during view build (0 ms delay vs main).
 * - Prepared unshown views (#4802 C) open no stream while hidden.
 * - Sheets, modal dialogs, and Assist over the dashboard pause `!foreground` camera drawing and resume on close.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h640dp-mdpi")
class CameraOffScreenAndOverlayTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private class RecordingStream(ctx: android.content.Context, val entityId: String, val kind: CameraStreamKind) : CameraStream {
        override val view: View = View(ctx)
        override var listener: CameraStream.Listener? = null
        override val closeWhenHidden: Boolean get() = kind == WEB_RTC
        val calls = ArrayList<String>()
        var closed = false
        override fun start() { calls += "start" }
        override fun setActive(active: Boolean) { calls += "active $active" }
        override fun setRendering(rendering: Boolean) { calls += "rendering $rendering" }
        override fun close() { closed = true; calls += "close" }
    }

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().visible().get() }
    private val made = ArrayList<RecordingStream>()
    private var caps = JSONObject().put("frontend_stream_types", JSONArray().put("web_rtc").put("hls"))

    private fun storeWith(vararg cams: String) = storeWith(cams.asList())

    private fun storeWith(cams: Iterable<String>) = EntityStore().apply {
        for (id in cams) {
            putLocal(EntityState(id, "streaming", mapOf("supported_features" to 2, "entity_picture" to "/api/camera_proxy/$id?token=t")))
        }
        putLocal(EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp")))
        for (i in 0 until 16) putLocal(EntityState("sensor.s$i", "10", mapOf("friendly_name" to "Sensor $i")))
    }

    private fun players(): CameraPlayers {
        val f = object : CameraStreamFactory {
            override fun create(entityId: String, kind: CameraStreamKind): CameraStream =
                RecordingStream(activity, entityId, kind).also { made += it }
        }
        return CameraPlayers(CameraStreamKind.values().associateWith { f })
    }

    private fun cardCtx(store: EntityStore, kinds: () -> JSONObject = { caps }) = VitroCardContext(
        context = activity,
        haBase = FakeHaServer.BASE,
        store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> },
        callWs = { msg, done ->
            if (msg.optString("type") == "camera/capabilities") done(true, kinds(), null) else done(false, null, null)
        },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
        cameraPlayers = players(),
    )

    private fun showWindow(v: View) {
        ReflectionHelpers.callInstanceMethod<Unit>(
            v, "dispatchWindowVisibilityChanged",
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, View.VISIBLE),
        )
    }

    private fun scrolled() = ReflectionHelpers.callInstanceMethod<Unit>(
        activity.window.decorView.viewTreeObserver, "dispatchOnScrollChanged",
    )

    @Before
    fun setUp() {
        LiveCameraFeed.stopAllForTests()
        CameraVideoBudget.reset()
        made.clear()
        caps = JSONObject().put("frontend_stream_types", JSONArray().put("web_rtc").put("hls"))
    }

    @After
    fun tearDown() {
        LiveCameraFeed.stopAllForTests()
        CameraVideoBudget.reset()
        HaDisplay.reset()
    }

    @Test
    fun offScreenCameraOpensNoStreamAtOpenPrefetchesSnapshotAndWakesOnScroll() {
        val store = storeWith("camera.below")
        val ctx = cardCtx(store)
        val scroll = ScrollView(activity)
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        col.addView(View(activity), LinearLayout.LayoutParams(360, 1100))
        val cam = PictureCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"picture-entity","entity":"camera.below","camera_view":"live","aspect_ratio":"16:9"}""")))
        val askedSnapshots = ArrayList<String>()
        cam.feedForTests!!.snapshotsForTests = { askedSnapshots += it }
        col.addView(cam, LinearLayout.LayoutParams(360, 200))
        scroll.addView(col)
        activity.setContentView(scroll, ViewGroup.LayoutParams(360, 640))
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()

        assertTrue("no stream opened for off-screen camera at open", made.isEmpty())
        assertEquals("snapshot prefetched while off screen", listOf("/api/camera_proxy/camera.below?token=t"), askedSnapshots)

        // Scrolling closer within the 1-screen wake band (away drops from ~460 to ~360 <= 640) wakes the stream.
        scroll.scrollTo(0, 100)
        scrolled()
        ShadowLooper.idleMainLooper()
        assertEquals("stream opened once scrolled into wake band", 1, made.count { !it.closed && it.kind == WEB_RTC })
    }

    @Test
    fun preparedCameraViewOpensOnlyItsVisibleStreamOnTheFirstFrame() = preparedCameras(planned = false)

    @Test
    fun idlePlannerPreparesCamerasSilentlyUntilOpening() = preparedCameras(planned = true)

    @Test
    fun liveCameraUnderADeferredCardOpensOnceWhenScrolledIntoView() = preparedCameras(planned = true, gap = true)

    private fun preparedCameras(planned: Boolean, gap: Boolean = false) {
        val store = storeWith("camera.top", "camera.bottom")
        for (id in listOf("camera.top", "camera.bottom")) {
            CameraKnowledge.of(store).ask(id, { cb -> cb(true, caps) }) { _, _ -> }
        }
        val vv = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            resourcesList = emptyList()
            useTestSession(cardCtx(store).session)
            idlePreparer.memoryInfo = {
                IdleViewPreparer.MemorySnapshot(1024L shl 20, 128L shl 20, 2048L shl 20, false)
            }
        }
        fun live(id: String) = JSONObject().put("type", "picture-entity").put("entity", id)
            .put("camera_view", "live").put("aspect_ratio", "16:9")
        val cards = JSONArray()
        if (!gap) cards.put(live("camera.top"))
        repeat(16) { cards.put(JSONObject().put("type", "tile").put("entity", "sensor.s$it")) }
        if (gap) cards.put(JSONObject("""{"type":"history-graph","entities":["sensor.s0"]}"""))
        cards.put(live("camera.bottom"))
        val home = JSONObject("""{"path":"home","cards":[{"type":"tile","entity":"light.lamp"}]}""")
        if (planned) home.getJSONArray("cards").getJSONObject(0).put(
            "tap_action", JSONObject("""{"action":"navigate","navigation_path":"/lovelace/cameras"}"""),
        )
        val views = JSONArray().put(home).put(JSONObject().put("path", "cameras").put("cards", cards))
        activity.setContentView(vv, ViewGroup.LayoutParams(360, 640))
        dev.glassworks.engine.vitro.showWindow(vv)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", views)), null)
        if (!planned) vv.buildHiddenForTest(1)
        ShadowLooper.idleMainLooper(IdleViewPreparer.IDLE_DELAY_MS + 1500, TimeUnit.MILLISECONDS)
        if (gap) assertNotNull(vv.viewCache.preparedNative[1]?.partial)
        else assertEquals(null, vv.viewCache.preparedNative[1]?.partial)
        assertTrue(1 in vv.viewCache.preparedViews)
        assertFalse(1 in vv.viewCache.unfinished)
        assertTrue("Preparing the view opened a stream", made.isEmpty())

        if (gap) {
            openPastTheGap(vv)
        } else {
            vv.navigateToView("cameras")
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
            assertEquals(listOf("camera.top"), made.map { it.entityId })
        }
    }

    private fun openPastTheGap(vv: VitroView) {
        val frames = ArrayDeque<Runnable>()
        vv.scheduler.postSlice = { task, _ ->
            frames.addLast(task)
            val cancel = { frames.remove(task); Unit }
            cancel
        }
        var attaches = 0
        var detaches = 0
        vv.viewCache.masonryListenerForTests = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { attaches++ }
            override fun onViewDetachedFromWindow(v: View) { detaches++ }
        }
        vv.navigateToView("cameras")
        val scroll = vv.viewCache.getValue(1) as ScrollView
        fun camera(view: View): PictureCardView? {
            if (view is PictureCardView) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) camera(view.getChildAt(i))?.let { return it }
            return null
        }
        val card = checkNotNull(camera(scroll))
        fun slot(): View {
            var child: View = card
            while (child.parent !is CardColumn && child.parent !is MasonryGap) child = child.parent as View
            return child
        }
        assertTrue(slot().parent is MasonryGap)
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
        assertEquals(0, detaches)
        assertTrue(made.isEmpty())
        while (frames.isNotEmpty()) frames.removeFirst().run()
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
        val column = slot().parent as CardColumn
        assertEquals(18, column.childCount)
        assertEquals(17, column.indexOfChild(slot()))
        assertTrue(slot().top >= column.getChildAt(16).bottom)
        assertTrue(slot().height > 0 && slot().top > scroll.height)
        assertTrue(made.isEmpty())
        scroll.scrollTo(0, column.height)
        assertTrue(scroll.scrollY in 1..column.height)
        scrolled()
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        assertTrue(card.getGlobalVisibleRect(android.graphics.Rect()))
        assertEquals("feed ${card.feedForTests?.stateForTests}", listOf("camera.bottom"), made.map { it.entityId })
        assertEquals(1, made.single().calls.count { it == "start" })
        assertFalse(made.single().closed)
        assertEquals(0, detaches)
        assertEquals(1, attaches)
    }

    @Test
    fun onScreenCameraStartsEarlyDuringBuildWhileBelowFoldCameraDoesNot() {
        val store = storeWith("camera.top", "camera.bottom")
        val ctx = cardCtx(store)
        // Warm capabilities in CameraKnowledge (as on subsequent visits / warm opens).
        CameraKnowledge.of(store).ask("camera.top", { cb -> cb(true, caps) }) { _, _ -> }
        CameraKnowledge.of(store).ask("camera.bottom", { cb -> cb(true, caps) }) { _, _ -> }
        ShadowLooper.idleMainLooper()

        val cards = JSONArray()
        cards.put(JSONObject().put("type", "picture-entity").put("entity", "camera.top").put("camera_view", "live").put("aspect_ratio", "16:9"))
        for (i in 0 until 16) cards.put(JSONObject().put("type", "tile").put("entity", "sensor.s$i"))
        cards.put(JSONObject().put("type", "picture-entity").put("entity", "camera.bottom").put("camera_view", "live").put("aspect_ratio", "16:9"))

        val vv = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(ctx.session)
        }
        // Build before attaching (as LiveCameraFeedTest.aViewBuildStartsOnlyTheCamerasItShows): verifies startEarly()
        // fires during build for the on-screen camera and skips the below-fold camera.
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
            JSONObject().put("path", "home").put("cards", cards)
        ))), null)
        assertEquals("only on-screen camera starts early at build", listOf("camera.top"), made.filter { !it.closed }.map { it.entityId })
        // Attach and lay out in a visible window: top camera keeps playing; below-fold camera still opens no stream.
        activity.setContentView(vv, ViewGroup.LayoutParams(360, 640))
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()
        assertEquals("after first layout, only the on-screen camera has a stream", listOf("camera.top"), made.filter { !it.closed }.map { it.entityId })
    }

    @Test
    fun warmCapabilitiesCameraAtOnePointOneScreensOpensNoStreamDuringBuild() {
        val store = storeWith("camera.just_below")
        val ctx = cardCtx(store)
        // Warm capabilities in CameraKnowledge (warm open on a 360x640 dp viewport).
        CameraKnowledge.of(store).ask("camera.just_below", { cb -> cb(true, caps) }) { _, _ -> }
        ShadowLooper.idleMainLooper()

        // 12 tile cards ≈ 700 dp (~1.09x the 640 dp viewport: past 1.0x real first screen, inside 1.25x build slice).
        val cards = JSONArray()
        for (i in 0 until 12) cards.put(JSONObject().put("type", "tile").put("entity", "sensor.s$i"))
        cards.put(JSONObject().put("type", "picture-entity").put("entity", "camera.just_below").put("camera_view", "live").put("aspect_ratio", "16:9"))

        val vv = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(ctx.session)
        }
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
            JSONObject().put("path", "home").put("cards", cards)
        ))), null)
        assertTrue("camera at ~1.1x screen must open no stream during build, got ${made.map { it.entityId }}", made.isEmpty())

        activity.setContentView(vv, ViewGroup.LayoutParams(360, 640))
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()
        assertTrue("camera at ~1.1x screen must open no stream after first layout, got ${made.map { it.entityId }}", made.isEmpty())
    }

    @Test
    fun preparedUnshownViewOpensNoStreamUntilShown() {
        val store = storeWith("camera.prepared")
        val ctx = cardCtx(store)
        val hiddenContainer = FrameLayout(activity).apply { visibility = View.GONE }
        val cam = PictureCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"picture-entity","entity":"camera.prepared","camera_view":"live","aspect_ratio":"16:9"}""")))
        hiddenContainer.addView(cam, FrameLayout.LayoutParams(360, 200))
        activity.setContentView(hiddenContainer, ViewGroup.LayoutParams(360, 640))
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()

        assertTrue("prepared unshown view must open no stream", made.isEmpty())

        hiddenContainer.visibility = View.VISIBLE
        ShadowLooper.idleMainLooper()
        assertEquals("once shown on screen, camera starts", 1, made.count { !it.closed && it.kind == WEB_RTC })
    }

    @Test
    fun blackoutStopsSnapshotsEvenInAVisibleWindowAndWakeFetchesOnceBeforeTheNextTick() {
        val store = storeWith("camera.top")
        val ctx = cardCtx(store)
        val card = PictureCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"picture-entity","entity":"camera.top"}""")))
        val shots = mutableListOf<String>()
        card.feedForTests!!.snapshotsForTests = { shots += it }
        val vv = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(ctx.session)
            testCards = { _, _ -> card }
        }
        activity.setContentView(vv, ViewGroup.LayoutParams(360, 640))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[{"type":"picture-entity","entity":"camera.top"}]}]}""")), null)
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()
        assertEquals(1, shots.size)
        vv.cover.set(true)
        vv.cover.setDark(true)
        assertTrue(card.isShown)
        store.putLocal(EntityState("camera.top", "idle", mapOf("entity_picture" to "/local/new.png")))
        showWindow(activity.window.decorView)
        scrolled()
        ShadowLooper.idleMainLooper(31, TimeUnit.SECONDS)
        assertEquals("no ten-second polls through the black layer", 1, shots.size)
        vv.cover.set(false)
        assertEquals("/local/new.png", shots.last())
        vv.cover.setDark(false)
        assertEquals("lifting the waking finger doesn't fetch again", 2, shots.size)
        ShadowLooper.idleMainLooper(10, TimeUnit.SECONDS)
        assertEquals(3, shots.size)
    }

    @Test
    fun blackoutDoesNotWalkTheCardsOfAHeavyCachedDashboard() {
        var reads = 0
        val vv = VitroView(activity, EntityStore(), 0xff000000.toInt())
        activity.setContentView(vv)
        repeat(4) { index ->
            val tree = object : FrameLayout(activity) {
                override fun getChildAt(index: Int): View {
                    reads++
                    return super.getChildAt(index)
                }
            }
            repeat(150) { tree.addView(View(activity)) }
            if (index != vv.currentViewIndex) tree.visibility = View.GONE
            vv.viewCache[index] = tree
            vv.addView(tree)
        }
        reads = 0
        repeat(2) {
            vv.cover.setDark(true)
            vv.cover.setDark(false)
        }
        assertEquals("no media lookup through the 600 unrelated children", 0, reads)
    }

    private fun liveDashboard(dark: Boolean): VitroView {
        val store = storeWith("camera.top", "camera.door")
        val ctx = cardCtx(store)
        val vv = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(ctx.session)
        }
        activity.setContentView(vv, ViewGroup.LayoutParams(360, 640))
        vv.cover.setDark(dark)
        vv.cover.set(dark)
        val dashboard = JSONObject("""{"views":[{"cards":[{"type":"picture-entity","entity":"camera.top","camera_view":"live"}]}]}""")
        vv.setDashboard(LovelaceParser.parseDashboard(dashboard), null)
        // The sheet attaches later and reads windowVisibility before any callbacks.
        dev.glassworks.engine.vitro.showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()
        return vv
    }

    @Test
    fun aLiveCameraBuiltUnderBlackStartsOnWakeAndReopensWhenWokenAgain() {
        val vv = liveDashboard(dark = true)
        assertEquals(0, made.size)
        repeat(2) { turn ->
            vv.cover.set(false)
            vv.cover.setDark(false)
            ShadowLooper.idleMainLooper()
            assertEquals(turn + 1, made.size)
            val player = made.single { !it.closed }
            player.listener!!.onFirstFrame(50)
            vv.cover.set(true)
            assertFalse("photos alone leave the player running", player.closed)
            vv.cover.setDark(true)
            assertEquals(0, made.count { !it.closed })
        }
    }

    @Test
    fun blackoutLeavesTheOpenMoreInfoPlayerAlone() {
        val vv = liveDashboard(dark = false)
        val dashboard = made.single { !it.closed }
        vv.openMoreInfo("camera.door")
        ShadowLooper.idleMainLooper()
        val sheet = made.single { it.entityId == "camera.door" && !it.closed }
        vv.cover.setDark(true)
        vv.cover.set(true)
        assertTrue(dashboard.closed)
        assertFalse(sheet.closed)
        assertFalse("active false" in sheet.calls)
        vv.cover.set(false)
        vv.cover.setDark(false)
        assertFalse(sheet.closed)
        vv.closeMoreInfo()
    }

    @Test
    fun aCameraBesideTheOpenSidebarKeepsPlaying() {
        val store = storeWith("camera.top")
        val vv = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(cardCtx(store).session)
        }
        activity.setContentView(vv, ViewGroup.LayoutParams(360, 640))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(JSONObject().put("path", "home").put("cards", JSONArray()
            .put(JSONObject().put("type", "picture-entity").put("entity", "camera.top").put("camera_view", "live").put("aspect_ratio", "16:9")))))), null)
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()
        val stream = made.single { !it.closed }
        stream.listener!!.onFirstFrame(50)
        ShadowLooper.idleMainLooper()
        vv.sidebar.toggle(byCard = true)
        ShadowLooper.idleMainLooper()
        assertTrue("the sidebar is open", vv.sidebar.open)
        assertFalse("people see it there: ${stream.calls}", "rendering false" in stream.calls)
    }

    @Test
    fun cameraOfADashboardEditedBehindADialogPlaysOnceItCloses() {
        val store = storeWith("camera.top", "camera.new")
        val ctx = cardCtx(store)
        fun board(camera: String) = LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(JSONObject().put("path", "home").put("cards", JSONArray()
            .put(JSONObject().put("type", "picture-entity").put("entity", camera).put("camera_view", "live").put("aspect_ratio", "16:9"))
            .put(JSONObject().put("type", "tile").put("entity", "light.lamp"))))))
        val vv = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(ctx.session)
        }
        OpenWindows.page(vv)
        activity.setContentView(vv, ViewGroup.LayoutParams(360, 640))
        vv.setDashboard(board("camera.top"), null)
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()

        vv.openMoreInfo("light.lamp")
        ShadowLooper.idleMainLooper()
        // Edited on another device: its new camera pauses itself as it's built under the dialog.
        vv.setDashboard(board("camera.new"), null)
        ShadowLooper.idleMainLooper()
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertTrue("the dialog stays open", vv.moreInfoOpen)
        val stream = made.single { it.entityId == "camera.new" && !it.closed }
        stream.listener!!.onFirstFrame(50)
        ShadowLooper.idleMainLooper()
        assertEquals("rendering false", stream.calls.last { it.startsWith("rendering") })

        vv.closeMoreInfo()
        ShadowLooper.idleMainLooper()
        assertEquals("the new camera plays", "rendering true", stream.calls.last { it.startsWith("rendering") })
    }

    @Test
    fun moreInfoSheetAssistAndModalDialogPauseDashboardCameraDrawingAndResumeOnClose() {
        val store = storeWith("camera.top")
        val ctx = cardCtx(store)
        val cards = JSONArray()
            .put(JSONObject().put("type", "picture-entity").put("entity", "camera.top").put("camera_view", "live").put("aspect_ratio", "16:9"))
            .put(JSONObject().put("type", "tile").put("entity", "light.lamp"))
        val vv = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(ctx.session)
        }
        OpenWindows.page(vv)
        activity.setContentView(vv, ViewGroup.LayoutParams(360, 640))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
            JSONObject().put("path", "home").put("cards", cards)
        ))), null)
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()
        val camStream = made.single { it.entityId == "camera.top" && !it.closed }
        camStream.listener!!.onFirstFrame(50)
        ShadowLooper.idleMainLooper()

        // 1. MoreInfoSheet pauses drawing behind it and resumes on close.
        vv.openMoreInfo("light.lamp")
        ShadowLooper.idleMainLooper()
        assertEquals("MoreInfoSheet stops dashboard camera drawing", "rendering false", camStream.calls.last())
        assertFalse("stream stays alive behind sheet", camStream.closed)
        vv.closeMoreInfo()
        ShadowLooper.idleMainLooper()
        assertEquals("closing MoreInfoSheet resumes drawing", "rendering true", camStream.calls.last())

        // 2. Assist dialog over dashboard pauses and resumes drawing.
        vv.cover.assistCovering = true
        assertEquals("Assist stops dashboard camera drawing", "rendering false", camStream.calls.last())
        vv.cover.assistCovering = false
        assertEquals("closing Assist resumes drawing", "rendering true", camStream.calls.last())

        // 3. Modal OpenWindows dialog pauses and resumes drawing on a real dialog.dismiss() (both after attach and same-frame).
        val dialog = Dialog(activity).apply { setContentView(View(activity)); show() }
        OpenWindows.add(OpenWindows.Window(activity, dialog = dialog) {})
        ShadowLooper.idleMainLooper()
        assertEquals("modal dialog stops dashboard camera drawing", "rendering false", camStream.calls.last())
        dialog.dismiss()
        ShadowLooper.idleMainLooper()
        assertEquals("real dialog.dismiss() resumes drawing", "rendering true", camStream.calls.last())

        val instant = Dialog(activity).apply { setContentView(View(activity)); show() }
        OpenWindows.add(OpenWindows.Window(activity, dialog = instant) {})
        assertEquals("same-frame dialog stops drawing", "rendering false", camStream.calls.last())
        instant.dismiss()
        ShadowLooper.idleMainLooper()
        assertEquals("same-frame dialog.dismiss() resumes drawing", "rendering true", camStream.calls.last())
    }

    @Test
    fun bubblePopUpCameraStartsImmediatelyPausesDashboardBehindItAndPausesUnderMoreInfo() {
        val store = storeWith("camera.dash", "camera.popup")
        val ctx = cardCtx(store)
        val popUp = JSONObject("""{"type":"custom:bubble-card","card_type":"pop-up","hash":"#cams","name":"Cameras","cards":[{"type":"picture-entity","entity":"camera.popup","camera_view":"live","aspect_ratio":"16:9"}]}""")
        val cards = JSONArray()
            .put(JSONObject().put("type", "picture-entity").put("entity", "camera.dash").put("camera_view", "live").put("aspect_ratio", "16:9"))
            .put(JSONObject().put("type", "tile").put("entity", "light.lamp"))
            .put(popUp)
        val vv = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(ctx.session)
            resourcesList = LovelaceResourceList(listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module")), bubbleModules = false)
        }
        OpenWindows.page(vv)
        activity.setContentView(vv, ViewGroup.LayoutParams(360, 640))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
            JSONObject().put("path", "home").put("cards", cards)
        ))), null)
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()

        val dashStream = made.single { it.entityId == "camera.dash" && !it.closed }
        dashStream.listener!!.onFirstFrame(50)
        ShadowLooper.idleMainLooper()

        // Open Bubble pop-up: its own camera opens within 50 ms (while sliding in), dashboard camera pauses behind it.
        vv.popUps.follow(vv.dashboard!!.views[0], "https://homeassistant.local/lovelace/home#cams")
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
        val popupStream = made.firstOrNull { it.entityId == "camera.popup" && !it.closed }
        assertNotNull("pop-up camera opens immediately during slide-in", popupStream)
        assertFalse("pop-up camera is not paused by its own pop-up", "rendering false" in popupStream!!.calls)
        assertEquals("dashboard camera pauses behind pop-up", "rendering false", dashStream.calls.last())

        // After slide animation completes (300 ms), pop-up camera remains open and drawing.
        popupStream.listener!!.onFirstFrame(50)
        ShadowLooper.idleMainLooper(400, TimeUnit.MILLISECONDS)
        assertFalse("pop-up camera stays open after slide completes", popupStream.closed)
        assertFalse("pop-up camera keeps drawing after slide completes", popupStream.calls.last() == "rendering false")

        // Opening More Info over the pop-up pauses the pop-up camera too; closing it resumes only the pop-up camera.
        vv.openMoreInfo("light.lamp")
        ShadowLooper.idleMainLooper()
        assertEquals("More Info over pop-up pauses pop-up camera", "rendering false", popupStream.calls.last())
        vv.closeMoreInfo()
        ShadowLooper.idleMainLooper()
        assertEquals("closing More Info resumes pop-up camera", "rendering true", popupStream.calls.last())
        assertEquals("dashboard camera stays paused behind open pop-up", "rendering false", dashStream.calls.last())

        // Closing the pop-up resumes the dashboard camera.
        vv.popUps.close()
        ShadowLooper.idleMainLooper(400, TimeUnit.MILLISECONDS)
        assertEquals("closing pop-up resumes dashboard camera", "rendering true", dashStream.calls.last())
    }

    @Test
    fun tallPopUpFirstOpenWithUnknownCapabilitiesDoesNotStreamBelowFoldCameras() {
        val camIds = (0 until 6).map { "camera.pop$it" }
        val store = storeWith(camIds)
        val ctx = cardCtx(store)
        val popCards = JSONArray()
        for (id in camIds) {
            popCards.put(JSONObject().put("type", "picture-entity").put("entity", id).put("camera_view", "live").put("aspect_ratio", "16:9"))
        }
        val popUp = JSONObject()
            .put("type", "custom:bubble-card").put("card_type", "pop-up").put("hash", "#tall").put("name", "All Cameras")
            .put("cards", popCards)
        val cards = JSONArray()
            .put(JSONObject().put("type", "tile").put("entity", "light.lamp"))
            .put(popUp)
        val vv = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(ctx.session)
            resourcesList = LovelaceResourceList(listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module")), bubbleModules = false)
        }
        OpenWindows.page(vv)
        activity.setContentView(vv, ViewGroup.LayoutParams(360, 640))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
            JSONObject().put("path", "home").put("cards", cards)
        ))), null)
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()

        // First open with unknown capabilities: slide completes and 1.5 s pass; below-the-fold cameras must not stay streaming.
        vv.popUps.follow(vv.dashboard!!.views[0], "https://homeassistant.local/lovelace/home#tall")
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper(1500, TimeUnit.MILLISECONDS)

        val openEntities = made.filter { !it.closed }.map { it.entityId }.toSet()
        assertTrue("top pop-up camera streams on first open (open=$openEntities)", "camera.pop0" in openEntities)
        assertFalse("bottom pop-up camera (below fold) must not stream on first open (open=$openEntities)", "camera.pop5" in openEntities)
        assertFalse("camera.pop4 below fold must not stream on first open (open=$openEntities)", "camera.pop4" in openEntities)
        assertTrue("video slots stay below the 4-slot cap (inUse=${CameraVideoBudget.inUse})", CameraVideoBudget.inUse < 4)
    }

    @Test
    fun mjpegStreamPausesFrameUpdatesBehindOverlayAndResumesOnClose() {
        var onFrame: ((android.graphics.Bitmap) -> Unit)? = null
        val stream = dev.glassworks.engine.vitro.camera.MjpegCameraStream(
            activity, "http://192.0.2.1/api/camera_proxy_stream/camera.m", { "tok" },
        ) { _, _, f, _ ->
            onFrame = f
            object : dev.glassworks.engine.vitro.camera.MjpegCameraStream.Player {
                override fun start() {}
                override fun stop() {}
            }
        }
        var first = 0
        var rendered = 0
        stream.listener = object : CameraStream.Listener {
            override fun onFirstFrame(sinceStartMs: Long) { first++ }
            override fun onFrameRendered() { rendered++ }
            override fun onError(reason: String) {}
            override fun onEnded() {}
        }
        stream.start()
        val img = stream.view as android.widget.ImageView
        val bmp1 = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        val bmp2 = android.graphics.Bitmap.createBitmap(8, 6, android.graphics.Bitmap.Config.ARGB_8888)
        val bmp3 = android.graphics.Bitmap.createBitmap(10, 10, android.graphics.Bitmap.Config.ARGB_8888)
        // First frame lands even if covered; later frames while covered are held, not drawn, until uncovered.
        stream.setRendering(false)
        onFrame!!.invoke(bmp1)
        assertEquals(1, first)
        assertEquals(bmp1, (img.drawable as android.graphics.drawable.BitmapDrawable).bitmap)
        onFrame!!.invoke(bmp2)
        assertEquals("covered MJPEG skips drawing later frames", 0, rendered)
        assertEquals("covered MJPEG keeps previous bitmap on screen", bmp1, (img.drawable as android.graphics.drawable.BitmapDrawable).bitmap)
        // Uncovering immediately draws the latest skipped frame (still-stream cameras may not send another for hours).
        stream.setRendering(true)
        assertEquals("uncovering immediately draws latest skipped frame", bmp2, (img.drawable as android.graphics.drawable.BitmapDrawable).bitmap)
        assertEquals(8, stream.videoWidth)
        assertEquals(6, stream.videoHeight)
        assertEquals("uncovering reports the drawn frame", 1, rendered)
        onFrame!!.invoke(bmp3)
        assertEquals("subsequent MJPEG frame draws normally", bmp3, (img.drawable as android.graphics.drawable.BitmapDrawable).bitmap)
        assertEquals(2, rendered)
        stream.close()
    }

    @Test
    fun earlyStartedCameraPushedOffScreenReleasesSlotStopsHlsRenderingAndKeepsSnapshot() {
        for (kind in listOf(WEB_RTC, HLS)) {
            setUp()
            caps = JSONObject().put("frontend_stream_types", JSONArray().put(if (kind == HLS) "hls" else "web_rtc"))
            val store = storeWith("camera.pushed")
            val ctx = cardCtx(store)
            CameraKnowledge.of(store).ask("camera.pushed", { cb -> cb(true, caps) }) { _, _ -> }
            ShadowLooper.idleMainLooper()

            val scroll = ScrollView(activity)
            val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            col.addView(View(activity), LinearLayout.LayoutParams(360, 1100))
            val cam = PictureCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"picture-entity","entity":"camera.pushed","camera_view":"live","aspect_ratio":"16:9"}""")))
            val asked = ArrayList<String>()
            cam.feedForTests!!.snapshotsForTests = { asked += it }
            cam.startEarly()
            assertEquals("$kind early start opens stream synchronously", 1, made.count { it.kind == kind })
            val stream = made.single { it.kind == kind }
            assertFalse("$kind stream is active before layout", stream.closed)
            asked.clear()

            // First layout places the card off screen: stream rests immediately, releases slot, stops HLS rendering, and re-requests snapshot.
            col.addView(cam, LinearLayout.LayoutParams(360, 200))
            scroll.addView(col)
            activity.setContentView(scroll, ViewGroup.LayoutParams(360, 640))
            showWindow(activity.window.decorView)
            val beforeLayout = asked.size
            ShadowLooper.idleMainLooper()

            assertEquals("$kind slot released after early rest", 0, CameraVideoBudget.inUse)
            if (kind == WEB_RTC) assertTrue("WebRTC closed after early rest", stream.closed)
            else {
                assertFalse("HLS paused, not closed, after early rest", stream.closed)
                assertTrue("HLS stops rendering after early rest", "rendering false" in stream.calls)
            }
            assertEquals("$kind snapshot re-requested after early rest", listOf("/api/camera_proxy/camera.pushed?token=t"), asked.drop(beforeLayout))

            // Scrolling into the wake band while still off screen wakes HLS without drawing off screen.
            if (kind == HLS) {
                scroll.scrollTo(0, 100)
                scrolled()
                ShadowLooper.idleMainLooper()
                assertFalse("HLS must not draw while woken off screen", stream.calls.last() == "rendering true")
            }
        }
    }

    @Test
    fun lateEntityPictureIsPrefetchedWhileOffScreenForPictureCardAndImageElement() {
        val store = EntityStore().apply {
            putLocal(EntityState("camera.late_card", "streaming", mapOf("supported_features" to 2)))
            putLocal(EntityState("camera.late_el", "streaming", mapOf("supported_features" to 2)))
        }
        val ctx = cardCtx(store)
        val scroll = ScrollView(activity)
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        col.addView(View(activity), LinearLayout.LayoutParams(360, 1100))
        val picCard = PictureCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"picture-entity","entity":"camera.late_card","camera_view":"live","aspect_ratio":"16:9"}""")))
        val picEls = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type":"picture-elements","image":"/local/bg.png","elements":[{"type":"image","camera_image":"camera.late_el","camera_view":"live","style":{"top":"50%","left":"50%","width":"100%"}}]}"""
        )))
        fun findImageEl(v: View): PictureImageElement? {
            if (v is PictureImageElement) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) findImageEl(v.getChildAt(i))?.let { return it }
            return null
        }
        val imgEl = findImageEl(picEls)!!
        val cardAsked = ArrayList<String>()
        val elAsked = ArrayList<String>()
        picCard.feedForTests!!.snapshotsForTests = { cardAsked += it }
        imgEl.feedForTests!!.snapshotsForTests = { elAsked += it }
        col.addView(picCard, LinearLayout.LayoutParams(360, 200))
        col.addView(picEls, LinearLayout.LayoutParams(360, 200))
        scroll.addView(col)
        activity.setContentView(scroll, ViewGroup.LayoutParams(360, 640))
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()

        assertTrue("no streams opened off screen", made.isEmpty())
        assertTrue("no snapshot before entity_picture arrives (card)", cardAsked.isEmpty())
        assertTrue("no snapshot before entity_picture arrives (element)", elAsked.isEmpty())

        store.putLocal(EntityState("camera.late_card", "streaming", mapOf("supported_features" to 2, "entity_picture" to "/api/camera_proxy/camera.late_card?token=late1")))
        store.putLocal(EntityState("camera.late_el", "streaming", mapOf("supported_features" to 2, "entity_picture" to "/api/camera_proxy/camera.late_el?token=late2")))
        ShadowLooper.idleMainLooper()

        assertEquals("late entity_picture prefetched on PictureCardView", listOf("/api/camera_proxy/camera.late_card?token=late1"), cardAsked)
        assertEquals("late entity_picture prefetched on PictureImageElement", listOf("/api/camera_proxy/camera.late_el?token=late2"), elAsked)
        assertTrue("still no streams opened while off screen", made.isEmpty())
    }

    @Test
    fun pictureImageElementAndAreaCameraPauseUnderOverlayAndWhenAttachedCovered() {
        HaDisplay.applyAreas(JSONArray("""[{"area_id":"living","name":"Living"}]"""))
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"camera.area","ai":"living"}]}"""))
        val store = storeWith("camera.el", "camera.area")
        val ctx = cardCtx(store)
        val cards = JSONArray()
            .put(JSONObject("""{"type":"picture-elements","image":"/local/bg.png","elements":[{"type":"image","camera_image":"camera.el","camera_view":"live","style":{"top":"50%","left":"50%","width":"100%"}}]}"""))
            .put(JSONObject("""{"type":"area","area":"living","show_camera":true,"camera_view":"live"}"""))
            .put(JSONObject().put("type", "tile").put("entity", "light.lamp"))
        val vv = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(ctx.session)
        }
        OpenWindows.page(vv)
        activity.setContentView(vv, ViewGroup.LayoutParams(360, 640))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
            JSONObject().put("path", "home").put("cards", cards)
        ))), null)
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()

        val elStream = made.single { it.entityId == "camera.el" && !it.closed }
        val areaStream = made.single { it.entityId == "camera.area" && !it.closed }
        elStream.listener!!.onFirstFrame(50)
        areaStream.listener!!.onFirstFrame(50)

        vv.openMoreInfo("light.lamp")
        ShadowLooper.idleMainLooper()
        assertEquals("PictureImageElement pauses behind sheet", "rendering false", elStream.calls.last())
        assertEquals("AreaCamera pauses behind sheet", "rendering false", areaStream.calls.last())

        // Attaching a new PictureImageElement while an overlay is already open pauses its drawing immediately.
        val lateEl = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type":"picture-elements","image":"/local/bg.png","elements":[{"type":"image","camera_image":"camera.el","camera_view":"live","style":{"top":"50%","left":"50%","width":"100%"}}]}"""
        )))
        vv.addView(lateEl, 0, FrameLayout.LayoutParams(360, 200))
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()
        val lateStream = made.last { it.entityId == "camera.el" && !it.closed }
        assertTrue("newly attached camera while overlay open gets rendering false", "rendering false" in lateStream.calls)

        vv.closeMoreInfo()
        ShadowLooper.idleMainLooper()
        assertEquals("PictureImageElement resumes on close", "rendering true", elStream.calls.last())
        assertEquals("AreaCamera resumes on close", "rendering true", areaStream.calls.last())
        vv.cover.setDark(true)
        assertEquals("including the element added after build", 0, made.count { !it.closed })
        vv.cover.setDark(false)
        ShadowLooper.idleMainLooper()
        assertEquals(2, made.count { !it.closed && it.entityId == "camera.el" })
        assertEquals(1, made.count { !it.closed && it.entityId == "camera.area" })
    }

    @Test
    fun cameraInSecondVerticalStackWakesAndStopsDrawingWhenSwipedBack() {
        swipeToCamera("vertical-stack", firstHalfVisible = true)
    }

    @Test
    fun secondColumnCameraWakesWhenItsOwnEdgeEntersThePager() {
        swipeToCamera("horizontal-stack", firstHalfVisible = false)
    }

    private fun swipeToCamera(stack: String, firstHalfVisible: Boolean) {
        val store = storeWith("camera.slide")
        val ctx = cardCtx(store)
        val builder = VitroView(activity, store, 0xFF000000.toInt()).apply { useTestSession(ctx.session) }
        val tile = """{"type":"tile","entity":"light.lamp"}"""
        val camera = """{"type":"picture-entity","entity":"camera.slide","camera_view":"live","aspect_ratio":"16:9"}"""
        val config = LovelaceParser.parseCard(JSONObject("""
            {"type":"custom:swipe-card","cards":[$tile,{"type":"$stack","cards":[$tile,$camera]}]}
        """))
        val pager = SwipeCardView(ctx, config) { builder.buildCard(it, ctx, fillViewport = false) }
        activity.setContentView(pager, ViewGroup.LayoutParams(360, 320))
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()
        assertEquals(360, pager.getChildAt(1).left)
        assertTrue("a later slide starts with a still", made.isEmpty())

        val send = swipeEvents(pager)
        // The stack moves, but its children keep exactly the same bounds. No global layout or scroll.
        send(MotionEvent.ACTION_DOWN, 340f, 0)
        send(MotionEvent.ACTION_MOVE, 250f, 40)
        assertTrue(pager.getChildAt(1).left in 181..359)
        assertEquals("only the first part of the slide is visible", firstHalfVisible, made.isNotEmpty())
        send(MotionEvent.ACTION_MOVE, 20f, 100)
        assertEquals("the camera itself is now visible", 1, made.size)
        val stream = made.single()
        assertEquals(WEB_RTC, stream.kind)
        stream.listener!!.onFirstFrame(60)
        send(MotionEvent.ACTION_MOVE, 340f, 160)
        assertEquals("the camera has left the pager", "rendering false", stream.calls.last())
        send(MotionEvent.ACTION_UP, 340f, 180)
    }

    private fun swipeEvents(pager: SwipeCardView): (Int, Float, Long) -> Unit {
        val down = android.os.SystemClock.uptimeMillis()
        return { action, x, elapsed ->
            val event = MotionEvent.obtain(down, down + elapsed, action, x, 50f, 0)
            try { pager.dispatchTouchEvent(event) } finally { event.recycle() }
        }
    }

    @Test
    fun wrappedCameraKeepsDrawingDuringDrag() = dragLoop(rtl = false)

    @Test
    fun wrappedCameraKeepsDrawingDuringRtlDrag() {
        val saved = HaLocale.current
        HaLocale.set(saved.copy(language = "he"), notify = false)
        try {
            dragLoop(rtl = true)
        } finally {
            HaLocale.set(saved, notify = false)
        }
    }

    @Test
    fun wrappedSlideStopsDrawingACameraOutsideBothCopies() = dragLoop(rtl = false, middle = true)

    private val loopTile = """{"type":"tile","entity":"light.lamp"}"""
    private val loopCamera = """{"type":"picture-entity","entity":"camera.slide","camera_view":"live","aspect_ratio":"16:9"}"""

    private fun loopPager(cards: String, perView: Double = 2.0, centered: Boolean = false): SwipeCardView {
        val store = storeWith("camera.slide")
        val ctx = cardCtx(store)
        val builder = VitroView(activity, store, 0xFF000000.toInt()).apply { useTestSession(ctx.session) }
        val config = LovelaceParser.parseCard(JSONObject("""
            {"type":"custom:swipe-card","parameters":{"loop":true,"slidesPerView":$perView,"centeredSlides":$centered},
             "cards":[$cards]}
        """))
        val pager = SwipeCardView(ctx, config) { slide ->
            if (slide.type == "custom:swipe-card") {
                SwipeCardView(ctx, slide) { builder.buildCard(it, ctx, fillViewport = false) }
            } else builder.buildCard(slide, ctx, fillViewport = false)
        }
        activity.setContentView(pager, ViewGroup.LayoutParams(360, 320))
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()
        return pager
    }

    @Test
    fun loopCopyRespectsTheInnerPagersClipEvenWhenClipChildrenIsFalse() {
        val pager = loopPager("""{"type":"custom:swipe-card","cards":[$loopTile,$loopCamera]},$loopTile""")
        val inner = pager.getChildAt(0) as SwipeCardView
        assertFalse(inner.clipChildren)
        assertEquals(inner.width, inner.getChildAt(1).left)
        assertTrue(made.isEmpty())
        val send = swipeEvents(pager)
        send(MotionEvent.ACTION_DOWN, 340f, 0)
        send(MotionEvent.ACTION_MOVE, 220f, 50)
        assertEquals(-120, inner.left)
        assertTrue("the inner pager still clips its second slide", made.isEmpty())
        send(MotionEvent.ACTION_CANCEL, 220f, 70)
    }

    @Test
    fun loopCopyDisappearsWithoutMovingAWholePixel() {
        val pager = loopPager("""$loopTile,{"type":"horizontal-stack","cards":[$loopCamera,$loopTile]}""", centered = true)
        val slide = pager.getChildAt(1)
        assertEquals(-90, slide.left)
        assertTrue(made.isEmpty())
        val send = swipeEvents(pager)
        send(MotionEvent.ACTION_DOWN, 340f, 0)
        send(MotionEvent.ACTION_MOVE, 320f, 40)
        val stream = made.single()
        stream.listener!!.onFirstFrame(60)
        stream.calls.clear()
        send(MotionEvent.ACTION_MOVE, 339.75f, 60)
        assertEquals(-90, slide.left)
        assertFalse("the loop copy still shows the first column", "rendering false" in stream.calls)
        send(MotionEvent.ACTION_MOVE, 340f, 80)
        assertEquals(-90, slide.left)
        assertTrue("the copy vanished at rest", "rendering false" in stream.calls)
        send(MotionEvent.ACTION_MOVE, 339.75f, 100)
        assertEquals("the copy returned at the same pixel", "rendering true", stream.calls.last())
        send(MotionEvent.ACTION_CANCEL, 340f, 120)
    }

    private fun dragLoop(rtl: Boolean, middle: Boolean = false) {
        val columns = if (middle) "$loopTile,$loopCamera,$loopTile" else "$loopCamera,$loopTile"
        val pager = loopPager("""{"type":"horizontal-stack","cards":[$columns]},$loopTile""", if (middle) 1.5 else 2.0)
        val stream = made.single()
        stream.listener!!.onFirstFrame(60)
        stream.calls.clear()

        // At -120 the first column wraps fully. At -175 only 55 px of a 240 px slide
        // wrap, so its middle camera is out of view at both ends.
        val send = swipeEvents(pager)
        send(MotionEvent.ACTION_DOWN, if (rtl) 20f else 340f, 0)
        val distance = if (middle) 175f else 120f
        send(MotionEvent.ACTION_MOVE, if (rtl) 20f + distance else 340f - distance, 50)
        fun cameraIn(view: View): PictureCardView? {
            if (view is PictureCardView) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) cameraIn(view.getChildAt(i))?.let { return it }
            return null
        }
        val cam = checkNotNull(cameraIn(pager.getChildAt(0)))
        assertFalse("the real camera has left the pager", cam.getGlobalVisibleRect(android.graphics.Rect()))
        assertEquals("only the camera's own wrapped area counts", middle, "rendering false" in stream.calls)
        if (middle) {
            send(MotionEvent.ACTION_MOVE, 115f, 70)
            assertEquals("the wrapped middle column has entered", "rendering true", stream.calls.last())
        }
        send(MotionEvent.ACTION_CANCEL, 180f, 90)
    }

    @Test
    fun offScreenDetachAndReconnectRefreshesCapabilities() {
        val store = storeWith("camera.reconn")
        var currentCaps = JSONObject().put("frontend_stream_types", JSONArray().put("web_rtc").put("hls"))
        val ctx = cardCtx(store) { currentCaps }
        val scroll = ScrollView(activity)
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        col.addView(View(activity), LinearLayout.LayoutParams(360, 1100))
        val cam = PictureCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"picture-entity","entity":"camera.reconn","camera_view":"live","aspect_ratio":"16:9"}""")))
        col.addView(cam, LinearLayout.LayoutParams(360, 200))
        scroll.addView(col)
        activity.setContentView(scroll, ViewGroup.LayoutParams(360, 640))
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()
        assertTrue("off screen: no stream", made.isEmpty())

        // Detach card, reconnect with server now offering HLS only, reattach off screen, then scroll into wake band.
        col.removeView(cam)
        ShadowLooper.idleMainLooper()
        currentCaps = JSONObject().put("frontend_stream_types", JSONArray().put("hls"))
        LiveCameraFeed.connectionRestored(store)
        ShadowLooper.idleMainLooper()

        col.addView(cam, LinearLayout.LayoutParams(360, 200))
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()
        assertTrue("still off screen after reattach", made.isEmpty())

        scroll.scrollTo(0, 100)
        scrolled()
        ShadowLooper.idleMainLooper()
        assertEquals("wakes with refreshed HLS-only capability, never stale WebRTC", listOf(HLS), made.filter { !it.closed }.map { it.kind })
    }

    @Test
    fun returningToViewWithOffScreenCameraNeverBrieflyOpensStream() {
        val store = storeWith("camera.ret")
        val ctx = cardCtx(store)
        val scroll = ScrollView(activity)
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val cam = PictureCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"picture-entity","entity":"camera.ret","camera_view":"live","aspect_ratio":"16:9"}""")))
        col.addView(cam, LinearLayout.LayoutParams(360, 200))
        col.addView(View(activity), LinearLayout.LayoutParams(360, 1400))
        scroll.addView(col)
        activity.setContentView(scroll, ViewGroup.LayoutParams(360, 640))
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()
        assertEquals("starts on screen", 1, made.size)
        made.single().listener!!.onFirstFrame(50)

        // Scroll camera off screen (< 30 s, so not yet resting), then hide the view (switches tab), then return.
        scroll.scrollTo(0, 900)
        scrolled()
        ShadowLooper.idleMainLooper()
        scroll.visibility = View.GONE
        ShadowLooper.idleMainLooper()
        val openedBeforeReturn = made.size

        scroll.visibility = View.VISIBLE
        ShadowLooper.idleMainLooper()
        assertEquals("returning to view while camera is off screen opens no stream", openedBeforeReturn, made.size)
    }
}
