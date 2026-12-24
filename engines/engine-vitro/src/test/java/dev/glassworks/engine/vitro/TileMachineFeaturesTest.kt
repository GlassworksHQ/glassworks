/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BarGauge
import dev.glassworks.engine.vitro.cards.ButtonGroup
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.TextButtonGroup
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.barColor
import dev.glassworks.engine.vitro.cards.parseFloat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** The lawn mower, vacuum fan speed, open door and bar gauge features (`hui-*-card-feature.ts`) on a tile. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TileMachineFeaturesTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val lookups = ArrayList<(Boolean, Any?, JSONObject?) -> Unit>()
    private val session = testSession(
        store = store,
        haConfig = { JSONObject().put("version", "2026.12.0") },
        callService = { d, s, data, _ -> calls += "$d.$s $data" },
        callServiceThen = { d, s, data, _, _ -> calls += "$d.$s $data" },
        callWs = { msg, done -> if (msg.optString("type") == "config/entity_registry/get") lookups += done else done(false, null, null) },
    )

    private fun state(id: String, state: String, vararg attributes: Pair<String, Any?>) = put(id, state, attributes.toMap())

    private fun put(id: String, state: String, attributes: Map<String, Any?>) {
        store.putLocal(EntityState(id, state, attributes))
        ShadowLooper.idleMainLooper()
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun mount(id: String, feature: String): View {
        val card = JSONObject("""{"type":"tile","entity":"$id","tap_action":{"action":"toggle"},"features":[$feature]}""")
        val tile = TileCardView(testContext(activity, store, session = session), LovelaceParser.parseCard(card))
        val root = FrameLayout(activity).apply { addView(tile, FrameLayout.LayoutParams(360, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        activity.setContentView(root)
        ShadowLooper.idleMainLooper()
        root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST))
        root.layout(0, 0, 360, root.measuredHeight)
        ShadowLooper.idleMainLooper()
        return all(tile).first { it.tag == "tile-feature:${JSONObject(feature).getString("type")}" }
    }

    private fun View.press() {
        performClick()
        ShadowLooper.idleMainLooper()
    }

    private fun ButtonGroup.shown(): List<String> =
        (0 until childCount).map(::getChildAt).map { if (it.isEnabled) "${it.contentDescription}" else "(${it.contentDescription})" }

    @Test
    fun aMowersButtonsAreThoseItHasAndCanUse() {
        state("lawn_mower.a", "docked", "supported_features" to 15)
        val group = mount("lawn_mower.a", """{"type":"lawn-mower-commands"}""") as ButtonGroup
        assertEquals(listOf("Start mowing", "(Stop)", "(Return to dock)"), group.shown())
        group.getChildAt(0).press()
        state("lawn_mower.a", "mowing", "supported_features" to 15)
        assertEquals(listOf("Pause", "Stop", "Return to dock"), group.shown())
        for (i in 0..2) group.getChildAt(i).press()
        assertEquals(listOf("start_mowing", "pause", "stop", "dock").map { """lawn_mower.$it {"entity_id":"lawn_mower.a"}""" }, calls)
        state("lawn_mower.a", "mowing", "supported_features" to 5)
        assertEquals("no pause and no stop: it can't start again while it mows", listOf("(Start mowing)", "Return to dock"), group.shown())
        state("lawn_mower.a", "unavailable", "supported_features" to 15)
        assertTrue(group.shown().all { it.startsWith("(") })
        state("lawn_mower.a", "docked", "supported_features" to 0)
        assertEquals(View.GONE, group.visibility)
        state("lawn_mower.a", "mowing", "supported_features" to 15)
        assertEquals(listOf("Return to dock", "Pause"), (mount("lawn_mower.a", """{"type":"lawn-mower-commands","commands":["dock","start_pause"]}""") as ButtonGroup).shown())
    }

    @Test
    fun aVacuumsFanSpeedIsPickedFromItsList() {
        val attributes = mapOf("supported_features" to 32, "fan_speed" to "low", "fan_speed_list" to listOf("low", "high", "max"))
        put("vacuum.a", "cleaning", attributes)
        val menu = mount("vacuum.a", """{"type":"vacuum-fan-speed","fan_speeds":["max","low"]}""")
        assertTrue(all(menu).filterIsInstance<TextView>().any { it.text.toString() == "low" })
        assertEquals("mdi:fan", all(menu).filterIsInstance<MdiIconView>().first().icon)
        menu.press()
        val rows = activity.shownDropdown().dropdownRows()
        assertEquals(2, rows.size)
        rows[0].press()
        assertEquals(listOf("""vacuum.set_fan_speed {"entity_id":"vacuum.a","fan_speed":"max"}"""), calls)
        state("vacuum.a", "cleaning", "supported_features" to 0)
        assertEquals(View.GONE, menu.visibility)
    }

    private fun door(state: String = "locked", vararg more: Pair<String, Any?>): View {
        put("lock.a", state, mapOf("supported_features" to 1) + more)
        return mount("lock.a", """{"type":"lock-open-door"}""")
    }

    private fun button(door: View) = all(door).filterIsInstance<TextButtonGroup>().single().at(0)

    private fun says(door: View) = button(door).contentDescription.toString()

    private val opens = """lock.open {"entity_id":"lock.a"}"""

    private fun pass(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    /** Whether it says "Done", in the button's place. */
    private fun done(door: View) = all(door).filterIsInstance<TextButtonGroup>().single().visibility == View.INVISIBLE

    /** Asks, waits for the question to be read, and answers it. */
    private fun confirm(door: View) {
        button(door).press()
        pass(500)
        button(door).press()
    }

    @Test
    fun aFastDoubleTapDoesntOpenTheDoor() {
        val door = door()
        val ask = says(door)
        button(door).press()
        val really = says(door)
        repeat(3) {
            pass(120)
            button(door).press()
        }
        assertTrue("nobody has read the question yet", calls.isEmpty())
        assertEquals("it's still there", really, says(door))
        pass(140)
        button(door).press()
        assertEquals("half a second after it came", listOf(opens), calls)
        pass(2_100)
        button(door).press()
        pass(100)
        button(door).press()
        pass(4_950)
        assertEquals("an early tap doesn't keep the question up either", ask, says(door))
        assertEquals(1, calls.size)
    }

    @Test
    fun aTileKeepsItsSizeWhileItSaysDone() {
        val door = door()
        val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        fun height(): Int {
            root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST))
            return root.measuredHeight
        }
        val before = height()
        confirm(door)
        assertEquals(true, done(door))
        assertEquals(before, height())
    }

    @Test
    fun aDoorIsDoneOnlyOnceTheCallWentOut() {
        val door = door("locked", "code_format" to "^\\d{4}$")
        val ask = says(door)
        fun toTheCode() {
            confirm(door)
            assertEquals("not done while it asks", false, done(door))
            lookups.removeAt(0)(true, JSONObject("""{"options":{}}"""), null)
            ShadowLooper.idleMainLooper()
        }
        toTheCode()
        HaCodeDialog.lastShown!!.cancel()
        ShadowLooper.idleMainLooper()
        assertTrue(calls.isEmpty())
        assertEquals("cancelled", false, done(door))
        assertEquals(ask, says(door))
        toTheCode()
        state("lock.a", "unavailable", "supported_features" to 1)
        HaCodeDialog.lastView!!.submitButton!!.press()
        assertTrue(calls.isEmpty())
        assertEquals("the lock went away meanwhile", false, done(door))
        state("lock.a", "locked", "supported_features" to 1, "code_format" to "^\\d{4}$")
        toTheCode()
        HaCodeDialog.lastView!!.codeInput.setText("4321")
        HaCodeDialog.lastView!!.submitButton!!.press()
        assertEquals(1, calls.size)
        assertEquals(true, done(door))
    }

    @Test
    fun aDoorOpensOnlyOnASecondTapWithinFiveSeconds() {
        val door = door()
        val ask = says(door)
        button(door).press()
        assertTrue("the first tap only asks", calls.isEmpty())
        val really = says(door)
        assertTrue(really != ask)
        ShadowLooper.idleMainLooper(5_100, TimeUnit.MILLISECONDS)
        assertEquals("nobody answered", ask, says(door))
        button(door).press()
        assertTrue("it asks again", calls.isEmpty())
        pass(500)
        button(door).press()
        assertEquals(listOf(opens), calls)
        val group = all(door).filterIsInstance<TextButtonGroup>().single()
        assertEquals("done, in the button's place", View.INVISIBLE, group.visibility)
        ShadowLooper.idleMainLooper(2_100, TimeUnit.MILLISECONDS)
        assertEquals(View.VISIBLE, group.visibility)
        assertEquals(ask, says(door))
    }

    @Test
    fun aDoorThatCantBeOpenedNowIsntAndNorIsOneWithoutTheFeature() {
        for (s in listOf("unavailable", "open", "opening", "unlocking", "locking")) {
            val door = door(s)
            repeat(3) { confirm(door) }
            assertTrue(s, calls.isEmpty())
            assertEquals(s, false, button(door).isEnabled)
        }
        val door = door()
        button(door).press()
        pass(500)
        state("lock.a", "unavailable", "supported_features" to 1)
        button(door).press()
        assertTrue("it went between the taps", calls.isEmpty())
        state("lock.a", "locked", "supported_features" to 0)
        assertEquals(View.GONE, door.visibility)
    }

    @Test
    fun aCardThatWentOffScreenAsksAgain() {
        val door = door()
        val ask = says(door)
        button(door).press()
        val tile = generateSequence(door) { it.parent as? View }.first { it is TileCardView }
        val root = tile.parent as ViewGroup
        root.removeView(tile)
        root.addView(tile)
        ShadowLooper.idleMainLooper()
        assertEquals(ask, says(door))
        pass(500)
        button(door).press()
        assertTrue(calls.isEmpty())
    }

    @Test
    fun aFingerThatSlidesOverTheButtonDoesNothing() {
        val door = door()
        val ask = says(door)
        val b = button(door)
        for ((i, step) in listOf(MotionEvent.ACTION_DOWN to 0f, MotionEvent.ACTION_MOVE to 60f, MotionEvent.ACTION_UP to 60f).withIndex()) {
            val e = MotionEvent.obtain(1000L, 1000L + 20 * i, step.first, b.width / 2f + step.second, b.height / 2f, 0)
            b.dispatchTouchEvent(e)
            e.recycle()
        }
        ShadowLooper.idleMainLooper()
        assertEquals(ask, says(door))
    }

    @Test
    fun aLockWithACodeAsksForItUnlessHomeAssistantHasOne() {
        val door = door("locked", "code_format" to "^\\d{4}$")
        confirm(door)
        assertTrue("nothing goes out before the entry is read", calls.isEmpty())
        lookups.removeAt(0)(true, JSONObject("""{"options":{"lock":{"default_code":"1234"}}}"""), null)
        ShadowLooper.idleMainLooper()
        assertEquals("its own code stays with Home Assistant", listOf(opens), calls)
        calls.clear()
        ShadowLooper.idleMainLooper(2_100, TimeUnit.MILLISECONDS)
        confirm(door)
        lookups.removeAt(0)(true, JSONObject("""{"options":{}}"""), null)
        ShadowLooper.idleMainLooper()
        assertTrue("it asks", calls.isEmpty())
        val dialog = HaCodeDialog.lastView!!
        dialog.codeInput.setText("4321")
        dialog.submitButton!!.press()
        assertEquals(listOf("""lock.open {"entity_id":"lock.a","code":"4321"}"""), calls)
    }

    private fun gauge(value: String, config: String = "", vararg more: Pair<String, Any?>): BarGauge? {
        put("sensor.a", value, mapOf("unit_of_measurement" to "%") + more)
        return (mount("sensor.a", """{"type":"bar-gauge"$config}""") as BarGauge).takeIf { it.visibility == View.VISIBLE }
    }

    @Test
    fun aGaugeIsAsFullAsItsValueIsBetweenItsLimits() {
        assertEquals(0.64, gauge("64")!!.part, 1e-9)
        assertEquals(0.5, gauge("12.5", ""","min":5,"max":20""")!!.part, 1e-9)
        assertEquals(0.0, gauge("-3")!!.part, 0.0)
        assertEquals(1.0, gauge("300")!!.part, 0.0)
        assertEquals("a text that is a number counts as one", 0.25, gauge("5", ""","max":"20"""")!!.part, 1e-9)
        for (s in listOf("unknown", "unavailable", "")) assertNull(s, gauge(s))
        assertNull("no room between them", gauge("5", ""","min":20,"max":20"""))
        state("sensor.b", "5")
        assertEquals("a sensor that isn't a number", View.INVISIBLE, mount("sensor.b", """{"type":"bar-gauge"}""").visibility)
        assertEquals(12.0, parseFloat("12 L")!!, 0.0)
        assertNull(parseFloat("L 12"))
    }

    @Test
    fun aGaugesColorIsThatOfTheHighestLevelReached() {
        val ctx = testContext(activity, store, session = session)
        fun of(config: String, value: Double) = barColor(ctx, JSONObject(config), value)
        val severity = """{"severity":{"green":0,"yellow":10,"red":15}}"""
        assertEquals(ctx.theme.color("success-color"), of(severity, 3.0))
        assertEquals(ctx.theme.color("warning-color"), of(severity, 10.0))
        assertEquals(ctx.theme.color("error-color"), of(severity, 99.0))
        assertNull("the card's own", of(severity, -1.0))
        val segments = """{"severity":{"red":0},"segments":[{"from":50,"color":"#00ff00"},{"from":0,"color":"#ff0000"}]}"""
        assertEquals(0xFFFF0000.toInt(), of(segments, 49.0))
        assertEquals(0xFF00FF00.toInt(), of(segments, 50.0))
        assertNull("segments win over severity, even without one that fits", of(segments, -5.0))
    }
}
