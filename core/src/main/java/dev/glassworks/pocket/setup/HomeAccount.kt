/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import dev.glassworks.auth.HaSocket
import dev.glassworks.auth.HaThreadClient
import dev.glassworks.auth.WsHaSocket
import org.json.JSONArray
import org.json.JSONObject

/** Who signed in, and what their Home Assistant shows them: all of it for the screens of the setup, none of it kept. */
internal class HomeAccount(
    /** What to call them: their first name, or "" when Home Assistant has none. */
    val firstName: String,
    /** The home's own name, or "". */
    val homeName: String,
    val look: HomeLook,
    /** Their own default first. Never empty. */
    val dashboards: List<Dashboard>,
) {
    /** At [at], its path. [title] "": one of Home Assistant's own, whose name is a word of its translations. */
    class Dashboard(val at: String, val title: String, val outline: DashboardOutline, val default: Boolean = false) {
        /**
         * What to open it by. Null for the default when it's one of Home Assistant's own: that's what its bare address
         * opens. One someone chose goes by its own path, since Vitro takes the bare address for the Overview.
         */
        val path get() = at.takeUnless { default && (at == HOME || at == OVERVIEW) }
    }

    companion object {
        /** Someone with more has a sidebar to find the rest in. */
        internal const val MAX_DASHBOARDS = 12

        /** A config past this gets the general outline: reading it would cost more than the picture is worth. */
        private const val MAX_CONFIG = 2 * 1024 * 1024

        /**
         * Asks the Home Assistant at [base], with [token], over one connection. Null when it didn't answer. Blocks on the
         * network. [night]: the phone is in dark mode, which Home Assistant follows unless the person chose. */
        fun ask(base: String, token: String, night: Boolean, connect: (String) -> HaSocket = { WsHaSocket.connect(it) }): HomeAccount? {
            val url = HaThreadClient.websocketUrl(base) ?: return null
            val ws = try { connect(url) } catch (_: Exception) { return null }
            try {
                if (ws.next()?.optString("type") != "auth_required") return null
                ws.send(JSONObject().put("type", "auth").put("access_token", token).toString())
                if (ws.next()?.optString("type") != "auth_ok") return null
                return Asking(ws).account(night)
            } catch (_: Exception) {
                return null
            } catch (_: StackOverflowError) {
                return null // a config nested past what the parser takes
            } finally {
                runCatching { ws.close() }
            }
        }

        private fun HaSocket.next(): JSONObject? = receive()?.let(::JSONObject)

        /** Home Assistant's own dashboards: the Home it makes up, which opens where nobody chose another, and the Overview. */
        const val HOME = "home"
        const val OVERVIEW = "lovelace"

        internal fun firstName(name: String): String = name.trim().split(Regex("\\s+")).first().take(24)
    }

    private class Asking(private val ws: HaSocket) {
        private var id = 0

        /** The answer to [message], or null when Home Assistant refused it. Throws when the connection ended. */
        private fun ask(message: JSONObject, max: Int = Int.MAX_VALUE): Any? {
            ws.send(message.put("id", ++id).toString())
            while (true) {
                val text = ws.receive() ?: throw java.io.IOException("closed")
                if (text.length > max) return null // the one message this long is the one asked for
                val m = JSONObject(text)
                if (m.optString("type") != "result" || m.optInt("id", -1) != id) continue
                return if (m.optBoolean("success")) m.opt("result") else null
            }
        }

        private fun ask(type: String, max: Int = Int.MAX_VALUE) = ask(JSONObject().put("type", type), max)
        private fun data(scope: String, key: String) =
            (ask(JSONObject().put("type", "frontend/get_" + scope + "_data").put("key", key)) as? JSONObject)?.optJSONObject("value")

        fun account(night: Boolean): HomeAccount? {
            val user = ask("auth/current_user") as? JSONObject ?: return null
            val admin = user.optBoolean("is_admin")
            val home = (ask("get_config") as? JSONObject)?.optString("location_name")?.trim().orEmpty()
            val look = HomeLook.of(ask("frontend/get_themes") as? JSONObject, data("user", "theme"), night)
            val panels = ask("get_panels") as? JSONObject ?: JSONObject()
            val default = listOf(data("user", "core"), data("system", "core")).firstNotNullOfOrNull { (it?.opt("default_panel") as? String)?.takeIf(String::isNotBlank) }
            return HomeAccount(firstName(user.optString("name")), home.take(80), look, dashboards(panels, admin, default ?: if (panels.has(HOME)) HOME else OVERVIEW))
        }

        private fun dashboards(panels: JSONObject, admin: Boolean, default: String): List<Dashboard> {
            fun lovelace(path: String) = panels.optJSONObject(path)?.takeIf { it.optString("component_name") == "lovelace" }
            fun title(path: String) = (panels.optJSONObject(path)?.opt("title") as? String).orEmpty().trim().take(60).takeIf { path != OVERVIEW && path != HOME }.orEmpty()
            // The Overview is one more once someone has made it theirs. Before that Home Assistant opens its Home in its place.
            val overview = OVERVIEW.takeIf { it != default && lovelace(it)?.optJSONObject("config") != null }
            val others = panels.keys().asSequence().filter { path ->
                val p = lovelace(path)
                p != null && path != default && path != OVERVIEW && (admin || !p.optBoolean("require_admin")) && p.opt("show_in_sidebar") != false && title(path).isNotEmpty()
            }.sortedBy { title(it).lowercase() }.take(MAX_DASHBOARDS - 1).toList()
            return (listOf(default) + listOfNotNull(overview) + others).map { at ->
                Dashboard(at, title(at), if (lovelace(at) == null) DashboardOutline.GENERIC else outline(at), default = at == default)
            }
        }

        private fun outline(path: String): DashboardOutline {
            val config = ask(JSONObject().put("type", "lovelace/config").put("url_path", if (path == OVERVIEW) JSONObject.NULL else path), MAX_CONFIG)
            return DashboardOutline.of(config as? JSONObject)
        }
    }
}

/** The colors of someone's Home Assistant theme, for the glow behind the setup and the pictures of their dashboards. Pure. */
internal class HomeLook(val primary: Int, val accent: Int, val page: Int, val card: Int, val header: Int, val text: Int, val headerText: Int, val dark: Boolean) {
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
            val theme = name?.let { themes?.optJSONObject("themes")?.optJSONObject(it) }
            // Home Assistant's rule (themes-mixin.ts): a theme with one mode is always in it, and one with none is light.
            val modes = theme?.optJSONObject("modes")
            val dark = if (theme == null) wants else if (modes?.has("dark") != true) false else if (!modes.has("light")) true else wants
            val base = if (dark) DARK else LIGHT
            val mode = modes?.optJSONObject(if (dark) "dark" else "light")
            fun value(key: String): String? = ((mode?.opt(key) ?: theme?.opt(key)) as? String)?.trim()
            fun color(key: String, depth: Int = 0): Int? {
                val v = value(key) ?: return null
                parse(v)?.let { return it }
                val other = VAR.matchEntire(v)?.groupValues?.get(1) ?: return null
                return if (depth > 4) null else color(other, depth + 1) ?: base[other]?.let(::parse)
            }
            fun of(key: String) = color(key) ?: parse(base.getValue(key))!!
            val picked = theme == null
            return HomeLook(
                primary = (user?.opt("primaryColor") as? String)?.takeIf { picked }?.let(::parse) ?: of("primary-color"),
                accent = (user?.opt("accentColor") as? String)?.takeIf { picked }?.let(::parse) ?: of("accent-color"),
                page = color("lovelace-background") ?: of("primary-background-color"),
                card = color("ha-card-background") ?: of("card-background-color"),
                header = of("app-header-background-color"), text = of("primary-text-color"), headerText = of("app-header-text-color"), dark = dark,
            )
        }

        private val VAR = Regex("""var\(\s*--([\w-]+)\s*(?:,.*)?\)""", RegexOption.IGNORE_CASE)
        private val HEX = Regex("#([0-9a-fA-F]{3}|[0-9a-fA-F]{6})")
        private val RGB = Regex("""rgba?\((\d+),(\d+),(\d+)[^)]*\)""", RegexOption.IGNORE_CASE)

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
