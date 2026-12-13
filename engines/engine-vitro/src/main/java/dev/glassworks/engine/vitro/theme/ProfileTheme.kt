/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import org.json.JSONObject

/** HA 20261125.1's ThemeSettings, from the `theme` user-data key. Missing dark follows Android. */
data class ProfileTheme(
    val name: String? = null,
    val dark: Boolean? = null,
    val primaryColor: String? = null,
    val accentColor: String? = null,
) {
    internal fun json(): JSONObject = JSONObject().put("theme", name).put("dark", dark)
        .put("primaryColor", primaryColor).put("accentColor", accentColor)

    companion object {
        private val hex = Regex("#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{6})")

        fun parse(value: JSONObject): ProfileTheme {
            fun color(key: String) = (value.opt(key) as? String)?.takeIf { hex.matches(it) }
            return ProfileTheme(
                (value.opt("theme") as? String)?.trim()?.takeIf { it.isNotEmpty() && it != "Backend-selected" },
                value.opt("dark") as? Boolean, color("primaryColor"), color("accentColor"),
            )
        }
    }
}
