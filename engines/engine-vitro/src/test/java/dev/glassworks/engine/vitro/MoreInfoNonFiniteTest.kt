/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowControls
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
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

/**
 * Numbers that aren't finite: `"NaN"` and `"Infinity"` parse as doubles (Kotlin's `toDoubleOrNull`, and a Python HA
 * integration's JSON can carry them as numbers), and `roundToInt`, `BigDecimal` and `JSONObject.put` throw on them.
 * Each is read as no number, as HA's `Number.isFinite` checks do: the control is drawn, keyed and read by TalkBack
 * without throwing, and nothing that isn't a number goes to HA.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoNonFiniteTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<Pair<String, JSONObject?>>()

    @After fun forget() = HaDisplay.reset()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { d, s, data, _ -> calls += "$d.$s" to data },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test
    fun aNumberSliderWithNonFiniteNumbersDrawsKeysAndReadsWithoutThrowing() {
        val ctx = ctx()
        for (bad in BAD) for (key in listOf("state", "min", "max", "step")) {
            val attrs = mutableMapOf<String, Any?>("min" to 0, "max" to 10, "step" to 1, "mode" to "slider")
            val state = if (key == "state") bad.toString() else "5"
            if (key != "state") attrs[key] = bad
            val what = "$key = $bad"
            val committed = ArrayList<Double>()
            val slider = EntityRowControls.HaRowSlider(ctx) { committed += it }
            slider.bind(EntityState("input_number.x", state, attrs), "X")
            slider.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(40, View.MeasureSpec.EXACTLY))
            slider.layout(0, 0, 300, 40)
            slider.draw(Canvas(Bitmap.createBitmap(300, 40, Bitmap.Config.ARGB_8888)))
            slider.createAccessibilityNodeInfo()
            slider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
            slider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null)
            slider.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
            slider.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
            assertTrue("$what: only finite values go to HA: $committed", committed.all { it.isFinite() })
        }
    }

    @Test
    fun aNumberBoxSendsNoTypedNonFiniteValue() {
        store.putLocal(EntityState("input_number.away", "16", mapOf("min" to 10, "max" to 25, "step" to 1, "mode" to "box", "friendly_name" to "Away")))
        val card = EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": ["input_number.away"]}""")))
        card.measure(View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val input = all(card).filterIsInstance<EditText>().single()
        for (typed in listOf("NaN", "Infinity", "-Infinity")) {
            input.requestFocus()
            input.setText(typed)
            input.onEditorAction(EditorInfo.IME_ACTION_DONE)
            idle()
        }
        assertEquals(emptyList<Pair<String, JSONObject?>>(), calls)
        assertEquals("the card didn't fail", null, card.failure)
    }

    @Test
    fun aVacuumWhoseBatteryIsntFiniteShowsNoLevel() {
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()
            .put(JSONObject().put("ei", VACUUM).put("di", "robot"))
            .put(JSONObject().put("ei", BATTERY).put("di", "robot"))))
        store.putLocal(EntityState(VACUUM, "docked", mapOf("supported_features" to (4 or 8 or 8192 or 4096), "friendly_name" to "Robot")))
        for (level in listOf("NaN", "Infinity", "-Infinity")) {
            store.putLocal(EntityState(BATTERY, level, mapOf("device_class" to "battery", "unit_of_measurement" to "%")))
            val sheet = MoreInfoSheet(ctx()) {}.also { it.show(VACUUM) }
            val texts = all(sheet).filterIsInstance<TextView>().filter { it.isShownIn(sheet) }.map { it.text.toString() }
            assertTrue("$level: no level shown: $texts", texts.none { it.endsWith("%") })
            sheet.dismiss()
        }
    }

    @Test
    fun aPlayerWhoseVolumeIsntFiniteHasNoVolumeSlider() {
        for (level in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            store.putLocal(EntityState(PLAYER, "playing", mapOf("media_title" to "Song", "volume_level" to level, "supported_features" to 4)))
            val sheet = MoreInfoSheet(ctx()) {}.also { it.show(PLAYER) }
            val bar = all(sheet).filterIsInstance<SeekBar>().single()
            assertTrue("$level: no volume row", !bar.isShownIn(sheet))
            // A finite volume again shows it.
            store.putLocal(EntityState(PLAYER, "playing", mapOf("media_title" to "Song", "volume_level" to 0.3, "supported_features" to 4)))
            idle()
            assertTrue(bar.isShownIn(sheet))
            assertEquals(30, bar.progress)
            sheet.dismiss()
        }
    }

    private fun View.isShownIn(root: View): Boolean {
        var x: View? = this
        while (x != null && x !== root) {
            if (x.visibility != View.VISIBLE) return false
            x = x.parent as? View
        }
        return true
    }

    private companion object {
        const val VACUUM = "vacuum.robot"
        const val BATTERY = "sensor.robot_battery"
        const val PLAYER = "media_player.kitchen"

        /** Each kind of non-finite number, as text (a state) and as a number (an attribute). */
        val BAD: List<Any> = listOf("NaN", "Infinity", "-Infinity", Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)
    }
}
