/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import java.util.WeakHashMap

/**
 * Whether the alarm [entityId] has a default code in Home Assistant (`options.alarm_control_panel.default_code` of its
 * registry entry), as hui-alarm-panel-card reads it (frontend 20261125.6): once when the card comes on screen, and again when
 * that entry changes, so a code stored or removed in HA shows on the card without a reload. Only that there is one is
 * kept, never the code. [changed] runs on the main thread when the answer is another one. Main thread only.
 */
internal class AlarmDefaultCode(private val ctx: VitroCardContext, private val entityId: String, private val changed: () -> Unit) {
    /** Whether there is one: the last answer any of this page's cards got, null before the first. */
    val stored: Boolean? get() = answers[ctx.store]?.get(entityId)

    /** The first answer is on its way: the card holds the keypad's place without showing it, so it never comes and goes. */
    val waiting: Boolean get() = stored == null && !gaveUp

    private var gaveUp = false
    private var request = 0

    private val giveUp = Runnable {
        if (!waiting) return@Runnable
        gaveUp = true
        changed()
    }

    /** Asks now and follows the entry until the returned handle is called. */
    fun follow(): () -> Unit {
        ask()
        if (waiting) ctx.main.postDelayed(giveUp, WAIT_MS)
        val message = JSONObject().put("type", "subscribe_events").put("event_type", "entity_registry_updated")
        val events = ctx.subscribeWs(message, { event ->
            if ((event.optJSONObject("data") ?: event).opt("entity_id") == entityId) ctx.main.post { if (request > 0) ask() }
        }, { _ -> })
        // The subscription comes back by itself after a reconnect, but not what happened in between.
        val connection = ctx.watchConnection { up -> if (up) ctx.main.post { if (request > 0) ask() } }
        return {
            request = 0
            ctx.main.removeCallbacks(giveUp)
            events()
            connection()
        }
    }

    private fun ask() {
        val mine = ++requests
        request = mine
        ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", entityId)) { ok, result, error ->
            val entry = (result as? JSONObject).takeIf { ok }
            val code = entry?.optJSONObject("options")?.optJSONObject("alarm_control_panel")?.opt("default_code") as? String
            val offline = error?.opt("code") == HaDashboardClient.DISCONNECTED
            ctx.main.post { if (mine == request) answered(if (entry != null) !code.isNullOrEmpty() else null, offline) }
        }
    }

    /**
     * [answer], or null for a lookup that failed. HA's card then has no entry and shows the keypad, and so does this one:
     * a "yes" kept from before could hide it from an alarm that needs its code to disarm. Only without a connection
     * ([offline]) does it stay, as nothing can be sent then and the reconnect asks again.
     */
    private fun answered(answer: Boolean?, offline: Boolean) {
        val before = stored to waiting
        if (answer != null) {
            answers.getOrPut(ctx.store) { HashMap() }[entityId] = answer
        } else {
            gaveUp = true
            if (!offline) answers[ctx.store]?.remove(entityId)
        }
        if (before != stored to waiting) changed()
    }

    private companion object {
        /** A lookup nothing answers doesn't hide the keypad for longer. */
        const val WAIT_MS = 1_500L

        val answers = WeakHashMap<EntityStore, HashMap<String, Boolean>>()
        var requests = 0
    }
}
