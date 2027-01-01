/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** January's history graph has the room its charts will take, so the card under it stays where it is (#5278). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryFirstReadTest {
    private var open: FirstReadPage? = null
    private fun sensor(id: String, value: String, unit: String, device: String? = null) =
        EntityState(id, value, mapOf("friendly_name" to id.substringAfter('.'), "unit_of_measurement" to unit) + (device?.let { mapOf("device_class" to it) } ?: emptyMap()))

    private val states = listOf(
        sensor("sensor.office", "21", "°C", "temperature"), sensor("sensor.attic", "25", "°C", "temperature"),
        sensor("sensor.damp", "54", "%", "humidity"), sensor("sensor.phone", "88", "%", "battery"),
        EntityState("binary_sensor.door", "off", mapOf("friendly_name" to "Door", "device_class" to "door")),
        EntityState("lock.front", "locked", mapOf("friendly_name" to "Front")),
        EntityState("climate.hall", "heat", mapOf("friendly_name" to "Hall", "temperature" to 21, "current_temperature" to 19)),
    )

    private fun page(ids: List<String>, version: String? = "2027.1.0", density: Float = 1f, more: String = "", sections: Boolean = false, all: List<EntityState> = states, width: Int = 480): FirstReadPage {
        open?.close()
        return FirstReadPage(version, JSONObject("""{"type":"history-graph"$more}""").put("entities", JSONArray(ids)).toString(), density, width, states = all, sections = sections)
            .also { open = it }
    }

    private fun history(ids: List<String>, values: Map<String, List<String>> = emptyMap()) = JSONObject().put("states", JSONObject().apply {
        for (id in ids.distinct()) {
            val state = states.first { it.entityId == id }
            put(id, JSONArray().apply {
                (values[id] ?: listOf(state.state, state.state)).forEachIndexed { i, v ->
                    put(JSONObject().put("s", v).put("lu", (VitroClock.now() - 7_200_000L + i * 3_600_000L) / 1000.0)
                        .put("a", JSONObject(state.attributes)))
                }
            })
        }
    })

    private val FirstReadPage.card get() = all().filterIsInstance<HistoryGraphCardView>().single()
    private val FirstReadPage.waits get() = card.standIn.visibility == View.INVISIBLE
    private val FirstReadPage.streams get() = subscriptions("history/stream")
    private fun FirstReadPage.answer(history: JSONObject, statistics: Boolean = true) {
        if (statistics) subscriptions("recorder/statistics_during_period").last().event(JSONObject())
        streams.last { !it.ended }.event(history)
        idle()
    }

    @After fun close() { open?.close() }

    private val sets = listOf(
        listOf("sensor.office", "sensor.attic"), listOf("binary_sensor.door"),
        listOf("binary_sensor.door", "sensor.office", "sensor.damp", "lock.front", "sensor.phone", "sensor.office"),
        listOf("climate.hall", "sensor.damp"),
    )

    @Test fun nothingMovesAtTheWholeDensities() = nothingMoves(listOf(1f, 2f))
    @Test fun nothingMovesAtTheUnevenDensities() = nothingMoves(listOf(1.33125f, 1.5f, 2.625f))

    private fun nothingMoves(densities: List<Float>) {
        for (density in densities) for (sections in listOf(false, true)) for (ids in sets) {
            for (more in listOf("", ""","title":"Home","split_device_classes":true,"label_position":"below"""", ""","show_names":false""")) {
                val p = page(ids, density = density, sections = sections, more = more)
                p.idle(100)
                p.answer(history(ids))
                assertEquals("$ids$more at $density, sections $sections: ${p.places}", 1, p.places.size)
                assertFalse(p.waits)
                assertEquals(View.VISIBLE, p.card.standIn.visibility)
            }
        }
    }

    @Test fun narrowAndWideKeepTheirPlaceToo() {
        for (width in listOf(150, 320, 700, 1280)) {
            val p = page(sets[2], width = width, density = 1.5f)
            p.answer(history(sets[2]))
            assertEquals("$width", 1, p.places.size)
        }
    }

    @Test fun theChartsThatHeldTheRoomTakeTheHistory() {
        val ids = sets[0]
        val p = page(ids)
        assertTrue(p.waits)
        assertEquals(View.INVISIBLE, p.card.standIn.visibility)
        val charts = p.all(p.card).filterIsInstance<dev.glassworks.engine.vitro.cards.ChartView>().toList()
        p.answer(history(ids, mapOf(ids[0] to listOf("17", "23"))))
        assertEquals(charts, p.all(p.card).filterIsInstance<dev.glassworks.engine.vitro.cards.ChartView>().toList())
        assertEquals("one stream", 1, p.streams.size)
        assertEquals("one question", 1, p.subscriptions("recorder/statistics_during_period").size)
        assertFalse(p.card.room.shows)
    }

    @Test fun aStateThatChangesMeanwhileMovesNothing() {
        val ids = listOf("sensor.office", "lock.front")
        val p = page(ids)
        p.store.putLocal(sensor("sensor.office", "unavailable", "°C"))
        p.store.putLocal(EntityState("lock.front", "unavailable", emptyMap()))
        p.idle(300)
        assertEquals(1, p.places.size)
        p.answer(history(ids))
        assertEquals(1, p.places.size)
    }

    @Test fun anotherKindOfHistoryMovesOnce() {
        val p = page(listOf("sensor.office", "lock.front"))
        p.answer(history(listOf("sensor.office")).apply { getJSONObject("states").put("sensor.damp", history(listOf("sensor.damp")).getJSONObject("states").get("sensor.damp")) })
        p.idle(1_000)
        assertEquals(2, p.places.size)
    }

    @Test fun lateStatisticsDrawOnce() {
        val ids = sets[0]
        val p = page(ids)
        p.answer(history(ids), statistics = false)
        assertTrue("both draw together", p.waits)
        p.idle(600)
        assertFalse(p.waits)
        p.subscriptions("recorder/statistics_during_period").last().event(JSONObject())
        p.idle()
        assertEquals(1, p.places.size)
    }

    /** °C to °F while the dashboard stays open: one chart, and the statistics are asked for again in the new unit. */
    @Test fun anotherUnitKeepsOneChart() {
        for (version in listOf("2026.12.4", "2027.1.0")) {
            val p = page(listOf("sensor.office"), version = version)
            fun statistics() = p.subscriptions("recorder/statistics_during_period")
            fun hours(mean: Double) = JSONObject().put("sensor.office", JSONArray((1..5).map { JSONObject().put("end", VitroClock.now() - (30 - it) * 3_600_000L).put("mean", mean) }))
            fun charts() = p.all(p.card).filterIsInstance<dev.glassworks.engine.vitro.cards.ChartView>().count()
            fun says(value: String, unit: String) {
                val now = sensor("sensor.office", value, unit, "temperature")
                p.store.putLocal(now)
                p.idle()
                val row = JSONObject().put("s", value).put("lu", VitroClock.now() / 1000.0).put("a", JSONObject(now.attributes))
                p.streams.last { !it.ended }.event(JSONObject().put("states", JSONObject().put("sensor.office", JSONArray().put(row))))
                p.idle()
            }
            statistics().single().event(hours(20.0))
            p.answer(history(listOf("sensor.office")), statistics = false)
            assertEquals(version, 1, charts())
            says("22", "°C")
            assertEquals("$version: the same unit asks for nothing", 1, statistics().size)
            says("72", "°F")
            assertEquals("$version: before the new statistics", 1, charts())
            assertEquals(version, 2, statistics().size)
            says("73", "°F")
            assertEquals("$version: asked once", 2, statistics().size)
            statistics().last().event(hours(68.0))
            p.idle()
            assertEquals("$version: with them", 1, charts())
            says("74", "°F")
            assertEquals(version, 2, statistics().size)
        }
    }

    @Test fun aRefusalMovesOnceAndSaysWhy() {
        val p = page(listOf("sensor.office"))
        p.streams.single().failed(JSONObject().put("message", "Busy"))
        p.idle(600)
        assertFalse(p.waits)
        assertEquals(2, p.places.size)
        assertEquals(View.VISIBLE, p.card.standIn.visibility)
        assertTrue(p.all(p.card).filterIsInstance<TextView>().any { it.isShown && "Busy" in it.text })
    }

    @Test fun historyWaitsHalfASecondFromTheLastState() {
        val p = page(listOf("sensor.office", "sensor.attic"), all = states.take(1))
        p.idle(700)
        assertFalse(p.card.room.shows)
        p.store.putLocal(states[1])
        p.idle(400)
        assertFalse(p.card.room.shows)
        p.idle(200)
        assertTrue(p.card.room.shows)
    }

    @Test fun anEntityThatIsGoneHoldsTheRoomOfOneLine() {
        val p = page(listOf("sensor.office"), all = emptyList())
        p.store.markSnapshot(setOf("sensor.office"))
        p.idle()
        p.answer(JSONObject().put("states", JSONObject()))
        p.idle(600)
        assertFalse(p.waits)
        assertEquals(1, p.places.size)
        assertTrue(p.all(p.card).filterIsInstance<TextView>().any { it.isShown && it.text.isNotEmpty() })
    }

    @Test fun aLostConnectionKeepsTheRoomAndLaterTheCharts() {
        val ids = sets[0]
        val p = page(ids)
        p.watchers.toList().forEach { it(false) }
        p.idle(20_000)
        assertTrue(p.waits && p.card.room.shows)
        assertEquals(1, p.places.size)
        p.answer(history(ids))
        p.root.removeView(p.page)
        p.idle()
        p.root.addView(p.page)
        p.idle()
        assertFalse(p.waits)
        assertEquals(View.VISIBLE, p.card.standIn.visibility)
        assertEquals(1, p.places.size)
    }

    @Test fun aFixedSlotStaysAsItIs() {
        val p = page(sets[2], sections = true, more = ""","grid_options":{"rows":8}""")
        p.answer(history(sets[2]))
        assertEquals(1, p.places.size)
    }

    @Test fun aHiddenGraphUsesTheChartKindWhenItFirstAsks() {
        val ids = listOf("sensor.office")
        val p = page(ids, more = ""","visibility":[{"condition":"state","entity":"input_boolean.gate","state":"on"}]""")
        assertTrue(p.card.willBeExact)
        p.store.putLocal(EntityState("sensor.office", "warm", mapOf("friendly_name" to "Office")))
        p.idle()
        assertTrue(p.streams.isEmpty())
        p.store.putLocal(EntityState("input_boolean.gate", "on", emptyMap()))
        p.idle(600)
        val at = p.below()
        p.answer(history(ids, mapOf("sensor.office" to listOf("cool", "warm"))))
        assertFalse(p.waits)
        assertEquals(at, p.below())
    }

    @Test fun aHiddenCardAsksNothingAndHoldsNoTimer() {
        val p = page(sets[0], more = ""","visibility":[{"condition":"state","entity":"input_boolean.gate","state":"on"}]""")
        p.idle(20_000)
        assertTrue(p.streams.isEmpty())
        assertFalse(p.card.room.shows)
        p.store.putLocal(EntityState("input_boolean.gate", "on", emptyMap()))
        p.idle()
        assertTrue(p.waits)
        val at = p.below()
        p.answer(history(sets[0]))
        assertEquals(at, p.below())
    }

    @Test fun earlierReleasesAndAnUnknownOneAreAsBefore() {
        for (version in listOf("2026.10.0", "2026.11.3", "2026.12.4", null)) {
            val p = page(sets[0], version)
            assertFalse(p.waits)
            assertEquals(View.VISIBLE, p.card.standIn.visibility)
            assertEquals(0, p.all(p.card).filterIsInstance<dev.glassworks.engine.vitro.cards.ChartView>().count())
            p.answer(history(sets[0]))
            assertEquals(2, p.places.size)
        }
    }

    /** #4577: an earlier test's lost GraphWork job must not make FirstReadPage.idle() stall 10 s per call. */
    @Test fun anEarlierTestsLostGraphJobDoesNotStallIdle() {
        val known = graphJobsLost
        GraphWork.pending.incrementAndGet()
        try {
            val started = System.nanoTime()
            val p = page(sets[0], density = 1.5f)
            p.idle(100)
            p.answer(history(sets[0]))
            assertEquals("still waits for its own history render without moving", 1, p.places.size)
            assertFalse("own chart finished rendering", p.waits)
            p.close()
            open = null
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L
            assertTrue("finished in $elapsedMs ms instead of stalling 10 s per idle()", elapsedMs < 5_000L)
        } finally {
            GraphWork.pending.decrementAndGet()
            graphJobsLost = known
        }
    }
}
