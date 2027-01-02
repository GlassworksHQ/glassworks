/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsItem
import dev.glassworks.web.HttpRequest

/**
 * A form that had to wait for Home Assistant to say who's asking: where it was ([page]) and what was typed in it
 * ([values]), so the browser finds both again once it has signed in. In memory only, for one sign-in by the same person
 * ([user]), and it's only shown: nothing is sent or run until the person does it again.
 *
 * Only the fields named here are kept: never a password, a code, a PIN, a file or a question's answer. A link keeps out
 * too when it has a `?`, `#` or `@`, which can carry a token.
 */
internal class Draft private constructor(val path: String, val page: String, val values: Map<String, String>, val user: String?, val untilMs: Long) {
    /** Whether [req] opens the page this form was on. */
    fun isFor(req: HttpRequest): Boolean = req.path == page.substringBefore('?') &&
        (path != ManageOAuth.APPROVE || req.query["request"] == values["request"])

    companion object {
        private const val MAX = 2048
        private const val SCOPE = "scope."
        private const val LINK = "url"
        private val FIELDS = mapOf(
            "/settings" to setOf("section", "key", "value", "network", "pick", "user"),
            "/action/reboot" to emptySet(),
            "/security/clients/create" to setOf("name", "service"),
            ManageOAuth.APPROVE to setOf("request"),
            SHARD_LINK to setOf(LINK),
            SHARD_CATALOG to setOf(LINK),
        )

        /** The Shards page's two links ([ManageExtensions.LINK], [ManageExtensions.CATALOG]). */
        const val SHARD_LINK = "/shards/link"
        const val SHARD_CATALOG = "/shards/catalog/add"

        /** What to keep of [req], a form on [page]; null when it has nothing to bring back. */
        fun of(req: HttpRequest, page: String, user: String?, untilMs: Long): Draft? {
            val fields = FIELDS[req.path] ?: return null
            // A listed shard's button names the key and id its package must have; its link alone would lose that check.
            if (req.form.keys.any { it.startsWith("expected_") }) return null
            val values = req.form.filter { (k, v) -> (k in fields || k.startsWith(SCOPE)) && v.length <= MAX }
            if (values[LINK].orEmpty().any { it in "?#@" }) return null
            if ("value" in values && values["value"]?.trim() != SettingsItem.Action.RUN) return null
            return Draft(req.path, page, values, user, untilMs)
        }
    }
}
