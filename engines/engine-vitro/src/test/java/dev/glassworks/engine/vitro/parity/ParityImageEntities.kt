/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

/**
 * A case's `image.*` entities as Home Assistant has them: with an access token, which a card needs to ask for the
 * picture (`/api/image_proxy/<id>?token=…`). A committed reference holds no token, so the entity had no picture on the
 * PC, where HA's and the app run's have it (`withMjpegToken` in tools/vitro-parity/lib/batches.mjs adds one there).
 */
internal class ParityImageEntities {
    private val pictures = ConcurrentHashMap<String, String>()

    /** [states] (`subscribe_entities`' compressed form) with a token on each image entity whose picture is a fixture's. */
    fun withTokens(states: JSONObject): JSONObject {
        val needs = states.keys().asSequence().filter { id ->
            val s = states.optJSONObject(id)
            val a = s?.optJSONObject("a")
            // An unavailable entity has no attributes in HA, so no token either.
            id.startsWith("image.") && a != null && s.optString("s") != "unavailable" && !a.has("access_token") &&
                a.optString("entity_picture").startsWith(ParityCase.FIXTURE_PREFIX)
        }.toList()
        if (needs.isEmpty()) return states
        val out = JSONObject()
        for (id in states.keys()) out.put(id, states.get(id))
        for (id in needs) {
            val s = JSONObject(states.getJSONObject(id).toString())
            val a = s.getJSONObject("a")
            pictures[id] = a.getString("entity_picture")
            a.put("access_token", TOKEN)
            out.put(id, s)
        }
        return out
    }

    /** The fixture that [path] (`/api/image_proxy/<id>`) is the picture of, or null. */
    fun pictureAt(path: String): String? = if (path.startsWith(PROXY)) pictures[path.removePrefix(PROXY)] else null

    private companion object {
        const val PROXY = "/api/image_proxy/"
        const val TOKEN = "fixture"
    }
}
