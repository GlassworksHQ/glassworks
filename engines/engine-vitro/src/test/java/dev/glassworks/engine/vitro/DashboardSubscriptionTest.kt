/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.ViewGroup
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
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
 * G-performance L3, fix B: Vitro follows every entity the dashboard references, once per connection, as HA's frontend
 * subscribes once at startup. A view switch asks HA for nothing and waits for no snapshot; a config change asks only
 * for its new ids; a dashboard above the cap goes back to one view's entities at a time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DashboardSubscriptionTest {
    /** The data layer's lock order, checked as the client runs ([LockOrderChecks]). */
    @get:Rule val lockOrder = LockOrderChecks()

    /** Its clients never go to the network for HA's frontend files ([NoHaFrontendFetch]). */
    @get:org.junit.Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private val settings = EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = "$base/wall-test/living")

    private lateinit var activity: Activity
    private val host = RecordingHost()
    private val server = FakeHaServer()
    private val engines = ArrayList<VitroEngine>()
    private val opened = ArrayList<Page>()

    /** Four views, a subview among them; the shopping list with no entity of its own follows every entity. */
    private val dashboard = """{"title": "Test Home", "views": [
        {"title": "Living", "path": "living", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]},
        {"title": "Kitchen", "path": "kitchen", "cards": [{"type": "entities", "entities": ["sensor.kitchen_temp"]}]},
        {"title": "Hall", "path": "hall", "subview": true, "cards": [{"type": "tile", "entity": "binary_sensor.front_door"}]},
        {"title": "List", "path": "list", "cards": [{"type": "shopping-list", "item_tap_action": "toggle"}]}]}"""

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        server.dashboardConfig = JSONObject(dashboard)
    }

    @After
    fun tearDown() {
        engines.forEach { runCatching { it.islandServer.stop() } }
        opened.forEach { page ->
            runCatching { (page.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(page) as? HaDashboardClient)?.close() }
        }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
    private fun awaitMain(message: String, cond: () -> Boolean) = awaitCondition(message, tick = { idle() }, cond = cond)
    private fun settleOtherViews() = advance(DashboardEntities.USABLE_SETTLE_MS + 50L)

    private fun readyPage(view: String = "living"): Page {
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        page.load("$base/wall-test/$view")
        awaitMain("first ready") { host.messages("ready").isNotEmpty() }
        return page
    }

    private fun vitroView(page: Page): VitroView = (page.view as ViewGroup).getChildAt(0) as VitroView
    private fun store(page: Page) = page.javaClass.getDeclaredField("store").apply { isAccessible = true }.get(page) as EntityStore
    // The writer can send subscribe_entities before the reader posts the deferral. The reader processes
    // the first snapshot after that post. Drain the main queue again before dropping the socket or moving time.
    private fun awaitDeferredFirstView(page: Page) {
        val states = store(page)
        awaitMain("first view snapshot received") { subs().size == 1 && states.anyAnswered }
        awaitMain("other views deferred after first snapshot") { vitroView(page).scheduler.awaitingOtherViewsStates }
    }

    /** The panel's own name for its Manage page (#5463), out of the device list the cards' names come from. */
    @Test
    fun theHostHearsWhatHomeAssistantCallsThePanel() {
        val devices = "config/device_registry/list"
        fun say(json: String) { server.deviceRegistry = JSONArray(json) }
        fun changed() = server.pushEvent(server.eventSubscriptionId("device_registry_updated")!!, JSONObject().put("event_type", "device_registry_updated"))
        say("""[{"id": "lamp", "name": "Lamp"}, {"id": "panel", "name": "Aqara S1 Plus", "name_by_user": null}]""")
        readyPage()
        awaitMain("the panel's name") { host.ownDeviceNames.isNotEmpty() }
        assertEquals(listOf<Pair<String?, String>>("Aqara S1 Plus" to base), host.ownDeviceNames.toList())
        assertEquals("no request of its own", 1, server.commands(devices).size)

        say("""[{"id": "lamp", "name": "Lamp"}, {"id": "panel", "name": "Aqara S1 Plus", "name_by_user": "Kitchen"}]""")
        changed()
        awaitMain("its new name") { host.ownDeviceNames.size == 2 }
        assertEquals("Kitchen" to base, host.ownDeviceNames.last())
        assertEquals("one read per change, as before", 2, server.commands(devices).size)

        say("""[{"id": "lamp", "name": "Lamp"}]""") // removed from Home Assistant
        changed()
        awaitMain("no name any more") { host.ownDeviceNames.size == 3 }
        assertEquals(null to base, host.ownDeviceNames.last())
    }

    private val lost = "Connection lost. Reconnecting…"

    private fun reconnectWithOldStates(): VitroView {
        val page = readyPage()
        activity.setContentView(page.view)
        val view = vitroView(page)
        settleOtherViews()
        awaitMain("initial snapshot") { !view.scheduler.awaitingOtherViewsStates }
        val count = server.sockets.size
        server.holdEntitySnapshot = true
        server.dropConnection()
        awaitMain("new connection subscribed") {
            server.sockets.size > count &&
                server.sockets.last().received.any { it.optString("type") == "subscribe_entities" }
        }
        advance(1_100)
        return view
    }

    @Test
    fun reconnectWaitsForTheVisibleSnapshotAndStillSendsTheDisplayedDirection() {
        val view = reconnectWithOldStates()
        assertTrue(lost in view.toastMessages)
        val ctx = requireNotNull(view.cardContext(view.headerTheme(), 0))
        val id = "light.lounge_lamp"
        val shown = requireNotNull(ctx.store[id]).state
        ctx.toggleEntity(id)
        awaitMain("the tap goes out while the snapshot is held") { server.commands("call_service").isNotEmpty() }
        assertEquals(if (shown == "on") "turn_off" else "turn_on", server.commands("call_service").single().getString("service"))
        val parts = server.sockets.last().received.filter { it.optString("type") == "subscribe_entities" }
        val visible = parts.single { id in ids(it) }
        val states = JSONObject(FakeHaServer.ENTITIES_JSON)
        server.pushEvent(visible.getInt("id"), JSONObject().put("a", JSONObject().put(id, states.get(id))))
        awaitMain("the visible view is enough") { lost !in view.toastMessages }
        assertTrue("the other view still waits", view.scheduler.awaitingOtherViewsStates)
    }

    @Test
    fun reconnectHasAThreeSecondLimitWhenNoEntitySnapshotArrives() {
        // Measure from authentication itself, independent of the time the socket and the view take to settle.
        var banner: String? = null
        val entities = DashboardEntities(
            main = android.os.Handler(Looper.getMainLooper()), client = { null }, disposed = { false },
            sidebarEntities = { emptySet() }, isAttached = { false }, postOnAnimation = {},
            setAwaitingOtherViews = { _, _ -> }, connectionBanner = { banner = it },
        )
        val parsed = dev.glassworks.engine.vitro.model.LovelaceParser.parseDashboard(JSONObject(dashboard))
        entities.onViewSelected(parsed.views.first(), null, emptySet())
        entities.onDisconnected()
        entities.onConnected(0, true)
        entities.onSnapshot(setOf("sensor.kitchen_temp"))
        advance(2_999)
        assertEquals(lost, banner)
        advance(1)
        assertEquals(null, banner)
        entities.onDisconnected()
        entities.onConnected(0, true)
        advance(1_000)
        entities.onDisconnected()
        advance(2_100)
        assertEquals("old timer cannot hide another disconnect", lost, banner)
        entities.cancel()
    }

    /** After a refused sign-in another client starts, with the states of the one before still there. */
    @Test
    fun statesOfAClientThatsGoneAreShownAsAfterALostConnection() {
        var banner: String? = null
        val entities = DashboardEntities(
            main = android.os.Handler(Looper.getMainLooper()), client = { null }, disposed = { false },
            sidebarEntities = { emptySet() }, isAttached = { false }, postOnAnimation = {},
            setAwaitingOtherViews = { _, _ -> }, connectionBanner = { banner = it },
        )
        val view = dev.glassworks.engine.vitro.model.LovelaceParser.parseDashboard(JSONObject(dashboard)).views.first()
        entities.reset(keptStates = true)
        assertEquals("no view with them yet", null, banner)
        entities.onConnected(0, false)
        entities.onSnapshot(setOf("zone.work"))
        entities.onViewSelected(view, null, emptySet())
        assertEquals("another entity's came", lost, banner)
        entities.onConnected(0, false)
        entities.onSnapshot(setOf("sensor.kitchen_temp", "light.lounge_lamp"))
        assertEquals("the view's own are in", null, banner)
        for (came in listOf(setOf("sensor.kitchen_temp", "light.lounge_lamp"), emptySet())) {
            entities.reset(keptStates = true)
            entities.onSnapshot(came)
            entities.onViewSelected(view, null, emptySet())
            assertEquals("in before the view: $came", null, banner)
        }
        entities.reset()
        entities.onViewSelected(view, null, emptySet())
        assertEquals("none were there", null, banner)
        entities.cancel()
    }

    @Test
    fun aViewWithoutEntitiesDoesNotWaitForOtherViewsOnReconnect() {
        server.dashboardConfig = JSONObject(dashboard).apply {
            getJSONArray("views").getJSONObject(0).put("cards", JSONArray())
        }
        val view = reconnectWithOldStates()
        assertFalse(lost in view.toastMessages)
    }

    @Test
    fun aCachedViewsRuntimeReadsNeitherDelayNorDismissTheCurrentViewsNotice() {
        var banner: String? = null
        val entities = DashboardEntities(
            main = android.os.Handler(Looper.getMainLooper()), client = { null }, disposed = { false },
            sidebarEntities = { emptySet() }, isAttached = { false }, postOnAnimation = {},
            setAwaitingOtherViews = { _, _ -> }, connectionBanner = { banner = it },
        )
        val parser = dev.glassworks.engine.vitro.model.LovelaceParser
        val empty = JSONObject("""{"cards":[]}""")
        fun select(index: Int) {
            val config = if (index == 2) JSONObject(dashboard).getJSONArray("views").getJSONObject(1) else empty
            entities.onViewSelected(parser.parseView(index, config), null, emptySet())
        }
        fun reconnect(index: Int) {
            entities.onDisconnected()
            entities.onConnected(index, true)
        }
        select(0)
        entities.watchRuntime("zone.work")
        select(1)
        entities.watchRuntime("zone.garden", viewIndex = 0) // a late lookup by the first view's island
        reconnect(1)
        assertEquals("no entities on the second view", null, banner)
        select(0)
        reconnect(0)
        assertEquals("the cached view still needs its zone", lost, banner)
        select(1)
        assertEquals("empty view selected during the wait", null, banner)
        select(2)
        reconnect(2)
        entities.onSnapshot(setOf("zone.work"))
        assertEquals("another view answered", lost, banner)
        entities.onSnapshot(setOf("sensor.kitchen_temp"))
        assertEquals(null, banner)
        entities.cancel()
    }

    private fun subs() = server.commands("subscribe_entities")
    private fun ids(m: JSONObject): Set<String> = m.optJSONArray("entity_ids")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty()
    private val union = setOf("light.lounge_lamp", "sensor.kitchen_temp", "binary_sensor.front_door")

    /** Switches to [path] and runs only what's due now: a build that waited for states would still be waiting. */
    private fun switchTo(page: Page, path: String, index: Int) {
        page.load("$base/wall-test/$path")
        idle()
        val vv = vitroView(page)
        assertEquals(index, vv.currentViewIndex)
    }

    @Test
    fun theDashboardIsSubscribedOnceWithTheViewOnScreenFirst() {
        // Hold resources so we can observe the deferred state before the active view finishes building.
        server.holdTypes += "lovelace/resources"
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        val vv = vitroView(page)
        var readyCount = 0
        vv.scheduler.onOtherViewsStatesReady = { readyCount++ }
        page.load("$base/wall-test/living")
        awaitDeferredFirstView(page)
        assertEquals(setOf("light.lounge_lamp"), ids(subs()[0]))

        // Release resources so the active view finishes building and draws its final frame: the remaining views go out.
        server.release("lovelace/resources")
        awaitMain("both parts") { subs().size == 2 }
        assertEquals(setOf("sensor.kitchen_temp", "binary_sensor.front_door"), ids(subs()[1]))
        awaitMain("second snapshot clears awaitingOtherViewsStates") { !vv.scheduler.awaitingOtherViewsStates && readyCount == 1 }
    }

    @Test
    fun aViewSwitchSendsNoSubscribeAndWaitsForNoSnapshot() {
        val page = readyPage()
        val store = store(page)
        settleOtherViews()
        awaitMain("every state of the dashboard") { subs().size == 2 && union.all { store[it] != null } }
        // From now on a subscription would never be answered: a view that waited for one would never build.
        server.holdEntitySnapshot = true
        val before = server.received.size
        switchTo(page, "kitchen", 1)
        assertTrue("built at once, with its states", vitroView(page).currentViewBuilt)
        assertEquals("Kitchen", engines.single().lastMetrics.viewTitle)
        switchTo(page, "hall", 2) // a subview
        assertTrue(vitroView(page).currentViewBuilt)
        switchTo(page, "living", 0)
        assertEquals(2, subs().size)
        assertTrue("no entity subscription dropped", server.commands("unsubscribe_events").none { u -> subs().any { it.getInt("id") == u.optInt("subscription") } })
        assertTrue(server.received.drop(before).none { it.optString("type") == "subscribe_entities" })
    }

    /** A panel can have little memory: what names no entity must not bring every state of the home. */
    @Test
    fun aDashboardWhoseCardsNameNoEntityAsksForNone() {
        for (card in listOf(
            """{"type": "markdown", "content": "Hello"}""",
            // A condition Home Assistant turns down names none either.
            """{"type": "markdown", "content": "Hello", "visibility": [{"condition": "state", "entity_id": "light.lounge_lamp", "entity": "light.x", "state": "on"}]}""",
        )) {
            server.received.clear()
            server.dashboardConfig = JSONObject("""{"views": [{"title": "Living", "path": "living", "cards": [$card]}]}""")
            val page = readyPage()
            awaitMain("built") { vitroView(page).currentViewBuilt }
            awaitMain("the panels") { server.commands("lovelace/config").isNotEmpty() }
            idle()
            assertEquals(card, emptyList<String>(), subs().map { it.toString() })
            host.portMessages.clear()
        }
    }

    @Test
    fun aConfigChangeSubscribesOnlyItsNewIds() {
        val page = readyPage()
        settleOtherViews()
        awaitMain("both parts") { subs().size == 2 }
        val updated = JSONObject(dashboard)
        updated.getJSONArray("views").getJSONObject(1).getJSONArray("cards")
            .put(JSONObject("""{"type": "entities", "entities": ["sensor.unreferenced_power"]}"""))
        server.dashboardConfig = updated
        server.pushEvent(server.eventSubscriptionId("lovelace_updated")!!, JSONObject().put("event_type", "lovelace_updated"))
        awaitMain("the new id") { subs().size == 3 }
        assertEquals(setOf("sensor.unreferenced_power"), ids(subs()[2]))
        awaitMain("its state") { store(page)["sensor.unreferenced_power"] != null }
        assertTrue(server.commands("unsubscribe_events").none { u -> subs().any { it.getInt("id") == u.optInt("subscription") } })
    }

    @Test
    fun aMalformedIdInAnotherViewNeverStopsTheDashboardsEntities() {
        // HA refuses a whole subscribe_entities for one malformed id (the fake does too): a typo in a third view must
        // not cost the view on screen, or the kitchen's, their states.
        val bad = JSONObject(dashboard)
        bad.getJSONArray("views").put(JSONObject("""{"title": "Typo", "path": "typo", "cards": [{"type": "tile", "entity": "not-an-id"}]}"""))
        server.dashboardConfig = bad
        val page = readyPage()
        val store = store(page)
        settleOtherViews()
        awaitMain("every valid state") { union.all { store[it] != null } }
        assertTrue("never sent", subs().none { "not-an-id" in ids(it) })
        assertTrue("HA's frontend shows it as not found", store.isMissing("not-an-id"))
        switchTo(page, "kitchen", 1)
        assertTrue("the kitchen's view builds with its state", vitroView(page).currentViewBuilt)
        assertEquals("21.5", store["sensor.kitchen_temp"]?.state)
    }

    @Test
    fun aViewThatFollowsEveryEntityDoesSoOnlyWhileItShows() {
        val page = readyPage()
        settleOtherViews()
        awaitMain("both parts") { subs().size == 2 }
        page.load("$base/wall-test/list")
        awaitMain("every entity") { subs().size == 3 }
        assertFalse(subs()[2].has("entity_ids"))
        page.load("$base/wall-test/kitchen")
        awaitMain("the dashboard's again") { subs().size == 5 }
        // The view on screen first, then the rest of the dashboard.
        assertEquals(setOf("sensor.kitchen_temp"), ids(subs()[3]))
        assertEquals(union - "sensor.kitchen_temp", ids(subs()[4]))
    }

    @Test
    fun anIslandsRuntimeReadAddsOnlyThatEntity() {
        val page = readyPage()
        settleOtherViews()
        awaitMain("both parts") { subs().size == 2 }
        val watch = page.javaClass.getDeclaredMethod("watchRuntimeEntity", String::class.java).apply { isAccessible = true }
        // A person tile's zone (#935): asked for on its own, never every entity.
        watch.invoke(page, "zone.work")
        watch.invoke(page, "sensor.kitchen_temp") // on another view, followed already
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
        awaitMain("the zone") { subs().size == 3 }
        assertEquals(setOf("zone.work"), ids(subs()[2]))
        // A view switch after it asks for nothing.
        page.load("$base/wall-test/kitchen")
        idle()
        assertEquals(3, subs().size)
    }

    @Test
    fun externalStatisticsLeaveRoomForRealRuntimeEntities() {
        val page = readyPage()
        settleOtherViews()
        awaitMain("both parts") { subs().size == 2 }
        val watch = page.javaClass.getDeclaredMethod("watchRuntimeEntity", String::class.java).apply { isAccessible = true }
        repeat(MAX_RUNTIME_ENTITIES) { watch.invoke(page, "source:meter_$it") }
        watch.invoke(page, "sensor.grid_power")
        advance(RUNTIME_RESUBSCRIBE_MS + 50L)
        awaitMain("the power sensor is followed") { subs().size > 2 }
        assertEquals(setOf("sensor.grid_power"), ids(subs().last()))
    }

    @Test
    fun aDashboardAboveTheCapFollowsOneViewAtATime() {
        // Two views whose entities together pass the cap. Conditions name them: cheap to build, all counted.
        fun view(path: String, prefix: String, n: Int, entity: String): JSONObject {
            val conditions = JSONArray()
            for (i in 0 until n) conditions.put(JSONObject().put("condition", "state").put("entity", "sensor.${prefix}_$i").put("state", "on"))
            return JSONObject().put("title", path).put("path", path).put("cards", JSONArray()
                .put(JSONObject().put("type", "tile").put("entity", entity))
                .put(JSONObject().put("type", "conditional").put("conditions", conditions).put("card", JSONObject("""{"type": "markdown", "content": "x"}"""))))
        }
        val big = MAX_DASHBOARD_ENTITIES
        server.dashboardConfig = JSONObject().put("views", JSONArray()
            .put(view("living", "a", big * 3 / 4, "light.lounge_lamp"))
            .put(view("kitchen", "b", big / 2, "sensor.kitchen_temp")))
        val page = readyPage()
        awaitMain("the view's own") { subs().isNotEmpty() }
        assertEquals(1, subs().size)
        val first = ids(subs()[0])
        assertEquals(big * 3 / 4 + 1, first.size)
        assertTrue("light.lounge_lamp" in first && "sensor.kitchen_temp" !in first)
        page.load("$base/wall-test/kitchen")
        awaitMain("the next view's own, in place of the first") { subs().size == 2 && server.commands("unsubscribe_events").any { it.optInt("subscription") == subs()[0].getInt("id") } }
        val second = ids(subs()[1])
        assertEquals(big / 2 + 1, second.size)
        assertTrue("sensor.kitchen_temp" in second && "light.lounge_lamp" !in second)
    }

    @Test
    fun activeViewFirstSubscribeIncludesBadgesVisibilityPopUpsTemplatesSidebarAndGuests() {
        server.dashboardConfig = JSONObject("""{"title": "Rich", "views": [
            {"title": "Living", "path": "living",
             "badges": [{"type": "entity", "entity": "sensor.badge_temp"}],
             "cards": [
                {"type": "tile", "entity": "light.lounge_lamp",
                 "visibility": [{"condition": "state", "entity": "binary_sensor.vis_flag", "state": "on"}]},
                {"type": "vertical-stack", "cards": [
                    {"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#lights"},
                    {"type": "tile", "entity": "light.popup_lamp"}
                ]},
                {"type": "custom:mushroom-template-card", "primary": "{{ states('sensor.tpl_val') }}"}
             ]},
            {"title": "Kitchen", "path": "kitchen",
             "cards": [{"type": "entities", "entities": ["sensor.kitchen_temp"]}]}
        ]}""")
        server.initialEntities = JSONObject(FakeHaServer.ENTITIES_JSON)
            .put("sensor.badge_temp", JSONObject("""{"s":"20","a":{},"lc":1700000000.0,"lu":1700000000.0}"""))
            .put("binary_sensor.vis_flag", JSONObject("""{"s":"on","a":{},"lc":1700000000.0,"lu":1700000000.0}"""))
            .put("light.popup_lamp", JSONObject("""{"s":"off","a":{},"lc":1700000000.0,"lu":1700000000.0}"""))
            .put("sensor.tpl_val", JSONObject("""{"s":"ok","a":{},"lc":1700000000.0,"lu":1700000000.0}"""))
            .put("update.sidebar_fw", JSONObject("""{"s":"off","a":{},"lc":1700000000.0,"lu":1700000000.0}"""))
        // Hold resources so the active view has not finished building yet and deferral stays active.
        server.holdTypes += "lovelace/resources"
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        val vv = vitroView(page)
        vv.sidebar.follow(setOf("update.sidebar_fw"))
        page.load("$base/wall-test/living")
        awaitMain("first view subscribed while build is held") { subs().size == 1 }
        idle()

        assertEquals("only the first subscribe while active view is not yet built", 1, subs().size)
        val first = ids(subs()[0])
        assertEquals(
            setOf(
                "light.lounge_lamp",
                "sensor.badge_temp",
                "binary_sensor.vis_flag",
                "light.popup_lamp",
                "sensor.tpl_val",
                "update.sidebar_fw",
            ),
            first,
        )
        assertFalse("other view's entity is deferred", "sensor.kitchen_temp" in first)

        // IdleBlock / notifications follow entities via followWhile: even an entity in the deferred second subscribe
        // must be subscribed immediately as a guest instead of being skipped as already followed.
        val releaseGuest = vv.session!!.followWhile(setOf("sensor.kitchen_temp"))
        awaitMain("guest subscribes deferred entity immediately") {
            subs().size == 2 && "sensor.kitchen_temp" in ids(subs()[1])
        }
        releaseGuest()
        server.release("lovelace/resources")
    }

    @Test
    fun tappingAnotherViewBeforeUsableAsksImmediatelyWithTappedViewFirst() {
        // Hold snapshots so view 0 stays in holdForStates (not yet built -> second subscribe still deferred).
        server.holdEntitySnapshot = true
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        page.load("$base/wall-test/living")
        awaitMain("view 0 selected and waiting on its first states") {
            subs().size == 1 && vitroView(page).dashboard != null
        }
        assertEquals(setOf("light.lounge_lamp"), ids(subs()[0]))

        // Tap Kitchen before view 0 finishes: Kitchen's entities go out at once, prioritized ahead of Hall.
        server.holdEntitySnapshot = false
        page.load("$base/wall-test/kitchen")
        awaitMain("tapped view and remaining view subscribed immediately") { subs().size == 3 }
        assertEquals(setOf("sensor.kitchen_temp"), ids(subs()[1]))
        assertEquals(setOf("binary_sensor.front_door"), ids(subs()[2]))
        // Active view's original subscription stays intact (additive).
        assertTrue(server.commands("unsubscribe_events").none { u -> u.optInt("subscription") == subs()[0].getInt("id") })
    }

    @Test
    fun hardLimitReleasesSecondSubscribeWhenActiveViewNeverBecomesUsable() {
        // Hold lovelace/resources so the active view never finishes building or calls onMetrics.
        server.holdTypes += "lovelace/resources"
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        page.load("$base/wall-test/living")
        awaitDeferredFirstView(page)
        assertEquals(setOf("light.lounge_lamp"), ids(subs()[0]))

        advance(DashboardEntities.HARD_LIMIT_MS - 200L)
        assertEquals("still deferred before hard limit", 1, subs().size)

        advance(300L)
        awaitMain("second subscribe released by hard limit") { subs().size == 2 }
        assertEquals(setOf("sensor.kitchen_temp", "binary_sensor.front_door"), ids(subs()[1]))

        // Resources now arrive AFTER the 5 s hard limit: onViewSelected must NOT re-defer, unsubscribe, or send a 3rd subscribe.
        server.release("lovelace/resources")
        awaitMain("active view builds once resources arrive") { vitroView(page).currentViewBuilt }
        settleOtherViews()
        idle()
        assertEquals("no third subscribe after resources arrive", 2, subs().size)
        assertTrue(
            "no entity subscription unsubscribed when resources arrive late",
            server.commands("unsubscribe_events").none { u -> subs().any { it.getInt("id") == u.optInt("subscription") } },
        )
        awaitMain("awaiting cleared once snapshots are in") { !vitroView(page).scheduler.awaitingOtherViewsStates }
    }

    @Test
    fun historyOpenedDuringDeferralReleasesRestAndWatchRuntimeUsesClientScope() {
        // Hold resources so the dashboard stays deferred while History is opened.
        server.holdTypes += "lovelace/resources"
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        page.load("$base/wall-test/living")
        awaitDeferredFirstView(page)

        // Opening History (leaveNativeDashboard -> openNativePanel) while deferred must release the rest immediately so
        // entity friendly names, units, and device classes are present in the store.
        page.load("$base/history")
        awaitMain("leaving for History releases deferred dashboard entities") { subs().size == 2 }
        assertEquals(setOf("sensor.kitchen_temp", "binary_sensor.front_door"), ids(subs()[1]))
        awaitMain("other views' entity states available to History") {
            store(page)["sensor.kitchen_temp"]?.unit == "°C" && store(page)["binary_sensor.front_door"] != null
        }

        // Also verify watchRuntime checks what the client really covers (not dashboardEntities): on a fresh deferred
        // dashboard, watchRuntime for an entity in another view must still subscribe it immediately.
        page.close()
        host.portMessages.clear()
        val page2 = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        page2.load("$base/wall-test/living")
        // Wait for showConfig (which clears runtimeEntities on a new dashboard) and deferral before watching at runtime.
        awaitMain("page2 deferred") {
            subs().size == 3 &&
                vitroView(page2).dashboard != null &&
                vitroView(page2).scheduler.awaitingOtherViewsStates
        }
        val before = subs().size
        val watch = page2.javaClass.getDeclaredMethod("watchRuntimeEntity", String::class.java).apply { isAccessible = true }
        watch.invoke(page2, "sensor.kitchen_temp")
        advance(RUNTIME_RESUBSCRIBE_MS + 50L)
        awaitMain("watchRuntime subscribes unrequested dashboard entity") {
            subs().size == before + 1 && "sensor.kitchen_temp" in ids(subs().last())
        }
        server.release("lovelace/resources")
    }

    @Test
    fun returnAfterHaEditNeverShrinksLiveSubscriptionsAndKeepsRestSubscribed() {
        val page = readyPage()
        settleOtherViews()
        awaitMain("both parts live") { subs().size == 2 && union.all { store(page)[it] != null } }

        // Simulate returning from HA's editor: readAgain clears displayedDashboard so anotherDashboard is true on reload.
        val readAgain = page.javaClass.getDeclaredMethod("readAgain", String::class.java).apply { isAccessible = true }
        readAgain.invoke(page, "wall-test")
        val edited = JSONObject(dashboard)
        edited.getJSONArray("views").getJSONObject(1).getJSONArray("cards")
            .put(JSONObject("""{"type": "entities", "entities": ["sensor.unreferenced_power"]}"""))
        server.dashboardConfig = edited
        page.load("$base/wall-test/living")
        awaitMain("only the newly added entity is subscribed") { subs().size == 3 }
        assertEquals(setOf("sensor.unreferenced_power"), ids(subs()[2]))
        assertTrue(
            "live subscriptions must never be unsubscribed/shrunk after an edit",
            server.commands("unsubscribe_events").none { u -> subs().any { it.getInt("id") == u.optInt("subscription") } },
        )

        // Switching to another dashboard that shares other-view entities also never shrinks the live set.
        server.dashboardConfigs = mapOf("second-dash" to JSONObject("""{"title": "Second", "views": [
            {"title": "First", "path": "first", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]},
            {"title": "Shared", "path": "shared", "cards": [{"type": "entities", "entities": ["sensor.kitchen_temp", "binary_sensor.front_door"]}]}
        ]}"""))
        page.load("$base/second-dash/first")
        awaitMain("second dashboard built") { vitroView(page).dashboard?.title == "Second" }
        settleOtherViews()
        idle()
        assertEquals("no new subscribe needed for shared entities", 3, subs().size)
        assertTrue(
            "no unsubscribe on dashboard switch with shared entities",
            server.commands("unsubscribe_events").none { u -> subs().any { it.getInt("id") == u.optInt("subscription") } },
        )
    }

    @Test
    fun januaryRefusalReleasesTheFirstBuildWithoutClaimingAnEntityIsMissing() {
        server.haVersion = "2027.1.0"
        server.refuseEntityIds = setOf("light.lounge_lamp")
        val page = readyPage()
        val states = store(page)
        // Showing the view can reselect its refused subscription. The socket reader owns that
        // reply, so a built tree alone is not a barrier for the current subscription's answer.
        awaitMain("the view builds and the refusal lands without advancing the one-second timeout") {
            0 in vitroView(page).viewCache && states.isFailed("light.lounge_lamp")
        }
        assertFalse(states.isMissing("light.lounge_lamp"))
        assertFalse(states.isAnswered("light.lounge_lamp"))
        assertFalse(states.answeredAll)
    }

    @Test
    fun refusedSecondSubscribeEndsAwaitingAndStaleStatesDoNotClearItEarly() {
        // 1. Refused second subscribe must clear awaitingOtherViewsStates and invoke the ready hook.
        server.refuseEntityIds += "sensor.kitchen_temp"
        server.holdTypes += "lovelace/resources"
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        val vv = vitroView(page)
        var readySignals = 0
        vv.scheduler.onOtherViewsStatesReady = { readySignals++ }
        page.load("$base/wall-test/living")
        awaitDeferredFirstView(page)
        server.release("lovelace/resources")
        awaitMain("second subscribe attempted and refused") { subs().size == 2 }
        awaitMain("refusal ends waiting and notifies") { !vv.scheduler.awaitingOtherViewsStates && readySignals == 1 }

        // 2. Old states left in EntityStore from before a reconnect must NOT clear awaitingOtherViewsStates before the
        //    new connection's second snapshot actually lands.
        page.close()
        host.portMessages.clear()
        server.refuseEntityIds = emptySet()
        val page2 = readyPage()
        val vv2 = vitroView(page2)
        settleOtherViews()
        awaitMain("initial states loaded into store") { union.all { store(page2)[it] != null } }
        awaitMain("initial awaiting cleared") { !vv2.scheduler.awaitingOtherViewsStates }

        // Drop and reconnect with snapshots held: store still has old states, yet awaiting must stay true until the
        // new connection's snapshot actually arrives.
        server.holdEntitySnapshot = true
        var readyAfterReconnect = 0
        vv2.scheduler.onOtherViewsStatesReady = { readyAfterReconnect++ }
        val socketsBefore = server.sockets.size
        server.dropConnection()
        awaitMain("reconnected subscriptions sent") {
            server.sockets.size > socketsBefore &&
                server.sockets.last().received.count { it.optString("type") == "subscribe_entities" } == 2
        }
        // Trigger a view selection check: old states in store must not clear awaiting prematurely.
        page2.load("$base/wall-test/kitchen")
        idle()
        assertTrue("stale states in store must not count as answered for the new connection", vv2.scheduler.awaitingOtherViewsStates)
        assertEquals(0, readyAfterReconnect)

        // Deliver both snapshots on the new connection -> now awaiting clears (posted on main).
        val newSubs = server.sockets.last().received.filter { it.optString("type") == "subscribe_entities" }
        val entities = JSONObject(FakeHaServer.ENTITIES_JSON)
        for (sub in newSubs) {
            val wanted = ids(sub)
            val a = JSONObject()
            for (k in wanted) if (entities.has(k)) a.put(k, entities.get(k))
            server.pushEvent(sub.getInt("id"), JSONObject().put("a", a))
        }
        awaitMain("new connection snapshots clear awaiting") { !vv2.scheduler.awaitingOtherViewsStates && readyAfterReconnect == 1 }
    }

    @Test
    fun hardLimitStartsAtAuthenticationNotBeforeConnect() {
        val warmToken = WarmStartTest.jwt("warm-sub-test")
        server.acceptedTokens = setOf(FakeHaServer.TOKEN, warmToken)
        // Seed WarmDashboardCache so cached config loads from disk before authentication.
        val warmEngine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(warmToken)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engines += it }
        val seed = warmEngine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        seed.load("$base/wall-test/living")
        awaitMain("seed ready") { host.messages("ready").isNotEmpty() }
        settleOtherViews()
        awaitMain("seed cache saved") { subs().size == 2 }
        seed.close()
        Thread.sleep(200)
        host.portMessages.clear()
        server.received.clear()

        // Start a second page whose socket delays `auth` until released (simulating a slow connect where WarmStart
        // loads the cached config from disk before authentication), and hold auth/current_user after connect so
        // accessKnown() never delivers the view and only the post-auth hard limit can release the rest.
        server.holdCurrentUser = true
        val authGate = java.util.concurrent.CountDownLatch(1)
        val slowSocket: (String) -> dev.glassworks.auth.HaSocket = { url ->
            val inner = server.connect(url)
            object : dev.glassworks.auth.HaSocket by inner {
                override fun send(text: String) {
                    if (JSONObject(text).optString("type") == "auth") {
                        authGate.await(15, java.util.concurrent.TimeUnit.SECONDS)
                    }
                    inner.send(text)
                }
            }
        }
        val slowEngine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(warmToken)) },
            socketFactory = slowSocket,
            testDashboard = { null },
        ).also { engines += it }
        val page = slowEngine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        page.load("$base/wall-test/living")
        // Wait for WarmStart's disk load to call followFirstView + armEarlyDeferral, then advance past HARD_LIMIT_MS BEFORE auth!
        val client = page.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(page) as HaDashboardClient
        awaitMain("cached config deferred other views before auth") {
            client.coversEntity("light.lounge_lamp") && vitroView(page).scheduler.awaitingOtherViewsStates
        }
        advance(DashboardEntities.HARD_LIMIT_MS + 1_000L)
        assertFalse("hard limit must NOT release other views before authentication", client.coversEntity("sensor.kitchen_temp"))
        assertTrue("offline: nothing sent yet", subs().isEmpty())

        // Now complete auth: the 5 s hard limit starts at auth, so ONLY the active view subscribes at auth!
        authGate.countDown()
        awaitDeferredFirstView(page)
        assertEquals(setOf("light.lounge_lamp"), ids(subs()[0]))

        advance(DashboardEntities.HARD_LIMIT_MS - 300L)
        assertEquals("hard limit has not elapsed yet since auth", 1, subs().size)

        advance(400L)
        awaitMain("hard limit fires 5 s after authentication") { subs().size == 2 }
        assertEquals(setOf("sensor.kitchen_temp", "binary_sensor.front_door"), ids(subs()[1]))
        server.holdCurrentUser = false
    }

    @Test
    fun reconnectWhileDeferredDoesNotLoseOrDoubleSubscriptions() {
        server.holdTypes += "lovelace/resources"
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        val vv = vitroView(page)
        page.load("$base/wall-test/living")
        awaitDeferredFirstView(page)
        assertEquals(setOf("light.lounge_lamp"), ids(subs()[0]))

        // Drop and reconnect while still deferred: reconnect re-subscribes ONLY the active view's entities (no double).
        val socketsBefore = server.sockets.size
        server.dropConnection()
        awaitMain("reconnected with active view subscription") {
            server.sockets.size > socketsBefore &&
                server.sockets.last().received.any { it.optString("type") == "subscribe_entities" }
        }
        val onSecondSocket = server.sockets.last().received.filter { it.optString("type") == "subscribe_entities" }
        assertEquals("reconnect while deferred sends only the active view's subscribe", 1, onSecondSocket.size)
        assertEquals(setOf("light.lounge_lamp"), ids(onSecondSocket[0]))

        // Release resources so view 0 builds & draws: the second subscribe goes out once on the new connection.
        server.release("lovelace/resources")
        awaitMain("second subscribe on new connection") {
            server.sockets.last().received.count { it.optString("type") == "subscribe_entities" } == 2
        }
        val afterSettle = server.sockets.last().received.filter { it.optString("type") == "subscribe_entities" }
        assertEquals(setOf("sensor.kitchen_temp", "binary_sensor.front_door"), ids(afterSettle[1]))
        awaitMain("awaiting cleared after second snapshot") { !vv.scheduler.awaitingOtherViewsStates }
    }

    @Test
    fun offlineDisconnectDuringDeferralDeliversFullScopeOnReconnectAfterRelease() {
        server.holdTypes += "lovelace/resources"
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        page.load("$base/wall-test/living")
        awaitDeferredFirstView(page)
        val client = page.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(page) as HaDashboardClient

        // Go offline while deferred, let hard limit release the rest into the client's scope, then come back online.
        server.refuseConnections = true
        server.dropConnection()
        awaitMain("client observed disconnect") { client.connection == null }
        assertFalse(client.coversEntity("sensor.kitchen_temp"))
        advance(DashboardEntities.HARD_LIMIT_MS + 100L)
        assertTrue("hard limit expanded scope offline", client.coversEntity("sensor.kitchen_temp"))
        assertTrue(client.coversEntity("binary_sensor.front_door"))
        assertEquals("nothing sent while offline", 1, subs().size)

        server.refuseConnections = false
        client.networkAvailable()
        awaitMain("reconnected with active view first and other views second") {
            server.sockets.size >= 2 &&
                server.sockets.last().received.count { it.optString("type") == "subscribe_entities" } == 2
        }
        val onNew = server.sockets.last().received.filter { it.optString("type") == "subscribe_entities" }
        assertEquals(setOf("light.lounge_lamp"), ids(onNew[0]))
        assertEquals(setOf("sensor.kitchen_temp", "binary_sensor.front_door"), ids(onNew[1]))
        server.release("lovelace/resources")
    }

    @Test
    fun awaitingOtherViewsStatesWaitsForSecondSnapshotBeforeSignallingReady() {
        server.holdTypes += "lovelace/resources"
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        val vv = vitroView(page)
        var readySignals = 0
        vv.scheduler.onOtherViewsStatesReady = { readySignals++ }
        page.load("$base/wall-test/living")
        awaitMain("first view state in store") { subs().size == 1 && store(page)["light.lounge_lamp"] != null }
        assertTrue(vv.scheduler.awaitingOtherViewsStates)

        // Hold the second subscribe's snapshot: even after view 0 builds and sends the second subscribe, idle prep must wait.
        server.holdEntitySnapshot = true
        server.release("lovelace/resources")
        awaitMain("second subscribe sent") { subs().size == 2 }
        idle()
        assertTrue("still awaiting until second snapshot lands", vv.scheduler.awaitingOtherViewsStates)
        assertEquals(0, readySignals)

        // Deliver the second snapshot: now awaitingOtherViewsStates clears and signals ready once.
        val secondId = subs()[1].getInt("id")
        val snap = JSONObject().put("a", JSONObject()
            .put("sensor.kitchen_temp", JSONObject(FakeHaServer.ENTITIES_JSON).getJSONObject("sensor.kitchen_temp"))
            .put("binary_sensor.front_door", JSONObject(FakeHaServer.ENTITIES_JSON).getJSONObject("binary_sensor.front_door")))
        server.pushEvent(secondId, snap)
        awaitMain("second snapshot clears gate") { !vv.scheduler.awaitingOtherViewsStates && readySignals == 1 }
    }

    @Test
    fun runtimeReadSurvivesDashboardEditAndReconnect() {
        fun snapshot(state: String) = JSONObject(FakeHaServer.ENTITIES_JSON)
            .put("zone.work", JSONObject("""{"s":"$state","a":{"friendly_name":"Work"},"lc":1700000000.0,"lu":1700000000.0}"""))
        server.initialEntities = snapshot("0")
        val page = readyPage()
        settleOtherViews()
        awaitMain("both parts live") { subs().size == 2 && union.all { store(page)[it] != null } }

        // A card (e.g. person tile or island) looks up zone.work at runtime.
        val watch = page.javaClass.getDeclaredMethod("watchRuntimeEntity", String::class.java).apply { isAccessible = true }
        watch.invoke(page, "zone.work")
        advance(RUNTIME_RESUBSCRIBE_MS + 50L)
        awaitMain("zone.work subscribed") { subs().size == 3 && "zone.work" in ids(subs()[2]) && store(page)["zone.work"]?.state == "0" }

        // Edit the dashboard (clears runtimeEntities while additive followPage keeps zone.work live on this socket).
        val edited = JSONObject(dashboard)
        edited.getJSONArray("views").getJSONObject(1).getJSONArray("cards")
            .put(JSONObject("""{"type": "entities", "entities": ["sensor.unreferenced_power"]}"""))
        server.dashboardConfig = edited
        server.pushEvent(server.eventSubscriptionId("lovelace_updated")!!, JSONObject().put("event_type", "lovelace_updated"))
        awaitMain("edited dashboard subscribed new entity") { subs().size == 4 }

        // Rebuilt card asks for zone.work once again: must still be recorded in runtimeEntities even though live socket covers it.
        watch.invoke(page, "zone.work")
        advance(RUNTIME_RESUBSCRIBE_MS + 50L)
        idle()

        // The fake records a subscribe before sending its snapshot. Give the new snapshot a distinct
        // value so the cached 0 cannot satisfy the wait and the snapshot cannot overwrite the delta.
        server.initialEntities = snapshot("1")
        val socketsBefore = server.sockets.size
        server.dropConnection()
        awaitMain("reconnected subscriptions include zone.work") {
            server.sockets.size > socketsBefore &&
                server.sockets.last().received.any { it.optString("type") == "subscribe_entities" && "zone.work" in ids(it) }
        }
        awaitMain("reconnected zone.work snapshot") { store(page)["zone.work"]?.state == "1" }
        val zoneSub = server.sockets.last().received.first { it.optString("type") == "subscribe_entities" && "zone.work" in ids(it) }
        server.pushEvent(zoneSub.getInt("id"), JSONObject().put("c", JSONObject().put("zone.work", JSONObject().put("+", JSONObject().put("s", "2")))))
        awaitMain("zone.work state updates after edit + reconnect") { store(page)["zone.work"]?.state == "2" }
    }

    @Test
    fun leavingForHistoryBetweenSecondSubscribeAndSnapshotNotifiesReadyAndFlushesRuntimeRead() {
        server.initialEntities = JSONObject(FakeHaServer.ENTITIES_JSON)
            .put("zone.work", JSONObject("""{"s":"0","a":{"friendly_name":"Work"},"lc":1700000000.0,"lu":1700000000.0}"""))
        server.holdTypes += "lovelace/resources"
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        val vv = vitroView(page)
        var readySignals = 0
        vv.scheduler.onOtherViewsStatesReady = { readySignals++ }
        page.load("$base/wall-test/living")
        awaitMain("first view snapshot in") { subs().size == 1 && store(page)["light.lounge_lamp"] != null }

        // Hold the second snapshot and let view 0 build so the second subscribe goes out (in flight, not yet answered).
        server.holdEntitySnapshot = true
        server.release("lovelace/resources")
        awaitMain("second subscribe sent while snapshot is held") { subs().size == 2 }
        assertTrue(vv.scheduler.awaitingOtherViewsStates)

        // Queue a runtime read (still inside its 150 ms debounce window) and immediately leave for History.
        val watch = page.javaClass.getDeclaredMethod("watchRuntimeEntity", String::class.java).apply { isAccessible = true }
        watch.invoke(page, "zone.work")
        page.load("$base/history")
        awaitMain("pending runtime read flushed on leave instead of dropped") {
            subs().any { "zone.work" in ids(it) }
        }
        assertTrue("still awaiting while second snapshot is in flight", vv.scheduler.awaitingOtherViewsStates)
        assertEquals(0, readySignals)

        // Deliver the held snapshots -> awaitingOtherViewsStates clears AND notifies the ready hook.
        val entities = JSONObject(FakeHaServer.ENTITIES_JSON)
            .put("zone.work", JSONObject("""{"s":"0","a":{"friendly_name":"Work"},"lc":1700000000.0,"lu":1700000000.0}"""))
        for (sub in subs().drop(1)) {
            val a = JSONObject()
            for (k in ids(sub)) if (entities.has(k)) a.put(k, entities.get(k))
            server.pushEvent(sub.getInt("id"), JSONObject().put("a", a))
        }
        awaitMain("ready hook fires after snapshots land while on History") {
            !vv.scheduler.awaitingOtherViewsStates && readySignals == 1
        }
    }

    @Test
    fun sidebarChangeDuringHoldBeforeAndAfterViewSelectedKeepsActiveViewAndDeferral() {
        server.initialEntities = JSONObject(FakeHaServer.ENTITIES_JSON)
            .put("update.sidebar_fw", JSONObject("""{"s":"off","a":{},"lc":1700000000.0,"lu":1700000000.0}"""))
            .put("update.sidebar_fw2", JSONObject("""{"s":"off","a":{},"lc":1700000000.0,"lu":1700000000.0}"""))
        server.holdTypes += "lovelace/resources"
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        val vv = vitroView(page)
        page.load("$base/wall-test/living")
        awaitMain("showConfig ran with resources held before onViewSelected") {
            subs().size == 1 && vv.dashboard != null
        }

        // Sidebar changes BEFORE onViewSelected (dashboardEntitiesFor == null): must add sidebar id additively
        // without unsubscribing the active view's light.lounge_lamp or releasing other views.
        vv.sidebar.follow(setOf("update.sidebar_fw"))
        awaitMain("sidebar entity added additively") { subs().size == 2 && "update.sidebar_fw" in ids(subs()[1]) }
        assertTrue(
            "active view subscription must not be unsubscribed",
            server.commands("unsubscribe_events").none { u -> u.optInt("subscription") == subs()[0].getInt("id") },
        )
        assertTrue("other views stay deferred", subs().none { "sensor.kitchen_temp" in ids(it) })

        // Part 2: sidebar change AFTER onViewSelected (while view 0 is still held waiting on its first states).
        page.close()
        host.portMessages.clear()
        server.received.clear()
        server.holdTypes.remove("lovelace/resources")
        server.holdEntitySnapshot = true
        val page2 = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        val vv2 = vitroView(page2)
        page2.load("$base/wall-test/living")
        awaitMain("onViewSelected ran while view 0 waits for its states") {
            subs().size == 1 && vv2.dashboard != null && vv2.currentViewIndex == 0
        }
        vv2.sidebar.follow(setOf("update.sidebar_fw2"))
        awaitMain("sidebar change after onViewSelected includes active view and new sidebar entity") {
            subs().any { "update.sidebar_fw2" in ids(it) && "light.lounge_lamp" in ids(it) }
        }
        assertTrue("other views still deferred after sidebar change", subs().none { "sensor.kitchen_temp" in ids(it) })
        server.holdEntitySnapshot = false
    }

    @Test
    fun leavingAndHardLimitAfterViewSelectedReleaseDeferredRest() {
        // 1. Leaving for History AFTER onViewSelected ran (view 0 waiting in holdForStates).
        server.holdEntitySnapshot = true
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        page.load("$base/wall-test/living")
        awaitMain("view 0 selected and deferred") { subs().size == 1 && vitroView(page).dashboard != null }
        page.load("$base/history")
        awaitMain("leaving after onViewSelected releases rest") { subs().size == 2 }
        assertEquals(setOf("sensor.kitchen_temp", "binary_sensor.front_door"), ids(subs()[1]))

        // 2. 5 s hard limit AFTER onViewSelected ran (hold view 0 in holdForStates past HARD_LIMIT_MS).
        page.close()
        host.portMessages.clear()
        server.received.clear()
        val page2 = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        vitroView(page2).holdFirstBuildForStatesMs = DashboardEntities.HARD_LIMIT_MS + 2_000L
        page2.load("$base/wall-test/living")
        // This case deliberately holds the first snapshot. View selection itself arms the timer.
        awaitMain("page2 view 0 selected and deferred") {
            subs().size == 1 && vitroView(page2).dashboard != null && vitroView(page2).scheduler.awaitingOtherViewsStates
        }
        advance(DashboardEntities.HARD_LIMIT_MS + 100L)
        awaitMain("hard limit releases rest after onViewSelected") { subs().size == 2 }
        assertEquals(setOf("sensor.kitchen_temp", "binary_sensor.front_door"), ids(subs()[1]))
        server.holdEntitySnapshot = false
    }

    @Test
    fun unchangedConfigDuringHoldStillReleasesRestOnceViewBuilds() {
        server.holdEntitySnapshot = true
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        page.load("$base/wall-test/living")
        awaitMain("view 0 selected and held for states") { subs().size == 1 && vitroView(page).dashboard != null }

        // Same config arrives via lovelace_updated while deferred (hits config.source == shown.source early return).
        val configsBefore = server.commands("lovelace/config").size
        server.pushEvent(server.eventSubscriptionId("lovelace_updated")!!, JSONObject().put("event_type", "lovelace_updated"))
        awaitMain("unchanged config re-fetched") { server.commands("lovelace/config").size > configsBefore }
        idle()
        assertEquals("still deferred while view 0 is unbuilt", 1, subs().size)

        // Keep automatic snapshots held. Only this snapshot should release the deferred rest.
        val firstSnap = JSONObject().put("a", JSONObject()
            .put("light.lounge_lamp", JSONObject(FakeHaServer.ENTITIES_JSON).getJSONObject("light.lounge_lamp")))
        server.pushEvent(subs()[0].getInt("id"), firstSnap)
        awaitMain("rest released after view 0 builds") { subs().size == 2 }
        assertEquals(setOf("sensor.kitchen_temp", "binary_sensor.front_door"), ids(subs()[1]))
    }

    @Test
    fun signOutAndHomeSwitchDuringHoldCancelSilently() {
        // 1. Sign-out during deferral cancels silently without firing the ready hook or sending a 2nd subscribe.
        server.holdTypes += "lovelace/resources"
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        val vv = vitroView(page)
        var readySignals = 0
        vv.scheduler.onOtherViewsStatesReady = { readySignals++ }
        page.load("$base/wall-test/living")
        awaitDeferredFirstView(page)

        page.onSignedOut()
        advance(DashboardEntities.HARD_LIMIT_MS + 500L)
        idle()
        assertEquals("no second subscribe after sign-out", 1, subs().size)
        assertFalse("awaiting cleared silently on sign-out", vv.scheduler.awaitingOtherViewsStates)
        assertEquals("ready hook must not fire on sign-out", 0, readySignals)

        // 2. Home switch during deferral cancels old home's timers and starts a clean deferral on the new home.
        page.close()
        host.portMessages.clear()
        server.received.clear()
        var activeSettings = settings
        val switchEngine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { activeSettings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engines += it }
        val page2 = switchEngine.open(activity, host, Color.BLACK).also { opened += it; idle() }
        page2.load("$base/wall-test/living")
        awaitDeferredFirstView(page2)
        val socketsBefore = server.sockets.size
        activeSettings = settings.copy(dashboard = "http://192.0.2.20:8123/wall-test/living")
        page2.load("http://192.0.2.20:8123/wall-test/living")
        awaitMain("connected to home 2 with only active view subscribed") {
            server.sockets.size > socketsBefore &&
                server.sockets.last().received.count { it.optString("type") == "subscribe_entities" } == 1
        }
        assertEquals(setOf("light.lounge_lamp"), ids(server.sockets.last().received.first { it.optString("type") == "subscribe_entities" }))
        server.release("lovelace/resources")
        awaitMain("home 2 releases rest after view 0 builds") {
            server.sockets.last().received.count { it.optString("type") == "subscribe_entities" } == 2
        }
    }

    @Test
    fun switchingBetweenDisjointDashboardsDefersNewDashboardsOtherViews() {
        server.initialEntities = JSONObject(FakeHaServer.ENTITIES_JSON)
            .put("switch.garage_door", JSONObject("""{"s":"off","a":{},"lc":1700000000.0,"lu":1700000000.0}"""))
            .put("sensor.garage_temp", JSONObject("""{"s":"15","a":{},"lc":1700000000.0,"lu":1700000000.0}"""))
        server.dashboardConfigs = mapOf(
            "disjoint-dash" to JSONObject("""{"title": "Disjoint", "views": [
                {"title": "Garage", "path": "garage", "cards": [{"type": "tile", "entity": "switch.garage_door"}]},
                {"title": "Attic", "path": "attic", "cards": [{"type": "entities", "entities": ["sensor.garage_temp"]}]}
            ]}"""),
        )
        val page = readyPage()
        settleOtherViews()
        awaitMain("first dashboard settled") { subs().size == 2 && union.all { store(page)[it] != null } }

        // Hold snapshots while switching to a completely disjoint dashboard: only its active view goes out first.
        server.holdEntitySnapshot = true
        page.load("$base/disjoint-dash/garage")
        awaitMain("disjoint dashboard subscribes active view first") {
            subs().size == 3 && "switch.garage_door" in ids(subs()[2])
        }
        assertFalse("disjoint dashboard's second view is deferred", "sensor.garage_temp" in ids(subs()[2]))

        // Keep automatic snapshots held until this snapshot releases the second view's entity.
        val firstSnap = JSONObject().put("a", JSONObject()
            .put("switch.garage_door", JSONObject("""{"s":"off","a":{},"lc":1700000000.0,"lu":1700000000.0}""")))
        server.pushEvent(subs()[2].getInt("id"), firstSnap)
        awaitMain("disjoint dashboard releases other views once active view builds") {
            subs().size == 4 && "sensor.garage_temp" in ids(subs()[3])
        }
    }

    @Test
    fun subscribeSelectedKeepsSelectedRefsWhenDashboardEntitiesForIsNull() {
        server.initialEntities = JSONObject(FakeHaServer.ENTITIES_JSON)
            .put("sensor.solo_only", JSONObject("""{"s":"42","a":{},"lc":1700000000.0,"lu":1700000000.0}"""))
        val page = readyPage()
        settleOtherViews()
        awaitMain("settled") { subs().size == 2 }
        val client = page.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(page) as HaDashboardClient
        val entities = DashboardEntities(
            main = android.os.Handler(Looper.getMainLooper()),
            client = { client },
            disposed = { false },
            sidebarEntities = { emptySet() },
            isAttached = { false },
            postOnAnimation = {},
            setAwaitingOtherViews = { _, _ -> },
        )
        val parsed = dev.glassworks.engine.vitro.model.LovelaceParser.parseDashboard(JSONObject(dashboard))
        entities.armEarlyDeferral(
            forClient = client,
            config = parsed,
            viewIndex = 0,
            all = setOf("light.lounge_lamp", "sensor.not_live_yet"),
            first = setOf("light.lounge_lamp"),
        )
        idle()

        val soloView = dev.glassworks.engine.vitro.model.LovelaceParser.parseView(
            0,
            JSONObject("""{"title": "Solo", "path": "solo", "cards": [{"type": "tile", "entity": "sensor.solo_only"}]}"""),
        )
        val before = subs().size
        // dashboard is null -> dashboardEntitiesFor stays null while selectedRefs is non-empty.
        entities.onViewSelected(soloView, dashboard = null, walkedViews = emptySet())
        awaitMain("subscribeSelected sends updated subscription") { subs().size > before }
        assertEquals(
            "non-empty selectedRefs must win over deferredFallbackFirst when dashboardEntitiesFor is null",
            setOf("sensor.solo_only"),
            ids(subs().last()),
        )
    }
}
