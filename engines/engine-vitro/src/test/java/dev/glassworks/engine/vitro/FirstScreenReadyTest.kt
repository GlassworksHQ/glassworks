/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroMetrics
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Verifies [FirstScreenReady]: lifts the loading cover as soon as the first screen is drawn AND its first states
 * are settled while cards below the fold keep building in chunks, never lifting on placeholders or unsettled states,
 * keeping cards on screen stable, keeping unbuilt slots below non-tappable, and covering home app, Pocket, and
 * screensaver return.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w390dp-h720dp-mdpi")
class FirstScreenReadyTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private lateinit var activity: Activity
    private val queue = ArrayDeque<Runnable>()

    @Before
    fun setUp() {
        HaDisplay.reset()
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        queue.clear()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun runNextChunk() {
        assertTrue("expected a queued build chunk", queue.isNotEmpty())
        queue.removeFirst().run()
        idle()
    }

    private fun heavyTileDashboard(count: Int, sections: Boolean = false): JSONObject {
        val cards = JSONArray()
        for (i in 0 until count) {
            cards.put(JSONObject().put("type", "tile").put("entity", "sensor.t_$i"))
        }
        val view = if (sections) {
            JSONObject()
                .put("type", "sections")
                .put("title", "Heavy")
                .put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", cards)))
        } else {
            JSONObject().put("title", "Heavy").put("cards", cards)
        }
        return JSONObject().put("views", JSONArray().put(view))
    }

    private fun buildView(store: EntityStore, holdStatesMs: Long = 0L): VitroView {
        var now = 0L
        val vv = VitroView(activity, store, Color.BLACK)
        vv.holdFirstBuildForStatesMs = holdStatesMs
        vv.scheduler.sliceClock = { now += 25L; now }
        vv.scheduler.postSlice = { task, _ ->
            queue.addLast(task)
            ({ queue.remove(task) })
        }
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        activity.setContentView(vv)
        return vv
    }

    private fun settleEntities(store: EntityStore, count: Int) {
        val snap = JSONObject()
        val ids = HashSet<String>(count)
        for (i in 0 until count) {
            val id = "sensor.t_$i"
            ids += id
            snap.put(id, JSONObject().put("s", "${20 + i}").put("a", JSONObject().put("friendly_name", "Sensor $i")))
        }
        store.applyCompressedEvent(JSONObject().put("a", snap), ids)
        store.markSnapshot(ids)
    }

    @Test
    fun liftsCoverWhenFirstScreenDrawnAndStatesSettledWhileRestKeepsBuilding() {
        val store = EntityStore()
        settleEntities(store, 60)
        val vv = buildView(store)
        val ready = ArrayList<String>()
        val metrics = ArrayList<VitroMetrics>()
        val controller = FirstScreenReady(
            view = vv, post = { it() }, later = { _, _ -> {} }, active = { true }, hasClient = { true }, onReady = { ready += it },
        )
        vv.onFirstScreenDrawn = { controller.onFirstScreenDrawn(it) }
        vv.onMetrics = { m -> metrics += m; controller.onViewBuilt(m.viewIndex) }

        vv.setDashboard(LovelaceParser.parseDashboard(heavyTileDashboard(60)), null)
        controller.whenReady("vitro")

        assertTrue("below-the-fold cards still building", vv.buildInProgress)
        assertTrue("cover stays up until first screen draws", ready.isEmpty())

        // First queued chunk runs after the first screen has been drawn.
        runNextChunk()
        assertEquals("loading cover lifts on first screen drawn", listOf("vitro"), ready)
        assertTrue("cards below the fold continue building after cover lifts", vv.buildInProgress)
        assertTrue("full-view metrics have not fired yet", metrics.isEmpty())

        // Verify cards already on screen do not move or jump as remaining slices attach below them.
        val root = vv.viewCache[0] as ViewGroup
        val masonry = findMasonryColumns(root)
        assertTrue("found masonry columns", masonry.isNotEmpty())
        val firstCardsBefore = masonry.map { col -> (0 until col.childCount).map { col.getChildAt(it) }.filter { it.visibility == View.VISIBLE } }

        // Placeholder slots below the fold are not clickable or focusable while building.
        val placeholders = masonry.flatMap { col -> (0 until col.childCount).map { col.getChildAt(it) }.filter { it.visibility == View.GONE } }
        assertTrue("unbuilt slots remain below the fold", placeholders.isNotEmpty())
        for (slot in placeholders) {
            assertFalse("placeholder slot must not be clickable", slot.isClickable)
            assertFalse("placeholder slot must not be focusable", slot.isFocusable)
        }

        while (vv.buildInProgress && queue.isNotEmpty()) runNextChunk()
        assertFalse(vv.buildInProgress)
        assertEquals("ready signalled only once", listOf("vitro"), ready)
        assertEquals(1, metrics.size)

        // First-screen cards stay at their exact indices in their columns (no jump).
        masonry.forEachIndexed { colIdx, col ->
            val before = firstCardsBefore[colIdx]
            before.forEachIndexed { i, card ->
                assertEquals("first-screen card stayed in exact column slot", card, col.getChildAt(i))
            }
        }
    }

    @Test
    fun neverLiftsCoverWhileStatesAreUnsettledAndRevealsOnceSnapshotLands() {
        val store = EntityStore()
        // No snapshot yet: entities are unsettled.
        val vv = buildView(store, holdStatesMs = 0L)
        val ready = ArrayList<String>()
        val controller = FirstScreenReady(
            view = vv, post = { it() }, later = { _, _ -> {} }, active = { true }, hasClient = { true }, onReady = { ready += it },
        )
        vv.onFirstScreenDrawn = { controller.onFirstScreenDrawn(it) }
        vv.onMetrics = { controller.onViewBuilt(it.viewIndex) }

        vv.setDashboard(LovelaceParser.parseDashboard(heavyTileDashboard(60)), null)
        controller.whenReady("vitro")

        runNextChunk()
        assertTrue("first screen drew without states: must NOT lift cover", ready.isEmpty())
        assertTrue("below-the-fold slices still pending", vv.buildInProgress)

        // Now the snapshot arrives while below-the-fold slices are still pending: cover lifts immediately.
        settleEntities(store, 60)
        idle()
        assertEquals("cover lifts once states settle", listOf("vitro"), ready)
        assertTrue("slices below fold still continue after cover lifts", vv.buildInProgress)
    }

    @Test
    fun sectionsPlaceholdersBelowFoldAreNonTappableWhileBuilding() {
        val store = EntityStore()
        settleEntities(store, 40)
        val vv = buildView(store)
        val ready = ArrayList<String>()
        val controller = FirstScreenReady(
            view = vv, post = { it() }, later = { _, _ -> {} }, active = { true }, hasClient = { true }, onReady = { ready += it },
        )
        vv.onFirstScreenDrawn = { controller.onFirstScreenDrawn(it) }
        vv.onMetrics = { controller.onViewBuilt(it.viewIndex) }

        vv.setDashboard(LovelaceParser.parseDashboard(heavyTileDashboard(40, sections = true)), null)
        controller.whenReady("vitro")
        runNextChunk()
        assertEquals(listOf("vitro"), ready)
        assertTrue("sections build continues below fold", vv.buildInProgress)

        val root = vv.viewCache[0] as ViewGroup
        val bareSlots = ArrayList<View>()
        collectLeafViews(root, bareSlots)
        val placeholders = bareSlots.filter { it.javaClass == View::class.java }
        assertTrue("section grid holds placeholder slots below fold", placeholders.isNotEmpty())
        for (slot in placeholders) {
            assertFalse("section placeholder must not be clickable", slot.isClickable)
            assertFalse("section placeholder must not be focusable", slot.isFocusable)
        }
    }

    @Test
    fun screensaverReturnRevealsPendingReadyImmediately() {
        val store = EntityStore()
        val vv = buildView(store)
        val ready = ArrayList<String>()
        val controller = FirstScreenReady(
            view = vv, post = { it() }, later = { _, _ -> {} }, active = { true }, hasClient = { true }, onReady = { ready += it },
        )
        vv.onFirstScreenDrawn = { controller.onFirstScreenDrawn(it) }
        vv.onMetrics = { controller.onViewBuilt(it.viewIndex) }

        // Covered by screensaver when view starts building without states yet.
        vv.cover.set(true)
        vv.setDashboard(LovelaceParser.parseDashboard(heavyTileDashboard(60)), null)
        controller.whenReady("vitro")
        runNextChunk()
        assertTrue("still waiting for states under screensaver", ready.isEmpty())

        // States arrive while covered, then screensaver returns (setCovered(false)).
        settleEntities(store, 60)
        vv.cover.set(false)
        controller.onUncovered()
        idle()
        assertEquals("ready fired once after states settled and screensaver returned", listOf("vitro"), ready)
    }

    @Test
    fun engineSignalsHomeAppAndPocketReadyBeforeAllSlicesFinish() {
        val server = FakeHaServer()
        try {
            val count = 60
            val states = JSONObject()
            for (i in 0 until count) {
                states.put("sensor.t_$i", JSONObject().put("s", "$i").put("a", JSONObject().put("friendly_name", "Sensor $i")))
            }
            server.dashboardConfig = heavyTileDashboard(count)
            server.initialEntities = states

            val host = RecordingHost()
            val fallback = RecordingEngine()
            val engine = VitroEngine(
                fallback = fallback,
                enabled = { true },
                settings = { dev.glassworks.engine.EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = "${FakeHaServer.BASE}/lovelace/0") },
                tokenProvider = { _, done -> done(dev.glassworks.engine.vitro.data.HaToken.Ok(FakeHaServer.TOKEN)) },
                socketFactory = server::connect,
            ).also { it.warmStart = false }
            try {
                val page = engine.open(activity, host, Color.BLACK)
                try {
                    activity.setContentView(page.view)
                    val vvField = page.javaClass.getDeclaredField("vitroView").apply { isAccessible = true }
                    val vv = vvField.get(page) as VitroView
                    var now = 0L
                    vv.scheduler.sliceClock = { now += 25L; now }
                    vv.scheduler.postSlice = { task, _ ->
                        queue.addLast(task)
                        ({ queue.remove(task) })
                    }

                    page.load("${FakeHaServer.BASE}/lovelace/0")
                    awaitCondition("sliced build started", tick = { idle() }) { vv.buildInProgress }
                    assertTrue("cover still up before first screen draws", host.messages("ready").isEmpty())

                    runNextChunk()
                    idle()
                    assertEquals("Home app and Pocket receive ready on first screen", 1, host.messages("ready").size)
                    assertEquals("onFirstPaint called", 1, host.firstPaints.get())
                    assertEquals("onPageStop(true) called", listOf(true), host.pageStops)
                    assertTrue("slices below fold still running", vv.buildInProgress)

                    // Screensaver cover -> uncover during remaining slices stays clean and never double-signals ready.
                    page.setCovered(true)
                    page.setCovered(false)
                    while (vv.buildInProgress && queue.isNotEmpty()) runNextChunk()
                    idle()
                    assertFalse(vv.buildInProgress)
                    assertEquals("ready signalled exactly once across full build + screensaver return", 1, host.readyMessages().size)
                } finally {
                    page.close()
                }
            } finally {
                engine.islandServer.stop()
            }
        } finally {
            server.shutdown()
        }
    }

    /** The host's own limit counts from the first paint, so it's told of that without waiting for the states. */
    @Test
    fun theHostHearsTheFirstPaintBeforeTheStatesAreIn() {
        val server = FakeHaServer()
        server.haVersion = "2027.1.0"
        server.dashboardConfig = heavyTileDashboard(60)
        server.holdEntitySnapshot = true
        val host = RecordingHost()
        val engine = VitroEngine(
            fallback = RecordingEngine(), enabled = { true },
            settings = { dev.glassworks.engine.EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = "${FakeHaServer.BASE}/lovelace/0") },
            tokenProvider = { _, done -> done(dev.glassworks.engine.vitro.data.HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
        ).also { it.warmStart = false }
        try {
            val page = engine.open(activity, host, Color.BLACK)
            try {
                activity.setContentView(page.view)
                val vv = page.javaClass.getDeclaredField("vitroView").apply { isAccessible = true }.get(page) as VitroView
                var now = 0L
                vv.scheduler.sliceClock = { now += 25L; now }
                vv.scheduler.postSlice = { task, _ -> queue.addLast(task); ({ queue.remove(task) }) }
                page.load("${FakeHaServer.BASE}/lovelace/0")
                awaitCondition("sliced build started", tick = { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)) }) { vv.buildInProgress }
                runNextChunk()
                assertEquals("painted", 1, host.firstPaints.get())
                assertTrue("not ready: no state yet, and more cards to come", host.readyMessages().isEmpty())
                while (vv.buildInProgress && queue.isNotEmpty()) runNextChunk()
                assertEquals("the whole view is there", 1, host.readyMessages().size)
                assertEquals("told once", 1, host.firstPaints.get())
            } finally {
                page.close()
            }
        } finally {
            engine.islandServer.stop()
            server.shutdown()
        }
    }

    /**
     * Home Assistant refuses the token for a while, and the page tries again with the same sign-in. The states it had are still
     * there: a lock can have been opened since, so they neither lift the cover nor pass for what's true now.
     */
    @Test
    fun theStatesFromBeforeARefusedSignInDontLiftTheCover() {
        val server = FakeHaServer()
        server.dashboardConfig = heavyTileDashboard(60)
        server.initialEntities = JSONObject().apply { for (i in 0 until 60) put("sensor.t_$i", JSONObject().put("s", "$i").put("a", JSONObject())) }
        val url = "${FakeHaServer.BASE}/lovelace/0"
        val lost = dev.glassworks.engine.vitro.data.HaText.ui("ui.notification_toast.connection_lost")
        val host = RecordingHost()
        val engine = VitroEngine(
            fallback = RecordingEngine(), enabled = { true },
            settings = { dev.glassworks.engine.EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = url) },
            tokenProvider = { _, done -> done(dev.glassworks.engine.vitro.data.HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
        ).also { it.warmStart = false }
        fun later(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
        try {
            val page = engine.open(activity, host, Color.BLACK)
            try {
                activity.setContentView(page.view)
                val vv = page.javaClass.getDeclaredField("vitroView").apply { isAccessible = true }.get(page) as VitroView
                var now = 0L
                vv.scheduler.sliceClock = { now += 25L; now }
                vv.scheduler.postSlice = { task, _ -> queue.addLast(task); ({ queue.remove(task) }) }
                fun buildAll() { while (vv.buildInProgress && queue.isNotEmpty()) runNextChunk() }
                page.load(url)
                awaitCondition("built", tick = { idle(); buildAll() }) { host.readyMessages().size == 1 && !vv.buildInProgress }

                server.acceptedTokens = emptySet()
                server.dropConnection()
                awaitCondition("refused", tick = { idle() }) { host.locations.any { it?.endsWith("/auth/authorize") == true } }
                later(1_000)
                assertTrue("nobody updates what's on screen: ${vv.toastMessages}", lost in vv.toastMessages)

                // Let in again; the states take longer.
                server.acceptedTokens = setOf(FakeHaServer.TOKEN)
                server.holdEntitySnapshot = true
                later(VitroSignIn.FIRST_RETRY_MS)
                awaitCondition("built again, with the old states there", tick = { idle() }) { vv.buildInProgress }
                runNextChunk()
                assertEquals("the old states don't lift it", 1, host.readyMessages().size)
                later(1_000)
                assertTrue("nor pass for current: ${vv.toastMessages}", lost in vv.toastMessages)

                val follow = server.commands("subscribe_entities").last()
                server.pushEvent(follow.getInt("id"), JSONObject().put("a", server.initialEntities))
                awaitCondition("the new ones do", tick = { idle() }) { host.readyMessages().size == 2 }
                assertTrue("with cards still to come", vv.buildInProgress)
                assertFalse("they're current: ${vv.toastMessages}", lost in vv.toastMessages)
                buildAll()
                assertEquals("once", 2, host.readyMessages().size)
            } finally {
                page.close()
            }
        } finally {
            engine.islandServer.stop()
            server.shutdown()
        }
    }

    /** A pop-up opens over the finished view: a page that starts on its address isn't there to touch without it. */
    @Test
    fun aPageOnAPopUpsAddressIsReadyWithThePopUpOpen() {
        val server = FakeHaServer()
        val cards = heavyTileDashboard(60)
        cards.getJSONArray("views").getJSONObject(0).getJSONArray("cards").put(
            JSONObject().put("type", "custom:bubble-card").put("card_type", "pop-up").put("hash", "#kitchen").put("name", "Kitchen")
                .put("cards", JSONArray().put(JSONObject().put("type", "tile").put("entity", "sensor.t_0"))),
        )
        server.dashboardConfig = cards
        server.initialEntities = JSONObject().apply { for (i in 0 until 60) put("sensor.t_$i", JSONObject().put("s", "$i").put("a", JSONObject())) }
        val url = "${FakeHaServer.BASE}/lovelace/0#kitchen"
        val host = RecordingHost()
        val engine = VitroEngine(
            fallback = RecordingEngine(), enabled = { true },
            settings = { dev.glassworks.engine.EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = url) },
            tokenProvider = { _, done -> done(dev.glassworks.engine.vitro.data.HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
        ).also { it.warmStart = false }
        try {
            val page = engine.open(activity, host, Color.BLACK)
            try {
                activity.setContentView(page.view)
                val vv = page.javaClass.getDeclaredField("vitroView").apply { isAccessible = true }.get(page) as VitroView
                var now = 0L
                vv.scheduler.sliceClock = { now += 25L; now }
                vv.scheduler.postSlice = { task, _ -> queue.addLast(task); ({ queue.remove(task) }) }
                page.load(url)
                awaitCondition("sliced build started", tick = { idle() }) { vv.buildInProgress }
                runNextChunk()
                assertEquals("the view alone", 0, host.readyMessages().size)
                assertFalse(vv.popUps.showing)
                while (vv.buildInProgress && queue.isNotEmpty()) runNextChunk()
                assertTrue("the pop-up is open", vv.popUps.showing)
                assertEquals("and the page is ready", 1, host.readyMessages().size)
            } finally {
                page.close()
            }
        } finally {
            engine.islandServer.stop()
            server.shutdown()
        }
    }

    private fun RecordingHost.readyMessages() = portMessages.filter { it.optString("type") == "ready" }

    private fun findMasonryColumns(root: ViewGroup): List<LinearLayout> {
        val out = ArrayList<LinearLayout>()
        fun walk(vg: ViewGroup) {
            for (i in 0 until vg.childCount) {
                val c = vg.getChildAt(i)
                if (c is LinearLayout && c.orientation == LinearLayout.HORIZONTAL && c.childCount > 0 &&
                    (0 until c.childCount).all { c.getChildAt(it) is LinearLayout }
                ) {
                    for (j in 0 until c.childCount) out += c.getChildAt(j) as LinearLayout
                    return
                }
                if (c is ViewGroup) walk(c)
            }
        }
        walk(root)
        return out
    }

    private fun collectLeafViews(root: ViewGroup, out: MutableList<View>) {
        for (i in 0 until root.childCount) {
            val c = root.getChildAt(i)
            if (c is ViewGroup) collectLeafViews(c, out) else out += c
        }
    }
}
