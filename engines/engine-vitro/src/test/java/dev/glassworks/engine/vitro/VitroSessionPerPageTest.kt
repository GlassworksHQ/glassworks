/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.camera.CameraStream
import dev.glassworks.engine.vitro.camera.CameraStreamFactories
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamHost
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.cards.AutoEntitiesCardView
import dev.glassworks.engine.vitro.cards.ShortcutCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.IslandCardSizes
import dev.glassworks.engine.vitro.compat.IslandFrontend
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ViewBuildTag
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * One [VitroSession] per page and Home Assistant origin: every view's cards share it, and the per-view hooks act on
 * the view a card was built for ([ViewBuildTag]), never on the view on screen when they fire. Also the card scopes a
 * view build hands down (immutable per card) and the camera players a session keeps (a late WebRTC still counts).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VitroSessionPerPageTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    /** VitroView's collaborators are changed on the main thread only ([MainThreadChecks]), through the session's hooks too. */
    @get:Rule val mainThread = MainThreadChecks()

    private val base = FakeHaServer.BASE
    private var settings = EngineSettings(
        secureHosts = listOf("192.0.2.10"),
        zoom = 1f,
        remoteDebugging = false,
        dashboard = "$base/wall-test/living",
    )

    private lateinit var activity: Activity
    private val host = RecordingHost()
    private val fallback = RecordingEngine()
    private val server = FakeHaServer()
    private val opened = ArrayList<Page>()
    private val engines = ArrayList<VitroEngine>()

    /**
     * View 0 (masonry): an island card, a button with its own theme and a card-mod font, and an auto-entities whose
     * inner card has its own theme and is rebuilt when the lamp's state changes. View 1: one plain tile.
     */
    private val twoViews = """{"views": [
        {"title": "Living", "path": "living", "cards": [
          {"type": "custom:acme-wall-card", "rooms": [{"name": "Lounge"}]},
          {"type": "button", "entity": "light.lounge_lamp", "theme": "night",
           "card_mod": {"style": "ha-card { font-family: Georgia; }"}},
          {"type": "custom:auto-entities", "filter": {"include": [{"domain": "light", "state": "on"}]},
           "card": {"type": "entities", "theme": "night"}}
        ]},
        {"title": "Wall", "path": "wall", "cards": [{"type": "tile", "entity": "sensor.kitchen_temp"}]}
      ]}"""

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        IslandFrontend.clear()
    }

    @After
    fun tearDown() {
        CameraStreamFactories.unregister(CameraStreamKind.WEB_RTC)
        IslandFrontend.clear()
        engines.forEach { runCatching { it.islandServer.stop() } }
        opened.forEach { page ->
            page.close()
        }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun awaitMain(message: String, cond: () -> Boolean) = awaitCondition(message, tick = { idle() }, cond = cond)

    private fun readyPage(): Page {
        val engine = VitroEngine(
            fallback = fallback,
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        page.load("$base/wall-test/living")
        awaitMain("first ready") { host.messages("ready").isNotEmpty() }
        return page
    }

    private fun vitroView(page: Page): VitroView = (page.view as ViewGroup).getChildAt(0) as VitroView

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The context a built card keeps ([CardSurface]'s). */
    private fun ctxOf(card: View): VitroCardContext {
        var c: Class<*>? = card.javaClass
        while (c != null && c != CardSurface::class.java) c = c.superclass
        val f = (c ?: error("not a card surface: ${card.javaClass}")).getDeclaredField("ctx").apply { isAccessible = true }
        return f.get(card) as VitroCardContext
    }

    private fun <T> field(page: Page, name: String): T {
        @Suppress("UNCHECKED_CAST")
        return page.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(page) as T
    }

    /** The [Page] contract: a page that is closed is over, whatever is still asked of it. */
    @Test
    fun aClosedPageConnectsNoMoreWhateverIsAskedOfIt() {
        server.dashboardConfig = JSONObject(twoViews)
        for (start in listOf("$base/wall-test/living", "$base/config/dashboard")) {
            fallback.pages.clear()
            val page = readyPage()
            if (!start.endsWith("living")) {
                page.load(start)
                awaitMain("Home Assistant's own page") { fallback.pages.isNotEmpty() }
            }
            page.close()
            assertTrue("$start: its connection is closed", server.sockets.all { it.closed })
            val asked = listOf<Pair<String, () -> Unit>>(
                "load" to { page.load("$base/wall-test/wall") }, "loadHome" to { page.loadHome("$base/wall-test/living") },
                "load a page of Home Assistant's" to { page.load("$base/config/dashboard") }, "reload" to { page.reload() },
                "goBack" to { page.goBack() }, "restart" to { page.restart() },
                "post" to { page.post(JSONObject("""{"type": "moreInfo", "entity": "light.lounge_lamp"}""")) },
                "setActive" to { page.setActive(false); page.setActive(true) },
                "setCovered" to { page.setCovered(true); page.setCovered(false) }, "setDark" to { page.setDark(true); page.setDark(false) },
                "close" to { page.close() },
            )
            val connections = server.connectUrls.size
            val pages = fallback.pages.size
            for ((what, ask) in asked) {
                ask()
                // Past the client's first tries to connect again, on the main thread's clock and on the client's own.
                repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2)); Thread.sleep(20) }
                assertEquals("$start, $what: no new connection", connections, server.connectUrls.size)
                assertEquals("$start, $what: no new page of the other engine", pages, fallback.pages.size)
            }
        }
    }

    @Test
    fun aViewsHooksActOnThatViewWhicheverViewIsOnScreen() {
        server.dashboardConfig = JSONObject(twoViews)
        val page = readyPage()
        val vv = vitroView(page)
        val session = vv.session
        assertNotNull("the page has its session once a dashboard loads", session)
        assertEquals(0, vv.currentViewIndex)
        val island = all(vv).filterIsInstance<WebIslandCardView>().single()
        val islandCtx = ctxOf(island)
        val themedCtx = all(vv).filterIsInstance<CardSurface>().map(::ctxOf).first { it.theme.name == "night" && VitroFonts.familyOf(it.context) == "Georgia" }
        // Every card of the view is on the page's one session, with the view's build.
        assertSame(session, islandCtx.session)
        assertSame(session, themedCtx.session)
        assertEquals(0, islandCtx.scope.build.viewIndex)
        assertEquals(islandCtx.scope.build, themedCtx.scope.build)
        val built = islandCtx.scope.build

        // On to view 1: view 0's cards keep reporting, about view 0.
        page.load("$base/wall-test/wall")
        idle()
        assertEquals(1, vv.currentViewIndex)
        assertSame("one session for every view", session, vv.session)
        islandCtx.watchAllEntities()
        themedCtx.watchAllEntities()
        idle()
        assertEquals("the walk is view 0's", setOf(0), field<VitroShelfHost>(page, "shelf").walkedViews)
        assertFalse("view 1, on screen, doesn't follow every entity for it", field<DashboardEntities>(page, "entities").selectedFollowsAll)

        // The dashboard's resources change: a report from view 0's island is about the scripts it was built with.
        val islandCard = LovelaceParser.parseCard(JSONObject("""{"type": "custom:acme-wall-card"}"""))
        vv.resourcesList = vv.resourcesList + LovelaceResource("/local/later.js", "module")
        idle()
        assertNotEquals(built.resources, vv.resourcesList)
        islandCtx.islandFailed(islandCard, "no ha-form")
        assertEquals("no ha-form", IslandFrontend.reason(built.resources, "custom:acme-wall-card"))
        assertNull("not the resources of now", IslandFrontend.reason(vv.resourcesList, "custom:acme-wall-card"))
        islandCtx.needsFrontend(LovelaceParser.parseCard(JSONObject("""{"type": "custom:acme-other-card"}""")), listOf("ha-form"), emptyList())
        assertNotNull(IslandFrontend.reason(built.resources, "custom:acme-other-card"))
        assertNull(IslandFrontend.reason(vv.resourcesList, "custom:acme-other-card"))
        idle()

        // A new config of the dashboard: view 0's walk, reported late, is the old config's and is dropped.
        val gen = field<Int>(page, "walkGeneration")
        // An edit (the same config again is no new one).
        server.dashboardConfig = JSONObject(twoViews).also { c ->
            c.getJSONArray("views").getJSONObject(1).getJSONArray("cards").put(JSONObject("""{"type": "tile", "entity": "binary_sensor.front_door"}"""))
        }
        server.pushEvent(server.eventSubscriptionId("lovelace_updated")!!, JSONObject().put("event_type", "lovelace_updated"))
        awaitMain("the new config") { field<Int>(page, "walkGeneration") > gen }
        assertTrue(field<VitroShelfHost>(page, "shelf").walkedViews.isEmpty())
        islandCtx.watchAllEntities()
        idle()
        assertTrue("a stale walk follows nothing", field<VitroShelfHost>(page, "shelf").walkedViews.isEmpty())

        // Another Home Assistant: a new session, and a size view 0's island reports late is the old server's.
        settings = settings.copy(dashboard = "http://192.0.2.20:8123/wall-test/living")
        page.load("http://192.0.2.20:8123/wall-test/living")
        awaitMain("second connection") { server.connectUrls.size == 2 }
        assertNotSame("the new origin's session", session, vv.session)
        assertEquals("http://192.0.2.20:8123", vv.session!!.haBase)
        assertNotEquals(built.serverGen, vv.serverGeneration)
        val sized = LovelaceParser.parseCard(JSONObject("""{"type": "custom:acme-wall-card", "rooms": [{"name": "Lounge"}]}"""))
        islandCtx.islandCardSize(sized, 7.0)
        assertNull("the old server's size is dropped", IslandCardSizes.size(sized.raw))
    }

    @Test
    fun aThemedCardRebuiltWhileAnotherViewShowsKeepsItsOwnView() {
        server.dashboardConfig = JSONObject(twoViews)
        val page = readyPage()
        val vv = vitroView(page)
        val auto = all(vv).filterIsInstance<AutoEntitiesCardView>().single()
        val first = ctxOf(all(auto).filterIsInstance<CardSurface>().first())
        assertEquals("night", first.theme.name)
        assertEquals(0, first.scope.build.viewIndex)

        // View 0's tree the card was found in: if the engine builds view 0 again before the store changes (a locale or
        // theme change, a dropped view), this card is the old tree's and never hears the change.
        val tree0 = vv.viewCache[0]
        val store = vv.session!!.store
        val subsBefore = server.commands("subscribe_entities").size
        val snapshots = java.util.concurrent.atomic.AtomicInteger(0)
        val unsubSnap = store.subscribeSnapshot { snapshots.incrementAndGet() }
        page.load("$base/wall-test/wall")
        idle()
        assertEquals(1, vv.currentViewIndex)
        // Switching off view 0 (auto-entities, every entity) replaces the subscription with the dashboard's entities;
        // wait for the replacement snapshot covering the lamp to land before changing it locally, or that snapshot
        // ("on") can arrive after putLocal("off") and overwrite it before auto-entities' posted refresh runs.
        try {
            awaitMain("view 1's resubscription snapshots") {
                val sent = server.commands("subscribe_entities").drop(subsBefore)
                val coversLamp = sent.any { cmd ->
                    val ids = cmd.optJSONArray("entity_ids")
                    ids == null || (0 until ids.length()).any { ids.getString(it) == "light.lounge_lamp" }
                }
                coversLamp && snapshots.get() >= sent.size
            }
        } finally {
            unsubSnap()
        }
        // The lamp goes off: auto-entities builds its inner card again, behind view 1.
        store.putLocal(store["light.lounge_lamp"]!!.copy(state = "off"))
        idle()
        val rebuilt = ctxOf(all(auto).filterIsInstance<CardSurface>().first())
        assertNotSame(
            "a new inner card (view 0's tree ${if (vv.viewCache[0] === tree0) "is still" else "is no longer"} the one the card " +
                "was found in; locale rebuilds ${vv.localeRebuilds}; stale views ${vv.viewCache.staleViews}; " +
                "lamp ${store["light.lounge_lamp"]?.state})",
            first,
            rebuilt,
        )
        assertEquals("night", rebuilt.theme.name)
        assertEquals("built for view 0, not the view on screen", 0, rebuilt.scope.build.viewIndex)
        assertEquals(first.scope.build, rebuilt.scope.build)
        assertSame(vv.session, rebuilt.session)
    }

    @Test
    fun aCardKeepsItsGridLayoutAfterItsBuild() {
        val store = EntityStore()
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        val session = VitroSession(
            haBase = base,
            store = store,
            accessToken = { null },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
        )
        val ctx = VitroCardContext(session, CardScope(activity, ThemeResolver.resolve(ThemeCatalog(), false), ViewBuildTag(emptyList(), 0), viewType = "sections"))
        val card = LovelaceParser.parseCard(JSONObject("""{"type": "shortcut", "label": "Kitchen", "vertical": true}"""))
        val shortcut = vv.buildCard(card, ctx, false, layout = "grid").let { all(it) }.filterIsInstance<ShortcutCardView>().single()
        val fixed = ShortcutCardView::class.java.getDeclaredMethod("getFixedInfoHeight").apply { isAccessible = true }
        assertEquals("hui-shortcut-card in a grid: fixedInfoHeight, read after the build", true, fixed.invoke(shortcut))
        assertEquals("grid", ctxOf(shortcut).cardLayout)
        assertNull("the view's own scope is untouched", ctx.cardLayout)
    }

    @Test
    fun aPlayerRegisteredAfterThePlayersWereMadeCounts() {
        CameraStreamFactories.unregister(CameraStreamKind.WEB_RTC)
        val host = CameraStreamHost(
            context = activity,
            main = Handler(Looper.getMainLooper()),
            haBase = base,
            accessToken = { null },
            callWs = { _, done -> done(false, null, null) },
            subscribeWs = { _, _, onError -> onError(null); {} },
        )
        val players = CameraPlayers.forHost(host) { null }
        assertFalse("no WebRTC player yet", players.supports(CameraStreamKind.WEB_RTC))
        assertTrue(players.supports(CameraStreamKind.HLS))

        var made = 0
        var prewarmed = 0
        val stream = object : CameraStream {
            override val view: View = View(activity)
            override var listener: CameraStream.Listener? = null
            override fun start() {}
            override fun setActive(active: Boolean) {}
            override fun close() {}
        }
        CameraStreamFactories.register(CameraStreamKind.WEB_RTC) {
            made++
            object : CameraStreamFactory {
                override fun create(entityId: String, kind: CameraStreamKind): CameraStream = stream
                override fun prewarm() { prewarmed++ }
            }
        }
        assertTrue("the same players take WebRTC once it registers", players.supports(CameraStreamKind.WEB_RTC))
        assertNotNull(players.create("camera.front_door", CameraStreamKind.WEB_RTC))
        players.factory(CameraStreamKind.WEB_RTC, passive = false)!!.prewarm()
        assertNotNull(players.create("camera.back_door", CameraStreamKind.WEB_RTC))
        assertEquals("one factory for the provider", 1, made)
        assertEquals(1, prewarmed)

        CameraStreamFactories.unregister(CameraStreamKind.WEB_RTC)
        assertFalse(players.supports(CameraStreamKind.WEB_RTC))
    }

    @Test
    fun aPlayerThatFailsToStartIsLoggedAndTheBuiltInOneServes() {
        val host = CameraStreamHost(
            context = activity,
            main = Handler(Looper.getMainLooper()),
            haBase = base,
            accessToken = { null },
            callWs = { _, done -> done(false, null, null) },
            subscribeWs = { _, _, onError -> onError(null); {} },
        )
        val players = CameraPlayers.forHost(host) { null }
        var asked = 0
        CameraStreamFactories.register(CameraStreamKind.HLS) { asked++; throw IllegalStateException("no decoder") }
        try {
            ShadowLog.clear()
            assertTrue("Vitro's own HLS player serves", players.supports(CameraStreamKind.HLS))
            assertTrue(players.supports(CameraStreamKind.HLS))
            assertEquals("asked once while it stays registered", 1, asked)
            val logged = ShadowLog.getLogsForTag("Vitro").filter { "HLS camera player failed" in it.msg }
            assertEquals("said once, with what it threw", 1, logged.size)
            assertTrue(logged.single().throwable is IllegalStateException)
        } finally {
            CameraStreamFactories.unregister(CameraStreamKind.HLS)
        }
    }

    @Test
    fun aPlayerModuleThatCantLoadFallsBackAsWell() {
        // An Error (a class or native library a player module lacks) mustn't leave the card's build either.
        val host = CameraStreamHost(
            context = activity,
            main = Handler(Looper.getMainLooper()),
            haBase = base,
            accessToken = { null },
            callWs = { _, done -> done(false, null, null) },
            subscribeWs = { _, _, onError -> onError(null); {} },
        )
        val players = CameraPlayers.forHost(host) { null }
        CameraStreamFactories.register(CameraStreamKind.HLS) { throw UnsatisfiedLinkError("no libwebrtc") }
        CameraStreamFactories.register(CameraStreamKind.WEB_RTC) { throw NoClassDefFoundError("org/webrtc/PeerConnection") }
        try {
            ShadowLog.clear()
            assertTrue("Vitro's own HLS player serves", players.supports(CameraStreamKind.HLS))
            assertFalse("no WebRTC player at all", players.supports(CameraStreamKind.WEB_RTC))
            assertNull(players.create("camera.porch", CameraStreamKind.WEB_RTC))
            assertNull(players.factory(CameraStreamKind.WEB_RTC, passive = true))
            val logged = ShadowLog.getLogsForTag("Vitro").filter { "camera player failed" in it.msg }
            assertEquals("one line per provider", 2, logged.size)
            assertTrue(logged.any { it.throwable is UnsatisfiedLinkError })
            assertTrue(logged.any { it.throwable is NoClassDefFoundError })
        } finally {
            CameraStreamFactories.unregister(CameraStreamKind.HLS)
        }
    }
}
