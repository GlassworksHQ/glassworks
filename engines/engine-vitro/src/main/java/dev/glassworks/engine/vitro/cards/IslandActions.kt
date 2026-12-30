/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.sanitizeIslandAction
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.runAction
import org.json.JSONObject

/** A kept document can outlive its dashboard view, including a detach and reattach in one layout. */
internal class IslandActions(private val ctx: VitroCardContext, private val senders: Set<(JSONObject) -> Unit>) {
    val codes = IslandCodes(ctx, senders)
    @Volatile private var visit: Any? = Any()
    var attached = true
        set(value) { field = value; visibility() }
    var shown = true
        set(value) { field = value; visibility() }

    private fun visibility() {
        if (attached && shown) {
            if (visit == null) visit = Any()
        } else if (visit != null) {
            visit = null
            codes.cancel()
            senders.forEach { it(JSONObject().put("type", "discardActions")) }
        }
    }

    private fun toast(msg: JSONObject, pressed: (Int) -> Unit) {
        val text = msg.opt("message") as? String ?: return
        val id = msg.opt("id") as? Int
        val button = msg.opt("button") as? String
        val action = if (id != null && button != null) HaToast.Action(button) { pressed(id) } else null
        ctx.showToast(HaToast(text, action, durationMs = (msg.opt("duration") as? Number)?.toLong(),
            dismissable = msg.opt("dismissable") == true))
    }

    fun receive(msg: JSONObject, send: (JSONObject) -> Unit) {
        val here = visit
        if (msg.opt("type") == "code" || msg.opt("type") == "cancelCode") {
            return codes.receive(msg, send) { here != null && visit === here }
        }
        if (here == null) return
        ctx.main.post {
            if (visit !== here) return@post
            ctx.guarded {
                val url = ctx.pageUrl()
                val approval = if (msg.has("protectedId")) {
                    codes.takeApproval(msg.opt("protectedId"), send) ?: return@guarded
                } else null
                fun current() = visit === here && ctx.pageUrl() == url && approval?.invoke() != false
                when (msg.opt("type")) {
                    "action" -> {
                        if (!current()) return@guarded
                        val raw = msg.optJSONObject("action") ?: return@guarded
                        val action = sanitizeIslandAction(raw, ctx.islandServer) ?: return@guarded
                        handleIslandAction(ctx, action, msg, send, ::current)
                    }
                    "pageControl" -> if (ctx.scope.lookOnly) ctx.scope.taps?.wake() else when (msg.opt("control")) {
                        "menu" -> ctx.session.page?.let { it.toggleMenu() }
                        "back" -> ctx.session.page?.let { it.back() }
                    }
                    "toast" -> if (!ctx.scope.lookOnly) toast(msg) { if (current()) send(decision(it, true)) }
                }
            }
        }
    }
}

private fun decision(id: Int, ok: Boolean) = JSONObject().put("type", "domConfirmation").put("id", id).put("ok", ok)

/** HA's handle-action.ts for actions that reach the panel. The page keeps the original DOM event and its callbacks. */
private fun handleIslandAction(
    ctx: VitroCardContext, raw: JSONObject, msg: JSONObject, send: (JSONObject) -> Unit, current: () -> Boolean,
) {
    val entity = (msg.opt("entity") as? String)?.takeIf { it.isNotEmpty() }
    val success = (msg.opt("success") as? String)?.takeIf { msg.has("protectedId") && it.isNotEmpty() }
    // A normalized child of a protected multi-action has no confirmation of its own.
    val receipt = msg.opt("receipt") as? Int
    fun answered(ok: Boolean) {
        if (receipt != null) send(JSONObject().put("type", "wsReply").put("id", receipt).put("ok", ok && current()))
        if (ok && success != null && current()) ctx.showToast(HaToast(success))
    }
    if (receipt != null && (ctx.scope.lookOnly || !ctx.haConnected())) return answered(false)
    when (raw.opt("action")) {
        "toggle" -> {
            if (entity == null || !CardRouter.isEntityId(entity)) return answered(false)
            confirm(ctx, ActionConfig("toggle", confirmation = ActionConfig.parseConfirmation(raw))) { ok ->
                if (!ok || !current()) return@confirm answered(false)
                // toggle-entity.ts reads the state at execution. Leave it unchanged until HA answers, even on a second tap.
                val state = ctx.store[entity] ?: return@confirm answered(false)
                val service = if (ToggleCommands.usesToggle(state.domain, ctx.haConfig())) "toggle"
                    else ToggleCommands.toggleAction(state.domain, state.state in ToggleCommands.STATES_OFF)
                val domain = if (state.domain == "group") "homeassistant" else state.domain
                val data = JSONObject().put("entity_id", entity)
                if (success == null && receipt == null) ctx.callService(domain, service, data, null)
                else ctx.callServiceThen(domain, service, data, null, ::answered)
            }
        }
        "fire-dom-event" -> {
            // Reply only to the asking socket. Never interpret a card's ll-custom payload as a native Home panel event.
            val id = msg.opt("id") as? Int ?: return
            val prompt = ActionConfig.parseConfirmation(raw) ?: return
            confirm(ctx, ActionConfig("fire-dom-event", confirmation = prompt)) { ok ->
                send(decision(id, ok && current()))
            }
        }
        "more-info", "navigate", "url", "assist", "call-service", "perform-action" -> {
            val action = ActionConfig.parse(raw)
            if (receipt == null && !msg.has("protectedId")) return ctx.performAction(action, entity)
            if (ctx.scope.lookOnly) return answered(false)
            confirm(ctx, action) { ok ->
                if (!ok || !current()) return@confirm answered(false)
                if (success == null && receipt == null) return@confirm ctx.runAction(action, entity)
                val remote = action.action == "call-service" || action.action == "perform-action"
                ctx.runAction(action, entity) { accepted ->
                    if (remote || receipt != null) answered(accepted)
                    else if (accepted && success != null) ctx.showToast(HaToast(success))
                }
            }
        }
    }
}

/** Both actions have a plain name. The page also needs to hear Cancel so it can release its callback. */
private fun confirm(ctx: VitroCardContext, action: ActionConfig, answer: (Boolean) -> Unit) {
    val prompt = action.confirmation?.takeIf(ctx::asks)
    if (ctx.scope.lookOnly && (action.action == "fire-dom-event" || prompt != null)) {
        ctx.scope.taps?.wake()
        return answer(false)
    }
    if (prompt == null) return answer(true)
    HaConfirmDialog.actionName(ctx, action) { name ->
        HaConfirmDialog.ask(
            ctx, HaConfirmDialog.words(prompt, name),
            onConfirm = { ctx.guarded { answer(true) } }, onDismiss = { answer(false) },
        )
    }
}
