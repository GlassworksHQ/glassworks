/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.BrightnessDialView
import dev.glassworks.engine.vitro.cards.HumidifierCardView
import dev.glassworks.engine.vitro.cards.LightCardView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.RingTouch
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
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
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.sin

/**
 * A finger on the round dials of the thermostat, humidifier and light cards, as HA's `prevent-interaction-on-scroll` has it: the
 * thumb alone, after a rest of 50 ms, and any other touch is the page's (#3706). More Info's ring takes a finger anywhere.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DialTouchTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val dp get() = activity.resources.displayMetrics.density

    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { domain, service, data, _ -> calls += "$domain.$service $data" },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    /** A card's dial: its entity, where its thumb is (0 to 1 of the ring), and what a thumb dragged to 0.75 sends. */
    private class Case(val card: String, val state: EntityState, val thumb: Double, val sent: String)

    private val cases = listOf(
        Case("thermostat", EntityState("climate.hall", "heat", mapOf("hvac_modes" to listOf("off", "heat"), "supported_features" to 1,
            "min_temp" to 10, "max_temp" to 30, "target_temp_step" to 0.5, "current_temperature" to 21, "temperature" to 15)), 0.25,
            """climate.set_temperature {"entity_id":"climate.hall","temperature":25}"""),
        Case("humidifier", EntityState("humidifier.bath", "on", mapOf("min_humidity" to 20, "max_humidity" to 80, "humidity" to 35)), 0.25,
            """humidifier.set_humidity {"entity_id":"humidifier.bath","humidity":65}"""),
        Case("light", EntityState("light.desk", "on", mapOf("supported_color_modes" to listOf("brightness"), "color_mode" to "brightness", "brightness" to 66)), 0.2525,
            "light.turn_on "),
    )

    private lateinit var page: ScrollView
    private lateinit var dial: View
    private var started = 0L

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun after(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    /** The card in a page with more under it. */
    private fun open(c: Case) {
        store.putLocal(c.state)
        val config = LovelaceParser.parseCard(JSONObject().put("type", c.card).put("entity", c.state.entityId))
        val card = when (c.card) { "light" -> LightCardView(ctx, config); "humidifier" -> HumidifierCardView(ctx, config); else -> ThermostatCardView(ctx, config) }
        page = ScrollView(activity).apply {
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(card, LinearLayout.LayoutParams((360 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(View(activity), LinearLayout.LayoutParams(1, (3000 * dp).toInt()))
            })
        }
        activity.setContentView(page)
        after(10)
        dial = all(card).first { it is ThermostatDialView || it is BrightnessDialView }
        calls.clear()
    }

    /** Where [share] of the ring is on the page, [dx] and [dy] CSS px off it. */
    private fun at(share: Double, dx: Float = 0f, dy: Float = 0f): Pair<Float, Float> {
        val size = minOf(dial.width, dial.height)
        val a = Math.toRadians(135 + 270 * share)
        val o = IntArray(2).also { dial.getLocationInWindow(it) }
        val p = IntArray(2).also { page.getLocationInWindow(it) }
        return o[0] - p[0] + dial.width / 2f + size * 145f / 320f * cos(a).toFloat() + dx * dp to o[1] - p[1] + dial.height / 2f + size * 145f / 320f * sin(a).toFloat() + dy * dp
    }

    private fun send(action: Int, to: Pair<Float, Float>, afterMs: Long = 0) {
        after(afterMs)
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) started = now
        MotionEvent.obtain(started, now, action, to.first, to.second, 0).also { page.dispatchTouchEvent(it); it.recycle() }
    }

    private fun swipeUp(share: Double) {
        send(MotionEvent.ACTION_DOWN, at(share))
        val from = at(share)
        for (i in 1..6) send(MotionEvent.ACTION_MOVE, from.first to from.second - i * 20 * dp, 8)
        send(MotionEvent.ACTION_UP, from.first to from.second - 120 * dp, 8)
        after(2000)
    }

    @Test
    fun aScrollThatStartsOnADialMovesThePageAndSendsNothing() {
        for (c in cases) for (share in listOf(c.thumb, 0.1, 0.5, 0.9)) {
            open(c)
            val said = dial.contentDescription
            swipeUp(share)
            assertEquals("${c.card} from $share", emptyList<String>(), calls)
            assertTrue("${c.card} from $share: the page moved", page.scrollY > 0)
            assertEquals("${c.card} from $share", said, dial.contentDescription)
        }
    }

    @Test
    fun aThumbThatsHeldTurnsTheRingAndThePageStays() {
        for (c in cases) {
            open(c)
            send(MotionEvent.ACTION_DOWN, at(c.thumb, dx = 6f))
            for (share in listOf(0.3, 0.5, 0.7, 0.75)) send(MotionEvent.ACTION_MOVE, at(share), 60)
            assertEquals("${c.card}: nothing before it lifts", emptyList<String>(), calls)
            send(MotionEvent.ACTION_UP, at(0.75), 10)
            after(2000)
            assertEquals("${c.card}: $calls", 1, calls.size)
            assertTrue("${c.card}: $calls", calls.single().startsWith(c.sent))
            assertEquals(c.card, 0, page.scrollY)
        }
    }

    @Test
    fun aTapOnTheRingSendsNothingAndOneOnTheThumbSetsWhatsUnderIt() {
        for (c in cases) {
            for (share in listOf(0.0, 0.6, 0.75, 1.0)) for (held in listOf(20L, 400L)) {
                open(c)
                send(MotionEvent.ACTION_DOWN, at(share))
                send(MotionEvent.ACTION_UP, at(share), held)
                after(2000)
                assertEquals("${c.card} at $share, $held ms", emptyList<String>(), calls)
            }
            open(c)
            send(MotionEvent.ACTION_DOWN, at(c.thumb + 0.03))
            send(MotionEvent.ACTION_UP, at(c.thumb + 0.03), 20)
            after(2000)
            assertEquals("${c.card}'s thumb: $calls", 1, calls.size)
        }
    }

    /** The page was busy: the moves come late, with the times they were made at. */
    @Test
    fun aScrollThatComesLateIsStillAScroll() {
        for (c in cases) {
            open(c)
            val (x, y) = at(c.thumb)
            started = SystemClock.uptimeMillis()
            MotionEvent.obtain(started, started, MotionEvent.ACTION_DOWN, x, y, 0).let { page.dispatchTouchEvent(it); it.recycle() }
            val late = MotionEvent.obtain(started, started + 10, MotionEvent.ACTION_MOVE, x, y - 30 * dp, 0)
            late.addBatch(started + 90, x, y - 160 * dp, 1f, 1f, 0)
            page.dispatchTouchEvent(late)
            late.recycle()
            MotionEvent.obtain(started, started + 100, MotionEvent.ACTION_UP, x, y - 160 * dp, 0).let { page.dispatchTouchEvent(it); it.recycle() }
            after(2000)
            assertEquals(c.card, emptyList<String>(), calls)
        }
    }

    @Test
    fun aRangesThumbsAreTakenEachByItsOwn() {
        val c = Case("thermostat", EntityState("climate.hall", "heat_cool", mapOf("hvac_modes" to listOf("off", "heat_cool"), "supported_features" to 2,
            "min_temp" to 10, "max_temp" to 30, "target_temp_step" to 0.5, "target_temp_low" to 15, "target_temp_high" to 25)), 0.25, "")
        for ((thumb, to, want) in listOf(Triple(0.25, 0.4, listOf(18, 25)), Triple(0.75, 0.9, listOf(15, 28)))) {
            open(c)
            send(MotionEvent.ACTION_DOWN, at(thumb))
            send(MotionEvent.ACTION_MOVE, at(to), 60)
            send(MotionEvent.ACTION_UP, at(to), 10)
            after(2000)
            assertEquals(listOf("""climate.set_temperature {"entity_id":"climate.hall","target_temp_low":${want[0]},"target_temp_high":${want[1]}}"""), calls)
        }
        open(c)
        send(MotionEvent.ACTION_DOWN, at(0.5))
        send(MotionEvent.ACTION_UP, at(0.5), 100)
        after(2000)
        assertEquals("between them", emptyList<String>(), calls)
    }

    /** At least HA's circle, 24 of the dial's 320, and never under 48 dp across. */
    @Test
    fun aThumbIsAsEasyToTakeAsHomeAssistants() {
        for (css in listOf(100, 134, 200, 320, 480)) {
            val size = css * dp
            assertTrue("$css: HA's", RingTouch.onThumb(24f / 320f * size, size, dp))
            assertTrue("$css: a finger's", RingTouch.onThumb(24f * dp, size, dp))
            assertFalse("$css", RingTouch.onThumb(maxOf(24f / 320f * size, 24f * dp) + 1f, size, dp))
        }
    }

    @Test
    fun moreInfosRingTakesATapAnywhere() {
        for (c in cases.filter { it.card == "thermostat" }) {
            store.putLocal(c.state)
            val sheet = MoreInfoSheet(ctx) {}
            activity.setContentView(sheet)
            sheet.show(c.state.entityId)
            after(1000)
            val d = all(sheet).filterIsInstance<ThermostatDialView>().first { it.isShown }
            val a = Math.toRadians(135 + 270 * 0.75)
            val r = d.width * 145f / 320f
            val now = SystemClock.uptimeMillis()
            for ((action, ms) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 20L)) {
                MotionEvent.obtain(now, now + ms, action, d.width / 2f + r * cos(a).toFloat(), d.height / 2f + r * sin(a).toFloat(), 0).let { d.dispatchTouchEvent(it); it.recycle() }
            }
            after(2000)
            assertEquals(listOf(c.sent), calls)
        }
    }
}
