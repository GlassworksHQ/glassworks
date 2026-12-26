/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import org.json.JSONArray
import org.json.JSONObject

/**
 * The single-view panels use their own view strategy. Energy generates the entire dashboard.
 * HA puts the panel title in its header (`ha-top-app-bar-fixed`). Opening it with `?historyBack`
 * from Home adds a back arrow (`goBack()`).
 * Without `historyBack` the header holds the sidebar's menu button, which Vitro doesn't draw: that page stays HA's
 * ([webOnly]).
 *
 * Vitro draws the view as a subview, whose toolbar is the panel's header ([dev.glassworks.engine.vitro.ui.subviewBackRow]
 * draws it with the header's padding, by [dev.glassworks.engine.vitro.ui.VitroView.drawnDashboard]), and whose Back goes
 * the way `goBack()` does.
 */
object StrategyPanels {
    /** The panels' url paths, each its `get_panels` `component_name` and its view strategy's type too. */
    val SINGLE: Set<String> = setOf(LightPanel.PANEL, ClimatePanel.PANEL, SecurityPanel.PANEL, MaintenancePanel.PANEL)
    val ALL: Set<String> = SINGLE + EnergyPanel.PANEL

    /**
     * [panel]'s config as Vitro reads it: `{views: [{strategy: {type: panel}}]}` (`LIGHT_LOVELACE_VIEW_CONFIG`,
     * `CLIMATE_LOVELACE_VIEW_CONFIG`), the `rawConfig` HA's panel gives its `hui-view`.
     */
    fun config(panel: String): JSONObject =
        JSONObject().put("views", JSONArray().put(JSONObject().put("strategy", JSONObject().put("type", panel))))

    /** The panel [dashboard] is the config of ([config]) at its own path, [urlPath]; else null. */
    fun of(dashboard: JSONObject?, urlPath: String?): String? {
        if (urlPath !in ALL) return null
        val views = dashboard?.optJSONArray("views") ?: return null
        return urlPath.takeIf { views.length() == 1 && views.optJSONObject(0)?.optJSONObject("strategy")?.opt("type") == urlPath }
    }

    /**
     * True when [urlPath] is one of the panels' and HA doesn't list it for this user ([panels], `get_panels`' url paths
     * to their `component_name`; null when HA refused them. A pending answer is the caller's to wait for): HA's page
     * answers there, not Vitro.
     */
    fun unlisted(urlPath: String?, panels: Map<String, String>?): Boolean = urlPath in ALL && panels?.get(urlPath) != urlPath

    /**
     * True when [url] opens one of the panels without `historyBack`: its header then holds the sidebar's menu button, not
     * a back arrow, and the page is HA's to draw. With it, Vitro draws the panel.
     */
    fun webOnly(url: String, haConfig: JSONObject? = null): Boolean {
        val panel = LovelaceParser.parseRoute(url).first
        return panel in ALL && (!historyBack(url) || panel == EnergyPanel.PANEL && !energySupported(haConfig))
    }

    internal fun energySupported(config: JSONObject?): Boolean =
        HaRelease.has(HaChange.ENERGY_PANEL_COMBINE, config)

    /** [url]'s query names `historyBack` (`URLSearchParams.has`: with a value or without). */
    fun historyBack(url: String): Boolean {
        val query = runCatching { java.net.URI(url).rawQuery }.getOrNull() ?: return false
        return query.split('&').any { it == "historyBack" || it.startsWith("historyBack=") }
    }
}
