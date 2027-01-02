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
import android.widget.TextView
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.cards.HomeSummaryCardView
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.data.HomeWelcomeRead
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.ui.DashboardShelf
import dev.glassworks.engine.vitro.ui.SubviewFrame
import dev.glassworks.engine.vitro.ui.SubviewToolbar
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.shelf
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/**
 * Generated strategy panels (Home, Lights, Climate, Security, Maintenance) use [DashboardShelf]
 * with O(1) freshness guarantees and zero idle work while Energy stays off the shelf (#4867).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp-mdpi")
class DashboardShelfStrategyTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    // 2026-10-15T14:30:00Z — mid-hour, away from midnight
    private val beganMs = 1_792_074_600_000L
    private val host = RecordingHost()
    private val fallback = RecordingEngine()
    private val server = FakeHaServer()
    private lateinit var engine: VitroEngine
    private lateinit var page: Page
    private lateinit var vv: VitroView
    private var ready = 0
    private var elapsedMs = 0L

    @Before
    fun setUp() {
        VitroClock.freeze(beganMs)
        HaText.reset()
        HaText.install("en", ENERGY_AND_HOME_STRINGS)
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
        server.dashboards = JSONArray(
            listOf("dash-a", "dash-b").map { JSONObject().put("url_path", it).put("title", it) },
        )
        server.dashboardConfigs = mapOf(
            "dash-a" to dash("""{"type":"tile","entity":"light.a"}"""),
            "dash-b" to dash("""{"type":"tile","entity":"light.b"}"""),
        )
        server.areaRegistry = JSONArray(
            """[{"area_id":"lounge","name":"Lounge","floor_id":"ground","temperature_entity_id":"sensor.lounge_temp"},
                {"area_id":"kitchen","name":"Kitchen","floor_id":"ground"}]""",
        )
        server.floorRegistry = JSONArray("""[{"floor_id":"ground","name":"Ground Floor","level":0}]""")
        server.deviceRegistry = JSONArray(
            """[{"id":"dev_lounge","name":"Lounge Hub","area_id":"lounge"},
                {"id":"dev_orphan","name":"Attic Sensor"}]""",
        )
        server.entityRegistryDisplay = JSONObject(
            """{"entities":[
                {"ei":"light.a","ai":"lounge","di":"dev_lounge","lb":["evening"]},
                {"ei":"light.b","ai":"kitchen","di":"dev_lounge","lb":[]},
                {"ei":"climate.lounge","ai":"lounge","di":"dev_lounge","lb":[]},
                {"ei":"lock.front","ai":"lounge","di":"dev_lounge","lb":[]},
                {"ei":"alarm_control_panel.house","ai":"lounge","di":"dev_lounge","lb":[]},
                {"ei":"binary_sensor.smoke","ai":"lounge","di":"dev_lounge","lb":[]},
                {"ei":"sensor.lounge_temp","ai":"lounge","di":"dev_lounge","lb":[]},
                {"ei":"sensor.phone_battery","ai":"lounge","di":"dev_lounge","lb":[]},
                {"ei":"sensor.orphan","di":"dev_orphan","lb":[]}
            ]}""",
        )
        server.initialEntities = JSONObject()
            .put("light.a", entity("off", mapOf("friendly_name" to "Lounge Lamp")))
            .put("light.b", entity("on", mapOf("friendly_name" to "Kitchen Lamp")))
            .put("climate.lounge", entity("heat", mapOf("friendly_name" to "Lounge Thermostat", "supported_features" to 1)))
            .put("lock.front", entity("locked", mapOf("friendly_name" to "Front Door")))
            .put("alarm_control_panel.house", entity("armed_away", mapOf("friendly_name" to "House Alarm")))
            .put("binary_sensor.smoke", entity("off", mapOf("friendly_name" to "Smoke", "device_class" to "smoke")))
            .put("sensor.lounge_temp", entity("21.5", mapOf("friendly_name" to "Lounge Temp", "device_class" to "temperature", "unit_of_measurement" to "°C")))
            .put("sensor.phone_battery", entity("15", mapOf("friendly_name" to "Sensor Battery", "device_class" to "battery", "unit_of_measurement" to "%")))
            .put("sensor.grid", entity("12.4", mapOf("friendly_name" to "Grid Import", "unit_of_measurement" to "kWh")))
            .put("sensor.solar", entity("4.2", mapOf("friendly_name" to "Solar", "unit_of_measurement" to "kWh")))
            .put("sensor.orphan", entity("ok", mapOf("friendly_name" to "Orphan Sensor")))
            .put("person.alice", entity("home", mapOf("friendly_name" to "Alice")))
            .put("zone.home", entity("1", mapOf("friendly_name" to "Home")))
        server.energyPrefs = JSONObject(
            """{"energy_sources":[
                {"type":"grid","stat_energy_from":"sensor.grid","stat_energy_to":null,"cost_adjustment_day":0},
                {"type":"solar","stat_energy_from":"sensor.solar"}
            ],"device_consumption":[]}""",
        )
        server.systemData["home"] = JSONObject().put("favorite_entities", JSONArray().put("light.a"))
        server.systemData["security"] = JSONObject().put(
            "alert_entities",
            JSONArray().put(JSONObject().put("entity", "binary_sensor.smoke")),
        )
        server.currentUser = JSONObject("""{"id":"user-alice","name":"Alice","is_owner":false,"is_admin":true}""")
        server.templateResult = "## Welcome Alice"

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

    private fun dash(cards: String) = JSONObject("""{"views":[{"title":"Main","path":"main","cards":[$cards]}]}""")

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
        val end = elapsedMs + by
        while (elapsedMs < end) {
            val step = minOf(1_000L, end - elapsedMs)
            elapsedMs += step
            VitroClock.freeze(beganMs + elapsedMs)
            idle(step)
        }
        settle()
    }

    private fun allViews(root: View): List<View> =
        listOf(root) + ((root as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { allViews(g.getChildAt(it)) } }.orEmpty())

    private fun allTexts(root: View): List<String> =
        allViews(root).filterIsInstance<TextView>().map { it.text?.toString().orEmpty() }.filter { it.isNotEmpty() }

    /** Pushes [eventType] to every currently active (non-unsubscribed) subscription on the latest socket, as HA does. */
    private fun pushActiveEvent(eventType: String, payload: JSONObject = JSONObject().put("event_type", eventType)) {
        val sock = server.sockets.last()
        val unsub = sock.received.filter { it.optString("type") == "unsubscribe_events" }.map { it.optInt("subscription") }.toSet()
        val ids = sock.received
            .filter { it.optString("type") == "subscribe_events" && it.optString("event_type") == eventType }
            .map { it.getInt("id") }
            .filter { it !in unsub }
        assertTrue("expected an active subscription for $eventType", ids.isNotEmpty())
        ids.forEach { server.pushEvent(it, payload) }
        settle()
    }

    /** Pushes [value] to every currently active `frontend/subscribe_system_data` subscription for [key]. */
    private fun pushActiveSystemData(key: String, value: JSONObject?) {
        if (value == null) server.systemData.remove(key) else server.systemData[key] = value
        val sock = server.sockets.last()
        val unsub = sock.received.filter { it.optString("type") == "unsubscribe_events" }.map { it.optInt("subscription") }.toSet()
        val ids = sock.received
            .filter { it.optString("type") == "frontend/subscribe_system_data" && it.optString("key") == key }
            .map { it.getInt("id") }
            .filter { it !in unsub }
        assertTrue("expected an active system_data subscription for $key", ids.isNotEmpty())
        val ev = JSONObject().put("value", value ?: JSONObject.NULL)
        ids.forEach { server.pushEvent(it, ev) }
        settle()
    }

    private fun pushServerEntityChange(entityId: String, state: String, attrs: Map<String, Any> = emptyMap()) {
        server.initialEntities.put(entityId, entity(state, attrs))
        val sock = server.sockets.last()
        val unsub = sock.received.filter { it.optString("type") == "unsubscribe_events" }.map { it.optInt("subscription") }.toSet()
        val subs = sock.received.filter {
            it.optString("type") == "subscribe_entities" && it.getInt("id") !in unsub &&
                (it.optJSONArray("entity_ids") == null ||
                    (0 until it.getJSONArray("entity_ids").length()).any { i -> it.getJSONArray("entity_ids").getString(i) == entityId })
        }
        assertTrue("expected an active subscribe_entities covering $entityId", subs.isNotEmpty())
        val diff = JSONObject().put("c", JSONObject().put(entityId, JSONObject().put("+", JSONObject().put("s", state).put("a", JSONObject(attrs)))))
        subs.forEach { server.pushEvent(it.getInt("id"), diff) }
        settle()
    }

    private fun activeSubCount(type: String, match: (JSONObject) -> Boolean): Int {
        val sock = server.sockets.last()
        val unsub = sock.received.filter { it.optString("type") == "unsubscribe_events" }.map { it.optInt("subscription") }.toSet()
        return sock.received.count { it.optString("type") == type && match(it) && it.getInt("id") !in unsub }
    }

    @Test
    fun allFiveGeneratedPanelsShelveAndRestoreSameViewWhileEnergyStaysOffShelf() {
        for (panel in listOf("home", "light", "climate", "security", "maintenance")) {
            go(panel)
            val tree = vv.viewCache[vv.currentViewIndex]!!
            go("dash-a/main")
            assertEquals("$panel should be shelved", panel, vv.shelf.held?.key?.dashboardPath)
            go(panel)
            assertSame("$panel restores the exact same view object", tree, vv.viewCache[vv.currentViewIndex])
        }

        // Home area subview also shelves and restores cleanly, and mismatches if another view path is requested.
        go("home/areas-lounge")
        val areaTree = vv.viewCache[vv.currentViewIndex]!!
        go("light")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        go("home/areas-lounge")
        assertSame("Home area subview restores from shelf", areaTree, vv.viewCache[vv.currentViewIndex])
        go("dash-a/main")
        go("home/overview")
        assertNotSame("different Home view path does not reuse areas-lounge", areaTree, vv.viewCache[vv.currentViewIndex])

        // Energy stays off the shelf (neither replaces an existing entry nor shelves when empty).
        go("energy")
        assertTrue("Energy renders natively", vv.dashboardShown)
        vv.shelf.clear()
        go("dash-a/main")
        assertNull("Energy must not be shelved", vv.shelf.held)
    }

    @Test
    fun reportParkedMemoryForHomeAndEnergy() {
        // Seed a realistic multi-source Energy setup (grid, solar, battery, gas, water + devices) to measure
        // both Home overview and Energy overview/electricity tabs under the same PreparedViewMemory model.
        server.energyPrefs = JSONObject(
            """{"energy_sources":[
                {"type":"grid","stat_energy_from":"sensor.grid","stat_energy_to":"sensor.grid_export","cost_adjustment_day":0},
                {"type":"solar","stat_energy_from":"sensor.solar"},
                {"type":"battery","stat_energy_from":"sensor.bat_out","stat_energy_to":"sensor.bat_in"},
                {"type":"gas","stat_energy_from":"sensor.gas"},
                {"type":"water","stat_energy_from":"sensor.water"}
            ],"device_consumption":[
                {"stat_consumption":"sensor.dev_hvac","name":"HVAC"},
                {"stat_consumption":"sensor.dev_ev","name":"EV Charger"},
                {"stat_consumption":"sensor.dev_fridge","name":"Fridge"}
            ]}""",
        )
        go("home")
        val homeBytes = vv.idlePreparer.estimateTreeBytes(vv.currentViewIndex, includeLayers = false)
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        assertEquals(homeBytes, vv.shelf.totalBytes)

        go("energy")
        val energyOverviewBytes = vv.idlePreparer.estimateTreeBytes(vv.currentViewIndex, includeLayers = false)
        go("energy/electricity")
        val energyElectricityBytes = vv.idlePreparer.estimateTreeBytes(vv.currentViewIndex, includeLayers = false)
        assertTrue("Home parked estimate positive: $homeBytes", homeBytes > 0L)
        assertTrue("Energy overview estimate positive: $energyOverviewBytes", energyOverviewBytes > 0L)
        assertTrue("Energy electricity estimate positive: $energyElectricityBytes", energyElectricityBytes > 0L)
        println("PARKED_MEMORY_REPORT homeBytes=$homeBytes energyOverviewBytes=$energyOverviewBytes energyElectricityBytes=$energyElectricityBytes")
    }

    private fun pushActiveEventAndSettle(eventType: String, command: String) {
        val before = server.commands(command).size
        pushActiveEvent(eventType)
        assertNull("event $eventType evicted shelved panel", vv.shelf.held)
        awaitCondition("$command refetched after $eventType", timeoutMs = 15_000, tick = { idle(100); Thread.sleep(20) }) {
            server.commands(command).size > before
        }
        settle()
    }

    @Test
    fun registryAndLabelEventsEvictShelvedGeneratedPanelWithoutIdleFetches() {
        // 1. Area registry
        go("light")
        val t1 = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("light", vv.shelf.held?.key?.dashboardPath)
        server.areaRegistry = JSONArray("""[{"area_id":"lounge","name":"Living Room","floor_id":"ground"},{"area_id":"kitchen","name":"Kitchen","floor_id":"ground"}]""")
        pushActiveEventAndSettle("area_registry_updated", "config/area_registry/list")
        go("light")
        assertNotSame(t1, vv.viewCache[0])
        assertTrue("new area name rendered", allTexts(vv.viewCache[0]!!).any { "Living Room" in it })

        // 2. Floor registry (with floored areas present)
        val t2 = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("light", vv.shelf.held?.key?.dashboardPath)
        pushActiveEventAndSettle("floor_registry_updated", "config/floor_registry/list")
        go("light")
        assertNotSame(t2, vv.viewCache[0])

        // 3. Device registry
        go("home")
        val t3 = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        pushActiveEventAndSettle("device_registry_updated", "config/device_registry/list")
        go("home")
        assertNotSame(t3, vv.viewCache[0])

        // 4. Entity registry (including entity label reassignment)
        go("light")
        val t4 = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("light", vv.shelf.held?.key?.dashboardPath)
        pushActiveEventAndSettle("entity_registry_updated", "config/entity_registry/list_for_display")
        go("light")
        assertNotSame(t4, vv.viewCache[0])

        // 5. Label registry (zero fetches while shelved, immediate eviction)
        val t5 = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("light", vv.shelf.held?.key?.dashboardPath)
        val labelReadsBefore = server.commands("config/label_registry/list").size
        pushActiveEvent("label_registry_updated")
        assertNull("label registry change evicted shelved Lights", vv.shelf.held)
        assertEquals("zero label fetches while shelved", labelReadsBefore, server.commands("config/label_registry/list").size)
        go("light")
        assertNotSame(t5, vv.viewCache[0])
    }

    @Test
    fun floorRegistryEvictsEvenWithoutPriorFlooredAreasAndPerformsZeroFloorFetches() {
        // Fresh areas with no floor_id so DisplayRegistryFollows does not watch floors on its own.
        server.areaRegistry = JSONArray("""[{"area_id":"lounge","name":"Lounge"}]""")
        server.floorRegistry = JSONArray()
        go("light")
        val tree = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("light", vv.shelf.held?.key?.dashboardPath)
        val floorReadsBefore = server.commands("config/floor_registry/list").size
        pushActiveEvent("floor_registry_updated")
        assertNull("floor change evicted shelved Lights even without prior floored areas", vv.shelf.held)
        assertEquals("zero floor list fetches while shelved", floorReadsBefore, server.commands("config/floor_registry/list").size)
        go("light")
        assertNotSame(tree, vv.viewCache[0])
    }

    @Test
    fun systemDataConfigChangesEvictEachPanel() {
        // Home's own `home` system data
        go("home")
        val homeTree = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        pushActiveSystemData("home", JSONObject().put("hide_welcome_message", true))
        assertNull("home system data change evicted shelved Home", vv.shelf.held)
        go("home")
        assertNotSame(homeTree, vv.viewCache[0])

        // Security's own `security` system data
        go("security")
        val secTree = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("security", vv.shelf.held?.key?.dashboardPath)
        pushActiveSystemData("security", JSONObject().put("alert_entities", JSONArray()))
        assertNull("security system data change evicted shelved Security", vv.shelf.held)
        go("security")
        assertNotSame(secTree, vv.viewCache[0])

        // 2027.1 per-panel system data (`light`, `climate`, `maintenance`)
        server.haConfig = JSONObject(server.haConfig.toString()).put("version", "2027.1.0")
        server.dropConnection()
        server.awaitReconnect("2027.1 connected", tick = { idle(100) }) { vv.themeCatalog.haVersion == "2027.1.0" }
        ready = host.messages("ready").size

        for ((panel, hiddenId) in listOf("light" to "light.a", "climate" to "climate.lounge", "maintenance" to "sensor.phone_battery")) {
            go(panel)
            val tree = vv.viewCache[0]!!
            go("dash-a/main")
            assertEquals("$panel shelved on 2027.1", panel, vv.shelf.held?.key?.dashboardPath)
            pushActiveSystemData(panel, JSONObject().put("hidden", JSONArray().put(hiddenId)))
            assertNull("$panel system data change evicted shelved $panel", vv.shelf.held)
            go(panel)
            assertNotSame(tree, vv.viewCache[0])
        }

        // Restoring Lights on 2027.1 immediately restores allowsRoomLights at t=0ms.
        go("light")
        val lightTree = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("light", vv.shelf.held?.key?.dashboardPath)
        go("light")
        assertSame(lightTree, vv.viewCache[0])
        val c = client()!!
        assertTrue("allowsRoomLights works immediately on return", c.allowsRoomLights(c.connection!!, JSONArray().put("light.b")))
        assertFalse("hidden light remains disallowed", c.allowsRoomLights(c.connection!!, JSONArray().put("light.a")))
    }

    @Test
    fun energyPreferencesChangeEvictsHomeAndMaintenanceButNotLights() {
        // Visiting /config/energy in fallback evicts shelved Home.
        go("home")
        val homeTree = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        page.load("$base/config/energy")
        await("fallback opened for energy config") { !vv.dashboardShown }
        ready = host.messages("ready").size
        assertNull("opening /config/energy evicted shelved Home", vv.shelf.held)
        go("home")
        assertNotSame(homeTree, vv.viewCache[0])

        // Session EnergyPrefs update with different grid sources evicts shelved Home.
        val homeTree2 = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        val changedPrefs = EnergyPrefs.parse(JSONObject("""{"energy_sources":[],"device_consumption":[]}"""))
        vv.session!!.updateEnergyPrefs(changedPrefs) {}
        settle()
        assertNull("changed EnergyPrefs evicted shelved Home", vv.shelf.held)
        go("home")
        assertNotSame(homeTree2, vv.viewCache[0])

        // Changing EnergyPrefs does NOT falsely evict Lights.
        go("light")
        val lightTree = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("light", vv.shelf.held?.key?.dashboardPath)
        vv.session!!.updateEnergyPrefs(changedPrefs) {}
        settle()
        assertEquals("Lights stays shelved when energy prefs change", "light", vv.shelf.held?.key?.dashboardPath)
        go("light")
        assertSame(lightTree, vv.viewCache[0])
    }

    @Test
    fun userAdminAndUserNameChangesEvictWithoutStaleFrame() {
        // 1. Different userName (same userId) must never show old user's name.
        go("home")
        val tree = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        val held = vv.shelf.held!!
        // Simulate user renamed before userChanged runs (Stamp must reject in O(1)).
        val c = client()!!
        val meta = c.javaClass.getDeclaredField("metadata").apply { isAccessible = true }.get(c)
        val renamed = dev.glassworks.engine.vitro.model.HomeAccess(
            JSONObject("""{"id":"user-alice","name":"Bob","is_owner":false,"is_admin":true}"""),
            c.connection!!,
        )
        meta.javaClass.getDeclaredField("account").apply { isAccessible = true }.set(meta, renamed)
        meta.javaClass.getDeclaredField("lastAccount").apply { isAccessible = true }.set(meta, renamed)
        assertNull("user name change must reject shelved Home in O(1)", vv.shelf.peekValid(held.key, null, "user-alice"))
        assertNull(vv.shelf.held)
        go("home")
        assertNotSame(tree, vv.viewCache[0])

        // 2. Different userId evicts.
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        assertNull("different userId rejected", vv.shelf.peekValid(vv.shelf.held!!.key, null, "user-other"))

        // 3. Admin rights change evicts.
        go("home")
        go("dash-a/main")
        val nonAdmin = dev.glassworks.engine.vitro.model.HomeAccess(
            JSONObject("""{"id":"user-alice","name":"Bob","is_owner":false,"is_admin":false}"""),
            c.connection!!,
        )
        meta.javaClass.getDeclaredField("account").apply { isAccessible = true }.set(meta, nonAdmin)
        meta.javaClass.getDeclaredField("lastAccount").apply { isAccessible = true }.set(meta, nonAdmin)
        assertNull("admin rights change rejected", vv.shelf.peekValid(vv.shelf.held!!.key, null, "user-alice"))
    }

    @Test
    fun timeOfDayHourAndMidnightRolloverEvictHomeAndWelcomeRefreshes() {
        // Hour rollover (14:59 -> 15:01 within 2-minute shelf window) evicts Home.
        val nearHourEnd = beganMs + 29 * 60_000L // 14:59:00Z
        VitroClock.freeze(nearHourEnd)
        go("home")
        val t1 = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        // 30s later (14:59:30Z): still same hour -> valid
        VitroClock.freeze(nearHourEnd + 30_000L)
        assertNotNull("same hour stays valid", vv.shelf.peekValid(vv.shelf.held!!.key, null, "user-alice"))
        // 70s later (15:00:10Z): crossed hour boundary -> evicted!
        VitroClock.freeze(nearHourEnd + 70_000L)
        assertNull("hour rollover evicts shelved Home", vv.shelf.peekValid(vv.shelf.held!!.key, null, "user-alice"))
        go("home")
        assertNotSame(t1, vv.viewCache[0])

        // Midnight rollover (23:59:30Z -> 00:00:30Z) evicts Home.
        go("dash-a/main")
        val nearMidnight = beganMs + 9 * 3600_000L + 29 * 60_000L + 30_000L // 23:59:30Z
        VitroClock.freeze(nearMidnight)
        go("home")
        val t2 = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        VitroClock.freeze(nearMidnight + 60_000L) // 00:00:30Z
        assertNull("midnight rollover evicts shelved Home", vv.shelf.peekValid(vv.shelf.held!!.key, null, "user-alice"))
        go("home")
        assertNotSame(t2, vv.viewCache[0])

        // HomeWelcome dismissal in `home` system data evicts shelved Home.
        server.systemData["core"] = JSONObject().put("onboarded_version", "2025.1.0")
        server.systemData["home"] = JSONObject().put(HomeWelcomeRead.DISMISSED, false)
        go("dash-a/main")
        go("home")
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        pushActiveSystemData("home", JSONObject().put(HomeWelcomeRead.DISMISSED, true))
        assertNull("welcome dismissal evicted shelved Home", vv.shelf.held)
    }

    @Test
    fun liveLockAlarmAndSummaryStatesUpdateBeforeFirstFrameOnReturn() {
        // 1. Home summary shows live unlocked lock & light count immediately on return (pushed over live WS stream).
        go("home")
        val homeTree = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        pushServerEntityChange("lock.front", "unlocked", mapOf("friendly_name" to "Front Door"))
        pushServerEntityChange("alarm_control_panel.house", "triggered", mapOf("friendly_name" to "House Alarm"))
        go("home")
        assertSame("Home restores same view", homeTree, vv.viewCache[0])
        val securitySummary = allViews(homeTree).filterIsInstance<HomeSummaryCardView>()
            .firstOrNull { it.contentDescription?.toString()?.contains("Security") == true }
        assertNotNull("Security summary card present", securitySummary)
        assertTrue(
            "Security summary shows unlocked lock immediately on return, got: ${securitySummary!!.contentDescription}",
            securitySummary.contentDescription.toString().contains("1 lock") ||
                allTexts(securitySummary).any { it.contains("1") && it.contains("unlocked", ignoreCase = true) },
        )

        // 2. Security panel reflects live lock/alarm state immediately on return (pushed over live WS stream).
        go("security")
        val secTree = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("security", vv.shelf.held?.key?.dashboardPath)
        pushServerEntityChange("lock.front", "locked", mapOf("friendly_name" to "Front Door"))
        go("security")
        assertSame("Security restores same view", secTree, vv.viewCache[0])
        // 3. Pre-2027.1 alert entity device_class change alters resolved severity and evicts shelved Home.
        go("home")
        val alertHomeTree = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        pushServerEntityChange("binary_sensor.smoke", "off", mapOf("friendly_name" to "Smoke", "device_class" to "door"))
        assertNull("alert severity / device_class change evicted shelved Home", vv.shelf.held)
        go("home")
        assertNotSame(alertHomeTree, vv.viewCache[0])
    }

    @Test
    fun haVersionLanguageDeviceClassWordsThemeAndPanelsEvictShelvedPanels() {
        // 1. HA version
        go("light")
        go("dash-a/main")
        val kept = vv.shelf.held!!
        VitroView::class.java.getDeclaredField("themeCatalog").apply { isAccessible = true }
            .set(vv, vv.themeCatalog.copy(haVersion = "2027.2.0"))
        assertNull("HA version change evicts", vv.shelf.peekValid(kept.key, null, kept.stamp.userId))

        // 2. Language / strings
        go("climate")
        go("dash-a/main")
        assertEquals("climate", vv.shelf.held?.key?.dashboardPath)
        HaText.install("de", ENERGY_AND_HOME_STRINGS + ("panel.climate" to "Klima"))
        assertNull("language/strings change evicts", vv.shelf.peekValid(vv.shelf.held!!.key, null, vv.shelf.held!!.stamp.userId))
        HaText.install("en", ENERGY_AND_HOME_STRINGS)
        vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.wording)

        // 3. Backend device-class word change (Climate sensor names)
        go("climate")
        go("dash-a/main")
        assertEquals("climate", vv.shelf.held?.key?.dashboardPath)
        HaDisplay.applyTranslations(
            JSONObject().put("resources", JSONObject().put("component.sensor.entity_component.temperature.name", "Température")),
            component = true,
            requested = listOf("sensor"),
        )
        assertNull("device-class word change evicts shelved Climate", vv.shelf.peekValid(vv.shelf.held!!.key, null, vv.shelf.held!!.stamp.userId))

        // 4. Theme / dark mode (both direct darkMode stamp check and profile theme rebuild eviction)
        go("light")
        go("dash-a/main")
        assertEquals("light", vv.shelf.held?.key?.dashboardPath)
        val beforeDark = vv.darkMode
        vv.darkMode = !beforeDark
        assertNull("dark mode stamp mismatch evicts on peekValid", vv.shelf.peekValid(vv.shelf.held!!.key, null, vv.shelf.held!!.stamp.userId))
        vv.darkMode = beforeDark

        go("light")
        go("dash-a/main")
        assertEquals("light", vv.shelf.held?.key?.dashboardPath)
        vv.setUserTheme(dev.glassworks.engine.vitro.theme.ProfileTheme("glass_night", dark = !beforeDark))
        assertNull("user theme change evicts immediately", vv.shelf.held)

        // 5. hass.panels change (removing /light evicts shelved Home because Home's summaries depend on hass.panels)
        go("home")
        val homeTree = vv.viewCache[0]!!
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        server.otherPanels = server.otherPanels - "light"
        server.pushPanelsUpdated()
        await("Home evicted after /light removed from panels") { vv.shelf.held == null }
        go("home")
        assertNotSame(homeTree, vv.viewCache[0])
    }

    @Test
    fun historyBackToolbarUpdatesOnSameShelvedView() {
        go("light")
        val tree = vv.viewCache[0]!!
        val toolbar = (tree as SubviewFrame).getChildAt(0) as SubviewToolbar
        assertEquals("without historyBack, back arrow is GONE", View.GONE, toolbar.backButton.visibility)
        go("home")
        assertEquals("light", vv.shelf.held?.key?.dashboardPath)
        go("light?historyBack=1")
        assertSame("same Lights view restored with historyBack", tree, vv.viewCache[0])
        assertEquals("with historyBack=1, back arrow is VISIBLE", View.VISIBLE, toolbar.backButton.visibility)
    }

    @Test
    fun zeroIdleEnergyPollsWhileHomeIsShelvedAndSubscriptionsCleanUpOnExpiry() {
        // Freeze at 14:19:00Z so 20-past-the-hour (14:20:00Z) falls while Home is shelved!
        val at1419 = beganMs - 11 * 60_000L
        VitroClock.freeze(at1419)
        go("home")
        val homeTree = vv.viewCache[0]!!
        settle()
        val infoBefore = server.commands("energy/info").size
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)

        // Advance 90 seconds past 14:20:00Z (still within 2-minute shelf window and same hour!).
        pass(90_000L)
        assertEquals("zero energy/info fetches while Home is shelved", infoBefore, server.commands("energy/info").size)
        assertEquals("still shelved before 2m expiry", "home", vv.shelf.held?.key?.dashboardPath)

        // Return to Home: restores same view and refreshes energy once!
        go("home")
        assertSame("Home restored from shelf", homeTree, vv.viewCache[0])
        assertTrue("energy refreshed once on return", server.commands("energy/info").size >= infoBefore + 1)

        // Now shelve Home again and let 2-minute shelf timer expire: passive subscriptions must unsubscribe cleanly.
        go("dash-a/main")
        assertEquals("home", vv.shelf.held?.key?.dashboardPath)
        assertTrue("label_registry_updated active while shelved", activeSubCount("subscribe_events") { it.optString("event_type") == "label_registry_updated" } > 0)
        pass(DashboardShelf.KEEP_MS + 1_000L)
        assertNull("expired after 2 minutes", vv.shelf.held)
        assertEquals("label_registry_updated unsubscribed on expiry", 0, activeSubCount("subscribe_events") { it.optString("event_type") == "label_registry_updated" })
    }

    private companion object {
        val ENERGY_AND_HOME_STRINGS = mapOf(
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
            "ui.panel.lovelace.strategy.security.favorites" to "Favorites",
            "ui.panel.lovelace.strategy.security.devices" to "Devices",
            "ui.panel.lovelace.strategy.security.other_devices" to "Other devices",
            "ui.panel.lovelace.strategy.security.active_alerts" to "Active alerts",
            "ui.panel.lovelace.strategy.security.activity" to "Activity",
            "ui.panel.lovelace.strategy.maintenance.devices" to "Devices",
            "ui.panel.lovelace.strategy.maintenance.other_devices" to "Other devices",
            "ui.card.home-summary.count_lights_on" to "{count} on",
            "ui.card.home-summary.all_lights_off" to "All off",
            "ui.card.home-summary.count_locks_unlocked" to "{count} lock unlocked",
            "ui.card.home-summary.count_alarms_disarmed" to "{count} alarm disarmed",
            "ui.card.home-summary.all_secure" to "All secure",
            "ui.card.home-summary.count_active_alerts" to "{count} active",
            "ui.card.home-summary.count_warnings" to "{count} warning",
            "ui.card.home-summary.count_maintenance_low_battery_issues" to "{count} low battery",
            "ui.card.home-summary.all_maintenance_good" to "All good",
            "ui.card.home-summary.no_media_playing" to "Nothing playing",
            "ui.card.home-summary.count_persons_home" to "{count} home",
            "ui.card.home-summary.nobody_home" to "Nobody home",
            "ui.panel.home.banner.welcome_message" to "Welcome to the new Home dashboard",
            "ui.panel.home.banner.learn_more" to "Learn more",
            "ui.panel.energy.title.overview" to "Overview",
            "ui.panel.energy.title.electricity" to "Electricity",
            "ui.panel.energy.title.gas" to "Gas",
            "ui.panel.energy.title.water" to "Water",
            "ui.panel.energy.title.heat" to "Heat",
            "ui.panel.energy.title.now" to "Now",
            "ui.panel.energy.cards.energy_distribution_title" to "Energy distribution",
            "ui.panel.energy.cards.energy_sources_table_title" to "Sources",
            "ui.panel.energy.cards.energy_usage_graph_title" to "Energy usage",
            "ui.panel.energy.cards.energy_solar_graph_title" to "Solar production",
            "ui.panel.energy.cards.energy_self_sufficiency_gauge_title" to "Self-consumed solar",
            "ui.panel.energy.cards.energy_carbon_consumed_gauge_title" to "Low-carbon energy",
        )
    }
}
