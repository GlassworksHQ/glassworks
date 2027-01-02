/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.model.EnergyPanel
import org.json.JSONObject

/**
 * `hass.config` on one connection, as home-assistant-js-websocket's `subscribeConfig` keeps it: `get_config`, and
 * again on every `core_config_updated` (Home Assistant fires it once it has started, and when its core
 * config is edited). A read Home Assistant refuses changes nothing: the last good config stays, and the next event or
 * connection reads it again.
 *
 * Both callbacks run on the socket's thread: [onRunning] after each answer that says Home Assistant isn't [starting], and
 * [onLoaded] with each component it loads while it is.
 */
internal class HaCoreConfig(private val onRunning: () -> Unit = {}, private val onLoaded: (component: String) -> Unit = {}) {
    /** Most panels keep the last good config. Energy must wait for this connection's answer before it can route. */
    val current: JSONObject get() = read ?: before
    private var ask: () -> Unit = {}
    @Volatile private var read: JSONObject? = null
    @Volatile private var before = JSONObject()

    /** The release this server last gave. */
    @Volatile private var release = ""

    @Volatile var answer: JSONObject? = null
        private set

    /**
     * Home Assistant is still starting, as far as this connection knows: it answers before every integration is loaded
     * (bootstrap.py: `frontend` in stage 0). One that hasn't answered yet may be; one that doesn't say has started.
     */
    val starting: Boolean get() = answer.let { it == null || it.optString("state", "RUNNING") != "RUNNING" }

    /** Recovery mode skips registration indefinitely. Keep an open dashboard, but let a cold start show HA's recovery card. */
    fun dashboardsPending(drawn: Boolean) = starting || drawn && current.optBoolean("recovery_mode")

    /** How often Home Assistant has started on a connection that knew it was starting: what was read before may lack what came last. */
    @Volatile var starts = 0
        private set

    /** Home Assistant's `component_loaded`, which its frontend's `subscribeConfig` follows too. */
    fun componentLoaded(component: String) {
        if (!starting) return
        // Energy's page waits for its config, which has it from now on (setup.py). Nothing else is worth an answer each.
        if (component == EnergyPanel.PANEL) ask()
        onLoaded(component)
    }

    /** `auth_ok`'s release: known before anything is asked, so nothing is drawn for another one first. */
    fun signedIn(version: String) {
        if (version.isNotEmpty()) release = version
        before = resolved(JSONObject())
        // Home Assistant may have been updated since: its last config stays until the new one is in, but not its release.
        read?.takeIf { version.isNotEmpty() && HaRelease.knownVersion(it) != version }?.let { last ->
            read = HaRelease.KnownRelease(version, last).apply { if (has("version")) put("version", version) }
        }
    }

    /** [config], with the release known already when it doesn't say one itself: an answer without it takes none away. */
    private fun resolved(config: JSONObject): JSONObject {
        HaRelease.knownVersion(config)?.let {
            release = it
            return config
        }
        return if (release.isEmpty()) config else HaRelease.KnownRelease(release, config)
    }

    /** A null [answer] is pending. A refusal answers with an empty config and leaves [current] intact. */
    fun follow(transport: HaWsTransport, onConfig: (JSONObject?) -> Unit) {
        answer = null
        ask = {
            transport.request(JSONObject().put("type", "get_config")) { res ->
                if (HaDashboardClient.isTransportError(res)) return@request
                val config = res.takeIf { it.optBoolean("success") }?.optJSONObject("result")?.let(::resolved)
                if (config != null) read = config
                val began = answer != null && starting
                answer = config ?: resolved(JSONObject())
                if (began && !starting) starts++
                onConfig(config)
                if (!starting) onRunning()
            }
        }
        // Its changes first: one that comes right after the first answer, such as Home Assistant's start, isn't missed.
        transport.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", "core_config_updated")) { _ -> ask() }
        ask()
    }

    companion object {
        /**
         * Whether [before] and [after] carry the same `unit_system` (so no entity-bound unit changed).
         * A missing `unit_system` (warm start before `get_config`) is treated as HA's metric defaults that cards already
         * draw with (`°C`, `km`, `km/h` or `m/s`, `mm`, `hPa` or `Pa`), so a metric home does not rebind every card.
         */
        fun sameUnitSystem(before: JSONObject?, after: JSONObject): Boolean {
            val a = before?.optJSONObject("unit_system")
            val b = after.optJSONObject("unit_system")
            if (a == null && b == null) return true
            if (a == null) return isMetricDefaults(b!!)
            if (b == null) return isMetricDefaults(a)
            if (a.length() != b.length()) return false
            val keys = a.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (a.optString(k, "") != b.optString(k, "")) return false
            }
            return true
        }

        private fun isMetricDefaults(u: JSONObject): Boolean {
            fun ok(key: String, a: String, b: String = a): Boolean {
                val v = if (u.isNull(key)) "" else u.optString(key, "")
                return v.isEmpty() || v == a || v == b
            }
            return ok("temperature", "°C") &&
                ok("length", "km") &&
                ok("wind_speed", "km/h", "m/s") &&
                ok("precipitation", "mm") &&
                ok("accumulated_precipitation", "mm") &&
                ok("pressure", "hPa", "hPa".drop(1))
        }
    }
}
