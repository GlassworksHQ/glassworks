/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import dev.glassworks.radio.radioText
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.keyed
import dev.glassworks.radio.RadioDefinition
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.ZigbeeStack
import dev.glassworks.radio.ui.RadioFollowUp.Request

/**
 * The radio's roles and card as typed items (#269): the twin of [RadioSettingsView], which the Manage page
 * draws. Both come from the same [RadioFollowUp.card] and [RadioFollowUp.ask], and both send the same
 * requests ([RadioDefinition.run]), so a role, the Zigbee stack and the role's buttons ask first and do the
 * same on either surface.
 *
 * Left out on purpose:
 * - The Thread dataset. It is never shown anywhere, and pasting one stays on the panel: it carries the
 *   network key, and the Manage page is plain HTTP. "Get it from Home Assistant" is the way from here.
 * - The QR codes, which are for a phone at the panel, and "How does this work?".
 *
 * Picking the role or the stack the radio already has does nothing, as tapping it on the panel does:
 * a request for the mode in effect would restart the radio for nothing.
 */
object RadioTwin {
    val ROLE: String get() = radioText("radio.role")
    val STACK: String get() = radioText("radio.stack")
    val OFF_TITLE: String get() = radioText("radio.offTitle")
    val OFF_TEXT: String get() = radioText("radio.offBody")
    val PICK: String get() = radioText("radio.pick")
    val BACKUP_TITLE: String get() = radioText("radio.backupTitle")
    val BACKUP_BUTTON: String get() = radioText("radio.backupButton")
    /** What the radio's log says a request came from. */
    const val SOURCE = "Manage page"

    /** How the twin sends a request: to [RadioDefinition.run], as the panel's card does. Tests give their own. */
    fun interface Send {
        fun send(r: Request, done: (String?) -> Unit)
    }

    /**
     * The items for the radio as it is now; none while its controller isn't running. Reading them changes
     * nothing (#269 verifier): a page that only looks writes no state.
     */
    fun items(def: RadioDefinition, send: Send = Send { r, done -> def.run(r, SOURCE, done) {} }): List<SettingsItem> {
        val f = def.readout.facts() ?: return emptyList()
        val c = RadioFollowUp.card(f, RadioFollowUp.Place.SETTINGS)
        val out = ArrayList<SettingsItem>()
        if (f.mode != RadioMode.OFF || def.choosing) out += role(def, send)
        if (f.mode == RadioMode.OFF) {
            if (!def.choosing) out += SettingsItem.Info({ OFF_TITLE }, { OFF_TEXT })
        } else {
            val health = RadioFollowUp.health(f)
            c.headline?.let { h -> out += SettingsItem.Info({ h }, { c.subline.orEmpty() }) }
            if (c.title.isNotEmpty()) out += SettingsItem.Info({ c.title }, { c.lines.joinToString(" ") })
            else c.lines.forEach { l -> out += SettingsItem.Note { l } }
            c.kv.forEach { kv -> out += SettingsItem.Info({ kv.label }, { kv.value }) }
            val state = if (health == RadioFollowUp.Health.ERROR) RadioFollowUp.statusDetail(f) else c.state
            val ok = health == RadioFollowUp.Health.RUNNING || health == RadioFollowUp.Health.JOINED
            state?.let { out += SettingsItem.Status({ it }, { ok }, { health == RadioFollowUp.Health.ERROR }) }
            c.badge?.let { b -> out += SettingsItem.Status({ b }, { f.thread?.joined == true }) }
            if (c.stackChoice) out += stack(def, f, send)
            if (RadioFollowUp.backupWaiting(f)) out += backup(def, f, send)
        }
        c.actions.forEach { a -> out += action(def, a, f, send) }
        c.note?.let { n -> out += SettingsItem.Note { n } }
        return out
    }

    /** The key of the role's item on the radio's page. */
    const val ROLE_KEY = "Role"

    /** The roles, without Off (the page's switch turns it off). A new role asks first, with the panel's words. */
    private fun role(def: RadioDefinition, send: Send) = SettingsItem.Choice(
        ROLE,
        value = { def.readout.mode().takeIf { it != RadioMode.OFF }?.id.orEmpty() },
        options = { RadioStep.OPTIONS.filter { it.mode != RadioMode.OFF && it.mode in def.supportedModes }.map { it.mode.id to RadioStep.title(it.mode) } },
        line = { id -> RadioMode.fromId(id)?.takeIf { it != RadioMode.OFF && it in def.supportedModes }?.let(RadioStep::shortName) ?: PICK },
        // Only for a role in the list: Off isn't one, so it asks nothing and is refused (#269 verifier).
        confirm = { id -> roleOf(id, def)?.let { m -> RadioFollowUp.ask(Request.Mode(m), def.readout.facts())?.confirm() } },
    ) { id, done ->
        val m = roleOf(id, def) ?: return@Choice done(radioText("radio.pickError"))
        if (m == def.readout.mode()) return@Choice done(null)
        val r = Request.Mode(m)
        if (!start(def, r)) return@Choice done(BUSY)
        sending(def, r) { send.send(r) { why -> def.twinGuard.finish(r); if (why == null) def.choosing = false; done(why) } }
    }.keyed(ROLE_KEY)

    /**
     * The backup the agent waits for before it replaces the radio's firmware (#2821), only while it waits: the
     * panel's question, with its words. Going back instead is picking the old role above.
     */
    private fun backup(def: RadioDefinition, f: RadioFollowUp.Facts, send: Send): SettingsItem.Action {
        val r = Request.Backup(f.mode, back = null) // Manage's Cancel only closes its confirmation.
        return SettingsItem.Action(
            BACKUP_TITLE, { radioText("radio.backupWait", "mode" to RadioStep.shortName(r.to)) },
            BACKUP_BUTTON, confirm = RadioFollowUp.ask(r, f)?.confirm(), needsCode = true,
        ) { done ->
            if (!start(def, r)) return@Action done(BUSY)
            sending(def, r) { send.send(r) { why -> def.twinGuard.finish(r); done(why) } }
        }
    }

    private fun roleOf(id: String, def: RadioDefinition) = RadioMode.fromId(id)?.takeIf { it != RadioMode.OFF && it in def.supportedModes }

    /** Aqara's stack or Silicon Labs', in Zigbee coordinator mode; a switch asks first. */
    private fun stack(def: RadioDefinition, f: RadioFollowUp.Facts, send: Send) = SettingsItem.Choice(
        STACK,
        value = { (def.readout.facts()?.stack ?: f.stack).id },
        options = { ZigbeeStack.entries.map { it.id to RadioFollowUp.stackTitle(it) } },
        confirm = { id -> ZigbeeStack.entries.firstOrNull { it.id == id }?.let { z -> RadioFollowUp.ask(Request.Stack(z), def.readout.facts())?.confirm() } },
    ) { id, done ->
        val z = ZigbeeStack.entries.firstOrNull { it.id == id } ?: return@Choice done(radioText("radio.pickStack"))
        if (z == def.readout.facts()?.stack) return@Choice done(null)
        val r = Request.Stack(z)
        if (!start(def, r)) return@Choice done(BUSY)
        sending(def, r) { send.send(r) { why -> def.twinGuard.finish(r); done(why) } }
    }.keyed("Zigbee stack")

    /**
     * A role's button (Join, Leave, Get it from Home Assistant). Join and Leave have no answer of their own on
     * the panel (its card follows the status), so the page answers once the radio took the request, and the
     * next request waits until the status says this one ran its course, as on the panel.
     */
    private fun action(def: RadioDefinition, a: RadioFollowUp.Action, f: RadioFollowUp.Facts, send: Send) = SettingsItem.Action(
        a.label, { if (a == RadioFollowUp.Action.THREAD_JOIN_HA) JOIN_HA_DETAIL else "" }, short(a),
        confirm = RadioFollowUp.ask(Request.Act(a), f)?.confirm(),
    ) { done ->
        val r = Request.Act(a)
        if (!start(def, r)) return@Action done(BUSY)
        var answered = false
        sending(def, r) {
            send.send(r) { why ->
                if (why != null) def.twinGuard.finish(r) // refused: nothing runs
                if (!answered) { answered = true; done(why) }
            }
        }
        if (!answered) { answered = true; done(null) }
    }.keyed(a.copyKey)

    /**
     * Sends [r] through [block]; a send that throws frees the guard at once (#269 delta verifier), and the
     * throw goes on to SettingsChange.change, which answers it in words.
     */
    private inline fun sending(def: RadioDefinition, r: Request, block: () -> Unit) {
        try { block() } catch (e: Throwable) { def.twinGuard.finish(r); throw e }
    }

    /** [r] may start: no other request runs, from here or (a mode change) the panel and Home Assistant. */
    private fun start(def: RadioDefinition, r: Request): Boolean =
        def.twinGuard.start(r, def.readout.facts()?.status.orEmpty(), pending = def.readout.controller()?.requestPending == true)

    /**
     * One radio request at a time from the Manage page, as the panel's card allows (#269 verifier): a mode or
     * stack until its answer (or [LOST_MS] without one), a role button until the status says it ran its course
     * ([RadioFollowUp.actDone]). Any thread.
     */
    class Guard(private val clock: () -> Long = android.os.SystemClock::elapsedRealtime) {
        private var running: Request? = null
        private var since = 0L
        private var before = ""

        /** Starts [r] with the radio's [status] now; false while another request runs or [pending] says one is queued. */
        @Synchronized fun start(r: Request, status: String, pending: Boolean): Boolean {
            if (pending || busy(status)) return false
            running = r; since = clock(); before = status
            return true
        }

        /** [r] answered. */
        @Synchronized fun finish(r: Request) { if (running === r) running = null }

        private fun busy(status: String): Boolean {
            val r = running ?: return false
            val waited = clock() - since
            val over = if (r is Request.Act) RadioFollowUp.actDone(r.action, status, before, waited) else waited > LOST_MS
            if (over) running = null
            return !over
        }

        companion object {
            /** A mode or stack request with no answer after this is over (the radio answers within ~25 s). */
            const val LOST_MS = 60_000L
        }
    }

    /** The button's word on the Manage page, where the row's title says the rest. */
    fun short(a: RadioFollowUp.Action): String = when (a) {
        RadioFollowUp.Action.ROUTER_JOIN -> radioText("radio.join")
        RadioFollowUp.Action.ROUTER_LEAVE, RadioFollowUp.Action.THREAD_LEAVE -> radioText("radio.leave")
        RadioFollowUp.Action.THREAD_JOIN_HA -> radioText("radio.getShort")
    }

    /** A second request while one runs, in plain words. */
    val BUSY: String get() = radioText("radio.busy")

    val JOIN_HA_DETAIL: String get() = radioText("radio.getNote")

    private fun RadioFollowUp.Ask.confirm() = SettingsItem.Confirm(title, body, button)
}
