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
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.BrightnessDialView
import dev.glassworks.engine.vitro.cards.ClimateHandle
import dev.glassworks.engine.vitro.cards.DialInfo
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.hypot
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
    private fun open(c: Case, wide: Int = 360, first: Boolean = false, high: Int? = null) {
        store.putLocal(c.state)
        val config = LovelaceParser.parseCard(JSONObject().put("type", c.card).put("entity", c.state.entityId).put("show_current_as_primary", first))
        val card = when (c.card) { "light" -> LightCardView(ctx, config); "humidifier" -> HumidifierCardView(ctx, config); else -> ThermostatCardView(ctx, config) }
        page = ScrollView(activity).apply {
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(card, LinearLayout.LayoutParams((wide * dp).toInt(), high?.let { (it * dp).toInt() } ?: ViewGroup.LayoutParams.WRAP_CONTENT))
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

    /** A new target from Home Assistant glides the thumb there over 200 ms. */
    @Test
    fun aThumbThatsStillGlidingIsTakenWhereItsDrawn() {
        val c = cases[0]
        fun dragFrom(share: Double): List<String> {
            ShadowChoreographer.setPaused(false)
            open(c)
            // A frame every 16 ms from here: the thumb has only just left when the finger comes down.
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            store.putLocal(c.state.copy(attributes = c.state.attributes + ("temperature" to 25)))
            after(0)
            send(MotionEvent.ACTION_DOWN, at(share))
            for (to in listOf(share - 0.02, 0.4, 0.5)) send(MotionEvent.ACTION_MOVE, at(to), 60)
            send(MotionEvent.ACTION_UP, at(0.5), 60)
            after(3000)
            return calls.toList()
        }
        try {
            assertEquals("where it is", listOf("""climate.set_temperature {"entity_id":"climate.hall","temperature":20}"""), dragFrom(c.thumb))
            assertEquals("where it's going", emptyList<String>(), dragFrom(0.75))
        } finally {
            ShadowChoreographer.setPaused(false)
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

    /** A range's numbers lie over the slider in HA: a tap on one picks it, though a small dial's thumb is within reach. */
    @Test
    fun aRangesNumberWinsOverTheThumbBesideIt() {
        val c = Case("thermostat", EntityState("climate.hall", "heat_cool", mapOf("hvac_modes" to listOf("off", "heat_cool"), "supported_features" to 2,
            "min_temp" to 10, "max_temp" to 40, "target_temp_step" to 0.5, "current_temperature" to 21, "target_temp_low" to 15, "target_temp_high" to 35)), 0.0, "")
        var both = 0
        for (first in listOf(false, true)) for (wide in listOf(140, 152, 176, 200)) {
            open(c, wide, first)
            val d = dial as ThermostatDialView
            page.draw(Canvas(Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)))
            val info = d.javaClass.getDeclaredField("info").apply { isAccessible = true }.get(d) as DialInfo
            val size = minOf(d.width, d.height).toFloat()
            val ring = size * (145f - 12f) / 320f - 5 * dp
            val a = Math.toRadians(135 + 270 / 6.0)
            val thumb = d.width / 2f + size * 145f / 320f * cos(a).toFloat() to d.height / 2f + size * 145f / 320f * sin(a).toFloat()
            val o = IntArray(2).also { d.getLocationInWindow(it) }
            val p = IntArray(2).also { page.getLocationInWindow(it) }
            // Every fourth px of the low number that the thumb reaches, off the ring as it's drawn.
            for (x in 0 until d.width step 4) for (y in 0 until d.height step 4) {
                if (!info.lowRect.contains(x.toFloat(), y.toFloat()) || hypot(x - thumb.first, y - thumb.second) > 24 * dp) continue
                if (hypot(x - d.width / 2f, y - d.height / 2f) > ring) continue
                both++
                d.select(ClimateHandle.HIGH)
                val at = o[0] - p[0] + x.toFloat() to o[1] - p[1] + y.toFloat()
                send(MotionEvent.ACTION_DOWN, at)
                send(MotionEvent.ACTION_UP, at, 20)
                after(1100)
                assertEquals("$wide, first: $first, at $x $y", ClimateHandle.LOW, d.selected)
                assertEquals("$wide, first: $first, at $x $y", emptyList<String>(), calls)
            }
        }
        assertTrue("the two meet somewhere", both > 0)
    }

    /**
     * A card two rows high: HA cuts a range's two numbers beside its small dial. Ours are whole, inside the ring, apart, and
     * each is picked where it's drawn.
     */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aRangesNumbersFitInsideTheSmallestDial() {
        for ((low, high, step) in listOf(Triple(20.0, 24.0, 0.5), Triple(9.5, 28.5, 0.5), Triple(68.0, 100.5, 0.5), Triple(20.0, 20.5, 0.25))) {
            val c = Case("thermostat", EntityState("climate.hall", "heat_cool", mapOf("hvac_modes" to listOf("off", "heat_cool"), "supported_features" to 2,
                "min_temp" to 7, "max_temp" to 105, "target_temp_step" to step, "current_temperature" to 21, "target_temp_low" to low, "target_temp_high" to high)), 0.0, "")
            open(c, 480, high = 120)
            val d = dial as ThermostatDialView
            val b = Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ARGB_8888)
            d.draw(Canvas(b))
            val info = d.javaClass.getDeclaredField("info").apply { isAccessible = true }.get(d) as DialInfo
            val size = d.javaClass.getDeclaredField("boxSize").apply { isAccessible = true }.getFloat(d)
            val cx = d.javaClass.getDeclaredField("cx").apply { isAccessible = true }.getFloat(d)
            val cy = d.javaClass.getDeclaredField("cy").apply { isAccessible = true }.getFloat(d)
            assertTrue("two rows: $size", size / dp in 60f..80f)
            // Every inked px is on the ring as it's drawn or inside it, and between the two there's nothing.
            val inner = size * 133f / 320f
            fun ink(x: Int, y: Int) = b.getPixel(x, y) ushr 24 > 100
            val numbers = ArrayList<Pair<Int, Int>>()
            for (x in 0 until b.width) for (y in 0 until b.height) if (ink(x, y)) {
                val r = hypot(x + 0.5f - cx, y + 0.5f - cy)
                assertTrue("$low to $high: ink at $x $y, beside the ring", r <= size * 157f / 320f + 2)
                if (r < inner - 1) numbers += x to y
            }
            assertTrue("$low to $high: clear of the ring", numbers.none { (x, y) -> hypot(x + 0.5f - cx, y + 0.5f - cy) > inner - 1.5f * dp })
            val columns = numbers.map { it.first }.toSortedSet()
            val split = info.lowRect.right.toInt()
            assertTrue("$low to $high: apart", (split - 1..split + 1).none { it in columns })
            assertTrue("$low to $high: one on each side", columns.first() < split && columns.last() > split)
            // A press on each number's middle picks it and sends nothing.
            val o = IntArray(2).also { d.getLocationInWindow(it) }
            val p = IntArray(2).also { page.getLocationInWindow(it) }
            for ((end, xs) in listOf(ClimateHandle.HIGH to columns.filter { it > split }, ClimateHandle.LOW to columns.filter { it < split })) {
                val ys = numbers.filter { it.first in xs }.map { it.second }
                val at = o[0] - p[0] + (xs.first() + xs.last()) / 2f to o[1] - p[1] + (ys.min() + ys.max()) / 2f
                send(MotionEvent.ACTION_DOWN, at)
                send(MotionEvent.ACTION_UP, at, 20)
                after(1100)
                assertEquals("$low to $high", end, d.selected)
            }
            assertEquals("$low to $high", emptyList<String>(), calls)
        }
    }

    /** The thumb can be taken hold of further out than in HA, but only a finger that moves sets anything from there. */
    @Test
    fun aStillTapBesideTheThumbsOwnCircleSetsNothing() {
        // 200 dp dials: HA's circle is 15 dp, ours 24.
        for (c in cases) for (held in listOf(20L, 400L)) {
            for ((off, sets) in listOf(20f to 0, 10f to 1)) {
                open(c, 216)
                val said = dial.contentDescription
                send(MotionEvent.ACTION_DOWN, at(c.thumb, dy = -off))
                after(held)
                if (sets == 0) assertEquals("${c.card}: nothing shows", said, dial.contentDescription)
                send(MotionEvent.ACTION_UP, at(c.thumb, dx = 1f, dy = -off))
                after(2000)
                assertEquals("${c.card}, $off off, $held ms: $calls", sets, calls.size)
            }
        }
        for (c in cases) {
            open(c, 216)
            send(MotionEvent.ACTION_DOWN, at(c.thumb, dy = -20f))
            send(MotionEvent.ACTION_MOVE, at(0.5), 60)
            send(MotionEvent.ACTION_UP, at(0.75), 10)
            after(2000)
            assertEquals("${c.card}: $calls", 1, calls.size)
        }
    }

    @Test
    fun aLightsButtonIsAsLargeAsHomeAssistants() {
        val c = cases.single { it.card == "light" }
        // 60 % of a 200 dp dial.
        for ((away, toggles) in listOf(0f to 1, 40f to 1, 52f to 1, 58f to 1, 63f to 0)) {
            open(c)
            val o = IntArray(2).also { dial.getLocationInWindow(it) }
            val p = IntArray(2).also { page.getLocationInWindow(it) }
            val to = o[0] - p[0] + dial.width / 2f + away * dp to o[1] - p[1] + dial.height / 2f
            send(MotionEvent.ACTION_DOWN, to)
            send(MotionEvent.ACTION_UP, to, 20)
            after(2000)
            assertEquals("$away dp from the middle: $calls", toggles, calls.size)
        }
    }

    /** HA only stops an unavailable light's slider. */
    @Test
    fun aLightInAnUnknownStateTakesABrightness() {
        for ((state, sent) in listOf("unknown" to 1, "off" to 1, "unavailable" to 0)) {
            open(Case("light", EntityState("light.desk", state, mapOf("supported_color_modes" to listOf("brightness"))), 0.0, ""))
            send(MotionEvent.ACTION_DOWN, at(0.0))
            send(MotionEvent.ACTION_MOVE, at(0.5), 60)
            send(MotionEvent.ACTION_UP, at(0.5), 10)
            after(2000)
            assertEquals("$state: $calls", sent, calls.size)
        }
    }

    /** At least HA's circle, 24 of the dial's 320, and never under 48 dp across. */
    @Test
    fun aThumbIsAsEasyToTakeAsHomeAssistants() {
        for (css in listOf(100, 134, 200, 320, 480)) {
            val size = css * dp
            assertTrue("$css: HA's", RingTouch.holds(24f / 320f * size, size, dp))
            assertTrue("$css: a finger's", RingTouch.holds(24f * dp, size, dp))
            assertFalse("$css", RingTouch.holds(maxOf(24f / 320f * size, 24f * dp) + 1f, size, dp))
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

    @Test
    fun aCardDragDoesNotSurviveUnavailableOrRemoval() {
        val c = cases.first { it.card == "thermostat" }
        open(c)
        send(MotionEvent.ACTION_DOWN, at(c.thumb))
        send(MotionEvent.ACTION_MOVE, at(0.6), 60)
        store.putLocal(c.state.copy(state = "unavailable"))
        after(10)
        store.putLocal(c.state.copy(attributes = c.state.attributes + ("temperature" to 18)))
        after(10)
        send(MotionEvent.ACTION_UP, at(0.6), 10)
        after(2000)
        assertEquals(emptyList<String>(), calls)

        // Entity disappears and returns while dragging: release must not write to the replacement.
        open(c)
        store.applyCompressedEvent(JSONObject().put("a", JSONObject().put(c.state.entityId,
            JSONObject().put("s", "heat").put("a", JSONObject()
                .put("min_temp", 10).put("max_temp", 30).put("target_temp_step", 0.5)
                .put("current_temperature", 21).put("temperature", 15).put("supported_features", 1)))))
        after(10)
        send(MotionEvent.ACTION_DOWN, at(c.thumb))
        send(MotionEvent.ACTION_MOVE, at(0.7), 60)
        store.applyCompressedEvent(JSONObject().put("r", org.json.JSONArray().put(c.state.entityId)))
        after(10)
        store.putLocal(c.state.copy(attributes = c.state.attributes + ("temperature" to 19)))
        after(10)
        send(MotionEvent.ACTION_UP, at(0.7), 10)
        after(2000)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun cardGlowReachesContainerPaddingAndClipsAtContainerEdge() {
        val pairs = listOf(
            Case("thermostat", EntityState("climate.hall", "heat", mapOf("hvac_modes" to listOf("off", "heat"), "supported_features" to 1,
                "min_temp" to 10, "max_temp" to 30, "target_temp_step" to 0.5, "current_temperature" to 21, "temperature" to 22, "hvac_action" to "idle")), 0.6, "") to
                Case("thermostat", EntityState("climate.hall", "heat", mapOf("hvac_modes" to listOf("off", "heat"), "supported_features" to 1,
                    "min_temp" to 10, "max_temp" to 30, "target_temp_step" to 0.5, "current_temperature" to 21, "temperature" to 22, "hvac_action" to "heating")), 0.6, ""),
            Case("humidifier", EntityState("humidifier.bath", "on", mapOf("min_humidity" to 20, "max_humidity" to 80, "humidity" to 50, "action" to "idle")), 0.5, "") to
                Case("humidifier", EntityState("humidifier.bath", "on", mapOf("min_humidity" to 20, "max_humidity" to 80, "humidity" to 50, "action" to "humidifying")), 0.5, ""),
        )
        fun render(c: Case): Triple<Bitmap, Int, IntArray> {
            open(c, wide = 360)
            val card = all(page).first { it is ThermostatCardView }
            val bitmap = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
            card.draw(Canvas(bitmap))
            val cardLoc = IntArray(2).also { card.getLocationInWindow(it) }
            val dialLoc = IntArray(2).also { dial.getLocationInWindow(it) }
            val cx = dialLoc[0] - cardLoc[0] + dial.width / 2
            return Triple(bitmap, cx, intArrayOf(dialLoc[1] - cardLoc[1] + dial.height + 4, dialLoc[1] - cardLoc[1] - 12))
        }
        for ((idleCase, activeCase) in pairs) {
            val (idleBmp, _, _) = render(idleCase)
            val (activeBmp, cx, ys) = render(activeCase)
            assertTrue("${activeCase.card}: glow must extend into dialFrame padding", activeBmp.getPixel(cx, ys[0]) != idleBmp.getPixel(cx, ys[0]))
            assertEquals("${activeCase.card}: glow must stay clipped at container edge", idleBmp.getPixel(cx, ys[1]), activeBmp.getPixel(cx, ys[1]))
        }
    }
}
