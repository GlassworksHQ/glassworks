/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dashboard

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
) {
    companion object {
        private val DARK = mapOf("primary-color" to "#009ac7", "accent-color" to "#ff9800", "primary-background-color" to "#111111",
            "card-background-color" to "#1c1c1c", "app-header-background-color" to "#101e24", "primary-text-color" to "#e1e1e1", "app-header-text-color" to "#e1e1e1")
        private val LIGHT = mapOf("primary-color" to "#009ac7", "accent-color" to "#ff9800", "primary-background-color" to "#fafafa",
            "card-background-color" to "#ffffff", "app-header-background-color" to "#009ac7", "primary-text-color" to "#141414", "app-header-text-color" to "#ffffff")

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
            fun color(key: String, depth: Int = 0): Int? {
                val v = value(key) ?: return null
                parse(v)?.let { return it }
                val other = VAR.matchEntire(v)?.groupValues?.get(1) ?: return null
                return if (depth > 4) null else color(other, depth + 1) ?: base[other]?.let(::parse)
            }
            fun of(key: String) = color(key) ?: parse(base.getValue(key))!!
            // apply_themes_on_element.ts: user primaryColor/accentColor apply whenever the active theme leaves that color unset.
            val themePrimary = color("primary-color")
            val themeAccent = color("accent-color")
            val userPrimary = (user?.opt("primaryColor") as? String)?.takeIf { value("primary-color") == null && !hasPrefix("ha-color-primary-") }?.let(::parse)
            val userAccent = (user?.opt("accentColor") as? String)?.takeIf { value("accent-color") == null }?.let(::parse)
            return HomeLook(
                primary = userPrimary ?: themePrimary ?: parse(base.getValue("primary-color"))!!,
                accent = userAccent ?: themeAccent ?: parse(base.getValue("accent-color"))!!,
                page = color("lovelace-background") ?: of("primary-background-color"),
                card = color("ha-card-background") ?: of("card-background-color"),
                header = of("app-header-background-color"), text = of("primary-text-color"), headerText = of("app-header-text-color"), dark = dark,
                accentChosen = themeAccent != null || userAccent != null,
            )
        }

        private val VAR = Regex("""var\(\s*--([\w-]+)\s*(?:,.*)?\)""", RegexOption.IGNORE_CASE)
        private val HEX = Regex("#([0-9a-fA-F]{3}|[0-9a-fA-F]{6})")
        private val RGB = Regex("""rgba?\((\d{1,3}),(\d{1,3}),(\d{1,3})[^)]*\)""", RegexOption.IGNORE_CASE)

        /** A plain color, opaque; null for a gradient, a picture or anything else. */
        internal fun parse(css: String): Int? {
            HEX.matchEntire(css)?.let { m ->
                val h = m.groupValues[1].let { if (it.length == 3) it.map { c -> "$c$c" }.joinToString("") else it }
                return (0xff000000 or h.toLong(16)).toInt()
            }
            val (r, g, b) = RGB.matchEntire(css.filterNot(Char::isWhitespace))?.destructured ?: return null
            return (0xff shl 24) or (r.toInt().coerceAtMost(255) shl 16) or (g.toInt().coerceAtMost(255) shl 8) or b.toInt().coerceAtMost(255)
        }
    }
}
