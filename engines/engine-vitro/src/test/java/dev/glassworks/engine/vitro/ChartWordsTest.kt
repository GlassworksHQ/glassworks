/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import dev.glassworks.engine.vitro.cards.HaHistoryLines
import dev.glassworks.engine.vitro.cards.HaLineChart
import dev.glassworks.engine.vitro.cards.HaTimelineChart
import dev.glassworks.engine.vitro.cards.LineEntity
import dev.glassworks.engine.vitro.cards.LineState
import dev.glassworks.engine.vitro.cards.LineUnit
import dev.glassworks.engine.vitro.cards.StatisticsChartData
import dev.glassworks.engine.vitro.cards.TimelineRow
import dev.glassworks.engine.vitro.cards.TimelineState
import dev.glassworks.engine.vitro.cards.stateHistoryLineSpec
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the history and statistics charts write and how they show statistics (#3786, #3787, #3788, #3789). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class ChartWordsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val ctx by lazy { testContext(activity, EntityStore()) }

    @After fun english() = HaText.reset()

    private fun german() = javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/locale/strings-de.json")!!.use { s ->
        val o = JSONObject(s.reader().readText())
        HaText.install("de", o.keys().asSequence().associateWith { o.getString(it) })
    }

    private fun names(id: String, state: String, attributes: String): List<String> {
        val states = List(2) { LineState(state, 1_000.0 * it, JSONObject(attributes)) }
        return HaHistoryLines.series(LineEntity(id, "Flur", states), 5_000.0, 5_000.0, "Flur", null, true, ThemeResolver.resolve(ThemeCatalog(), true), intArrayOf(0), null).map { it.name }
    }

    @Test
    fun theLinesOfAClimateOrHumidifierAreNamedInTheUsersLanguage() {
        german()
        fun de(key: String, mode: String = "") = HaText.ui(key, "name" to "Flur", "mode" to mode)
        assertEquals(
            listOf(de("ui.card.climate.current_temperature"), de("ui.card.climate.heating"), de("ui.card.climate.target_temperature_entity")),
            names("climate.a", "heat", """{"current_temperature": 20, "temperature": 21, "hvac_action": "heating"}"""),
        )
        assertEquals(
            listOf(de("ui.card.climate.current_temperature"), de("ui.card.climate.target_temperature_mode", HaText.ui("ui.card.climate.high")),
                de("ui.card.climate.target_temperature_mode", HaText.ui("ui.card.climate.low"))),
            names("water_heater.a", "eco", """{"current_temperature": 20, "target_temp_high": 24, "target_temp_low": 18}"""),
        )
        assertEquals(
            listOf(de("ui.card.humidifier.target_humidity_entity"), de("ui.card.humidifier.current_humidity_entity"), de("ui.card.humidifier.humidifying")),
            names("humidifier.a", "on", """{"humidity": 50, "current_humidity": 40, "action": "humidifying"}"""),
        )
        assertEquals("not the English one", false, de("ui.card.climate.current_temperature") == "Flur current temperature")
    }

    private fun statistics(typeNames: Map<String, String>) = StatisticsChartData.build(StatisticsChartData.Input(
        ids = listOf("sensor.a"), result = JSONObject("""{"sensor.a": [{"start": 0, "end": 3600000, "mean": 5}, {"start": 3600000, "end": 7200000, "mean": 6}]}"""),
        statTypes = listOf("mean"), hideLegend = false, names = mapOf("sensor.a" to "Flur"), current = emptyMap(), statUnits = emptyMap(), unit = null,
        colors = listOf(Color.RED), nowMs = 7_200_000, minYAxis = null, maxYAxis = null, fitYData = false, typeNames = typeNames,
    )).legend.map { it.name }

    @Test
    fun oneStatisticsLegendNamesItsTypeInTheUsersLanguage() {
        assertEquals(listOf("Flur (Mittelwert)"), statistics(mapOf("mean" to "Mittelwert")))
        assertEquals("before HA's words", listOf("Flur (mean)"), statistics(emptyMap()))
    }

    private val hour = 3_600_000.0

    /** The strokes of the one series: its color and how far its clip goes, px. */
    private fun strokes(states: List<LineState>, stats: List<LineState>?): List<Pair<Int, Pair<Float, Float>>> {
        val unit = LineUnit("°C", mutableListOf(LineEntity("sensor.a", "A", states, stats)), null)
        val spec = stateHistoryLineSpec(ctx, unit, 0L, (10 * hour).toLong(), 400.0, emptyMap(), mapOf("sensor.a" to Color.RED), true, null, null, null, false).first
        return HaLineChart.scene(spec, 400f, ctx, 200f).strokes.filter { it.color or (0xFF shl 24) == Color.RED }.map { it.color to (it.clip!!.left to it.clip!!.right) }
    }

    @Test
    fun aLineFromStatisticsIsHalfTransparentUpToTheFirstState() {
        fun at(vararg h: Int) = h.map { LineState("${20 + it}", it * hour) }
        val whole = strokes(at(0, 5, 9), null).single()
        assertEquals(Color.RED, whole.first)
        val (old, new) = strokes(at(5, 9), at(1, 2, 3, 4))
        assertEquals("half opacity", 128.0, Color.alpha(old.first).toDouble(), 1.0)
        assertEquals(Color.RED, new.first)
        assertEquals("one ends where the other starts", old.second.second, new.second.first)
        assertEquals("both together are the whole", whole.second, old.second.first to new.second.second)
        val middle = whole.second.let { (it.first + it.second) / 2 }
        assertEquals("cut at the first state, half way", middle, old.second.second, 2f)
        assertEquals("nothing but statistics", 128.0, strokes(emptyList(), at(1, 2, 3)).single().let { Color.alpha(it.first).toDouble() }, 1.0)
    }

    @Test
    fun aWideCardsTimelineNamesGetMoreRoom() {
        val row = TimelineRow("binary_sensor.a", "A very long name for a sensor in the hall upstairs", listOf(TimelineState("on", "On", 0.0)))
        assertEquals(105f, HaTimelineChart.labelWidth(listOf(row), emptyMap()))
        // ECharts cuts it with three dots, and the bars start 8 px after what's left of it (#3788, GeckoView).
        assertEquals("Occupancy in the large office up...", HaTimelineChart.truncated("Occupancy in the large office upstairs", 185f))
        assertEquals("Short", HaTimelineChart.truncated("Short", 185f))
        assertEquals(185f, HaTimelineChart.labelWidth(listOf(row), emptyMap(), narrow = false))
        for ((narrow, room) in listOf(true to 105f, false to 185f)) {
            val texts = HaTimelineChart.scene(listOf(row), emptyMap(), 0L, 1_000_000L, 0f, 600f, ctx, narrow = narrow).texts.map { it.text }
            assertTrue("$room: $texts", HaTimelineChart.truncated(row.name, room) in texts && row.name !in texts)
        }
    }
}
