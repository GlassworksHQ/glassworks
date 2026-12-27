/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlarmPanelCardView
import dev.glassworks.engine.vitro.cards.BrightnessDialView
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.LightCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.util.concurrent.TimeUnit

/** What the alarm panel, light and button cards send: the exact calls (#3659, #3662, #3663, #3666). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CoreCardCommandsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = mutableListOf<String>()
    private val opened = mutableListOf<String>()
    private val lookups = mutableListOf<(Boolean, Any?, JSONObject?) -> Unit>()
    private var registryChanged: ((JSONObject) -> Unit)? = null

    private fun ctx() = testContext(activity, store, session = testSession(
        store,
        callService = { d, s, data, _ -> calls += "$d.$s ${data ?: ""}".trim() },
        openMoreInfo = { opened += it },
        callWs = { msg, done -> if (msg.optString("type") == "config/entity_registry/get") lookups += done else done(false, null, null) },
        subscribeWs = { msg, onEvent, _ -> if (msg.optString("event_type") == "entity_registry_updated") registryChanged = onEvent; ({ }) },
    ))

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun <T : View> show(card: T): T = card.also { activity.setContentView(it); idleMainLooper() }

    private fun alarm(state: String = "armed_away", format: String = "number"): AlarmPanelCardView {
        store.putLocal(EntityState("alarm_control_panel.home", state, mapOf("code_format" to format, "supported_features" to 3)))
        return show(AlarmPanelCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "alarm-panel", "entity": "alarm_control_panel.home"}"""))))
    }

    private fun entry(code: String?) = JSONObject().put("options", JSONObject().put("alarm_control_panel", JSONObject().put("default_code", code ?: JSONObject.NULL)))

    private fun answer(code: String?) {
        lookups.removeFirstOrNull()?.invoke(true, entry(code), null)
        idleMainLooper()
    }

    private fun key(card: View, digit: String): View? = all(card).firstOrNull { it.contentDescription == digit && it.isShown }

    private fun disarm(card: View) {
        val label = HaText.ui("ui.card.alarm_control_panel.disarm")
        all(card).filterIsInstance<TextView>().single { it.text.toString() == label }.performClick()
        idleMainLooper()
    }

    @Test
    fun aLongCodeReachesTheCallWhole() {
        val card = alarm()
        answer(null)
        val code = "12345678901234"
        for (c in code) key(card, c.toString())!!.performClick()
        val input = all(card).filterIsInstance<EditText>().single()
        assertEquals(code.length, input.length())
        disarm(card)
        assertEquals(0, input.length())
        val (service, data) = calls.single().split(' ', limit = 2)
        assertEquals("alarm_control_panel.alarm_disarm", service)
        assertEquals(code, JSONObject(data).getString("code"))
        assertTrue("the code is gone once it's sent", all(card).filterIsInstance<TextView>().none { "•" in it.text })
    }

    private fun alarmFormat(name: String) {
        store.putLocal(EntityState("alarm_control_panel.home", "armed_away", mapOf("code_format" to name, "supported_features" to 3)))
        idleMainLooper()
    }

    @Test fun hidingTheAlarmForgetsADeletedTextCode() = checkDeletedCode("text", submit = false)
    @Test fun submittingTheAlarmForgetsADeletedTextCode() = checkDeletedCode("text", submit = true)
    @Test fun hidingTheKeypadForgetsADeletedCode() = checkDeletedCode("number", submit = false)
    @Test fun submittingTheKeypadForgetsADeletedCode() = checkDeletedCode("number", submit = true)

    private fun checkDeletedCode(format: String, submit: Boolean) {
        val card = alarm(format = "text")
        answer(null)
        val input = all(card).filterIsInstance<EditText>().single { it.isShown }
        input.text.append("1234")
        input.text.clear()
        input.onTextContextMenuItem(android.R.id.undo)
        assertEquals("Undo restores the deletion while editing", "1234", input.text.toString())
        input.text.clear()
        // The keypad has Clear but no backspace. A deletion can survive a change to numeric mode.
        if (format == "number") alarmFormat(format)
        assertEquals("", input.text.toString())
        if (submit) {
            disarm(card)
            assertEquals("""alarm_control_panel.alarm_disarm {"entity_id":"alarm_control_panel.home"}""", calls.single())
        } else {
            card.visibility = View.GONE
            card.visibility = View.VISIBLE
        }
        if (format == "number") alarmFormat("text")
        input.onTextContextMenuItem(android.R.id.undo)
        assertEquals("Undo cannot restore the previous code", "", input.text.toString())
    }

    @Test
    fun bothInputModesEditAndSubmitTheSameAlarmCode() {
        val card = alarm()
        answer(null)
        key(card, "1")!!.performClick()
        alarmFormat("text")
        val input = all(card).filterIsInstance<EditText>().single { it.isShown }
        assertEquals("1", input.text.toString())
        input.text.append("2")
        alarmFormat("number")
        key(card, "3")!!.performClick()
        val dots = all(card).filterIsInstance<TextView>().single { it.isShown && it.text.toString() == "•••" }
        assertEquals(dots.text.toString(), dots.createAccessibilityNodeInfo().text.toString())
        alarmFormat("text")
        assertEquals("123", input.text.toString())
        assertEquals("•••", input.layout.text.toString())
        alarmFormat("number")
        disarm(card)
        val (service, data) = calls.single().split(' ', limit = 2)
        assertEquals("alarm_control_panel.alarm_disarm", service)
        assertEquals("123", JSONObject(data).getString("code"))
        alarmFormat("text")
        assertEquals("", input.text.toString())
        input.onTextContextMenuItem(android.R.id.undo)
        assertEquals("undo cannot recover a submitted code", "", input.text.toString())
    }

    @Test
    fun aPastedCodesLineBreakIsntSent() {
        val card = alarm(format = "text")
        answer(null)
        all(card).filterIsInstance<EditText>().single().text.append("abc\n")
        disarm(card)
        assertEquals("abc", JSONObject(calls.single().substringAfter(' ')).getString("code"))
    }

    @Test
    fun aDefaultCodeHidesTheKeypadAndSendsNoCode() {
        val card = alarm()
        assertTrue("the keypad is there until HA says it isn't needed", key(card, "1") != null)
        answer("1234")
        assertEquals(null, key(card, "1"))
        disarm(card)
        assertEquals("""alarm_control_panel.alarm_disarm {"entity_id":"alarm_control_panel.home"}""", calls.single())
    }

    @Test
    fun theCodeIsLookedUpOncePerCardAndAgainWhenItsEntryChanges() {
        val card = alarm()
        answer("1234")
        store.putLocal(EntityState("alarm_control_panel.home", "disarmed", mapOf("code_format" to "number", "supported_features" to 3)))
        idleMainLooper()
        assertTrue("no lookup for a state", lookups.isEmpty())
        registryChanged!!(JSONObject("""{"data": {"action": "update", "entity_id": "light.other"}}"""))
        idleMainLooper()
        assertTrue("nor for another entity", lookups.isEmpty())
        registryChanged!!(JSONObject("""{"data": {"action": "update", "entity_id": "alarm_control_panel.home"}}"""))
        idleMainLooper()
        assertEquals("still hidden while it asks", null, key(card, "1"))
        answer(null)
        assertTrue("the code was removed in HA: the keypad is back", key(card, "1") != null)
        // The next card of the same alarm knows already.
        assertTrue(key(alarm(), "1") != null)
    }

    @Test
    fun theKeypadIsThereWhileTheLookupIsMissingSlowOrRefused() {
        val never = alarm()
        for (wait in listOf(0L, 1_000L, 2_000L, 60_000L)) {
            idleMainLooper(wait, TimeUnit.MILLISECONDS)
            assertTrue("never answered, after $wait ms more", key(never, "1") != null)
        }
        lookups.clear()
        val slow = alarm()
        idleMainLooper(5, TimeUnit.SECONDS)
        assertTrue("5 s without an answer", key(slow, "1") != null)
        answer("1234")
        assertEquals("a late yes counts", null, key(slow, "1"))
        registryChanged!!(JSONObject("""{"data": {"entity_id": "alarm_control_panel.home"}}"""))
        idleMainLooper()
        lookups.single()(false, null, JSONObject("""{"code": "unauthorized"}"""))
        lookups.clear()
        idleMainLooper()
        assertTrue("refused", key(slow, "1") != null)
        val refused = alarm()
        lookups.single()(false, null, JSONObject("""{"code": "unauthorized"}"""))
        idleMainLooper()
        assertTrue("refused at first", key(refused, "1") != null)
    }

    @Test
    fun aKnownDefaultCodeHidesTheKeypadOnlyWhileItsNextLookupIsInTime() {
        alarm()
        answer("1234")
        val next = alarm()
        assertEquals("known", null, key(next, "1"))
        idleMainLooper(2, TimeUnit.SECONDS)
        assertTrue("HA doesn't answer", key(next, "1") != null)
        answer("1234")
        assertEquals(null, key(next, "1"))
        idleMainLooper(60, TimeUnit.SECONDS)
        assertEquals("answered: it stays", null, key(next, "1"))
    }

    @Test
    fun twoCardsOfOneAlarmEachShowTheAnswer() {
        store.putLocal(EntityState("alarm_control_panel.home", "armed_away", mapOf("code_format" to "number", "supported_features" to 3)))
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "alarm-panel", "entity": "alarm_control_panel.home"}"""))
        for (code in listOf("1234", null)) {
            val ctx = ctx()
            val cards = List(2) { AlarmPanelCardView(ctx, config) }
            show(android.widget.LinearLayout(activity).apply { cards.forEach { addView(it, android.widget.LinearLayout.LayoutParams(300, 900)) } })
            repeat(2) { answer(code) }
            assertEquals("default code: $code", listOf(code == null, code == null), cards.map { key(it, "1") != null })
        }
    }

    @Test
    fun aLookupThatFailsAfterAKnownDefaultCodeBringsTheKeypadBack() {
        alarm()
        answer("1234")
        // The next card of the same alarm starts from that answer, and its own lookup fails.
        val card = alarm()
        assertEquals("known: no keypad", null, key(card, "1"))
        lookups.single()(false, null, JSONObject("""{"code": "unknown_error"}"""))
        lookups.clear()
        idleMainLooper()
        assertTrue("the keypad is back: Disarm would send no code", key(card, "1") != null)
        // Without a connection nothing can be sent, and the reconnect asks again: what's known stays.
        val offline = alarm()
        answer("1234")
        registryChanged!!(JSONObject("""{"data": {"entity_id": "alarm_control_panel.home"}}"""))
        idleMainLooper()
        lookups.single()(false, null, JSONObject("""{"code": "disconnected"}"""))
        idleMainLooper()
        assertEquals(null, key(offline, "1"))
    }

    @Test
    fun aDragOnAnUnknownLightSetsItsBrightnessAndAnUnavailableOneTakesNone() {
        fun drag(state: String) {
            calls.clear()
            store.putLocal(EntityState("light.desk", state, mapOf("supported_color_modes" to listOf("brightness"))))
            val card = show(LightCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "light", "entity": "light.desk"}"""))))
            all(card).filterIsInstance<BrightnessDialView>().single().onBrightness!!(40)
        }
        drag("unknown")
        val (service, data) = calls.single().split(' ', limit = 2)
        assertEquals("light.turn_on", service)
        assertEquals("light.desk" to 40, JSONObject(data).let { it.getString("entity_id") to it.getInt("brightness_pct") })
        drag("unavailable")
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun holdingAButtonWithoutAnEntityRunsNoService() {
        val card = show(ButtonCardView(ctx(), LovelaceParser.parseCard(JSONObject(
            """{"type": "button", "name": "Good night", "tap_action": {"action": "perform-action", "perform_action": "script.good_night"}}"""))))
        assertTrue(card.isLongClickable)
        card.performLongClick()
        assertEquals(emptyList<String>(), calls)
        assertFalse("nothing to open either", opened.isNotEmpty())
        card.performClick()
        assertEquals(1, calls.size)
        assertTrue(calls.single().startsWith("script.good_night"))
    }
}
