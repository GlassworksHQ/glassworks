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
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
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
    private val notices = mutableListOf<String>()
    private val opened = mutableListOf<String>()
    private val lookups = mutableListOf<(Boolean, Any?, JSONObject?) -> Unit>()
    private var version: String? = null
    private var scoped: ((JSONObject) -> Unit)? = null
    private var refuseScope: ((JSONObject?) -> Unit)? = null
    private var registryChanged: ((JSONObject) -> Unit)? = null

    private var socket: Any? = Any()
    private val listeners = mutableSetOf<(Boolean) -> Unit>()
    private var submitted: String? = null
    private var pinned: Any? = null

    private fun record(domain: String, service: String, data: JSONObject?) {
        if (domain == "alarm_control_panel") submitted = data?.remove("code") as? String
        calls += "$domain.$service ${data ?: ""}".trim()
    }

    private fun ctx() = testContext(activity, store, session = testSession(
        store, haConfig = { JSONObject().put("version", version) }, connection = { socket }, haConnected = { socket != null },
        watchConnection = { onChange -> listeners.add(onChange); { listeners.remove(onChange) } },
        callService = { d, s, data, _ -> record(d, s, data) },
        callServiceWithOutcome = { d, s, data, _, connection, done ->
            pinned = connection
            record(d, s, data)
            done(ServiceCallOutcome.UNKNOWN)
        },
        showToast = { notices.add(it.message) },
        openMoreInfo = { opened += it },
        callWs = { msg, done -> if (msg.optString("type") == "config/entity_registry/get") lookups += done else done(false, null, null) },
        subscribeWs = { msg, onEvent, onError ->
            if (msg.optString("event_type") == "entity_registry_updated") registryChanged = onEvent
            if (msg.optString("type") == "config/entity_registry/subscribe_entries") {
                assertEquals("""["alarm_control_panel.home"]""", msg.getJSONArray("entity_ids").toString())
                scoped = onEvent
                refuseScope = onError
            }
            ({ })
        },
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

    @Test fun anUnknownPanelCanDisarmWithItsCode() {
        val card = alarm("unknown")
        answer(null)
        key(card, "1")!!.performClick()
        disarm(card)
        assertEquals("alarm_control_panel.alarm_disarm", calls.single().substringBefore(' '))
        assertTrue(submitted == "1" && pinned === socket)
    }

    @Test fun losingTheReportedModeDoesNotEraseAnEntryOrConfirmDisarm() {
        val card = alarm("disarmed")
        answer(null)
        val field = all(card).filterIsInstance<EditText>().single()
        key(card, "1")!!.performClick()
        for (state in listOf("unknown", "triggered", "unknown")) {
            store.putLocal(EntityState("alarm_control_panel.home", state, mapOf("code_format" to "number")))
            idleMainLooper()
            assertEquals(1, field.length())
        }
        key(card, "2")!!.performClick()
        assertTrue(calls.isEmpty())
        disarm(card)
        assertEquals("alarm_control_panel.alarm_disarm", calls.single().substringBefore(' '))
        assertTrue(submitted == "12" && pinned === socket)
        assertEquals(0, field.length())
        assertEquals("unknown", store["alarm_control_panel.home"]?.state)
        assertTrue(notices.isEmpty())
    }

    @Test fun anUnknownPanelsCodeExpiresWhenTheAlarmDisarmsOrBecomesUnavailable() {
        val card = alarm("unknown")
        answer(null)
        val field = all(card).filterIsInstance<EditText>().single()
        for (state in listOf("disarmed", "unavailable")) {
            key(card, "1")!!.performClick()
            assertEquals(1, field.length())
            store.putLocal(EntityState("alarm_control_panel.home", state, mapOf("code_format" to "number", "supported_features" to 3)))
            idleMainLooper()
            assertEquals(0, field.length())
            if (state == "disarmed") {
                assertTrue(notices.isEmpty())
                store.putLocal(EntityState("alarm_control_panel.home", "unknown", mapOf("code_format" to "number")))
                idleMainLooper()
            }
        }
        assertTrue(notices.single().contains("alarm_control_panel/alarm_disarm"))
        val label = HaText.ui("ui.card.alarm_control_panel.disarm")
        assertTrue(!all(card).filterIsInstance<TextView>().single { it.text == label }.isEnabled)
        assertTrue(calls.isEmpty())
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
        assertEquals("alarm_control_panel.home", JSONObject(data).getString("entity_id"))
        assertTrue(submitted == code)
        assertTrue(pinned === socket)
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
        assertTrue("Undo restores the deletion while editing", input.text.isNotEmpty())
        input.text.clear()
        // A change of format also has to discard the old undo history.
        if (format == "number") alarmFormat(format)
        assertTrue(input.text.isEmpty())
        if (submit) {
            disarm(card)
            assertTrue(submitted == null)
            assertEquals("""alarm_control_panel.alarm_disarm {"entity_id":"alarm_control_panel.home"}""", calls.single())
        } else {
            card.visibility = View.GONE
            card.visibility = View.VISIBLE
        }
        if (format == "number") alarmFormat("text")
        input.onTextContextMenuItem(android.R.id.undo)
        assertTrue("Undo cannot restore the previous code", input.text.isEmpty())
    }

    @Test
    fun switchingFormatsForgetsTheEntryAndUndoHistoryInBothDirections() {
        val card = alarm()
        answer(null)
        val input = all(card).filterIsInstance<EditText>().single()
        key(card, "1")!!.performClick()
        alarmFormat("text")
        assertTrue(input.text.isEmpty())
        assertFalse(input.isSaveEnabled)
        input.onTextContextMenuItem(android.R.id.undo)
        assertTrue(input.text.isEmpty())
        input.text.append("x")
        alarmFormat("number")
        assertTrue(input.text.isEmpty())
        input.onTextContextMenuItem(android.R.id.undo)
        assertTrue(input.text.isEmpty())
        key(card, "3")!!.performClick()
        val dots = all(card).filterIsInstance<TextView>().single { it.isShown && it.text.toString() == "•" }
        assertEquals(dots.text.toString(), dots.createAccessibilityNodeInfo().text.toString())
        disarm(card)
        assertTrue(submitted == "3")
    }

    @Test fun aDisconnectWipesBothFormatsBeforeAnotherAction() {
        for (format in listOf("number", "text")) {
            val card = alarm(format = format)
            answer(null)
            val input = all(card).filterIsInstance<EditText>().single()
            input.text.append("1")
            socket = null
            listeners.toList().forEach { it(false) }
            idleMainLooper()
            assertTrue(input.text.isEmpty())
            socket = Any()
            listeners.toList().forEach { it(true) }
            idleMainLooper()
            input.onTextContextMenuItem(android.R.id.undo)
            assertTrue(input.text.isEmpty())
            disarm(card)
            assertTrue(submitted == null)
            assertTrue(pinned === socket)
        }
        assertEquals(2, calls.size)
    }

    @Test fun clearingOrDetachingForgetsTheEntryAndUndoHistory() {
        val card = alarm()
        answer(null)
        val input = all(card).filterIsInstance<EditText>().single()
        key(card, "1")!!.performClick()
        key(card, HaText.ui("ui.card.alarm_control_panel.clear_code"))!!.performClick()
        input.onTextContextMenuItem(android.R.id.undo)
        assertTrue(input.text.isEmpty())
        key(card, "1")!!.performClick()
        activity.setContentView(View(activity))
        idleMainLooper()
        input.onTextContextMenuItem(android.R.id.undo)
        assertTrue(input.text.isEmpty())
        assertTrue(listeners.isEmpty())
        disarm(card)
        assertTrue(calls.isEmpty())
        assertTrue(notices.isEmpty())
    }

    @Test fun disarmStaysValidThroughAnEntryDelayButNotAfterSomeoneElseDisarms() {
        val card = alarm(state = "pending")
        answer(null)
        fun change(state: String) {
            store.putLocal(EntityState("alarm_control_panel.home", state, mapOf("code_format" to "number")))
        }
        key(card, "1")!!.performClick()
        change("triggered")
        disarm(card)
        assertEquals(1, calls.size)
        assertTrue(submitted == "1")
        key(card, "1")!!.performClick()
        change("disarmed")
        disarm(card)
        assertEquals(1, calls.size)
        assertTrue(notices.isEmpty())
    }

    @Test fun reconnectBeforeTheMainThreadHearsItCannotSend() {
        val card = alarm()
        answer(null)
        key(card, "1")!!.performClick()
        socket = Any()
        disarm(card)
        assertTrue(notices.single().contains("alarm_control_panel/alarm_disarm"))
        assertTrue(calls.isEmpty())
        assertTrue(all(card).filterIsInstance<EditText>().single().text.isEmpty())
    }

    @Test fun staleFormatCannotSubmitBeforeTheStoreUpdateIsDrawn() {
        val card = alarm()
        answer(null)
        key(card, "1")!!.performClick()
        store.putLocal(EntityState("alarm_control_panel.home", "armed_away", mapOf("code_format" to "text")))
        disarm(card)
        assertTrue(calls.isEmpty())
        assertTrue(notices.single().contains("alarm_control_panel/alarm_disarm"))
    }

    @Test fun disarmingAJustUnavailablePanelReportsFailure() {
        val card = alarm()
        answer(null)
        key(card, "1")!!.performClick()
        store.putLocal(EntityState("alarm_control_panel.home", "unavailable", mapOf("code_format" to "number")))
        disarm(card)
        assertTrue(calls.isEmpty())
        assertTrue(notices.single().contains("alarm_control_panel/alarm_disarm"))
        assertTrue(all(card).filterIsInstance<EditText>().single().text.isEmpty())
    }

    private fun armAwayAfterStateChange(state: String) {
        val card = alarm(state = "disarmed")
        answer(null)
        val label = AlarmPanelCardView.actionLabel("arm_away")
        val arm = all(card).filterIsInstance<TextView>().single { it.text.toString() == label }
        store.putLocal(EntityState("alarm_control_panel.home", state, mapOf("code_format" to "number")))
        arm.performClick()
        idleMainLooper()
        assertTrue(calls.isEmpty())
    }

    @Test fun armWhileAlreadyArmingReportsFailure() {
        armAwayAfterStateChange("arming")
        assertTrue(notices.single().contains("alarm_control_panel/alarm_arm_away"))
    }

    @Test fun armAwayWhenAlreadyArmedAwayNeedsNoWarning() {
        armAwayAfterStateChange("armed_away")
        assertTrue(notices.isEmpty())
    }

    @Test fun anUnrelatedRefreshKeepsTheEntryAndAnUnknownResultDoesNotRetry() {
        val card = alarm(format = "text")
        answer(null)
        val input = all(card).filterIsInstance<EditText>().single()
        input.text.append("x")
        store.putLocal(EntityState("alarm_control_panel.home", "armed_away", mapOf("code_format" to "text", "friendly_name" to "Hall")))
        idleMainLooper()
        assertTrue(input.text.isNotEmpty())
        disarm(card)
        idleMainLooper(2, TimeUnit.SECONDS)
        assertTrue(submitted == "x")
        assertEquals(1, calls.size)
        assertEquals("armed_away", store["alarm_control_panel.home"]?.state)
        assertTrue(input.text.isEmpty())
    }

    @Test
    fun aPastedCodesLineBreakIsntSent() {
        val card = alarm(format = "text")
        answer(null)
        all(card).filterIsInstance<EditText>().single().text.append("abc\n")
        disarm(card)
        assertTrue(submitted == "abc")
    }

    @Test fun januaryFollowsThePresenceAndRemovalOfAnAlarmsDefault() {
        version = "2027.1.0b0"
        val card = alarm()
        assertTrue(lookups.isEmpty())
        assertTrue(key(card, "1") != null)
        scoped!!(JSONObject().put("alarm_control_panel.home", entry("fixture")))
        idleMainLooper()
        assertEquals(null, key(card, "1"))
        listeners.toList().forEach { it(false) }
        idleMainLooper(1600, TimeUnit.MILLISECONDS)
        assertTrue("a stalled stream cannot keep the keypad hidden", key(card, "1") != null)
        listeners.toList().forEach { it(true) }
        scoped!!(JSONObject().put("alarm_control_panel.home", entry("fixture")))
        idleMainLooper()
        assertEquals(null, key(card, "1"))
        scoped!!(JSONObject().put("alarm_control_panel.home", JSONObject.NULL))
        idleMainLooper()
        assertTrue(key(card, "1") != null)
    }

    @Test fun aDisconnectedFallbackCannotLeaveTheKeypadHidden() {
        version = "2027.1.0b0"
        val card = alarm()
        scoped!!(JSONObject().put("alarm_control_panel.home", entry("fixture")))
        idleMainLooper()
        assertEquals(null, key(card, "1"))
        refuseScope!!(JSONObject().put("code", "unknown_command"))
        idleMainLooper()
        socket = null
        listeners.toList().forEach { it(false) }
        lookups.removeAt(0)(false, null, JSONObject().put("code", "disconnected"))
        idleMainLooper(1500, TimeUnit.MILLISECONDS)
        assertTrue(key(card, "1") != null)
        socket = Any()
        listeners.toList().forEach { it(true) }
        idleMainLooper()
        answer("fixture")
        assertEquals(null, key(card, "1"))
    }

    @Test fun anOfflineAnswerDoesNotCancelTheDeadlineOrExtendItOnReconnect() {
        version = "2027.1.0b0"
        val card = alarm()
        scoped!!(JSONObject().put("alarm_control_panel.home", entry("fixture")))
        idleMainLooper()
        refuseScope!!(JSONObject().put("code", "unknown_command"))
        idleMainLooper()
        lookups.removeAt(0)(false, null, JSONObject().put("code", "disconnected"))
        idleMainLooper(1000, TimeUnit.MILLISECONDS)
        assertEquals(null, key(card, "1"))
        listeners.toList().forEach { it(true) }
        idleMainLooper(500, TimeUnit.MILLISECONDS)
        assertTrue(key(card, "1") != null)
        answer("fixture")
        assertEquals(null, key(card, "1"))
    }

    @Test fun aRefusedAlarmStreamFallsBackToTheKeypadLookup() {
        version = "2027.1.0b0"
        val card = alarm()
        refuseScope!!(JSONObject().put("code", "unknown_command"))
        idleMainLooper()
        assertTrue(key(card, "1") != null)
        answer("fixture")
        assertEquals(null, key(card, "1"))
    }

    @Test
    fun aDefaultCodeHidesTheKeypadAndSendsNoCode() {
        val card = alarm()
        assertTrue("the keypad is there until HA says it isn't needed", key(card, "1") != null)
        answer("1234")
        assertEquals(null, key(card, "1"))
        disarm(card)
        assertTrue(submitted == null)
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
            assertEquals("keypad visibility", listOf(code == null, code == null), cards.map { key(it, "1") != null })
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
