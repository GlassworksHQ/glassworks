/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dashboard

import dev.glassworks.theme.CssColors
import org.json.JSONObject

/** The colors of someone's Home Assistant theme, for the glow behind the setup and the pictures of their dashboards. Pure. */
data class HomeLook(
    val primary: Int,
    val accent: Int,
    val page: Int,
    val card: Int,
    val header: Int,
    val text: Int,
    val headerText: Int,
    val dark: Boolean,
    val accentChosen: Boolean? = null,
    val hasCustomColors: Boolean = false,
) {
    companion object {
        private val DARK = mapOf(
            "ha-color-primary-40" to "#009ac7", "primary-color" to "var(--ha-color-primary-40)", "accent-color" to "#ff9800",
            "primary-background-color" to "#111111", "card-background-color" to "#1c1c1c",
            "app-header-background-color" to "#101e24", "primary-text-color" to "#e1e1e1", "app-header-text-color" to "#e1e1e1",
        )
        private val LIGHT = mapOf(
            "ha-color-primary-40" to "#009ac7", "primary-color" to "var(--ha-color-primary-40)", "accent-color" to "#ff9800",
            "primary-background-color" to "#fafafa", "card-background-color" to "#ffffff",
            "app-header-background-color" to "var(--primary-color)", "primary-text-color" to "#141414", "app-header-text-color" to "#ffffff",
        )

        /** [themes]: what "frontend/get_themes" answers. [user]: the person's own choice, the user data under "theme". */
        fun of(themes: JSONObject?, user: JSONObject?, night: Boolean): HomeLook {
            val wants = user?.opt("dark") as? Boolean ?: night
            val name = listOf(user?.opt("theme"), if (wants) themes?.opt("default_dark_theme") else null, themes?.opt("default_theme"))
                .firstNotNullOfOrNull { (it as? String)?.takeIf { n -> n.isNotBlank() && n != "Backend-selected" } }
            val theme = name?.takeIf { it != "default" }?.let { themes?.optJSONObject("themes")?.optJSONObject(it) }
            // Home Assistant's rule (themes-mixin.ts): a theme with one mode is always in it, and one with none is light.
            val modes = theme?.optJSONObject("modes")
            val dark = if (theme == null) wants else if (modes?.has("dark") != true) false else if (!modes.has("light")) true else wants
            val base = if (dark) DARK else LIGHT
            val mode = modes?.optJSONObject(if (dark) "dark" else "light")
            fun value(key: String): String? = ((mode?.opt(key) ?: theme?.opt(key)) as? String)?.trim()
            fun hasPrefix(prefix: String): Boolean {
                fun has(o: JSONObject?) = o != null && o.keys().asSequence().any { it.startsWith(prefix) }
                return has(theme) || has(mode)
            }
            // apply_themes_on_element.ts: user primaryColor/accentColor apply whenever the active theme leaves that color unset.
            val userPrimary = (user?.opt("primaryColor") as? String)?.takeIf { value("primary-color") == null && !hasPrefix("ha-color-primary-") }?.let(::parse)
            val userAccent = (user?.opt("accentColor") as? String)?.takeIf { value("accent-color") == null }?.let(::parse)
            fun resolve(key: String, depth: Int = 0): Int? {
                if (key == "primary-color" && userPrimary != null) return userPrimary
                if (key == "accent-color" && userAccent != null) return userAccent
                val raw = value(key) ?: base[key] ?: return null
                parse(raw)?.let { return it }
                val other = VAR.matchEntire(raw)?.groupValues?.get(1) ?: return null
                return if (depth > 4) null else resolve(other, depth + 1)
            }
            fun themeDefined(key: String): Int? {
                val raw = value(key) ?: return null
                parse(raw)?.let { return it }
                val other = VAR.matchEntire(raw)?.groupValues?.get(1) ?: return null
                return resolve(other, 1)
            }
            fun stock(key: String): Int {
                var cur = base.getValue(key)
                repeat(5) {
                    parse(cur)?.let { return it }
                    cur = base.getValue(VAR.matchEntire(cur)!!.groupValues[1])
                }
                error("stock color loop for $key")
            }
            fun of(key: String): Int = resolve(key) ?: stock(key)
            val themePrimary = themeDefined("primary-color") ?: themeDefined("ha-color-primary-40")
            val themeAccent = themeDefined("accent-color")
            return HomeLook(
                primary = userPrimary ?: themePrimary ?: stock("ha-color-primary-40"),
                accent = userAccent ?: themeAccent ?: stock("accent-color"),
                page = themeDefined("lovelace-background") ?: of("primary-background-color"),
                card = themeDefined("ha-card-background") ?: of("card-background-color"),
                header = of("app-header-background-color"), text = of("primary-text-color"), headerText = of("app-header-text-color"), dark = dark,
                accentChosen = themeAccent != null || userAccent != null,
                hasCustomColors = userPrimary != null || userAccent != null || themePrimary != null || themeAccent != null,
            )
        }

        private val VAR = Regex("""var\(\s*--([\w-]+)\s*(?:,.*)?\)""", RegexOption.IGNORE_CASE)

        /** A plain CSS color (hex, named, rgb/hsl/hwb/color-mix), opaque; null for transparent, gradients, or anything else. */
        internal fun parse(css: String): Int? =
            CssColors.parse(css)?.takeIf { (it ushr 24) != 0 }?.let { it or 0xff000000.toInt() }
    }
}
