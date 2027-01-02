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
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.cards.HomeSummaryCardView
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.shelf
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Review round 1 regressions for generated-panel shelving (MUST 1, S1, MUST 2, S2, scrolled-out energy nit). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp-mdpi")
class DashboardShelfStrategyReviewTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    // 2026-10-15T08:05:00Z
    private val morningMs = 1_792_051_500_000L
    private val host = RecordingHost()
    private val fallback = RecordingEngine()
    private val server = FakeHaServer()
    private lateinit var engine: VitroEngine
    private lateinit var page: Page
    private lateinit var vv: VitroView
    private var ready = 0
    private var nowMs = morningMs

    @Before
    fun setUp() {
        nowMs = morningMs
        VitroClock.freeze(nowMs)
        HaText.reset()
        HaText.install("en", STRINGS)
        server.haConfig = JSONObject(
            """{"location_name":"Maple House","time_zone":"UTC","currency":"USD","version":"2026.12.0",
                "state":"RUNNING","recovery_mode":false,
                "components":["energy","logbook","usage_prediction"],
                "unit_system":{"temperature":"°C","length":"km"}}""",
        )
        server.otherPanels = mapOf(
            "home" to "home",
            "light" to "light",
            "climate" to "climate",
            "security" to "security",
            "maintenance" to "maintenance",
            "energy" to "energy",
        )
        server.dashboards = JSONArray("""[{"url_path":"dash-a","title":"A"}]""")
        server.dashboardConfigs = mapOf(
            "dash-a" to JSONObject("""{"views":[{"title":"Main","path":"main","cards":[{"type":"tile","entity":"light.a"}]}]}"""),
        )
        server.areaRegistry = JSONArray(
            """[{"area_id":"lounge","name":"Lounge","floor_id":"ground","temperature_entity_id":"sensor.lounge_temp"}]""",
        )
        server.floorRegistry = JSONArray("""[{"floor_id":"ground","name":"Ground Floor","level":0}]""")
        server.deviceRegistry = JSONArray("""[{"id":"dev_lounge","name":"Lounge Hub","area_id":"lounge"}]""")
        server.entityRegistryDisplay = JSONObject(
            """{"entities":[
                {"ei":"light.a","ai":"lounge","di":"dev_lounge","lb":[]},
                {"ei":"light.b","ai":"lounge","di":"dev_lounge","lb":[]},
                {"ei":"climate.lounge","ai":"lounge","di":"dev_lounge","lb":[]},
                {"ei":"sensor.lounge_temp","ai":"lounge","di":"dev_lounge","lb":[]}
            ]}""",
        )
        server.initialEntities = JSONObject()
            .put("light.a", entity("off", mapOf("friendly_name" to "Lounge Lamp", "supported_color_modes" to JSONArray().put("brightness"))))
            .put("light.b", entity("off", mapOf("friendly_name" to "Desk Lamp")))
            .put("climate.lounge", entity("heat", mapOf("friendly_name" to "Thermostat", "supported_features" to 1)))
            .put("sensor.lounge_temp", entity("21.0", mapOf("friendly_name" to "Temp", "device_class" to "temperature", "unit_of_measurement" to "°C")))
            .put("media_player.lounge", entity("idle", mapOf("friendly_name" to "Lounge Speaker", "supported_features" to 152463)))
            .put("sensor.grid", entity("10.0", mapOf("friendly_name" to "Grid", "unit_of_measurement" to "kWh")))
            .put("zone.home", entity("1", mapOf("friendly_name" to "Home")))
        server.energyPrefs = JSONObject(
            """{"energy_sources":[{"type":"grid","stat_energy_from":"sensor.grid","stat_energy_to":null,"cost_adjustment_day":0}],"device_consumption":[]}""",
        )
        server.systemData["home"] = JSONObject().put("hide_welcome_message", true)
        server.commonControls = listOf("light.a")
        server.currentUser = JSONObject("""{"id":"user-alice","name":"Alice","is_owner":false,"is_admin":true}""")

        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        engine = VitroEngine(
            fallback, { EngineSettings(listOf("192.0.2.10"), 1f, false, "$base/dash-a/main") }, { true },
            { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, server::connect,
        ).apply { warmStart = false }
        page = engine.open(activity, host, Color.BLACK)
        activity.setContentView(page.view)
        idle()
        vv = (page.view as ViewGroup).getChildAt(0) as VitroView
    }

    @After
    fun tearDown() {
        VitroClock.reset()
        HaText.reset()
        runCatching { engine.islandServer.stop() }
        runCatching { client()?.close() }
        runCatching { page.close() }
        server.shutdown()
    }

    private fun entity(state: String, attrs: Map<String, Any> = emptyMap()) = JSONObject()
        .put("s", state)
        .put("a", JSONObject(attrs))
        .put("lc", 1700000000.0)
        .put("lu", 1700000000.0)

    private fun client() = page.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(page) as? HaDashboardClient
    private fun idle(ms: Long = 0L) = shadowOf(Looper.getMainLooper()).run { if (ms > 0) idleFor(Duration.ofMillis(ms)); idle() }
    private fun settle() = repeat(8) { idle(); Thread.sleep(5) }
    private fun await(what: String, cond: () -> Boolean) = awaitCondition(what, tick = { idle() }, cond = cond)

    private fun go(path: String) {
        page.load("$base/$path")
        val n = ++ready
        await("$path is ready") { host.messages("ready").size >= n && vv.currentViewBuilt }
        settle()
    }

    private fun pass(by: Long) {
        val target = nowMs + by
        while (nowMs < target) {
            val step = minOf(1_000L, target - nowMs)
            nowMs += step
            VitroClock.freeze(nowMs)
            idle(step)
        }
        settle()
    }

    private fun allViews(root: View): List<View> =
        listOf(root) + ((root as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { allViews(g.getChildAt(it)) } }.orEmpty())

    private fun pushActiveEvent(eventType: String) {
        val sock = server.sockets.last()
        val unsub = sock.received.filter { it.optString("type") == "unsubscribe_events" }.map { it.optInt("subscription") }.toSet()
        val ids = sock.received
            .filter { it.optString("type") == "subscribe_events" && it.optString("event_type") == eventType }
            .map { it.getInt("id") }
            .filter { it !in unsub }
        assertTrue("expected an active subscription for $eventType", ids.isNotEmpty())
        ids.forEach { server.pushEvent(it, JSONObject().put("event_type", eventType)) }
        settle()
    }

    private fun pushServerEntityAdded(entityId: String, state: String, attrs: Map<String, Any> = emptyMap()) {
        val payload = entity(state, attrs)
        server.initialEntities.put(entityId, payload)
        val sock = server.sockets.last()
        val unsub = sock.received.filter { it.optString("type") == "unsubscribe_events" }.map { it.optInt("subscription") }.toSet()
        val subs = sock.received.filter { it.optString("type") == "subscribe_entities" && it.getInt("id") !in unsub && it.optJSONArray("entity_ids") == null }
        assertTrue("expected active wildcard subscribe_entities", subs.isNotEmpty())
        subs.forEach { server.pushEvent(it.getInt("id"), JSONObject().put("a", JSONObject().put(entityId, payload))) }
        settle()
    }

    private fun pushServerEntityDiff(entityId: String, state: String, attrs: Map<String, Any>) {
        server.initialEntities.put(entityId, entity(state, attrs))
        val sock = server.sockets.last()
        val unsub = sock.received.filter { it.optString("type") == "unsubscribe_events" }.map { it.optInt("subscription") }.toSet()
        val subs = sock.received.filter { it.optString("type") == "subscribe_entities" && it.getInt("id") !in unsub && it.optJSONArray("entity_ids") == null }
        assertTrue("expected active wildcard subscribe_entities", subs.isNotEmpty())
        val diff = JSONObject().put("c", JSONObject().put(entityId, JSONObject().put("+", JSONObject().put("s", state).put("a", JSONObject(attrs)))))
        subs.forEach { server.pushEvent(it.getInt("id"), diff) }
        settle()
    }

    /** MUST 1: Home opened at 08:05 and left at 19:10 must NOT be shelved with a 19:00 stamp. */
    @Test
    fun homeMadeInEarlierHourIsNotShelvedLaterInNewHour() {
        go("home")
        val morningTree = vv.viewCache[0]!!

        // 11 hours 5 minutes pass while Home sits on the wall; nothing regenerated it.
        nowMs = morningMs + (11 * 60 + 5) * 60_000L
        VitroClock.freeze(nowMs)
        server.commonControls = listOf("light.b")

        // Tap Lights at 19:10: stale 08:00 Home must NOT be shelved!
        go("light")
        assertNull("Home made at 08:00 must not be shelved at 19:10", vv.shelf.held)

        // Returning to Home at 19:11 builds fresh with 19:00 suggestions.
        nowMs += 60_000L
        VitroClock.freeze(nowMs)
        go("home")
        assertNotSame("must build fresh for new hour", morningTree, vv.viewCache[0])
    }

    /** MUST 1 (short sequence): Sensor word / config changes while page is open, user leaves before regeneration lands. */
    @Test
    fun panelWhoseWordsChangedBeforeLeavingIsNotShelved() {
        go("climate")
        // Hold get_states so any regeneration cannot finish before we leave.
        server.holdStates = true
        try {
            HaDisplay.applyTranslations(
                JSONObject().put("resources", JSONObject().put("component.sensor.entity_component.temperature.name", "Temperatur")),
                component = true,
                requested = listOf("sensor"),
            )
            go("dash-a/main")
            assertNull("Climate made with old sensor words must not be shelved after words changed", vv.shelf.held)
        } finally {
            server.releaseStates()
        }
    }

    /** S1: A harmless registry event whose regeneration produces the same source adopts the new token so Home can still be shelved. */
    @Test
    fun unchangedRegenerationAdoptsFreshTokenSoPanelCanStillBeShelved() {
        go("home")
        val tree = vv.viewCache[0]!!
        val statesBefore = server.commands("get_states").size

        // Trigger a harmless entity_registry_updated (identical registry contents -> identical generated JSON).
        pushActiveEvent("entity_registry_updated")
        awaitCondition("harmless regeneration completed", timeoutMs = 15_000, tick = { idle(100); Thread.sleep(20) }) {
            server.commands("get_states").size > statesBefore
        }
        settle()

        // Home stays the same tree AND adopts the fresh token, so leaving to dash-a STILL shelves Home!
        assertSame("unchanged regeneration keeps tree", tree, vv.viewCache[0])
        go("dash-a/main")
        assertEquals("Home with adopted fresh token still shelves", "home", vv.shelf.held?.key?.dashboardPath)
        go("home")
        assertSame("Home restores from shelf after harmless registry event", tree, vv.viewCache[0])
    }

    /** MUST 2: A page generated from an old registry list during a pending registry burst must not be shelved. */
    @Test
    fun pageGeneratedDuringPendingRegistryBurstIsNotShelvedFromOldList() {
        go("light")
        server.entityRegistryDisplay = JSONObject(
            """{"entities":[
                {"ei":"light.a","ai":"lounge","di":"dev_lounge","lb":[]},
                {"ei":"light.b","ai":"lounge","di":"dev_lounge","lb":[],"hb":true},
                {"ei":"climate.lounge","ai":"lounge","di":"dev_lounge","lb":[]},
                {"ei":"sensor.lounge_temp","ai":"lounge","di":"dev_lounge","lb":[]}
            ]}""",
        )
        server.holdTypes += "config/entity_registry/list_for_display"
        try {
            pushActiveEvent("entity_registry_updated")
            // Switch to Home within the debounce window while watchRegistries still holds the old list.
            go("home")
            // Leave Home before the refetched entity list lands.
            go("dash-a/main")
            server.release("config/entity_registry/list_for_display")
            awaitCondition("refetch settled", timeoutMs = 15_000, tick = { idle(100); Thread.sleep(20) }) {
                vv.shelf.held == null
            }
            assertNull("Home generated from pre-refetch registry list must not stay on shelf", vv.shelf.held)
        } finally {
            server.release("config/entity_registry/list_for_display")
        }
    }

    /** S2: Entities without a registry entry added/changed via subscribe_entities evict shelved Home in O(1). */
    @Test
    fun unregisteredYamlEntityAddedOrMutatedEvictsShelvedHome() {
        go("home")
        val t1 = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)

        // 1. Brand-new YAML light added with NO entity_registry_updated event.
        pushServerEntityAdded("light.yaml_group", "off", mapOf("friendly_name" to "YAML Group"))
        assertNull("unregistered YAML entity addition evicted shelved Home", vv.shelf.held)
        go("home")
        assertNotSame(t1, vv.viewCache[0])

        // 2. Ordinary state change (off -> on) does NOT evict Home.
        val t2 = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        pushServerEntityDiff("light.a", "on", mapOf("friendly_name" to "Lounge Lamp", "supported_color_modes" to JSONArray().put("brightness")))
        assertEquals("ordinary state change keeps Home shelved", "home", vv.shelf.held?.key?.dashboardPath)

        // 3. Structural attribute change (losing target-temperature feature with no registry event) evicts Home.
        pushServerEntityDiff("climate.lounge", "heat", mapOf("friendly_name" to "Thermostat", "supported_features" to 0))
        assertNull("climate feature change evicted shelved Home", vv.shelf.held)
        go("home")
        assertNotSame(t2, vv.viewCache[0])
    }

    /** Nit: An energy HomeSummaryCardView already paused (scrolled off-screen) when Home is shelved still stops polling. */
    @Test
    fun scrolledOutEnergySummaryCardStillStopsWhenHomeIsShelved() {
        nowMs = morningMs + 14 * 60_000L // 08:19:00Z, 1 min before :20 hourly refresh
        VitroClock.freeze(nowMs)
        go("home")
        val homeTree = vv.viewCache[0]!!
        val summaryField = HomeSummaryCardView::class.java.getDeclaredField("summary").apply { isAccessible = true }
        val allSummaries = allViews(homeTree).filterIsInstance<HomeSummaryCardView>()
        val energyCards = allSummaries.filter { summaryField.get(it) == "energy" }
        assertTrue(
            "Energy summary card present; found=${allSummaries.map { summaryField.get(it) to it.contentDescription }} " +
                "energyPrefsCmds=${server.commands("energy/get_prefs").size} panels=${client()?.panels()?.components} " +
                "src=${vv.dashboard?.source?.take(300)}",
            energyCards.isNotEmpty(),
        )

        val collection = vv.session!!.energyCollection(HomeSummaryCardView.ENERGY_COLLECTION_KEY)
        assertTrue("energy collection active while Home shown", collection.isActive)

        // Simulate the card(s) already being scrolled off-screen (paused = true) BEFORE Home is shelved.
        energyCards.forEach { it.setViewHidden(true) }
        settle()
        val infoBefore = server.commands("energy/info").size

        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        assertTrue("scrolled-out energy summary card stops collection on shelve", !collection.isActive)
        // Advance 90s past 08:20:00Z: zero hourly energy/info fetches may fire while Home is shelved.
        pass(90_000L)
        assertEquals("scrolled-out energy summary card must not fetch while Home is shelved", infoBefore, server.commands("energy/info").size)
    }

    /** Should 1: media_player supported_features changing on play/stop must not block shelving or evict shelved Home. */
    @Test
    fun mediaPlayerSupportedFeaturesChangeDoesNotBlockOrEvictHomeShelf() {
        go("home")
        val homeTree = vv.viewCache[0]!!

        // Speaker starts playing while Home is open, mutating supported_features (no regeneration follows).
        pushServerEntityDiff("media_player.lounge", "playing", mapOf("friendly_name" to "Lounge Speaker", "supported_features" to 152511))
        go("dash-a/main")
        assertEquals("Home still shelves after media_player supported_features changed while open", "home", vv.shelf.held?.key?.dashboardPath)
        go("home")
        assertSame("Home returns from shelf after media_player play while open", homeTree, vv.viewCache[0])

        // Speaker stops while Home is shelved, mutating supported_features back.
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        pushServerEntityDiff("media_player.lounge", "idle", mapOf("friendly_name" to "Lounge Speaker", "supported_features" to 152463))
        assertEquals("Home stays shelved after media_player supported_features changed while shelved", "home", vv.shelf.held?.key?.dashboardPath)
        go("home")
        assertSame("Home returns from shelf after media_player stop while shelved", homeTree, vv.viewCache[0])
    }

    /** Nit 2: A Home room view opened directly follows only its own entities and must still shelve. */
    @Test
    fun directHomeRoomViewStillShelvesWithoutFollowingAllEntities() {
        go("home/areas-lounge")
        val roomTree = vv.viewCache[vv.currentViewIndex]!!
        go("dash-a/main")
        assertEquals("Home room view shelves even without followsAll", "home", vv.shelf.held?.key?.dashboardPath)
        go("home/areas-lounge")
        assertSame("Home room view returns from shelf", roomTree, vv.viewCache[vv.currentViewIndex])
    }

    /** Nit 1: Cold-start config arriving mid-generation is stamped alongside homeRead so the first leave still shelves. */
    @Test
    fun coldStartConfigArrivingMidGenerationStillShelvesHome() {
        val areasBefore = server.commands("config/area_registry/list").size
        val configBefore = server.commands("get_config").size
        server.holdTypes += "get_config"
        server.holdTypes += "config/area_registry/list"
        try {
            page.restart()
            val n = ++ready
            page.load("$base/home")
            // Wait until readHome has started (area_registry/list requested while get_config is still held).
            awaitCondition("readHome started before get_config answered", timeoutMs = 15_000, tick = { idle(); Thread.sleep(10) }) {
                server.commands("config/area_registry/list").size > areasBefore && server.commands("get_config").size > configBefore
            }
            // Config arrives mid-generation, before readHome finishes and writes homeRead.
            server.release("get_config")
            awaitCondition("config applied", timeoutMs = 15_000, tick = { idle(); Thread.sleep(10) }) {
                vv.session?.haConfig?.invoke()?.optString("state") == "RUNNING"
            }
            server.release("config/area_registry/list")
            await("home ready") { host.messages("ready").size >= n && vv.currentViewBuilt }
            settle()
            val homeTree = vv.viewCache[0]!!
            go("dash-a/main")
            assertEquals("cold-start Home shelves on first leave", "home", vv.shelf.held?.key?.dashboardPath)
            go("home")
            assertSame("cold-start Home returns from shelf", homeTree, vv.viewCache[0])
        } finally {
            server.release("get_config")
            server.release("config/area_registry/list")
        }
    }

    private companion object {
        val STRINGS = mapOf(
            "panel.home" to "Home",
            "panel.light" to "Lights",
            "panel.climate" to "Climate",
            "panel.security" to "Security",
            "panel.maintenance" to "Maintenance",
            "panel.energy" to "Energy",
            "ui.panel.lovelace.strategy.home.welcome_user" to "Welcome {user}",
            "ui.panel.lovelace.strategy.home.areas" to "Areas",
            "ui.panel.lovelace.strategy.home.other_areas" to "Other areas",
            "ui.panel.lovelace.strategy.home.devices" to "Devices",
            "ui.panel.lovelace.strategy.home.favorites" to "Favorites",
            "ui.panel.lovelace.strategy.home.summaries" to "Summaries",
            "ui.panel.lovelace.strategy.home.summary_list.alerts" to "Alerts",
            "ui.panel.lovelace.strategy.home.summary_list.media_players" to "Media players",
            "ui.panel.lovelace.strategy.home.summary_list.energy" to "Energy",
            "ui.panel.lovelace.strategy.home.summary_list.persons" to "Persons",
            "ui.panel.lovelace.strategy.home.summary_list.weather" to "Weather",
            "ui.panel.lovelace.strategy.light.on" to "On",
            "ui.panel.lovelace.strategy.light.off" to "Off",
            "ui.panel.lovelace.strategy.light.turn_on_area" to "Turn on {area}",
            "ui.panel.lovelace.strategy.light.turn_off_area" to "Turn off {area}",
            "ui.panel.lovelace.strategy.light.lights" to "Lights",
            "ui.panel.lovelace.strategy.light.other_lights" to "Other lights",
            "ui.panel.lovelace.strategy.climate.devices" to "Devices",
            "ui.panel.lovelace.strategy.climate.other_devices" to "Other devices",
            "ui.card.home-summary.count_lights_on" to "{count} on",
            "ui.card.home-summary.all_lights_off" to "All off",
            "ui.card.home-summary.count_locks_unlocked" to "{count} lock unlocked",
            "ui.card.home-summary.all_secure" to "All secure",
            "ui.card.home-summary.all_maintenance_good" to "All good",
        )
    }
}
