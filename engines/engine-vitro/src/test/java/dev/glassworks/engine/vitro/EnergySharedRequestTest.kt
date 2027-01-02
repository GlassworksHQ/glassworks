/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.EnergyGraphCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.CompareMode
import dev.glassworks.engine.vitro.energy.EnergyInfo
import dev.glassworks.engine.vitro.energy.EnergyPart
import dev.glassworks.engine.vitro.energy.ResourceStatistics
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.Instant
import org.junit.Rule

/** 2027.1 reads several resources with one request (getEnergyStatisticsBatches): what a refused one takes from each card. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h900dp-hdpi")
class EnergySharedRequestTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val now = Instant.parse("2027-01-15T16:08:00Z").toEpochMilli()
    private val midnight = Instant.parse("2027-01-15T00:00:00Z").toEpochMilli()
    private val failed = HaText.ui("ui.components.data-table.load_error")
    private var resources = listOf("water", "heat")
    private var used = mapOf("sensor.water" to 40.0, "sensor.heat" to 6.0)
    private var refuse: (JSONObject) -> Boolean = { false }
    private val asked = ArrayList<JSONObject>()

    private fun prefs() = JSONObject().put("devices", JSONArray()).put("fixed_costs", JSONArray())
        .put("sources", JSONArray(resources.map { JSONObject().put("resource", it).put("type", "meter").put("stat_energy_from", "sensor.$it") }))

    private fun JSONObject.before() = Instant.parse(getString("start_time")).toEpochMilli() < midnight

    private fun answer(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) = when (msg.getString("type")) {
        "energy/get_prefs" -> done(true, prefs(), null)
        "energy/info" -> done(true, JSONObject(), null)
        "recorder/get_statistics_metadata" -> done(true, JSONArray(), null)
        "recorder/statistics_during_period" -> {
            asked += msg
            if (refuse(msg)) done(false, null, JSONObject().put("code", "unknown_error")) else done(true, JSONObject().apply {
                val at = Instant.parse(msg.getString("start_time")).toEpochMilli() + 6 * 3_600_000L
                val ids = msg.getJSONArray("statistic_ids")
                for (i in 0 until ids.length()) used[ids.getString(i)]?.let { v ->
                    put(ids.getString(i), JSONArray().put(JSONObject().put("start", at).put("end", at + 3_600_000L).put("change", v)))
                }
            }, null)
        }
        else -> done(false, null, JSONObject().put("code", "unknown_command"))
    }

    private val ctx by lazy {
        val store = EntityStore().apply { for ((id, unit) in listOf("water" to "L", "heat" to "kWh")) putLocal(EntityState("sensor.$id", "1", mapOf("unit_of_measurement" to unit))) }
        val config = JSONObject().put("version", "2027.1.0").put("time_zone", "UTC").put("unit_system", JSONObject().put("length", "km"))
        testContext(activity, store, session = testSession(store, haConfig = { config }, callWs = ::answer, now = { now }))
    }

    private val zone = java.util.TimeZone.getDefault()
    @org.junit.Before fun utc() = java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
    @org.junit.After fun home() = java.util.TimeZone.setDefault(zone)

    private fun idle(after: Long = 0) = shadowOf(Looper.getMainLooper()).let { main ->
        if (after > 0) main.idleFor(Duration.ofSeconds(after))
        repeat(4) { main.idle() }
    }

    private fun show(vararg kinds: EnergyGraphCardView.Kind): List<EnergyGraphCardView> {
        val cards = kinds.map { EnergyGraphCardView(ctx, LovelaceParser.parseCard(JSONObject().put("type", "energy-${it.name.lowercase()}-graph").put("title", it.name)), it) }
        activity.setContentView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            for (c in cards) addView(c, ctx.px(480f), ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        idle()
        return cards
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString().replace('\u00A0', ' ') }
    private fun drawn(card: View) = generateSequence<View>(all(card).filterIsInstance<ChartView>().single()) { v -> (v.parent as? View)?.takeIf { it !== card } }.fold(1f) { a, v -> a * v.alpha }

    @Test fun aRequestIsOnlyWatersWhileItHoldsNothingElse() {
        fun parts(vararg list: String, water: String = "L"): List<EnergyPart> {
            resources = list.toList()
            return ResourceStatistics.batches(januaryPrefs(prefs()), EnergyInfo.EMPTY, "m³", water).map { it.part }
        }
        assertEquals(listOf(EnergyPart.WATER), parts("water"))
        assertEquals(listOf(EnergyPart.ENERGY), parts("water", "heat"))
        assertEquals(listOf(EnergyPart.ENERGY), parts("heat", "water"))
        assertEquals("gas and water in one unit", listOf(EnergyPart.ENERGY), parts("gas", "water", water = "m³"))
        assertEquals("a volume unit of its own", listOf(EnergyPart.ENERGY, EnergyPart.WATER), parts("gas", "water"))
    }

    @Test fun heatKeepsItsChartWhenTheRequestItSharesWithWaterIsRefused() {
        val (heat, water) = show(EnergyGraphCardView.Kind.HEAT, EnergyGraphCardView.Kind.WATER)
        assertEquals("one request for both", 1, asked.size)
        assertTrue("${texts(heat)}", "6 kWh" in texts(heat))
        assertTrue("${texts(water)}", "40 L" in texts(water))
        refuse = { true }
        heat.collection!!.refresh()
        idle()
        assertTrue("${texts(heat)}", "6 kWh" in texts(heat))
        assertEquals(1f, drawn(heat), 0f)
        assertFalse(failed in texts(heat))
        used = mapOf("sensor.water" to 41.0, "sensor.heat" to 7.5)
        refuse = { false }
        idle(after = 31)
        assertTrue("a later answer: ${texts(heat)}", "7.5 kWh" in texts(heat))
        assertTrue("${texts(water)}", "41 L" in texts(water))
    }

    @Test fun aRefusedComparisonLeavesBothWithTodaysBars() {
        val cards = show(EnergyGraphCardView.Kind.HEAT, EnergyGraphCardView.Kind.WATER)
        refuse = { it.before() }
        cards[0].collection!!.run { setCompare(CompareMode.PREVIOUS); refresh() }
        idle()
        for ((card, total) in cards.zip(listOf("6 kWh", "40 L"))) {
            assertTrue("${texts(card)}", total in texts(card) && failed in texts(card))
            assertEquals(1f, drawn(card), 0f)
        }
        refuse = { false }
        idle(after = 31)
        for (card in cards) assertFalse("${texts(card)}", failed in texts(card))
        assertTrue(asked.last().before())
    }

    /** As before 2027.1: what's shown stays for its own period, and a card with nothing yet says why. */
    @Test fun aHomeWithOnlyWaterKeepsWhatItHasAndSaysWhenItHasNothing() {
        resources = listOf("water")
        refuse = { true }
        val water = show(EnergyGraphCardView.Kind.WATER).single()
        assertTrue("${texts(water)}", failed in texts(water))
        assertEquals("no empty chart beside it", 0f, drawn(water), 0f)
        refuse = { false }
        idle(after = 31)
        assertFalse(failed in texts(water))
        assertTrue("${texts(water)}", "40 L" in texts(water))
        assertEquals(1f, drawn(water), 0f)
        refuse = { true }
        water.collection!!.refresh()
        idle()
        assertTrue("${texts(water)}", "40 L" in texts(water) && failed !in texts(water))
        assertEquals(1f, drawn(water), 0f)
    }
}
