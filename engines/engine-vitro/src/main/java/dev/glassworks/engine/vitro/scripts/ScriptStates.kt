/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.scripts

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * [store]'s states as a script sees them: Home Assistant's, without what opens something. A camera's `access_token`, a picture's signed
 * address and the like are named in `withheld` instead, and so is what Vitro doesn't keep: a script that reads one goes to a browser
 * (engines/engine-vitro-scripts), rather than working with `undefined`.
 */
internal class ScriptStates(private val store: EntityStore) : CardStates {
    override fun state(id: String): ByteArray? = store[id]?.let { json(it).toString().toByteArray() }
    override fun ids(): List<String> = store.orderedIds().also { listed = it.size }

    /** How many there were when a script last asked for all. Any thread. */
    @Volatile var listed = 0
        private set

    companion object {
        fun json(s: EntityState): JSONObject {
            val out = s.toHassJson()
            val attributes = out.getJSONObject("attributes")
            val kept = s.attributes.filter { (name, value) -> SECRET_NAME.containsMatchIn(name) || opens(value) }.keys
            kept.forEach(attributes::remove)
            val missing = listOf("last_changed", "last_updated").filterNot(out::has).toMutableList()
            missing += "context"
            if (opens(s.state)) { out.remove("state"); missing += "state" }
            return out.put("withheld", JSONObject().put("state", JSONArray(missing)).put("attributes", JSONArray(kept)))
        }

        private fun opens(value: Any?): Boolean = when (value) {
            is String -> SECRET_VALUE.containsMatchIn(value)
            is Map<*, *> -> value.any { (k, v) -> SECRET_NAME.containsMatchIn(k.toString()) || opens(v) }
            is List<*> -> value.any(::opens)
            else -> false
        }

        private val SECRET_NAME = Regex("""token|passw|secret|credential|(api|private|local|encryption|bind|access)_?key|auth(?!or)|webhook|^codes?$|(pass|pin|user|alarm|door|lock|unlock|gate|access|entry|master|guest|disarm|security|pairing|setup)_?codes?$|(^|_)(pin|psk)(_|$)""", RegexOption.IGNORE_CASE)

        /** An address with a key or a signature in it, or with a user and a password; a webhook's; the text of a Wi-Fi network's QR code. */
        private val SECRET_VALUE = Regex("""[?&;]([\w-]*(token|signature)|authsig|sig|auth|key|api_?key|password|pwd)=|://[^/\s:@]+:[^/\s@]+@|/api/webhook/|\bWIFI:[STPH]:""", RegexOption.IGNORE_CASE)
    }
}
