/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.StepIconBox
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** The tile's `numeric-input` feature: its number and unit in a right-to-left page (#3464), and what TalkBack hears (#3460). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h800dp-port-mdpi")
class TileNumericInputTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = mutableListOf<String>()
    private val ctx by lazy {
        testContext(activity, store, session = testSession(store,
            callService = { domain, service, data, _ -> calls += "$domain.$service $data" },
            callServiceThen = { domain, service, data, _, done -> calls += "$domain.$service $data"; done(true) }))
    }
    private val language = HaLocale.current

    @After fun restore() = HaLocale.set(language, notify = false)

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) List(v.childCount) { all(v.getChildAt(it)) }.flatten() else emptyList()

    private fun tile(state: String, unit: String, style: String, vararg attributes: Pair<String, Any?>) = tileOf(state, unit, style, attributes.toMap())

    private fun tileOf(state: String, unit: String, style: String, attributes: Map<String, Any?>): View {
        store.putLocal(EntityState("number.level", state, mapOf("min" to 10, "max" to 30, "step" to 0.5, "unit_of_measurement" to unit) + attributes))
        val view = TileCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type": "tile", "entity": "number.level", "features": [{"type": "numeric-input", "style": "$style"}]}""")))
        activity.setContentView(view, FrameLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT))
        showWindow(activity.window.decorView)
        idle()
        return view
    }

    private inline fun <reified T : View> shown(v: View) = all(v).filterIsInstance<T>().filter { it.isShown }

    @Test
    fun aWideRangesSliderKeepsTheNumberItself() {
        // The track's place is a float: rebuilt from it, 16417 of 0-65535 read 16416.999 and Right sent 16417.999.
        val slider = shown<HaHorizontalSliderView>(tile("16417", "", "slider", "min" to 0, "max" to 65535, "step" to 1)).single()
        fun says() = slider.createAccessibilityNodeInfo().stateDescription.toString().filter { it.isDigit() || it == '.' }
        fun key(code: Int) = listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).forEach { slider.dispatchKeyEvent(KeyEvent(it, code)); idle() }
        fun sent() = calls.map { JSONObject(it.substringAfter(' ')).get("value").toString() }.also { calls.clear() }
        assertEquals("16417", says())
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(listOf("16418"), sent())
        assertEquals("16418", says())
        repeat(3) { key(KeyEvent.KEYCODE_DPAD_LEFT) }
        assertEquals(listOf("16417", "16416", "16415"), sent())
        assertTrue(slider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        idle()
        assertEquals(listOf("16416"), sent())
        // Held while HA reports another one: the key's own value goes out. Dropped: back to HA's.
        slider.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        report("50001")
        assertEquals("16417", says())
        slider.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT, 0, 0, 0, 0, KeyEvent.FLAG_CANCELED))
        idle()
        assertEquals(emptyList<String>(), sent())
        assertEquals("50001", says())
        // A finger's value is where it lifts, and keys go on from the number that was sent.
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(0, 0, action, slider.width / 4f, slider.height / 2f, 0).let { slider.dispatchTouchEvent(it); it.recycle() }
        idle()
        val dragged = sent().single().toInt()
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(listOf("${dragged + 1}"), sent())
    }

    /** HA's own report of the wide range's number. */
    private fun report(state: String) {
        store.putLocal(EntityState("number.level", state, mapOf("min" to 0, "max" to 65535, "step" to 1, "unit_of_measurement" to "")))
        idle()
    }

    @Test
    fun aRightToLeftPagePutsTheUnitLeftOfTheNumber() {
        fun unitIsLeft(unit: String): Boolean {
            // The feature's value, not the tile's state line.
            val v = shown<TextView>(tile("20", unit, "buttons")).last { "20" in it.text && unit in it.text }
            val text = v.layout.text.toString()
            fun left(c: Char) = FloatArray(4).also { b -> text.indexOf(c).let { v.layout.fillCharacterBounds(it, it + 1, b, 0) } }[0]
            return left(unit[0]) < left('2')
        }
        for (unit in listOf("%", "\u00B0C", "W")) {
            HaLocale.set(language, notify = false)
            assertFalse("English $unit", unitIsLeft(unit))
            HaLocale.set(language.copy(language = "he"), notify = false)
            assertTrue("Hebrew $unit", unitIsLeft(unit))
        }
    }

    @Test
    fun theSliderReadsItsNumberAndMovesByItsStep() {
        val slider = shown<HaHorizontalSliderView>(tile("20", "W", "slider")).single()
        assertEquals("20 W", slider.createAccessibilityNodeInfo().stateDescription.toString().replace('\u00A0', ' '))
        assertTrue(slider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        assertEquals("""number.set_value {"entity_id":"number.level","value":20.5}""", calls.single())
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) slider.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals("""number.set_value {"entity_id":"number.level","value":20}""", calls.last())
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) slider.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_MOVE_END))
        assertEquals("""number.set_value {"entity_id":"number.level","value":30}""", calls.last())
        // No number: "Unknown", not the lowest one; and nothing sent while unavailable.
        val none = shown<HaHorizontalSliderView>(tile("unknown", "W", "slider")).single()
        assertEquals(HaText.ui("state.default.unknown"), none.createAccessibilityNodeInfo().stateDescription.toString())
        calls.clear()
        shown<HaHorizontalSliderView>(tile("unavailable", "W", "slider")).single().performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
        assertTrue(calls.toString(), calls.isEmpty())
    }

    @Test
    fun theButtonsHaveHasNames() {
        val names = shown<StepIconBox>(tile("20", "W", "buttons")).map { it.contentDescription.toString() }
        val ha = listOf("decrement", "increment").map { HaText.ui("ui.components.number-buttons.$it") }
        assertTrue(ha.toString(), ha.all { it.isNotEmpty() })
        assertEquals(ha, names)
    }

    /** `ha-control-number-buttons`: `_boundedValue`, `_value` and the two buttons' `disabled`. */
    @Test
    fun theButtonsStepThroughMultiplesOfTheStepAndStopAtTheLimits() {
        fun buttons(state: String, attributes: Map<String, Any?> = emptyMap()): Pair<List<StepIconBox>, () -> String> {
            val view = tileOf(state, "W", "buttons", attributes)
            return shown<StepIconBox>(view) to { shown<TextView>(view).last().text.toString().filter { it > ' ' && it != '\u00A0' } }
        }
        fun sent() = calls.map { JSONObject(it.substringAfter(' ')).get("value").toString() }.also { calls.clear() }
        val odd = mapOf("min" to 1, "max" to 99, "step" to 10)
        buttons("6", odd).let { (b, text) ->
            b[1].performClick(); idle()
            assertEquals("round(1.6) tens", listOf("20"), sent())
            assertEquals("20W", text())
            repeat(3) { b[0].performClick() }
            idle()
            assertEquals("down to the minimum, not to 0", listOf("10", "1"), sent())
            assertEquals(listOf(false, true), b.map { it.isEnabled })
        }
        buttons("96", odd).let { (b, _) ->
            b[1].performClick(); idle()
            assertEquals("the maximum, not 110", listOf("99"), sent())
            assertEquals(listOf(true, false), b.map { it.isEnabled })
        }
        // No value counts as 0, and only its unit shows.
        buttons("unknown", mapOf("min" to -5, "max" to 5, "step" to 0.1)).let { (b, text) ->
            assertEquals("W", text())
            assertEquals(listOf(true, true), b.map { it.isEnabled })
            b[1].performClick(); b[1].performClick(); b[1].performClick(); idle()
            assertEquals(listOf("0.1", "0.2", "0.3"), sent())
            assertEquals("0.3W", text())
        }
        buttons("unavailable").let { (b, _) ->
            assertEquals(listOf(false, false), b.map { it.isEnabled })
            b.forEach { it.performClick() }; idle()
            assertEquals(emptyList<String>(), sent())
        }
    }

    /** `ha-tile-container` keeps every click on its features from the tile: a button at its limit, and the number itself. */
    @Test
    fun aTouchOnTheButtonsNeverReachesTheTile() {
        fun run(what: String, entity: EntityState, feature: String) {
            store.putLocal(entity)
            val view = TileCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "${entity.entityId}",
                "tap_action": {"action": "perform-action", "perform_action": "script.tile"}, "features": [$feature]}""")))
            activity.setContentView(view, FrameLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT))
            showWindow(activity.window.decorView)
            idle()
            calls.clear()
            fun touch(x: Float, y: Float) {
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(0, 0, action, x, y, 0).let { view.dispatchTouchEvent(it); it.recycle() }
                idle(1_500)
            }
            val (minus, plus) = shown<StepIconBox>(view)
            assertEquals("$what is at its highest", listOf(true, false), listOf(minus.isEnabled, plus.isEnabled))
            fun middle(v: View): Pair<Float, Float> = android.graphics.Rect(0, 0, v.width, v.height).also { view.offsetDescendantRectToMyCoords(v, it) }.let { it.exactCenterX() to it.exactCenterY() }
            middle(plus).let { (x, y) -> touch(x, y) }
            assertEquals("$what: the button that's off", emptyList<String>(), calls)
            middle(plus.parent as View).let { (x, y) -> touch(x, y) }
            assertEquals("$what: the number", emptyList<String>(), calls)
            middle(minus).let { (x, y) -> touch(x, y) }
            assertEquals("$what: the other one works", 1, calls.size)
            assertFalse(what, calls.single().startsWith("script"))
            calls.clear()
            touch(200f, 10f)
            assertEquals("$what: the tile itself", listOf("script.tile"), calls.map { it.substringBefore(' ') })
        }
        run("number", EntityState("number.level", "30", mapOf("min" to 10, "max" to 30, "step" to 1)), """{"type": "numeric-input", "style": "buttons"}""")
        run("temperature", EntityState("climate.hall", "heat", mapOf("supported_features" to 1, "temperature" to 30, "min_temp" to 7, "max_temp" to 30, "hvac_modes" to listOf("heat"))),
            """{"type": "target-temperature", "style": "buttons"}""")
        run("humidity", EntityState("humidifier.den", "on", mapOf("humidity" to 80, "min_humidity" to 30, "max_humidity" to 80)), """{"type": "target-humidity", "style": "buttons"}""")
    }
}
