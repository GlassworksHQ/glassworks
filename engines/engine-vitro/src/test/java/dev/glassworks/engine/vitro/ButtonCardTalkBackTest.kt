/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * What TalkBack reads on HA's button card (#1063): `hui-button-card`'s `aria-label` is its name, drawn or not; one with
 * no entity reads its name, else its icon's words; and an empty one whose every action does nothing or only shows HA's
 * toast is a blank space, out of TalkBack and keyboard focus.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ButtonCardTalkBackTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @After
    fun forget() = HaDisplay.reset()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        haUser = { JSONObject().put("id", "u-admin").put("is_admin", true) },
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))

    private fun button(json: String): ButtonCardView {
        val root = FrameLayout(activity)
        activity.setContentView(root)
        val b = ButtonCardView(ctx(), LovelaceParser.parseCard(JSONObject(json)))
        root.addView(b, FrameLayout.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { idle() }
        return b
    }

    private fun kitchen(state: String = "on", name: String = "Kitchen") =
        store.putLocal(EntityState("light.kitchen", state, mapOf("friendly_name" to name)))

    private fun hidden(b: View) = b.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO

    @Test
    fun showNameFalseIsReadByTheNameItDoesntDraw() {
        kitchen()
        val b = button("""{"type": "button", "entity": "light.kitchen", "show_name": false}""")
        assertEquals("Kitchen", b.contentDescription?.toString())
        kitchen("off", "Cooker")
        idle()
        assertEquals("the entity's name as it changes", "Cooker", b.contentDescription?.toString())
        // A drawn name is the button's text: no name of its own on top of it.
        assertNull(button("""{"type": "button", "entity": "light.kitchen"}""").contentDescription)
    }

    @Test
    fun aMissingEntityLeavesNoNameBehindAndItComesBackWithIt() {
        store.resetSnapshot(this)
        store.markSnapshot(setOf("light.kitchen"), this)
        kitchen()
        val b = button("""{"type": "button", "entity": "light.kitchen", "show_name": false}""")
        assertEquals("Kitchen", b.contentDescription?.toString())
        store.applyCompressedEvent(JSONObject().put("r", JSONArray(listOf("light.kitchen"))))
        idle()
        assertNotNull("HA's warning shows", b.entityNotFoundView)
        assertNull("no name of the entity that's gone", b.contentDescription)
        kitchen()
        idle()
        assertNull("the warning is gone", b.entityNotFoundView)
        assertEquals("Kitchen", b.contentDescription?.toString())
    }

    @Test
    fun withNoEntityItIsReadByItsNameElseItsIconsWords() {
        assertEquals("Home floor 1", button("""{"type": "button", "icon": "mdi:home-floor-1"}""").contentDescription?.toString())
        assertEquals("Upstairs", button("""{"type": "button", "name": "Upstairs", "show_name": false}""").contentDescription?.toString())
        assertNull("a drawn name is its text", button("""{"type": "button", "name": "Upstairs"}""").contentDescription)
    }

    @Test
    fun anEmptyButtonThatCanOnlyShowAToastIsLeftOutOfTalkBackAndFocus() {
        val b = button("""{"type": "button"}""")
        assertTrue(hidden(b))
        assertFalse("out of keyboard focus too", b.isFocusable)
        assertTrue("still takes a touch", b.isClickable)
        // HA's handleAction only shows a toast for each of these on a card with no entity.
        for (tap in listOf(
            """{"action": "toggle"}""",
            """{"action": "more-info"}""",
            """{"action": "navigate"}""",
            """{"action": "navigate", "navigation_path": ""}""",
            """{"action": "url"}""",
            """{"action": "perform-action"}""",
            """{"action": "call-service"}""",
            """{"action": "none"}""",
            // No action in it, a map or a text: handleAction runs nothing.
            "{}",
            "\"toggle\"",
        )) {
            assertTrue(tap, hidden(button("""{"type": "button", "hold_action": $tap, "double_tap_action": $tap}""")))
            assertTrue(tap, hidden(button("""{"type": "button", "tap_action": $tap, "hold_action": {"action": "none"}}""")))
        }
    }

    @Test
    fun anEmptyButtonWithAnythingToDoStaysAControl() {
        for (actions in listOf(
            """"hold_action": {"action": "navigate", "navigation_path": "/x"}""",
            """"double_tap_action": {"action": "navigate", "navigation_path": "/x"}""",
            """"tap_action": {"action": "more-info", "entity": "light.kitchen"}""",
            """"tap_action": {"action": "navigate", "navigation_path": "/x"}""",
            """"tap_action": {"action": "url", "url_path": "https://example.com"}""",
            """"tap_action": {"action": "perform-action", "perform_action": "script.goodnight"}""",
            """"tap_action": {"action": "call-service", "service": "script.goodnight"}""",
            // HA's confirmation dialog asks before the toast.
            """"tap_action": {"action": "toggle", "confirmation": true}""",
        )) {
            val b = button("""{"type": "button", $actions}""")
            assertFalse(actions, hidden(b))
            assertTrue(actions, b.isFocusable)
        }
    }
}
