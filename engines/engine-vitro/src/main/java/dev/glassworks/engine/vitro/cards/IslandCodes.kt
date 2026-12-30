/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import java.util.IdentityHashMap

private typealias Reply = (JSONObject) -> Unit

/** One prompt per island. Only the newest document can ask, even while a previous socket is closing. */
internal class IslandCodes(private val ctx: VitroCardContext, private val senders: Set<Reply>) {
    private var active: Prompt? = null
    private var approved: Prompt? = null
    private val lastId = IdentityHashMap<Reply, Int>()

    fun connected(send: Reply) {
        ctx.main.post { if (senders.lastOrNull() === send && active?.send !== send) cancel() }
    }

    fun disconnected(send: Reply) {
        ctx.main.post {
            lastId.remove(send)
            if (active?.send === send) cancel()
            if (approved?.send === send) approved = null
        }
    }

    fun cancel() {
        approved = null
        active?.finish("cancelled")
    }

    /** The card may dispatch one native action synchronously from its approval callback. */
    fun takeApproval(id: Any?, send: Reply): (() -> Boolean)? {
        val prompt = approved ?: return null
        if (prompt.id != id || prompt.send !== send) return null
        approved = null
        return prompt::live
    }

    fun receive(msg: JSONObject, send: Reply, visible: () -> Boolean) {
        // Remove the evaluated configuration before posting. No message or data class holds it.
        val expected = msg.remove("expected") as? String
        val id = msg.opt("id") as? Int ?: return
        if (id <= 0 || senders.lastOrNull() !== send || !visible()) return
        ctx.main.post {
            if (!visible() || senders.lastOrNull() !== send) return@post
            if (msg.opt("type") == "cancelCode") {
                if (active?.send === send && active?.id == id) cancel()
                return@post
            }
            if (id <= (lastId[send] ?: 0)) return@post
            lastId[send] = id
            cancel()
            val prompt = Prompt(send, id, visible, msg, expected)
            active = prompt
            try {
                prompt.open()
            } catch (_: Exception) {
                prompt.finish("cancelled")
            }
        }
    }

    private inner class Prompt(
        val send: Reply, val id: Int, val visible: () -> Boolean, msg: JSONObject, var expected: String?,
    ) {
        val epoch = when (val n = msg.opt("epoch")) {
            is Int -> n.toLong()
            is Long -> n
            else -> null
        }
        val user = ctx.session.knownUserId()
        val page = ctx.pageUrl()
        val kind = msg.opt("kind")
        val entity = msg.optString("entity")
        val service = msg.optString("service")
        val alarm = kind == "alarm"
        var close: (() -> Unit)? = null
        var unwatch: () -> Unit = {}
        var unsubscribe: () -> Unit = {}
        var unwatchToken: () -> Unit = {}

        fun live() = visible() && senders.lastOrNull() === send && ctx.pageUrl() == page &&
            ctx.haConnected() && ctx.haConnectionEpoch() == epoch &&
            ctx.session.knownUserId() == user && !ctx.scope.lookOnly

        fun validAlarm(): Boolean {
            if (!entity.startsWith("alarm_control_panel.") || !CardRouter.isEntityId(entity)) return false
            val state = ctx.store[entity] ?: return false
            val mode = AlarmModes.supported(state).find { AlarmModes.service(it) == service } ?: return false
            return state.state != "unavailable" && state.state != mode && AlarmModes.needsCode(state, mode)
        }

        fun finish(result: String) {
            if (active !== this) return
            active = null
            expected = null
            unwatch()
            unwatchToken()
            unsubscribe()
            close?.invoke()
            close = null
            if (result == "approved") approved = this
            if (senders.lastOrNull() === send) {
                send(JSONObject().put("type", "codeResult").put("id", id).put("result", result))
            }
        }

        fun open() {
            if (!live()) return finish("cancelled")
            val title: String
            val format: String?
            if (alarm) {
                if (expected != null || !validAlarm()) return finish("cancelled")
                format = ctx.store[entity]?.attributes?.get("code_format") as? String
                title = if (service == "alarm_disarm") HaText.ui("ui.card.alarm_control_panel.disarm")
                    else HaText.ui("ui.card.alarm_control_panel.arm")
                unsubscribe = ctx.store.subscribe(entity) {
                    ctx.main.post { if (close != null && !validAlarm()) finish("cancelled") }
                }
            } else {
                if ((kind != "pin" && kind != "password") || expected.isNullOrEmpty()) return finish("cancelled")
                format = if (kind == "pin") "number" else "text"
                title = if (kind == "pin") HaText.ui("ui.dialogs.enter_code.input_label") else HaText.ui("ui.login-form.password")
            }
            unwatch = ctx.watchConnection { up -> if (!up) ctx.main.post { finish("cancelled") } }
            unwatchToken = ctx.watchToken { ctx.main.post { finish("cancelled") } }
            HaCodeDialog.ask(ctx, format, title, submitText = if (alarm) title else null,
                onCancel = { finish("cancelled") }, manageDismissal = { close = it },
                onAbandoned = { finish("cancelled") }, onCode = ::submit)
        }

        fun submit(code: String) {
            if (active !== this || close == null) return
            close = null
            if (!live()) return finish("cancelled")
            if (!alarm) return finish(if (code == expected) "approved" else "mismatch")
            if (!validAlarm()) return finish("cancelled")
            val data = JSONObject().put("entity_id", entity).put("code", code)
            try {
                ctx.callServiceThen("alarm_control_panel", service, data, null) { ok ->
                    finish(if (ok && live()) "accepted" else "failed")
                }
            } catch (_: Exception) {
                finish("failed")
            } finally {
                data.remove("code")
            }
        }
    }
}
