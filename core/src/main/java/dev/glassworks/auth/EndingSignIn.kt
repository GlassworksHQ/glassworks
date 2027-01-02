/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import org.json.JSONArray
import org.json.JSONObject

/** A sign-in somebody signed out of, and the Home Assistant it's from by the id it announces ([haId], null if nobody knew it). */
internal class EndingSignIn(
    val auth: StoredAuth,
    val haId: String?,
    /** True for a panel-account switch's replaced administrator sign-in: keep asking slowly until HA answers. */
    val keepAsking: Boolean = false,
) {
    companion object {
        /** More than these, and the oldest go: each is a sign-out that Home Assistant never confirmed. */
        private const val MOST = 5

        /** For an id: another one is there now, and nobody knew the one before. No Home Assistant has it. */
        const val NOBODY_KNOWN = "?"

        /** Trims to [MOST] entries, dropping oldest ordinary entries before any `keepAsking` entries. */
        internal fun trim(all: List<EndingSignIn>): List<EndingSignIn> {
            var drop = all.size - MOST
            if (drop <= 0) return all
            val keep = BooleanArray(all.size) { true }
            for (i in all.indices) if (drop > 0 && !all[i].keepAsking) { keep[i] = false; drop-- }
            for (i in all.indices) if (drop > 0 && keep[i]) { keep[i] = false; drop-- }
            return all.filterIndexed { i, _ -> keep[i] }
        }

        fun write(all: List<EndingSignIn>): String = JSONArray(trim(all).map { e ->
            JSONObject()
                .put("ha_base", e.auth.haBase)
                .put("client_id", e.auth.clientId)
                .put("refresh_token", e.auth.refreshToken)
                .putOpt("ha_id", e.haId)
                .apply { if (e.keepAsking) put("keep_asking", true) }
        }).toString()

        fun read(text: String): List<EndingSignIn> = runCatching {
            val a = JSONArray(text)
            (0 until a.length()).map(a::getJSONObject).map { o ->
                EndingSignIn(
                    StoredAuth(o.getString("ha_base"), o.getString("client_id"), o.getString("refresh_token")),
                    o.optString("ha_id").ifEmpty { null },
                    keepAsking = o.optBoolean("keep_asking", false),
                )
            }
        }.getOrDefault(emptyList())
    }
}
