/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant

/** Home Assistant's currency or name changes while the dashboard stays open: HA's energy cards say the new one at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h1600dp-mdpi")
class EnergyConfigChangeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply {
        for (id in listOf("sensor.grid", "sensor.cost")) putLocal(EntityState(id, "1", mapOf("friendly_name" to id)))
    }
    private val watchers = ArrayList<(JSONObject) -> Unit>()
    private var config = JSONObject().put("time_zone", "UTC").put("location_name", "Home").put("currency", "USD")
    private val asked = ArrayList<String>()

    private fun answer(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) {
        asked += msg.getString("type")
        when (msg.getString("type")) {
            "energy/get_prefs" -> done(true, JSONObject("""{"energy_sources":[{"type":"grid","stat_energy_from":"sensor.grid","stat_cost":"sensor.cost"}],"device_consumption":[]}"""), null)
            "energy/info" -> done(true, JSONObject(), null)
            "recorder/get_statistics_metadata" -> done(true, JSONArray(), null)
            "recorder/statistics_during_period" -> {
                val start = Instant.parse(msg.getString("start_time")).toEpochMilli()
                fun hour(change: Double) = JSONArray().put(JSONObject().put("start", start).put("end", start + 3_600_000).put("change", change))
                done(true, JSONObject().put("sensor.grid", hour(3.0)).put("sensor.cost", hour(1.25)), null)
            }
            else -> done(false, null, JSONObject().put("code", "unknown_command"))
        }
    }

    private fun idle() = repeat(4) { shadowOf(Looper.getMainLooper()).idle() }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun open(vararg cards: String): VitroView {
        val view = VitroView(activity, store, 0xFF111111.toInt())
        view.useTestSession(testSession(
            store = store, haConfig = { config }, callWs = ::answer, now = { Instant.parse("2026-11-12T16:08:00Z").toEpochMilli() },
            watchConfig = { onChange -> watchers += onChange; { watchers -= onChange } },
        ))
        view.holdFirstBuildForStatesMs = 0
        activity.setContentView(view)
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[${cards.joinToString(",")}]}]}""")), null)
        idle()
        return view
    }

    private fun says(key: String, value: String) {
        config = JSONObject(config.toString()).put(key, value)
        watchers.toList().forEach { it(config) }
        idle()
    }

    private fun said(v: View) = all(v).filter { it.isShown }.flatMap { listOfNotNull((it as? TextView)?.text?.toString(), it.contentDescription?.toString()) }

    @Test fun theTableFollowsTheCurrency() {
        val v = open("""{"type":"energy-sources-table"}""")
        assertTrue(said(v).toString(), "$1.25" in said(v))
        val before = asked.size
        says("currency", "EUR")
        assertTrue(said(v).toString(), "€1.25" in said(v) && "$1.25" !in said(v))
        assertEquals("nothing is asked", before, asked.size)
    }

    @Test fun theDistributionFollowsTheHomesName() {
        val v = open("""{"type":"energy-distribution"}""")
        assertTrue(said(v).toString(), said(v).any { "Home" in it })
        says("location_name", "Villa Nova")
        assertTrue(said(v).toString(), said(v).any { "Villa Nova" in it } && said(v).none { "Home" in it })
    }
}
