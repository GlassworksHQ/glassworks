/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.McgCountdown
import dev.glassworks.engine.vitro.cards.McgDialView
import dev.glassworks.engine.vitro.cards.ModernCircularGaugeCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridSize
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
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** modern-circular-gauge 0.15.0's half and full gauges, countdowns and templates (#3366). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class McgTypesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val opened = ArrayList<String>()

    /** What each template was asked with, and how to answer it. */
    private val templates = LinkedHashMap<String, (String) -> Unit>()
    private var now = 1_794_499_680_000L // 2026-11-12T16:08:00Z

    private fun gauge(config: String, s: EntityState): ModernCircularGaugeCardView {
        store.putLocal(s)
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = { opened += it },
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { template, answer -> templates[template] = answer; {} }, now = { now },
        )
        val card = ModernCircularGaugeCardView(ctx, LovelaceParser.parseCard(JSONObject("{type: 'custom:modern-circular-gauge', entity: '${s.entityId}'$config}")))
        activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(300, 300)) })
        ShadowLooper.idleMainLooper()
        return card
    }

    private fun sensor(v: String) = EntityState("sensor.a", v, mapOf("unit_of_measurement" to "%", "friendly_name" to "A"))
    private fun timer(state: String, vararg attrs: Pair<String, Any?>) =
        EntityState("timer.tea", state, mapOf("duration" to "0:10:00", "friendly_name" to "Tea") + attrs)

    /** The original gives a template its config with the defaults in it (setConfig, l. 117). */
    @Test
    fun aTemplateReadsTheCardsDefaults() {
        gauge(", max: '{{ config.min + 80 }}', show_state: false", sensor("40"))
        val config = templates.keys.single { "config.min" in it }
        assertTrue(config, "\\\"min\\\":0" in config && "\\\"show_header\\\":true" in config && "\\\"show_state\\\":false" in config)
    }

    private fun said(c: ModernCircularGaugeCardView) = c.dial.contentDescription?.toString()
    private fun second() { now += 1_000; ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS) }

    @Test
    fun anActiveTimerCountsDownOverItsDuration() {
        val c = gauge("", timer("active", "finishes_at" to "2026-11-12T16:13:00+00:00"))
        assertEquals("5:00", said(c))
        assertEquals("half of 10 minutes", 0.5f, c.dial.shownArc.end, 0.01f)
        second()
        assertEquals("4:59", said(c))
        // Paused, its time stands still.
        store.putLocal(timer("paused", "remaining" to "0:04:59"))
        ShadowLooper.idleMainLooper()
        assertEquals("4:59 (Paused)", said(c))
        now += 60_000
        ShadowLooper.idleMainLooper(3, TimeUnit.SECONDS)
        assertEquals("4:59 (Paused)", said(c))
        store.putLocal(timer("active", "finishes_at" to "2026-11-12T16:09:10+00:00"))
        ShadowLooper.idleMainLooper()
        val from = said(c)
        second()
        assertTrue("it runs again: $from, ${said(c)}", from != said(c))
        store.putLocal(timer("idle"))
        ShadowLooper.idleMainLooper()
        assertEquals("Idle", said(c))
        assertFalse(c.dial.shownArc.visible)
        assertEquals("a max of its own wins", 0.25f, gauge(", max: 1200", timer("active", "finishes_at" to java.time.Instant.ofEpochMilli(now + 300_000).toString())).dial.shownArc.end, 0.01f)
    }

    @Test
    fun aButtonsAndAScenesTimeIsPast() {
        for (id in listOf("button.bell", "input_button.bell", "scene.dinner")) {
            assertEquals(id, "00:00", said(gauge("", EntityState(id, "2026-11-12T10:00:00+00:00", emptyMap()))))
            assertEquals(id, "0s", said(gauge(", time_format: 'compact'", EntityState(id, "2026-11-12T10:00:00+00:00", emptyMap()))))
            assertEquals("$id, never pressed", "NaN", said(gauge("", EntityState(id, "unknown", emptyMap()))))
        }
    }

    @Test
    fun timesAreWrittenAsTheCardDoes() {
        fun all(seconds: Int) = listOf("digital", "compact", "minutes").flatMap { f -> listOf(true, false).map { McgCountdown.format(seconds.toDouble(), it, f) } }
        assertEquals(listOf("1:02:03", "1:02", "1h 2m 3s", "1h 2m", "62m", "62m"), all(3723))
        assertEquals(listOf("4:05", "00:04", "4m 5s", "4m", "4m", "4m"), all(245))
        assertEquals(listOf("9", "00:00", "9s", "0m", "0m", "0m"), all(9))
        assertEquals(listOf("00:00", "00:00", "0s", "0s", "0s", "0s"), all(0))
        assertTrue("two parts are no duration, as in JavaScript", McgCountdown.durationToSeconds("10:00").isNaN())
    }

    @Test
    fun templatesNameTheGaugeAndSetItsEnds() {
        val c = gauge(", name: '{{ 1 }} {{ user }}', min: '{{ 20 }}', max: '{% if 1 %}60{% endif %}'", sensor("40"))
        assertEquals("no name until it's there", "", c.nameView.text.toString())
        assertEquals("0 to 100 until they're there", 0.4f, c.dial.shownArc.end, 0.01f)
        assertEquals("the name's asks for the user", 3, templates.size)
        fun answer(part: String, value: String) { templates.entries.first { part in it.key }.value(value); ShadowLooper.idleMainLooper() }
        answer("{{ 1 }}", "Cellar")
        answer("{{ 20 }}", "20")
        answer("60", "60")
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
        assertEquals("Cellar", c.nameView.text.toString())
        assertEquals(20.0 to 60.0, c.minVal to c.maxVal)
        assertEquals(0.5f, c.dial.shownArc.end, 0.01f)
        answer("60", "soon")
        assertEquals("not a number: 100", 100.0, c.maxVal, 0.0)
        val t = gauge(", max: '{{ 600 }}'", timer("paused", "remaining" to "0:01:00"))
        assertEquals("a timer's too, not its duration", 0.6f, t.dial.shownArc.end, 0.01f)
    }

    /** `hasHold: hasAction(hold_action)`: only a card that sets one has a long press. */
    @Test
    fun aHoldNeedsAnActionOfItsOwn() {
        assertFalse(gauge("", sensor("40")).isLongClickable)
        assertTrue(gauge(", hold_action: {action: 'more-info'}", sensor("40")).isLongClickable)
        gauge("", sensor("40")).performClick()
        assertEquals("a tap opens it", listOf("sensor.a"), opened)
    }

    /** `tap_action: { action: none }` without hold or double-tap leaves the gauge non-clickable. */
    @Test
    fun aTapActionNoneLeavesTheGaugeInert() {
        val inert = gauge(", tap_action: {action: 'none'}", sensor("40"))
        assertFalse(inert.isClickable)
        assertFalse(inert.isLongClickable)
        inert.performClick()
        assertTrue(opened.isEmpty())
        val holdOnly = gauge(", tap_action: {action: 'none'}, hold_action: {action: 'more-info'}", sensor("40"))
        assertFalse(holdOnly.isClickable)
        assertTrue(holdOnly.isLongClickable)
        val doubleTapOnly = gauge(", tap_action: {action: 'none'}, double_tap_action: {action: 'more-info'}", sensor("40"))
        assertTrue(doubleTapOnly.isClickable)
        assertFalse(doubleTapOnly.isLongClickable)
    }

    /** Equal `min` and `max` (or a zero-duration timer) never produce NaN in the arc or poison later sweeps. */
    @Test
    fun equalMinAndMaxProduceFiniteArcs() {
        val zero = McgDialView.Arc.of(0.0, 0.0, 0.0, false)
        assertFalse(zero.start.isNaN())
        assertFalse(zero.end.isNaN())
        assertFalse(zero.visible)
        val above = McgDialView.Arc.of(60.0, 50.0, 50.0, false)
        assertEquals(0f, above.start, 0.001f)
        assertEquals(1f, above.end, 0.001f)
        assertTrue(above.visible)
        val fromZero = McgDialView.Arc.of(50.0, 50.0, 50.0, true)
        assertFalse(fromZero.start.isNaN())
        assertFalse(fromZero.end.isNaN())
        val c = gauge("", timer("idle", "duration" to "0:00:00"))
        assertFalse(c.dial.shownArc.start.isNaN())
        assertFalse(c.dial.shownArc.end.isNaN())
        store.putLocal(timer("active", "duration" to "0:10:00", "finishes_at" to "2026-11-12T16:13:00+00:00"))
        ShadowLooper.idleMainLooper()
        assertFalse(c.dial.shownArc.start.isNaN())
        assertFalse(c.dial.shownArc.end.isNaN())
        assertEquals(0.5f, c.dial.shownArc.end, 0.01f)
    }

    /** The card shows an icon HA has in its icon data or one that's set, not the frontend's own for a domain without. */
    @Test
    fun aTimerACounterAndTheInputsHaveNoIconOfTheirOwn() {
        fun colored(config: String, s: EntityState): Boolean {
            val d = gauge(", show_state: false$config", s).dial
            val b = Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ARGB_8888)
            d.draw(Canvas(b))
            // An icon alone is in the middle of the ring.
            return (-40..40 step 2).any { x -> (-40..40 step 2).any { y -> b.getPixel(d.width / 2 + x, d.height / 2 + y) ushr 24 != 0 } }
        }
        for (id in listOf("timer.tea", "counter.a", "input_number.a", "input_button.a")) {
            val s = EntityState(id, if ("button" in id) "2026-11-12T10:00:00+00:00" else if ("timer" in id) "idle" else "4", emptyMap())
            assertFalse(id, colored("", s))
            assertTrue("$id, one that's set", colored(", icon: 'mdi:heart'", s))
            assertTrue("$id, its own", colored("", s.copy(attributes = mapOf("icon" to "mdi:heart"))))
        }
        assertTrue(colored("", sensor("4")))
    }

    /** `overflow="visible"`: as low as its card lets it, a half ring's ends still are round. */
    @Test
    fun aHalfRingsRoundEndsReachBelowItsBox() {
        val c = gauge(", gauge_type: 'half', show_header: false", sensor("40"))
        c.layoutParams = FrameLayout.LayoutParams(500, 200)
        ShadowLooper.idleMainLooper()
        val b = Bitmap.createBitmap(500, 200, Bitmap.Config.ARGB_8888)
        (c.parent as View).draw(Canvas(b))
        val dial = c.dial
        val bottom = generateSequence(dial as View) { it.parent as? View }.takeWhile { it !== c }.sumOf { it.top } + dial.height
        val left = 250 - Math.round(47 * dial.height / 50f)
        assertEquals("200 less the border, the padding and the room around a half ring", 138, dial.height)
        assertTrue("the ring's end is there", b.getPixel(left, bottom - 4) != b.getPixel(250, bottom - 4))
        assertTrue("and goes on below", b.getPixel(left, bottom + 4) != b.getPixel(250, bottom + 4))
    }

    @Test
    fun theHalfAndFullRingsFitTheirBox() {
        fun box(c: ModernCircularGaugeCardView) = with(c.dial.layoutParams as FrameLayout.LayoutParams) { topMargin to bottomMargin }
        val dp = activity.resources.displayMetrics.density
        fun css(a: Int, b: Int) = Math.round(a * dp) to Math.round(b * dp)
        assertEquals(css(0, 0), box(gauge("", sensor("40"))))
        assertEquals(css(16, 24), box(gauge(", gauge_type: 'half'", sensor("40"))))
        assertEquals(css(20, 20), box(gauge(", gauge_type: 'full'", sensor("40"))))
        val bare = gauge(", gauge_type: 'full', show_header: false", sensor("40"))
        assertEquals(css(0, 0), box(bare))
        store.putLocal(sensor("unavailable"))
        ShadowLooper.idleMainLooper()
        assertEquals("a warning has its header", css(20, 20), box(bare))
        // Half as tall as wide where nothing fixes its height.
        val half = gauge(", gauge_type: 'half'", sensor("40")).dial
        half.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertEquals(100, half.measuredHeight)
        fun arc(type: String, v: Double) = McgDialView.Arc.of(v, 0.0, 100.0, false, McgDialView.Shape.of(type, false)).end
        for (t in listOf("standard", "half", "full")) assertEquals(t, 1f, arc(t, 100.0), 0.005f)
        fun least(type: String) = HaGridSize.minimums(LovelaceParser.parseCard(JSONObject("{type: 'custom:modern-circular-gauge', entity: 'sensor.a', gauge_type: '$type'}")))?.rows
        assertEquals(listOf(3, 2, 3), listOf("standard", "half", "full").map(::least))
    }
}
