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
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.EnergySankeyCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Home Assistant 20261223.0. Build the dashboard with the release known or with get_config still on its way. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EnergySankeyCardJanuaryTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply { markSnapshot(emptySet()) }
    private val now = 1_800_000_000_000L
    private val left = graphWorkLeft()
    private val readings = mapOf("sensor.grid" to 6, "sensor.pump" to 2, "sensor.gas" to 3, "sensor.heat" to 5, "sensor.power" to 1)
    private val prefs = januaryWithHeat().apply {
        for (key in listOf("sources", "energy_sources")) {
            val sources = getJSONArray(key)
            sources.getJSONObject(sources.length() - 1).put("stat_rate", "sensor.heat_rate")
        }
    }

    private fun put(id: String, name: String, state: Int, unit: String) {
        store.putLocal(EntityState(id, state.toString(), mapOf("friendly_name" to name, "unit_of_measurement" to unit)))
    }

    private fun answer(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) = when (msg.getString("type")) {
        "energy/get_prefs" -> done(true, prefs, null)
        "energy/info" -> done(true, JSONObject(), null)
        "recorder/get_statistics_metadata" -> done(true, JSONArray(), null)
        "recorder/statistics_during_period" -> done(true, JSONObject().apply {
            val ids = msg.getJSONArray("statistic_ids")
            for (i in 0 until ids.length()) {
                val id = ids.getString(i)
                val value = readings[id] ?: continue
                put(id, JSONArray().put(JSONObject().put("start", now - 3_600_000).put("end", now).put(msg.getJSONArray("types").getString(0), value)))
            }
        }, null)
        else -> done(false, null, JSONObject().put("code", "unknown_command"))
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun plain(text: CharSequence) = text.toString().replace('\u00A0', ' ').replace('\u202F', ' ')

    private fun page(card: String, version: String, late: Boolean = false, badges: String = ""): List<View> {
        val reported = JSONObject().put("version", version).put("time_zone", "UTC").put("location_name", "Home")
        var config = if (late) JSONObject() else reported
        val listeners = mutableSetOf<(JSONObject) -> Unit>()
        val view = VitroView(activity, store, Color.BLACK).apply {
            session = testSession(store, haConfig = { config }, now = { now }, callWs = ::answer,
                watchConfig = { listener -> listeners.add(listener); { listeners.remove(listener) } })
            holdFirstBuildForStatesMs = 0
        }
        activity.setContentView(view)
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[$card],"badges":[$badges]}]}""")), null)
        if (late) {
            shadowOf(Looper.getMainLooper()).idle()
            val first = all(view).filterIsInstance<EnergySankeyCardView>().single()
            config = reported
            view.applyThemeConfig(config)
            listeners.toList().forEach { it(config) }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(version, version == "2027.1.0", first === all(view).filterIsInstance<EnergySankeyCardView>().single())
        }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
        awaitGraphWork(left)
        return all(view)
    }

    private fun flow(card: String, version: String = "2027.1.0", late: Boolean = false): String {
        val chart = page(card, version, late).filterIsInstance<ChartView>().single()
        assertTrue("$version $card", chart.isShown)
        return plain(chart.contentDescription)
    }

    @After fun reset() = HaDisplay.reset()

    @Test fun gasFollowsTheNamedResourceOnlySinceJanuaryInEitherAnswerOrder() {
        put("sensor.gas", "Gas", 3, "m³")
        put("sensor.heat", "Boiler", 5, "kWh")
        val card = """{"type":"gas-sankey","resource":"heat"}"""
        for (late in listOf(false, true)) {
            val gas = flow(card, "2026.12.0", late)
            assertTrue(gas, "Gas 3 m³" in gas)
            val heat = flow(card, "2027.1.0", late)
            assertTrue(heat, "Boiler 5 kWh" in heat)
        }
    }

    @Test fun onlyJanuaryUsesTheRegistryWithoutAStateAndHidesUntrackedUsage() {
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"sensor.pump","ai":"garage"}]}"""))
        HaDisplay.applyAreas(JSONArray("""[{"area_id":"garage","name":"Garage"}]"""))
        val card = """{"type":"energy-sankey","show_untracked":false}"""
        for (version in listOf("2026.10.0", "2026.11.0", "2026.12.0", "2027.1.0")) {
            val said = flow(card, version)
            assertTrue(said, "sensor.pump 2 kWh" in said)
            assertEquals(said, version == "2027.1.0", "Garage 2 kWh" in said)
            assertEquals(said, version != "2027.1.0", "Untracked consumption 4 kWh" in said)
        }
    }

    @Test fun thePowerFlowDoesNotFollowTheHeatMeter() {
        put("sensor.power", "Grid", 400, "W")
        put("sensor.heat_rate", "Boiler", 750, "W")
        val chart = page("""{"type":"power-sankey"}""", "2027.1.0").filterIsInstance<ChartView>().single()
        assertTrue("Home 400 W" in plain(chart.contentDescription))
        val scene = requireNotNull(chart.builtScene)
        fun update(id: String, name: String) {
            put(id, name, 900, "W")
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(2100))
        }
        update("sensor.heat_rate", "Boiler")
        assertSame(scene, chart.builtScene)
        update("sensor.power", "Grid")
        assertTrue("Home 900 W" in plain(chart.contentDescription))
    }

    @Test fun liveHeatIsInWatts() {
        put("sensor.heat_rate", "Boiler", 750, "W")
        val said = flow("""{"type":"energy-resource-flow-sankey","resource":"heat"}""")
        assertTrue(said, "Boiler 750 W" in said)
    }

    @Test fun liveHeatConvertsBtuPerHour() {
        put("sensor.heat_rate", "Boiler", 10000, "BTU/h")
        val said = flow("""{"type":"energy-resource-flow-sankey","resource":"heat"}""")
        assertTrue(said, "Boiler 2.931 kW" in said)
    }

    @Test fun thePowerFlowConvertsBtuPerHourOnlySinceJanuary() {
        put("sensor.power", "Grid", 10000, "BTU/h")
        for ((version, value) in listOf("2026.12.0" to "10 kW", "2027.1.0" to "2.931 kW")) {
            val said = flow("""{"type":"power-sankey"}""", version)
            assertTrue(said, "Home $value" in said)
        }
    }

    @Test fun theLivePowerLegendAndBadgeConvertBtuPerHourOnlySinceJanuary() {
        put("sensor.power", "Grid", 10000, "BTU/h")
        for (version in listOf("2026.12.0", "2027.1.0")) {
            val views = page("""{"type":"power-sources-graph"}""", version, badges = """{"type":"power-total"}""")
            val words = views.filterIsInstance<TextView>().filter { it.isShown }.map { plain(it.text) }
            assertTrue(words.toString(), "Power usage" in words)
            if (version == "2027.1.0") assertTrue(words.toString(), "2.931 kW" in words && "2.93 kW" in words)
            else assertTrue(words.toString(), words.count { it == "10 kW" } >= 2)
        }
    }
}
