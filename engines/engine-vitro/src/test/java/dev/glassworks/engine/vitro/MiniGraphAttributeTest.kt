/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import dev.glassworks.engine.vitro.cards.MiniGraphCardView
import dev.glassworks.engine.vitro.cards.MiniGraphLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MiniGraphAttributeTest {
    private val left = graphWorkLeft()
    private val store = EntityStore()
    private val id = "climate.study"
    private val calls = ArrayList<JSONObject>()
    private var failAt = 0
    private val ordinary = ArrayList<String>()
    private var now = 1_794_499_680_000L
    private var rows = """[
        {"s":"heat","lc":1794413280,"a":{"zones":[{"temp":19}],"target":22}},
        {"s":"heat","lc":1794413280,"lu":1794456480,"a":{"zones":[{"temp":21}],"target":22}},
        {"s":"heat","lu":1794497280,"a":{"zones":[{"temp":20}],"target":22}}
    ]"""

    private fun state(value: Any?) {
        store.putLocal(EntityState(id, "heat", mapOf("friendly_name" to "Study", "unit_of_measurement" to "ignored",
            "zones" to listOf(mapOf("temp" to value)), "target" to 22), lastUpdated = now / 1000.0))
    }

    private fun draw(more: String = "", options: String = "", value: Any? = 20): MiniGraphLayout {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        state(value)
        val ctx = VitroCardContext(
            context = activity, haBase = "http://192.0.2.1", store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { ids, _, done -> ordinary.addAll(ids); done(emptyMap()) },
            callWs = { msg, done ->
                calls += msg
                if (calls.size == failAt) done(false, null, null)
                else done(true, JSONObject("""{"$id":$rows}"""), null)
            },
            subscribeTemplate = { _, _ -> {} }, now = { now },
        )
        val raw = JSONObject("""{"type":"custom:mini-graph-card","group":true,"line_color":"#47bbee",
            "entities":[{"entity":"$id","attribute":"zones.0.temp"}$more]$options}""")
        if (!raw.has("show")) raw.put("show", JSONObject("""{"icon":false,"points":true}"""))
        val card = MiniGraphCardView(ctx, LovelaceParser.parseCard(raw))
        activity.setContentView(card)
        awaitGraphWork(left)
        val w = (416 * card.resources.displayMetrics.density).roundToInt()
        card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, w, card.measuredHeight)
        return card.getChildAt(0) as MiniGraphLayout
    }

    @Test fun onlyGraphedAttributesAskForFullRowsOncePerEntity() {
        val l = draw(""",{"entity":"$id","attribute":"target","unit":"K","show_state":true},"sensor.study",
            {"entity":"climate.hall","attribute":"target","show_graph":false}""")
        assertEquals(listOf("sensor.study"), ordinary)
        val msg = calls.single()
        assertEquals("history/history_during_period", msg.getString("type"))
        assertEquals("""["$id"]""", msg.getJSONArray("entity_ids").toString())
        for (key in listOf("minimal_response", "no_attributes", "significant_changes_only")) assertFalse(msg.getBoolean(key))
        assertEquals(now - 86_400_000, Instant.parse(msg.getString("start_time")).toEpochMilli())
        assertEquals("22", l.secondary.single().value.text.toString())
        assertEquals("K", l.secondary.single().uom.text.toString())
    }

    @Test fun attributeChangesKeepTheirOwnTimeAndExtendTheHistory() {
        val l = draw(options = """, "show":{"icon":false,"extrema":true}""")
        assertEquals(listOf("19", "21"), l.info.map { it.value.text.toString() })
        assertTrue(l.info.first().time.text != l.info.last().time.text)
        val before = now
        now += 30_000
        rows = """[{"s":"heat","lu":1794499679,"a":{"zones":[{"temp":20}]}},
            {"s":"heat","lc":1794413280,"lu":1794499710,"a":{"zones":[{"temp":24}]}}]"""
        state(24)
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
        awaitGraphWork(left)
        assertEquals("24", l.primary!!.value.text.toString())
        assertEquals(2, calls.size)
        assertTrue(Instant.parse(calls.last().getString("start_time")).toEpochMilli() in before - 61_000..before)
        assertEquals(listOf("19", "24"), l.info.map { it.value.text.toString() })
    }

    @Test fun liveNullIsZeroButMissingAndUnmappedTextAreNaN() {
        val l = draw(value = null)
        assertEquals("0", l.primary!!.value.text.toString())
        state("idle")
        ShadowLooper.idleMainLooper()
        assertEquals("NaN", l.primary!!.value.text.toString())
        store.putLocal(EntityState(id, "heat", emptyMap()))
        ShadowLooper.idleMainLooper()
        assertEquals("NaN", l.primary!!.value.text.toString())
    }

    @Test fun aMissingPathNullAndTextProduceNoHistoryEvenWhenTheEntityStateIsNumeric() {
        rows = """[{"s":"10","lc":1794413280,"a":{}},
            {"s":"11","lu":1794456480,"a":{"zones":[{"temp":null}]}},
            {"s":"12","lu":1794456500,"a":{"zones":[{"temp":"idle"}]}}]"""
        val l = draw(value = "idle")
        assertEquals("NaN", l.primary!!.value.text.toString())
        assertTrue(l.spinner != null)
    }

    @Test fun theLiveLabelReplacesCommasButHistoryUsesTheNumericPrefix() {
        rows = """[{"s":"heat","lc":1794413280,"a":{"zones":[{"temp":"20,5"}]}},
            {"s":"heat","lu":1794456480,"a":{"zones":[{"temp":"21.5 C"}]}}]"""
        val l = draw(options = """, "show":{"icon":false,"extrema":true,"average":true}""", value = "20,5")
        assertEquals("20.5", l.primary!!.value.text.toString())
        // Graph points use parseFloat. utils.js compares Number(state), then main.js formats the winning raw state.
        assertEquals(listOf("20.5", "NaN", "20.5"), l.info.map { it.value.text.toString() })
    }

    @Test fun aMapSeesTheAttributeBeforeTheHistoryIsFiltered() {
        rows = """[{"s":"heat","lc":1794413280,"a":{"zones":[{"temp":"idle"}]}},
            {"s":"heat","lu":1794456480,"a":{"zones":[{"temp":"busy"}]}},
            {"s":"heat","lu":1794456500,"a":{"zones":[{"temp":null}]}},
            {"s":"heat","lu":1794456600,"a":{}}]"""
        val l = draw(options = """, "state_map":["idle",{"value":"busy","label":"Heating"}],"unit":"X",
            "show":{"icon":false,"extrema":true}""", value = "busy")
        assertEquals("Heating", l.primary!!.value.text.toString())
        assertEquals("X", l.primary!!.uom.text.toString())
        assertEquals(listOf("idle X", "Heating X"), l.info.map { it.value.text.toString() })
    }

    @Test fun aSingletonArrayIsANumberAndNotAStateMapKey() {
        rows = """[{"s":"heat","lc":1794413280,"a":{"zones":[{"temp":[21]}]}}]"""
        val l = draw(options = """, "state_map":["21"],"show":{"icon":false,"extrema":true,"points":true}""", value = listOf(21))
        assertEquals("21", l.primary!!.value.text.toString())
        assertTrue(l.spinner == null)
        assertEquals(21.0, l.chart.hit(l.chart.width / 22f, l.chart.height * .9f)?.value)
        assertEquals(listOf("21", "21"), l.info.map { it.value.text.toString() })
    }

    @Test fun anArrayWithTwoValuesHasANumericPrefixButNoNumericLabel() {
        rows = """[{"s":"heat","lc":1794413280,"a":{"zones":[{"temp":[20,5]}]}}]"""
        val l = draw(options = """, "show":{"icon":false,"extrema":true,"points":true}""", value = listOf(20, 5))
        assertEquals("NaN", l.primary!!.value.text.toString())
        assertTrue(l.spinner == null)
        assertEquals(20.0, l.chart.hit(l.chart.width / 22f, l.chart.height * .9f)?.value)
        assertEquals(listOf("NaN", "NaN"), l.info.map { it.value.text.toString() })
    }

    @Test fun anUnmappedPrefixIsNotAnIndexIntoTheStateMap() {
        rows = """[{"s":"heat","lc":1794413280,"a":{"zones":[{"temp":"1 W"}]}}]"""
        val l = draw(options = """, "state_map":["idle","hot"],"show":{"icon":false,"extrema":true}""", value = "1 W")
        assertEquals("1", l.primary!!.value.text.toString())
        assertEquals(listOf("1", "1"), l.info.map { it.value.text.toString() })
    }

    @Test fun aFailedThirdDayKeepsTheSpinnerUntilTheWholeReadSucceeds() {
        failAt = 3
        val l = draw(options = """, "hours_to_show":168, "show":{"icon":false,"extrema":true}""")
        assertEquals(3, calls.size)
        assertTrue(l.spinner != null)
        now += 30_000
        state(21)
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
        awaitGraphWork(left)
        assertEquals(10, calls.size)
        assertTrue(l.spinner == null)
        assertEquals(listOf("19", "21"), l.info.map { it.value.text.toString() })
    }

    @Test fun aWeekIsReadOneDayAtATime() {
        val l = draw(options = """, "hours_to_show":168, "show":{"icon":false,"extrema":true}""")
        assertEquals(7, calls.size)
        for ((i, msg) in calls.withIndex()) {
            val start = Instant.parse(msg.getString("start_time")).toEpochMilli()
            val end = Instant.parse(msg.getString("end_time")).toEpochMilli()
            assertEquals(now - (7 - i) * 86_400_000L - if (i == 0) 0 else 1000, start)
            assertTrue(end - start <= 86_461_000)
        }
        assertEquals(listOf("19", "21"), l.info.map { it.value.text.toString() })
    }

    @Test fun groupedTemperatureAtFiveDensities() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("${dpi}dpi")
            val l = draw()
            assertEquals("20", l.primary!!.value.text.toString())
            assertEquals("", l.primary!!.uom.text.toString())
            val dp = l.resources.displayMetrics.density
            assertTrue(kotlin.math.abs(l.chart.top - (95.828125 * dp).roundToInt()) <= 1)
            assertTrue(kotlin.math.abs(l.height - (179.015625 * dp).roundToInt()) <= 1)
        }
    }
}
