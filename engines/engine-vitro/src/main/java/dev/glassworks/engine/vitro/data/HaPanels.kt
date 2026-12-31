/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.model.DashboardSummary
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.StrategyPanels
import org.json.JSONArray
import org.json.JSONObject

/**
 * The url paths of the panels HA's frontend may route to for this user, from `get_panels` on this connection, each
 * with its `component_name` (`lovelace` for a dashboard, the only panels `lovelace/config` is for; `light`, `home`, …
 * draw themselves). HA leaves out an admin-only one for anyone but an administrator, with `frontend/update_panel`'s
 * `require_admin` override applied, which `lovelace/dashboards/list` doesn't see. Keep titles and routing from the same answer.
 */
internal class HaPanels private constructor(
    val components: Map<String, String>,
    val titles: Map<String, String>,
    val yaml: Set<String>,
    val sidebar: List<SidebarPanel>,
    private val answer: JSONObject,
) {
    /** What Home Assistant says of the panel at [path]. */
    fun panel(path: String): JSONObject? = answer.optJSONObject(path)

    private fun key(path: String?) = path.orEmpty().ifEmpty { HaDashboardClient.DEFAULT_DASHBOARD_PANEL }
    fun yamlDashboard(path: String?) = key(path) in yaml
    fun panelTitle(path: String?) = titles[key(path)]

    /** Whether this user may open Home Assistant's own panel at [path], and it is that one. */
    fun allowsPanel(path: String, admin: Boolean) = components[path] == path &&
        (admin || panel(path)?.optBoolean("require_admin") != true)

    /** Only dashboards have lovelace/config. Home and its summaries have their own strategy routes. */
    fun frontendPanel(url: String): Boolean {
        val path = LovelaceParser.parseRoute(url).first ?: return false
        if (path == HomeDashboardStrategy.PANEL || path in StrategyPanels.ALL || path == "history" || path == "logbook") return false
        val component = components[path] ?: return false
        if ((path == "todo" || path == "calendar") && component == path) return false
        return component.isNotEmpty() && component != "lovelace"
    }

    companion object {
        /** Named Lovelace routes. Overview and the panels HA generates have their own rules for a missing config. */
        fun namedDashboard(path: String?) = !path.isNullOrEmpty() && path != HaDashboardClient.DEFAULT_DASHBOARD_PANEL &&
            path != HomeDashboardStrategy.PANEL && path !in StrategyPanels.ALL

        /** The dashboard select's list, before applying the user's panel overrides. */
        fun dashboards(list: JSONArray): List<DashboardSummary> = (0 until list.length()).mapNotNull { i ->
            val d = list.optJSONObject(i) ?: return@mapNotNull null
            val path = d.optString("url_path", "").ifEmpty { return@mapNotNull null }
            DashboardSummary(
                urlPath = path,
                title = d.optString("title", path),
                icon = d.optString("icon", "").ifEmpty { null },
                requireAdmin = d.optBoolean("require_admin", false),
            )
        }

        fun parse(response: JSONObject): HaPanels? {
            if (!response.optBoolean("success", false)) return null
            val result = response.optJSONObject("result") ?: return null
            val components = mutableMapOf<String, String>()
            val titles = mutableMapOf<String, String>()
            val yaml = mutableSetOf<String>()
            val sidebar = mutableListOf<SidebarPanel>()
            for (path in result.keys()) {
                val panel = result.optJSONObject(path)
                if (panel != null) SidebarPanel.of(path, panel)?.let(sidebar::add)
                components[path] = panel?.optString("component_name").orEmpty()
                if (panel?.optJSONObject("config")?.optString("mode") == "yaml") yaml += path
                if (panel != null && !panel.isNull("title")) {
                    panel.optString("title").takeIf { it.isNotEmpty() }?.let { titles[path] = it }
                }
            }
            return HaPanels(components, titles, yaml, sidebar, result)
        }
    }
}

/**
 * HA's frontend routes only to the user's panels. An admin may read any dashboard. If HA refused
 * get_panels, a member can open Overview and HA's frontend decides for any other dashboard.
 */
internal fun HaPanels?.mayOpenDashboard(path: String?, admin: Boolean): Boolean {
    if (admin) return true
    val key = path.orEmpty().ifEmpty { HaDashboardClient.DEFAULT_DASHBOARD_PANEL }
    return if (this == null) key == HaDashboardClient.DEFAULT_DASHBOARD_PANEL else key in components
}

/** A panel must belong to this user on the current connection. */
internal fun HaDashboardClient?.panelListed(path: String): Boolean {
    if (this == null || !accessKnown()) return false
    if (path == "todo" || path == "calendar" || path == "media-browser") return panels()?.allowsPanel(path, currentUser.optBoolean("is_admin")) == true
    return !StrategyPanels.unlisted(path, panels()?.components)
}
