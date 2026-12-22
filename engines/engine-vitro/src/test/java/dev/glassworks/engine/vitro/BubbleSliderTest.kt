/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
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
    private val store = EntityStore().apply {
        putLocal(EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp", "brightness" to 128)))
        putLocal(EntityState("sensor.battery", "40", mapOf("friendly_name" to "Battery", "unit_of_measurement" to "%")))
    }
    private var scrolls = false

    private fun show(more: String = "", entity: String = "light.lamp"): BubbleSliderFrame {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { d, s, data, _ -> did += "$d.$s ${data?.apply { remove("entity_id") }}" },
            navigate = { did += "to $it" }, openMoreInfo = { did += "info $it" }, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val card = BubbleCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:bubble-card", "card_type": "button", "button_type": "slider", "entity": "$entity"$more}""")))
        // The page around it, whose scroll takes a finger that moves up or down.
        val page = object : FrameLayout(activity) {
            override fun requestDisallowInterceptTouchEvent(disallow: Boolean) { scrolls = !disallow; super.requestDisallowInterceptTouchEvent(disallow) }
        }
        page.addView(card, FrameLayout.LayoutParams(500, 100).apply { leftMargin = 100 })
        activity.setContentView(page)
        ShadowLooper.idleMainLooper()
        page.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        page.layout(0, 0, 960, 600)
        did.clear()
        return ParityViews.all(page).filterIsInstance<BubbleSliderFrame>().single()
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

    @Test fun aSidewaysSlideSendsWhereItEndsAndATapStillToggles() {
        val s = show()
        assertEquals(50.2, s.percentage, 0.1)
        s.slide(200f, 375f)
        assertEquals("75% of 500 px, once, as the finger lifts", listOf("""light.turn_on {"brightness":191}"""), did)
        assertEquals("it stays there until Home Assistant answers", 75.0, s.percentage, 0.01)
        did.clear()
        s.send(MotionEvent.ACTION_DOWN, 300f); pass(60); s.send(MotionEvent.ACTION_UP, 300f); pass(500)
        assertEquals(1, did.size)
        assertTrue(did.toString(), "toggle" in did.single() || "turn_off" in did.single())
    }

    @Test fun aHeldPressSlidesAndShowsTheNumber() {
        val s = show()
        s.send(MotionEvent.ACTION_DOWN, 100f)
        pass(150)
        assertFalse("not yet", s.dragging)
        pass(100)
        assertTrue("after 200 ms", s.dragging)
        assertEquals("20 %", s.number.wholeText.toString())
        assertEquals(View.VISIBLE, s.number.visibility)
        s.send(MotionEvent.ACTION_MOVE, 0f)
        assertEquals("never to 0: that would turn it off", "1 %", s.number.wholeText.toString())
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
}
