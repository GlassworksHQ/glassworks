/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.EntityTogglePair
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.HaRowSlider
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.cards.SliderRowModel
import dev.glassworks.engine.vitro.cards.SliderRowView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** `custom:slider-entity-row` (#861): what each domain slides, says and sends, and what a finger, a key and a new state do to it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class SliderEntityRowTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val sent = ArrayList<String>()
    private var now = 1_764_000_000_000L
    private val store = EntityStore()

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) =
        store.putLocal(EntityState(id, state, mapOf<String, Any?>("friendly_name" to "Desk") + attrs, lastChanged = now / 1000.0))
    private fun light(level: Int?) = put("light.desk", if (level == null) "off" else "on", "brightness" to level, "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness")

    private fun say(domain: String, service: String, data: JSONObject?) {
        sent += "$domain.$service ${data?.let { d -> d.keys().asSequence().filter { it != "entity_id" }.sorted().joinToString { "$it=${d.get(it)}" } }}".trim()
    }

    /** What waits for Home Assistant's answer to its call. */
    private val answers = ArrayList<(Boolean) -> Unit>()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, now = { now },
        callService = { domain, service, data, _ -> say(domain, service, data) },
        callServiceThen = { domain, service, data, _, done -> say(domain, service, data); answers += done },
        navigate = {}, openMoreInfo = { sent += "info $it" }, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    /** An entities card with one row, [width] px wide, in a page that counts the layouts it's asked for. */
    private inner class Shown(row: String, width: Int = 500) {
        var asked = 0
        val page = object : FrameLayout(activity) { override fun requestLayout() { asked++; super.requestLayout() } }
        val card = EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": [{"type": "custom:slider-entity-row", $row}]}""")))
        init {
            activity.setContentView(page)
            page.addView(card, FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT))
            ShadowLooper.idleMainLooper()
        }
        val view get() = ParityViews.all(card).filterIsInstance<SliderRowView>().single()
        val slider: HaRowSlider get() = view.slider
        val says get() = view.text.takeIf { it.visibility == View.VISIBLE }?.text
        fun at(v: Double): Float = 8f + (slider.width - 16) * (v / 100).toFloat()
        fun touch(vararg events: Triple<Int, Float, Float>) {
            for ((a, x, y) in events) MotionEvent.obtain(0, 0, a, x, y, 0).let { slider.dispatchTouchEvent(it); it.recycle() }
            ShadowLooper.idleMainLooper()
        }
    }
    private fun desk(more: String = "", width: Int = 500) = Shown(""""entity": "light.desk"$more""", width)
    private val down = MotionEvent.ACTION_DOWN
    private val move = MotionEvent.ACTION_MOVE
    private val up = MotionEvent.ACTION_UP

    @Test fun aSlideSendsOnceAsItIsLetGo() {
        light(102)
        val r = desk()
        assertEquals("40 %" to 40.0, r.says to r.slider.value)
        r.touch(Triple(down, r.at(40.0), 16f), Triple(move, r.at(55.0), 16f))
        r.asked = 0
        for (v in 56..79) r.touch(Triple(move, r.at(v.toDouble()), 17f))
        assertEquals("it only draws", 0, r.asked)
        assertEquals("by 5", 80.0, r.slider.value, 0.0)
        assertEquals(emptyList<String>(), sent)
        r.touch(Triple(up, r.at(80.0), 17f))
        assertEquals(listOf("light.turn_on brightness=204"), sent)
        // The old state again (another light's update) leaves it where it was let go; the light's own answer moves it.
        put("light.desk", "on", "brightness" to 102, "supported_color_modes" to listOf("brightness"), "x" to 1)
        ShadowLooper.idleMainLooper()
        assertEquals(80.0, r.slider.value, 0.0)
        light(204)
        ShadowLooper.idleMainLooper()
        assertEquals("80 %" to 80.0, r.says to r.slider.value)
        // A tap goes there, all the way down turns it off.
        r.touch(Triple(down, 2f, 16f), Triple(up, 2f, 16f))
        assertEquals("light.turn_off", sent.last())
    }

    @Test fun aScrollAcrossItSendsNothing() {
        light(102)
        val r = desk()
        r.touch(Triple(down, r.at(80.0), 10f), Triple(move, r.at(81.0), 22f), Triple(move, r.at(95.0), 60f), Triple(up, r.at(95.0), 60f))
        r.touch(Triple(down, r.at(80.0), 10f), Triple(MotionEvent.ACTION_CANCEL, r.at(80.0), 10f))
        r.touch(Triple(down, r.at(40.0), 10f), Triple(move, r.at(70.0), 10f), Triple(MotionEvent.ACTION_CANCEL, r.at(70.0), 10f))
        assertEquals(emptyList<String>() to 40.0, sent to r.slider.value)
    }

    @Test fun theRowsOwnTapDoesNotReachTheSliderAndTheOtherWayRound() {
        light(102)
        val r = desk()
        val row = r.view.parent as View
        row.performClick()
        assertEquals(listOf("info light.desk"), sent)
        assertTrue("a touch beside the slider stays there", r.view.isClickable)
        // On a row of its own, there's nothing else to tap.
        val alone = desk(""", "full_row": true""").view.parent as View
        assertFalse(alone.isClickable || alone.isFocusable)
    }

    @Test fun keysMoveItAndSendOnceWhenTheyComeUp() {
        light(102)
        val r = desk()
        for (i in 1..3) r.slider.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(emptyList<String>() to 55.0, sent to r.slider.value)
        r.slider.onKeyUp(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(listOf("light.turn_on brightness=140"), sent)
        val info = r.slider.createAccessibilityNodeInfo()
        assertEquals("Desk", info.contentDescription.toString().substringBefore(','))
        assertTrue(info.isFocusable)
    }

    @Test fun aLightTurnedOffMeanwhileEndsTheEdit() {
        for (more in listOf("", """, "hide_when_off": true""")) {
            sent.clear()
            light(102)
            val r = desk(more)
            r.slider.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
            light(null)
            ShadowLooper.idleMainLooper()
            r.slider.onKeyUp(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
            assertEquals(more, emptyList<String>(), sent)
        }
        // Gone under the finger: the rest of the touch does nothing.
        light(102)
        val r = desk()
        r.touch(Triple(down, r.at(40.0), 16f), Triple(move, r.at(70.0), 16f))
        put("light.desk", "unavailable", "supported_color_modes" to listOf("brightness"))
        ShadowLooper.idleMainLooper()
        assertEquals(View.GONE, r.slider.visibility)
        r.touch(Triple(move, r.at(90.0), 16f), Triple(up, r.at(90.0), 16f))
        assertEquals("Unavailable" to emptyList<String>(), r.says to sent)
    }

    @Test fun whatStandsAtItsEnd() {
        light(102)
        assertEquals("a row too narrow says no state", null, desk(width = 300).says)
        assertEquals("unless asked", "40 %", desk(""", "hide_state": false""", width = 300).says)
        assertNull(desk(""", "hide_state": true""").says)
        val r = desk(""", "toggle": true""")
        assertNull(r.says)
        val switch = r.view.end as HaSwitchView
        assertTrue(switch.isOn)
        switch.performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(1, sent.size)
        light(null)
        val hidden = desk(""", "full_row": true, "hide_when_off": true""")
        assertEquals("nothing but the card's own padding", 0, (hidden.view.parent as View).height)
        light(102)
        ShadowLooper.idleMainLooper()
        assertEquals(40, (hidden.view.parent as View).height)
    }

    /** `ha-entity-toggle` with an assumed or unknown state: an off and an on button, each with its own command (#3879). */
    @Test fun anUncertainStateHasAButtonForOffAndOneForOn() {
        fun toggles(r: Shown) = ParityViews.all(r.view).filter { it.isShown && (it is HaSwitchView || it is EntityTogglePair) }.map { it.javaClass.simpleName }.toList()
        light(102)
        val r = desk(""", "toggle": true""")
        assertEquals(listOf("HaSwitchView"), toggles(r))
        val wide = r.slider.width
        for ((state, assumed) in listOf("on" to true, "off" to true, "unknown" to false)) {
            put("light.desk", state, "brightness" to 102, "supported_color_modes" to listOf("brightness"), "assumed_state" to assumed)
            ShadowLooper.idleMainLooper()
            assertEquals(state, listOf("EntityTogglePair"), toggles(r))
            val pair = r.view.end as EntityTogglePair
            assertEquals("$state: two of 40 px at the row's end", listOf(80, r.view.width, 80), listOf(pair.width, pair.right, pair.getChildAt(0).width + pair.getChildAt(1).width))
            assertEquals("and centered", (r.view.height - pair.height) / 2, pair.top)
            sent.clear()
            pair.getChildAt(0).performClick(); pair.getChildAt(1).performClick(); ShadowLooper.idleMainLooper()
            assertEquals(state, listOf("light.turn_off", "light.turn_on"), sent)
        }
        light(102); ShadowLooper.idleMainLooper()
        assertEquals("known again", listOf("HaSwitchView"), toggles(r))
        assertEquals(wide, r.slider.width)
        // What a narrow row has left goes to the slider, down to its 100 px.
        put("light.desk", "unknown", "supported_color_modes" to listOf("brightness"))
        assertEquals(100 + 16, desk(""", "toggle": true""", width = 300).slider.width)
    }

    /** `_isOn = turnOn`: the switch moves with the tap, and goes back 2 s after an answer that changed nothing (#3880). */
    @Test fun theSwitchMovesWithTheTap() {
        fun hall(state: String) = put("climate.hall", state, "temperature" to 21, "min_temp" to 7, "max_temp" to 35)
        hall("heat")
        val switch = Shown(""""entity": "climate.hall", "toggle": true""").view.end as HaSwitchView
        assertTrue(switch.isOn)
        switch.performClick(); ShadowLooper.idleMainLooper()
        assertFalse("before any new state", switch.isOn)
        switch.performClick(); ShadowLooper.idleMainLooper()
        assertTrue(switch.isOn)
        assertEquals("a second tap sends the other command", listOf("climate.turn_off", "climate.turn_on"), sent)
        switch.performClick(); ShadowLooper.idleMainLooper()
        answers.forEach { it(true) }
        ShadowLooper.idleMainLooper(1_900, TimeUnit.MILLISECONDS)
        assertFalse("not yet", switch.isOn)
        ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)
        assertTrue("nothing changed", switch.isOn)
        hall("off"); ShadowLooper.idleMainLooper()
        assertFalse("a new state has the last word", switch.isOn)
    }

    /** `state-badge` gives way down to its icon's 24 px, and the rest runs out of the row's start (150 px, slider-row-covers). */
    @Test fun aVeryNarrowRowKeepsItsSliderAndMovesItsIcon() {
        light(102)
        val more = """, "full_row": true, "show_icon": true"""
        fun places(width: Int): List<Int> {
            val r = desk(more, width)
            val row = r.view.parent as android.view.ViewGroup
            return listOf(row.getChildAt(0).left - 16, r.view.left + r.slider.left + 8 - 16, r.slider.width - 16)
        }
        assertEquals("room for all", listOf(8, 40, 466 - 40 - 45), places(500))
        assertEquals("the badge gives 10", listOf(3, 30, 100), places(130 + 34))
        assertEquals("its icon runs out", listOf(-8, 16, 100), places(116 + 34))
    }

    /** A word wider than its box is drawn past the box's end, by a view as wide as it is. */
    @Test fun aWideWordHasAViewOfItsWidth() {
        put("input_select.mode", "Evening", "options" to listOf("Evening", "Night"))
        val r = Shown(""""entity": "input_select.mode"""")
        val text = r.view.text
        assertTrue("${text.width}", text.width >= text.widestWord && text.width > 45)
        assertEquals("from its 45 px box's start", r.view.width - 45, text.left)
    }

    @Test fun aTimersSecondOnlyDraws() {
        put("timer.tea", "active", "remaining" to "0:04:30")
        val r = Shown(""""entity": "timer.tea"""")
        assertEquals("4:30", r.says)
        r.asked = 0
        now += 1000
        ShadowLooper.idleMainLooper(1000, TimeUnit.MILLISECONDS)
        assertEquals(listOf("4:29", 269.0, 0), listOf(r.says, r.slider.value, r.asked))
    }

    // ---- each domain, by the card's own controllers

    private fun model(id: String, more: String = "") = SliderRowModel(JSONObject("""{"entity": "$id"$more}"""), id)
    private fun reads(id: String, state: String, more: String = "", vararg attrs: Pair<String, Any?>): String = reads(id, state, more, attrs.toMap())

    private fun reads(id: String, state: String, more: String, attrs: Map<String, Any?>): String {
        val s = EntityState(id, state, attrs, lastChanged = now / 1000.0)
        val r = model(id, more).read(s, now, "°C")
        return "${r.value} of ${r.min}-${r.max} by ${r.step}: ${r.text}" + (if (r.off) ", off" else "") + if (r.slides) "" else ", no slider"
    }
    private fun sends(id: String, v: Double, more: String = "", vararg attrs: Pair<String, Any?>): List<String> = sends(id, v, more, attrs.toMap())

    private fun sends(id: String, v: Double, more: String, attrs: Map<String, Any?>): List<String> =
        model(id, more).calls(EntityState(id, "on", attrs), v).map { c -> "${c.service} " + c.data.keys().asSequence().filter { it != "entity_id" }.joinToString { "$it=${c.data.get(it)}" } }.map { it.trim() }

    @Test fun eachDomainReadsAsTheCardDoes() {
        assertEquals("70.0 of 0.0-100.0 by 5.0: 70 %", reads("light.a", "on", "", "brightness" to 180))
        assertEquals("0.0 of 0.0-100.0 by 5.0: Off, off", reads("light.a", "off", "", "supported_color_modes" to listOf("brightness")))
        assertEquals("a light that only switches", "0.0 of 0.0-100.0 by 5.0: 0 %, no slider", reads("light.a", "on", "", "supported_color_modes" to listOf("onoff")))
        assertEquals("60.0 of 0.0-100.0 by 10.0: 60 %", reads("cover.a", "open", "", "current_position" to 62))
        assertEquals("0.0 of 0.0-100.0 by 10.0: Closed, off", reads("cover.a", "closed", "", "current_position" to 0))
        assertEquals("100.0 of 0.0-100.0 by 10.0: Open", reads("cover.a", "open", "", "current_position" to 100))
        assertEquals("30.0 of 0.0-100.0 by 10.0: 30 %", reads("cover.a", "open", """, "attribute": "tilt"""", "current_tilt_position" to 30))
        assertEquals("0.0 of 0.0-100.0 by 10.0: , off, no slider", reads("cover.a", "open", "", "supported_features" to 3))
        assertEquals("66.66666666666667 of 0.0-100.0 by 33.333333333333336: 66 %", reads("fan.a", "on", "", "percentage" to 66, "percentage_step" to 33.333333333333336))
        assertEquals("0.0 of 0.0-100.0 by 5.0: Off, off, no slider", reads("fan.a", "off"))
        assertEquals("35.0 of 0.0-100.0 by 5.0: 35 %", reads("media_player.a", "playing", "", "volume_level" to 0.36))
        assertEquals("0.0 of 0.0-100.0 by 5.0: -", reads("media_player.a", "playing", "", "volume_level" to 0.36, "is_volume_muted" to true))
        assertEquals("0.0 of 0.0-100.0 by 5.0: Off, off", reads("media_player.a", "off"))
        assertEquals("21.0 of 7.0-30.0 by 1.0: 21 °C", reads("climate.a", "heat", "", "temperature" to 21, "min_temp" to 7, "max_temp" to 30))
        assertEquals("21.5 of 7.0-30.0 by 0.5: 21.5 °C", reads("climate.a", "heat", """, "step": 0.5""", "temperature" to 21.5, "min_temp" to 7, "max_temp" to 30))
        assertEquals("45.0 of 30.0-80.0 by 1.0: 45 %, off", reads("humidifier.a", "off", "", "humidity" to 45, "min_humidity" to 30, "max_humidity" to 80))
        assertEquals("21.5 of 15.0-25.0 by 0.5: 21.5 °C", reads("input_number.a", "21.5", "", "min" to 15, "max" to 25, "step" to 0.5, "mode" to "slider", "unit_of_measurement" to "°C"))
        assertEquals("21.5 of 15.0-25.0 by 0.5: 21.5, no slider", reads("input_number.a", "21.5", "", "min" to 15, "max" to 25, "step" to 0.5, "mode" to "box"))
        assertEquals("no number to write", "0.0 of 0.0-100.0 by 1.0: null", reads("number.a", "unknown", "", "min" to 0, "max" to 100, "step" to 1))
        assertEquals("1.0 of 0.0-2.0 by 1.0: Home", reads("input_select.a", "Home", "", "options" to listOf("Away", "Home", "Night")))
        assertEquals("0.0 of 0.0-300.0 by 1.0: Idle, off", reads("timer.a", "idle"))
        assertEquals("a stopped timer isn't on, whatever is left", "90.0 of 0.0-300.0 by 1.0: Idle, off", reads("timer.a", "paused", "", "remaining" to "0:01:30"))
        assertEquals("0.0 of 10.0-90.0 by 5.0: null, off, no slider", reads("light.a", "unavailable", """, "min": 10, "max": "90""""))
    }

    @Test fun eachOfALightsAttributesReadsAndSends() {
        val of = mapOf<String, Any?>(
            "color_mode" to "rgbww", "rgb_color" to listOf(64, 160, 255), "rgbww_color" to listOf(64, 160, 255, 90, 180), "hs_color" to listOf(210, 75), "color_temp_kelvin" to 3201,
            "min_color_temp_kelvin" to 2000, "max_color_temp_kelvin" to 6500, "effect" to "Fire", "effect_list" to listOf("None", "Rainbow", "Fire"), "supported_color_modes" to listOf("rgbww", "color_temp"),
        )
        fun a(name: String) = """, "attribute": "$name""""
        for ((name, read, send) in listOf(
            Triple("color_temp", "3200.0 of 2000.0-6500.0 by 5.0: 3200 K", "turn_on color_temp_kelvin=100"),
            Triple("hue", "210.0 of 0.0-360.0 by 5.0: 210 °", "turn_on hs_color=[100,75]"),
            Triple("saturation", "75.0 of 0.0-100.0 by 5.0: 75 %", "turn_on hs_color=[210,100]"),
            Triple("red", "65.0 of 0.0-255.0 by 5.0: 65", "turn_on rgbww_color=[100,160,255,90,180]"),
            Triple("blue", "255.0 of 0.0-255.0 by 5.0: 255", "turn_on rgbww_color=[64,160,100,90,180]"),
            Triple("cold_white", "35.0 of 0.0-100.0 by 5.0: 35", "turn_on rgbww_color=[64,160,255,255,180]"),
            Triple("warm_white", "70.0 of 0.0-100.0 by 5.0: 70", "turn_on rgbww_color=[64,160,255,90,255]"),
            Triple("white", "0.0 of 0.0-100.0 by 5.0: 0, no slider", "turn_on rgbw_color=[64,160,255,255]"),
            Triple("effect", "2.0 of 0.0-2.0 by 1.0: Fire", null),
            Triple("brightness", "0.0 of 0.0-255.0 by 5.0: 0", "turn_on brightness=100"),
        )) {
            assertEquals(name, read, reads("light.a", "on", a(name), of))
            assertEquals(name, listOfNotNull(send), sends("light.a", 100.0, a(name), of))
        }
        assertEquals(listOf("turn_on effect=Rainbow"), sends("light.a", 1.0, a("effect"), of))
        assertEquals("in its own mode", listOf("turn_on rgb_color=[64,100,0]"), sends("light.a", 100.0, a("green"), "color_mode" to "rgb", "rgb_color" to listOf(64, 0, 0)))
        assertEquals(listOf("turn_off"), sends("light.a", 0.0, a("brightness"), of))
    }

    @Test fun eachDomainSendsAsTheCardDoes() {
        assertEquals(listOf("set_cover_position position=40"), sends("cover.a", 40.0))
        assertEquals(listOf("set_cover_tilt_position tilt_position=40"), sends("cover.a", 40.0, """, "attribute": "tilt""""))
        assertEquals(listOf("set_percentage percentage=66.66"), sends("fan.a", 66.66))
        assertEquals(listOf("turn_off"), sends("fan.a", 0.0))
        assertEquals(listOf("volume_set volume_level=0.4", "volume_mute is_volume_muted=false"), sends("media_player.a", 40.0, "", "is_volume_muted" to true))
        assertEquals(listOf("volume_set volume_level=0.4"), sends("media_player.a", 40.0))
        assertEquals(listOf("set_temperature temperature=21.5"), sends("climate.a", 21.5))
        assertEquals(listOf("set_temperature temperature=50"), sends("water_heater.a", 50.0))
        assertEquals(listOf("set_humidity humidity=45"), sends("humidifier.a", 45.0))
        assertEquals(listOf("set_value value=0.5"), sends("input_number.a", 0.5))
        assertEquals(listOf("select_option option=Home"), sends("input_select.a", 1.0, "", "options" to listOf("Away", "Home")))
        assertEquals(listOf("start duration=90"), sends("timer.a", 90.0))
        assertEquals(listOf("finish"), sends("timer.a", 0.0))
    }

    /** More steps than an `Int` counts: a number entity may have any range (the review of #861). */
    @Test fun aRangeOfBillionsOfStepsSlidesAndSteps() {
        for (most in listOf(4_294_967_295L, 10_000_000_000L)) {
            put("number.big", "100", "min" to 0, "max" to most, "step" to 1, "mode" to "slider")
            val r = Shown(""""entity": "number.big"""")
            sent.clear()
            r.touch(Triple(down, r.at(1.0), 16f), Triple(move, r.at(50.0), 16f))
            assertEquals("$most, its middle", most / 2.0, r.slider.value, most / 50.0)
            assertEquals("a whole number", 0.0, r.slider.value % 1.0, 0.0)
            r.touch(Triple(move, r.at(100.0) + 20f, 16f), Triple(up, r.at(100.0) + 20f, 16f))
            assertEquals(listOf("number.set_value value=$most"), sent)
            // A key and TalkBack move it from where it is, a little.
            r.slider.show(0.0, most.toDouble(), 1.0, 3_000_000_000.0, "Big") { "$it" }
            r.slider.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
            assertTrue("$most: ${r.slider.value}", r.slider.value > 3_000_000_000.0 && r.slider.value <= 3_000_000_010.0)
            r.slider.stopKeys()
            val range = r.slider.createAccessibilityNodeInfo().rangeInfo
            assertEquals("$most: ${range.min} ${range.current} ${range.max}", 3_000_000_000.0 / most, (range.current / range.max).toDouble(), 0.001)
            assertTrue(r.slider.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null))
            assertEquals("$most, a tenth back", 3_000_000_000.0 - most / 10.0, r.slider.value, most / 1000.0)
        }
    }

    /** Only a cover and a fan are off while unavailable (`isOff`), so `hide_when_off` leaves the others their state. */
    @Test fun anUnavailableEntityIsOffByItsOwnRule() {
        fun says(id: String): Boolean {
            val m = model(id, """, "hide_when_off": true""")
            return m.saysState(m.read(EntityState(id, "unavailable", emptyMap()), now, "°C").off, 400)
        }
        for (d in listOf("climate", "water_heater", "humidifier", "media_player", "number", "input_number", "input_select")) assertTrue(d, says("$d.a"))
        for (d in listOf("light", "cover", "fan", "timer")) assertFalse(d, says("$d.a"))
    }

    @Test fun aCoverSlidesItsPositionOrItsTiltOnly() {
        val brightness = """, "attribute": "brightness""""
        assertEquals("0.0 of 0.0-100.0 by 10.0: , off, no slider", reads("cover.a", "open", brightness, "current_position" to 60, "supported_features" to 255))
        assertEquals(emptyList<String>(), sends("cover.a", 40.0, brightness))
    }

    @Test fun aBlankHideStateLeavesItToTheWidth() {
        val m = SliderRowModel(JSONObject().put("hide_state", JSONObject.NULL), "light.a")
        assertEquals(listOf(true, false), listOf(400, 300).map { m.saysState(false, it) })
    }

    @Test fun anEffectIsNamedByTheLightNotByTheSlidersStep() {
        assertEquals("2.0 of 0.0-3.0 by 2.0: Rainbow", reads("light.a", "on", """, "attribute": "effect", "step": 2""", "effect" to "Rainbow", "effect_list" to listOf("None", "Rainbow", "Fire", "Sunset")))
    }

    /** The badge of a full row gets `state_color` alone (`main.ts`). */
    @Test fun aFullRowsIconIgnoresColor() {
        put("cover.blind", "open", "current_position" to 60)
        fun icon(more: String): List<Int> {
            val icon = (Shown(""""entity": "cover.blind", "show_icon": true$more""").view.parent as android.view.ViewGroup).getChildAt(0)
            val b = android.graphics.Bitmap.createBitmap(icon.width, icon.height, android.graphics.Bitmap.Config.ARGB_8888)
            icon.draw(android.graphics.Canvas(b))
            return IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }.toList()
        }
        val full = """, "full_row": true"""
        assertEquals(icon(full), icon("""$full, "color": "red""""))
        assertTrue("its own option does color it", icon(full) != icon("""$full, "state_color": true"""))
        assertEquals("over `color` too", icon("""$full, "state_color": true"""), icon("""$full, "state_color": true, "color": "red""""))
        assertTrue("and elsewhere `color` does", icon("") != icon(""", "color": "red""""))
    }

    /** The entity goes away under the finger, or while a timer counts: nothing is sent, nothing ticks. */
    @Test fun anEntityRemovedMeanwhileEndsTheEditAndTheClock() {
        fun remove(id: String) {
            store.applyCompressedEvent(JSONObject().put("r", org.json.JSONArray(listOf(id))))
            store.markSnapshot(setOf(id))
            ShadowLooper.idleMainLooper()
        }
        light(102)
        val r = desk()
        val (slider, x) = r.slider to r.at(90.0)
        r.touch(Triple(down, r.at(40.0), 16f), Triple(move, r.at(70.0), 16f))
        remove("light.desk")
        assertEquals("a warning stands there", View.GONE, (r.view.parent as View).visibility)
        MotionEvent.obtain(0, 0, up, x, 16f, 0).let { slider.dispatchTouchEvent(it); it.recycle() }
        ShadowLooper.idleMainLooper()
        assertEquals(emptyList<String>(), sent)
        put("timer.tea", "active", "remaining" to "0:04:30")
        val t = Shown(""""entity": "timer.tea"""")
        assertTrue(dev.glassworks.engine.vitro.ui.TimestampText.isTicking(t.view))
        val view = t.view
        remove("timer.tea")
        assertFalse(dev.glassworks.engine.vitro.ui.TimestampText.isTicking(view))
    }

    /** A number row's own slider, gone and back while a finger holds it, follows its entity again. */
    @Test fun aSliderDisabledUnderTheFingerTakesTheNextValue() {
        val slider = HaRowSlider(ctx()) { sent += "$it" }
        fun bind(state: String) = slider.bind(EntityState("number.a", state, mapOf("min" to 0, "max" to 100, "step" to 1)), "A")
        activity.setContentView(slider)
        slider.layout(0, 0, 216, 32)
        bind("20")
        for ((a, x) in listOf(down to 50f, move to 150f)) MotionEvent.obtain(0, 0, a, x, 16f, 0).let { slider.dispatchTouchEvent(it); it.recycle() }
        bind("unavailable")
        bind("80")
        assertEquals(80.0, slider.value, 0.0)
    }

    @Test fun aFullRowSaysItsNameOnce() {
        light(102)
        val r = desk(""", "full_row": true""")
        assertEquals("Desk", r.slider.contentDescription)
        assertNull((r.view.parent as View).contentDescription)
    }

    /** `clampAndRoundToStep` counts from 0, whatever the slider's least (Web Awesome 3.14). */
    @Test fun itsStepsCountFromZero() {
        put("climate.hall", "heat", "temperature" to 21, "min_temp" to 7, "max_temp" to 30)
        val r = Shown(""""entity": "climate.hall", "step": 5""")
        val seen = ArrayList<Double>()
        r.slider.show(7.0, 30.0, 5.0, 7.0, "Hall") { "$it" }
        for (i in 0..6) { seen += r.slider.value; r.slider.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)) }
        assertEquals(listOf(7.0, 10.0, 15.0, 20.0, 25.0, 30.0, 30.0), seen)
    }
}
