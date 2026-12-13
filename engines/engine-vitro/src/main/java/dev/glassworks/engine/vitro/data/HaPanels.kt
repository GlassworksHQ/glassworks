/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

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
) {
    private fun key(path: String?) = path.orEmpty().ifEmpty { HaDashboardClient.DEFAULT_DASHBOARD_PANEL }
    fun yamlDashboard(path: String?) = key(path) in yaml
    fun panelTitle(path: String?) = titles[key(path)]

    companion object {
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
            return HaPanels(components, titles, yaml, sidebar)
        }
    }
}
