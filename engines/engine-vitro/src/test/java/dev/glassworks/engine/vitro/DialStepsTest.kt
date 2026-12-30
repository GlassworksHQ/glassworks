/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.ClimateHandle
import dev.glassworks.engine.vitro.cards.HumidifierCardView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.sin

/** − and + on a dial: shown at once, one call a second after the last press, as HA's state controls do (#3642). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DialStepsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val config = JSONObject()

    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, haConfig = { config },
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { domain, service, data, _ -> calls += "$domain.$service $data" },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun climate(state: String, vararg extra: Pair<String, Any?>) = EntityState("climate.hall", state, mapOf(
        "friendly_name" to "Hall", "hvac_modes" to listOf("off", "heat", "heat_cool"), "supported_features" to 3,
        "min_temp" to 10, "max_temp" to 30, "target_temp_step" to 0.5, "current_temperature" to 21,
    ) + extra)

    private fun heat(target: Double, vararg extra: Pair<String, Any?>) = climate("heat", "temperature" to target, *extra)
    private fun range(low: Double, high: Double) = climate("heat_cool", "target_temp_low" to low, "target_temp_high" to high)

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun dialIn(v: View) = all(v).filterIsInstance<ThermostatDialView>().first { it.isShown }

    private fun after(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun card(s: EntityState): View {
        store.putLocal(s)
        val type = if (s.entityId.startsWith("humidifier.")) "humidifier" else "thermostat"
        val config = CardConfig(type, JSONObject().put("type", type).put("entity", s.entityId))
        val card = if (type == "humidifier") HumidifierCardView(ctx, config) else ThermostatCardView(ctx, config)
        activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        ShadowLooper.idleMainLooper()
        return card
    }

    private fun sheet(s: EntityState): MoreInfoSheet {
        store.putLocal(s)
        val sheet = MoreInfoSheet(ctx) {}
        activity.setContentView(sheet)
        sheet.show(s.entityId)
        ShadowLooper.idleMainLooper()
        return sheet
    }

    private fun said(d: View) = d.contentDescription.toString().replace('\u00A0', ' ')

    private fun touch(d: View, action: Int, value: Double) {
        val r = d.height * 145f / 320f
        val a = Math.toRadians(135 + 270 * (value - 10) / 20)
        val now = SystemClock.uptimeMillis()
        MotionEvent.obtain(now, now, action, d.width / 2f + r * cos(a).toFloat(), d.height / 2f + r * sin(a).toFloat(), 0)
            .also { d.dispatchTouchEvent(it); it.recycle() }
    }

    /** The finger takes hold of the thumb at [value] and rests, as a card's dial asks. */
    private fun hold(d: View, value: Double) {
        touch(d, MotionEvent.ACTION_DOWN, value)
        after(60)
    }

    private fun single(v: String) = """climate.set_temperature {"entity_id":"climate.hall","temperature":$v}"""
    private fun both(low: String, high: String) =
        """climate.set_temperature {"entity_id":"climate.hall","target_temp_low":$low,"target_temp_high":$high}"""

    @Test
    fun fiveQuickPressesAreOneCallASecondAfterTheLast() {
        for (open in listOf<() -> View>({ card(heat(20.0)) }, { sheet(heat(20.0)) })) {
            val view: View = open()
            calls.clear()
            val d = dialIn(view)
            repeat(5) { d.nudge(1); after(200) }
            assertEquals("each shows at once", true, "22.5 °C" in said(d))
            after(600)
            assertEquals("not yet", emptyList<String>(), calls)
            after(300)
            assertEquals(listOf(single("22.5")), calls)
            after(5000)
            assertEquals("and only once", 1, calls.size)
        }
    }

    @Test
    fun theHumidityAndWaterHeaterDialsWaitToo() {
        val humidity = dialIn(card(EntityState("humidifier.bath", "on", mapOf("min_humidity" to 30, "max_humidity" to 80, "humidity" to 45))))
        repeat(3) { humidity.nudge(1) }
        assertEquals(emptyList<String>(), calls)
        after(1000)
        assertEquals(listOf("""humidifier.set_humidity {"entity_id":"humidifier.bath","humidity":48}"""), calls)
        calls.clear()
        val tank = dialIn(card(EntityState("water_heater.tank", "eco", mapOf("min_temp" to 40, "max_temp" to 65, "temperature" to 50, "target_temp_step" to 1))))
        repeat(3) { tank.nudge(-1) }
        after(1000)
        assertEquals(listOf("""water_heater.set_temperature {"entity_id":"water_heater.tank","temperature":47}"""), calls)
    }

    @Test
    fun aPressKeepsItsDecimals() {
        val d = dialIn(card(heat(20.5, "target_temp_step" to 1)))
        d.nudge(1)
        after(1000)
        assertEquals(listOf(single("21.5")), calls)
    }

    @Test
    fun aDragAfterAPressSendsOnlyItsOwnValue() {
        val d = dialIn(card(heat(20.0)))
        d.nudge(1)
        hold(d, 20.5)
        touch(d, MotionEvent.ACTION_MOVE, 22.0)
        after(3000)
        assertEquals("nothing while the finger is down", emptyList<String>(), calls)
        touch(d, MotionEvent.ACTION_UP, 25.0)
        after(3000)
        assertEquals(listOf(single("25")), calls)
    }

    @Test
    fun aDragThatIsCancelledGoesBackToThePress() {
        val d = dialIn(card(heat(20.0)))
        d.nudge(1)
        hold(d, 20.5)
        touch(d, MotionEvent.ACTION_MOVE, 25.0)
        touch(d, MotionEvent.ACTION_CANCEL, 25.0)
        assertEquals(true, "20.5 °C" in said(d))
        after(1000)
        assertEquals(listOf(single("20.5")), calls)
    }

    @Test
    fun aPressOnEachEndOfARangeSendsBoth() {
        for (open in listOf<() -> View>({ card(range(20.0, 24.0)) }, { sheet(range(20.0, 24.0)) })) {
            val view: View = open()
            calls.clear()
            val d = dialIn(view)
            d.select(ClimateHandle.LOW)
            d.nudge(1)
            d.select(ClimateHandle.HIGH)
            d.nudge(1)
            d.nudge(1)
            after(1000)
            assertEquals(listOf(both("20.5", "25")), calls)
        }
    }

    @Test
    fun aDragOfOneEndTakesThePressOnTheOtherWithIt() {
        config.put("version", "2026.12.0")
        val d = dialIn(card(range(20.0, 24.0)))
        d.nudge(1)
        hold(d, 24.0)
        touch(d, MotionEvent.ACTION_MOVE, 26.0)
        touch(d, MotionEvent.ACTION_UP, 26.0)
        after(3000)
        assertEquals(listOf(both("20.5", "26")), calls)
        // Dragged onto the end just pressed for, it stops there.
        calls.clear()
        d.select(ClimateHandle.HIGH)
        d.nudge(-1)
        hold(d, 20.5)
        touch(d, MotionEvent.ACTION_MOVE, 29.0)
        touch(d, MotionEvent.ACTION_UP, 29.0)
        after(3000)
        assertEquals(listOf(both("25.5", "25.5")), calls)
    }

    @Test
    fun aJanuaryDragPastTheJustPressedEndPushesItAndCancelsThePendingCall() {
        config.put("version", "2027.1.0")
        val d = dialIn(card(range(20.5, 26.0)))
        d.select(ClimateHandle.HIGH)
        d.nudge(-1)
        hold(d, 20.5)
        touch(d, MotionEvent.ACTION_MOVE, 29.0)
        touch(d, MotionEvent.ACTION_UP, 29.0)
        after(3000)
        assertEquals(listOf(both("29", "29")), calls)
    }

    @Test
    fun aHeldKeyTakesThePressWithIt() {
        val d = dialIn(card(heat(20.0)))
        d.nudge(1)
        d.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        after(3000)
        assertEquals(emptyList<String>(), calls)
        d.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
        after(3000)
        assertEquals(listOf(single("21")), calls)
        // Back to where Home Assistant still is: the press before it is taken back too.
        calls.clear()
        d.nudge(1)
        store.putLocal(heat(21.0, "current_temperature" to 20))
        d.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        d.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT))
        after(3000)
        assertEquals(listOf(single("21")), calls)
    }

    /** HA's timer outlives its card and its dialog: what was pressed is sent, once. */
    @Test
    fun closingWithinTheSecondStillSendsOnce() {
        for (open in listOf<() -> View>({ card(heat(20.0)) }, { sheet(heat(20.0)) })) {
            val view: View = open()
            calls.clear()
            dialIn(view).nudge(1)
            activity.setContentView(FrameLayout(activity))
            after(3000)
            assertEquals(listOf(single("20.5")), calls)
        }
        calls.clear()
        val closing = sheet(heat(20.0))
        dialIn(closing).nudge(1)
        closing.dismiss()
        after(3000)
        assertEquals("a dismissed dialog", listOf(single("20.5")), calls)
    }

    @Test
    fun aChangeFromHomeAssistantMeanwhileDoesNotUndoThePressNorIsItUndone() {
        val d = dialIn(card(range(20.0, 24.0)))
        d.nudge(1)
        store.putLocal(range(20.0, 26.0))
        ShadowLooper.idleMainLooper()
        assertEquals("the press stays, HA's other end shows", true, "20.5 °C, 26.0 °C" in said(d))
        after(1000)
        assertEquals(listOf(both("20.5", "26")), calls)
        calls.clear()
        val one = dialIn(card(heat(20.0)))
        one.nudge(1)
        store.putLocal(heat(20.0, "current_temperature" to 23))
        ShadowLooper.idleMainLooper()
        assertEquals(true, "20.5 °C" in said(one))
        after(1000)
        assertEquals(listOf(single("20.5")), calls)
    }

    @Test
    fun nothingIsSentToAThermostatThatCanNoLongerTakeIt() {
        val gone = listOf(climate("off", "temperature" to null), climate("unavailable", "temperature" to 20.0), range(20.0, 24.0))
        for (next in gone) {
            val d = dialIn(card(heat(20.0)))
            d.nudge(1)
            store.putLocal(next)
            after(3000)
            assertEquals(next.state, emptyList<String>(), calls)
        }
        val d = dialIn(card(range(20.0, 24.0)))
        d.nudge(1)
        store.putLocal(heat(22.0))
        after(3000)
        assertEquals("a range that became one target", emptyList<String>(), calls)
    }

    /** Back to what Home Assistant last reported is a change too: it may not have caught up with the call before. */
    @Test
    fun thereAndBackIsSentAsWell() {
        val d = dialIn(card(heat(20.0)))
        d.nudge(1)
        d.nudge(-1)
        after(3000)
        assertEquals(listOf(single("20")), calls)
        calls.clear()
        d.nudge(1)
        after(1000)
        d.nudge(-1)
        // The thermostat is slow: Home Assistant says 20 again before the second press is sent.
        store.putLocal(heat(20.0, "current_temperature" to 22))
        after(3000)
        assertEquals(listOf(single("20.5"), single("20")), calls)
        calls.clear()
        val r = dialIn(card(range(20.0, 24.0)))
        r.select(ClimateHandle.HIGH)
        r.nudge(1)
        after(1000)
        r.nudge(-1)
        store.putLocal(range(20.0, 24.0))
        after(3000)
        assertEquals(listOf(both("20", "24.5"), both("20", "24")), calls)
    }

    @Test
    fun anUnavailableThermostatTakesNoTarget() {
        val d = dialIn(card(heat(20.0)))
        store.putLocal(climate("unavailable", "temperature" to 20.0))
        d.onCommit(24.0)
        val r = dialIn(card(range(20.0, 24.0)))
        store.putLocal(climate("unavailable", "target_temp_low" to 20.0, "target_temp_high" to 24.0))
        r.onRangeCommit(ClimateHandle.LOW, 21.0, 24.0)
        assertEquals(emptyList<String>(), calls)
    }

    /** Some devices start heating on a new target, so a press doesn't outlive the thermostat being turned off. */
    @Test
    fun turningOffDropsThePressesThatWait() {
        val off = climate("off", "temperature" to 20.0)
        val offRange = range(20.0, 24.0).copy(state = "off")
        for ((on, then) in listOf(heat(20.0) to off, range(20.0, 24.0) to offRange)) {
            for (open in listOf<() -> View>({ card(on) }, { sheet(on) })) for (closes in listOf(false, true)) {
                val view: View = open()
                calls.clear()
                val d = dialIn(view)
                d.nudge(1)
                store.putLocal(then)
                if (closes) activity.setContentView(FrameLayout(activity)) else after(100)
                if (!closes) assertEquals("the target it has", true, "20.0 °C" in said(d))
                after(3000)
                assertEquals("${view.javaClass.simpleName} ${on.state}, closes: $closes", emptyList<String>(), calls)
            }
        }
        val bath = EntityState("humidifier.bath", "on", mapOf("min_humidity" to 30, "max_humidity" to 80, "humidity" to 45))
        val tank = EntityState("water_heater.tank", "eco", mapOf("min_temp" to 40, "max_temp" to 65, "temperature" to 50, "target_temp_step" to 1))
        for (s in listOf(bath, tank)) {
            dialIn(card(s)).nudge(1)
            store.putLocal(s.copy(state = "off"))
            after(3000)
            assertEquals(s.entityId, emptyList<String>(), calls)
        }
        for (open in listOf<() -> View>({ card(off) }, { sheet(off) })) {
            val view: View = open()
            calls.clear()
            dialIn(view).nudge(1)
            store.putLocal(off.copy(attributes = off.attributes + ("current_temperature" to 18)))
            after(3000)
            assertEquals("pressed while it's off", listOf(single("20.5")), calls)
        }
    }

    /** A card in a view that isn't shown hears of nothing until it's back, and its second runs out meanwhile. */
    @Test
    fun aHiddenCardLooksAtTheThermostatBeforeItSends() {
        fun pressedThenHidden(on: EntityState, then: EntityState): List<String> {
            calls.clear()
            val c = card(on)
            dialIn(c).nudge(1)
            (c as CardSurface).setViewHidden(true)
            store.putLocal(then)
            after(3000)
            return calls.toList()
        }
        assertEquals("turned off", emptyList<String>(), pressedThenHidden(heat(20.0), climate("off", "temperature" to 20.0)))
        assertEquals("a range, off", emptyList<String>(), pressedThenHidden(range(20.0, 24.0), range(20.0, 24.0).copy(state = "off")))
        assertEquals("its new minimum", listOf(single("22")), pressedThenHidden(heat(20.0), heat(20.0, "min_temp" to 22)))
        assertEquals("nothing new", listOf(single("20.5")), pressedThenHidden(heat(20.0), heat(20.0)))
    }

    @Test
    fun aRangeThatWaitsStaysWithinNewLimits() {
        val d = dialIn(card(range(20.0, 24.0)))
        d.nudge(1)
        store.putLocal(range(22.0, 24.0).let { it.copy(attributes = it.attributes + ("min_temp" to 22)) })
        ShadowLooper.idleMainLooper()
        assertEquals("the low end", true, "22.0 °C, 24.0 °C" in said(d))
        d.nudge(1)
        after(1000)
        assertEquals("a press goes on from there", listOf(both("22.5", "24")), calls)
        calls.clear()
        val high = dialIn(card(range(20.0, 24.0)))
        high.select(ClimateHandle.HIGH)
        high.nudge(1)
        store.putLocal(range(20.0, 23.0).let { it.copy(attributes = it.attributes + ("max_temp" to 23)) })
        ShadowLooper.idleMainLooper()
        assertEquals("the high end", true, "20.0 °C, 23.0 °C" in said(high))
        after(1000)
        assertEquals(listOf(both("20", "23")), calls)
    }

    /** A thermostat can report a target outside its own limits: what's shown while a press waits is what's sent (#3828). */
    @Test
    fun theOtherEndShowsWhatIsSentWhileAPressWaits() {
        val high = range(20.0, 32.0)
        val d = dialIn(card(high))
        assertEquals("nothing waits: as Home Assistant has it", true, "20.0 °C, 32.0 °C" in said(d))
        d.nudge(1)
        assertEquals(true, "20.5 °C, 30.0 °C" in said(d))
        store.putLocal(high.copy(attributes = high.attributes + ("current_temperature" to 22)))
        ShadowLooper.idleMainLooper()
        assertEquals("and after an update", true, "20.5 °C, 30.0 °C" in said(d))
        after(1000)
        assertEquals(listOf(both("20.5", "30")), calls)
        calls.clear()
        val low = dialIn(card(range(8.0, 24.0)))
        low.select(ClimateHandle.HIGH)
        low.nudge(-1)
        assertEquals(true, "10.0 °C, 23.5 °C" in said(low))
        after(1000)
        assertEquals(listOf(both("10", "23.5")), calls)
    }

    @Test
    fun theEndsNeverCrossWhileAPressWaits() {
        config.put("version", "2026.12.0")
        val d = dialIn(card(range(20.0, 24.0)))
        d.select(ClimateHandle.HIGH)
        d.nudge(-1)
        store.putLocal(range(26.0, 28.0))
        ShadowLooper.idleMainLooper()
        assertEquals(true, "26.0 °C, 26.0 °C" in said(d))
        after(1000) // Sent now, not by the next card as it replaces this one: that would change its range.
        // From 2027.1 the end pressed for stays, and pushes the other.
        config.put("version", "2027.1.0")
        val pushes = dialIn(card(range(20.0, 24.0)))
        pushes.select(ClimateHandle.HIGH)
        pushes.nudge(-1)
        store.putLocal(range(26.0, 28.0))
        ShadowLooper.idleMainLooper()
        assertEquals(true, "23.5 °C, 23.5 °C" in said(pushes))
    }

    @Test fun releaseSendsBeforeTheNextDialogCanWrite() {
        val a = sheet(heat(20.0))
        val old = dialIn(a)
        old.nudge(1)
        a.dismiss()
        assertEquals(listOf(single("20.5")), calls)
        old.onCommit(21.0)
        val b = dialIn(sheet(heat(20.5)))
        b.onCommit(19.0)
        after(2000)
        assertEquals(listOf(single("20.5"), single("19")), calls)
    }

    @Test fun aTouchCancelsTheHeldKeyEvenWhenTheTouchIsCancelled() {
        val d = dialIn(sheet(heat(20.0)))
        val key = KeyEvent.KEYCODE_DPAD_RIGHT
        d.onKeyDown(key, KeyEvent(KeyEvent.ACTION_DOWN, key))
        hold(d, 22.0)
        d.onKeyUp(key, KeyEvent(KeyEvent.ACTION_UP, key))
        assertEquals(emptyList<String>(), calls)
        touch(d, MotionEvent.ACTION_UP, 22.0)
        assertEquals(listOf(single("22")), calls)
        d.onKeyDown(key, KeyEvent(KeyEvent.ACTION_DOWN, key))
        hold(d, 23.0)
        touch(d, MotionEvent.ACTION_CANCEL, 23.0)
        d.onKeyUp(key, KeyEvent(KeyEvent.ACTION_UP, key))
        assertEquals(listOf(single("22")), calls)
    }

    @Test fun keysCannotCommitDuringADrag() {
        val d = dialIn(sheet(heat(20.0)))
        hold(d, 21.0)
        val key = KeyEvent.KEYCODE_DPAD_RIGHT
        d.onKeyDown(key, KeyEvent(KeyEvent.ACTION_DOWN, key))
        d.onKeyUp(key, KeyEvent(KeyEvent.ACTION_UP, key))
        assertEquals(emptyList<String>(), calls)
        touch(d, MotionEvent.ACTION_UP, 22.0)
        assertEquals(listOf(single("22")), calls)
    }

    @Test fun tappingARangeNumberCancelsAHeldKeyAndBlocksKeysWhileHeld() {
        val s = sheet(range(20.0, 24.0))
        val d = dialIn(s)
        val size = 320
        d.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY))
        d.layout(0, 0, size, size)
        d.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)))
        val info = d.javaClass.getDeclaredField("info").apply { isAccessible = true }.get(d)
        val highRect = info.javaClass.getDeclaredField("highRect").apply { isAccessible = true }.get(info) as android.graphics.RectF
        val lowRect = info.javaClass.getDeclaredField("lowRect").apply { isAccessible = true }.get(info) as android.graphics.RectF
        assertEquals(false, highRect.isEmpty || lowRect.isEmpty)
        fun tapNumber(action: Int, rect: android.graphics.RectF) {
            val now = SystemClock.uptimeMillis()
            MotionEvent.obtain(now, now, action, rect.centerX(), rect.centerY(), 0).also { d.dispatchTouchEvent(it); it.recycle() }
        }
        val key = KeyEvent.KEYCODE_DPAD_RIGHT
        // Touching a center range number cancels a held D-pad key edit.
        d.onKeyDown(key, KeyEvent(KeyEvent.ACTION_DOWN, key))
        tapNumber(MotionEvent.ACTION_DOWN, highRect)
        d.onKeyUp(key, KeyEvent(KeyEvent.ACTION_UP, key))
        tapNumber(MotionEvent.ACTION_UP, highRect)
        assertEquals(emptyList<String>(), calls)
        // Holding a center range number blocks D-pad key edits.
        tapNumber(MotionEvent.ACTION_DOWN, lowRect)
        d.onKeyDown(key, KeyEvent(KeyEvent.ACTION_DOWN, key))
        d.onKeyUp(key, KeyEvent(KeyEvent.ACTION_UP, key))
        tapNumber(MotionEvent.ACTION_UP, lowRect)
        assertEquals(emptyList<String>(), calls)
    }
}
