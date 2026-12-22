/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.fallbackReason
import org.json.JSONObject

/**
 * A dashboard HA's frontend draws because Vitro couldn't, looked at again once someone edits it (HA's `lovelace_updated`,
 * #3454): when Vitro can draw it now, it takes the page back by itself. Its config is read first, with HA's page still up,
 * so a dashboard that is still HA's never leaves the screen.
 *
 * Someone's work in HA's page is never interrupted. HA's editors and dialogs aren't always in the address (Take control
 * saves before it opens the editor, a strategy dashboard's YAML editor never says so), so the page itself has to say that
 * nothing is open ([idle]). A page that doesn't say so keeps the panel.
 *
 * An edit stays to be looked at until Vitro took the page or its config says it's still HA's: not when its config can't be
 * read, or the page moves on meanwhile. Main thread.
 */
internal class EditedDashboards(
    /** Where HA's page is now, or null while the native view is in front. */
    private val at: () -> String?,
    /** Whether a URL is one of this Home Assistant's dashboards, and the user isn't there for one of HA's own actions (the pencil). */
    private val mine: (url: String) -> Boolean,
    private val fetch: (path: String?, done: (DashboardConfig?) -> Unit) -> Unit,
    /** Whether Vitro draws what a URL opens, with that config. */
    private val draws: (url: String, config: DashboardConfig) -> Boolean,
    /** Runs something after that many ms. */
    private val later: (ms: Long, run: () -> Unit) -> Unit,
    /** Asks HA's page to say once nothing is open in it: [idle]. */
    private val whenIdle: () -> Unit,
    /** Edited while the native view is up: the next visit asks Vitro again, whatever it couldn't draw before. */
    private val again: (path: String?) -> Unit,
    private val takeBack: (url: String) -> Unit,
) {
    private val edited = HashSet<String?>()
    private var asked = 0
    private var failures = 0
    /** The dashboard Vitro can draw now, while HA's page hasn't said it can go. */
    private var drawable: Path? = null

    /** HA saved the dashboard at [path] (null: the default one). */
    fun updated(path: String?) {
        if (at() == null) return again(path)
        edited += path
        look()
    }

    /**
     * The connection is back: an edit made while it was down was never heard of. A dashboard whose config HA had [failed] to
     * give goes back to Vitro whatever it says now (its client tries more than once), when HA's page can go.
     */
    fun reconnected(failed: Boolean) {
        val path = here() ?: return
        edited += path.value
        if (!failed) return look()
        asked++
        drawable = path
        whenIdle()
    }

    /** HA's page moved, or is up. */
    fun look() {
        failures = 0
        read()
    }

    private fun read() {
        val path = here()?.takeIf { it.value in edited } ?: return
        val turn = ++asked
        drawable = null
        fetch(path.value) { config ->
            if (turn != asked || here() != path) return@fetch
            if (config == null) {
                // HA is busy or starting: again by itself, a few times, then as the page next moves.
                RETRY_MS.getOrNull(failures++)?.let { ms -> later(ms) { if (turn == asked) read() } }
                return@fetch
            }
            if (at()?.let { draws(it, config) } == true) {
                drawable = path
                whenIdle()
            } else {
                edited -= path.value
            }
        }
    }

    /** HA's page says nothing of the user's is open in it, as asked. */
    fun idle() {
        val path = drawable ?: return
        val url = at()
        if (url == null || here() != path) return
        drawable = null
        edited -= path.value
        takeBack(url)
    }

    /** Another Home Assistant or sign-in. */
    fun forget() {
        edited.clear()
        drawable = null
        asked++
    }

    private companion object {
        val RETRY_MS = longArrayOf(2_000L, 10_000L, 60_000L)
    }

    private data class Path(val value: String?)

    /** The dashboard HA's page shows, or null while it's no time to look: not in front, not ours, or something open over it. */
    private fun here(): Path? = at()?.takeIf { mine(it) && !FallbackReturn.inFrontendWorkflow(it) }?.let { Path(LovelaceParser.parseRoute(it).first) }
}

/** The config HA has now for the dashboard at [path], or null when it gives none. [done] runs on the socket's thread. */
internal fun HaDashboardClient.readConfig(path: String?, done: (DashboardConfig?) -> Unit) {
    val msg = JSONObject().put("type", "lovelace/config").put("force", false)
    if (path != null) msg.put("url_path", path)
    callWs(msg) { ok, result, _ -> done((result as? JSONObject)?.takeIf { ok }?.let { runCatching { LovelaceParser.parseDashboard(it) }.getOrNull() }) }
}

/** Whether Vitro draws the view that [url] opens for [userId], with its dashboard's [config]. */
internal fun VitroView.drawsWith(url: String, config: DashboardConfig, userId: String?): Boolean {
    if (WebFallback.dashboardReason(config) != null) return false
    val view = config.views.getOrNull(config.viewIndex(LovelaceParser.parseRoute(url).second, userId)) ?: return false
    return fallbackReason(view) == null
}
