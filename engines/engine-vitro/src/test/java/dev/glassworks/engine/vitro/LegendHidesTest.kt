/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartLegendView
import dev.glassworks.engine.vitro.cards.ChartTips
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.panels.HistoryPanelView
import dev.glassworks.engine.vitro.panels.HistoryQuery
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The circle in a history chart's legend hides its line (`ha-chart-base`'s `_toggleDataset`, #4220). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h700dp-mdpi")
class LegendHidesTest {
    private val now = 1_765_382_400_000L // 2025-12-10T16:00:00Z
    private val store = EntityStore()
    private val opened = ArrayList<String>()
    private var stream: ((JSONObject, Boolean) -> Unit)? = null
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val ctx by lazy {
        testContext(activity, store, session = testSession(store = store, now = { now }, haConfig = { JSONObject().put("version", "2026.12.1").put("unit_system", JSONObject().put("temperature", "°C")) },
            openMoreInfo = { opened += it }, subscribeWsFresh = { _, onEvent, _ -> stream = onEvent; { } }, callWs = { _, done -> done(false, null, null) }), viewIndex = -1)
    }

    /** Jobs an earlier test in this process never let finish: they stay counted. */
    private val left = GraphWork.pending.get()

    /** Nor does this one leave any, however it ends. */
    @After fun close() {
        idle()
        ChartTips.close()
    }

    private fun idle() {
        repeat(1_000) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
            if (it > 8 && GraphWork.pending.get() <= left) return
            Thread.sleep(2)
        }
        error("the graph threads never got done")
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun chart(v: View) = all(v).filterIsInstance<ChartView>().single()
    private fun legend(v: View) = all(v).filterIsInstance<ChartLegendView>().single()

    /** The colors of the lines drawn, without the grid's. */
    private fun lines(v: View) = chart(v).builtScene!!.strokes.filter { it.clip != null }.map { it.color }
    private fun labels(v: View) = chart(v).builtScene!!.texts.map { it.text }.filter { it.first().isDigit() && ":" !in it }.map { it.replace(",", "").toDouble() }

    /** The legend's entry named [name]: its own tap is the circle's. */
    private fun entry(v: View, name: String): View =
        all(legend(v)).filterIsInstance<TextView>().single { it.text.toString() == name }.parent as View

    private fun send(first: Boolean, vararg of: Pair<String, List<Any>>) {
        stream!!(JSONObject().put("states", JSONObject().apply {
            for ((id, values) in of) put(id, JSONArray(values.mapIndexed { i, v ->
                JSONObject().put("s", if (v is JSONObject) "heat" else v.toString()).put("lu", now / 1000.0 - 3_600 * (values.size - i)).apply { if (v is JSONObject) put("a", v) }
            }))
        }), first)
        idle()
    }

    private fun sensor(id: String, name: String) = store.putLocal(EntityState(id, "20", mapOf("friendly_name" to name, "unit_of_measurement" to "°C")))

    private fun <V : View> show(view: V): V {
        activity.setContentView(FrameLayout(activity).also { it.addView(view, FrameLayout.LayoutParams(600, FrameLayout.LayoutParams.WRAP_CONTENT)) })
        idle()
        return view
    }

    private fun card(vararg ids: String) = show(HistoryGraphCardView(ctx, LovelaceParser.parseCard(
        JSONObject().put("type", "history-graph").put("hours_to_show", 6).put("entities", JSONArray(ids.toList())))))

    private fun three(): HistoryGraphCardView {
        sensor("sensor.a", "A"); sensor("sensor.b", "B"); sensor("sensor.c", "C")
        val card = card("sensor.a", "sensor.b", "sensor.c")
        send(true, "sensor.a" to listOf(20, 22, 21), "sensor.b" to listOf(24, 23, 25), "sensor.c" to listOf(900, 880, 940))
        return card
    }

    @Test fun aTapOnTheCircleHidesItsLineAndTheAxisFitsTheRest() {
        val card = three()
        val (a, b, c) = lines(card)
        assertTrue("${labels(card)}", labels(card).max() >= 900)
        entry(card, "C").performClick()
        idle()
        assertEquals(listOf(a, b), lines(card))
        assertTrue("${labels(card)}", labels(card).max() < 40)
        // A new value, for one that's hidden and one that isn't.
        send(false, "sensor.c" to listOf(950), "sensor.a" to listOf(23))
        assertEquals("it stays hidden", listOf(a, b), lines(card))
        chart(card).performClick()
        idle()
        val said = ChartTips.showing!!.words
        assertTrue(said, "A" in said && "B" in said && "C:" !in said)
        entry(card, "C").performClick()
        idle()
        assertEquals(listOf(a, b, c), lines(card))
        assertTrue(opened.isEmpty())
    }

    @Test fun aLongPressShowsOnlyItsLineAndThenAllAgain() {
        val card = three()
        val (a, b, c) = lines(card)
        entry(card, "A").performClick(); idle()
        assertEquals(listOf(b, c), lines(card))
        entry(card, "A").performLongClick(); idle()
        assertEquals("only it, though it was hidden", listOf(a), lines(card))
        entry(card, "A").performLongClick(); idle()
        assertEquals("all of them", listOf(a, b, c), lines(card))
    }

    @Test fun withEveryLineHiddenTheChartStaysWithoutAValueAxis() {
        val card = three()
        val tall = card.height
        for (name in listOf("A", "B", "C")) { entry(card, name).performClick(); idle() }
        assertTrue(lines(card).isEmpty())
        assertTrue(labels(card).isEmpty())
        assertEquals(tall, card.height)
        entry(card, "B").performClick(); idle()
        assertEquals(1, lines(card).size)
    }

    /** Each of a climate's lines has an entry of its own, whose name opens the climate; its fill has none and stays. */
    @Test fun aClimatesLinesHideOneByOne() {
        store.putLocal(EntityState("climate.x", "heat", mapOf("friendly_name" to "X", "current_temperature" to 20, "temperature" to 22)))
        val card = card("climate.x")
        send(true, "climate.x" to listOf(18, 19, 20).map { JSONObject().put("current_temperature", it).put("temperature", 22).put("hvac_action", "heating") })
        val names = all(legend(card)).filterIsInstance<TextView>().map { it.text.toString() }.filter { "temperature" in it }
        assertEquals(names.toString(), 2, names.size)
        val before = lines(card).size
        entry(card, names[1]).performClick(); idle()
        assertEquals(before - 1, lines(card).size)
        all(legend(card)).filterIsInstance<TextView>().single { it.text.toString() == names[1] }.performClick(); idle()
        assertEquals(listOf("climate.x"), opened)
        assertEquals("the name hides nothing", before - 1, lines(card).size)
    }

    @Test fun theHistoryPanelsLegendHidesTooAndAnotherRangeShowsAll() {
        sensor("sensor.a", "A"); sensor("sensor.b", "B")
        val range = "start_date=2025-12-10T10%3A00%3A00.000Z&end_date=2025-12-10T16%3A00%3A00.000Z"
        val panel = HistoryPanelView(ctx, HistoryQuery.of("/history?entity_id=sensor.a%2Csensor.b&$range", now), { }, { }, { }, false, { null }, { it.run() })
        activity.setContentView(FrameLayout(activity).also { it.addView(panel, ViewGroup.LayoutParams(1000, 700)) })
        idle()
        val both = arrayOf("sensor.a" to listOf<Any>(20, 22, 21), "sensor.b" to listOf<Any>(940, 900, 950))
        send(true, both[0], both[1])
        val (a, b) = lines(panel)
        entry(panel, "B").performClick(); idle()
        assertEquals(listOf(a), lines(panel))
        assertTrue("${labels(panel)}", labels(panel).max() < 40)
        send(false, "sensor.b" to listOf(960))
        assertEquals("new data keeps it hidden", listOf(a), lines(panel))
        entry(panel, "B").performClick(); idle()
        assertEquals(listOf(a, b), lines(panel))
    }
}
