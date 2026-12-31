/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.IslandActions
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IslandCodeTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val replies = mutableListOf<JSONObject>()
    private val send: (JSONObject) -> Unit = { replies += it }
    private val sockets = mutableSetOf(send)
    private var epoch = 1L
    private val watchers = mutableSetOf<(Boolean) -> Unit>()
    private val toasts = mutableListOf<String>()
    private val calls = mutableListOf<String>()
    private var answered: ((Boolean) -> Unit)? = null
    private var gotCode = false
    private val alarm = "alarm_control_panel.example"
    private val sample = "invented-only"
    private val digits = "24917385629104"
    private val ctx = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { null },
        haConnectionEpoch = { epoch },
        watchConnection = { watch -> watchers.add(watch); { watchers.remove(watch) } },
        callService = { _, _, _, _ -> fail("must wait for HA") },
        callServiceThen = { domain, service, data, _, done ->
            calls += "$domain.$service " + data?.optString("entity_id")
            gotCode = data?.opt("code") == digits
            answered = done
        },
        navigate = { calls += it }, openMoreInfo = {}, showToast = { toasts += it.message },
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )
    private val actions = IslandActions(ctx, sockets)
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun request(id: Int, kind: String = "password") =
        JSONObject().put("type", "code").put("id", id).put("epoch", epoch).put("kind", kind)
    private fun password(id: Int) {
        val msg = request(id).put("expected", sample)
        actions.receive(msg, send)
        assertFalse(msg.has("expected"))
        idle()
    }
    private fun results() = replies.filter { it.opt("type") == "codeResult" }.map { it.getString("result") }

    @After fun finish() {
        actions.attached = false
        HaCodeDialog.closeFor(activity)
        HaCodeDialog.lastView = null
        HaCodeDialog.lastShown = null
        idle()
        for (value in listOf(sample, digits)) {
            val reply = replies.firstOrNull { it.toString().contains(value) }
            assertNull("reply leaked code (type=${reply?.optString("type")})", reply)
            val log = ShadowLog.getLogs().firstOrNull {
                it.msg?.contains(value) == true || it.throwable?.stackTraceToString()?.contains(value) == true
            }
            assertNull("log line matched code (tag=${log?.tag})", log)
        }
    }

    @Test fun onlyTheRequestingSocketCanAskAndTheDecisionCarriesNoInput() {
        actions.receive(request(1).put("expected", sample)) { fail("unknown socket") }
        idle()
        assertNull(HaCodeDialog.lastView)
        password(2)
        val view = HaCodeDialog.lastView!!
        assertFalse(view.numeric)
        assertFalse(view.codeInput.isSaveEnabled)
        view.codeInput.setText(sample)
        view.press("submit")
        view.press("submit")
        idle()
        assertEquals(0, view.codeInput.length())
        assertEquals(listOf("approved"), results())
        assertEquals(2, replies.single().getInt("id"))
        password(2)
        assertFalse(HaCodeDialog.lastShown?.isShowing == true)
        password(3)
        HaCodeDialog.lastView!!.apply { codeInput.setText(digits); press("submit") }
        idle()
        assertEquals(listOf("approved", "mismatch"), results())
        assertTrue(calls.isEmpty())
    }

    @Test fun pinApprovalIsForOneLiveSocketAndOneAction() {
        actions.receive(request(1, "pin").put("expected", digits), send)
        idle()
        val view = HaCodeDialog.lastView!!
        assertTrue(view.numeric)
        view.codeInput.setText(digits)
        view.press("submit")
        idle()
        assertEquals(0, view.codeInput.length())
        assertEquals(listOf("approved"), results())
        fun navigate(id: Int, socket: (JSONObject) -> Unit = send) {
            actions.receive(JSONObject().put("type", "action").put("protectedId", id)
                .put("action", JSONObject().put("action", "navigate").put("navigation_path", "/lovelace/desk")), socket)
            idle()
        }
        navigate(2)
        navigate(1) { fail("different socket") }
        assertTrue(calls.isEmpty())
        navigate(1)
        navigate(1)
        assertEquals(listOf("/lovelace/desk"), calls)
        password(2)
        HaCodeDialog.lastView!!.apply { codeInput.setText(sample); press("submit") }
        idle()
        epoch++
        navigate(2)
        assertEquals(1, calls.size)
    }

    @Test fun cancelDetachDisconnectAndLateAnswersClearTheField() {
        for (i in 1..4) {
            password(i)
            val view = HaCodeDialog.lastView!!
            view.codeInput.setText(sample)
            when (i) {
                1 -> view.closeButton.performClick()
                2 -> { actions.attached = false; actions.attached = true }
                3 -> { epoch++; watchers.toList().forEach { it(false) } }
                4 -> { actions.shown = false; actions.shown = true }
            }
            idle()
            assertEquals(0, view.codeInput.length())
            view.press("submit")
            assertFalse(HaCodeDialog.lastShown?.isShowing == true)
        }
        assertFalse("approved" in results())
        assertTrue(watchers.isEmpty())
    }

    @Test fun dismissalAndSocketReplacementInvalidateEvenASavedSubmit() {
        password(1)
        val old = HaCodeDialog.lastView!!
        old.codeInput.setText(sample)
        HaCodeDialog.closeFor(activity)
        idle()
        old.press("submit")
        assertEquals(listOf("cancelled"), results())
        assertTrue(watchers.isEmpty())
        password(2)
        val pending = HaCodeDialog.lastView!!
        pending.codeInput.setText(sample)
        val other: (JSONObject) -> Unit = { fail("reply to a different socket") }
        sockets += other
        actions.codes.connected(other)
        idle()
        assertEquals(0, pending.codeInput.length())
        pending.press("submit")
        sockets.remove(other)
        actions.codes.disconnected(other)
        idle()
        password(3)
        val last = HaCodeDialog.lastView!!
        last.codeInput.setText(sample)
        sockets.remove(send)
        actions.codes.disconnected(send)
        idle()
        assertEquals(0, last.codeInput.length())
        last.press("submit")
        assertEquals(listOf("cancelled"), results())
        assertTrue(watchers.isEmpty())
    }

    @Test fun invalidOrOutOfDateRequestsNeverOpenADialog() {
        for ((i, value) in listOf(null, "", false, JSONObject()).withIndex()) {
            actions.receive(request(i + 1).put("expected", value), send)
            idle()
            assertFalse(HaCodeDialog.lastShown?.isShowing == true)
        }
        actions.receive(request(5).put("expected", sample), send)
        epoch++
        idle()
        assertFalse(HaCodeDialog.lastShown?.isShowing == true)
        assertTrue(results().all { it == "cancelled" })
    }

    @Test fun onlyTheNativeAlarmCallGetsTheCodeAndOnlyHASettlesIt() {
        store.putLocal(EntityState(alarm, "armed_home", mapOf("code_format" to "number")))
        fun ask(id: Int) {
            actions.receive(request(id, "alarm").put("entity", alarm).put("service", "alarm_disarm"), send)
            idle()
        }
        ask(1)
        val view = HaCodeDialog.lastView!!
        assertTrue(view.numeric)
        view.codeInput.setText(digits)
        view.press("submit")
        idle()
        assertEquals(0, view.codeInput.length())
        assertTrue(gotCode)
        assertEquals(listOf("alarm_control_panel.alarm_disarm $alarm"), calls)
        assertTrue(replies.isEmpty())
        answered!!(false)
        idle()
        assertEquals(listOf("failed"), results())
        ask(2)
        val later = HaCodeDialog.lastView!!
        later.codeInput.setText(digits)
        store.putLocal(EntityState(alarm, "disarmed", mapOf("code_format" to "number")))
        idle()
        assertEquals(0, later.codeInput.length())
        later.press("submit")
        assertEquals(1, calls.size)
        store.putLocal(EntityState(alarm, "armed_home", mapOf("code_format" to "number")))
        ask(3)
        HaCodeDialog.lastView!!.apply { codeInput.setText(digits); press("submit") }
        idle()
        answered!!(true)
        answered!!(false)
        idle()
        assertEquals(listOf("failed", "cancelled", "accepted"), results())
        assertEquals(2, calls.size)
    }

    @Test fun eachServiceInASequenceReportsOnlyItsOwnOutcome() {
        store.putLocal(EntityState("light.desk", "off", emptyMap()))
        for ((i, kind) in listOf("toggle", "perform-action").withIndex()) {
            val action = JSONObject().put("action", kind).put("perform_action", "light.turn_on")
                .put("data", JSONObject().put("entity_id", "light.desk"))
            val msg = JSONObject().put("type", "action").put("receipt", i + 1)
                .put("entity", "light.desk").put("action", action)
            actions.receive(msg, send)
            idle()
            assertEquals(i, replies.size)
            answered!!(i == 1)
            idle()
            val reply = replies.last()
            assertEquals("wsReply", reply.getString("type"))
            assertEquals(i + 1, reply.getInt("id"))
            assertEquals(i == 1, reply.getBoolean("ok"))
        }
        assertEquals(2, calls.size)
        assertTrue(toasts.isEmpty())
    }

    @Test fun successWaitsForHAAndIsSilentOnRefusal() {
        store.putLocal(EntityState("light.desk", "off", emptyMap()))
        var id = 0
        fun approve() {
            password(++id)
            HaCodeDialog.lastView!!.apply { codeInput.setText(sample); press("submit") }
            idle()
        }
        fun run(kind: String) {
            approve()
            val action = JSONObject().put("action", kind).put("perform_action", "light.turn_on")
                .put("data", JSONObject().put("entity_id", "light.desk")).put("navigation_path", "/lovelace/home")
            val msg = JSONObject().put("type", "action").put("success", "Done").put("action", action)
                .put("entity", "light.desk").put("protectedId", id)
            actions.receive(msg, send)
            actions.receive(msg, send)
            idle()
        }
        run("toggle")
        assertTrue(toasts.isEmpty())
        answered!!(false)
        idle()
        run("perform-action")
        assertTrue(toasts.isEmpty())
        answered!!(true)
        idle()
        assertEquals(listOf("Done"), toasts)
        run("navigate")
        approve()
        actions.receive(JSONObject().put("type", "action").put("success", "Wrong").put("protectedId", id)
            .put("action", JSONObject().put("action", "navigate").put("navigation_path", "//outside.invalid")), send)
        idle()
        assertEquals(2, toasts.count { it == "Done" })
        assertFalse("Wrong" in toasts)
        assertEquals(listOf("light.turn_on light.desk", "light.turn_on light.desk", "/lovelace/home"), calls)
    }
}
