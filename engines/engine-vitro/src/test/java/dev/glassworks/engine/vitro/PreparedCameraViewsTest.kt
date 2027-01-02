/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.camera.CameraKnowledge
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.camera.CameraStream
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.CameraVideoBudget
import dev.glassworks.engine.vitro.cards.LiveCameraFeed
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.PictureImageElement
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.ImageLoads
import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * Camera-only views (#5429): idle preparation builds the card frames ahead of time without starting any stream,
 * capability probe, snapshot load, or sound before the view is actually shown; tapping opens the prepared view tree
 * and starts cameras with fresh state.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1024dp-h600dp-land-mdpi")
class PreparedCameraViewsTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private class RecordingStream(ctx: android.content.Context, val entityId: String, val kind: CameraStreamKind) : CameraStream {
        override val view: View = View(ctx)
        override var listener: CameraStream.Listener? = null
        override val closeWhenHidden: Boolean get() = kind == CameraStreamKind.WEB_RTC
        val calls = ArrayList<String>()
        override fun start() { calls += "start" }
        override fun setActive(active: Boolean) { calls += "active $active" }
        override fun setRendering(rendering: Boolean) { calls += "rendering $rendering" }
        override fun close() { calls += "close" }
    }

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().visible().get() }
    private val made = ArrayList<RecordingStream>()
    private val caps = JSONObject().put("frontend_stream_types", JSONArray().put("web_rtc").put("hls"))

    @Before fun setUp() {
        LiveCameraFeed.stopAllForTests()
        CameraVideoBudget.reset()
        made.clear()
        ImageLoads.onStartForTests = null
    }

    @After fun tearDown() {
        ImageLoads.onStartForTests = null
        LiveCameraFeed.stopAllForTests()
        CameraVideoBudget.reset()
    }

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private inner class Host(
        views: List<JSONObject>,
        totalMb: Long = 2_048,
        preSeedCapabilities: Boolean = false,
        val width: Int = 1024,
        val height: Int = 600,
        extraEntities: (EntityStore) -> Unit = {},
    ) {
        val store = EntityStore().apply {
            putLocal(EntityState("camera.front", "streaming", mapOf("supported_features" to 2, "entity_picture" to "/api/camera_proxy/camera.front?token=old")))
            putLocal(EntityState("camera.yard", "idle", mapOf("supported_features" to 2, "entity_picture" to "/api/camera_proxy/camera.yard?token=yard")))
            putLocal(EntityState("light.porch", "on", mapOf("friendly_name" to "Porch")))
            extraEntities(this)
        }
        val wsCalls = ArrayList<String>()
        val imageLoads = ArrayList<String>()
        val prewarms = ArrayList<CameraStreamKind>()
        val owner = VitroView(activity, store, Color.BLACK)

        init {
            if (preSeedCapabilities) {
                CameraKnowledge.of(store).ask("camera.front", { cb -> cb(true, caps) }) { _, _ -> }
            }
            fun factoryFor(kind: CameraStreamKind) = object : CameraStreamFactory {
                override fun create(entityId: String, kind: CameraStreamKind): CameraStream =
                    RecordingStream(activity, entityId, kind).also { made += it }
                override fun prewarm() { prewarms += kind }
            }
            owner.haOrigin = { FakeHaServer.BASE }
            owner.resourcesList = emptyList()
            owner.idlePreparer.runWarmup = { it() }
            owner.idlePreparer.memoryInfo = {
                IdleViewPreparer.MemorySnapshot(totalMb / 2 shl 20, 64L shl 20, totalMb shl 20, false)
            }
            owner.useTestSession(VitroSession(
                haBase = FakeHaServer.BASE,
                store = store,
                accessToken = { FakeHaServer.TOKEN },
                haUser = { JSONObject().put("id", "u").put("name", "Sam").put("is_admin", true) },
                haConfig = { JSONObject().put("version", "2026.12.3").put("time_zone", "UTC") },
                callService = { _, _, _, _ -> },
                callWs = { msg, done ->
                    wsCalls += msg.optString("type")
                    if (msg.optString("type") == "camera/capabilities") done(true, caps, null)
                    else done(false, null, null)
                },
                navigate = { path -> owner.navigateToView(path.substringAfterLast('/')) },
                openMoreInfo = {},
                fetchHistory = { _, _, _ -> wsCalls += "history" },
                subscribeTemplate = { _, _ -> {} },
                subscribeWs = { msg, _, _ -> wsCalls += msg.optString("type"); {} },
                cameraPlayers = CameraPlayers(CameraStreamKind.values().associateWith(::factoryFor)),
            ))
            activity.setContentView(owner, FrameLayout.LayoutParams(width, height))
            dev.glassworks.engine.vitro.showWindow(owner)
            layout()
            ImageLoads.onStartForTests = { imageLoads += "picture" }
            val dash = LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray(views)))
            owner.setDashboard(dash, "home")
            layout()
        }

        fun layout() {
            owner.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            owner.layout(0, 0, width, height)
        }

        fun feedsIn(root: View): List<LiveCameraFeed> {
            val out = ArrayList<LiveCameraFeed>()
            fun walk(v: View) {
                if (v is PictureCardView) v.feedForTests?.let(out::add)
                if (v is PictureImageElement) v.feedForTests?.let(out::add)
                if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(root)
            return out
        }
    }

    private fun home(path: String) = JSONObject()
        .put("path", "home").put("title", "Home")
        .put("cards", JSONArray().put(JSONObject().put("type", "button").put("name", "Open")
            .put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", "/lovelace/$path"))))

    private fun liveCamera(entity: String) = JSONObject()
        .put("type", "picture-entity").put("entity", entity).put("camera_view", "live").put("aspect_ratio", "16:9")

    private fun autoCamera(entity: String) = JSONObject()
        .put("type", "picture-glance").put("title", "Yard").put("camera_image", entity)
        .put("entities", JSONArray().put("light.porch")).put("aspect_ratio", "16:9")

    private fun assertSilentWhilePrepared(host: Host, root: View) {
        assertTrue("view 1 must be prepared", 1 in host.owner.viewCache.preparedViews)
        assertFalse("view 1 must finish off-screen slices", 1 in host.owner.viewCache.unfinished)
        assertEquals("zero camera streams before show", emptyList<String>(), made.map { it.entityId })
        assertEquals("zero WS/capabilities/history calls before show", emptyList<String>(), host.wsCalls)
        assertEquals("zero snapshot/image loads before show", emptyList<String>(), host.imageLoads)
        val feeds = host.feedsIn(root)
        assertTrue("prepared view holds camera card feeds", feeds.isNotEmpty())
        for (feed in feeds) {
            assertFalse("feed must not be running while hidden", feed.isRunning)
            assertFalse("feed must not be polling while hidden", feed.isPolling)
            assertEquals("feed must have zero running players while hidden", emptyList<CameraStreamKind>(), feed.runningKinds)
        }
    }

    @Test fun cameraOnlyMasonryViewPreparesSilentlyAndOpensSameTree() {
        val camView = JSONObject().put("path", "cams").put("title", "Cameras").put("type", "masonry")
            .put("cards", JSONArray().put(liveCamera("camera.front")).put(autoCamera("camera.yard")))
        val host = Host(listOf(home("cams"), camView), preSeedCapabilities = true)
        idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)

        val prepared = host.owner.viewCache[1]
        assertNotNull("camera-only masonry view must be prepared", prepared)
        assertSilentWhilePrepared(host, prepared!!)

        host.owner.navigateToView("cams")
        host.layout()
        idle(200)
        assertSame("tap must show the prepared view tree", prepared, host.owner.viewCache[1])
        assertTrue("live camera starts stream on show", made.any { it.entityId == "camera.front" && "start" in it.calls })
        assertTrue("snapshot load runs on show", host.imageLoads.isNotEmpty())
    }

    @Test fun cameraOnlySectionsAndPanelViewsPrepareSilentlyEvenOn1GbRam() {
        val sectionsCam = JSONObject().put("path", "cams").put("title", "Cameras").put("type", "sections")
            .put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray().put(liveCamera("camera.front")))))
        val panelCam = JSONObject().put("path", "cams").put("title", "Cameras").put("type", "panel")
            .put("cards", JSONArray().put(liveCamera("camera.front")))

        for (view in listOf(sectionsCam, panelCam)) {
            made.clear()
            val host = Host(listOf(home("cams"), view), totalMb = 1_024)
            idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)
            val prepared = host.owner.viewCache[1]
            assertNotNull("view ${view.getString("type")} must be prepared on 1 GB RAM", prepared)
            assertSilentWhilePrepared(host, prepared!!)

            host.owner.navigateToView("cams")
            host.layout()
            idle(200)
            assertSame("tap must reuse prepared ${view.getString("type")} view", prepared, host.owner.viewCache[1])
            assertTrue("capabilities asked on show", "camera/capabilities" in host.wsCalls)
            assertTrue("live stream started on show", made.any { it.entityId == "camera.front" })
        }
    }

    @Test fun pictureElementsCameraPreparesSilentlyAndStartsOnShow() {
        val elementsCard = JSONObject("""{
            "type": "picture-elements",
            "image": "/local/floor.png",
            "elements": [
                {"type": "image", "camera_image": "camera.front", "camera_view": "live", "aspect_ratio": "16:9",
                 "style": {"top": "50%", "left": "50%", "width": "40%"}}
            ]
        }""")
        val camView = JSONObject().put("path", "floor").put("title", "Floor").put("type", "masonry")
            .put("cards", JSONArray().put(elementsCard))
        val host = Host(listOf(home("floor"), camView))
        idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)

        val prepared = host.owner.viewCache[1]
        assertNotNull("picture-elements camera view must be prepared", prepared)
        assertSilentWhilePrepared(host, prepared!!)

        host.owner.navigateToView("floor")
        host.layout()
        idle(200)
        assertSame(prepared, host.owner.viewCache[1])
        assertTrue("capabilities asked on show", "camera/capabilities" in host.wsCalls)
        assertTrue("element camera stream started on show", made.any { it.entityId == "camera.front" })
    }

    @Test fun tokenRotationWhileHiddenFetchesOnlyFreshSnapshotOnShow() {
        val camView = JSONObject().put("path", "cams").put("title", "Cameras").put("type", "masonry")
            .put("cards", JSONArray().put(liveCamera("camera.front")))
        val host = Host(listOf(home("cams"), camView))
        idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)

        val prepared = host.owner.viewCache[1]
        assertNotNull(prepared)
        val askedSnapshots = ArrayList<String>()
        host.feedsIn(prepared!!).single().snapshotsForTests = { askedSnapshots += it }

        // Rotate camera token while prepared view is hidden.
        host.store.putLocal(EntityState("camera.front", "streaming", mapOf("supported_features" to 2, "entity_picture" to "/api/camera_proxy/camera.front?token=fresh")))
        idle(500)
        assertEquals("zero snapshots while hidden after token rotation", emptyList<String>(), askedSnapshots)
        assertEquals("zero streams while hidden", emptyList<String>(), made.map { it.entityId })

        host.owner.navigateToView("cams")
        host.layout()
        idle(200)
        assertSame(prepared, host.owner.viewCache[1])
        assertTrue("fresh snapshot requested on show: $askedSnapshots", askedSnapshots.isNotEmpty())
        assertTrue("must never request stale token=old: $askedSnapshots", askedSnapshots.none { "token=old" in it })
        assertTrue("must request token=fresh: $askedSnapshots", askedSnapshots.all { "token=fresh" in it })
    }

    @Test fun cameraGoingUnavailableWhileHiddenStartsNoStreamOnShow() {
        val camView = JSONObject().put("path", "cams").put("title", "Cameras").put("type", "masonry")
            .put("cards", JSONArray().put(liveCamera("camera.front")))
        val host = Host(listOf(home("cams"), camView))
        idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)

        val prepared = host.owner.viewCache[1]
        assertNotNull(prepared)
        val askedSnapshots = ArrayList<String>()
        host.feedsIn(prepared!!).single().snapshotsForTests = { askedSnapshots += it }

        host.store.putLocal(EntityState("camera.front", "unavailable", mapOf("supported_features" to 2, "entity_picture" to "/api/camera_proxy/camera.front?token=old")))
        idle(500)
        host.owner.navigateToView("cams")
        host.layout()
        idle(200)

        assertSame(prepared, host.owner.viewCache[1])
        assertEquals("unavailable camera must start zero streams on show", emptyList<String>(), made.map { it.entityId })
        assertEquals("unavailable camera must ask zero capabilities on show", emptyList<String>(), host.wsCalls)
        assertEquals("unavailable camera must fetch zero snapshots on show", emptyList<String>(), askedSnapshots)
    }

    @Test fun liveCameraBelowOneTallDeferredCardDoesNotStartUntilScrolledInMasonryAndSidebar() {
        val autoTall = JSONObject("""{
            "type": "custom:auto-entities",
            "card": {"type": "entities"},
            "filter": {"include": [{"domain": "sensor"}]}
        }""")
        val cards = JSONArray().put(autoTall).put(liveCamera("camera.yard"))
        for (viewType in listOf("masonry", "sidebar")) {
            LiveCameraFeed.stopAllForTests()
            CameraVideoBudget.reset()
            made.clear()
            val camView = JSONObject().put("path", "cams").put("title", "Cams").put("type", viewType).put("cards", cards)
            val host = Host(listOf(home("cams"), camView), width = 400, height = 600) { store ->
                repeat(20) { i -> store.putLocal(EntityState("sensor.s$i", "$i", mapOf("friendly_name" to "Row $i"))) }
            }
            idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)

            val prepared = host.owner.viewCache[1]
            assertNotNull("$viewType must be prepared", prepared)
            assertSilentWhilePrepared(host, prepared!!)

            // Open the prepared view: the tall deferred card is placed above the live camera, pushing it below the fold.
            host.owner.navigateToView("cams")
            host.layout()
            idle(200)
            assertSame(prepared, host.owner.viewCache[1])
            assertEquals("$viewType: zero live streams before scrolling camera into view", emptyList<String>(), made.map { it.entityId })

            // Scroll the camera into view: now it opens once.
            val scroll = host.owner.currentScroll()!!
            val camCard = generateSequence(listOf<View>(prepared)) { level ->
                level.filterIsInstance<ViewGroup>().flatMap { g -> (0 until g.childCount).map { g.getChildAt(it) } }
            }.takeWhile { it.isNotEmpty() }.flatten().filterIsInstance<PictureCardView>().single()
            scroll.scrollTo(0, camCard.top)
            camCard.recheckVisibility()
            idle(200)
            assertEquals("$viewType: live camera opens once when scrolled into view", listOf("camera.yard"), made.map { it.entityId }.distinct())
        }
    }

    @Test fun reattachedCameraCardCatchesUpUnavailableAndDarkScreensaverBeforeStarting() {
        val elementsCard = JSONObject("""{
            "type": "picture-elements",
            "image": "/local/floor.png",
            "elements": [
                {"type": "image", "camera_image": "camera.yard", "camera_view": "live", "aspect_ratio": "16:9",
                 "style": {"top": "50%", "left": "50%", "width": "40%"}}
            ]
        }""")
        val camView = JSONObject().put("path", "home").put("title", "Home").put("type", "masonry")
            .put("cards", JSONArray().put(liveCamera("camera.front")).put(elementsCard))
        val host = Host(listOf(camView))
        idle(200)
        val root = host.owner.viewCache.getValue(0)
        val askedSnapshots = ArrayList<String>()
        host.feedsIn(root).forEach { it.snapshotsForTests = { u -> askedSnapshots += u } }

        // Sequence 1: detach from window, cameras become unavailable, re-attach -> zero streams, capabilities, or snapshots.
        activity.setContentView(View(activity))
        idle(50)
        made.clear()
        host.wsCalls.clear()
        askedSnapshots.clear()
        host.store.putLocal(EntityState("camera.front", "unavailable", mapOf("supported_features" to 2, "entity_picture" to "/api/camera_proxy/camera.front?token=old")))
        host.store.putLocal(EntityState("camera.yard", "unavailable", mapOf("supported_features" to 2, "entity_picture" to "/api/camera_proxy/camera.yard?token=yard")))
        activity.setContentView(host.owner, FrameLayout.LayoutParams(1024, 600))
        dev.glassworks.engine.vitro.showWindow(host.owner)
        host.layout()
        idle(200)
        assertEquals("re-attached unavailable cameras start zero streams", emptyList<String>(), made.map { it.entityId })
        assertEquals("re-attached unavailable cameras ask zero capabilities", emptyList<String>(), host.wsCalls)
        assertEquals("re-attached unavailable cameras fetch zero snapshots", emptyList<String>(), askedSnapshots)

        // Sequence 2: bring cameras back online under dark screensaver, move card (detach + re-attach) -> zero stream starts.
        host.store.putLocal(EntityState("camera.front", "streaming", mapOf("supported_features" to 2, "entity_picture" to "/api/camera_proxy/camera.front?token=fresh")))
        host.store.putLocal(EntityState("camera.yard", "streaming", mapOf("supported_features" to 2, "entity_picture" to "/api/camera_proxy/camera.yard?token=fresh2")))
        idle(100)
        host.owner.cover.setDark(true)
        idle(100)
        made.clear()
        val picCard = generateSequence(listOf<View>(root)) { level ->
            level.filterIsInstance<ViewGroup>().flatMap { g -> (0 until g.childCount).map { g.getChildAt(it) } }
        }.takeWhile { it.isNotEmpty() }.flatten().filterIsInstance<PictureCardView>().single()
        val parent = picCard.parent as ViewGroup
        val idx = parent.indexOfChild(picCard)
        val lp = picCard.layoutParams
        parent.removeViewAt(idx)
        parent.addView(picCard, idx, lp)
        host.layout()
        idle(200)
        assertEquals("re-attached camera under dark screensaver must never start stream", emptyList<String>(), made.map { it.entityId })
    }

    @Test fun preparedLiveCameraBelowFoldPrefetchesCapabilitiesAndWebRtcOnceOnOpen() {
        val cards = JSONArray()
        repeat(16) { i -> cards.put(JSONObject().put("type", "tile").put("entity", "sensor.s$i")) }
        cards.put(liveCamera("camera.yard"))
        val camView = JSONObject().put("path", "cams").put("title", "Cams").put("type", "masonry").put("cards", cards)
        val host = Host(listOf(home("cams"), camView), width = 400, height = 600) { store ->
            repeat(16) { i -> store.putLocal(EntityState("sensor.s$i", "$i", mapOf("friendly_name" to "Tile $i"))) }
        }
        idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)

        val prepared = host.owner.viewCache[1]
        assertNotNull(prepared)
        assertEquals("zero capabilities while hidden", emptyList<String>(), host.wsCalls)
        assertEquals("zero WebRTC prewarms while hidden", emptyList<CameraStreamKind>(), host.prewarms)
        assertEquals("zero streams while hidden", emptyList<String>(), made.map { it.entityId })

        host.owner.navigateToView("cams")
        host.layout()
        idle(200)
        assertSame(prepared, host.owner.viewCache[1])
        assertEquals("capabilities prefetched once on open", listOf("camera/capabilities"), host.wsCalls)
        assertEquals("WebRTC prewarmed once on open", listOf(CameraStreamKind.WEB_RTC), host.prewarms)
        assertEquals("zero live streams while still below fold", emptyList<String>(), made.map { it.entityId })
    }
}
