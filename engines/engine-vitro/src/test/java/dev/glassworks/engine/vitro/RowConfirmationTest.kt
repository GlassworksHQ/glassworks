/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ConfirmView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.compat.CardCompat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.device.VitroDump
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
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
 * An entities row's own `confirmation` (#3886), as HA's rows read it (`confirmAction`, frontend 20261125.5): the button
 * of a script, scene, button, input_button and lock row asks before it runs, named by its label. Nothing else asks:
 * not a script's Cancel, not a script with fields (More Info opens), not the row's own actions, not another domain's row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class RowConfirmationTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val moreInfo = ArrayList<String>()
    private var ws = JSONObject()
    private var failing = false
    /** While true, answers wait in [held], as on a slow link. */
    private var holdWs = false
    private val held = ArrayList<() -> Unit>()
    private var user = JSONObject().put("id", "user-wall")

    @Before fun forget() {
        HaConfirmDialog.forget()
        HaCodeDialog.lastView = null
        put("script.goodnight", "off", "mode" to "single")
        put("scene.movie", "unknown")
        put("button.restart", "unknown")
        put("input_button.bell", "unknown")
        put("lock.front", "locked")
        put("switch.pump", "off")
    }

    /** An open dialog would keep the next test's from opening ([HaConfirmDialog] shows one at a time), or pass for its own. */
    @After fun close() {
        HaConfirmDialog.forget()
        HaCodeDialog.lastView = null
    }

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) =
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to id.substringAfter('.')) + attrs))

    private fun card(row: String): EntitiesCardView {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { d, s, data, _ -> if (failing) error("no service"); calls += "$d.$s ${data?.optString("entity_id")}" + (data?.optString("code")?.ifEmpty { null }?.let { " $it" } ?: "") },
            callWs = { _, done -> if (holdWs) held += { done(true, ws, null) } else done(true, ws, null) },
            haUser = { user }, knownUserId = { user.optString("id").ifEmpty { null } },
            navigate = {}, openMoreInfo = { moreInfo += it },
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val c = EntitiesCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": [$row]}""")))
        activity.setContentView(c)
        idle()
        c.measure(View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        return c
    }

    private fun idle(ms: Long = 400) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun View.labeled(label: String) = all(this).filterIsInstance<TextView>().first { it.text.toString() == label }
    private fun View.press(label: String) {
        labeled(label).performClick()
        idle()
    }

    /** One touch on the middle of [v], its finger moving [dx] px before it lifts. */
    private fun touch(v: View, dx: Float = 0f) {
        val t = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float) = MotionEvent.obtain(t, t, action, v.width / 2f + x, v.height / 2f, 0).let { v.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, 0f)
        if (dx != 0f) send(MotionEvent.ACTION_MOVE, dx)
        send(MotionEvent.ACTION_UP, dx)
    }

    /** Two quick taps in the middle of [v]. */
    private fun doubleTap(v: View) = repeat(2) { touch(v) }

    private fun dialog(): ConfirmView {
        assertTrue("it asks", HaConfirmDialog.lastShown?.isShowing == true)
        return HaConfirmDialog.lastView!!
    }

    private fun answer(ok: Boolean) {
        dialog().run { if (ok) confirmButton else dismissButton }.performClick()
        idle()
        assertFalse(HaConfirmDialog.lastShown!!.isShowing)
    }

    /** Each row HA asks on: its button's label, its default text's name for it, and what OK sends. */
    private val asking = listOf(
        Triple("""{"entity": "script.goodnight", "confirmation": true}""", "Run", "script.turn_on script.goodnight"),
        Triple("""{"entity": "script.goodnight", "action_name": "Sleep", "confirmation": true}""", "Sleep", "script.turn_on script.goodnight"),
        Triple("""{"entity": "scene.movie", "confirmation": true}""", "Activate", "scene.turn_on scene.movie"),
        Triple("""{"entity": "scene.movie", "action_name": "Start", "confirmation": true}""", "Start", "scene.turn_on scene.movie"),
        // hui-button-entity-row has no `action_name`.
        Triple("""{"entity": "button.restart", "action_name": "Go", "confirmation": true}""", "Press", "button.press button.restart"),
        Triple("""{"entity": "input_button.bell", "confirmation": true}""", "Press", "input_button.press input_button.bell"),
        Triple("""{"entity": "lock.front", "confirmation": true}""", "Unlock", "lock.unlock lock.front"),
    )

    @Test fun theButtonAsksAndRunsOnlyOnOk() {
        for ((row, label, call) in asking) {
            calls.clear()
            val c = card(row)
            c.press(label)
            assertEquals(row, "Are you sure?", dialog().titleView.text.toString())
            assertEquals(row, "Are you sure you want to run action '$label'?", dialog().textView.text.toString())
            assertTrue("$row sends nothing before OK", calls.isEmpty())
            answer(ok = false)
            assertTrue("$row sends nothing after Cancel", calls.isEmpty())
            c.press(label)
            answer(ok = true)
            assertEquals(row, listOf(call), calls)
        }
        assertTrue("the row's own tap never ran", moreInfo.isEmpty())
    }

    @Test fun withNoneOrAFalseOneItRunsAtOnce() {
        for (confirmation in listOf("", """, "confirmation": false""", """, "confirmation": null""", """, "confirmation": """"")) {
            calls.clear()
            card("""{"entity": "scene.movie"$confirmation}""").press("Activate")
            assertEquals(confirmation, listOf("scene.turn_on scene.movie"), calls)
        }
        assertNull(HaConfirmDialog.lastView)
    }

    @Test fun theRowsOwnWordsAreShownAsWritten() {
        // HA doesn't render a template here: `confirmAction` hands the dialog the text as it is.
        val text = "Lock up {{ states('lock.front') }}?"
        val c = card("""{"entity": "script.goodnight", "confirmation": {"title": "Night", "text": "$text", "dismiss_text": "No", "confirm_text": "Yes"}}""")
        c.press("Run")
        assertEquals("Night", dialog().titleView.text.toString())
        assertEquals(text, dialog().textView.text.toString())
        assertEquals("No", dialog().dismissButton.contentDescription)
        assertEquals("Yes", dialog().confirmButton.contentDescription)
    }

    @Test fun onlyTheExemptUserIsNotAsked() {
        val c = card("""{"entity": "scene.movie", "confirmation": {"exemptions": [{"user": "user-wall"}]}}""")
        c.press("Activate")
        assertNull("exempt", HaConfirmDialog.lastView)
        assertEquals(listOf("scene.turn_on scene.movie"), calls)
        // Another person signs in, then nobody is known: the same card asks both.
        for (other in listOf(JSONObject().put("id", "user-guest"), JSONObject())) {
            user = other
            calls.clear()
            c.press("Activate")
            assertTrue(calls.isEmpty())
            answer(ok = false)
        }
    }

    @Test fun aSecondPressAndASecondOkSendOnce() {
        val c = card("""{"entity": "scene.movie", "confirmation": true}""")
        c.press("Activate")
        val first = HaConfirmDialog.lastShown
        c.press("Activate")
        assertTrue("one dialog", first === HaConfirmDialog.lastShown)
        val ok = dialog().confirmButton
        repeat(2) { ok.performClick() }
        idle()
        assertEquals(listOf("scene.turn_on scene.movie"), calls)
    }

    @Test fun backAndATapOutsideLeaveItOpen() {
        card("""{"entity": "scene.movie", "confirmation": true}""").press("Activate")
        val shown = HaConfirmDialog.lastShown!!
        dialog().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        shown.onBackPressed()
        dialog().performClick()
        idle()
        assertTrue(shown.isShowing)
        assertTrue(calls.isEmpty())
    }

    @Test fun anEntityThatGoesUnavailableWhileItAsksIsStillSent() {
        // HA's dialog doesn't follow the entity, and `_callService` sends what was pressed: HA itself says no.
        val c = card("""{"entity": "scene.movie", "confirmation": true}""")
        c.press("Activate")
        put("scene.movie", "unavailable")
        idle()
        answer(ok = true)
        assertEquals(listOf("scene.turn_on scene.movie"), calls)
        calls.clear()
        c.press("Activate")
        assertTrue("a disabled button doesn't ask again", calls.isEmpty() && !HaConfirmDialog.lastShown!!.isShowing)
    }

    @Test fun aLockDoesWhatItsButtonSaidAndAsksForItsCodeAfterwards() {
        put("lock.front", "locked", "code_format" to "^\\d{4}$")
        card("""{"entity": "lock.front", "confirmation": true}""").press("Unlock")
        // Unlocked by hand while it asks: HA sends the action the press named, not the other one.
        put("lock.front", "unlocked", "code_format" to "^\\d{4}$")
        idle()
        assertNull("no code before OK", HaCodeDialog.lastView)
        answer(ok = true)
        assertTrue("no call before the code", calls.isEmpty())
        val code = HaCodeDialog.lastView!!
        code.codeInput.setText("1234")
        code.submitButton!!.performClick()
        idle()
        assertEquals(listOf("lock.unlock lock.front 1234"), calls)
    }

    @Test fun aFingerThatMovesOnALocksButtonAsksNothingAndATapSendsOneCommand() {
        val button = card("""{"entity": "lock.front", "confirmation": true}""").labeled("Unlock")
        touch(button, dx = button.width / 2f - 1f)
        idle()
        assertNull("a moved finger isn't a tap", HaConfirmDialog.lastView)
        touch(button)
        idle()
        assertTrue("nothing before OK", calls.isEmpty())
        answer(ok = true)
        assertEquals(listOf("lock.unlock lock.front"), calls)
    }

    @Test fun aCallThatThrowsOnOkDoesNotTakeThePageDown() {
        card("""{"entity": "scene.movie", "confirmation": true}""").press("Activate")
        failing = true
        answer(ok = true)
        assertTrue(calls.isEmpty())
    }

    @Test fun aLocksLookupThatEndsUnderAnotherSignInSendsAndAsksNothing() {
        put("lock.front", "locked", "code_format" to "^\\d{4}$")
        for (answer in listOf("{}", """{"options": {"lock": {"default_code": "9999"}}}""")) {
            ws = JSONObject(answer)
            holdWs = true
            card("""{"entity": "lock.front"}""").press("Unlock")
            HaConfirmDialog.forgetServer(activity, FakeHaServer.BASE)
            holdWs = false
            while (held.isNotEmpty()) held.removeAt(0)()
            idle()
            assertNull(answer, HaCodeDialog.lastView)
            assertTrue(answer, calls.isEmpty())
        }
    }

    @Test fun aScriptsCancelAndItsFieldsDontAsk() {
        put("script.goodnight", "on", "mode" to "single", "current" to 1)
        card("""{"entity": "script.goodnight", "confirmation": true}""").press("Cancel")
        assertEquals(listOf("script.turn_off script.goodnight"), calls)
        calls.clear()
        put("script.goodnight", "off", "mode" to "single")
        ws = JSONObject("""{"script": {"goodnight": {"fields": {"minutes": {}}}}}""")
        card("""{"entity": "script.goodnight", "confirmation": true}""").press("Run")
        assertEquals("a script with fields opens More Info", listOf("script.goodnight"), moreInfo)
        assertNull(HaConfirmDialog.lastView)
        assertTrue(calls.isEmpty())
    }

    @Test fun talkBacksClickAsksToo() {
        val c = card("""{"entity": "scene.movie", "confirmation": true}""")
        c.labeled("Activate").performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
        idle()
        assertTrue(calls.isEmpty())
        answer(ok = true)
        assertEquals(listOf("scene.turn_on scene.movie"), calls)
    }

    @Test fun theRowsTapHoldAndDoubleTapAskOnlyForTheirOwn() {
        val toggle = """{"action": "perform-action", "perform_action": "scene.turn_on", "target": {"entity_id": "scene.movie"}"""
        for (gesture in listOf("tap", "hold", "double_tap")) {
            val row = { own: String, action: String ->
                card("""{"entity": "scene.movie"$own, "tap_action": {"action": "none"}, "${gesture}_action": $toggle$action}}""")
            }
            fun act(c: View) {
                val r = generateSequence(c.labeled("movie") as View) { it.parent as? View }.first { it.isLongClickable || it.hasOnClickListeners() }
                when (gesture) {
                    "tap" -> r.performClick()
                    "hold" -> r.performLongClick()
                    else -> doubleTap(r)
                }
                idle(50)
            }
            calls.clear()
            HaConfirmDialog.forget()
            // The row's own confirmation is its button's alone.
            act(row(""", "confirmation": true""", ""))
            assertEquals("$gesture with the row's", 1, calls.size)
            assertNull("$gesture with the row's", HaConfirmDialog.lastView)
            calls.clear()
            act(row("", """, "confirmation": {"text": "Sure?"}"""))
            assertTrue("$gesture with its own", calls.isEmpty())
            assertEquals("$gesture with its own", "Sure?", dialog().textView.text.toString())
            answer(ok = true)
            assertEquals("$gesture with its own", 1, calls.size)
        }
    }

    @Test fun theParityRunOpensTheDialogFromTheRowsButton() {
        val c = card("""{"entity": "scene.movie", "confirmation": true}""")
        assertEquals("Activate", (VitroDump.findActionDialogTarget(c, "confirm") as TextView).text.toString())
    }

    @Test fun aRowHomeAssistantDoesntAskOnIsNoted() {
        fun notes(row: String) = CardCompat.check(LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": ["sun.sun", $row]}"""))).notes
        for ((row, _, _) in asking) assertEquals(row, emptyList<String>(), notes(row))
        val switch = notes("""{"entity": "switch.pump", "confirmation": {"text": "Sure?"}}""").single()
        assertTrue(switch, switch.startsWith("`entities[1]`: Home Assistant doesn't ask for a `confirmation` on this row, so Vitro doesn't either."))
        assertTrue(notes("""{"type": "conditional", "conditions": [], "row": {"entity": "switch.pump", "confirmation": true}}""").single().startsWith("`entities[1].row`"))
        assertEquals(1, notes("""{"type": "button", "entity": "scene.movie", "confirmation": true}""").size)
        assertEquals(emptyList<String>(), notes("""{"entity": "switch.pump", "confirmation": false}"""))
        // The same rows by their type ask too, and a custom row may ask on its own.
        for (type in listOf("lock-entity", "script-entity", "scene-entity", "button-entity", "input-button-entity", "custom:acme-row")) {
            assertEquals(type, emptyList<String>(), notes("""{"type": "$type", "entity": "lock.front", "confirmation": true}"""))
        }
        for (type in listOf("toggle-entity", "custom:slider-entity-row")) {
            assertEquals(type, 1, notes("""{"type": "$type", "entity": "light.a", "confirmation": true}""").size)
        }
    }
}
