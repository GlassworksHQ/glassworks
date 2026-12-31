/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.ChartTapWords
import dev.glassworks.engine.vitro.cards.ChartTips
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.ChartZoom
import dev.glassworks.engine.vitro.cards.HaLineChart
import dev.glassworks.engine.vitro.cards.HaTimelineChart
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.cards.HistoryLineWords
import dev.glassworks.engine.vitro.cards.LineEntity
import dev.glassworks.engine.vitro.cards.LineState
import dev.glassworks.engine.vitro.cards.LineUnit
import dev.glassworks.engine.vitro.cards.MoreInfoHistoryView
import dev.glassworks.engine.vitro.cards.StatisticsChartData
import dev.glassworks.engine.vitro.cards.StatisticsGraphCardView
import dev.glassworks.engine.vitro.cards.StatisticsWords
import dev.glassworks.engine.vitro.cards.TimelineBars
import dev.glassworks.engine.vitro.cards.TimelineRow
import dev.glassworks.engine.vitro.cards.TimelineState
import dev.glassworks.engine.vitro.cards.TimelineWords
import dev.glassworks.engine.vitro.cards.linesShown
import dev.glassworks.engine.vitro.cards.nearestTime
import dev.glassworks.engine.vitro.cards.onTapAt
import dev.glassworks.engine.vitro.cards.outlinesMade
import dev.glassworks.engine.vitro.cards.stateHistoryLineSpec
import dev.glassworks.engine.vitro.cards.under
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.panels.HistoryPanelView
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.HistoryZoom
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.util.TimeZone

/** The box a tap on a history or statistics chart shows (#3790): its words, where it goes, and how long it stays. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h700dp-mdpi")
class ChartTapsTest {
    /** 2025-12-10 10:00 in Chicago. */
    private val now = 1_765_382_400_000L
    private val hour = 3_600_000L
    private var version = "2026.12.1"
    private val opened = ArrayList<String>()
    private val store = EntityStore()
    private var stream: ((JSONObject, Boolean) -> Unit)? = null
    private var statistics = JSONObject()
    private val zone = TimeZone.getDefault()
    private val left = graphWorkLeft()
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val ctx: VitroCardContext by lazy {
        testContext(activity, store, session = testSession(store = store, now = { now }, haConfig = { JSONObject().put("version", version) },
            openMoreInfo = { opened += it }, subscribeWsFresh = { _, onEvent, _ -> stream = onEvent; { } },
            callWs = { msg, done -> if (msg.optString("type") == "recorder/statistics_during_period") done(true, statistics, null) else done(false, null, null) }), viewIndex = -1)
    }

    @Before fun chicago() = zone("America/Chicago")

    @After fun home() {
        try {
            awaitGraphWork(left)
        } finally {
            ChartTips.close()
            HaLocale.set(FrontendLocale(), notify = false)
            zone(zone.id)
        }
    }

    private fun zone(id: String) {
        TimeZone.setDefault(TimeZone.getTimeZone(id))
        HaLocale.deviceZoneChanged(null)
    }

    private fun sensor(id: String, name: String, unit: String = "°C", state: String = "20", more: Map<String, Any?> = emptyMap()) =
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to name, "unit_of_measurement" to unit) + more))

    private fun spaced(s: String) = s.replace('\u00A0', ' ').replace('\u202F', ' ')
    private fun said(t: ChartTapWords.Tapped?): String? = t?.tip?.words?.let(::spaced)

    // --- the words -----------------------------------------------------------------------------------------------

    private fun entity(id: String, name: String, vararg states: Pair<Double, String>, stats: List<Pair<Double, String>>? = null) =
        LineEntity(id, name, states.map { (h, s) -> LineState(s, now - h * hour) }, stats?.map { (h, s) -> LineState(s, now - h * hour) })

    /** What's said [hoursAgo] on a chart of the last [hours]. */
    private fun history(hoursAgo: Double, vararg of: LineEntity, hours: Int = 4, unit: String = "°C", names: Boolean = true): ChartTapWords.Tapped? {
        val u = LineUnit(unit, of.toMutableList())
        val spec = stateHistoryLineSpec(ctx, u, now - hours * hour, now, 600.0, emptyMap(), emptyMap(), names, null, null, null, false).first
        val scene = HaLineChart.scene(spec, 600f, ctx)
        return HistoryLineWords(ctx, u, spec).at(scene, scene.xOf(now - hoursAgo * hour), 100f)
    }

    @Test fun aLineChartSaysEverySeriesAtTheNearestPoint() {
        sensor("sensor.in", "Inside")
        sensor("sensor.out", "Outside")
        val inside = entity("sensor.in", "Inside", 4.0 to "20.5", 2.0 to "21", 1.0 to "21.25")
        val outside = entity("sensor.out", "Outside", 4.0 to "3", 3.0 to "4.5")
        assertEquals("December 10, 2025 at 8:00:00 AM\nInside: 21 °C\nOutside: 4.5 °C", said(history(2.1, inside, outside)))
        assertEquals("the last value before it", "December 10, 2025 at 7:00:00 AM\nInside: 20.5 °C\nOutside: 4.5 °C", said(history(2.8, inside, outside)))
    }

    @Test fun theTimeIsInTheUsersFormatAndZone() {
        sensor("sensor.in", "Inside")
        val inside = entity("sensor.in", "Inside", 4.0 to "1020.5", 2.0 to "1021.5")
        HaLocale.set(FrontendLocale(timeFormat = "24", numberFormat = "decimal_comma"), notify = false)
        zone("Asia/Kolkata")
        assertEquals("December 10, 2025 at 19:30:00\nInside: 1.021,5 °C", said(history(2.0, inside)))
    }

    @Test fun anEntityThatWentAwayHasTheChartsUnit() {
        assertEquals("December 10, 2025 at 8:00:00 AM\nGone: 7.25 °C", said(history(2.0, entity("sensor.gone", "Gone", 4.0 to "1", 2.0 to "7.25"))))
    }

    @Test fun aGapSaysTheLastNumberBeforeIt() {
        sensor("sensor.in", "Inside")
        sensor("sensor.out", "Outside")
        val inside = entity("sensor.in", "Inside", 4.0 to "20", 3.0 to "unavailable", 0.0 to "22")
        val outside = entity("sensor.out", "Outside", 4.0 to "3", 2.0 to "4")
        // The line goes on to where the value was lost, between the two numbers around the gap, as Home Assistant draws it.
        assertEquals("December 10, 2025 at 8:00:00 AM\nInside: 20.5 °C\nOutside: 4 °C", said(history(2.0, inside, outside)))
    }

    @Test fun aSeriesWithStatisticsNamesItsSource() {
        sensor("sensor.in", "Inside")
        val inside = entity("sensor.in", "Inside", 2.0 to "21", 1.0 to "22", stats = listOf(4.0 to "19", 3.0 to "20"))
        val before = said(history(3.0, inside))!!
        assertTrue(before, before.startsWith("December 10, 2025 at 7:00:00 AM\nInside: 20 °C\n     Source: Long term statistics"))
        val after = said(history(1.0, inside))!!
        assertTrue(after, after.startsWith("December 10, 2025 at 9:00:00 AM\nInside: 22 °C\n     Source: History"))
    }

    @Test fun aClimatesFillIsntSaid() {
        store.putLocal(EntityState("climate.hall", "heat", mapOf("friendly_name" to "Hall")))
        fun state(h: Double, current: Double) = LineState("heat", now - h * hour, JSONObject().put("current_temperature", current).put("temperature", 21).put("hvac_action", "heating"))
        val said = said(history(2.0, LineEntity("climate.hall", "Hall", listOf(state(4.0, 19.0), state(2.0, 20.5)))))!!.lines()
        assertEquals(said.toString(), 3, said.size)
        assertTrue(said[1], said[1].endsWith(": 20.5"))
        assertTrue(said[2], said[2].endsWith(": 21"))
    }

    @Test fun aLineMarksThePointThatsSaid() {
        sensor("sensor.in", "Inside")
        val t = history(2.1, entity("sensor.in", "Inside", 4.0 to "20", 2.0 to "21"))!!
        val line = t.marks.strokes.single()
        assertEquals(ctx.theme.color("info-color"), line.color)
        assertEquals(listOf(4f, 2f), line.dash!!.toList())
        assertEquals(false, t.level)
        val dot = android.graphics.RectF().also { @Suppress("DEPRECATION") t.marks.fills.single().path.computeBounds(it, true) }
        assertEquals("a dot 6 px wide on it", 6f, dot.width(), 0.1f)
    }

    @Test fun onlyTheLinesWithAPointThereAreBrighter() {
        sensor("sensor.in", "Inside")
        sensor("sensor.out", "Outside")
        val t = history(2.0, entity("sensor.in", "Inside", 4.0 to "20", 2.0 to "21"), entity("sensor.out", "Outside", 4.0 to "3"))!!
        val color = t.tip.parts[0].rows[1].color!!
        assertEquals(setOf(color), t.marks.lit)
        val other = t.tip.parts[0].rows[2].color!!
        assertEquals(other, t.marks.lift(other))
        assertEquals("0x4269d0 as ECharts lifts it", 0x7F4873E4, ChartScene().apply { lit = setOf(0xFF4269D0.toInt()) }.lift(0x7F4269D0))
    }

    /** `Z2_EMPHASIS_LIFT`: the touched line comes over the others, the pointer over all of them. */
    @Test fun aTouchedLineIsOnTop() {
        fun line(color: Long) = ChartScene.Stroke(android.graphics.Path(), color.toInt(), 1.5f, null)
        val (blue, yellow, grid) = listOf(line(0xFF4269D0), line(0xFFF4BD4A), line(0xFF333333))
        val scene = ChartScene().apply { stroke(grid); stroke(blue); stroke(yellow) }
        val pointer = ChartScene.Stroke(android.graphics.Path(), 0xFF039BE5.toInt(), 1f, null, floatArrayOf(4f, 2f))
        assertEquals(listOf(grid, yellow, blue, pointer), ChartScene().apply { lit = setOf(blue.color); stroke(pointer) }.over(scene))
        val bar = ChartScene.Rect(android.graphics.RectF(), 0xFF444444.toInt())
        val between = ChartScene().apply { stroke(blue); rect(bar); stroke(yellow); stroke(grid) }
        assertEquals("both: over the rest, in their own order", listOf(bar, grid, blue, yellow), ChartScene().apply { lit = setOf(blue.color, yellow.color) }.over(between))
        assertEquals("none", scene.order, ChartScene().over(scene))
    }

    /** zrender's `findHover` with a finger's 44 px: the topmost line at the nearest place around it, no farther than 20 px. */
    @Test fun theLineUnderTheFingerIsTouchedToo() {
        fun level(y: Float, color: Long, dash: FloatArray? = null) =
            ChartScene.Stroke(android.graphics.Path().apply { moveTo(0f, y); lineTo(300f, y) }, color.toInt(), 1.5f, null, dash)
        val (blue, yellow) = listOf(0xFF4269D0.toInt(), 0xFFF4BD4A.toInt())
        val scene = ChartScene().apply {
            plotted(android.graphics.RectF(0f, 0f, 300f, 200f), 0.0, 1.0)
            stroke(level(100f, 0xFF4269D0)); stroke(level(130f, 0xFFF4BD4A)); stroke(level(60f, 0xFF333333)); stroke(level(150f, 0xFF4269D0)); stroke(level(150f, 0xFFF4BD4A))
        }
        fun at(y: Float) = scene.under(150f, y, listOf(blue, yellow))
        assertEquals("on it", blue, at(101f))
        assertEquals("nearer to it", blue, at(112f))
        assertEquals("nearer to the other", yellow, at(119f))
        assertEquals("the one on top", yellow, at(150f))
        assertEquals("within 20 px and half the line", blue, at(78f))
        assertEquals("farther", null, at(76f))
        assertEquals("a grid line isn't one of them", null, at(60f))
        val area = ChartScene().apply {
            plotted(android.graphics.RectF(0f, 0f, 300f, 200f), 0.0, 1.0)
            fill(ChartScene.Fill(android.graphics.Path().apply { addRect(0f, 100f, 300f, 200f, android.graphics.Path.Direction.CW) }, 0x334269D0, null))
        }
        assertEquals("in the area under it", 0x334269D0, area.under(150f, 180f, listOf(blue)))
    }

    /** The one under the finger has no point at that time: brighter all the same, and the two stay as they were. */
    @Test fun aLineWithoutAPointIsBrighterUnderTheFinger() {
        sensor("sensor.in", "Inside")
        sensor("sensor.out", "Outside")
        val u = LineUnit("°C", mutableListOf(entity("sensor.in", "Inside", 4.0 to "20", 2.0 to "21"), entity("sensor.out", "Outside", 4.0 to "3")))
        val spec = stateHistoryLineSpec(ctx, u, now - 4 * hour, now, 600.0, emptyMap(), emptyMap(), true, null, null, null, false).first
        val scene = HaLineChart.scene(spec, 600f, ctx)
        val words = HistoryLineWords(ctx, u, spec)
        val (inside, outside) = spec.linesShown().map { it.color }
        val x = scene.xOf(now - 2.0 * hour)
        assertEquals(setOf(inside, outside), words.at(scene, x, scene.yOf!!(3.0).toFloat())!!.marks.lit)
        assertEquals(setOf(inside), words.at(scene, x, scene.yOf!!(21.0).toFloat())!!.marks.lit)
    }

    /** A drag along a chart asks this for every move: no line is outlined where each has a point, and is touched, already. */
    @Test fun noLineIsLookedForWhereAllAreTouched() {
        sensor("sensor.in", "Inside")
        sensor("sensor.out", "Outside")
        val inside = entity("sensor.in", "Inside", 4.0 to "20", 2.0 to "21")
        val before = outlinesMade
        assertEquals(2, history(2.0, inside, entity("sensor.out", "Outside", 4.0 to "3", 2.0 to "4"))!!.marks.lit.size)
        assertEquals(before, outlinesMade)
        history(2.0, inside, entity("sensor.out", "Outside", 4.0 to "3"))
        assertTrue("one without a point: looked for", outlinesMade > before)
    }

    /** ECharts' `_changePolyState`: the area under a touched line is brighter as well, as see-through as it was. */
    @Test fun aTouchedLinesAreaIsBrighterToo() {
        fun drawn(color: Int, lit: Int): Int = android.graphics.Bitmap.createBitmap(10, 10, android.graphics.Bitmap.Config.ARGB_8888).also {
            val area = ChartScene.Fill(android.graphics.Path().apply { addRect(0f, 0f, 10f, 10f, android.graphics.Path.Direction.CW) }, color, null)
            ChartScene.paint(android.graphics.Canvas(it), area, android.graphics.Paint(), ChartScene().apply { this.lit = setOf(lit) })
        }.getPixel(5, 5)
        assertEquals(0xFF4873E4.toInt(), drawn(0xFF4269D0.toInt(), 0xFF4269D0.toInt()))
        assertEquals("another line's", 0xFF4269D0.toInt(), drawn(0xFF4269D0.toInt(), 0xFFF4BD4A.toInt()))
        assertEquals(0x33, Color.alpha(drawn(0x334269D0, 0xFF4269D0.toInt())))
    }

    /** Only the bar that's touched is brighter, by the tenth ECharts lifts it. */
    @Test fun aTouchedBarIsBrighter() {
        val t = timeline()
        val plot = t.scene.plot!!
        val x = plot.left + plot.width() * 0.25f
        val y = t.scene.rects.first().rect.centerY()
        val bar = t.words.at(t.scene, x, y)!!.marks.litBar!!
        assertTrue(bar.rect.contains(x, y))
        fun drawn(item: ChartScene.Rect, over: ChartScene?): Int = android.graphics.Bitmap.createBitmap(1000, 200, android.graphics.Bitmap.Config.ARGB_8888).also {
            ChartScene.paint(android.graphics.Canvas(it), item, android.graphics.Paint(), over)
        }.getPixel(item.rect.centerX().toInt(), item.rect.centerY().toInt())
        val over = ChartScene().apply { litBar = bar }
        val plain = drawn(bar, null)
        for (part in listOf<(Int) -> Int>(Color::red, Color::green, Color::blue)) assertEquals(minOf(255, (part(plain) * 1.1).toInt()), part(drawn(bar, over)))
        val other = t.scene.rects.first { it !== bar }
        assertEquals("the others stay", drawn(other, null), drawn(other, over))
    }

    /** A week with a value a minute: ECharts has only the points the chart has room for (`downSampleLineData`). */
    @Test fun aLongHistorySaysADrawnPointAndTheOthersTheirLastValueBeforeIt() {
        sensor("sensor.in", "Inside")
        sensor("sensor.out", "Outside")
        val minutes = 7 * 24 * 60
        val busy = LineEntity("sensor.in", "Inside", (minutes downTo 1).map { LineState((it % 50).toString(), now - it * 60_000.0) })
        // Every value its own, so a wrong one shows.
        val rare = LineEntity("sensor.out", "Outside", (minutes / 7 downTo 1).map { LineState(it.toString(), now - it * 7 * 60_000.0 + 1_000) })
        val u = LineUnit("°C", mutableListOf(busy, rare))
        val spec = stateHistoryLineSpec(ctx, u, now - minutes * 60_000L, now, 600.0, emptyMap(), emptyMap(), true, null, null, null, false).first
        val scene = HaLineChart.scene(spec, 600f, ctx)
        val drawn = spec.lines.flatMap { it.xs.toList() }.toSet()
        assertTrue("${drawn.size} of $minutes", drawn.size < minutes / 2)
        for (part in 1..9) {
            val x = scene.plot!!.left + scene.plot!!.width() * part / 10
            val tapped = HistoryLineWords(ctx, u, spec).at(scene, x, 100f)!!
            val time = drawn.minByOrNull { kotlin.math.abs(it - scene.timeAt(x)) }!!
            val lines = said(tapped)!!.lines()
            assertEquals(spaced(dev.glassworks.engine.vitro.data.HaFormat.formatDateTimeWithSeconds(time.toLong())), lines[0])
            for ((entity, line) in listOf(busy, rare).zip(lines.drop(1))) {
                val last = entity.states.last { it.lastChanged <= time }
                assertEquals("${entity.name} at $time", "${entity.name}: ${last.state} °C", line.replace(",", ""))
            }
        }
    }

    @Test fun nothingIsSaidOutsideThePlot() {
        sensor("sensor.in", "Inside")
        val u = LineUnit("°C", mutableListOf(entity("sensor.in", "Inside", 4.0 to "20")))
        val spec = stateHistoryLineSpec(ctx, u, now - 4 * hour, now, 600.0, emptyMap(), emptyMap(), true, null, null, null, false).first
        val scene = HaLineChart.scene(spec, 600f, ctx)
        val words = HistoryLineWords(ctx, u, spec)
        assertNull(words.at(scene, 2f, 100f))
        assertNull(words.at(scene, 300f, scene.plot!!.bottom + 5f))
        assertTrue(said(words.last(scene))!!.endsWith("Inside: 20 °C"))
    }

    @Test fun theNearestPointIsTheEarlierOfTwoAsNear() {
        val of = listOf(doubleArrayOf(0.0, 10.0), doubleArrayOf(4.0, Double.NaN))
        assertEquals(4.0, nearestTime(of, 5.0)!!, 0.0)
        assertEquals("7 is as near to 4 as to 10", 4.0, nearestTime(of, 7.0)!!, 0.0)
        assertEquals(10.0, nearestTime(of, 7.5)!!, 0.0)
        assertNull(nearestTime(listOf(DoubleArray(0)), 1.0))
    }

    private val rows = listOf(
        TimelineRow("lock.front", "Front door", listOf(TimelineState("locked", "Locked", (now - 4 * hour).toDouble()), TimelineState("unlocked", "Unlocked", now - 1.5 * hour))),
        TimelineRow("binary_sensor.motion", "Hall motion", listOf(TimelineState("on", "Detected", (now - 2 * hour).toDouble()))),
    )

    private class Timeline(val scene: ChartScene, val words: TimelineWords) {
        /** The middle of the bar of row [i] of two. */
        fun row(i: Int) = scene.plot!!.let { it.top + it.height() / 2 * (i + 0.5f) }
    }

    private fun timeline(inside: Boolean = false, names: Boolean = true, zoom: ChartZoom = ChartZoom.WHOLE): Timeline {
        store.putLocal(EntityState("lock.front", "unlocked", emptyMap()))
        store.putLocal(EntityState("binary_sensor.motion", "on", emptyMap()))
        val bars = TimelineBars(ctx, rows, now - 4 * hour, now)
        val scene = HaTimelineChart.scene(rows, emptyMap(), now - 4 * hour, now, 40f, 600f, ctx, names, inside, zoom = zoom, bars = bars)
        return Timeline(scene, TimelineWords(ctx, rows, bars, showNames = names, insideLabels = inside))
    }

    @Test fun aTimelineSaysTheBarThatsTapped() {
        val t = timeline()
        val y = t.row(0)
        val said = t.words.at(t.scene, t.scene.xOf(now - 3.0 * hour), y)!!
        assertEquals("Front door\nLocked\nDecember 10, 2025 at 6:00:00 AM\nDecember 10, 2025 at 8:30:00 AM\nDuration: 2:30:00", said(said))
        assertTrue(said.level)
        assertEquals("Unlocked", said(t.words.at(t.scene, t.scene.xOf(now - 1.0 * hour), y))!!.lines()[1])
        assertNull("between two rows", t.words.at(t.scene, t.scene.xOf(now - 1.0 * hour), (t.row(0) + t.row(1)) / 2))
        assertNull("before its first state", t.words.at(t.scene, t.scene.xOf(now - 3.0 * hour), t.row(1)))
        assertEquals("without names", "Locked", said(timeline(names = false).let { it.words.at(it.scene, it.scene.xOf(now - 3.0 * hour), y) })!!.lines()[0])
        assertEquals("each row's state now", "Front door: Unlocked\nHall motion: Detected", said(t.words.last(t.scene)))
    }

    @Test fun aTimelineHasALineAtTheTapFrom202611() {
        for ((v, lines) in listOf("2026.10.3" to 0, "2026.11.0" to 1, "2026.12.1" to 1)) {
            version = v
            val t = timeline()
            assertEquals(v, lines, t.words.at(t.scene, 300f, t.row(0))!!.marks.strokes.size)
        }
    }

    @Test fun aZoomedTimelineSaysTheSameBar() {
        val t = timeline(zoom = ChartZoom(20.0, 40.0))
        assertEquals("Duration: 2:30:00", said(t.words.at(t.scene, 300f, t.row(0)))!!.lines().last())
    }

    @Test fun aTimelinesNameOpensItsEntity() {
        val t = timeline()
        val plot = t.scene.plot!!
        assertEquals("lock.front", t.words.entityAt(t.scene, plot.left - 20f, t.row(0)))
        assertEquals("binary_sensor.motion", t.words.entityAt(t.scene, plot.left - 20f, t.row(1)))
        assertNull("on its bar", t.words.entityAt(t.scene, plot.left + 20f, t.row(0)))
        assertNull("the time axis", t.words.entityAt(t.scene, plot.left - 20f, plot.bottom + 10f))
        val inside = timeline(inside = true)
        val p = inside.scene.plot!!
        assertEquals("under its bar", "lock.front", inside.words.entityAt(inside.scene, p.left + 20f, inside.row(0) + 24f))
        assertNull("its bar", inside.words.entityAt(inside.scene, p.left + 20f, inside.row(0)))
        assertNull("past the name", inside.words.entityAt(inside.scene, p.right - 20f, inside.row(0) + 24f))
        assertNull(timeline(names = false).let { it.words.entityAt(it.scene, 20f, t.row(0)) })
    }

    @Test fun onARightToLeftPageTheNamesAreOnTheRight() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        val t = timeline()
        val plot = t.scene.plot!!
        assertEquals("lock.front", t.words.entityAt(t.scene, plot.right + 20f, t.row(0)))
        assertNull(t.words.entityAt(t.scene, plot.left - 0.5f, t.row(0)))
        val inside = timeline(inside = true)
        val p = inside.scene.plot!!
        assertEquals("lock.front", inside.words.entityAt(inside.scene, p.right - 20f, inside.row(0) + 24f))
        assertNull(inside.words.entityAt(inside.scene, p.left + 20f, inside.row(0) + 24f))
    }

    private fun rowsOf(length: Long, vararg rows: Map<String, Double?>, from: Long = now - rows.size * length) = rowsOf(length, rows.toList(), from)

    private fun rowsOf(length: Long, rows: List<Map<String, Double?>>, from: Long = now - rows.size * length) = JSONArray(rows.mapIndexed { i, r ->
        JSONObject(r.filterValues { it != null }).put("start", from + i * length).put("end", from + (i + 1) * length)
    })

    private fun statistics(at: Long, result: JSONObject, types: List<String>, period: String? = "hour", bars: Boolean = false, names: Map<String, String> = mapOf("sensor.in" to "Inside", "sensor.out" to "Outside")): ChartTapWords.Tapped? {
        val input = StatisticsChartData.Input(ids = listOf("sensor.in", "sensor.out").filter { result.has(it) }, result = result, statTypes = types, hideLegend = false, names = names,
            current = emptyMap(), statUnits = emptyMap(), unit = "kWh", colors = listOf(0xFF0000FF.toInt(), 0xFFFF0000.toInt()), nowMs = now, minYAxis = null, maxYAxis = null, fitYData = false, period = period, bars = bars)
        val out = StatisticsChartData.prepare(input, 600f, 1f)
        val scene = out.bars?.scene(600f, 300f, ctx) ?: HaLineChart.scene(out.spec(300f), 600f, ctx)
        return StatisticsWords(ctx, out).at(scene, scene.xOf(at.toDouble()), 100f)
    }

    @Test fun aStatisticsLineSaysItsTypesAndABandItsRealTop() {
        val result = JSONObject().put("sensor.in", rowsOf(hour, mapOf("min" to 1.0, "mean" to 2.123, "max" to 4.0), mapOf("min" to 1.5, "mean" to 2.5, "max" to 5.0), mapOf("min" to 1.0, "mean" to 2.0, "max" to 3.0)))
        assertEquals("December 10, 2025 at 7:00:00 AM\nInside (min): 1 kWh\nInside (mean): 2.12 kWh\nInside (max): 4 kWh", said(statistics(now - 3 * hour, result, listOf("mean", "min", "max")))!!)
        assertEquals("More Info's has no name", "min: 1.5 kWh", said(statistics(now - 2 * hour, result, listOf("mean", "min", "max"), names = mapOf("sensor.in" to "")))!!.lines()[1])
    }

    @Test fun aStatisticWithoutANumberThereIsLeftOut() {
        val result = JSONObject().put("sensor.in", rowsOf(hour, mapOf("mean" to 1.0), mapOf("mean" to 2.0))).put("sensor.out", rowsOf(hour, mapOf("mean" to 3.0), mapOf("mean" to null, "min" to 1.0)))
        assertEquals(listOf("Inside (mean): 2 kWh"), said(statistics(now - hour, result, listOf("mean")))!!.lines().drop(1))
    }

    @Test fun aStateGivesItsStatisticItsDecimals() {
        sensor("sensor.in", "Inside", "kWh", "5", mapOf("step" to 1))
        val result = JSONObject().put("sensor.in", rowsOf(hour, mapOf("mean" to 1.0), mapOf("mean" to 2.4)))
        assertEquals("Inside (mean): 2 kWh", said(statistics(now - hour, result, listOf("mean")))!!.lines()[1])
    }

    @Test fun aBarSaysItsPeriod() {
        fun first(length: Long, period: String?, from: Long) = said(statistics(if (period == "hour") from + length / 2 else from, JSONObject().put("sensor.in", rowsOf(length, mapOf("change" to 1.5), mapOf("change" to 2.0), from = from)), listOf("change"), period, bars = true))!!.lines()
        val midnight = now - 10 * hour
        assertEquals(listOf("December 10, 2025 at 7:00:00 AM – 8:00:00 AM", "Inside (change): 1.5 kWh"), first(hour, "hour", now - 3 * hour))
        assertEquals("December 8, 2025", first(24 * hour, "day", midnight - 48 * hour)[0])
        assertEquals("November 26, 2025 – December 3, 2025", first(7 * 24 * hour, "week", midnight - 14 * 24 * hour)[0])
    }

    @Test fun twoStatisticsBarsHaveTheTimeOnce() {
        val result = JSONObject().put("sensor.in", rowsOf(hour, mapOf("change" to 1.5), mapOf("change" to 2.0))).put("sensor.out", rowsOf(hour, mapOf("change" to 3.0), mapOf("change" to 4.0)))
        assertEquals(listOf("Inside (change): 2 kWh", "Outside (change): 4 kWh"), said(statistics(now - hour / 2, result, listOf("change"), bars = true))!!.lines().drop(1))
    }

    // --- the box ------------------------------------------------------------------------------------------------

    @Test fun theBoxGoesBesideTheFinger() {
        assertEquals("12 px past it", 62f, ChartTips.beside(50f, 100f, 400f, rtl = false), 0f)
        assertEquals("before it where the chart ends", 238f, ChartTips.beside(350f, 100f, 400f, rtl = false), 0f)
        assertEquals("right to left, before it", 238f, ChartTips.beside(350f, 100f, 400f, rtl = true), 0f)
        assertEquals("right to left, past it where the chart ends", 62f, ChartTips.beside(50f, 100f, 400f, rtl = true), 0f)
        assertEquals("in the chart when neither side has room", 0f, ChartTips.beside(100f, 350f, 400f, rtl = false), 0f)
        assertEquals("wider than the chart", 0f, ChartTips.beside(100f, 500f, 400f, rtl = false), 0f)
        assertEquals("moved in from the window's end", 192f - 100f, ChartTips.onScreen(100f, 100f, 100f, 300f) , 0f)
    }

    private fun idle() = repeat(4) { shadowOf(Looper.getMainLooper()).idle() }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun charts(v: View) = all(v).filterIsInstance<ChartView>()

    private fun waitFor(what: () -> Boolean) {
        repeat(200) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            if (what()) return idle()
            Thread.sleep(5)
        }
        error("never came")
    }

    private fun show(v: View, width: Int = 500): View {
        activity.setContentView(FrameLayout(activity).also { it.addView(v, FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        idle()
        return v
    }

    /** A finger on [chart] at [x] and [y]; [last] is how the touch ends. */
    private fun tap(chart: ChartView, x: Float, y: Float, last: Int = MotionEvent.ACTION_UP, soon: Boolean = false) {
        // Not the second of two, which zooms.
        if (!soon) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        val at = android.os.SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, last)) MotionEvent.obtain(at, at + 20, action, x, y, 0).let { chart.dispatchTouchEvent(it); it.recycle() }
        idle()
    }

    private fun showing() = ChartTips.showing?.words?.let(::spaced)

    private fun history(states: List<Pair<Double, String>>) = JSONArray(states.map { (h, v) -> JSONObject().put("s", v).put("lu", (now - h * hour) / 1000.0) })

    /** The history HA's stream sends: hours ago and states. */
    private fun send(first: Boolean, vararg states: Pair<String, List<Pair<Double, String>>>) {
        val s = JSONObject()
        for ((id, list) in states) s.put(id, history(list))
        stream!!(JSONObject().put("states", s), first)
    }

    private fun graph(vararg ids: String) = graph(ids.toList())

    private fun graph(ids: List<String>): HistoryGraphCardView {
        val card = HistoryGraphCardView(ctx, LovelaceParser.parseCard(JSONObject().put("type", "history-graph").put("hours_to_show", 4).put("entities", JSONArray(ids))))
        show(card)
        return card
    }

    private fun lockAndSensor(): HistoryGraphCardView {
        sensor("sensor.in", "Inside")
        store.putLocal(EntityState("lock.front", "locked", mapOf("friendly_name" to "Front door")))
        val card = graph("sensor.in", "lock.front")
        send(true, "sensor.in" to listOf(4.0 to "20", 2.0 to "21"), "lock.front" to listOf(4.0 to "unlocked", 1.0 to "locked"))
        waitFor { charts(card).size == 2 }
        return card
    }

    @Test fun aTapOnAHistoryGraphShowsItsValuesAndNewDataKeepsTheBox() {
        val card = lockAndSensor()
        val line = charts(card)[1]
        val x = line.builtScene!!.xOf(now - 2.0 * hour)
        tap(line, x, 60f)
        assertEquals("December 10, 2025 at 8:00:00 AM\nInside: 21 °C", showing())
        assertEquals(1, line.over!!.strokes.size)
        send(false, "sensor.in" to listOf(0.5 to "25"))
        waitFor { line.builtScene!!.texts.any { it.text == "25" } || line.builtScene!!.texts.any { it.text == "24" } }
        assertEquals("the same time", "December 10, 2025 at 8:00:00 AM\nInside: 21 °C", showing())
        assertEquals("the line on the new chart", 1, line.over!!.strokes.size)
        tap(line, line.builtScene!!.xOf(now - 0.4 * hour), 60f)
        assertEquals("Inside: 25 °C", showing()!!.lines()[1])
        tap(line, 3f, line.height - 3f)
        assertNull("a tap off the plot puts it away", showing())
        assertNull(line.over)
    }

    @Test fun twoAnswersInARowKeepTheBoxAndItsLine() {
        val card = lockAndSensor()
        val line = charts(card)[1]
        tap(line, line.builtScene!!.xOf(now - 2.0 * hour), 60f)
        // Both draw before the box has followed the first.
        store.putLocal(EntityState("sensor.in", "22", mapOf("friendly_name" to "Inside", "unit_of_measurement" to "°C")))
        send(false, "sensor.in" to listOf(0.5 to "25"))
        send(false, "sensor.in" to listOf(0.4 to "26"))
        waitFor { line.builtScene!!.texts.any { it.text == "26" } || line.builtScene!!.texts.any { it.text == "25" } }
        assertEquals("Inside: 21 °C", showing()!!.lines()[1])
        assertEquals(1, line.over!!.strokes.size)
        // And it's still followed after that.
        val before = line.builtScene
        send(false, "sensor.in" to listOf(0.3 to "27"))
        waitFor { line.builtScene !== before }
        assertEquals("the line on the third", 1, line.over?.strokes?.size)
        (card.parent as ViewGroup).removeView(card)
        idle()
        assertNull("gone with its card", showing())
    }

    @Test fun aRedrawUnderTheFingerKeepsTheTapsPlace() {
        val card = lockAndSensor()
        val line = charts(card)[1]
        val x = line.builtScene!!.xOf(now - 2.0 * hour)
        val at = android.os.SystemClock.uptimeMillis()
        MotionEvent.obtain(at, at, MotionEvent.ACTION_DOWN, x, 60f, 0).let { line.dispatchTouchEvent(it); it.recycle() }
        val before = line.builtScene
        send(false, "sensor.in" to listOf(0.5 to "25"))
        waitFor { line.builtScene !== before }
        MotionEvent.obtain(at, at + 20, MotionEvent.ACTION_UP, x, 60f, 0).let { line.dispatchTouchEvent(it); it.recycle() }
        idle()
        assertTrue(showing()!!, showing()!!.startsWith("December 10, 2025 at 8:00:00 AM"))
    }

    @Test fun aScrollIsNoTap() {
        val line = charts(lockAndSensor())[1]
        tap(line, 200f, 60f, last = MotionEvent.ACTION_CANCEL)
        assertNull(showing())
    }

    @Test fun oneBoxAtATimeAndNoneWithoutItsCard() {
        val card = lockAndSensor()
        val (timeline, line) = charts(card)
        tap(timeline, timeline.builtScene!!.xOf(now - 3.0 * hour), 25f)
        assertEquals("Front door", showing()!!.lines()[0])
        tap(line, 200f, 60f)
        assertNull(timeline.over)
        assertTrue(showing()!!.contains("Inside"))
        card.visibility = View.GONE
        idle()
        assertNull("hidden, as a cached view is", showing())
        card.visibility = View.VISIBLE
        idle()
        tap(line, 200f, 60f)
        assertTrue(showing() != null)
        (card.parent as ViewGroup).removeView(card)
        idle()
        assertNull(showing())
    }

    @Test fun aHistoryGraphsNameOpensItsEntityAndNoBox() {
        val timeline = charts(lockAndSensor())[0]
        tap(timeline, timeline.builtScene!!.plot!!.left - 15f, 25f)
        assertEquals(listOf("lock.front"), opened)
        assertNull(showing())
    }

    @Test fun talkBacksTapReadsTheLastValues() {
        val (timeline, line) = charts(lockAndSensor())
        line.performClick()
        idle()
        assertEquals("Inside: 21 °C", showing()!!.lines()[1])
        timeline.performClick()
        idle()
        assertEquals("Front door: Locked", showing())
    }

    @Test fun aStatisticsGraphsBoxGoesAtOnceWithItsCard() {
        sensor("sensor.in", "Inside", "kWh")
        statistics = JSONObject().put("sensor.in", rowsOf(hour, List(6) { mapOf("change" to it + 1.0) }))
        val card = StatisticsGraphCardView(ctx, LovelaceParser.parseCard(JSONObject("{\"type\": \"statistics-graph\", \"chart_type\": \"bar\", \"days_to_show\": 1, \"stat_types\": \"change\", \"entities\": [\"sensor.in\"]}")))
        show(card)
        waitFor { charts(card).single().builtScene?.plot != null }
        val chart = charts(card).single()
        tap(chart, chart.builtScene!!.xOf(now - 3.0 * hour + 5 * 60_000), 100f)
        assertTrue(showing() != null)
        card.visibility = View.GONE
        idle()
        assertNull("it would float over the next view", showing())
    }

    /** A statistics graph of six hours, as lines or bars, once it's drawn. */
    private fun statisticsGraph(type: String): StatisticsGraphCardView {
        sensor("sensor.in", "Inside", "kWh")
        statistics = JSONObject().put("sensor.in", rowsOf(hour, List(6) { mapOf("change" to it + 1.0) }))
        val card = StatisticsGraphCardView(ctx, LovelaceParser.parseCard(JSONObject("{\"type\": \"statistics-graph\", \"chart_type\": \"$type\", \"days_to_show\": 1, \"stat_types\": \"change\", \"entities\": [\"sensor.in\"]}")))
        show(card)
        waitFor { charts(card).single().builtScene?.plot != null }
        return card
    }

    /** Home Assistant sends the statistics again, with the last one [last]: the card asks every hour. */
    private fun again(card: StatisticsGraphCardView, last: Double, idle: Boolean = true) {
        val before = charts(card).single().builtScene
        statistics = JSONObject().put("sensor.in", rowsOf(hour, List(6) { mapOf("change" to if (it == 5) last else it + 1.0) }))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(61))
        if (idle) waitFor { charts(card).single().builtScene !== before }
    }

    /** New statistics, another width and both in a row: the tapped bar's box stays, with its line on the new chart (#4414's run). */
    @Test fun newStatisticsAndAnotherWidthKeepTheBox() {
        for (type in listOf("bar", "line")) {
            val card = statisticsGraph(type)
            val chart = charts(card).single()
            tap(chart, chart.builtScene!!.xOf(now - 3.0 * hour + 5 * 60_000), 100f)
            val said = showing()
            assertTrue("$type: tapped", said != null)
            again(card, 40.0)
            assertEquals("$type: after new statistics", said, showing())
            assertTrue("$type: with its line", chart.over!!.strokes.isNotEmpty())
            val before = chart.builtScene
            card.layoutParams = FrameLayout.LayoutParams(640, ViewGroup.LayoutParams.WRAP_CONTENT)
            waitFor { chart.builtScene !== before }
            assertEquals("$type: after another width", said, showing())
            again(card, 50.0, idle = false)
            again(card, 60.0)
            assertEquals("$type: after two answers in a row", said, showing())
            assertTrue("$type: with its line", chart.over!!.strokes.isNotEmpty())
            ChartTips.close()
        }
    }

    /** New statistics between the finger's touch and its lift don't lose the tap. */
    @Test fun newStatisticsUnderTheFingerKeepTheTap() {
        val card = statisticsGraph("bar")
        val chart = charts(card).single()
        val x = chart.builtScene!!.xOf(now - 3.0 * hour + 5 * 60_000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        val at = android.os.SystemClock.uptimeMillis()
        MotionEvent.obtain(at, at, MotionEvent.ACTION_DOWN, x, 100f, 0).let { chart.dispatchTouchEvent(it); it.recycle() }
        again(card, 40.0)
        MotionEvent.obtain(at, at + 60, MotionEvent.ACTION_UP, x, 100f, 0).let { chart.dispatchTouchEvent(it); it.recycle() }
        idle()
        assertTrue("the box", showing() != null)
    }

    /** A finger on [v] that goes through [xs] at [y], px, and lifts unless it's [taken]. What [said] after each step. */
    private fun drag(v: View, xs: List<Float>, y: Float, taken: Boolean = false, said: () -> String?): List<String?> {
        val at = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, x: Float) { android.view.MotionEvent.obtain(at, at, action, x, y, 0).let { v.dispatchTouchEvent(it); it.recycle() }; idle() }
        send(android.view.MotionEvent.ACTION_DOWN, xs[0])
        val out = xs.drop(1).map { send(android.view.MotionEvent.ACTION_MOVE, it); said() }
        send(if (taken) android.view.MotionEvent.ACTION_CANCEL else android.view.MotionEvent.ACTION_UP, xs.last())
        return out
    }

    /** #4045, on a chart that doesn't zoom. */
    @Test fun aSidewaysFingerTakesAStatisticsBoxAlongFrom202611() {
        sensor("sensor.in", "Inside", "kWh")
        statistics = JSONObject().put("sensor.in", rowsOf(hour, List(6) { mapOf("change" to it + 1.0) }))
        for (v in listOf("2026.10.3", "2026.12.1")) {
            version = v
            val card = StatisticsGraphCardView(ctx, LovelaceParser.parseCard(JSONObject("{\"type\": \"statistics-graph\", \"chart_type\": \"bar\", \"days_to_show\": 1, \"stat_types\": \"change\", \"entities\": [\"sensor.in\"]}")))
            show(card)
            waitFor { charts(card).single().builtScene?.plot != null }
            val chart = charts(card).single()
            val scene = chart.builtScene!!
            val xs = listOf(5.0, 4.0, 3.0, 2.0).map { scene.xOf(now - it * hour + 5 * 60_000) }
            val said = drag(chart, xs, 100f) { showing()?.lines()?.get(0) }
            if (v == "2026.10.3") assertEquals(v, listOf(null, null, null), said)
            else {
                assertEquals("each bar in turn: $said", 3, said.filterNotNull().distinct().size)
                assertEquals("it stays as the finger lifts", said.last(), showing()?.lines()?.get(0))
                drag(chart, xs, 100f, taken = true) { null }
                assertNull("and goes with a touch that's taken away", showing())
            }
            ChartTips.close()
        }
    }

    @Test fun anHoursBarStandsInItsMiddleOnlyWhenTheCardSaysHour() {
        sensor("sensor.in", "Inside", "kWh")
        statistics = JSONObject().put("sensor.in", rowsOf(hour, List(6) { mapOf("change" to it + 1.0) }))
        for ((period, minutes) in listOf(null to 0.0, "auto" to 0.0, "hour" to 30.0)) {
            val card = StatisticsGraphCardView(ctx, LovelaceParser.parseCard(JSONObject().put("type", "statistics-graph").put("chart_type", "bar").put("days_to_show", 1).put("stat_types", "change")
                .put("entities", JSONArray(listOf("sensor.in"))).apply { period?.let { put("period", it) } }))
            show(card)
            waitFor { charts(card).single().builtScene?.plot != null }
            val chart = charts(card).single()
            tap(chart, chart.builtScene!!.xOf(now - 3.0 * hour + 5 * 60_000), 100f)
            assertEquals("$period", "December 10, 2025 at 7:00:00 AM – 8:00:00 AM", showing()!!.lines()[0])
            val line = android.graphics.RectF().also { @Suppress("DEPRECATION") chart.over!!.strokes.single().path.computeBounds(it, true) }
            assertEquals("$period", minutes, (chart.builtScene!!.timeAt(line.left) - (now - 3.0 * hour)) / 60_000, 3.0)
        }
    }

    @Test fun newDataKeepsWhatTalkBackAskedFor() {
        store.putLocal(EntityState("lock.front", "locked", mapOf("friendly_name" to "Front door")))
        store.putLocal(EntityState("lock.back", "locked", mapOf("friendly_name" to "Back door")))
        for (ids in listOf(listOf("lock.front"), listOf("lock.front", "lock.back"))) {
            val card = graph(ids)
            val states = listOf(4.0 to "unlocked", 1.0 to "locked")
            stream!!(JSONObject().put("states", JSONObject().apply { for (id in ids) put(id, history(states)) }), true)
            waitFor { charts(card).size == 1 }
            val chart = charts(card).single()
            chart.performClick()
            idle()
            val rows = ids.map { if (it == "lock.front") "Front door" else "Back door" }
            assertEquals(rows.map { "$it: Locked" }, showing()!!.lines())
            val before = chart.builtScene
            send(false, "lock.front" to listOf(0.2 to "unlocked"))
            waitFor { chart.builtScene !== before }
            assertEquals("${ids.size} rows, each as it is now", listOf("Front door: Unlocked") + rows.drop(1).map { "$it: Locked" }, showing()?.lines())
        }
    }

    /** Beside the left edge the nearest point is the one outside it (#4429): the line is under the finger then, with no dot. */
    @Test fun thePointOutsideTheLeftEdgeHasItsWordsToo() {
        sensor("sensor.in", "Inside")
        val u = LineUnit("°C", mutableListOf(entity("sensor.in", "Inside", 1.0 to "22", stats = listOf(5.0 to "18", 4.25 to "19", 3.0 to "20"))))
        val spec = stateHistoryLineSpec(ctx, u, now - 4 * hour, now, 600.0, emptyMap(), emptyMap(), true, null, null, null, false).first
        val scene = HaLineChart.scene(spec, 600f, ctx)
        val x = scene.plot!!.left + 4f
        val outside = HistoryLineWords(ctx, u, spec).at(scene, x, 100f)!!
        assertTrue(said(outside)!!, said(outside)!!.startsWith("December 10, 2025 at 5:45:00 AM\nInside: 19 °C\n     Source: Long term statistics"))
        assertEquals("no dot out there", 0, outside.marks.fills.size)
        assertEquals("the line's under the finger", x, outside.marks.strokes.single().path.approximate(0.1f)[1], 1f)
        assertEquals("as faded as its line", 128f, android.graphics.Color.alpha(outside.tip.parts.single().rows[1].color!!).toFloat(), 1f)
        val inside = HistoryLineWords(ctx, u, spec).at(scene, scene.xOf(now - 1.0 * hour), 100f)!!
        assertEquals(1, inside.marks.fills.size)
        assertEquals("a state's isn't", 255, android.graphics.Color.alpha(inside.tip.parts.single().rows[1].color!!))
    }

    @Test fun aValuePastTheAxisHasItsWordsAndNoDot() {
        sensor("sensor.in", "Inside")
        val u = LineUnit("°C", mutableListOf(entity("sensor.in", "Inside", 4.0 to "20", 2.0 to "90", 1.0 to "21")))
        val spec = stateHistoryLineSpec(ctx, u, now - 4 * hour, now, 600.0, emptyMap(), emptyMap(), true, null, null, null, false).first
        val cut = dev.glassworks.engine.vitro.cards.LineChartSpec(spec.lines, spec.xMin, spec.xMax, spec.unit, spec.heightCss, false, 10.0, 30.0)
        val scene = HaLineChart.scene(cut, 600f, ctx)
        val words = HistoryLineWords(ctx, u, cut)
        val past = words.at(scene, scene.xOf(now - 2.0 * hour), 100f)!!
        assertEquals("Inside: 90 °C", said(past)!!.lines()[1])
        assertEquals("no dot over the time labels or the title", 0, past.marks.fills.size)
        assertEquals("the line at its time stays", 1, past.marks.strokes.size)
        assertEquals(1, words.at(scene, scene.xOf(now - 1.0 * hour), 100f)!!.marks.fills.size)
    }

    @Test fun talkBackHearsOnlyWhatAZoomedTimelineShows() {
        // 10 to 40 % of 4 hours: before the door was unlocked, 2.5 hours in.
        val t = timeline(zoom = ChartZoom(10.0, 40.0))
        assertEquals("the motion sensor has no state there yet", "Front door: Locked", said(t.words.last(t.scene)))
        assertEquals("Front door: Unlocked\nHall motion: Detected", said(timeline(zoom = ChartZoom(60.0, 100.0)).let { it.words.last(it.scene) }))
    }

    @Test fun newDataUnderAFingerDoesntLoseMoreInfosTap() {
        sensor("sensor.in", "Inside")
        val view = MoreInfoHistoryView(ctx, "sensor.in", {})
        show(view)
        send(true, "sensor.in" to listOf(4.0 to "20", 2.0 to "21"))
        waitFor { charts(view).isNotEmpty() }
        val chart = charts(view).single()
        val spot = IntArray(2).also(chart::getLocationInWindow)
        val x = spot[0] + chart.builtScene!!.xOf(now - 2.0 * hour)
        val root = activity.window.decorView
        val at = android.os.SystemClock.uptimeMillis()
        MotionEvent.obtain(at, at, MotionEvent.ACTION_DOWN, x, spot[1] + 60f, 0).let { root.dispatchTouchEvent(it); it.recycle() }
        send(false, "sensor.in" to listOf(1.0 to "23"))
        idle()
        MotionEvent.obtain(at, at + 20, MotionEvent.ACTION_UP, x, spot[1] + 60f, 0).let { root.dispatchTouchEvent(it); it.recycle() }
        idle()
        assertTrue("${showing()}", showing().orEmpty().endsWith("21 °C"))
        waitFor { charts(view).single().builtScene?.texts.orEmpty().any { it.text.startsWith("23") } }
        assertEquals("on the chart that came then", 1, charts(view).single().over?.strokes?.size)
    }

    @Test fun aTimelineThatComesAboveDoesntTakeTheBox() {
        sensor("sensor.in", "Inside")
        val card = graph("sensor.in", "lock.front")
        send(true, "sensor.in" to listOf(4.0 to "20", 2.0 to "21"))
        waitFor { charts(card).size == 1 }
        val line = charts(card).single()
        tap(line, line.builtScene!!.xOf(now - 2.0 * hour), 25f)
        assertEquals("Inside: 21 °C", showing()!!.lines()[1])
        store.putLocal(EntityState("lock.front", "locked", mapOf("friendly_name" to "Front door")))
        send(false, "lock.front" to listOf(4.0 to "locked"))
        waitFor { charts(card).size == 2 }
        assertEquals("Inside: 21 °C", showing()?.lines()?.get(1))
        assertNull("not over the timeline", charts(card)[0].over)
        assertEquals(1, charts(card)[1].over?.strokes?.size)
    }

    @Test fun talkBackDoesntTapWhereAFingerLiftedOffTheChart() {
        val chart = ChartView(activity, 1f)
        activity.setContentView(FrameLayout(activity).also { it.addView(chart, FrameLayout.LayoutParams(400, 200)) })
        idle()
        val at = ArrayList<Float>()
        chart.onTapAt { x, _ -> at += x }
        tap(chart, 100f, 50f)
        assertEquals("a finger's", listOf(100f), at)
        // It goes off the chart and lifts there: no click.
        val down = android.os.SystemClock.uptimeMillis()
        for ((action, y) in listOf(MotionEvent.ACTION_DOWN to 50f, MotionEvent.ACTION_MOVE to 900f, MotionEvent.ACTION_UP to 900f)) {
            MotionEvent.obtain(down, down + 20, action, 100f, y, 0).let { chart.dispatchTouchEvent(it); it.recycle() }
        }
        idle()
        assertEquals(1, at.size)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        chart.performClick()
        assertTrue("TalkBack's: $at", at.size == 2 && at[1].isNaN())
    }

    @Test fun moreInfosNewDataKeepsTheBox() {
        sensor("sensor.in", "Inside")
        val view = MoreInfoHistoryView(ctx, "sensor.in", {})
        show(view)
        send(true, "sensor.in" to listOf(4.0 to "20", 2.0 to "21"))
        waitFor { charts(view).isNotEmpty() }
        val chart = charts(view).single()
        tap(chart, chart.builtScene!!.xOf(now - 2.0 * hour), 60f)
        assertTrue(showing()!!, showing()!!.endsWith("21 °C"))
        val before = chart.builtScene
        send(false, "sensor.in" to listOf(1.0 to "23"))
        waitFor { chart.builtScene !== before }
        assertEquals("drawn in place", chart, charts(view).single())
        assertTrue(showing()!!, showing()!!.startsWith("December 10, 2025 at 8:00:00 AM"))
        assertEquals(1, chart.over!!.strokes.size)
        view.stop()
        assertNull(showing())
    }

    private fun panel(): HistoryPanelView {
        sensor("sensor.in", "Inside")
        val p = HistoryPanelView(ctx, HistoryQuery.of("/history?entity_id=sensor.in&start_date=2025-12-10T12%3A00%3A00.000Z&end_date=2025-12-10T16%3A00%3A00.000Z", now), { }, { }, { }, false, { null }, { it.run() })
        activity.setContentView(FrameLayout(activity).also { it.addView(p, ViewGroup.LayoutParams(1000, 700)) })
        idle()
        send(true, "sensor.in" to listOf(4.0 to "20", 2.0 to "21"))
        waitFor { charts(p).isNotEmpty() }
        return p
    }

    @Test fun theHistoryPanelsFirstTapShowsTheValuesAndTheSecondZooms() {
        for (v in listOf("2026.10.3", "2026.11.0", "2026.12.1")) {
            version = v
            val p = panel()
            val chart = charts(p).single()
            val x = chart.builtScene!!.xOf(now - 2.0 * hour)
            tap(chart, x, 60f)
            assertEquals(v, "December 10, 2025 at 8:00:00 AM\nInside: 21 °C", showing())
            tap(chart, x, 60f, soon = true)
            assertTrue(v, all(p).filterIsInstance<HistoryZoom>().single().zoom.isZoomed)
            assertNull(v, showing())
        }
    }

    @Test fun theHistoryPanelsNewChartsKeepTheBox() {
        val p = panel()
        val before = charts(p).single()
        tap(before, before.builtScene!!.xOf(now - 2.0 * hour), 60f)
        send(false, "sensor.in" to listOf(1.0 to "23"))
        waitFor { charts(p).single() !== before }
        assertTrue(showing()!!, showing()!!.endsWith("Inside: 21 °C"))
        assertNotEquals(null, charts(p).single().over)
    }

    @Test fun sortedNearestTimeMatchesLinearTieBreakingAndSkipsIdenticalMarks() {
        val sorted = listOf(doubleArrayOf(0.0, 4.0, 10.0), doubleArrayOf(2.0, 7.0, 12.0))
        val flags = booleanArrayOf(true, true)
        assertEquals(4.0, nearestTime(sorted, 4.0, flags)!!, 0.0)
        assertEquals("tie prefers earlier", 4.0, nearestTime(sorted, 5.5, flags)!!, 0.0)
        assertEquals("tie across series prefers earlier", 2.0, nearestTime(sorted, 3.0, flags)!!, 0.0)
        assertEquals("before start", 0.0, nearestTime(sorted, -5.0, flags)!!, 0.0)
        assertEquals("past end", 12.0, nearestTime(sorted, 20.0, flags)!!, 0.0)
    }

    @Test fun scrubbingSameTimestampReusesTappedAndCachesZoomedWords() {
        sensor("sensor.in", "Inside", "kWh", "2")
        val result = JSONObject().put("sensor.in", rowsOf(hour, mapOf("min" to 1.0, "mean" to 2.0, "max" to 3.0), mapOf("min" to 1.5, "mean" to 2.5, "max" to 3.5)))
        val input = StatisticsChartData.Input(
            ids = listOf("sensor.in"), result = result, statTypes = listOf("min", "mean", "max"), hideLegend = true,
            names = mapOf("sensor.in" to ""), current = emptyMap(), statUnits = emptyMap(), unit = "kWh",
            colors = listOf(0xFF4269D0.toInt()), nowMs = now, minYAxis = null, maxYAxis = null, fitYData = false,
        )
        val out = StatisticsChartData.prepare(input, 600f, 1f)
        val scene = HaLineChart.scene(out.spec(300f), 600f, ctx)
        var created = 0
        var zoom = ChartZoom.WHOLE
        val zoomed = dev.glassworks.engine.vitro.cards.ZoomedWords({ zoom }) { z -> created++; StatisticsWords(ctx, out, z) }
        val x = scene.xOf((now - 2 * hour).toDouble())
        val first = zoomed.at(scene, x, 100f)!!
        val second = zoomed.at(scene, x + 1f, 100f)!!
        assertEquals("ZoomedWords creates StatisticsWords once for unchanged zoom/scene", 1, created)
        assertTrue("same snapped timestamp returns cached Tapped", first === second)
        assertTrue("pointer stroke pre-splits vertical dash segments", first.marks.strokes.single().dash!!.toList() == listOf(4f, 2f))
        zoom = ChartZoom(20.0, 80.0)
        zoomed.at(scene, x, 100f)
        assertEquals("zoom change rebuilds cached ChartTapWords", 2, created)
    }

    @Test fun scrubbingReusesTooltipBoxInPlace() {
        val card = statisticsGraph("bar")
        val chart = charts(card).single()
        val scene = chart.builtScene!!
        val xs = listOf(5.0, 4.0, 3.0, 2.0).map { scene.xOf(now - it * hour + 5 * 60_000) }
        val at = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, x: Float) {
            val ev = MotionEvent.obtain(at, at, action, x, 100f, 0)
            chart.dispatchTouchEvent(ev)
            ev.recycle()
            idle()
        }
        send(MotionEvent.ACTION_DOWN, xs[0])
        send(MotionEvent.ACTION_MOVE, xs[1])
        val firstView = ChartTips.placed!!.first
        val firstPopup = shadowOf(activity.application).latestPopupWindow
        val firstWords = showing()
        assertTrue("PopupWindow is showing during scrub", firstPopup.isShowing)
        send(MotionEvent.ACTION_MOVE, xs[2])
        assertTrue("reuses same tooltip view while scrubbing", ChartTips.placed!!.first === firstView)
        assertTrue("reuses same PopupWindow while scrubbing", shadowOf(activity.application).latestPopupWindow === firstPopup)
        assertNotEquals("updates tooltip contents in place", firstWords, showing())
        send(MotionEvent.ACTION_UP, xs[2])
        assertTrue("keeps same tooltip view on finger lift", ChartTips.placed!!.first === firstView)
        ChartTips.close()
    }

    @Test fun reusedTooltipBoxRepaintsWhenCardModColorsChange() {
        val card = statisticsGraph("bar")
        val chart = charts(card).single()
        val firstCtx = VitroCardContext(ctx.session, ctx.scope.copy(cardVars = mapOf("card-background-color" to "#112233", "divider-color" to "#223344")))
        val secondCtx = VitroCardContext(ctx.session, ctx.scope.copy(cardVars = mapOf("card-background-color" to "#445566", "divider-color" to "#778899")))
        val tip = dev.glassworks.engine.vitro.cards.ChartTip(listOf(dev.glassworks.engine.vitro.cards.ChartTip.Part(null, listOf(dev.glassworks.engine.vitro.cards.ChartTip.Row(null, "Inside", "21 °C")))))

        ChartTips.show(firstCtx, chart, tip, 100f, 100f)
        val firstWrapper = ChartTips.placed!!.first as ViewGroup
        val firstBox = firstWrapper.getChildAt(0)
        val firstBg = firstBox.background

        ChartTips.show(secondCtx, chart, tip, 100f, 100f, again = true)
        val secondWrapper = ChartTips.placed!!.first as ViewGroup
        val secondBox = secondWrapper.getChildAt(0)
        assertTrue("same Box view reused in place", firstBox === secondBox)
        assertNotEquals("background GradientDrawable repainted when card-mod colors changed", firstBg, secondBox.background)
        ChartTips.close()
    }

    @Test fun reusedTooltipBoxUpdatesWhenRowLtrChangesInRtl() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        val card = statisticsGraph("bar")
        val chart = charts(card).single()
        val plainTip = dev.glassworks.engine.vitro.cards.ChartTip(
            listOf(dev.glassworks.engine.vitro.cards.ChartTip.Part(null, listOf(dev.glassworks.engine.vitro.cards.ChartTip.Row(null, "Inside", "21 °C", ltr = false)))),
        )
        val ltrTip = dev.glassworks.engine.vitro.cards.ChartTip(
            listOf(dev.glassworks.engine.vitro.cards.ChartTip.Part(null, listOf(dev.glassworks.engine.vitro.cards.ChartTip.Row(null, "Inside", "21 °C", ltr = true)))),
        )

        ChartTips.show(ctx, chart, plainTip, 100f, 100f)
        val box = (ChartTips.placed!!.first as ViewGroup).getChildAt(0) as ChartTips.Box
        val beforeDrawn = box.drawnRows.single()

        ChartTips.show(ctx, chart, ltrTip, 100f, 100f, again = true)
        val afterDrawn = box.drawnRows.single()
        assertNotEquals("sameTip must distinguish rows whose ltr flag changed", beforeDrawn, afterDrawn)
        assertTrue("rebound box includes LTR embedding mark in RTL", '\u202A' in afterDrawn)
        ChartTips.close()
    }
}
