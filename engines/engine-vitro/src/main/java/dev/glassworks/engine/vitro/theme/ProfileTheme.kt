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
        fun parse(value: JSONObject): ProfileTheme {
            // HA derives the palette and rgb-* variables from opaque hex colors.
            fun color(key: String): String? {
                val argb = ThemeResolver.parseColor(value.opt(key) as? String) ?: return null
                if (argb ushr 24 != 255) return null
                return "#" + (argb and 0xffffff).toString(16).padStart(6, '0')
            }
            return ProfileTheme(
                (value.opt("theme") as? String)?.trim()?.takeIf { it.isNotEmpty() && it != "Backend-selected" },
                value.opt("dark") as? Boolean, color("primaryColor"), color("accentColor"),
            )
        }
    }
}
