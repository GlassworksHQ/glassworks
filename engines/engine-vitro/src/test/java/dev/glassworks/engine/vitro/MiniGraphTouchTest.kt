/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.MiniGraphCardView
import dev.glassworks.engine.vitro.cards.MiniGraphChart
import dev.glassworks.engine.vitro.cards.MiniGraphConfig
import dev.glassworks.engine.vitro.cards.MiniGraphLayout
import dev.glassworks.engine.vitro.cards.MiniGraphTip
import dev.glassworks.engine.vitro.cards.MiniGraphTouch
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.time.Instant
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * A touched mini-graph-card (#3566) and one whose states aren't numbers (#3365). The interval times are what the card's own
 * `setTooltip` gave in Node in Chicago, and the boxes what it drew in Home Assistant's frontend.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h720dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MiniGraphTouchTest {
    private val left = graphWorkLeft()
    private val savedZone = HaLocale.deviceTimeZone
    private val store = EntityStore()
    private val history = HashMap<String, List<Pair<Double, String>>>()
    private val opened = ArrayList<String>()
    private var later = 0L
    private var held: MutableList<() -> Unit>? = null

    @Before fun chicago() { HaLocale.deviceTimeZone = { TimeZone.getTimeZone("America/Chicago") } }
    @After fun zone() { HaLocale.deviceTimeZone = savedZone; HaLocale.reset() }

    private fun state(id: String, state: String, vararg attributes: Pair<String, Any>) = store.putLocal(EntityState(id, state, attributes.toMap()))

    /** An hour-by-hour history that climbs from [from] by [step]. */
    private fun climb(id: String, from: Double, step: Double, hours: Int = 24) {
        history[id] = (0 until hours).map { (NOW / 1000.0 - (hours - it - 0.5) * 3600) to (from + step * it).toString() }
    }

    private fun card(options: String, width: Int = 498): MiniGraphCardView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        fun points(id: String, value: (String) -> Double?) = history[id].orEmpty().mapNotNull { (t, s) -> value(s)?.let { HistoryPoint(t, it) } }
        fun answer(run: () -> Unit) { held?.add(run) ?: run() }
        val ctx = VitroCardContext(
            context = activity, haBase = "http://192.0.2.1", store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = { opened += it },
            fetchHistory = { ids, _, done -> answer { done(ids.associateWith { points(it, String::toDoubleOrNull) }.filterValues { it.isNotEmpty() }) } },
            fetchStateHistory = { id, _, _, value, done -> answer { done(points(id, value)) } },
            subscribeTemplate = { _, _ -> {} }, now = { NOW + later },
        )
        val card = MiniGraphCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-graph-card", $options}""")))
        val root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(card, FrameLayout.LayoutParams((width * 1.5).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        settle(card)
        return card
    }

    private fun settle(card: View) {
        awaitGraphWork(left)
        val w = card.layoutParams.width
        card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, w, card.measuredHeight)
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun texts(card: View) = all(card).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }
    private fun chart(card: View) = all(card).filterIsInstance<MiniGraphChart>().single()
    private fun labels(card: View) = all(card).filterIsInstance<MiniGraphLayout.Labels>()

    private fun touch(v: View, x: Float, y: Float, holdMs: Long = 0) {
        val t = SystemClock.uptimeMillis()
        for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            if (a == MotionEvent.ACTION_UP && holdMs > 0) ShadowLooper.idleMainLooper(holdMs, TimeUnit.MILLISECONDS)
            MotionEvent.obtain(t, SystemClock.uptimeMillis(), a, x, y, 0).let {
                // As VitroView.dispatchTouchEvent does.
                MiniGraphTouch.onTouch(it)
                v.dispatchTouchEvent(it)
                it.recycle()
            }
        }
        ShadowLooper.idleMainLooper()
        if (v is MiniGraphCardView) settle(v)
    }

    /** Taps the graph at ([x], [y]) of its 500 by 100 SVG. */
    private fun tapGraph(card: MiniGraphCardView, x: Double, y: Double) {
        val c = chart(card)
        val s = c.width / 500f
        var left = 0f
        var top = 0f
        var v: View = c
        while (v !== card) { left += v.left; top += v.top; v = v.parent as View }
        touch(card, left + x.toFloat() * s, top + y.toFloat() * s)
    }

    /** The colors [card]'s graph draws along its middle column of px and row, `#rrggbb` where it's opaque. */
    private fun drawn(card: View): Set<Int> {
        val c = chart(card)
        val b = Bitmap.createBitmap(c.width, c.height, Bitmap.Config.ARGB_8888)
        c.draw(Canvas(b))
        val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        return px.filter { it ushr 24 == 255 }.map { it and 0xFFFFFF }.toSet()
    }

    @Test
    fun onlyTheCardsTapCanOpenMoreInfo() {
        state("sensor.a", "12")
        val gestures = """"hold_action":{"action":"more-info"}, "double_tap_action":{"action":"more-info"}"""
        val disabled = card(""""entities":[{"entity":"sensor.a", $gestures}], "tap_action":{"action":"none"}, $gestures""")
        touch(disabled, 12f, 12f, holdMs = 900)
        touch(disabled, 12f, 12f)
        touch(disabled, 12f, 12f)
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        assertTrue(opened.isEmpty())

        // Clicking the series uses the card's tap, even if the series says none.
        val active = card(""""entities":[{"entity":"sensor.a","tap_action":{"action":"none"}}], "tap_action":{"action":"more-info"}""")
        val state = all(active).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == "12" }
        assertTrue(state.performClick())
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("sensor.a"), opened)
    }

    @Test
    fun anIntervalsTimesAreTheCards() {
        fun times(json: String, index: Int, at: String, language: String = "en"): String {
            val mg = MiniGraphConfig(JSONObject("""{"entities": ["sensor.a"], $json}"""))
            val zone = TimeZone.getTimeZone("America/Chicago")
            val span = MiniGraphTip.interval(mg, index, Instant.parse(at).toEpochMilli(), zone.toZoneId())
            return "${MiniGraphTip.time(mg, span.first, language, zone)} - ${MiniGraphTip.time(mg, span.last, language, zone)}"
        }
        val now = "2026-11-12T16:08:00Z"
        assertEquals("8:08 AM - 10:08 AM", times(""""hours_to_show": 24""", 11, now))
        assertEquals("10:08 AM - 12:08 PM", times(""""hours_to_show": 24""", 0, now))
        assertEquals("9:48 AM - 10:08 AM", times(""""hours_to_show": 12, "points_per_hour": 3""", 35, now))
        assertEquals("10:00 AM - 10:59 AM", times(""""hours_to_show": 12, "group_by": "hour"""", 11, now))
        val week = """"hours_to_show": 168, "group_by": "date""""
        assertEquals("12 Thu, 12:00 AM - 12 Thu, 11:59 PM", times(week, 6, now))
        assertEquals("6 Fri, 12:00 AM - 6 Fri, 11:59 PM", times(week, 0, now))
        assertEquals("the day the clocks go back is a day", "1 Sun, 12:00 AM - 1 Sun, 11:59 PM", times(week, 4, "2026-11-03T16:08:00.400Z"))
        assertEquals("the day before it too", "31 Sat, 12:00 AM - 31 Sat, 11:59 PM", times(week, 3, "2026-11-03T16:08:00.400Z"))
        assertEquals("and the day they go forward", "8 Sun, 12:00 AM - 8 Sun, 11:59 PM", times(week, 4, "2026-03-10T16:08:00Z"))
        assertEquals("8 Sun, 6:08 AM - 9 Mon, 7:08 AM", times(""""hours_to_show": 168, "points_per_hour": 0.04""", 3, now))
        assertEquals("Do., 12., 08:08 - Do., 12., 10:08", times(""""hours_to_show": 168, "hour24": true""", 83, now, "de"))
    }

    @Test
    fun aTouchedPointShowsItsValueAndTimesAndHidesTheOtherLines() {
        state("sensor.a", "31.5", "unit_of_measurement" to "°C", "friendly_name" to "Hall")
        state("sensor.b", "62", "unit_of_measurement" to "%", "friendly_name" to "Bath")
        climb("sensor.a", 20.0, 0.5)
        climb("sensor.b", 40.0, -1.0)
        val card = card(""""name": "Climate", "entities": [{"entity": "sensor.a", "color": "#ff0000"}, {"entity": "sensor.b", "color": "#0000ff", "y_axis": "secondary"}]""")
        val height = card.measuredHeight
        assertTrue("both lines", drawn(card).containsAll(listOf(0xFF0000, 0x0000FF)))
        assertTrue("points and labels wait for a touch", labels(card).none { it.isShown })
        val described = card.contentDescription
        // The first line's third point, 4.24 units from the finger; the other line's is far over it.
        tapGraph(card, 113.6 + 3, 71.8 + 3)
        val shown = texts(card)
        assertTrue("$shown", shown.containsAll(listOf("Hall", "22.75", "°C", "4:08 PM - 6:08 PM")))
        assertFalse("the touched entity's name, not the card's", "Climate" in shown)
        assertEquals("only the touched line", listOf(true, false), listOf(0xFF0000, 0x0000FF).map { it in drawn(card) })
        assertEquals("the hovered labels, whole", listOf(1f, 1f), labels(card).filter { it.isShown }.map { it.alpha })
        assertEquals("the card keeps its height", height, card.measuredHeight)
        assertEquals("Hall, 22.75 °C, 4:08 PM - 6:08 PM", card.contentDescription)
        assertEquals("the graph takes the tap", emptyList<String>(), opened)
        // `.state__time` in Home Assistant: 117 by 21.27 px at 17, 91.73 of a card with its 1 px border.
        val under = all(card).filterIsInstance<TextView>().single { it.isShown && " - " in it.text }
        var top = 0
        var v: View = under
        while (v !== card) { top += v.top; v = v.parent as View }
        assertEquals("the times' line box, dp", 91.73f, top / 1.5f, 1f)
        // Where there's no point, the state is back and the points stay.
        tapGraph(card, 250.0, 98.0)
        assertTrue("${texts(card)}", texts(card).containsAll(listOf("Climate", "31.5")) && texts(card).none { " - " in it })
        assertEquals(described, card.contentDescription)
        assertTrue(labels(card).all { it.isShown })
    }

    @Test
    fun aTouchedBarIsHalfOpaqueAndTheOthersStay() {
        state("sensor.a", "7", "unit_of_measurement" to "kWh", "friendly_name" to "Solar")
        climb("sensor.a", 1.0, 1.0, hours = 168)
        val card = card(""""entities": [{"entity": "sensor.a", "color": "#ff0000"}], "hours_to_show": 168, "group_by": "date", "aggregate_func": "max", "show": {"graph": "bar"}""")
        assertEquals(setOf(0xFF0000), drawn(card))
        // The first bar is the lowest, 10 px high; the finger lands 15 over it.
        val first = chart(card).hit(40f * 1.494f, 75f * 1.494f)!!
        assertEquals(0, first.interval)
        tapGraph(card, 40.0, 75.0)
        assertTrue("${texts(card)}", texts(card).contains("6 Fri, 12:00 AM - 6 Fri, 11:59 PM"))
        val c = chart(card)
        val b = Bitmap.createBitmap(c.width, c.height, Bitmap.Config.ARGB_8888).also { c.draw(Canvas(it)) }
        fun alphaAt(x: Double) = b.getPixel((x * c.width / 500).toInt(), c.height - 4) ushr 24
        assertEquals(128, alphaAt(35.0))
        assertEquals(255, alphaAt(110.0))
    }

    @Test
    fun aFingerReachesAPointAsFarAsGeckoViewsDoes() {
        state("sensor.a", "20")
        climb("sensor.a", 20.0, 0.5)
        val c = chart(card(""""entities": ["sensor.a"]"""))
        val s = c.width / 500f
        // The first point sits 22.7 units in; what's left of it reaches past the graph's edge.
        val first = c.hit(22.73f * s, 86f * s)!!
        assertEquals(0, first.at)
        assertEquals("a smoothed line's first point ends the second interval", 1, first.interval)
        // The highest point, at 477.3, 14.3 of the graph: 18 dp down, and 24 to the right.
        assertEquals("under it", listOf(10, null), listOf(-3, 3).map { c.hit(477.3f * s, 14.3f * s + 18 * 1.5f + it)?.at })
        assertEquals("beside it", listOf(10, null), listOf(-3, 3).map { c.hit(477.3f * s + 24 * 1.5f + it, 14.3f * s)?.at })
    }

    @Test
    fun theStateIsBackAfterATouchElsewhereAMinuteOrTheCardsLeaving() {
        state("sensor.a", "31.5", "friendly_name" to "Hall")
        climb("sensor.a", 20.0, 0.5)
        val card = card(""""entities": ["sensor.a"]""")
        fun touched() = texts(card).any { " - " in it }
        val elsewhere = View(card.context).also { (card.parent as ViewGroup).addView(it) }

        tapGraph(card, 250.0, 50.0)
        assertTrue(touched())
        touch(elsewhere, 1f, 1f)
        assertFalse("a touch elsewhere", touched())
        assertTrue(labels(card).none { it.isShown })

        tapGraph(card, 250.0, 50.0)
        ShadowLooper.idleMainLooper(59, TimeUnit.SECONDS)
        assertTrue("a minute isn't over", touched())
        tapGraph(card, 250.0, 50.0)
        ShadowLooper.idleMainLooper(59, TimeUnit.SECONDS)
        assertTrue("a touch on it starts the minute again", touched())
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
        assertFalse("a minute", touched())

        tapGraph(card, 250.0, 50.0)
        card.setViewHidden(true)
        card.setViewHidden(false)
        ShadowLooper.idleMainLooper()
        assertFalse("another view was shown", touched())

        tapGraph(card, 250.0, 50.0)
        (card.parent as ViewGroup).removeView(card)
        assertTrue("off the page", all(card).filterIsInstance<TextView>().none { " - " in it.text && it.visibility == View.VISIBLE })
    }

    @Test
    fun oneCardAtATimeIsTouched() {
        state("sensor.a", "31.5")
        climb("sensor.a", 20.0, 0.5)
        val one = card(""""entities": ["sensor.a"]""")
        val two = card(""""entities": ["sensor.a"]""")
        tapGraph(one, 250.0, 50.0)
        tapGraph(two, 250.0, 50.0)
        assertEquals(listOf(false, true), listOf(one, two).map { c -> texts(c).any { " - " in it } })
    }

    @Test
    fun aGroupedLegendsDotOpensItsSeriesInsteadOfTheFirstEntity() {
        state("sensor.a", "31.5", "friendly_name" to "Hall")
        state("sensor.b", "62", "friendly_name" to "Bath")
        climb("sensor.a", 20.0, 0.5)
        climb("sensor.b", 40.0, 1.0)
        val card = card(""""group":true,"entities":["sensor.a","sensor.b"]""", width = 320)
        val layout = all(card).filterIsInstance<MiniGraphLayout>().single()
        val dot = layout.legend.last().dot
        touch(card, layout.left + dot.x + dot.width / 2f, layout.top + dot.y + dot.height / 2f)
        assertEquals(listOf("sensor.b"), opened)
        assertEquals("Bath, 62, Current", card.contentDescription)
    }

    @Test
    fun aLegendsNameShowsItsState() {
        state("sensor.a", "31.5", "friendly_name" to "Hall")
        state("sensor.b", "62", "friendly_name" to "Bath")
        climb("sensor.a", 20.0, 0.5)
        climb("sensor.b", 40.0, 1.0)
        val card = card(""""entities": ["sensor.a", "sensor.b"], "tap_action": {"action": "none"}""")
        all(card).filterIsInstance<TextView>().last { it.text.toString() == "Bath" }.performClick()
        settle(card)
        assertTrue("${texts(card)}", texts(card).containsAll(listOf("62", "Current")))
        assertEquals("Bath, 62, Current", card.contentDescription)
        // TalkBack activates it without a touch: it goes away by itself all the same.
        ShadowLooper.idleMainLooper(61, TimeUnit.SECONDS)
        assertFalse("${texts(card)}", "Current" in texts(card))
    }

    @Test
    fun aTapOnTheRestOfTheCardEndsTheValueAndKeepsTheHover() {
        state("sensor.a", "31.5", "friendly_name" to "Hall")
        climb("sensor.a", 20.0, 0.5)
        val card = card(""""entities": ["sensor.a"], "tap_action": {"action": "none"}""")
        fun middle(text: String): Pair<Float, Float> {
            val tv = all(card).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == text }
            var x = tv.width / 2f
            var y = tv.height / 2f
            var v: View = tv
            while (v !== card) { x += v.left; y += v.top; v = v.parent as View }
            return x to y
        }
        for (part in listOf("Hall", "22.75")) {
            tapGraph(card, 113.6, 71.8)
            assertTrue("${texts(card)}", texts(card).any { " - " in it })
            middle(part).let { (x, y) -> touch(card, x, y) }
            assertTrue("$part: ${texts(card)}", texts(card).none { " - " in it } && "31.5" in texts(card))
            assertTrue("$part: still hovered", labels(card).filter { l -> l.childCount > 0 }.all { it.isShown })
        }
    }

    @Test
    fun extremaBelongToAGraphedFirstEntity() {
        state("sensor.a", "31.5", "friendly_name" to "Hall")
        state("sensor.b", "62", "friendly_name" to "Bath")
        climb("sensor.a", 20.0, 0.5)
        climb("sensor.b", 40.0, 1.0)
        val hidden = """{"entity": "sensor.a", "show_graph": false}"""
        fun height(entities: String, show: String) = card(""""entities": [$entities], "show": {"legend": false$show}""").measuredHeight
        val plain = height("""$hidden, "sensor.b"""", "")
        assertEquals("updateEntity reads nothing for it, so there are no extrema", plain, height("""$hidden, "sensor.b"""", """, "extrema": true, "average": true"""))
        val again = card(""""entities": [$hidden, "sensor.a"], "show": {"extrema": true}""")
        assertTrue("another entry graphs the same entity: ${texts(again)}", texts(again).containsAll(listOf("Min", "20", "Max", "31.5")))
    }

    @Test
    fun aNumberThatIsNoMappedStateStaysANumberInTheExtrema() {
        state("sensor.a", "1")
        // `Number.isInteger("1")` is false for the state as it came, where a mapped one is its place in the map (main.js:727-730).
        history["sensor.a"] = listOf(5.0 to "0", 3.0 to "1").map { (h, s) -> NOW / 1000.0 - h * 3600 to s }
        val numbers = texts(card(""""entities": ["sensor.a"], "state_map": ["off", "on"], "show": {"extrema": true}"""))
        assertEquals("$numbers", listOf("0", "1"), listOf("Min", "Max").map { numbers[numbers.indexOf(it) + 1] })
        history["sensor.a"] = listOf(5.0 to "off", 3.0 to "on").map { (h, s) -> NOW / 1000.0 - h * 3600 to s }
        val states = texts(card(""""entities": ["sensor.a"], "state_map": ["off", "on"], "show": {"extrema": true}"""))
        assertEquals("$states", listOf("off", "on"), listOf("Min", "Max").map { states[states.indexOf(it) + 1] })
    }

    @Test
    fun aCardHiddenDuringItsFirstBuildDrawsOnceItsBack() = withGraphWork {
        state("sensor.a", "31.5")
        climb("sensor.a", 20.0, 0.5)
        val answers = ArrayList<() -> Unit>()
        held = answers
        val card = card(""""entities": [{"entity": "sensor.a", "color": "#ff0000"}], "points_per_hour": 30, "show": {"labels": true}""")
        answers[0]()
        ShadowLooper.shadowMainLooper().runOneTask()
        // The answer is in and its graph on the way when another view is shown; the card comes back scrolled out of the band.
        card.visibility = View.INVISIBLE
        card.setCulled(true)
        settle(card)
        card.visibility = View.VISIBLE
        card.setCulled(false)
        settle(card)
        settle(card)
        assertTrue("its graph", 0xFF0000 in drawn(card))
        assertEquals("from the history it had", 1, answers.size)
    }

    @Test
    fun aCardHiddenBeforeItsFirstAnswerReadsAgainOnceItsBack() = withGraphWork {
        state("sensor.a", "31.5")
        climb("sensor.a", 20.0, 0.5)
        val answers = ArrayList<() -> Unit>()
        held = answers
        val card = card(""""entities": [{"entity": "sensor.a", "color": "#ff0000"}]""")
        card.visibility = View.INVISIBLE
        org.robolectric.shadows.ShadowLooper.idleMainLooper(dev.glassworks.engine.vitro.ui.CardGate.KEEP_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        answers[0]()
        card.setCulled(true)
        settle(card)
        card.visibility = View.VISIBLE
        card.setCulled(false)
        settle(card)
        assertEquals("the answer it dropped is asked for again", 2, answers.size)
    }

    private val door = """"entities": ["binary_sensor.door"], "state_map": [{"value": "off", "label": "Closed"}, {"value": "on", "label": "Open"}]"""

    @Test
    fun aStateMapGraphsAndNamesStatesThatArentNumbers() {
        state("binary_sensor.door", "on", "device_class" to "door", "friendly_name" to "Front door")
        val hour = 3600.0
        history["binary_sensor.door"] = listOf(24.0 to "off", 9.0 to "on", 8.0 to "unavailable", 7.0 to "on", 1.0 to "off").map { (h, s) -> NOW / 1000.0 - h * hour + 1 to s }
        val card = card("""$door, "points_per_hour": 1, "show": {"labels": true, "extrema": true}""")
        val shown = texts(card)
        assertEquals("the state and the bounds and extrema: $shown", 3, shown.count { it == "Open" })
        assertEquals("$shown", 2, shown.count { it == "Closed" })
        val c = chart(card)
        // Smoothed, as the card draws a binary sensor too: its points sit between the intervals.
        assertEquals(1, c.hit(11f * c.width / 500, 88f * c.width / 500)!!.interval)
        // Half way between two states there's no label for: the number.
        assertEquals(0.5, c.hit(500f * 14.5f / 23 * c.width / 500, 50f * c.width / 500)!!.value, 1e-9)
    }

    @Test
    fun aLabelIsPlainTextOnOneLine() {
        state("binary_sensor.door", "on")
        history["binary_sensor.door"] = listOf(NOW / 1000.0 - 3600 to "on")
        val long = "<b>Open</b> " + "with every light in the house off and all of the doors locked"
        val card = card(""""entities": ["binary_sensor.door"], "state_map": [{"value": "on", "label": "$long"}]""")
        val value = all(card).filterIsInstance<TextView>().first { it.text.startsWith("<b>") }
        assertEquals(long, value.text.toString())
        assertEquals(1, value.lineCount)
        assertTrue("cut inside the card", value.width < card.width && (value.layout.getEllipsisCount(0) > 0 || value.layout.text.endsWith("…")))
    }

    @Test
    fun withoutAHistoryTheCardWaitsWithASpinner() {
        state("sensor.a", "unavailable", "friendly_name" to "Hall")
        held = ArrayList()
        val card = card(""""entities": ["sensor.a"], "show": {"extrema": true, "labels": true}""")
        val loading = card.measuredHeight
        assertTrue("nothing while its answer is on its way", all(card).none { it is HaSpinner })
        held!!.forEach { it() }
        settle(card)
        // Home Assistant's card is 150.61 px high with its border: its graph's 36 px in place of a graph and no extrema.
        assertEquals(150.61f, card.measuredHeight / 1.5f, 1f)
        assertTrue(all(card).single { it is HaSpinner }.isShown)
        assertTrue(labels(card).none { it.isShown })
        assertTrue("NaN" in texts(card))

        climb("sensor.a", 20.0, 0.5)
        held = null
        card.setViewHidden(true)
        later = 6 * 60_000L
        ShadowLooper.idleMainLooper(6, TimeUnit.MINUTES)
        card.setViewHidden(false)
        settle(card)
        assertTrue("its history came", all(card).none { it is HaSpinner })
        assertEquals("as high as it waited", loading, card.measuredHeight)
        assertTrue("Max" in texts(card))
    }

    @Test
    fun aDenseGraphIsWorkedOutElsewhereAndKeepsTheLastHistory() = withGraphWork {
        state("sensor.a", "1")
        climb("sensor.a", 20.0, 0.5)
        val answers = ArrayList<() -> Unit>()
        held = answers
        val card = card(""""entities": [{"entity": "sensor.a", "color": "#ff0000"}], "points_per_hour": 30, "show": {"labels": true}""")
        val height = card.measuredHeight
        answers.single().invoke()
        ShadowLooper.idleMainLooper()
        // A second read answers while the first one's graph is still being made.
        card.setViewHidden(true)
        later = 6 * 60_000L
        ShadowLooper.idleMainLooper(6, TimeUnit.MINUTES)
        card.setViewHidden(false)
        climb("sensor.a", 70.0, 0.0)
        answers[answers.size - 1]()
        settle(card)
        settle(card)
        assertEquals("70", (labels(card)[0].getChildAt(0) as TextView).text.toString())
        assertEquals(height, card.measuredHeight)
    }

    private companion object {
        /** 2026-11-12 10:08 in Chicago, the parity harness's instant. */
        const val NOW = 1_794_499_680_000L
    }
}
