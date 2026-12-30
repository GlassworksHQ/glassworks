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
import org.junit.Rule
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
    @get:Rule val pictures = PictureLoads(awaitPictures = true)

    private val dot = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFBQIAX8jx0gAAAABJRU5ErkJggg=="

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp get() = activity.resources.displayMetrics.density
    private val store = EntityStore()
    private val opened = mutableListOf<String>()
    private val calls = mutableListOf<String>()

    /** The entity each of [calls] is for. */
    private val entities = mutableListOf<String>()

    @Before
    fun setUp() {
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A", "brightness" to 166)))
        store.putLocal(EntityState("light.b", "off", mapOf("friendly_name" to "B")))
        store.putLocal(EntityState("sensor.t", "21", mapOf("unit_of_measurement" to "°C", "list" to listOf("x", 2), "low" to true, "none" to null, "n" to 21.0)))
        store.markSnapshot(emptySet())
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun card(elements: String, extra: String = "", rtl: Boolean = false): PictureElementsCardView {
        val ctx = testContext(activity, store, session = testSession(store, openMoreInfo = { opened += it },
            callService = { d, s, data, target ->
                calls += "$d.$s"
                entities += (target?.opt("entity_id") ?: data?.opt("entity_id")).toString()
            }))
        val card = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "camera_image": "camera.floor_plan", $extra"elements": [$elements]}""")))
        if (rtl) card.layoutDirection = View.LAYOUT_DIRECTION_RTL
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
        val picture = """{"type": "image", "entity": "light.b", "image": "$dot", "style": {"left": "100px", "top": "60px", "width": "120px", "height": "60px"}}"""
        assertEquals("the label's own", listOf("light.a"), touch(card(picture + "," + label("light.a", 100)), 100f, 60f))
        assertEquals("through it", listOf("light.b"), touch(card(picture + "," + label("light.a", 100, none)), 100f, 60f))
        assertEquals("through the picture", listOf("light.a"), touch(card(label("light.a", 100) + "," + picture.replace("60px\"}}", "60px\", \"pointer-events\": \"none\"}}")), 100f, 60f))
    }

    @Test
    fun aTouchIsTheTopLayersAndALabelsPlaceInTheConfigDecidesATie() {
        fun picture(entity: String, z: String) = """{"type": "image", "entity": "$entity", "image": "$dot", "style": {"left": "100px", "top": "60px", "width": "80px", "height": "40px"$z}}"""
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

    /** The actions an icon's config names are for its entity, as a state icon's are; `none` takes the tap and the hold away. */
    @Test
    fun anIconsEntityIsWhatItsActionsAreFor() {
        fun icon(more: String, type: String = "icon") = card("""{"type": "$type", "icon": "mdi:lamp", "entity": "light.a", "style": {"left": "100px", "top": "60px"}$more}""")
        val none = icon(""", "tap_action": {"action": "none"}, "hold_action": {"action": "none"}""")
        assertEquals("neither", emptyList<String>(), touch(none, 100f, 60f) + touch(none, 100f, 60f, holdMs = 600))
        fun called(type: String, action: String, taps: Int = 1, holdMs: Long = 40): List<String> {
            // A toggle asks for the other state, and shows it at once.
            store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
            val card = icon(""", "$action": {"action": "toggle"}""", type)
            calls.clear()
            entities.clear()
            repeat(taps) { touch(card, 100f, 60f, holdMs = holdMs, after = if (it < taps - 1) 40 else 400) }
            return calls.toList()
        }
        for ((action, taps, holdMs) in listOf(Triple("tap_action", 1, 40L), Triple("hold_action", 1, 600L), Triple("double_tap_action", 2, 40L))) {
            val calls = called("icon", action, taps, holdMs)
            assertEquals("$action: one call", 1, calls.size)
            assertEquals("$action: for its own light", listOf("light.a"), entities)
            assertEquals(action, called("state-icon", action, taps, holdMs), calls)
        }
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

    private fun glow(left: String) = """{"type": "image", "image": "$dot", "tap_action": {"action": "none"}, "hold_action": {"action": "none"},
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

    @Test
    fun elementHangingOverCardTitleTakesTapInUpperHalfLtrAndRtlWithoutTakingHeaderRoom() {
        for (rtl in listOf(false, true)) {
            val tag = if (rtl) "RTL" else "LTR"
            calls.clear()
            // `state-icon` at top: 0% hangs -20..+20 px across the header/floorplan boundary; `service-button` at
            // top: 0% hangs over the header too; `light.b` at top: 22px sits inside the floorplan (top=+2px) yet
            // within NEAREST_HIT_REACH (24px) of y=-1px on the header. Use `right` in RTL to exercise RTL placement.
            val iconPos = if (rtl) """"right": "20px"""" else """"left": "60px""""
            val bLeft = if (rtl) "60px" else "260px"
            val card = card(
                """
                {"type": "state-icon", "entity": "light.a", "style": {$iconPos, "top": "0%"}},
                {"type": "service-button", "title": "Off", "action": "light.turn_off", "style": {"left": "160px", "top": "0%"}},
                {"type": "state-icon", "entity": "light.b", "style": {"left": "$bLeft", "top": "22px"}}
                """,
                extra = """"title": "Floor", """,
                rtl = rtl,
            )
            val floor = floor(card)
            assertTrue("$tag floorplan sits below card title (top=${floor.top})", floor.top > 20 * dp)
            val iconView = floor.getChildAt(1)
            val iconX = (iconView.left + iconView.width / 2f) / dp
            val besideIconX = if (rtl) iconX - 28f else iconX + 28f
            val bX = if (rtl) 60f else 260f
            // 1. Upper half of routed state-icon over the title (y = -10 CSS px in floorplan coords -> inside header).
            assertEquals("$tag upper half of top:0% state-icon", listOf("light.a"), touch(card, iconX, -10f))
            // 2. Upper half of non-routed service-button over the title.
            assertEquals("$tag upper half of top:0% service-button does not open more-info", emptyList<String>(), touch(card, 160f, -10f))
            assertEquals("$tag upper half of top:0% service-button fires action", listOf("light.turn_off"), calls)
            calls.clear()
            // 3. Header beside the hanging icon (8 px past its edge, within 24 px nearest-hit reach):
            // must NOT fire light.a and must NOT consume the touch.
            val at = IntArray(2).also { floor.getLocationInWindow(it) }
            fun headerDownTaken(x: Float, y: Float): Boolean {
                val t = SystemClock.uptimeMillis()
                val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, at[0] + x * dp, at[1] + y * dp, 0)
                val cancel = MotionEvent.obtain(t, t, MotionEvent.ACTION_CANCEL, at[0] + x * dp, at[1] + y * dp, 0)
                return card.rootView.dispatchTouchEvent(down).also { card.rootView.dispatchTouchEvent(cancel); down.recycle(); cancel.recycle() }
            }
            assertEquals("$tag header beside top:0% icon fires nothing", emptyList<String>(), touch(card, besideIconX, -10f))
            assertFalse("$tag header beside top:0% icon does not consume touch", headerDownTaken(besideIconX, -10f))
            // 4. Header above light.b (whose box starts at y=+2px, center at y=+22px -> y=-1px is 23px away, inside
            // 24px reach): must NOT fire light.b or consume header room.
            assertEquals("$tag header above non-hanging icon fires nothing", emptyList<String>(), touch(card, bX, -1f))
            assertFalse("$tag header above non-hanging icon does not consume touch", headerDownTaken(bX, -1f))
            // Sanity: lower half of light.a and light.b inside the floorplan still work normally.
            assertEquals("$tag lower half of top:0% state-icon", listOf("light.a"), touch(card, iconX, 10f))
            assertEquals("$tag light.b inside floorplan", listOf("light.b"), touch(card, bX, 22f))
        }
    }

    @Test
    fun iconElementWithEntityUsesTextColorOpensMoreInfoAndNeverWarnsWhenMissing() {
        store.putLocal(EntityState("switch.fan", "on", mapOf("friendly_name" to "Fan")))
        val card = card(
            """
            {"type": "icon", "icon": "mdi:fan", "entity": "switch.fan", "style": {"left": "80px", "top": "60px"}},
            {"type": "icon", "icon": "mdi:fan", "entity": "switch.missing", "style": {"left": "180px", "top": "60px"}}
            """,
        )
        val icons = all(card).filterIsInstance<MdiIconView>()
        assertEquals(2, icons.size)
        val expectedTextColor = testTheme().primaryTextColor
        assertEquals("icon element keeps primaryTextColor even when entity is on", expectedTextColor, icons[0].tintColor)
        assertEquals("icon element with missing entity keeps primaryTextColor (no warning)", expectedTextColor, icons[1].tintColor)
        assertEquals("tap on icon with entity opens more-info", listOf("switch.fan"), touch(card, 80f, 60f))
        assertEquals("hold on icon with entity opens more-info", listOf("switch.fan"), touch(card, 80f, 60f, holdMs = 600))
        assertEquals("tap on icon with missing entity still dispatches more-info", listOf("switch.missing"), touch(card, 180f, 60f))
    }
}
