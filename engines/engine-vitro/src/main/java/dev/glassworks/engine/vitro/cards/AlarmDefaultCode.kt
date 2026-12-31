/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.isOffline
import dev.glassworks.engine.vitro.ui.REGISTRY_WAIT_MS
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import java.util.WeakHashMap

/**
 * Whether the alarm [entityId] has a default code in Home Assistant (`options.alarm_control_panel.default_code` of its
 * registry entry), as hui-alarm-panel-card reads it (frontend 20261125.6): once when the card comes on screen, and again when
 * that entry changes, so a code stored or removed in HA shows on the card without a reload. Only that there is one is
 * kept, never the code. [changed] runs on the main thread when the answer is another one. Main thread only.
 *
 * Someone may need the keypad to disarm: it's there unless HA has said there's a default code. A lookup that is on its
 * way, slow, refused or never answered leaves it, or brings it back.
 */
internal class AlarmDefaultCode(private val ctx: VitroCardContext, private val entityId: String, private val changed: () -> Unit) {
    /**
     * HA said there is a default code. It starts from the last answer another card of this alarm got, so the keypad doesn't
     * come and go with each page. Each card keeps its own: one shared answer would leave the others nothing to notice.
     */
    var stored: Boolean = answers[ctx.store]?.get(entityId) == true
        private set

    private var request = 0

    /** The "yes" from before isn't confirmed in time: it no longer hides the keypad. */
    private val tooSlow = Runnable {
        waiting = false
        set(false)
    }
    private var waiting = false
    private var scoped = false

    private fun awaitConfirmation() {
        // A reconnect or another lookup must not postpone an already running deadline.
        if (waiting && scoped) return
        ctx.main.removeCallbacks(tooSlow)
        waiting = true
        ctx.main.postDelayed(tooSlow, ALARM_DEFAULT_WAIT_MS)
    }

    private fun stopWaiting() {
        ctx.main.removeCallbacks(tooSlow)
        waiting = false
    }

    /** Asks now and follows the entry until the returned handle is called. */
    fun follow(): () -> Unit {
        var active = true
        scoped = HaRelease.hasReported(HaChange.REGISTRY_STREAMS, ctx.haConfig())
        awaitConfirmation()
        val stop = ctx.session.entityRegistryEntries.alarmDefaults.watch(listOf(entityId), { entries ->
            stopWaiting()
            set(entries[entityId] == true)
        }, ::followLegacy)
        val connection = ctx.watchConnection { up ->
            ctx.main.post {
                if (!active) return@post
                if (!up && scoped) {
                    // Ignore an outstanding lookup on the old connection, even if it answers late.
                    if (request > 0) request = ++requests
                    awaitConfirmation()
                } else if (up && request > 0) ask()
            }
        }
        return {
            active = false
            stopWaiting()
            connection()
            stop()
        }
    }

    private fun followLegacy(): () -> Unit {
        ask()
        val message = JSONObject().put("type", "subscribe_events").put("event_type", "entity_registry_updated")
        val events = ctx.subscribeWs(message, { event ->
            if ((event.optJSONObject("data") ?: event).opt("entity_id") == entityId) ctx.main.post { if (request > 0) ask() }
        }, { _ -> })
        return {
            request = 0
            events()
        }
    }

    private fun ask() {
        val mine = ++requests
        request = mine
        awaitConfirmation()
        lookupAlarmDefault(ctx, entityId) { stored ->
            if (mine != request || (scoped && stored == null)) return@lookupAlarmDefault
            stopWaiting()
            if (stored != null) set(stored)
        }
    }

    private fun set(yes: Boolean) {
        answers.getOrPut(ctx.store) { HashMap() }[entityId] = yes
        if (stored == yes) return
        stored = yes
        changed()
    }

    private companion object {
        val answers = WeakHashMap<EntityStore, HashMap<String, Boolean>>()
        var requests = 0
    }
}

/** How long to wait before showing the keypad when Home Assistant has not answered. */
internal const val ALARM_DEFAULT_WAIT_MS = REGISTRY_WAIT_MS

/** Only the presence of a default leaves the callback. Null means the connection went away. */
internal fun lookupAlarmDefault(ctx: VitroCardContext, entityId: String, answer: (Boolean?) -> Unit) {
    ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", entityId)) { ok, result, error ->
        val options = (result as? JSONObject).takeIf { ok }?.optJSONObject("options")
        val code = options?.optJSONObject("alarm_control_panel")?.opt("default_code") as? String
        val stored = if (!ok && error.isOffline()) null else !code.isNullOrEmpty()
        ctx.main.post { answer(stored) }
    }
}
