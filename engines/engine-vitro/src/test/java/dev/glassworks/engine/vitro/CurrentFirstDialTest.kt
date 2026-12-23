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
import android.view.accessibility.AccessibilityNodeInfo
import dev.glassworks.engine.vitro.cards.ClimateHandle
import dev.glassworks.engine.vitro.cards.HumidifierCardView
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.cos
import kotlin.math.sin

/** `show_current_as_primary` on the thermostat and humidifier cards (#3629): the reading big, the target on the small line. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CurrentFirstDialTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()

    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { domain, service, data, _ -> calls += "$domain.$service $data" },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun climate(state: String, vararg extra: Pair<String, Any?>) = EntityState(
        "climate.hall", state,
        mapOf(
            "friendly_name" to "Hall", "hvac_modes" to listOf("off", "heat", "heat_cool"), "supported_features" to 387,
            "min_temp" to 10.0, "max_temp" to 30.0, "target_temp_step" to 0.5, "current_temperature" to 21.26,
        ) + extra,
    )

    private fun range() = climate("heat_cool", "target_temp_low" to 20.0, "target_temp_high" to 24.0)

    private fun humidifier(state: String, vararg extra: Pair<String, Any?>) = EntityState(
        "humidifier.bath", state,
        mapOf("friendly_name" to "Bath", "min_humidity" to 30, "max_humidity" to 80, "current_humidity" to 41.5, "humidity" to 45) + extra,
    )

    /** The card of [s] at [width] px (the large dial at 500), drawn once: the touch areas come from the drawing. */
    private fun dial(s: EntityState, first: Boolean = true, width: Int = 500): ThermostatDialView {
        store.putLocal(s)
        val domain = s.entityId.substringBefore('.')
        val json = JSONObject().put("type", if (domain == "humidifier") "humidifier" else "thermostat").put("entity", s.entityId).put("show_current_as_primary", first)
        val config = CardConfig(json.getString("type"), json)
        val card = if (domain == "humidifier") HumidifierCardView(ctx, config) else ThermostatCardView(ctx, config)
        activity.setContentView(card, ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        return all(card).filterIsInstance<ThermostatDialView>().single().also(::draw)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun draw(v: View) = v.draw(Canvas(Bitmap.createBitmap(maxOf(1, v.width), maxOf(1, v.height), Bitmap.Config.ARGB_8888)))
    private fun said(d: View) = d.contentDescription.toString().replace('\u00A0', ' ')

    private fun touch(v: View, action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        MotionEvent.obtain(now, now, action, x, y, 0).also { v.dispatchTouchEvent(it); it.recycle() }
    }

    /** A point of the ring at [value], of the dial's 10 to 30 °C. */
    private fun onRing(d: View, value: Double): Pair<Float, Float> {
        val r = d.height * 145f / 320f
        val a = Math.toRadians(135 + 270 * (value - 10) / 20)
        return d.width / 2f + r * cos(a).toFloat() to d.height / 2f + r * sin(a).toFloat()
    }

    @Test
    fun theReadingComesFirstAndTheTargetAfterIt() {
        assertEquals("Heating, 21.3 °C, 22.0 °C", said(dial(climate("heat", "temperature" to 22.0, "hvac_action" to "heating"))))
        assertEquals("without the switch", "Heating, 22.0 °C, 21.26 °C", said(dial(climate("heat", "temperature" to 22.0, "hvac_action" to "heating"), first = false)))
        assertEquals("a range has no units", "Heat cool, 21.3 °C, 20.0 · 24.0", said(dial(range())))
        assertEquals("nothing to aim for", "Off, 21.3 °C", said(dial(climate("off"))))
        assertEquals("no reading: the state, and no label", "Heat, 22.0 °C", said(dial(climate("heat", "temperature" to 22.0, "current_temperature" to null))))
        assertEquals("a reading of 0 is one", "Heat, 0 °C, 22.0 °C", said(dial(climate("heat", "temperature" to 22.0, "current_temperature" to 0.0))))
        assertEquals("Unavailable", said(dial(climate("unavailable", "current_temperature" to null))))
    }

    @Test
    fun aHumidifierReadsItsPercents() {
        assertEquals("On, 41.5%, 45%", said(dial(humidifier("on"))))
        assertEquals("Humidifying, 41.5%, 45%", said(dial(humidifier("on", "action" to "humidifying"))))
        assertEquals("without the switch", "On, 45%, 41.5%", said(dial(humidifier("on"), first = false)))
        assertEquals("On, 45%", said(dial(humidifier("on", "current_humidity" to null))))
    }

    @Test
    fun aWaterHeaterHasNoSuchSwitch() {
        fun tank() = EntityState("water_heater.tank", "eco", mapOf("friendly_name" to "Tank", "min_temp" to 40.0, "max_temp" to 65.0, "current_temperature" to 48.0, "temperature" to 55.0))
        assertEquals(said(dial(tank(), first = false)), said(dial(tank())))
    }

    /** As in HA: the target on the small line moves under the finger, the reading stays. */
    @Test
    fun theSmallLineFollowsAFingerOnTheRing() {
        val d = dial(climate("heat", "temperature" to 20.0))
        onRing(d, 20.0).let { (x, y) -> touch(d, MotionEvent.ACTION_DOWN, x, y) }
        onRing(d, 25.0).let { (x, y) -> touch(d, MotionEvent.ACTION_MOVE, x, y) }
        assertEquals("Heat, 21.3 °C, 25.0 °C", said(d))
        assertEquals("nothing sent yet", emptyList<String>(), calls)
        onRing(d, 25.0).let { (x, y) -> touch(d, MotionEvent.ACTION_UP, x, y) }
        assertEquals(listOf("""climate.set_temperature {"entity_id":"climate.hall","temperature":25}"""), calls)
    }

    @Test
    fun aFingerPicksEitherEndOnTheSmallLine() {
        for (width in listOf(500, 260, 200)) {
            val d = dial(range(), width = width)
            assertEquals(ClimateHandle.LOW, d.selected)
            val dp = activity.resources.displayMetrics.density
            val cx = d.width / 2f
            val middle = d.height / 2
            val top = (middle - (30 * dp).toInt() until d.height).first { y ->
                touch(d, MotionEvent.ACTION_DOWN, cx + 20 * dp, y.toFloat()); touch(d, MotionEvent.ACTION_UP, cx + 20 * dp, y.toFloat())
                (d.selected == ClimateHandle.HIGH).also { d.select(ClimateHandle.LOW) }
            }
            for (y in listOf(top, top + (24 * dp).toInt(), top + (47 * dp).toInt())) for ((x, end) in listOf(20 to ClimateHandle.HIGH, 40 to ClimateHandle.HIGH, -20 to ClimateHandle.LOW)) {
                touch(d, MotionEvent.ACTION_DOWN, cx + x * dp, y.toFloat()); touch(d, MotionEvent.ACTION_UP, cx + x * dp, y.toFloat())
                assertEquals("$width px, $x dp from the middle, $y", end, d.selected)
            }
            assertTrue("the line is under the big number: $top of $middle", top + 24 * dp > middle)
            val y = top + 24 * dp
            touch(d, MotionEvent.ACTION_DOWN, cx + 40 * dp, y); touch(d, MotionEvent.ACTION_UP, cx + 40 * dp, y)
            assertEquals("the high end", ClimateHandle.HIGH, d.selected)
            touch(d, MotionEvent.ACTION_DOWN, cx - 20 * dp, y); touch(d, MotionEvent.ACTION_UP, cx - 20 * dp, y)
            assertEquals("the low end", ClimateHandle.LOW, d.selected)
        }
        assertEquals("picking sends nothing", emptyList<String>(), calls)
    }

    @Test
    fun thePickedEndIsTheOneTheButtonsMove() {
        val d = dial(range())
        d.select(ClimateHandle.HIGH)
        d.nudge(1)
        assertEquals("Heat cool, 21.3 °C, 20.0 · 24.5", said(d))
        assertEquals(1, calls.size)
        JSONObject(calls.single().substringAfter(' ')).let { assertEquals(20.0, it.getDouble("target_temp_low"), 0.0); assertEquals(24.5, it.getDouble("target_temp_high"), 0.0) }
    }

    @Test
    fun talkBackReadsEachEndByNameAndWhichOneIsPicked() {
        val d = dial(range())
        val provider = requireNotNull(d.accessibilityNodeProvider)
        fun node(id: Int) = requireNotNull(provider.createAccessibilityNodeInfo(id))
        assertEquals("Lower target temperature, 20.0 °C", node(ThermostatDialView.LOW_NODE).contentDescription.toString().replace('\u00A0', ' '))
        assertEquals("Upper target temperature, 24.0 °C", node(ThermostatDialView.HIGH_NODE).contentDescription.toString().replace('\u00A0', ' '))
        assertTrue(node(ThermostatDialView.LOW_NODE).isSelected)
        assertFalse(node(ThermostatDialView.HIGH_NODE).isSelected)
        assertTrue(provider.performAction(ThermostatDialView.HIGH_NODE, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertFalse(node(ThermostatDialView.LOW_NODE).isSelected)
        assertTrue(node(ThermostatDialView.HIGH_NODE).isSelected)
    }
}
