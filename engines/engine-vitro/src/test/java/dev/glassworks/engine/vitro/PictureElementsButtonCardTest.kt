/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/**
 * A `custom:button-card` as a `picture-elements` element (#5565): Home Assistant makes the card itself
 * (`_customCreate`, frontend 20261125.7) and gives it the element's `style` and `.element`'s place. At mdpi a dp is a CSS px.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h600dp-land-mdpi")
class PictureElementsButtonCardTest {
    @get:Rule val pictures = PictureLoads()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()

    private fun put(id: String, state: String) {
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to "Lamp")))
        idleMainLooper()
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun shown(v: View): Boolean = v.visibility == View.VISIBLE && (v.parent as? View)?.let(::shown) != false

    private fun box(root: View, v: View): Rect {
        var x = 0
        var y = 0
        var cur: View? = v
        while (cur != null && cur !== root) { x += cur.left; y += cur.top; cur = cur.parent as? View }
        return Rect(x, y, x + v.width, y + v.height)
    }

    private fun settle(host: View) {
        idleMainLooper()
        host.measure(MeasureSpec.makeMeasureSpec(402, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        host.layout(0, 0, host.measuredWidth, host.measuredHeight)
    }

    /** A picture 400 × 200 px with [elements] on it. */
    private fun floor(elements: String): ViewGroup {
        val ctx = testContext(activity, store, session = testSession(store, callService = { d, s, data, target -> calls += "$d.$s ${data?.opt("entity_id") ?: target?.opt("entity_id")}" }))
        val card = PictureElementsCardView(ctx, LovelaceParser.parseCard(
            JSONObject("""{"type":"picture-elements","camera_image":"camera.floor_plan","aspect_ratio":"2:1","elements":[$elements]}"""),
        ))
        val host = FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(402, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        activity.setContentView(host)
        settle(host)
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        assertEquals(400 to 200, floor.width to floor.height)
        return floor
    }

    private fun button(style: String, options: String = "") =
        """{"type":"custom:button-card","entity":"light.a","show_icon":false,"styles":{"card":[{"height":"40px"}]}$options,"style":{$style}}"""

    private fun buttons(floor: ViewGroup) = all(floor).filterIsInstance<CustomButtonCardView>()

    /** The card's own box (`ha-card`) in the picture. */
    private fun face(floor: ViewGroup, b: CustomButtonCardView) = box(floor, all(b).first { it is CardSurface })

    private fun tap(floor: ViewGroup, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(t, t, action, x, y, 0).also { floor.dispatchTouchEvent(it); it.recycle() }
        }
        idleMainLooper()
        idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
    }

    @Test fun theButtonHasTheWidthItsStyleSetsAndIsCenteredOnItsPlace() {
        put("light.a", "on")
        val floor = floor(button(""""left":"50%","top":"50%","width":"20%"""") + "," + button(""""left":"10%","right":"60%","top":"10px","transform":"none""""))
        val (centered, stretched) = buttons(floor)
        assertEquals(Rect(160, 80, 240, 120), face(floor, centered))
        assertEquals(Rect(40, 10, 160, 50), face(floor, stretched))
        assertEquals("Lamp", all(centered).filterIsInstance<TextView>().first { shown(it) && it.text.isNotEmpty() }.text.toString())
    }

    @Test fun aSetHeightIsTheHostsAndTheCardStaysAtItsTop() {
        put("light.a", "on")
        val floor = floor(
            button(""""left":"0","top":"0","width":"100px","height":"90px","transform":"none"""") + "," +
                button(""""left":"200px","top":"0","width":"100px","height":"90px","transform":"none"""").replace("\"40px\"", "\"100%\""),
        )
        val (own, filled) = buttons(floor)
        assertEquals(90, box(floor, own).height())
        assertEquals(Rect(0, 0, 100, 40), face(floor, own))
        assertEquals("a height of 100% is the host's", Rect(200, 0, 300, 90), face(floor, filled))
    }

    @Test fun itsConditionsAndItsOwnHiddenBothCount() {
        put("light.a", "on")
        put("switch.b", "off")
        fun conditional(b: String) = """{"type":"conditional","conditions":[{"entity":"switch.b","state":"on"}],"elements":[$b]}"""
        val style = """"left":"50%","top":"50%","width":"20%""""
        val floor = floor(conditional(button(style)) + "," + conditional(button(style, ""","hidden":true""")))
        val (plain, hidden) = buttons(floor)
        assertFalse(shown(plain))
        assertFalse(shown(hidden))
        put("switch.b", "on")
        assertTrue(shown(plain))
        assertFalse("hidden stays hidden", shown(hidden))
        put("light.a", "off")
        put("switch.b", "off")
        assertFalse("a state of its own doesn't bring it back", shown(plain))
    }

    @Test fun aPressOnItIsItsOwnAndBesideItTheNearestIcons() {
        put("light.a", "on")
        put("light.icon", "on")
        val icon = """{"type":"state-icon","entity":"light.icon","tap_action":{"action":"toggle"},"style":{"left":"50%","top":"50%"}}"""
        val floor = floor(icon + "," + button(""""left":"50%","top":"50%","width":"20%"""", ""","tap_action":{"action":"toggle"}"""))
        tap(floor, 200f, 100f)
        assertEquals("the button lies over the icon", listOf("light.a"), calls.map { it.substringAfterLast(' ') })
        calls.clear()
        // 2 px under both, 22 from the icon's middle: Home Assistant gives an icon the presses within 24.
        tap(floor, 200f, 122f)
        assertEquals(listOf("light.icon"), calls.map { it.substringAfterLast(' ') })
    }

    @Test fun aButtonWithoutAnActionTakesThePressAndDoesNothing() {
        put("light.a", "on")
        put("light.icon", "on")
        val icon = """{"type":"state-icon","entity":"light.icon","tap_action":{"action":"toggle"},"style":{"left":"50%","top":"50%"}}"""
        val floor = floor(icon + "," + button(""""left":"50%","top":"50%","width":"20%"""", ""","tap_action":{"action":"none"}"""))
        tap(floor, 200f, 100f)
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun itFollowsItsEntity() {
        put("light.a", "on")
        val floor = floor(button(""""left":"50%","top":"50%","width":"40%"""", ""","show_state":true"""))
        fun words() = all(buttons(floor).single()).filterIsInstance<TextView>().filter { shown(it) }.map { it.text.toString() }
        val before = words()
        put("light.a", "off")
        assertTrue("$before, then ${words()}", before != words())
    }
}
