/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.ActionConfirmation
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * An action's `confirmation` asks as HA's `handleAction` does (frontend 20261125.1, `showConfirmationDialog`): HA's
 * alert dialog with its title, text and Cancel / OK in the user's language, or the action's own words; nothing runs
 * until OK; the scrim, Back and Escape leave it open; and a user in `exemptions` isn't asked at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class HaConfirmDialogTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val ws = ArrayList<JSONObject>()
    private var wsAnswer: (JSONObject) -> Any? = { null }
    private var user = JSONObject().put("id", "user-wall").put("name", "Wall")

    @Before fun forget() {
        HaConfirmDialog.lastShown = null
        HaConfirmDialog.lastView = null
        store.putLocal(EntityState("switch.kettle", "off", mapOf("friendly_name" to "Kettle")))
    }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { d, s, data, _ -> calls += "$d.$s ${data?.optString("entity_id").orEmpty()}".trim() },
        callWs = { msg, done -> ws += msg; val a = wsAnswer(msg); done(a != null, a, null) },
        haUser = { user },
        navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun idle(ms: Long = 50) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun act(json: String, entity: String? = "switch.kettle") {
        ctx().performAction(ActionConfig.parse(JSONObject(json)), entity)
        idle()
    }

    private fun shown() = HaConfirmDialog.lastView!!

    @Test
    fun asksWithHasOwnWordsAndRunsOnlyOnOk() {
        act("""{"action": "toggle", "confirmation": true}""")
        val v = shown()
        assertTrue(HaConfirmDialog.lastShown!!.isShowing)
        assertEquals("Are you sure?", v.titleView.text.toString())
        assertEquals("Are you sure you want to run action 'Toggle'?", v.textView.text.toString())
        assertEquals("Cancel", v.dismissButton.contentDescription)
        assertEquals("OK", v.confirmButton.contentDescription)
        assertTrue("nothing runs before OK", calls.isEmpty())
        v.confirmButton.performClick()
        idle(400)
        assertEquals(listOf("switch.toggle switch.kettle"), calls)
        assertFalse(HaConfirmDialog.lastShown!!.isShowing)
    }

    @Test
    fun cancelRunsNothing() {
        act("""{"action": "toggle", "confirmation": true}""")
        shown().dismissButton.performClick()
        idle(400)
        assertTrue(calls.isEmpty())
        assertFalse(HaConfirmDialog.lastShown!!.isShowing)
    }

    @Test
    fun theActionsOwnWordsReplaceHas() {
        act("""{"action": "toggle", "confirmation": {"text": "Boil the kettle?", "title": "Kitchen", "dismiss_text": "Not now", "confirm_text": "Boil"}}""")
        val v = shown()
        assertEquals("Kitchen", v.titleView.text.toString())
        assertEquals("Boil the kettle?", v.textView.text.toString())
        assertEquals("Not now", v.dismissButton.contentDescription)
        assertEquals("Boil", v.confirmButton.contentDescription)
        assertTrue("no lookups for its own text", ws.isEmpty())
    }

    @Test
    fun backAndTheScrimLeaveItOpen() {
        act("""{"action": "toggle", "confirmation": true}""")
        val dialog = HaConfirmDialog.lastShown!!
        val v = shown()
        v.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        v.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        v.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE))
        dialog.onBackPressed()
        v.performClick() // the scrim
        idle(400)
        assertTrue(dialog.isShowing)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun anExemptUserIsNotAsked() {
        act("""{"action": "toggle", "confirmation": {"exemptions": [{"user": "someone-else"}, {"user": "user-wall"}]}}""")
        assertNull("no dialog", HaConfirmDialog.lastView)
        assertEquals(listOf("switch.toggle switch.kettle"), calls)
    }

    @Test
    fun aUserNotInExemptionsIsAsked() {
        act("""{"action": "toggle", "confirmation": {"exemptions": [{"user": "someone-else"}]}}""")
        assertTrue(HaConfirmDialog.lastShown!!.isShowing)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun aPerformActionIsNamedByItsIntegrationAndService() {
        wsAnswer = { msg ->
            when {
                msg.optString("type") == "get_services" ->
                    JSONObject("""{"light": {"turn_on": {"name": "", "description": ""}}, "switch": {"toggle": {}}}""")
                msg.optString("category") == "title" ->
                    JSONObject().put("resources", JSONObject().put("component.light.title", "Light"))
                msg.optString("category") == "services" ->
                    JSONObject().put("resources", JSONObject().put("component.light.services.turn_on.name", "Turn on"))
                else -> null
            }
        }
        act("""{"action": "perform-action", "perform_action": "light.turn_on", "target": {"entity_id": "light.desk"}, "confirmation": true}""")
        assertEquals("Are you sure you want to run action 'Light: Turn on'?", shown().textView.text.toString())
        assertEquals(listOf("get_services", "frontend/get_translations", "frontend/get_translations"), ws.map { it.getString("type") })
        assertEquals(listOf("light"), ws.drop(1).map { it.getJSONArray("integration").getString(0) }.distinct())
    }

    @Test
    fun aServiceHomeAssistantDoesntHaveIsNamedByTheAction() {
        wsAnswer = { msg -> if (msg.optString("type") == "get_services") JSONObject("""{"light": {"turn_on": {}}}""") else null }
        act("""{"action": "perform-action", "perform_action": "acme.launch", "confirmation": true}""")
        assertEquals("Are you sure you want to run action 'Perform action'?", shown().textView.text.toString())
    }

    @Test
    fun confirmationIsReadAsHaReadsIt() {
        fun parse(v: Any?) = ActionConfig.parse(JSONObject().put("action", "toggle").put("confirmation", v ?: JSONObject.NULL)).confirmation
        assertEquals(ActionConfirmation(), parse(true))
        assertNull(parse(false))
        assertNull(parse(null))
        // JS truthiness: a string asks with HA's own text (HA reads no `text` off it), 0 and "" don't ask.
        assertEquals(ActionConfirmation(), parse("Sure?"))
        assertNull(parse(""))
        assertNull(parse(0))
        assertEquals(ActionConfirmation(), parse(1))
        assertEquals(ActionConfirmation(), parse(JSONObject()))
        val full = parse(JSONObject("""{"text": "T", "title": "H", "dismiss_text": "D", "confirm_text": "C", "exemptions": [{"user": "a"}, "b"]}"""))
        assertEquals(ActionConfirmation("T", "H", "D", "C", listOf("a", null)), full)
        assertTrue(full!!.exempts("a"))
        assertFalse(full.exempts("b"))
    }
}
