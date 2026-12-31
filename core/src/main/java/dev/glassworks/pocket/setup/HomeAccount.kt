/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import dev.glassworks.auth.HaSocket
import dev.glassworks.auth.HaThreadClient
import dev.glassworks.auth.WsHaSocket
import dev.glassworks.dashboard.DashboardOutline
import dev.glassworks.dashboard.HomeDashboards
import dev.glassworks.dashboard.HomeLook
import dev.glassworks.dashboard.HomeScreen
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
         * network. */
        fun ask(base: String, token: String, screen: HomeScreen, connect: (String) -> HaSocket = { WsHaSocket.connect(it) }): HomeAccount? {
            val url = HaThreadClient.websocketUrl(base) ?: return null
            val ws = try { connect(url) } catch (_: Exception) { return null }
            try {
                if (ws.next()?.optString("type") != "auth_required") return null
                ws.send(JSONObject().put("type", "auth").put("access_token", token).toString())
                if (ws.next()?.optString("type") != "auth_ok") return null
                return Asking(ws).account(screen)
            } catch (_: Exception) {
                return null
            } catch (_: StackOverflowError) {
                return null // a config nested past what the parser takes
            } finally {
                runCatching { ws.close() }
            }
        }

        private fun HaSocket.next(): JSONObject? = receive()?.let(::JSONObject)

        const val HOME = HomeDashboards.HOME
        const val OVERVIEW = HomeDashboards.OVERVIEW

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

        fun account(screen: HomeScreen): HomeAccount? {
            fun ask(type: String) = ask(JSONObject().put("type", type)) as? JSONObject
            val user = ask("auth/current_user") ?: return null
            val home = ask("get_config")?.optString("location_name")?.trim().orEmpty()
            val panels = ask("get_panels") ?: JSONObject()
            val all = HomeDashboards(user, panels, screen) { m -> ask(m, if (m.optString("type") == "lovelace/config") MAX_CONFIG else Int.MAX_VALUE) }
            return HomeAccount(firstName(user.optString("name")), home.take(80), all.look(), dashboards(panels, all))
        }

        private fun dashboards(panels: JSONObject, all: HomeDashboards): List<Dashboard> {
            val default = all.default
            // The Overview is one more once someone has made it theirs.
            val overview = OVERVIEW.takeIf { it != default && all.overviewIsOwn }
            val others = panels.keys().asSequence().filter { path ->
                path != default && path != OVERVIEW && all.title(path).isNotEmpty() && all.lovelace(path)?.let { it.opt("show_in_sidebar") != false } == true
            }.sortedBy { all.title(it).lowercase() }.take(MAX_DASHBOARDS - 1).toList()
            return (listOf(default) + listOfNotNull(overview) + others).map { at -> Dashboard(at, all.title(at), all.outline(at), default = at == default) }
        }
    }
}
