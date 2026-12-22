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
 * so a dashboard that is still HA's never leaves the screen. HA's editor or a dialog open over it is never interrupted:
 * the edit is looked at when that closes ([look]). Main thread.
 */
internal class EditedDashboards(
    /** Where HA's page is now, or null while the native view is in front. */
    private val at: () -> String?,
    private val fetch: (path: String?, done: (DashboardConfig?) -> Unit) -> Unit,
    /** Whether Vitro draws what a URL opens, with that config. */
    private val draws: (url: String, config: DashboardConfig) -> Boolean,
    private val takeBack: (url: String) -> Unit,
) {
    private val edited = HashSet<String?>()
    private var asked = 0

    /** HA saved the dashboard at [path] (null: the default one). */
    fun updated(path: String?) {
        edited += path
        look()
    }

    /** HA's page moved, or its editor or dialog closed. */
    fun look() {
        val path = here() ?: return
        if (!edited.remove(path.value)) return
        val mine = ++asked
        fetch(path.value) { config ->
            if (mine != asked || config == null) return@fetch
            // It moved on, or the editor opened again, meanwhile: the edit is still to be looked at.
            val url = at()
            if (url == null || here() != path) edited += path.value else if (draws(url, config)) takeBack(url)
        }
    }

    /** Another Home Assistant or sign-in. */
    fun forget() {
        edited.clear()
        asked++
    }

    private data class Path(val value: String?)

    /** The dashboard HA's page shows, or null while it's no time to look: not in front, or something open over it. */
    private fun here(): Path? = at()?.takeUnless(FallbackReturn::inFrontendWorkflow)?.let { Path(LovelaceParser.parseRoute(it).first) }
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
