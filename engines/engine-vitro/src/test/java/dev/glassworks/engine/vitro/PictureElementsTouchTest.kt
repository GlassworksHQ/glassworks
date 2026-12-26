/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HitTarget
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.cards.pickNearestTarget
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.util.concurrent.TimeUnit

/** Which picture element a touch belongs to (#3664), as hui-picture-elements-card routes it, and the state label's texts (#3658, #3660). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // a label is touched on its text, which has no size in the legacy mode
@Config(sdk = [34], application = Application::class)
class PictureElementsTouchTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp get() = activity.resources.displayMetrics.density
    private val store = EntityStore()
    private val opened = mutableListOf<String>()
    private val calls = mutableListOf<String>()

    @Before
    fun setUp() {
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A", "brightness" to 166)))
        store.putLocal(EntityState("light.b", "off", mapOf("friendly_name" to "B")))
        store.putLocal(EntityState("sensor.t", "21", mapOf("unit_of_measurement" to "°C", "list" to listOf("x", 2), "low" to true, "none" to null, "n" to 21.0)))
        store.markSnapshot(emptySet())
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun card(elements: String): PictureElementsCardView {
        val ctx = testContext(activity, store, session = testSession(store, openMoreInfo = { opened += it },
            callService = { d, s, _, _ -> calls += "$d.$s" }))
        val card = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "image": "/x.png", "elements": [$elements]}""")))
        activity.setContentView(card)
        idleMainLooper()
        return card
    }

    private fun floor(card: View) = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup

    /** A finger down at one place and up at another (CSS px of the floorplan), [holdMs] later; what opened. */
    private fun touch(card: View, x: Float, y: Float, toX: Float = x, toY: Float = y, holdMs: Long = 40, after: Long = 400): List<String> {
        opened.clear()
        val floor = floor(card)
        val at = IntArray(2).also { floor.getLocationInWindow(it) }
        val t = SystemClock.uptimeMillis()
        fun send(action: Int, px: Float, py: Float) {
            val e = MotionEvent.obtain(t, SystemClock.uptimeMillis(), action, at[0] + px * dp, at[1] + py * dp, 0)
            card.rootView.dispatchTouchEvent(e)
            e.recycle()
        }
        send(MotionEvent.ACTION_DOWN, x, y)
        idleMainLooper(holdMs, TimeUnit.MILLISECONDS)
        if (toX != x || toY != y) send(MotionEvent.ACTION_MOVE, toX, toY)
        send(MotionEvent.ACTION_UP, toX, toY)
        idleMainLooper(after, TimeUnit.MILLISECONDS)
        return opened.toList()
    }

    private val twoIcons = """{"type": "state-icon", "entity": "light.a", "style": {"left": "100px", "top": "60px"}},
        {"type": "state-icon", "entity": "light.b", "style": {"left": "150px", "top": "60px"}}"""

    @Test
    fun theOrderIsLabelTextIconBoxNearestIconNearestLabel() {
        fun icon(name: String, x: Float, y: Float, half: Float = 20f) = HitTarget(name, true, RectF(x - half, y - half, x + half, y + half))
        fun label(name: String, left: Float, right: Float, y: Float) = HitTarget(name, false, RectF(left, y - 8f, right, y + 8f))
        fun pick(x: Float, y: Float, vararg t: HitTarget<String>) = pickNearestTarget(t.toList(), x, y, 24f)?.element
        val a = icon("a", 100f, 100f)
        assertEquals("a label's own text over an icon's box", "text", pick(100f, 112f, a, label("text", 80f, 120f, 118f)))
        assertEquals("an icon's corner, past 24 px of its middle", "a", pick(119f, 119f, a))
        assertEquals("a", pick(100f, 123f, a))
        assertEquals("24 px away is out of reach", null, pick(100f, 124f, a))
        assertEquals("an icon in reach before a nearer label", "small", pick(100f, 100f, icon("small", 120f, 100f, 5f), label("text", 60f, 98f, 100f)))
        assertEquals("a label in reach", "text", pick(130f, 100f, label("text", 60f, 110f, 100f)))
        assertEquals("the nearer of two", "b", pick(127f, 100f, icon("a", 100f, 100f, 5f), icon("b", 150f, 100f, 5f)))
        assertEquals("the first of two as near", "a", pick(110f, 100f, icon("a", 100f, 100f, 5f), icon("b", 120f, 100f, 5f)))
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun aPercentageOnAHalfPixelRoundsAsGeckoDoes() {
        // HA's own render of picture-elements-state-label, 498 CSS px wide: the floorplan is 745 px.
        val card = card(listOf("70%", "30%", "50%").joinToString(",") {
            """{"type": "state-label", "entity": "light.missing", "style": {"left": "$it", "top": "$it"}}"""
        })
        val floor = floor(card)
        floor.measure(View.MeasureSpec.makeMeasureSpec(745, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(745, View.MeasureSpec.EXACTLY))
        floor.layout(0, 0, 745, 745)
        val icons = (0 until floor.childCount).map { floor.getChildAt(it) }.filter { it.width == 36 }
        assertEquals(listOf(503 to 503, 206 to 206, 355 to 355), icons.map { it.left to it.top })
    }

    @Test
    fun aTapBetweenTwoIconsGoesToTheNearer() {
        val card = card(twoIcons)
        assertEquals(listOf("light.a"), touch(card, 122f, 60f))
        assertEquals(listOf("light.b"), touch(card, 128f, 60f))
        assertEquals("above both, out of their boxes", listOf("light.a"), touch(card, 100f, 37f))
        assertEquals("the picture", emptyList<String>(), touch(card, 100f, 120f))
    }

    /** `getHitInfo` never reads `pointer-events`: a label without them still gets a tap or hold that no element takes. */
    @Test
    fun pointerEventsNoneOnlyLetsTheTouchThrough() {
        fun label(entity: String, x: Int, more: String = "") = """{"type": "state-label", "entity": "$entity", "prefix": "A longer text ", "style": {"left": "${x}px", "top": "60px"$more}}"""
        val none = """, "pointer-events": "none""""
        // Two labels over each other: the later one is on top, and the nearer text wins whichever has none.
        for ((a, b) in listOf("" to "", none to "", "" to none, none to none)) {
            val card = card(label("light.a", 100, a) + "," + label("light.b", 130, b))
            assertEquals("$a / $b", listOf("light.a"), touch(card, 60f, 60f))
            assertEquals("hold $a / $b", listOf("light.a"), touch(card, 60f, 60f, holdMs = 600))
            assertEquals("$a / $b", listOf("light.b"), touch(card, 170f, 60f))
        }
        // Over a picture with an action, the touch is the picture's.
        val picture = """{"type": "image", "entity": "light.b", "image": "/y.png", "style": {"left": "100px", "top": "60px", "width": "120px", "height": "60px"}}"""
        assertEquals("the label's own", listOf("light.a"), touch(card(picture + "," + label("light.a", 100)), 100f, 60f))
        assertEquals("through it", listOf("light.b"), touch(card(picture + "," + label("light.a", 100, none)), 100f, 60f))
        assertEquals("through the picture", listOf("light.a"), touch(card(label("light.a", 100) + "," + picture.replace("60px\"}}", "60px\", \"pointer-events\": \"none\"}}")), 100f, 60f))
    }

    @Test
    fun aTouchIsTheTopLayersAndALabelsPlaceInTheConfigDecidesATie() {
        fun picture(entity: String, z: String) = """{"type": "image", "entity": "$entity", "image": "/y.png", "style": {"left": "100px", "top": "60px", "width": "80px", "height": "40px"$z}}"""
        assertEquals("the later of two", listOf("light.b"), touch(card(picture("light.a", "") + "," + picture("light.b", "")), 100f, 60f))
        assertEquals("equal layers", listOf("light.b"), touch(card(picture("light.a", ", \"z-index\": 1") + "," + picture("light.b", ", \"z-index\": \"1\"")), 100f, 60f))
        assertEquals("the higher layer", listOf("light.a"), touch(card(picture("light.a", ", \"z-index\": 1") + "," + picture("light.b", "")), 100f, 60f))
        fun icon(entity: String, z: Int) = """{"type": "state-icon", "entity": "$entity", "style": {"left": "100px", "top": "60px", "z-index": $z}}"""
        assertEquals("two as near: the first in the config", listOf("light.a"), touch(card(icon("light.a", 2) + "," + icon("light.b", 1)), 100f, 60f))
        assertEquals(listOf("light.a"), touch(card(icon("light.a", 1) + "," + icon("light.b", 2)), 100f, 60f))
    }

    @Test
    fun aHoldBesideAnIconIsItsHold() {
        val card = card("""{"type": "state-icon", "entity": "light.a", "tap_action": {"action": "none"}, "style": {"left": "100px", "top": "60px"}}""")
        assertEquals(emptyList<String>(), touch(card, 100f, 82f))
        assertEquals(listOf("light.a"), touch(card, 100f, 82f, holdMs = 600))
    }

    /** hui-icon-element (the same file in 2026.10, 2026.11 and 2026.12) has its `entity` for the actions, and `more-info` for a tap and a hold. */
    @Test
    fun anIconsEntityIsWhatItsActionsAreFor() {
        fun icon(more: String, type: String = "icon") = card("""{"type": "$type", "icon": "mdi:lamp", "entity": "light.a", "style": {"left": "100px", "top": "60px"}$more}""")
        assertEquals("a tap", listOf("light.a"), touch(icon(""), 100f, 60f))
        assertEquals("a hold", listOf("light.a"), touch(icon(""), 100f, 60f, holdMs = 600))
        val none = icon(""", "tap_action": {"action": "none"}, "hold_action": {"action": "none"}""")
        assertEquals("neither", emptyList<String>(), touch(none, 100f, 60f) + touch(none, 100f, 60f, holdMs = 600))
        // The same service as a state icon's, which was native before.
        fun called(type: String, action: String, taps: Int = 1, holdMs: Long = 40): List<String> {
            // A toggle asks for the other state, and shows it at once.
            store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
            val card = icon(""", "$action": {"action": "toggle"}""", type)
            calls.clear()
            repeat(taps) { touch(card, 100f, 60f, holdMs = holdMs, after = if (it < taps - 1) 40 else 400) }
            return calls.toList()
        }
        for ((action, taps, holdMs) in listOf(Triple("tap_action", 1, 40L), Triple("hold_action", 1, 600L), Triple("double_tap_action", 2, 40L))) {
            val calls = called("icon", action, taps, holdMs)
            assertEquals("$action: one call", 1, calls.size)
            assertEquals(action, called("state-icon", action, taps, holdMs), calls)
        }
        assertEquals("one that doesn't exist is no warning, and still opens", listOf("light.gone"),
            touch(card("""{"type": "icon", "icon": "mdi:lamp", "entity": "light.gone", "style": {"left": "100px", "top": "60px"}}"""), 100f, 60f))
    }

    @Test
    fun aFingerLiftedOverAnotherElementOrAfterADragRunsNothing() {
        val card = card(twoIcons)
        assertEquals("a small move over the middle", emptyList<String>(), touch(card, 122f, 60f, 129f, 60f))
        assertEquals("a drag that ends on the same icon", emptyList<String>(), touch(card, 100f, 60f, 100f, 78f))
        assertEquals("a small move on one icon", listOf("light.a"), touch(card, 100f, 60f, 105f, 60f))
    }

    @Test
    fun aPressOnThePictureIsLeftToThePageThatScrolls() {
        val card = card(twoIcons)
        val floor = floor(card)
        fun taken(y: Float): Boolean {
            val t = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 100f * dp, y * dp, 0)
            val cancel = MotionEvent.obtain(t, t, MotionEvent.ACTION_CANCEL, 100f * dp, y * dp, 0)
            return floor.dispatchTouchEvent(down).also { floor.dispatchTouchEvent(cancel); down.recycle(); cancel.recycle() }
        }
        assertFalse(taken(120f))
        assertTrue(taken(60f))
    }

    @Test
    fun anElementWithNoActionsOrAWarningIsPassedOver() {
        val card = card("""
            {"type": "state-icon", "entity": "light.a", "style": {"left": "100px", "top": "60px"}},
            {"type": "state-icon", "entity": "light.b", "tap_action": {"action": "none"}, "hold_action": {"action": "none"}, "style": {"left": "112px", "top": "60px"}},
            {"type": "state-icon", "entity": "light.gone", "style": {"left": "112px", "top": "60px"}}""")
        assertEquals(listOf("light.a"), touch(card, 116f, 60f))
    }

    @Test
    fun aLabelIsTouchedOnItsTextAndBesideItWithNoIconNear() {
        val label = """{"type": "state-label", "entity": "sensor.t", "style": {"left": "100px", "top": "60px"}}"""
        assertEquals(listOf("sensor.t"), touch(card(label), 100f, 60f))
        assertEquals("under it, within 24 px", listOf("sensor.t"), touch(card(label), 100f, 80f))
        assertEquals("an icon in reach comes first", listOf("light.a"), touch(card("""$label,
            {"type": "state-icon", "entity": "light.a", "style": {"left": "100px", "top": "100px"}}"""), 100f, 78f))
    }

    private val lock = """{"type": "state-icon", "entity": "lock.door", "tap_action": {"action": "perform-action", "perform_action": "lock.unlock"},
        "style": {"left": "100px", "top": "60px"}}"""

    private fun glow(left: String) = """{"type": "image", "image": "/glow.png", "tap_action": {"action": "none"}, "hold_action": {"action": "none"},
        "style": {"left": "$left", "top": "60px", "width": "60px", "height": "60px"}}"""

    @Test
    fun anImageWithNoActionHoldsTheTapAndNeverOpensTheLockUnderOrBesideIt() {
        store.putLocal(EntityState("lock.door", "locked", mapOf("friendly_name" to "Door")))
        val over = card("$lock, ${glow("100px")}")
        touch(over, 100f, 60f)
        assertEquals("the image is over the lock", emptyList<String>(), calls)
        // Its left edge at 108 px: the press at 112 is on it, 12 px from the lock's middle.
        val beside = card("$lock, ${glow("138px")}")
        touch(beside, 112f, 60f)
        assertEquals("the image is beside the lock", emptyList<String>(), calls)
        touch(beside, 100f, 60f)
        assertEquals("the lock's own middle still works", listOf("lock.unlock"), calls)
        calls.clear()
        touch(card("${glow("100px")}, $lock"), 100f, 60f)
        assertEquals("a lock over the image too", listOf("lock.unlock"), calls)
    }

    @Test
    fun aPressBesideASizedButtonsPillIsNoNeighboursTap() {
        store.putLocal(EntityState("lock.door", "locked", mapOf("friendly_name" to "Door")))
        val card = card("""$lock,
            {"type": "service-button", "title": "A", "action": "light.turn_off", "style": {"left": "104px", "top": "40px", "width": "200px", "height": "60px", "transform": "none"}}""")
        // The pill is 40 px of the box's 60. The press is on the box under it, 23 px from the lock's middle and off its badge.
        val pill = all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.HaButton>().single()
        assertTrue("the pill ends above the press", pill.height <= 41 * dp)
        touch(card, 106f, 82f)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun aFingerThatDragsAwayAndComesBackDoesNotTap() {
        val card = card("""{"type": "state-icon", "entity": "light.a", "hold_action": {"action": "none"}, "style": {"left": "100px", "top": "60px"}}""")
        val floor = floor(card)
        val at = IntArray(2).also { floor.getLocationInWindow(it) }
        val t = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float) {
            val e = MotionEvent.obtain(t, SystemClock.uptimeMillis(), action, at[0] + x * dp, at[1] + 60f * dp, 0)
            card.rootView.dispatchTouchEvent(e)
            e.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 100f)
        send(MotionEvent.ACTION_MOVE, 112f)
        send(MotionEvent.ACTION_MOVE, 100f)
        send(MotionEvent.ACTION_UP, 100f)
        idleMainLooper(400, TimeUnit.MILLISECONDS)
        assertEquals(emptyList<String>(), opened)
        assertEquals("a tap alone", listOf("light.a"), touch(card, 100f, 60f))
    }

    @Test
    fun aServiceButtonKeepsItsOwnTap() {
        val card = card("""
            {"type": "state-icon", "entity": "light.a", "style": {"left": "100px", "top": "60px"}},
            {"type": "service-button", "title": "Lights off", "action": "light.turn_off", "style": {"left": "100px", "top": "60px"}}""")
        assertEquals(emptyList<String>(), touch(card, 100f, 60f))
        assertEquals(listOf("light.turn_off"), calls)
    }

    private fun label(json: String): Pair<List<String>, Int> {
        val views = all(card("""{"type": "state-label", $json, "style": {"left": "100px", "top": "60px"}}"""))
        val shown = views.filter { it.isShown }
        return shown.filterIsInstance<TextView>().map { it.text.toString() } to shown.filterIsInstance<MdiIconView>().size
    }

    @Test
    fun aStateLabelShowsThePlainStateAndAnAttributeAsItIs() {
        assertEquals(listOf("On") to 0, label(""""entity": "light.a""""))
        assertEquals(listOf("21\u00A0°C") to 0, label(""""entity": "sensor.t""""))
        assertEquals(listOf("[x2]") to 0, label(""""entity": "sensor.t", "attribute": "list", "prefix": "[", "suffix": "]""""))
        assertEquals(listOf("true") to 0, label(""""entity": "sensor.t", "attribute": "low""""))
        assertEquals(listOf("21") to 0, label(""""entity": "sensor.t", "attribute": "n""""))
        assertEquals("an attribute that is null shows nothing", listOf("<>") to 0, label(""""entity": "sensor.t", "attribute": "none", "prefix": "<", "suffix": ">""""))
    }

    @Test
    fun aWarningSaysWhatIsMissingAndTheLabelItsOwnTitleAfter() {
        fun said(card: View) = floor(card).getChildAt(1).contentDescription?.toString()
        assertEquals(HaText.ui("ui.card.common.entity_not_found"), said(card("""{"type": "state-label", "entity": "sensor.gone", "style": {"left": "9%", "top": "9%"}}""")))
        val card = card("""{"type": "state-label", "entity": "sensor.t", "attribute": "missing", "title": "Tank", "style": {"left": "50%", "top": "50%"}}""")
        assertEquals(HaText.ui("ui.panel.lovelace.warning.attribute_not_found", "attribute" to "missing", "entity" to "sensor.t"), said(card))
        store.putLocal(EntityState("sensor.t", "21", mapOf("missing" to "found")))
        idleMainLooper(100, TimeUnit.MILLISECONDS)
        assertEquals("Tank", said(card))
    }

    @Test
    fun aMissingEntityOrAttributeIsHasWarningIconAndTakesNoTap() {
        assertEquals(emptyList<String>() to 1, label(""""entity": "sensor.gone""""))
        assertEquals(emptyList<String>() to 1, label(""""entity": "sensor.t", "attribute": "missing", "prefix": "x""""))
        val card = card("""{"type": "state-label", "entity": "sensor.t", "attribute": "missing", "style": {"left": "100px", "top": "60px"}}""")
        assertEquals(emptyList<String>(), touch(card, 100f, 60f))
        store.putLocal(EntityState("sensor.t", "21", mapOf("missing" to "found")))
        idleMainLooper(100, TimeUnit.MILLISECONDS) // the frame that lays the text out
        assertEquals("back, with its tap", listOf("sensor.t"), touch(card, 100f, 60f))
        assertEquals(listOf("found"), all(card).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() })
    }
}
