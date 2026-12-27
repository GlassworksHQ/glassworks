/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONObject

/**
 * HA shares the energy request between the Home panel and its overview, then drops it.
 * Give it Home's 200 ms regeneration window before drawing the other cards without it.
 * A late answer belongs only to this generation, even if the panel is opened again.
 */
internal class HomeEnergy(val connection: Int) {
    @Volatile var active = true
        private set
    private var requested = false
    private var expired = false
    private var answered = false
    private var prefs: JSONObject? = null
    private var waiting: (() -> Unit)? = null

    fun cancel() = synchronized(this) {
        active = false
        waiting = null
        prefs = null
    }

    fun start(transport: HaWsTransport, config: JSONObject): HomeEnergy? {
        if (!HomeOverviewRead.loaded(config, "energy")) return null
        synchronized(this) {
            if (!active) return null
            if (requested) return this
            requested = true
        }
        val sent = transport.request(JSONObject().put("type", "energy/get_prefs")) { response ->
            answer(response.takeIf { it.optBoolean("success") }?.optJSONObject("result"))
        }
        if (sent < 0) answer(null) else transport.schedule(WAIT_MS) {
            val resume = synchronized(this) {
                expired = true
                waiting.also { waiting = null }
            }
            resume?.invoke()
        }
        return this
    }

    private fun answer(value: JSONObject?) {
        val resume = synchronized(this) {
            if (!active) return
            prefs = value
            answered = true
            waiting.also { waiting = null }
        }
        resume?.invoke()
    }

    /** Draw outside the lock. An answer during the first draw must come after it, never before it. */
    fun receive(draw: (JSONObject?) -> Unit) {
        val ready = synchronized(this) {
            if (!active) return
            if (!answered && !expired) {
                waiting = { receive(draw) }
                return
            }
            prefs.also { prefs = null }
        }
        draw(ready)
        if (ready != null) return
        fun drawLate() {
            val late = synchronized(this) { prefs.also { prefs = null } }
            late?.let(draw)
        }
        synchronized(this) {
            if (!active) return
            if (!answered) {
                waiting = ::drawLate
                return
            }
        }
        drawLate()
    }

    private companion object {
        const val WAIT_MS = 200L
    }
}
