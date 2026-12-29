/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Follows the Security panel's settings (`security` system data: its alerts and favorites) while the page is open. A new
 * connection starts the page again ([GeneratedDashboards.start]), and this with it. HA's own page reads them once, when it opens. A wall panel can stay on this page for
 * weeks, so an alert somebody adds on their phone has to reach it.
 */
internal class SecurityWatch(private val transport: HaWsTransport) {
    private class Sub(val connection: Int) { var id = -1 }

    private var sub: Sub? = null

    /** Asked after each generation: the first one subscribes, until [stop]. [changed] hears each value while [live] holds. */
    fun follow(live: () -> Boolean, changed: (Any?) -> Unit) {
        val mine = synchronized(this) {
            if (sub != null) return
            Sub(transport.generation).also { sub = it }
        }
        val message = JSONObject().put("type", "frontend/subscribe_system_data").put("key", "security")
        val id = transport.subscribe(message, mine.connection) { ev -> if (live()) changed(ev.opt("value")) }
        val keep = live()
        val late = synchronized(this) {
            mine.id = id
            if (sub === mine && (id < 0 || !keep)) sub = null
            sub !== mine
        }
        if (late) end(mine)
    }

    fun stop() {
        synchronized(this) { sub.also { sub = null } }?.let(::end)
    }

    /** A subscription of an earlier connection went with it. */
    private fun end(old: Sub) {
        if (old.id >= 0 && old.connection == transport.generation) transport.unsubscribe(old.id)
    }
}

/**
 * The `security` system data a panel has (`ha-panel-home`'s `_securityConfig`), as last read or sent: an event that
 * brings the same is no change (HA's `deepEqual`). [GeneratedDashboards] holds its lock around every call.
 */
internal class SecuritySettings {
    private var seen: Any? = UNREAD
    private var value: JSONObject? = null

    fun clear() {
        seen = UNREAD
        value = null
    }

    /** Whether [sent] differs from what the panel has. It's what the panel has from now on. `value || {}`, as HA takes it. */
    fun changed(sent: Any?): Boolean {
        val effective = sent.takeUnless { it == null || it == JSONObject.NULL || it == false || it == "" || it == 0 } ?: JSONObject()
        val now = jsonContent(effective)
        if (now == seen) return false
        // Before the first read settles: record the event's value. A successful read brings this value or newer, and a
        // failed one falls back to it ([readFailed]).
        val first = seen === UNREAD
        seen = now
        value = effective as? JSONObject
        return !first
    }

    /**
     * Home Assistant refused the read (the connection is still up): `{}` when nothing was sent yet, as HA's
     * `_loadConfig` has it, so a later event with alerts is a change. What this generation uses.
     */
    fun readFailed(): JSONObject {
        if (seen === UNREAD) changed(null)
        return value ?: JSONObject()
    }

    private companion object {
        /** [seen] before the panel has read them. */
        val UNREAD = Any()
    }
}

/** [v] compared by content: objects as maps (no key order), lists as lists, numbers by value. */
internal fun jsonContent(v: Any?): Any? = when (v) {
    is JSONObject -> v.keys().asSequence().toList().associateWith { jsonContent(v.opt(it)) }
    is JSONArray -> (0 until v.length()).map { jsonContent(v.opt(it)) }
    JSONObject.NULL -> null
    is Number -> v.toDouble()
    else -> v
}

/** The code of an answer Home Assistant refused. */
internal fun errorCode(answer: JSONObject): String =
    answer.optJSONObject("error")?.optString("code", "").orEmpty().ifEmpty { "unknown_error" }
