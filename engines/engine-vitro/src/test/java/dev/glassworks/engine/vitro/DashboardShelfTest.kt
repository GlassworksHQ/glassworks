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
import android.widget.FrameLayout
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.cards.MiniGraphCardView
import dev.glassworks.engine.vitro.cards.subscribeCardModTemplate
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import org.junit.Rule

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DashboardShelfTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private val settings = EngineSettings(listOf("192.0.2.10"), 1f, false, "$base/dash-a/main")
    private lateinit var activity: Activity
    private val host = RecordingHost()
    private val server = FakeHaServer()
    private var page: Page? = null
    private var engine: VitroEngine? = null

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        server.dashboards = JSONArray("""[{"url_path":"dash-a","title":"A"},{"url_path":"dash-b","title":"B"},{"url_path":"dash-c","title":"C"},{"url_path":"dash-auto","title":"Auto"}]""")
        server.dashboardConfigs = mapOf(
            "dash-a" to dash("A", "light.a"),
            "dash-b" to JSONObject("""{"title":"B","views":[{"title":"Main","path":"main","cards":[{"type":"tile","entity":"light.b"},{"type":"vertical-stack","cards":[{"type":"custom:bubble-card","card_type":"pop-up","hash":"#bpop"},{"type":"tile","entity":"light.b"}]}]}]}"""),
            "dash-c" to dash("C", "light.c"),
            "dash-auto" to JSONObject("""{"title":"Auto","views":[{"title":"All","path":"all","cards":[{"type":"custom:auto-entities","card":{"type":"entities"},"filter":{"include":[{"domain":"light"}]}}]}]}"""),
        )
        server.initialEntities = JSONObject()
            .put("light.a", entity("light.a", "on"))
            .put("light.b", entity("light.b", "off"))
            .put("light.c", entity("light.c", "on"))
    }

    @After
    fun tearDown() {
        VitroClock.reset()
        engine?.let { runCatching { it.islandServer.stop() } }
        page?.let { p ->
            runCatching { (p.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(p) as? HaDashboardClient)?.close() }
            runCatching { p.close() }
        }
        server.shutdown()
    }

    private fun dash(title: String, eid: String) = JSONObject("""{"title":"$title","views":[{"title":"Main","path":"main","type":"sections","sections":[{"type":"grid","cards":[{"type":"tile","entity":"$eid"}]}]}]}""")
    private fun entity(id: String, state: String) = JSONObject("""{"s":"$state","a":{"friendly_name":"$id"},"lc":1700000000.0,"lu":1700000000.0}""")
    private fun idle(ms: Long = 0L) {
        if (ms > 0) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun lastSubHas(id: String) = server.commands("subscribe_entities").last().optJSONArray("entity_ids")?.let { a -> (0 until a.length()).any { a.getString(it) == id } } == true

    @Test
    fun singleEntryLiveRestoreWalkGenFollowsAllAccessPopUpAndGuards() {
        val eng = VitroEngine(RecordingEngine(), { settings }, { true }, { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, server::connect).apply {
            warmStart = false
        }
        engine = eng
        val p = eng.open(activity, host, Color.BLACK)
        page = p
        activity.setContentView(p.view)
        idle()
        val vv = (p.view as ViewGroup).getChildAt(0) as VitroView
        var ready = 0
        fun go(path: String, release: String? = null) {
            p.load("$base/$path")
            release?.let(server::release)
            val n = ++ready
            awaitCondition("ready #$n") {
                idle()
                host.messages("ready").size >= n && vv.currentViewBuilt
            }
        }

        go("dash-a/main")
        val treeA = vv.viewCache[0]!!
        val genField = p.javaClass.getDeclaredField("walkGeneration").apply { isAccessible = true }
        val genA = genField.getInt(p)
        val sh = p.javaClass.getDeclaredField("shelf").apply { isAccessible = true }.get(p) as VitroShelfHost

        go("dash-b/main#bpop")
        val gateOnShelf = vv.shelf.held!!.meta.viewGate!!
        assertTrue(vv.popUps.showing && gateOnShelf.isOpen && gateOnShelf.isShelved && genField.getInt(p) > genA)

        val fetches = server.commands("lovelace/config").size
        go("dash-a/main")
        assertSame(treeA, vv.viewCache[0])
        assertTrue(server.commands("lovelace/config").size == fetches && !vv.popUps.showing && genField.getInt(p) == genA)
        vv.session!!.watchViewEntities(ViewBuildTag(emptyList(), 0, genA, 0), listOf("sensor.late_member"))
        idle(300L)
        awaitCondition("late member") {
            idle()
            lastSubHas("sensor.late_member")
        }

        server.deletedDashboards += "dash-b"
        server.pushPanelsUpdated()
        awaitCondition("deleted evicted") {
            idle()
            vv.shelf.held == null
        }

        go("dash-c/main")
        val gateA = vv.shelf.held!!.meta.viewGate!!
        idle(DashboardShelf.KEEP_MS + 100L)
        assertTrue(vv.shelf.held == null && !gateA.isOpen && !gateA.isShelved && treeA.parent == null)

        sh.configConfirmed = false
        go("dash-a/main")
        assertNull(vv.shelf.held)
        vv.scheduler.rebuildWhenStatesLand(0, setOf("sensor.never"))
        go("dash-c/main")
        assertNull(vv.shelf.held)
        server.holdTypes += "lovelace/config"
        server.pushEvent(server.eventSubscriptionId("lovelace_updated")!!, JSONObject().put("data", JSONObject().put("url_path", "dash-c")))
        awaitCondition("edit unconfirmed") {
            idle()
            !sh.configConfirmed
        }
        go("dash-a/main", release = "lovelace/config")
        assertNull(vv.shelf.held)

        go("dash-auto/all")
        awaitCondition("wildcard") {
            idle()
            !server.commands("subscribe_entities").last().has("entity_ids")
        }
        go("dash-c/main")
        assertTrue(vv.shelf.shelvedFollowsAll() && !server.commands("subscribe_entities").last().has("entity_ids"))
        idle(DashboardShelf.KEEP_MS + 100L)
        awaitCondition("shrunk") {
            idle()
            lastSubHas("light.c")
        }
    }

    @Test
    fun budgetFloorWhileShownCardModLayerParkAndMiniGraph() {
        val store = EntityStore()
        val vv = VitroView(activity, store, Color.BLACK)
        activity.setContentView(vv)
        vv.idlePreparer.memoryInfo = { IdleViewPreparer.MemorySnapshot(availMem = 80L shl 20, threshold = 64L shl 20, totalMem = 1024L shl 20, lowMemory = false) }
        assertEquals(0L, vv.shelf.maxShelfBytes())
        vv.idlePreparer.memoryInfo = { IdleViewPreparer.MemorySnapshot(availMem = 600L shl 20, threshold = 64L shl 20, totalMem = 2048L shl 20, lowMemory = false) }
        assertTrue(vv.shelf.maxShelfBytes() > 0L && vv.shelf.maxShelfBytes() == vv.idlePreparer.currentBudget().maxBytes / 2L)

        val gate = CardGate(outer = null, shown = true)
        var stops = 0
        val ws = WhileShown(vv.mainHandler, {}, { stops++ }, gate)
        ws.follow(true)
        gate.setShelved(true)
        ws.follow(false)
        idle(CardGate.KEEP_MS + 100L)
        assertEquals(0, stops)
        gate.hide()
        gate.setShelved(false)
        ws.follow(false)
        idle(CardGate.KEEP_MS + 100L)
        assertEquals(1, stops)

        var pageAddr = "$base/dash-a/main#a"
        var watcher: (() -> Unit)? = null
        val hashes = mutableListOf<String>()
        val gateMod = CardGate(outer = null, shown = true)
        val session = testSession(
            store,
            pageUrl = { pageAddr },
            watchPage = { cb ->
                watcher = cb
                { watcher = null }
            },
            subscribeWs = { m, ev, _ ->
                hashes += m.getJSONObject("variables").optString("hash")
                ev(JSONObject().put("result", "ha-card{}"))
                val noop: () -> Unit = {}
                noop
            },
        )
        val baseMod = testContext(activity, store, session = session)
        val unsub = VitroCardContext(baseMod.session, baseMod.scope.withGate(gateMod)).subscribeCardModTemplate("{{ hash }}", JSONObject()) {}
        gateMod.setShelved(true)
        pageAddr = "$base/dash-b/main#b"
        watcher?.invoke()
        idle()
        pageAddr = "$base/dash-a/main#a"
        gateMod.setShelved(false)
        idle()
        assertEquals(listOf("a"), hashes)
        unsub()

        val pool = LayerPool(activity)
        val card = View(activity)
        val root = FrameLayout(activity).apply { addView(card) }
        vv.addView(root)
        val budget = LayerPool.CardLayerBudget(16L shl 20).apply { roots += root }
        pool.watch(card, budget) { v, _, _ -> if (budget.claim(v, 200, 200)) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE }
        card.layout(0, 0, 200, 200)
        pool.again(card)
        assertEquals(View.LAYER_TYPE_HARDWARE, card.layerType)
        budget.park()
        assertEquals(View.LAYER_TYPE_NONE, card.layerType)
        budget.unpark().forEach(pool::again)
        assertEquals(View.LAYER_TYPE_HARDWARE, card.layerType)

        var mgReads = 0
        val mg = MiniGraphCardView(
            testContext(activity, session = testSession(store, fetchHistory = { _, _, _ -> mgReads++ }, now = { 1_794_499_680_000L })),
            LovelaceParser.parseCard(JSONObject("""{"type":"custom:mini-graph-card","entities":["sensor.p"]}""")),
        )
        val mgHost = FrameLayout(activity).apply { addView(mg) }
        vv.addView(mgHost)
        mgHost.visibility = View.GONE
        mg.setViewHidden(true)
        idle(CardGate.KEEP_MS + 100L)
        assertEquals(1, mgReads)
        mgHost.visibility = View.VISIBLE
        mg.setViewHidden(false)
        assertEquals(2, mgReads)
    }
}
