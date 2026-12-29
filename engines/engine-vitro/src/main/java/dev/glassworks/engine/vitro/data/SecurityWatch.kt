/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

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

/** The code of an answer Home Assistant refused. */
internal fun errorCode(answer: JSONObject): String =
    answer.optJSONObject("error")?.optString("code", "").orEmpty().ifEmpty { "unknown_error" }
