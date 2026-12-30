/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
 * HA's picture-elements `icon` element (`hui-icon-element`, frontend 20261125.5): an inline-flex `ha-icon` on the
 * host's one line, which translate(-50%, -50%) centres (#3401 CI: the device run drew picture-elements-conditional's
 * icon 4 device px low).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class PictureElementsIconTest {
    @get:Rule val pictures = PictureLoads()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp get() = activity.resources.displayMetrics.density

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test
    fun anIconElementIsCentredWithTheLineItSitsOn() {
        val ctx = testContext(activity, EntityStore())
        val card = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type": "picture-elements", "camera_image": "camera.floor_plan", "elements": [{"type": "icon", "icon": "mdi:lightbulb-off", "style": {"left": "75%", "top": "40%"}}]}""")))
        activity.setContentView(card)
        idleMainLooper()
        val icon = all(card).filterIsInstance<MdiIconView>().single()
        val box = icon.parent as View
        val floor = box.parent as View
        // The card's 14 px strut on HA's 1.6 line reaches about 6.7 CSS px under the 24 px icon: a 30.7 px box, the
        // icon at its top, so the icon's middle sits about 3.3 px above the element's `top`.
        assertEquals(30.7f, box.height / dp, 1.5f)
        assertEquals(3.3f, (0.4f * floor.height - (box.top + icon.top + icon.height / 2f)) / dp, 1f)
        assertEquals(0.75f * floor.width, box.left + box.width / 2f, 1f)
        // The tap target is that whole box, as HA's hit test takes the host's rect.
        assertTrue(box.isClickable)
    }

    /** Its `entity` changes nothing one sees: not the icon, not its color, whatever the state is and also without the entity. */
    @Test
    fun anEntityLeavesTheIconAsItIs() {
        val store = EntityStore()
        store.markSnapshot(emptySet())
        fun card(more: String) = PictureElementsCardView(testContext(activity, store), LovelaceParser.parseCard(JSONObject(
            """{"type": "picture-elements", "camera_image": "camera.floor_plan", "elements": [{"type": "icon", "icon": "mdi:lamp"$more, "style": {"left": "50%", "top": "50%"}}]}""")))
            .also { activity.setContentView(it); idleMainLooper() }
        fun seen(card: View): Pair<List<Int>, Bitmap> {
            idleMainLooper()
            val icon = all(card).filterIsInstance<MdiIconView>().single()
            val at = listOf(icon.left, icon.top, icon.width, icon.height, (icon.parent as View).left, (icon.parent as View).top)
            return at to Bitmap.createBitmap(icon.width, icon.height, Bitmap.Config.ARGB_8888).also { icon.draw(Canvas(it)) }
        }
        val (place, plain) = seen(card(""))
        assertTrue("there's an icon", (0 until plain.width).any { x -> (0 until plain.height).any { y -> plain.getPixel(x, y) != 0 } })
        val card = card(""", "entity": "light.a"""")
        for (state in listOf(null, "on", "off", "unavailable")) {
            state?.let { store.putLocal(EntityState("light.a", it, mapOf("friendly_name" to "A", "icon" to "mdi:sofa", "rgb_color" to listOf(255, 0, 0)))) }
            val (at, icon) = seen(card)
            assertEquals("$state: in its place", place, at)
            assertTrue("$state: the same picture", icon.sameAs(plain))
        }
    }

    @Test
    @Config(sdk = [23, 34])
    @GraphicsMode(GraphicsMode.Mode.LEGACY)
    fun stateIconKeepsItsStateAndLabelsOnlyItsActiveAccessibilityActions() {
        val store = EntityStore()
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp")))
        store.markSnapshot(emptySet())
        fun node(actions: String): AccessibilityNodeInfo {
            val card = PictureElementsCardView(testContext(activity, store), LovelaceParser.parseCard(JSONObject(
                """{"type":"picture-elements","camera_image":"camera.plan","elements":[
                    {"type":"state-icon","entity":"light.a","style":{"left":"50%","top":"50%"},$actions}
                ]}""",
            )))
            activity.setContentView(card)
            idleMainLooper()
            val icon = all(card).single { it.contentDescription == "Lamp: On" }
            return icon.createAccessibilityNodeInfo()
        }
        fun AccessibilityNodeInfo.label(id: Int) = actionList.singleOrNull { it.id == id }?.label?.toString()
        val active = node(""""tap_action":{"action":"toggle"}""")
        assertEquals("Lamp: On", active.contentDescription)
        assertEquals("Toggle Lamp", active.label(AccessibilityNodeInfo.ACTION_CLICK))
        assertEquals("Show more info: Lamp", active.label(AccessibilityNodeInfo.ACTION_LONG_CLICK))
        val passive = node(""""tap_action":{"action":"none"},"hold_action":null""")
        assertEquals(null, passive.label(AccessibilityNodeInfo.ACTION_CLICK))
        assertEquals(null, passive.label(AccessibilityNodeInfo.ACTION_LONG_CLICK))
    }

    /** What TalkBack reads is Home Assistant's `computeTooltip`: the actions, with the entity's name. */
    @Test
    fun itsNamedByItsActionsAndItsEntity() {
        val store = EntityStore()
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp")))
        store.markSnapshot(emptySet())
        fun read(more: String): String? {
            val card = PictureElementsCardView(testContext(activity, store), LovelaceParser.parseCard(JSONObject(
                """{"type": "picture-elements", "camera_image": "camera.floor_plan", "elements": [{"type": "icon", "icon": "mdi:lamp"$more, "style": {"left": "50%", "top": "50%"}}]}""")))
            activity.setContentView(card)
            idleMainLooper()
            return (all(card).filterIsInstance<MdiIconView>().single().parent as View).contentDescription?.toString()
        }
        val lamp = """, "entity": "light.a""""
        assertEquals("Tap:Show more info: Lamp\nHold:Show more info: Lamp", read(lamp))
        assertEquals("Tap: Toggle Lamp", read("""$lamp, "tap_action": {"action": "toggle"}, "hold_action": {"action": "none"}"""))
        assertEquals("a tap that's null is none", "Hold:Show more info: Lamp", read("""$lamp, "tap_action": null"""))
        assertEquals("a hold, too", "Tap:Show more info: Lamp", read("""$lamp, "hold_action": null"""))
        assertEquals("both: the name alone", "Lamp", read("""$lamp, "tap_action": null, "hold_action": null"""))
        assertEquals("one that doesn't exist, by its id", "Tap:Show more info: light.gone\nHold:Show more info: light.gone", read(""", "entity": "light.gone""""))
        assertEquals("a title of its own", "Desk", read("""$lamp, "title": "Desk""""))
        for (entity in listOf(lamp, "")) assertEquals("`title: null` is none$entity", "", read("""$entity, "title": null"""))
    }
}
