/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.cards.GaugeCardView
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * The cards whose HA config has no `hold_action` of its own (frontend 20261125.5, #3639): HA's action handler has no
 * hold timer without one, so a long press is a tap, run on release, and one that moved past the slop runs nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoDefaultHoldTest {
    @get:Rule val pictures = PictureLoads()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val events = ArrayList<String>()
    private val looper get() = shadowOf(Looper.getMainLooper())

    // These tests press the card with its entity on or locked. No picture needs to load.
    private val cards = listOf(
        """"type": "picture-entity", "entity": "light.a", "state_image": {"off": "/local/a.png"}""",
        """"type": "picture-glance", "entity": "light.a", "state_image": {"off": "/local/a.png"}, "entities": []""",
        """"type": "gauge", "entity": "sensor.a"""",
        """"type": "weather-forecast", "entity": "weather.a"""",
        """"type": "entity", "entity": "sensor.a"""",
        """"type": "sensor", "entity": "sensor.a"""",
    )

    @Before
    fun states() {
        store.putLocal(EntityState("light.a", "on", emptyMap()))
        store.putLocal(EntityState("sensor.a", "21", emptyMap()))
        store.putLocal(EntityState("weather.a", "sunny", mapOf("temperature" to 21)))
        // The double-tap window is shared by every view: let the last test's end.
        looper.idleFor(Duration.ofSeconds(1))
    }

    private fun build(ctx: VitroCardContext, json: String): View {
        val card = LovelaceParser.parseCard(JSONObject(json))
        return when (card.type) {
            "gauge" -> GaugeCardView(ctx, card)
            "weather-forecast" -> WeatherCardView(ctx, card)
            "entity", "sensor" -> EntityCardView(ctx, card)
            "entities" -> EntitiesCardView(ctx, card)
            else -> PictureCardView(ctx, card)
        }
    }

    private fun shown(base: String, actions: String = ""): View {
        events.clear()
        val session = testSession(
            store = store,
            openMoreInfo = { events += "more-info $it" },
            navigate = { events += "navigate $it" },
            callService = { domain, service, _, _ -> events += "$domain.$service" },
            showToast = { events += "toast" },
        )
        val v = build(testContext(activity, store, session = session), "{$base$actions}")
        activity.setContentView(v, ViewGroup.LayoutParams(400, 300))
        looper.idle()
        v.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 400, 300)
        return v
    }

    private fun press(v: View, ms: Long, dy: Float = 0f, x: Float = 200f, y: Float = 100f) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, at: Float) = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, at, 0).let { v.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, y)
        looper.idleFor(Duration.ofMillis(ms))
        if (dy != 0f) send(MotionEvent.ACTION_MOVE, y + dy)
        send(MotionEvent.ACTION_UP, y + dy)
        looper.idle()
    }

    private val long = ActionGestures.HOLD_MS + 300
    private val tapGoes = """, "tap_action": {"action": "navigate", "navigation_path": "/a"}"""

    @Test
    fun aLongPressRunsTheTapOnRelease() {
        for (base in cards) {
            press(shown(base, tapGoes), long)
            assertEquals(base, listOf("navigate /a"), events)
        }
    }

    @Test
    fun withTheDefaultTapALongPressOpensMoreInfoOnce() {
        for (base in cards) {
            press(shown(base), long)
            assertEquals(base, 1, events.size)
            assertTrue(base, events.single().startsWith("more-info "))
        }
    }

    @Test
    fun withNoTapALongPressDoesNothing() {
        for (base in cards) {
            press(shown(base, """, "tap_action": {"action": "none"}"""), long)
            assertEquals(base, emptyList<String>(), events)
        }
    }

    @Test
    fun aConfiguredHoldStillRuns() {
        for (base in cards) {
            press(shown(base, """$tapGoes, "hold_action": {"action": "navigate", "navigation_path": "/hold"}"""), long)
            assertEquals(base, listOf("navigate /hold"), events)
        }
    }

    @Test
    fun aFingerThatMovesRunsNothingShortOrLong() {
        for (base in cards) for (ms in listOf(40L, long)) {
            val v = shown(base, tapGoes)
            // Past HA's 10 CSS px, still inside the card, where Android alone would click.
            press(v, ms, dy = 14f * activity.resources.displayMetrics.density)
            assertEquals("$base after $ms ms", emptyList<String>(), events)
            press(v, ms, dy = 6f * activity.resources.displayMetrics.density)
            assertEquals("$base inside the slop after $ms ms", listOf("navigate /a"), events)
        }
    }

    @Test
    fun aLongPressWaitsForASecondTapOnlyWithADoubleTap() {
        for (base in cards) {
            val double = """$tapGoes, "double_tap_action": {"action": "navigate", "navigation_path": "/double"}"""
            press(shown(base, double), long)
            assertEquals("$base waits", emptyList<String>(), events)
            looper.idleFor(Duration.ofMillis(ActionGestures.DOUBLE_TAP_MS + 10))
            assertEquals(base, listOf("navigate /a"), events)
            // `none` is no double tap: nothing waits.
            press(shown(base, """$tapGoes, "double_tap_action": {"action": "none"}"""), long)
            assertEquals(base, listOf("navigate /a"), events)
        }
    }

    @Test
    fun talkBackOffersALongPressOnlyWhereThereIsAHold() {
        fun offers(v: View): Boolean {
            val info = AccessibilityNodeInfo.obtain()
            v.onInitializeAccessibilityNodeInfo(info)
            return AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK in info.actionList
        }
        for (base in cards) {
            assertFalse(base, offers(shown(base, tapGoes)))
            assertFalse(base, offers(shown(base, """, "hold_action": {"action": "none"}""")))
            assertTrue(base, offers(shown(base, """, "hold_action": {"action": "more-info"}""")))
        }
    }

    @Test
    fun anActionWithNothingInItRunsNothing() {
        // hasAction({}) arms a hold, and handleAction has no case for it; an empty tap_action replaces the default too.
        for (base in cards) {
            press(shown(base, """$tapGoes, "hold_action": {}"""), long)
            assertEquals("$base hold", emptyList<String>(), events)
            press(shown(base, """, "tap_action": {}"""), 40)
            assertEquals("$base tap", emptyList<String>(), events)
        }
    }

    // ---- the entities card's rows (hui-generic-entity-row)

    private val rowKinds = listOf(
        """"entity": "sensor.a"""",
        """"entity": "sensor.a", "secondary_info": "last-changed"""",
        """"entity": "cover.a"""",
    )

    /**
     * Row [n] with [actions], on screen (a row taken off it gets no click): one drawn as a single view, one with a line
     * under its name, or one with a control.
     */
    private fun row(n: Int, actions: String): View {
        store.putLocal(EntityState("cover.a", "open", mapOf("supported_features" to 3)))
        val card = shown(""""type": "entities", "entities": [{${rowKinds[n]}$actions}]""")
        return all(card).first { it !== card && it.isClickable }.also { assertTrue("row $n is on screen", it.isAttachedToWindow) }
    }

    private fun pressRow(row: View, ms: Long, dy: Float = 0f) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, y: Float) = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 60f, y, 0).let { row.onTouch(it) }
        send(MotionEvent.ACTION_DOWN, 10f)
        looper.idleFor(Duration.ofMillis(ms))
        if (dy != 0f) send(MotionEvent.ACTION_MOVE, 10f + dy)
        send(MotionEvent.ACTION_UP, 10f + dy)
        looper.idle()
    }

    /** The row's own touch, past any control in it. */
    private fun View.onTouch(ev: MotionEvent) {
        val handler = ActionGestures.find(this)
        if (handler?.onTouch(this, ev) != true) onTouchEvent(ev)
        ev.recycle()
    }

    @Test
    fun aRowsLongPressIsItsTap() {
        for (n in 0..2) {
            pressRow(row(n, tapGoes), long)
            assertEquals("row $n", listOf("navigate /a"), events)
            pressRow(row(n, """, "tap_action": {"action": "none"}"""), long)
            assertEquals("row $n, no tap", emptyList<String>(), events)
            pressRow(row(n, """$tapGoes, "hold_action": {"action": "navigate", "navigation_path": "/hold"}"""), long)
            assertEquals("row $n, its own hold", listOf("navigate /hold"), events)
            pressRow(row(n, """$tapGoes, "hold_action": {}"""), long)
            assertEquals("row $n, an empty hold", emptyList<String>(), events)
        }
    }

    @Test
    fun aRowsFingerThatMovesToScrollRunsNothing() {
        val dp = activity.resources.displayMetrics.density
        for (n in 0..2) for (ms in listOf(40L, long)) {
            pressRow(row(n, tapGoes), ms, dy = 14f * dp)
            assertEquals("row $n after $ms ms", emptyList<String>(), events)
            pressRow(row(n, tapGoes), ms, dy = 6f * dp)
            assertEquals("row $n inside the slop after $ms ms", listOf("navigate /a"), events)
        }
    }

    @Test
    fun aRowOffersTalkBackALongPressOnlyWithAHold() {
        for (n in 0..2) {
            assertFalse("row $n", row(n, tapGoes).isLongClickable)
            assertTrue("row $n", row(n, """, "hold_action": {"action": "more-info"}""").isLongClickable)
        }
    }

    // ---- what a hold reaches now that it is a tap

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test
    fun aGaugeBackFromUnavailableHoldsOnlyWhatItHeld() {
        for ((hold, held) in listOf("" to false, """, "hold_action": {"action": "navigate", "navigation_path": "/hold"}""" to true)) {
            store.putLocal(EntityState("sensor.a", "21", emptyMap()))
            val v = shown(""""type": "gauge", "entity": "sensor.a"""", tapGoes + hold)
            store.putLocal(EntityState("sensor.a", "unavailable", emptyMap()))
            looper.idle()
            assertFalse("no action on the warning", v.isLongClickable || v.isClickable)
            store.putLocal(EntityState("sensor.a", "22", emptyMap()))
            looper.idle()
            assertTrue(v.isClickable)
            assertEquals("back, with its own hold: $held", held, v.isLongClickable)
        }
    }

    @Test
    fun aPictureGlancesBarTakesItsTouches() {
        // `.box` lies beside the image that has the actions, not in it.
        store.putLocal(EntityState("lock.front", "locked", emptyMap()))
        val glance = """"type": "picture-glance", "title": "Front", "entity": "lock.front", "state_image": {"off": "/local/a.png"}, "entities": []"""
        for (ms in listOf(40L, long)) {
            press(shown(glance, """, "tap_action": {"action": "toggle"}"""), ms, x = 30f, y = 285f)
            assertEquals("the title after $ms ms", emptyList<String>(), events)
            press(shown(glance, tapGoes), ms)
            assertEquals("the picture after $ms ms", listOf("navigate /a"), events)
        }
        val card = shown(glance)
        assertEquals("TalkBack still names the card by its title", "Front", card.contentDescription)
        val bar = all(card).first { it is android.widget.TextView && it.text.toString() == "Front" }.parent as View
        assertTrue(bar.isClickable)
        assertFalse("nothing to focus", bar.isFocusable)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, bar.importantForAccessibility)
    }

    @Test
    fun aDisabledControlKeepsTheTouchFromItsRow() {
        // hui-generic-entity-row stops the touch over the whole slot of a control, disabled or not.
        val rows = listOf(
            EntityState("script.a", "on", mapOf("mode" to "parallel", "max" to 1, "current" to 1)),
            EntityState("lock.a", "unavailable", emptyMap()),
            EntityState("button.a", "unavailable", emptyMap()),
            EntityState("input_select.a", "unavailable", emptyMap()),
            EntityState("input_number.a", "unavailable", mapOf("mode" to "slider", "min" to 0, "max" to 10, "step" to 1)),
            EntityState("input_text.a", "unavailable", emptyMap()),
        )
        for (s in rows) for (ms in listOf(40L, long)) {
            store.putLocal(s)
            val card = shown(""""type": "entities", "entities": [{"entity": "${s.entityId}"$tapGoes}]""")
            val off = all(card).last { !it.isEnabled && it.isShown && it.width > 0 }
            val at = android.graphics.Rect(0, 0, off.width, off.height).also { (card as ViewGroup).offsetDescendantRectToMyCoords(off, it) }
            press(card, ms, x = at.exactCenterX(), y = at.exactCenterY())
            assertEquals("${s.entityId} after $ms ms", emptyList<String>(), events)
        }
    }

    @Test
    fun aToggleActsOnTheCardsEntityAlone() {
        // handleAction: camera_image and image_entity stand in for more-info only.
        store.putLocal(EntityState("camera.a", "idle", emptyMap()))
        store.putLocal(EntityState("image.a", "2026-12-22T00:00:00+00:00", emptyMap()))
        val bare = listOf(
            """"type": "picture-glance", "camera_image": "camera.a", "entities": []""" to "camera.a",
            """"type": "picture", "image_entity": "image.a", "image": "/local/a.png"""" to "image.a",
        )
        for ((card, id) in bare) {
            press(shown(card, """, "tap_action": {"action": "toggle"}"""), 40)
            assertEquals(card, listOf("toast"), events)
            press(shown(card, """, "hold_action": {"action": "toggle"}"""), long)
            assertEquals("$card, held", listOf("toast"), events)
            press(shown(card), 40)
            assertEquals("$card, its default", listOf("more-info $id"), events)
        }
        press(shown(""""type": "picture-glance", "entity": "light.a", "camera_image": "camera.a", "entities": []""", """, "tap_action": {"action": "toggle"}"""), 40)
        assertEquals("its entity", 1, events.count { it.startsWith("light.") })
    }
}
