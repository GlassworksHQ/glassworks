/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import org.json.JSONObject

/**
 * Which panel Home Assistant's root (`/`) opens for the signed-in user, by the rule of its frontend (the same in
 * 20260930.5 to 20261223.0: `src/data/panel.ts` `getDefaultPanelUrlPath` and `getDefaultPanel`): the default the user
 * picked, else the system's, else the one an old frontend kept in the browser, else `home`; and `home` for a `lovelace`
 * without a dashboard of its own, and for a panel the user doesn't have (deleted, or for administrators only, which
 * `get_panels` leaves out for everyone else). It can be any panel: a dashboard, Energy, Map, a custom one.
 *
 * Follows both defaults on every connection, and tells [HaDashboardClient.Listener.onDefaultPanel] once Home Assistant has
 * said them and the user's panels ([check]), then on each change. A default it refuses to tell counts as none, as in its
 * frontend. The socket's thread.
 */
internal class DefaultPanel(
    private val transport: HaWsTransport,
    private val shared: SharedSubscriptions,
    private val listener: HaDashboardClient.Listener,
    private val haConfig: () -> JSONObject,
    /** This connection's panels, once it said who the user is and which panels they have. Null inside: it refused. */
    private val access: () -> Known?,
) {
    class Known(val panels: HaPanels?)

    /** [gone]: the default isn't one of the user's panels, and [path] is in its place, for good once it's [settled] (Home Assistant has started). */
    data class Answer(val path: String, val settled: Boolean, val gone: Boolean = false)

    /** One of the two defaults on this connection. */
    private class Choice(val feed: String) {
        @Volatile var known = false
        @Volatile var path: String? = null
    }

    private val user = Choice("frontend/subscribe_user_data")
    private val system = Choice("frontend/subscribe_system_data")
    @Volatile private var told: Answer? = null

    /** A connection authenticated: asked just before the panels. */
    fun follow() {
        val gen = transport.generation
        val choices = listOf(user, system)
        choices.forEach { it.known = false }
        for (choice in choices) {
            fun set(path: String?) {
                if (gen != transport.generation) return
                choice.path = path
                choice.known = true
                check()
            }
            shared.subscribeOnConnection(
                gen, JSONObject().put("type", choice.feed).put("key", "core"), onError = { set(null) },
            ) { event -> set(event.optJSONObject("value")?.opt("default_panel") as? String) }
        }
    }

    /** One of its parts may have changed: the defaults, the panels, or that Home Assistant has started. */
    fun check() {
        if (!user.known || !system.known) return
        val panels = (access() ?: return).panels
        val config = haConfig()
        val running = config.optString("state") == "RUNNING" && !config.optBoolean("recovery_mode")
        val answer = resolve(chosen(user.path, system.path) { listener.storedDefaultPanel() }, panels, running)
        if (answer == told) return
        told = answer
        listener.onDefaultPanel(answer.path, answer.settled, answer.gone)
    }

    companion object {
        /** The dashboard path of a page that opens the root before Home Assistant has said what it opens. No real path equals it. */
        const val WAITING = "\u0000root"

        /** The root cannot itself be the panel it opens. Use the same rule for live and saved answers. */
        fun validPath(path: String): Boolean =
            path.any { it != '/' && !it.isWhitespace() } && path.none { it.isISOControl() || it in "\\?#" }

        /** `getDefaultPanelUrlPath`, before the panels are looked at. [stored]: the browser's `defaultPanel`, a string in JSON. */
        fun chosen(user: String?, system: String?, stored: () -> String?): String =
            user?.takeIf(::validPath) ?: system?.takeIf(::validPath) ?: stored()?.trim('"')?.takeIf(::validPath) ?: HomeDashboardStrategy.PANEL

        /** Overview (`lovelace`) when there's nothing else to tell: the panels were refused, or have no `home`. */
        fun resolve(chosen: String, panels: HaPanels?, running: Boolean): Answer {
            val overview = HaDashboardClient.DEFAULT_DASHBOARD_PANEL
            panels ?: return Answer(overview, settled = false, gone = true)
            val there = validPath(chosen) && chosen in panels.components && (chosen != overview || panels.panel(overview)?.optJSONObject("config") != null)
            return when {
                there -> Answer(chosen, settled = true)
                HomeDashboardStrategy.PANEL in panels.components -> Answer(HomeDashboardStrategy.PANEL, running, gone = true)
                else -> Answer(overview, running, gone = true)
            }
        }
    }
}
