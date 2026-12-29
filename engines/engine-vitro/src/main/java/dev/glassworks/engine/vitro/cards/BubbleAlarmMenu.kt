/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.ServiceCallFailure
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/** Bubble Card 3.4.3 components/dropdown/create.js. One opening owns its connection and its pending pick. */
internal class BubbleAlarmMenu(
    private val ctx: VitroCardContext, private val id: String, private val anchor: View,
    private val colors: BubbleColors, private val opened: (Boolean) -> Unit,
) : BubbleSubMenu {
    private val popup = HaDropdownPopup()
    private var current: Opening? = null

    override fun selectedIcon(s: EntityState) = AlarmModes.service(s.state)?.let { AlarmModes.icon(s.state) }
    override fun close() = popup.dismiss()
    override fun refresh() { current?.refresh() }

    private fun panel() = ctx.store[id]?.takeIf { it.entityId == id && !it.isUnavailable }

    override fun open() {
        if (popup.isOpen || !ctx.haConnected()) return
        val connection = ctx.connection() ?: return
        val state = panel() ?: return
        val modes = AlarmModes.supported(state)
        val opening = Opening(connection, ctx.haConnectionEpoch(), modes)
        popup.options(
            anchor, ctx.theme, modes.map { it to AlarmModes.label(it) }, state.state, colors.menu(),
            icon = AlarmModes::icon, closed = opening::dispose, keepOpen = true, pick = opening::pick,
        )
        if (popup.isOpen) {
            current = opening
            opened(true)
            opening.watch()
        }
    }

    private class Pick(val mode: String, state: EntityState) {
        private val from = state.state
        private val format = state.attributes["code_format"]
        val needsCode = AlarmModes.needsCode(state, mode)
        val numeric = format == "number"

        // Someone entering a code during the entry delay can still disarm when the siren starts.
        fun matches(s: EntityState): Boolean = s.state != mode && (mode == "disarmed" || from == s.state) &&
            format == s.attributes["code_format"] && needsCode == AlarmModes.needsCode(s, mode) &&
            mode in AlarmModes.supported(s)
    }

    private inner class Opening(val connection: Any, val epoch: Long, val modes: List<String>) {
        private var unwatch: (() -> Unit)? = null
        private var selection: Pick? = null
        private var keypad: BubbleAlarmKeypad? = null
        private var waiting: Runnable? = null
        private var sending = false
        @Volatile private var disconnected = false

        fun watch() {
            unwatch = ctx.watchConnection { up ->
                if (!up) {
                    disconnected = true
                    ctx.main.post { if (current === this) refresh() }
                }
            }
            refresh()
        }

        fun dispose() {
            current = null
            unwatch?.invoke()
            unwatch = null
            reset()
            opened(false)
        }

        private fun reset() {
            waiting?.let(ctx.main::removeCallbacks)
            waiting = null
            selection = null
            keypad?.clear()
            keypad = null
        }

        /** Called again synchronously before every send, even when a refresh is still queued. */
        private fun live(): EntityState? {
            if (current !== this || !popup.isOpen) return null
            val s = panel()
            val connected = !disconnected && ctx.haConnected() && ctx.connection() == connection && ctx.haConnectionEpoch() == epoch
            if (connected && anchor.isAttachedToWindow && s != null && selection?.matches(s) != false &&
                (selection?.mode == "disarmed" || AlarmModes.supported(s) == modes)
            ) return s
            if (connected && s?.state == selection?.mode) close() else interrupted(connected)
            return null
        }

        // Before enqueue there is no service failure from the client to explain a disappearing keypad.
        private fun interrupted(connected: Boolean) {
            val service = selection?.mode?.let(AlarmModes::service)
            if (service != null && !sending && anchor.isAttachedToWindow) {
                val message = if (connected) HaText.ui("ui.notification_toast.action_failed", "service" to "alarm_control_panel/$service")
                    else ServiceCallFailure.message("alarm_control_panel", service, null, null)
                ctx.showToast(HaToast(message, durationMs = ServiceCallFailure.TOAST_MS))
            }
            close()
        }

        fun refresh() {
            val s = live() ?: return
            popup.mark(modes.indexOf(s.state))
        }

        fun pick(mode: String) {
            // A fresh Disarm must not wait for a service reply. A submitted keypad stays locked.
            if (keypad != null || (sending && mode != "disarmed")) return
            val s = live() ?: return
            reset()
            sending = false
            if (mode == s.state || mode !in modes) return close()
            val choice = Pick(mode, s)
            selection = choice
            when {
                !choice.needsCode -> send(choice)
                !choice.numeric -> {
                    close()
                    ctx.openMoreInfo(id)
                }
                else -> {
                    val timeout = Runnable { answer(choice, false) }
                    waiting = timeout
                    ctx.main.postDelayed(timeout, ALARM_DEFAULT_WAIT_MS)
                    lookupAlarmDefault(ctx, id) { stored -> answer(choice, stored) }
                }
            }
        }

        private fun answer(choice: Pick, stored: Boolean?) {
            if (selection !== choice || waiting == null || live() == null) return
            waiting?.let(ctx.main::removeCallbacks)
            waiting = null
            if (stored == null) return interrupted(connected = false)
            if (stored) return send(choice)
            val pad = BubbleAlarmKeypad(ctx, choice.mode, colors.menu().accent, back = {
                if (selection === choice && !sending && live() != null) {
                    reset()
                    if (live() != null) popup.replaceOptions(null)
                }
            }, submit = { send(choice) })
            keypad = pad
            popup.replaceOptions(pad)
        }

        private fun send(choice: Pick) {
            if (selection !== choice || sending || live() == null) return
            val service = AlarmModes.service(choice.mode) ?: return close()
            val data = JSONObject().put("entity_id", id)
            keypad?.let { if (!it.consumeInto(data)) return }
            sending = true
            ctx.callServiceWithOutcome("alarm_control_panel", service, data, null, expectedConnection = connection) { outcome ->
                if (selection !== choice || !sending || live() == null) return@callServiceWithOutcome
                val pad = keypad
                if (pad != null && outcome == ServiceCallOutcome.REFUSED) {
                    sending = false
                    pad.refused()
                } else close()
            }
        }
    }
}
