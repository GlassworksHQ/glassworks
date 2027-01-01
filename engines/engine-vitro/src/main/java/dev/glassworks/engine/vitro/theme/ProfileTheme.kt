/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import dev.glassworks.theme.Themes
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
        // themes-mixin.ts:101-113. These colors belong to the current server state, never the saved profile.
        internal fun warning(config: JSONObject): ProfileTheme? = when {
            config.optBoolean("recovery_mode") -> ProfileTheme("default", null, "#db4437", "#ffca28")
            config.optBoolean("safe_mode") -> ProfileTheme("default", null, "#e48629", "#db4437")
            else -> null
        }

        fun parse(value: JSONObject): ProfileTheme {
            // Keep CSS alpha on the color itself. HA drops it only for the palette, tint and rgb-* values.
            fun color(key: String): String? {
                val argb = ThemeResolver.parseColor(value.opt(key) as? String) ?: return null
                val rgb = "#" + (argb and 0xffffff).toString(16).padStart(6, '0')
                val alpha = argb ushr 24
                return if (alpha == 255) rgb else rgb + alpha.toString(16).padStart(2, '0')
            }
            return ProfileTheme(
                (value.opt("theme") as? String)?.trim()?.takeIf { it.isNotEmpty() && it != "Backend-selected" },
                value.opt("dark") as? Boolean, color("primaryColor"), color("accentColor"),
            )
        }
    }
}

internal fun ThemeCatalog.hostThemeMessage(theme: ResolvedTheme): JSONObject {
    // HA leaves the color scheme open for modeless themes (themes-mixin.ts:158-170).
    // Keep HA's darkMode for cards, but let overlays follow the same ground as Themes.ha.
    val definition = themes[theme.name]
    val overlayDark = if (theme.name != "default" && definition != null && !definition.hasLight && !definition.hasDark) {
        Themes.Palette(theme.primaryColor, theme.accentColor, theme.backgroundColor).darkGround
    } else theme.dark
    return JSONObject()
        .put("type", "haTheme")
        .put("dark", overlayDark)
        .put("primary", theme.hex(theme.primaryColor))
        .put("accent", theme.hex(theme.accentColor))
        .put("background", theme.hex(theme.backgroundColor))
        .put("accentChosen", "accent-color" in theme.themeDeclared)
}
