/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleSliderFrame
import dev.glassworks.engine.vitro.cards.BubbleSubButtonView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.BubbleSlider
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import kotlin.math.abs

/** Bubble Card's slider button (#3363): its values against Bubble's own code, and the finger that moves it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h600dp-mdpi")
class BubbleSliderTest {
    private fun attributes(o: JSONObject): Map<String, Any?> = o.keys().asSequence().associateWith { o.get(it) }

    /** What Bubble Card 3.4.3's helpers.js and changes.js answer, run in Node over the same states and settings. */
    @Test fun itsValuesAndCallsAreBubbles() {
        val rows = JSONArray(javaClass.getResource("/dev/glassworks/engine/vitro/bubble-sliders.json")!!.readText())
        val wrong = ArrayList<String>()
        fun number(v: Any?): Double? = (v as? Number)?.toDouble() ?: (v as? String)?.toDoubleOrNull()
        fun same(a: Any?, b: Any?): Boolean = when {
            a is JSONArray && b is JSONArray -> a.length() == b.length() && (0 until a.length()).all { same(a.get(it), b.get(it)) }
            else -> number(a)?.let { x -> number(b)?.let { abs(x - it) < 1e-6 } } ?: (a == b)
        }
        for (i in 0 until rows.length()) {
            val r = rows.getJSONObject(i)
            val s = EntityState(r.getString("id"), r.getString("state"), attributes(r.getJSONObject("attributes")))
            val slider = BubbleSlider(r.getJSONObject("config"), s.entityId, celsius = true)
            val on = r.getBoolean("on")
            val what = "${r.getString("what")} ${s.state} ${r.get("attributes")} ${r.get("config")}"
            if (!same(slider.percentage(s, on), r.get("percent"))) wrong += "$what: ${slider.percentage(s, on)}, Bubble ${r.get("percent")}"
            val to = r.getJSONArray("to")
            for (k in 0 until to.length()) {
                val t = to.getJSONObject(k)
                val p = t.getDouble("p")
                val shown = slider.shown(s, p, on)?.let { (v, unit) -> if (unit.isEmpty()) v.toPlainString() else "${v.toPlainString()} $unit" } ?: "0%"
                if (shown != t.getString("shown")) wrong += "$what at $p: $shown, Bubble ${t.getString("shown")}"
                val calls = slider.calls(s, p, on)
                val bubbles = t.getJSONArray("calls")
                val equal = calls.size == bubbles.length() && calls.withIndex().all { (n, c) ->
                    val b = bubbles.getJSONArray(n); val data = b.getJSONObject(1)
                    "${c.domain}.${c.service}" == b.getString(0) && c.data.keys().asSequence().toSet() == data.keys().asSequence().toSet() && data.keys().asSequence().all { same(c.data.get(it), data.get(it)) }
                }
                if (!equal) wrong += "$what at $p: ${calls.map { "${it.service} ${it.data}" }}, Bubble $bubbles"
            }
        }
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
        assertTrue(rows.length() > 40)
    }

    // ---- the finger

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val did = ArrayList<String>()
    private val targets = ArrayList<String>()
    private fun record(domain: String, service: String, data: JSONObject?) {
        targets += data?.optString("entity_id").orEmpty()
        val values = data?.let { JSONObject(it.toString()).apply { remove("entity_id") } }
        did += "$domain.$service $values"
    }
    private val store = EntityStore().apply {
        putLocal(EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp", "brightness" to 128)))
        putLocal(EntityState("input_number.target", "13", mapOf("friendly_name" to "Target", "min" to 0, "max" to 70, "step" to 1)))
        putLocal(EntityState("sensor.battery", "40", mapOf("friendly_name" to "Battery", "unit_of_measurement" to "%")))
    }
    /** What Home Assistant answers a call with, by its service; null: nothing yet. It comes on the socket's thread. */
    private val waiting = ArrayList<Pair<String, (Boolean) -> Unit>>()
    private fun answer(service: String, ok: Boolean) {
        val (_, done) = waiting.single { it.first == service }.also(waiting::remove)
        Thread { done(ok) }.apply { start(); join() }
        ShadowLooper.idleMainLooper()
    }
    private var scrolls = false
    private lateinit var scroller: ScrollView

    private var haConfig = JSONObject()

    private fun show(more: String = "", entity: String = "light.lamp", inline: Boolean = false): BubbleSliderFrame {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, haConfig = { haConfig }, callService = { d, s, data, _ -> record(d, s, data) },
            callServiceThen = { d, s, data, _, done -> record(d, s, data); waiting += s to done },
            navigate = { did += "to $it" }, openMoreInfo = { did += "info $it" }, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val card = BubbleCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:bubble-card", "card_type": "button", "button_type": "slider", "entity": "$entity"$more}""")))
        // The page around it, whose scroll takes a finger that moves up or down.
        val page = object : FrameLayout(activity) {
            override fun requestDisallowInterceptTouchEvent(disallow: Boolean) { scrolls = !disallow; super.requestDisallowInterceptTouchEvent(disallow) }
        }
        page.addView(card, FrameLayout.LayoutParams(500, 100).apply { leftMargin = 100 })
        page.minimumHeight = 3000
        activity.setContentView(ScrollView(activity).also { it.addView(page); scroller = it })
        ShadowLooper.idleMainLooper()
        lay()
        did.clear()
        targets.clear()
        val sliders = ParityViews.all(page).filterIsInstance<BubbleSliderFrame>()
        return if (inline) sliders.single { it.parent is BubbleSubButtonView } else sliders.single()
    }

    private fun lay() {
        scroller.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        scroller.layout(0, 0, 960, 600)
    }

    private var down = 0L
    private fun BubbleSliderFrame.send(action: Int, x: Float, y: Float = 25f) {
        if (action == MotionEvent.ACTION_DOWN) down = SystemClock.uptimeMillis()
        val root = activity.window.decorView
        val at = IntArray(2).also(::getLocationInWindow)
        MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at[0] + x, at[1] + y, 0).let { root.dispatchTouchEvent(it); it.recycle() }
    }
    private fun pass(ms: Long) = ShadowLooper.idleMainLooper(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
    private fun BubbleSliderFrame.slide(from: Float, to: Float) {
        send(MotionEvent.ACTION_DOWN, from)
        for (i in 1..5) { pass(16); send(MotionEvent.ACTION_MOVE, from + (to - from) * i / 5) }
        send(MotionEvent.ACTION_UP, to)
        pass(20)
    }

    private fun inline(extra: String = "") = show(""", "sub_button":{"main":[{"entity":"input_number.target",
        "sub_button_type":"slider", "always_visible":true, "width":160, "min_value":10, "max_value":50, "step":5$extra}]}""", inline = true)

    @Test fun percentageUnitsKeepTheFractionAndPrecisionOfSensorsAndNumbers() {
        for (domain in listOf("sensor", "number", "input_number")) {
            val id = "$domain.level"
            val slider = BubbleSlider(JSONObject(), id, celsius = true)
            fun text(attrs: Map<String, Any>) = slider.actual(EntityState(id, "63.5", attrs), true)!!.let { (n, unit) -> "$n $unit".trim() }
            val percent = mapOf("unit_of_measurement" to "%")
            assertEquals(domain, "63.5 %", text(percent))
            assertEquals(domain, "63.50 %", text(percent + ("precision" to 2)))
            assertEquals(domain, "64 %", text(percent + ("precision" to 0)))
            assertEquals(domain, if (domain == "sensor") "64 %" else "63.5", text(emptyMap()))
        }
    }

    @Test fun inlineSliderStopsWhenItsHostGoesUnavailableAndRecoversWithIt() {
        val sub = inline()
        val lamp = store["light.lamp"]!!
        sub.send(MotionEvent.ACTION_DOWN, 45f)
        sub.send(MotionEvent.ACTION_MOVE, 115f)
        store.putLocal(EntityState("light.lamp", "unavailable", emptyMap()))
        // Release before the queued host redraw.
        sub.send(MotionEvent.ACTION_UP, 120f)
        sub.slide(45f, 119f)
        assertTrue(did.toString(), did.isEmpty())
        assertFalse(sub.isEnabled)
        store.putLocal(lamp)
        pass(20)
        sub.slide(45f, 119f)
        assertEquals(listOf("""input_number.set_value {"value":40}"""), did)
    }

    @Test fun aClimateReplyCannotSendATemperatureAfterTheHostBecameUnavailable() {
        store.putLocal(EntityState("climate.hall", "off", mapOf("temperature" to 20, "min_temp" to 10, "max_temp" to 30)))
        val sub = show(""", "sub_button":[{"entity":"climate.hall","sub_button_type":"slider","always_visible":true,"width":160}]""", inline = true)
        sub.slide(40f, 120f)
        assertEquals(listOf("climate.turn_on {}"), did)
        store.putLocal(EntityState("light.lamp", "unavailable", emptyMap()))
        answer("turn_on", ok = true)
        assertEquals(listOf("climate.turn_on {}"), did)
    }

    @Test fun inlineSliderKeepsTheActualValueUntilTheFingerMovesAndNeverMovesTheHost() {
        val sub = inline()
        assertEquals("13", sub.number.text)
        assertEquals(160, sub.width)
        sub.slide(45f, 119f)
        assertEquals(listOf("""input_number.set_value {"value":40}"""), did)
        assertEquals("40", sub.number.text)
        did.clear()
        sub.send(MotionEvent.ACTION_DOWN, 50f)
        sub.send(MotionEvent.ACTION_UP, 50f)
        pass(500)
        assertTrue(did.toString(), did.isEmpty())
    }

    @Test fun inlineSliderYieldsToScrollingAndCancellationAndHonorsReadOnly() {
        val sub = inline()
        sub.send(MotionEvent.ACTION_DOWN, 55f, 25f)
        for (y in listOf(17f, 3f, -30f, -75f)) { pass(16); sub.send(MotionEvent.ACTION_MOVE, 54f, y) }
        assertTrue("the page scrolls: ${scroller.scrollY}", scroller.scrollY > 20)
        sub.send(MotionEvent.ACTION_UP, 54f, -75f)
        pass(500)
        assertTrue(did.toString(), did.isEmpty())
        val fresh = inline()
        fresh.send(MotionEvent.ACTION_DOWN, 25f)
        fresh.send(MotionEvent.ACTION_MOVE, 98f)
        fresh.send(MotionEvent.ACTION_CANCEL, 98f)
        pass(500)
        assertEquals("13", fresh.number.text)
        assertTrue(did.toString(), did.isEmpty())
        inline(""", "read_only_slider":true""").slide(30f, 140f)
        assertTrue(did.toString(), did.isEmpty())
    }

    @Test fun inlineSliderHidingDuringADragCancelsItEvenWithATapToSlideParent() {
        val sub = show(""", "tap_to_slide":true, "sub_button":[{"entity":"input_number.target",
            "sub_button_type":"slider", "always_visible":true, "width":160,
            "visibility":[{"condition":"state","entity":"light.lamp","state":"on"}]}]""", inline = true)
        sub.send(MotionEvent.ACTION_DOWN, 30f)
        sub.send(MotionEvent.ACTION_MOVE, 80f)
        assertTrue(sub.dragging)
        store.putLocal(EntityState("light.lamp", "off", emptyMap()))
        pass(20)
        assertEquals(View.GONE, (sub.parent as View).visibility)
        assertFalse(sub.dragging)
        sub.send(MotionEvent.ACTION_UP, 100f)
        pass(500)
        assertTrue(did.toString(), did.isEmpty())
    }

    @Test fun inlineTapToSlideUsesTheSubButtonDirectionAndLimits() {
        val sub = inline(""", "tap_to_slide":true, "slider_fill_orientation":"right" """)
        sub.send(MotionEvent.ACTION_DOWN, 120f)
        sub.send(MotionEvent.ACTION_UP, 120f)
        pass(500)
        assertEquals(listOf("""input_number.set_value {"value":20}"""), did)
    }

    @Test fun aSidewaysSlideSendsWhereItEndsAndATapStillToggles() {
        val s = show()
        assertEquals(50.2, s.percentage, 0.1)
        s.slide(200f, 375f)
        assertEquals("75% of 500 px, once, as the finger lifts", listOf("""light.turn_on {"brightness":191}"""), did)
        assertEquals("it stays there until Home Assistant answers", 75.0, s.percentage, 0.01)
        did.clear()
        s.send(MotionEvent.ACTION_DOWN, 300f); pass(60); s.send(MotionEvent.ACTION_UP, 300f); pass(500)
        assertEquals(1, did.size)
        assertTrue(did.toString(), did.single().startsWith("light.turn_off"))
    }

    /** On purpose: Bubble leaves a slider where the finger did (#3799's PR). */
    @Test fun aSliderGoesBackWhenHomeAssistantRefusesOrSaysNothing() {
        for (more in listOf("", """, "tap_to_slide": true""")) {
            val s = show(more)
            s.slide(200f, 375f)
            answer("turn_on", ok = false); pass(600)
            assertEquals("refused$more", 50.2f, s.track.at, 0.1f)
            s.slide(200f, 375f)
            answer("turn_on", ok = true); pass(600)
            assertEquals("taken, and its new state is on its way", 75f, s.track.at, 0.1f)
            pass(5_000L); pass(600)
            assertEquals("nothing changed", 50.2f, s.track.at, 0.1f)
            // An earlier one's no doesn't count once another is on its way, nor while a finger is on it.
            s.slide(200f, 375f); val first = waiting.removeAt(0)
            s.slide(200f, 250f)
            first.second(false); pass(600)
            assertEquals(50f, s.track.at, 0.1f)
            s.send(MotionEvent.ACTION_DOWN, 200f); for (x in listOf(240f, 300f, 400f)) { pass(16); s.send(MotionEvent.ACTION_MOVE, x) }
            answer("turn_on", ok = false); pass(5_000L)
            assertEquals(80f, s.track.at, 0.1f)
            s.send(MotionEvent.ACTION_CANCEL, 400f); pass(600)
            did.clear(); waiting.clear()
        }
        // A color slider's cursor too.
        val s = show(""", "light_slider_type": "hue"""")
        s.slide(100f, 250f); answer("turn_on", ok = false); pass(600)
        assertEquals(0f, s.track.at, 0.1f)
    }

    /** `updateEntity`: a climate that is off gets its temperature once it's on (#3799). */
    @Test fun aClimateThatIsOffIsTurnedOnFirst() {
        store.putLocal(EntityState("climate.hall", "off", mapOf("friendly_name" to "Hall", "temperature" to 20, "min_temp" to 10, "max_temp" to 30)))
        val s = show(entity = "climate.hall")
        s.slide(200f, 250f)
        assertEquals("one thing at a time", listOf("climate.turn_on {}"), did)
        // Another slide before the answer: only the last value counts, and it isn't turned on twice.
        s.slide(200f, 375f)
        assertEquals(1, did.size)
        answer("turn_on", ok = true)
        assertEquals(listOf("climate.turn_on {}", """climate.set_temperature {"temperature":25}"""), did)
        answer("set_temperature", ok = true)
        did.clear()
        // Refused: no temperature, and the slider goes back.
        s.slide(200f, 250f); answer("turn_on", ok = false); pass(600)
        assertEquals(listOf("climate.turn_on {}"), did)
        assertEquals(0f, s.track.at, 0.1f)
        did.clear()
        // The display resets after five seconds, but a slow thermostat still gets the latest temperature.
        s.slide(200f, 250f); pass(22_000L); s.slide(200f, 375f); pass(3_000L)
        assertEquals("another slide starts the 5 s again", 75f, s.track.at, 0.1f)
        pass(2_600L)
        assertEquals(0f, s.track.at, 0.1f)
        pass(6_400L)
        answer("turn_on", ok = true)
        assertEquals(listOf("climate.turn_on {}", """climate.set_temperature {"temperature":25}"""), did)
        answer("set_temperature", ok = true)
        did.clear()
        // After thirty seconds a late answer no longer sends anything.
        s.slide(200f, 250f); pass(31_000L)
        answer("turn_on", ok = true)
        assertEquals(listOf("climate.turn_on {}"), did)
        s.slide(200f, 250f); pass(31_000L); s.slide(200f, 375f)
        assertEquals("never answered", List(3) { "climate.turn_on {}" }, did)
        val (first, second) = waiting.toList(); waiting.clear()
        first.second(true); ShadowLooper.idleMainLooper()
        assertEquals("the first one's answer says nothing about the second", 3, did.size)
        second.second(true); ShadowLooper.idleMainLooper()
        assertEquals("""climate.set_temperature {"temperature":25}""", did.last())
    }

    /** A temperature that goes out by itself is newer than one that waits for the climate to be on. */
    @Test fun anOlderTemperatureNeverFollowsANewerOne() {
        fun climate(state: String) = EntityState("climate.hall", state, mapOf("friendly_name" to "Hall", "temperature" to 20, "min_temp" to 10, "max_temp" to 30))
        for (more in listOf("", """, "slider_live_update": true""")) {
            store.putLocal(climate("off")); waiting.clear()
            val s = show(more, "climate.hall")
            s.slide(200f, 250f)
            assertEquals(more, listOf("climate.turn_on {}"), did)
            store.putLocal(climate("heat")); s.render(store["climate.hall"]); ShadowLooper.idleMainLooper()
            pass(300)
            s.slide(200f, 375f)
            assertEquals(more, """climate.set_temperature {"temperature":25}""", did.last())
            val sent = did.toList()
            answer("turn_on", ok = true); pass(300)
            assertEquals("nothing after it$more", sent, did)
        }
    }

    private fun value(n: Int, max: Int = 100) = store.putLocal(EntityState("input_number.target", n.toString(),
        mapOf("friendly_name" to "Target", "min" to 0, "max" to max, "step" to 1)))

    @Test fun relativeSlidesStartAtTheReadingDuringAnAnimation() {
        realFrames()
        value(20)
        store.putLocal(EntityState("input_number.host", "30", mapOf("min" to 0, "max" to 100, "step" to 1)))
        val sub = show(""", "sub_button":[{"entity":"input_number.target","sub_button_type":"slider","always_visible":true,
            "width":160,"relative_slide":true,"tap_to_slide":true}]""", "input_number.host", inline = true)
        pass(50)
        value(80)
        sub.render(store["input_number.target"])
        repeat(15) { pass(16) }
        assertEquals("80", sub.number.text)
        assertTrue("still animating: ${sub.track.at}", sub.track.at < 80)
        sub.send(MotionEvent.ACTION_DOWN, 60f)
        sub.send(MotionEvent.ACTION_UP, 60f)
        assertEquals(listOf("input_number.target"), targets)
        assertEquals(listOf("""input_number.set_value {"value":80}"""), did)
    }

    @Test fun anIncrementUsesTheExactStepAfterAnUpdate() {
        value(10, 1000)
        val s = show(entity = "input_number.target")
        value(124, 1000)
        pass(40)
        assertTrue(s.press(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(listOf("""input_number.set_value {"value":125}"""), did)
    }

    private fun wakeAfterRangeChange(max: Int) {
        fun climate(mode: String, limit: Int) = EntityState("climate.hall", mode,
            mapOf("temperature" to 68, "min_temp" to 60, "max_temp" to limit, "target_temp_step" to 1))
        store.putLocal(climate("off", 80))
        val s = show(""", "tap_to_slide":true""", "climate.hall")
        s.send(MotionEvent.ACTION_DOWN, 250f)
        s.send(MotionEvent.ACTION_UP, 250f)
        assertEquals(listOf("climate.turn_on {}"), did)
        store.putLocal(climate("heat", max))
        pass(50)
        answer("turn_on", true)
    }

    @Test fun aWiderRangeCannotReinterpretTheChosenTemperature() {
        wakeAfterRangeChange(90)
        assertEquals(listOf("climate.turn_on {}", """climate.set_temperature {"temperature":70}"""), did)
        assertEquals(listOf("climate.hall", "climate.hall"), targets)
    }

    @Test fun aNarrowerRangeCanInvalidateTheChosenTemperature() {
        wakeAfterRangeChange(68)
        assertEquals(listOf("climate.turn_on {}"), did)
    }

    @Test fun aSecondSliderSupersedesTheFirstSlidersPendingWake() {
        fun climate(state: String) = store.putLocal(EntityState("climate.hall", state,
            mapOf("temperature" to 20, "min_temp" to 10, "max_temp" to 30)))
        climate("off")
        val sub = show(""", "sub_button":[{"sub_button_type":"slider","always_visible":true,"width":160}]""",
            "climate.hall", inline = true)
        sub.slide(40f, 120f)
        assertEquals(listOf("climate.turn_on {}"), did)
        climate("heat")
        pass(300)
        val main = ParityViews.all(scroller).filterIsInstance<BubbleSliderFrame>().single { it !== sub }
        main.slide(140f, 225f)
        assertEquals("""climate.set_temperature {"temperature":19}""", did.last())
        answer("turn_on", true)
        pass(300)
        assertEquals(listOf("climate.turn_on {}", """climate.set_temperature {"temperature":19}"""), did)
    }

    private fun leavePage() = activity.setContentView(FrameLayout(activity))

    @Test fun leavingThePageFlushesAReleaseButNotALiveDrag() {
        realFrames()
        for (release in listOf(true, false)) {
            value(10)
            val s = show(""", "slider_live_update":true,"tap_to_slide":true""", "input_number.target")
            pass(250)
            s.send(MotionEvent.ACTION_DOWN, 100f)
            s.send(MotionEvent.ACTION_MOVE, 200f)
            s.send(MotionEvent.ACTION_MOVE, 225f)
            if (release) s.send(MotionEvent.ACTION_UP, 250f)
            val expected = mutableListOf("""input_number.set_value {"value":40}""")
            assertEquals(expected, did)
            leavePage()
            assertFalse(s.isAttachedToWindow)
            if (release) expected += """input_number.set_value {"value":50}"""
            assertEquals(expected, did)
            pass(300)
            assertEquals(expected, did)
        }
    }

    @Test fun aVisibilityConditionHidingTheSliderFlushesItsReleaseOnce() {
        realFrames()
        value(10)
        val s = show(""", "sub_button":[{"entity":"input_number.target","sub_button_type":"slider","always_visible":true,
            "width":160,"tap_to_slide":true,"slider_live_update":true,
            "visibility":[{"condition":"state","entity":"light.lamp","state":"on"}]}]""", inline = true)
        pass(250)
        s.send(MotionEvent.ACTION_DOWN, 40f)
        s.send(MotionEvent.ACTION_MOVE, 80f)
        s.send(MotionEvent.ACTION_UP, 120f)
        assertEquals(listOf("""input_number.set_value {"value":50}"""), did)
        store.putLocal(EntityState("light.lamp", "off", emptyMap()))
        pass(40)
        assertEquals(View.GONE, (s.parent as View).visibility)
        assertEquals(listOf("""input_number.set_value {"value":50}""", """input_number.set_value {"value":75}"""), did)
        leavePage()
        pass(300)
        assertEquals(listOf("input_number.target", "input_number.target"), targets)
    }

    @Test fun aReleasedTemperatureSurvivesLeavingThePage() {
        store.putLocal(EntityState("climate.hall", "off", mapOf("temperature" to 20, "min_temp" to 10, "max_temp" to 30)))
        val s = show(entity = "climate.hall")
        s.slide(200f, 375f)
        leavePage()
        assertFalse(s.isAttachedToWindow)
        pass(12_000)
        answer("turn_on", true)
        assertEquals(listOf("climate.turn_on {}", """climate.set_temperature {"temperature":25}"""), did)
        assertEquals(listOf("climate.hall", "climate.hall"), targets)
    }

    @Test fun aNewerTemperatureWinsEvenAfterTheFirstSliderLeft() {
        val off = EntityState("climate.hall", "off", mapOf("temperature" to 20, "min_temp" to 10, "max_temp" to 30))
        store.putLocal(off)
        val sub = show(""", "sub_button":[{"sub_button_type":"slider","always_visible":true,"width":160}]""",
            "climate.hall", inline = true)
        val main = ParityViews.all(scroller).filterIsInstance<BubbleSliderFrame>().single { it !== sub }
        sub.slide(40f, 120f)
        (sub.parent as android.view.ViewGroup).removeView(sub)
        assertFalse(sub.isAttachedToWindow)
        store.putLocal(off.copy(state = "heat"))
        pass(300)
        main.slide(140f, 225f)
        answer("turn_on", true)
        assertEquals(listOf("climate.turn_on {}", """climate.set_temperature {"temperature":19}"""), did)
    }

    @Test fun cancelDiscardsALiveDragsDeferredTemperature() {
        store.putLocal(EntityState("climate.hall", "off", mapOf("temperature" to 20, "min_temp" to 10, "max_temp" to 30)))
        val s = show(""", "slider_live_update":true,"tap_to_slide":true""", "climate.hall")
        pass(250)
        s.send(MotionEvent.ACTION_DOWN, 100f)
        s.send(MotionEvent.ACTION_MOVE, 225f)
        s.send(MotionEvent.ACTION_MOVE, 250f)
        assertEquals(listOf("climate.turn_on {}"), did)
        s.send(MotionEvent.ACTION_CANCEL, 250f)
        answer("turn_on", true)
        pass(300)
        assertEquals(listOf("climate.turn_on {}"), did)
    }

    private fun releaseNumber(id: String, max: Int = 100, step: Number = 1, x: Float = 250f): BubbleSliderFrame {
        store.putLocal(EntityState(id, "0", mapOf("min" to 0, "max" to max, "step" to step)))
        val s = show(""", "slider_live_update":true,"tap_to_slide":true""", id)
        pass(250)
        s.send(MotionEvent.ACTION_DOWN, 100f)
        s.send(MotionEvent.ACTION_MOVE, 200f)
        pass(20)
        s.send(MotionEvent.ACTION_UP, x)
        assertEquals(1, did.size)
        return s
    }

    @Test fun aWiderRangeDoesNotReinterpretAReleasedNumber() {
        realFrames()
        for (id in listOf("input_number.target", "number.target")) {
            releaseNumber(id)
            store.putLocal(EntityState(id, "40", mapOf("min" to 0, "max" to 200, "step" to 2)))
            pass(220)
            val call = id.substringBefore('.') + ".set_value "
            assertEquals(listOf(call + """{"value":40}""", call + """{"value":50}"""), did)
        }
    }

    @Test fun aNewLimitOrStepRejectsTheReleaseWithoutSubstitution() {
        realFrames()
        for ((max, step) in listOf(45 to 1, 100 to 4)) {
            val s = releaseNumber("input_number.target")
            store.putLocal(EntityState("input_number.target", "20", mapOf("min" to 0, "max" to max, "step" to step)))
            pass(240)
            assertEquals(listOf("""input_number.set_value {"value":40}"""), did)
            assertEquals(2000.0 / max, s.percentage, 0.001)
        }
    }

    @Test fun decimalStepsAcceptTheExactReleasedValue() {
        realFrames()
        releaseNumber("number.target", max = 1, step = 0.01, x = 150f)
        store.putLocal(EntityState("number.target", "0.4", mapOf("min" to 0, "max" to 2, "step" to 0.1)))
        pass(240)
        assertEquals(listOf("""number.set_value {"value":0.4}""", """number.set_value {"value":0.3}"""), did)
    }

    @Test fun refusingALiveMoveCannotUndoTheReleaseWaitingBehindIt() {
        realFrames()
        val s = releaseNumber("input_number.target")
        answer("set_value", false)
        assertEquals(50.0, s.percentage, 0.001)
        pass(220)
        assertEquals(listOf("""input_number.set_value {"value":40}""", """input_number.set_value {"value":50}"""), did)
        assertEquals(50.0, s.percentage, 0.001)
        answer("set_value", false)
        assertEquals(0.0, s.percentage, 0.001)
    }

    @Test fun releasesAndLiveMovesShareOneTrailingValueAcrossGestures() {
        value(10)
        realFrames()
        val s = show(""", "slider_live_update":true,"tap_to_slide":true""", "input_number.target")
        pass(250)
        s.send(MotionEvent.ACTION_DOWN, 100f)
        s.send(MotionEvent.ACTION_MOVE, 200f)
        assertEquals(listOf("""input_number.set_value {"value":40}"""), did)
        pass(20)
        s.send(MotionEvent.ACTION_UP, 250f)
        pass(20)
        s.send(MotionEvent.ACTION_DOWN, 200f)
        s.send(MotionEvent.ACTION_UP, 300f)
        assertEquals(listOf("""input_number.set_value {"value":40}"""), did)
        pass(159)
        assertEquals(listOf("""input_number.set_value {"value":40}"""), did)
        pass(2)
        assertEquals(listOf("""input_number.set_value {"value":40}""", """input_number.set_value {"value":60}"""), did)
    }

    @Test fun aShortDragUsesTheSameCoordinatesThroughoutThePressAnimation() {
        realFrames()
        value(10)
        val s = show(entity = "input_number.target")
        pass(50)
        val root = s.parent as View
        val now = SystemClock.uptimeMillis()
        fun touch(action: Int, x: Float) = MotionEvent.obtain(now, now, action, s.left + x, s.top + 25f, 0).let {
            root.dispatchTouchEvent(it)
            it.recycle()
        }
        touch(MotionEvent.ACTION_DOWN, 350f)
        touch(MotionEvent.ACTION_MOVE, 450f)
        assertTrue("slider width ${s.width}", s.dragging)
        touch(MotionEvent.ACTION_UP, 450f)
        assertEquals(listOf("""input_number.set_value {"value":90}"""), did)
    }

    @Test fun aVerticalSlideKeepsALargeFirstMoveInsideAScroller() {
        value(10)
        val s = show(""", "slider_fill_orientation":"bottom"""", "input_number.target")
        val xy = IntArray(2).also(s::getLocationInWindow)
        val now = SystemClock.uptimeMillis()
        fun touch(action: Int, y: Float) = MotionEvent.obtain(now, now, action, xy[0] + 150f, xy[1] + y, 0).let {
            activity.window.decorView.dispatchTouchEvent(it)
            it.recycle()
        }
        touch(MotionEvent.ACTION_DOWN, s.height * 0.75f)
        touch(MotionEvent.ACTION_MOVE, s.height * 0.25f)
        assertTrue("height ${s.height}, scroll ${scroller.scrollY}", s.dragging)
        touch(MotionEvent.ACTION_UP, s.height * 0.25f)
        assertEquals(listOf("""input_number.set_value {"value":75}"""), did)
    }

    @Test fun theStateReceivedDuringTheDragIsAppliedAfterRelease() {
        value(10)
        val s = show(""", "tap_to_slide":true""", "input_number.target")
        s.send(MotionEvent.ACTION_DOWN, 150f)
        value(40)
        pass(40)
        s.send(MotionEvent.ACTION_UP, 215f)
        assertEquals(listOf("""input_number.set_value {"value":43}"""), did)
        pass(150)
        assertEquals(40.0, s.percentage, 0.001)
    }

    @Test fun aReadingIsAccessibleButBlockedControlsCannotPreviewAnAdjustment() {
        val reading = inline(""", "read_only_slider":true""").track
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, reading.importantForAccessibility)
        assertTrue(reading.createAccessibilityNodeInfo().contentDescription.toString().contains("13"))
        val s = inline()
        store.putLocal(EntityState("light.lamp", "unavailable", emptyMap()))
        pass(50)
        val before = s.percentage
        val info = s.track.createAccessibilityNodeInfo()
        assertFalse(info.isEnabled)
        val forward = android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        assertFalse(s.track.performAccessibilityAction(forward, null))
        assertFalse(s.press(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(before, s.percentage, 0.0)
        assertTrue(did.isEmpty())
    }

    @Test fun aLocalAccentStillStepsAwayFromTheParentFillOnlyWhenItIsOn() {
        fun paint(state: String): Int {
            store.putLocal(EntityState("fan.host", state, mapOf("percentage" to 50)))
            store.putLocal(EntityState("fan.other", "on", mapOf("percentage" to 60)))
            return show(""", "styles":"ha-card { --bubble-accent-color: #c86432; }",
                "sub_button":[{"entity":"fan.other","sub_button_type":"slider","always_visible":true}]""",
                "fan.host", inline = true).track.paintedColor
        }
        assertEquals(Color.rgb(184, 92, 46), paint("on"))
        assertEquals(Color.rgb(200, 100, 50), paint("off"))
    }

    @Test fun aParentOutageHidesAnAlreadyVisibleSliderUntilItRecovers() {
        val s = inline(""", "hide_when_parent_unavailable":true""")
        val wrapper = s.parent as View
        val before = store["light.lamp"]!!
        assertEquals(View.VISIBLE, wrapper.visibility)
        store.putLocal(before.copy(state = "unavailable"))
        pass(40)
        assertEquals(View.GONE, wrapper.visibility)
        store.putLocal(before)
        pass(40)
        assertEquals(View.VISIBLE, wrapper.visibility)
    }

    @Test fun aWiderReadingLeavesRoomForTheNumberWhenTheNameReturns() {
        value(1, 10000)
        val s = show(""", "sub_button":[{"entity":"input_number.target","sub_button_type":"slider","always_visible":true,
            "width":160,"show_button_info":true,"show_name":true,"show_icon":false,"name":"A very long name for a slider"}]""", inline = true)
        val line = ParityViews.all(s.parent as View).filterIsInstance<dev.glassworks.engine.vitro.cards.BubbleTextLine>()
            .single { it.wholeText.toString().startsWith("A very") }
        val before = line.width
        s.slide(40f, 160f)
        value(10000, 10000)
        pass(100)
        lay()
        assertEquals("10000", s.number.text)
        assertTrue(line.width < before)
    }

    @Test fun theSliderUsesTheDigitsAndDecimalSeparatorOfThePage() {
        dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "fa"))
        try {
            store.putLocal(EntityState("sensor.battery", "63.5", mapOf("unit_of_measurement" to "%")))
            val s = show(""", "sub_button":[{"entity":"sensor.battery","sub_button_type":"slider","always_visible":true}]""", inline = true)
            assertEquals("۶۳٫۵ %", s.number.text)
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.reset()
        }
    }

    @Test fun aHeldPressSlidesAndShowsTheNumber() {
        val s = show()
        s.send(MotionEvent.ACTION_DOWN, 100f)
        pass(150)
        assertFalse("not yet", s.dragging)
        pass(100)
        assertTrue("after 200 ms", s.dragging)
        assertEquals("20 %", s.number.text)
        assertEquals(View.VISIBLE, s.number.visibility)
        s.send(MotionEvent.ACTION_MOVE, 0f)
        assertEquals("never to 0: that would turn it off", "1 %", s.number.text)
        s.send(MotionEvent.ACTION_UP, 0f)
        assertEquals(listOf("""light.turn_on {"brightness":3}"""), did)
        assertEquals(View.GONE, s.number.visibility)
    }

    @Test fun aFingerThatMovesUpOrDownIsThePagesScroll() {
        val s = show()
        s.send(MotionEvent.ACTION_DOWN, 200f)
        pass(16); s.send(MotionEvent.ACTION_MOVE, 201f, 45f)
        pass(300); s.send(MotionEvent.ACTION_MOVE, 320f, 60f)
        assertFalse(s.dragging)
        s.send(MotionEvent.ACTION_CANCEL, 320f, 60f)
        assertEquals(emptyList<String>(), did)
    }

    /** `detectScrollIntent`: with `tap_to_slide` a press slides at once, until it turns out to be the page's scroll. */
    @Test fun aScrollThatStartsOnATapToSlideCardIsThePages() {
        for (more in listOf(""", "tap_to_slide": true""", """, "tap_to_slide": true, "slider_live_update": true""")) {
            val s = show(more)
            s.send(MotionEvent.ACTION_DOWN, 400f, 40f)
            assertTrue(s.dragging)
            for (y in listOf(36f, 33f, 20f, 0f, -40f, -90f)) { pass(16); s.send(MotionEvent.ACTION_MOVE, 402f, y) }
            assertFalse(s.dragging)
            assertTrue("the page scrolls: ${scroller.scrollY}", scroller.scrollY > 20)
            s.send(MotionEvent.ACTION_UP, 402f, -90f)
            pass(800)
            assertEquals("nothing sent$more", emptyList<String>(), did)
            assertEquals(50.2f, s.track.at, 0.1f)
        }
        // Along the slider first, it's a slide whatever comes after.
        val s = show(""", "tap_to_slide": true""")
        s.send(MotionEvent.ACTION_DOWN, 250f, 40f)
        for ((x, y) in listOf(256f to 40f, 300f to 20f, 375f to -60f)) { pass(16); s.send(MotionEvent.ACTION_MOVE, x, y) }
        s.send(MotionEvent.ACTION_UP, 375f, -60f)
        assertEquals(listOf("""light.turn_on {"brightness":191}"""), did)
        assertEquals(0, scroller.scrollY)
    }

    /** A layout pass of the page each move cost a wall panel more than drawing it (measured: 4 to 6 ms of a frame, #3363). */
    @Test fun aSlideAsksForNoLayoutOnceItRuns() {
        for (more in listOf("", """, "show_state": true, "sub_button": [{"entity": "sensor.battery", "show_state": true}]""", """, "light_slider_type": "hue"""", """, "slider_value_position": "center"""")) {
            val s = show(more)
            s.send(MotionEvent.ACTION_DOWN, 40f); pass(16)
            s.send(MotionEvent.ACTION_MOVE, 60f)
            pass(400) // the number is there now, and the card's own parts are gone
            lay()
            val said = HashSet<String>()
            for (i in 1..20) {
                s.send(MotionEvent.ACTION_MOVE, 60f + i * 21f)
                assertFalse("$more: move $i asks the page for a layout", scroller.isLayoutRequested) // what any view's request comes to
                said += s.number.text
                pass(16)
            }
            assertTrue("$more: it moved, ${s.percentage}", s.percentage > 90)
            assertEquals("$more: $said", if ("hue" in more) 1 else 20, said.size)
            s.send(MotionEvent.ACTION_CANCEL, 480f)
        }
    }

    @Test fun theNumberShowsOnlyWhileAFingerSlidesWhereBubbleShowsOne() {
        for (more in listOf("", """, "slider_value_position": "center"""")) {
            val s = show(more)
            s.send(MotionEvent.ACTION_DOWN, 200f); pass(16); s.send(MotionEvent.ACTION_MOVE, 300f)
            assertEquals("$more: ${s.number.text}", View.VISIBLE, s.number.visibility)
            s.send(MotionEvent.ACTION_UP, 300f)
            assertEquals(more, View.GONE, s.number.visibility)
        }
        for (more in listOf(
            """, "slider_value_position": "hidden"""", """, "light_slider_type": "hue"""", """, "light_slider_type": "saturation"""",
            """, "light_slider_type": "white_temp"""", """, "tap_to_slide": true""",
        )) {
            val s = show(more)
            s.send(MotionEvent.ACTION_DOWN, 200f)
            for (x in listOf(260f, 300f, 340f)) { pass(16); s.send(MotionEvent.ACTION_MOVE, x) }
            assertTrue(more, s.dragging)
            assertEquals(more, View.GONE, s.number.visibility)
            s.send(MotionEvent.ACTION_UP, 340f)
            assertEquals(more, View.GONE, s.number.visibility)
        }
        val s = show()
        s.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("a key moved it", listOf("""light.turn_on {"brightness":130}"""), did)
        assertEquals("no number after a key", View.GONE, s.number.visibility)
        assertTrue(s.track.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        assertEquals("nor after TalkBack", View.GONE, s.number.visibility)
    }

    private fun BubbleSliderFrame.key(code: Int, action: Int) =
        KeyEvent(action, code).let { if (action == KeyEvent.ACTION_DOWN) track.onKeyDown(code, it) else track.onKeyUp(code, it) }
    private fun BubbleSliderFrame.press(code: Int): Boolean = key(code, KeyEvent.ACTION_DOWN).also { key(code, KeyEvent.ACTION_UP) }

    /** Animations take their time, a frame every 16 ms. */
    private fun realFrames() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
    }

    @Test fun aFillCutShortStandsWhereTheEntityIs() {
        realFrames()
        val s = show()
        val home = activity.window.decorView.findViewById<android.view.ViewGroup>(android.R.id.content)
        fun away() { val v = home.getChildAt(0); home.removeAllViews(); pass(50); home.addView(v); pass(50) }
        store.putLocal(EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp", "brightness" to 255)))
        pass(100)
        assertTrue("on its way: ${s.track.at}", s.track.at < 99f)
        away()
        assertEquals("the page left on the way", 100f, s.track.at)
        s.send(MotionEvent.ACTION_DOWN, 200f); pass(16); s.send(MotionEvent.ACTION_MOVE, 300f)
        assertEquals(60f, s.track.at, 0.01f)
        away()
        assertEquals("and under a finger", 100f, s.track.at)
        assertEquals(emptyList<String>(), did)
    }

    @Test fun talkBackHasItsName() {
        fun said(more: String, entity: String = "light.lamp") = show(more, entity).track.createAccessibilityNodeInfo().contentDescription?.toString()
        assertEquals("Lamp", said(""))
        assertEquals("Over the table", said(""", "name": "Over the table""""))
        assertEquals("Lamp", said(""", "show_name": false"""))
    }

    /** A light turned off or gone while a key is down stays that way. */
    @Test fun anUpdateThatTurnsItOffEndsAKeysEdit() {
        for (gone in listOf("off", "unavailable")) {
            store.putLocal(EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp", "brightness" to 128)))
            val s = show()
            assertTrue(s.key(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.ACTION_DOWN))
            store.putLocal(EntityState("light.lamp", gone, mapOf("friendly_name" to "Lamp")))
            pass(50)
            s.key(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.ACTION_UP)
            assertEquals(gone, emptyList<String>(), did)
            pass(600)
            assertEquals(gone, 0f, s.track.at)
        }
        store.putLocal(EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp", "brightness" to 128)))
        val s = show()
        s.key(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.ACTION_DOWN)
        store.putLocal(EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp", "brightness" to 200)))
        pass(50)
        s.key(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.ACTION_UP)
        assertEquals("another brightness doesn't replace the edit", listOf("""light.turn_on {"brightness":130}"""), did)
        // A key while the fill is still on its way.
        realFrames()
        store.putLocal(EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp", "brightness" to 255)))
        pass(100)
        s.press(KeyEvent.KEYCODE_DPAD_LEFT)
        pass(600)
        assertEquals("the fill stays where the key put it", 99f, s.track.at)
    }

    @Test fun aKeyAlwaysMovesOneRealStep() {
        store.putLocal(EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp", "brightness" to 3)))
        val low = show()
        assertFalse("already at 1%: the key moves the focus on", low.press(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(emptyList<String>(), did)
        store.putLocal(EntityState("light.lamp", "off", mapOf("friendly_name" to "Lamp")))
        assertFalse("nor does it turn one on that is off", show().press(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(emptyList<String>(), did)

        val target = "input_number.target"
        fun value(v: Any, max: Number, step: Number) = store.putLocal(EntityState(target, "$v", mapOf("friendly_name" to "Target", "min" to 0, "max" to max, "step" to step)))
        for ((max, step) in listOf(70 to 1, 300 to 1, 70 to 4, 7 to 0.5)) {
            val steps = Math.floor(max / step.toDouble()).toInt()
            for (k in 1 until steps step maxOf(1, steps / 40)) for ((key, by) in listOf(KeyEvent.KEYCODE_DPAD_RIGHT to 1, KeyEvent.KEYCODE_DPAD_LEFT to -1)) {
                value(k * step.toDouble(), max, step)
                show(entity = target).press(key)
                assertEquals("$k of $steps steps of $step, by $by", (k + by) * step.toDouble(), JSONObject(did.single().substringAfter(' ')).getDouble("value"), 1e-9)
            }
        }
        store.putLocal(EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp", "brightness" to 128)))
        show(""", "step": 10""").press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("a light by its card's step", listOf("""light.turn_on {"brightness":153}"""), did)
    }

    @Test fun aTinyStepIsSentWhole() {
        store.putLocal(EntityState("number.tiny", "0.0000005", mapOf("friendly_name" to "Tiny", "min" to 0, "max" to 0.000001, "step" to 0.0000001)))
        show(entity = "number.tiny").slide(200f, 150f)
        assertEquals(3e-7, JSONObject(did.single().substringAfter(' ')).getDouble("value"), 1e-12)
    }

    /** The slide is the first finger's: a second one doesn't move it, nor take it over. */
    @Test fun aSecondFingerDoesNotTakeTheSlide() {
        val s = show()
        fun send(action: Int, vararg at: Pair<Int, Float>) {
            val root = activity.window.decorView
            val on = IntArray(2).also(s::getLocationInWindow)
            val ids = Array(at.size) { i -> MotionEvent.PointerProperties().apply { id = at[i].first; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val points = Array(at.size) { i -> MotionEvent.PointerCoords().apply { x = on[0] + at[i].second; y = on[1] + 25f; pressure = 1f; size = 1f } }
            MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at.size, ids, points, 0, 0, 1f, 1f, 0, 0, 0, 0).let { root.dispatchTouchEvent(it); it.recycle() }
        }
        down = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, 0 to 200f); pass(16)
        send(MotionEvent.ACTION_MOVE, 0 to 300f); pass(16)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 0 to 300f, 1 to 50f); pass(16)
        send(MotionEvent.ACTION_MOVE, 0 to 375f, 1 to 60f); pass(16)
        assertEquals(75.0, s.percentage, 0.01)
        send(MotionEvent.ACTION_POINTER_UP, 0 to 375f, 1 to 60f)
        assertEquals("ends with its own value", listOf("""light.turn_on {"brightness":191}"""), did)
        assertFalse(s.dragging)
        send(MotionEvent.ACTION_MOVE, 1 to 100f); pass(300)
        send(MotionEvent.ACTION_UP, 1 to 100f); pass(300)
        assertEquals("the other finger does nothing", 1, did.size)
        assertEquals(75.0, s.percentage, 0.01)
    }

    @Test fun aCancelledSlideGoesBackAndSendsNothing() {
        val s = show()
        s.send(MotionEvent.ACTION_DOWN, 200f); pass(16); s.send(MotionEvent.ACTION_MOVE, 400f)
        assertTrue(s.dragging && !scrolls)
        s.send(MotionEvent.ACTION_CANCEL, 400f)
        pass(600)
        assertEquals(50.2, s.percentage, 0.1)
        assertEquals(50.2f, s.track.at, 0.1f)
        assertEquals(emptyList<String>(), did)
    }

    @Test fun itsSettingsChangeTheSlide() {
        show(""", "tap_to_slide": true""").run { send(MotionEvent.ACTION_DOWN, 250f); pass(20); send(MotionEvent.ACTION_UP, 250f) }
        assertEquals("a tap slides", listOf("""light.turn_on {"brightness":128}"""), did)
        show(""", "relative_slide": true""").slide(100f, 200f)
        assertEquals("on from where it is, by what the finger moved once it slid: 50% and 80 px of 500", 66, Math.round(JSONObject(did.single().substringAfter(' ')).getInt("brightness") / 2.55f))
        show(""", "invert_slider_value": true""").slide(200f, 375f)
        assertEquals(listOf("""light.turn_on {"brightness":64}"""), did)
        show(""", "slider_fill_orientation": "right"""").slide(200f, 375f)
        assertEquals("from the right", listOf("""light.turn_on {"brightness":64}"""), did)
        show(""", "allow_light_slider_to_0": true""").slide(200f, 0f)
        assertEquals(listOf("""light.turn_on {"brightness":0}"""), did)
        show(""", "read_only_slider": true""").slide(200f, 375f)
        assertEquals("nobody moves it", emptyList<String>(), did.filter { "brightness" in it })
        val battery = show(entity = "sensor.battery")
        assertEquals(40.0, battery.percentage, 0.0)
        battery.slide(100f, 300f)
        assertEquals(emptyList<String>(), did.filter { "info" !in it })
    }

    @Test fun aLiveSliderSendsOnTheWayAtMostEvery200Ms() {
        val s = show(""", "slider_live_update": true""")
        s.send(MotionEvent.ACTION_DOWN, 100f)
        for (i in 1..30) { pass(20); s.send(MotionEvent.ACTION_MOVE, 100f + i * 10) }
        val onTheWay = did.size
        val took = SystemClock.uptimeMillis() - down
        assertTrue("$onTheWay in $took ms: $did", onTheWay in 3..(took / 200).toInt() + 1)
        s.send(MotionEvent.ACTION_UP, 400f)
        pass(500)
        assertEquals("and the last once", onTheWay + 1, did.size)
        assertEquals("""light.turn_on {"brightness":204}""", did.last())
    }

    /** `updateBackground`: on a slider a sub-button steps 8% away from the fill when it has its color, not from the card behind. HA's page paints (70, 109, 193) on this lamp. */
    @Test fun aSubButtonStepsAwayFromTheFill() {
        store.putLocal(EntityState("light.hall", "on", mapOf("friendly_name" to "Hall", "brightness" to 153, "rgb_color" to listOf(90, 140, 250), "color_mode" to "rgb")))
        fun painted(more: String, sub: String = "light.hall"): Int {
            val s = show(""", "sub_button": [{"entity": "$sub", "icon": "mdi:palette"}]$more""", entity = "light.hall")
            val button = ParityViews.all(s.rootView).filterIsInstance<BubbleSubButtonView>().single()
            return (button.background as? android.graphics.drawable.GradientDrawable)?.color?.defaultColor ?: error("no background: ${button.background}")
        }
        assertEquals(Color.rgb(70, 109, 193), painted(""))
        assertEquals("a hue slider's fill is the accent color, which this one isn't", Color.rgb(76, 118, 210), painted(""", "light_slider_type": "hue""""))
        val accent = painted("", sub = "sensor.battery")
        assertEquals("the accent color on the accent color", Color.rgb(Math.floor(Color.red(accent) * 0.92 + 0.5).toInt(), Math.floor(Color.green(accent) * 0.92 + 0.5).toInt(), Math.floor(Color.blue(accent) * 0.92 + 0.5).toInt()), painted(""", "use_accent_color": true""", sub = "sensor.battery"))
    }

    @Test fun itFollowsTheEntity() {
        val s = show()
        store.putLocal(EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp", "brightness" to 255)))
        pass(100)
        pass(600)
        assertEquals(100f, s.track.at)
        store.putLocal(EntityState("light.lamp", "unavailable", mapOf("friendly_name" to "Lamp")))
        pass(600)
        s.slide(100f, 300f)
        assertEquals(emptyList<String>(), did)
    }

    @Test fun climateSlidersUpdateTemperatureUnitWhenHaConfigArrives() {
        haConfig = JSONObject()
        store.putLocal(EntityState("climate.hall", "heat", mapOf("friendly_name" to "Hall", "min_temp" to 10.0, "max_temp" to 30.0, "temperature" to 20.0)))
        val sub = show(""", "sub_button":[{"entity":"climate.hall","sub_button_type":"slider","always_visible":true,"width":160}]""", entity = "climate.hall", inline = true)
        val main = ParityViews.all(scroller).filterIsInstance<BubbleSliderFrame>().first { it !== sub }
        assertEquals("before config: inline sub slider defaults to °C", "20 °C", sub.number.text)

        haConfig = JSONObject().put("version", "2027.1.0").put("unit_system", JSONObject().put("temperature", "°F"))
        store.renotifyAll()
        ShadowLooper.idleMainLooper()

        assertEquals("after °F config: inline sub slider", "20 °F", sub.number.text)
        // Slide main slider by 2.5% of 10..30 = +0.5 -> rounds to 21 in °F (step 1.0).
        main.slide(250f, 263f)
        assertEquals(listOf("""climate.set_temperature {"temperature":21}"""), did)
        did.clear()

        haConfig = JSONObject().put("version", "2027.1.0").put("unit_system", JSONObject().put("temperature", "°C"))
        store.renotifyAll()
        ShadowLooper.idleMainLooper()

        assertEquals("after °C config: inline sub slider", "20 °C", sub.number.text)
        // Slide main slider by 2.5% of 10..30 = +0.5 °C (step 0.5).
        main.slide(250f, 263f)
        assertEquals(listOf("""climate.set_temperature {"temperature":20.5}"""), did)
    }
}
