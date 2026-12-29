/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/** HA's handle-action.ts for actions that reach the panel. The page keeps the original DOM event and its callbacks. */
internal fun handleIslandAction(ctx: VitroCardContext, raw: JSONObject, msg: JSONObject, send: (JSONObject) -> Unit) {
    val entity = (msg.opt("entity") as? String)?.takeIf { it.isNotEmpty() }
    when (raw.opt("action")) {
        "toggle" -> {
            if (entity == null || !CardRouter.isEntityId(entity)) return
            confirm(ctx, ActionConfig("toggle", confirmation = ActionConfig.parseConfirmation(raw))) { ok ->
                if (!ok) return@confirm
                // toggle-entity.ts reads the state at execution. Leave it unchanged until HA answers, even on a second tap.
                val state = ctx.store[entity] ?: return@confirm
                val service = ToggleCommands.toggleAction(state.domain, state.state in ToggleCommands.STATES_OFF)
                val domain = if (state.domain == "group") "homeassistant" else state.domain
                ctx.callService(domain, service, JSONObject().put("entity_id", entity), null)
            }
        }
        "fire-dom-event" -> {
            // Reply only to the asking socket. Never interpret a card's ll-custom payload as a native Home panel event.
            val id = msg.opt("id") as? Int ?: return
            val prompt = ActionConfig.parseConfirmation(raw) ?: return
            confirm(ctx, ActionConfig("fire-dom-event", confirmation = prompt)) { ok ->
                send(JSONObject().put("type", "domConfirmation").put("id", id).put("ok", ok))
            }
        }
        "more-info", "navigate", "url", "assist", "call-service", "perform-action" ->
            ctx.performAction(ActionConfig.parse(raw), entity)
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
