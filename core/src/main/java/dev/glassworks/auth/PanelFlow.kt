/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import dev.glassworks.net.HttpClient
import org.json.JSONArray
import org.json.JSONObject

/** The panel's own invitation to Home Assistant. No address, identity or flow id comes from the browser. */
internal class PanelFlow(
    private val base: String,
    private val token: String,
    private val current: () -> Boolean,
    private val waiting: () -> Boolean,
    private val connect: (String) -> HaSocket = { WsHaSocket.connect(it, connectTimeoutMs = 4000, readTimeoutMs = 8000) },
    private val request: (String, String, String, JSONObject?) -> JSONObject = ::send,
) {
    data class Panel(val address: String, val port: Int, val mac: String, val name: String) {
        override fun toString() = "Panel(redacted)"
    }
    data class Offer(val discovery: String, val home: String)
    sealed class Result {
        object Added : Result()
        object Manual : Result()
        class Different(val entry: String) : Result()
    }

    fun offer(panel: Panel): Offer? = runCatching { signedIn { inspect(panel) } }.getOrNull()

    /** Only a claimed tap reaches this. A late read or cancellation still needs the same account and network. */
    fun add(panel: Panel, offered: Offer): Result = runCatching {
        signedIn {
            if (inspect(panel) != offered) return@signedIn Result.Manual
            val form = call("POST", "", JSONObject().put("handler", DOMAIN))
            val id = form.getString("flow_id")
            check(ID.matches(id) && id !in discoveries && form.getString("handler") == DOMAIN)
            var created = false
            try {
                if (!form.isStep("user")) return@signedIn Result.Manual
                val answer = call("POST", "/$id", JSONObject().put("host", panel.address).put("port", panel.port))
                if (answer.optString("type") != "create_entry" || answer.optString("handler") != DOMAIN ||
                    answer.optString("flow_id") != id) return@signedIn Result.Manual
                created = true
                val entry = answer.getJSONObject("result")
                check(entry.getString("domain") == DOMAIN && entry.getString("source") == "user")
                val made = entry.getString("entry_id")
                check(made !in existing)
                val saved = entries().single { it.getString("entry_id") == made }
                val expected = identity(panel.mac)
                // ConfigEntry.as_json_fragment omits unique_id. ESPHome registers the entry's MAC as
                // a device connection. Follow only the entry just returned, never a title or list position.
                val found = saved.optString("unique_id").takeIf { !saved.isNull("unique_id") && it.isNotBlank() }?.let(::identity)
                    ?: registered(made) ?: return@signedIn Result.Manual
                if (found == expected) Result.Added else Result.Different(saved.getString("title"))
            } finally {
                if (!created) runCatching { call("DELETE", "/$id") }
            }
        }
    }.getOrDefault(Result.Manual)

    private fun <T> signedIn(block: Session.() -> T): T {
        check(current() && waiting())
        val socket = connect(requireNotNull(HaThreadClient.websocketUrl(base)))
        try {
            check(JSONObject(socket.receive()!!).getString("type") == "auth_required" && current() && waiting())
            socket.send(JSONObject().put("type", "auth").put("access_token", token).toString())
            check(JSONObject(socket.receive()!!).getString("type") == "auth_ok")
            return Session(socket).block()
        } finally {
            runCatching { socket.close() }
        }
    }

    private inner class Session(val socket: HaSocket) {
        var seq = 0
        val discoveries = mutableSetOf<String>()
        val existing = mutableSetOf<String>()
        private val registry by lazy { objects("config/device_registry/list") }

        private fun ask(type: String): Any {
            val msg = JSONObject().put("type", type).put("id", ++seq)
            if (type == "config_entries/get") msg.put("domain", DOMAIN)
            check(current())
            socket.send(msg.toString())
            val answer = JSONObject(socket.receive()!!)
            check(answer.getString("type") == "result" && answer.getInt("id") == seq && answer.get("success") == true)
            return answer.get("result")
        }

        private fun objects(type: String) = (ask(type) as JSONArray).let { a -> List(a.length()) { a.getJSONObject(it) } }
        fun entries() = objects("config_entries/get").filter { it.getString("domain") == DOMAIN }

        /** HA reports a loaded entry before ESPHome has registered its device. Only repeat an empty registry read. */
        fun registered(entry: String): String? {
            for (pause in listOf(0L, 250L, 750L, 2000L)) {
                if (pause > 0) Thread.sleep(pause)
                val ids = devices(entry)
                if (ids.isNotEmpty()) return ids.singleOrNull()
            }
            return null
        }

        fun devices(entry: String, rows: List<JSONObject> = objects("config/device_registry/list")): Set<String> = buildSet {
            for (device in rows) {
                val links = device.getJSONArray("config_entries")
                if ((0 until links.length()).none { links.getString(it) == entry }) continue
                val connections = device.getJSONArray("connections")
                for (i in 0 until connections.length()) {
                    val pair = connections.getJSONArray(i)
                    if (pair.getString(0) == "mac") add(identity(pair.getString(1)))
                }
            }
        }

        fun inspect(panel: Panel): Offer {
            check((ask("auth/current_user") as JSONObject).get("is_admin") == true)
            val home = (ask("get_config") as JSONObject).getString("location_name")
            check(home.isNotBlank())
            val ours = identity(panel.mac)
            for (entry in entries()) {
                val id = entry.getString("entry_id")
                existing += id
                val known = devices(id, registry)
                check(known.isNotEmpty() && ours !in known)
            }
            val discovery = objects("config_entries/flow/progress").filter {
                val id = it.getString("flow_id")
                discoveries += id
                val ctx = it.getJSONObject("context")
                it.getString("handler") == DOMAIN && ctx.getString("source") == "zeroconf" &&
                    identity(ctx.getString("unique_id")) == ours
            }.single().getString("flow_id")
            check(ID.matches(discovery))
            val form = call("GET", "/$discovery")
            check(form.getString("flow_id") == discovery && form.isStep("discovery_confirm"))
            return Offer(discovery, home)
        }
    }

    private fun JSONObject.isStep(step: String) = optString("type") == "form" && optString("handler") == DOMAIN &&
        optString("step_id") == step && (optJSONObject("errors")?.length() ?: 0) == 0

    private fun call(method: String, path: String, body: JSONObject? = null): JSONObject {
        check(current() && (method == "DELETE" || waiting()))
        return request(method, "$base/api/config/config_entries/flow$path", token, body)
    }

    companion object {
        private const val DOMAIN = "esphome"
        private val ID = Regex("[A-Za-z0-9_-]{1,80}")
        private val MAC = Regex("[0-9a-f]{12}")
        private fun identity(mac: String) = mac.replace(":", "").lowercase().also { check(MAC.matches(it)) }

        private fun send(method: String, url: String, token: String, body: JSONObject?): JSONObject {
            val response = HttpClient(connectTimeoutMs = 4000, readTimeoutMs = 8000).request(method, url,
                mapOf("Authorization" to "Bearer $token", "Content-Type" to "application/json"),
                body?.toString()?.toByteArray(), withinMs = 12_000)
            check(response.status in 200..299 && !response.tooLarge)
            return if (method == "DELETE") JSONObject() else JSONObject(String(response.body, Charsets.UTF_8))
        }
    }
}
