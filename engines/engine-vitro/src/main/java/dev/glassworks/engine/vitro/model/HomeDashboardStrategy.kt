/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * HA's Home panel (`/home`, `src/panels/home/ha-panel-home.ts`) and its `home` dashboard strategy
 * (`src/panels/lovelace/strategies/home/home-dashboard-strategy.ts`), ported from its frontend (Apache-2.0) at the build
 * the parity harness pins (20261125.1). The panel has no Lovelace config: it generates its dashboard from the
 * strategy config [config] makes, from the panel's `home` and `security` system data (`frontend/get_system_data`).
 *
 * Home lists the overview, a subview per area, Media players and Other devices. Vitro draws the starting view,
 * then those ([NATIVE_VIEWS]). Recovery mode and any view Vitro
 * cannot render in full go to HA's frontend ([drawsView], [dev.glassworks.engine.vitro.compat.WebFallback.viewReason]).
 */
object HomeDashboardStrategy {
    /** The Home panel's url path (`src/data/panel.ts` HOME_PANEL). */
    const val PANEL = "home"
    const val TYPE = "home"

    /** A saved room or a queued tap may outlive the role that supplied its management links. */
    internal fun requiresAdmin(action: ActionConfig, url: String?): Boolean {
        if (action.homePanelEvent != "add_integration" && action.homePanelEvent != ASSIGN_AREA && action.navigationPath != "/home/other-devices" &&
            action.navigationPath?.startsWith("/config/") != true
        ) return false
        val (panel, view) = LovelaceParser.parseRoute(url ?: return false)
        return panel == PANEL && (view == OTHER_DEVICES || view?.startsWith("areas-") == true)
    }

    /** Other devices' path on the panel. */
    const val OTHER_DEVICES = "other-devices"

    /** The `home_panel` event HA's page answers with its device dialog, over the page ([assigns]). */
    const val ASSIGN_AREA = "assign_area"

    /** The device [action] gives an area on the Home panel ([pageUrl]), or null. Nothing else in HA's frontend listens for it. */
    internal fun assigns(action: ActionConfig, pageUrl: String?): String? = action.homePanelDevice
        ?.takeIf { action.homePanelEvent == ASSIGN_AREA && pageUrl != null && LovelaceParser.parseRoute(pageUrl).first == PANEL }

    /** True when [dashboard] is the Home panel's strategy config ([config]). */
    fun uses(dashboard: JSONObject?): Boolean = dashboard?.optJSONObject("strategy")?.optString("type") == TYPE

    /**
     * `PanelHome._strategyConfig`: the panel's dashboard, a `home` strategy with its `home` system data's options and
     * the `security` system data's alert entities. Null system data (not set, or not read) gives none of them.
     */
    fun config(home: JSONObject?, security: JSONObject?): JSONObject {
        val strategy = JSONObject().put("type", TYPE)
        security?.opt("alert_entities")?.let { strategy.put("alert_entities", it) }
        home?.opt("favorite_entities")?.let { strategy.put("favorite_entities", it) }
        strategy.put("home_panel", true)
        for (key in listOf("hide_welcome_message", "hide_suggested_entities", "shortcuts")) home?.opt(key)?.let { strategy.put(key, it) }
        return JSONObject().put("strategy", strategy)
    }

    /** One `hass.areas` entry: its id and name. */
    class Area(val id: String, val name: String)

    /** What the strategy reads from `hass`. */
    class Inputs(
        /** `hass.config.state` isn't `NOT_RUNNING`. */
        val running: Boolean,
        val recoveryMode: Boolean,
        /** `hass.areas`, as [areasOf] orders them. */
        val areas: List<Area>,
        /** HA's frontend strings (`hass.localize`). */
        val localize: (String) -> String,
    )

    /**
     * `Object.values(hass.areas)` from the area registry's list ([list], `config/area_registry/list`): HA's frontend
     * keys `hass.areas` by area id in the list's order, and a JavaScript object lists its integer-like keys first,
     * ascending, then the others as they were added (a later entry of the same id takes the first one's place).
     */
    fun areasOf(list: JSONArray?): List<Area> {
        val byId = LinkedHashMap<String, Area>()
        for (i in 0 until (list?.length() ?: 0)) {
            val entry = list!!.optJSONObject(i) ?: continue
            val id = entry.optString("area_id", "").ifEmpty { continue }
            byId[id] = Area(id, entry.optString("name", ""))
        }
        val (indices, others) = byId.values.partition { isArrayIndex(it.id) }
        return indices.sortedBy { it.id.toLong() } + others
    }

    /** A JavaScript array index: a canonical non-negative integer below 2³² − 1. */
    private fun isArrayIndex(key: String): Boolean =
        key.isNotEmpty() && key.all { it in '0'..'9' } && (key == "0" || key[0] != '0') && key.length <= 10 && key.toLong() < 4294967295L

    /** `HomeDashboardStrategy.generate`: [strategy] is the `home` strategy config ([config]'s). */
    fun generate(strategy: JSONObject, inputs: Inputs): JSONObject {
        if (!inputs.running) return oneCardView("starting")
        if (inputs.recoveryMode) return oneCardView("recovery-mode")
        val homePanel = strategy.opt("home_panel")
        val views = JSONArray()
        val overview = JSONObject().put("type", "home-overview")
        for (key in listOf("alert_entities", "favorite_entities")) strategy.opt(key)?.let { overview.put(key, it) }
        homePanel?.let { overview.put("home_panel", it) }
        for (key in listOf("hide_welcome_message", "hide_suggested_entities", "shortcuts")) strategy.opt(key)?.let { overview.put(key, it) }
        views.put(JSONObject().put("icon", "mdi:home").put("path", "overview").put("strategy", overview))
        for (area in inputs.areas) {
            val view = JSONObject().put("type", "home-area").put("area", area.id)
            homePanel?.let { view.put("home_panel", it) }
            views.put(JSONObject().put("title", area.name).put("path", "areas-${area.id}").put("subview", true).put("strategy", view))
        }
        // `getSummaryLabel(localize, "media_players")` and `HOME_SUMMARIES_ICONS.media_players`.
        views.put(
            JSONObject().put("title", inputs.localize("ui.panel.lovelace.strategy.home.summary_list.media_players"))
                .put("path", "media-players").put("subview", true)
                .put("strategy", JSONObject().put("type", "home-media-players")).put("icon", "mdi:multimedia"),
        )
        val devices = JSONObject().put("type", "home-other-devices")
        homePanel?.let { devices.put("home_panel", it) }
        views.put(
            JSONObject().put("title", inputs.localize("ui.panel.lovelace.strategy.home.devices"))
                .put("path", OTHER_DEVICES).put("subview", true).put("strategy", devices).put("icon", "mdi:devices"),
        )
        return JSONObject().put("views", views)
    }

    /** [dev.glassworks.engine.vitro.data.HomeOverviewRead] expands these views from the same Home data. */
    private val NATIVE_VIEWS = setOf("home-overview", "home-media-players", "home-area", "home-other-devices")

    /**
     * The view strategy of the Home panel's view at [viewPath] (null: the first, the overview), as [generate] names its
     * views. A path it doesn't make is one HA's `hui-root` opens the overview for.
     */
    fun viewStrategy(viewPath: String?): String = when {
        viewPath == "media-players" -> "home-media-players"
        viewPath == OTHER_DEVICES -> "home-other-devices"
        viewPath?.startsWith("areas-") == true -> "home-area"
        else -> "home-overview"
    }

    /**
     * Whether Vitro draws the Home panel's view at [viewPath], given Home Assistant's `get_config` [haConfig]: the
     * starting view while Home Assistant starts, else a view of [NATIVE_VIEWS]. Not in recovery mode (HA's
     * `recovery-mode` card). Null or empty, before the connection has it (a cold start): yes, and the views generated
     * once it has go to HA's frontend on their own if they must ([dev.glassworks.engine.vitro.compat.WebFallback.viewReason]).
     * A panel set to the Home panel started on HA's page otherwise, and HA's page never handed it back (#1855).
     */
    fun drawsView(viewPath: String?, haConfig: JSONObject?): Boolean = when {
        haConfig == null || haConfig.length() == 0 -> true
        haConfig.optString("state", "RUNNING") == "NOT_RUNNING" -> true
        haConfig.optBoolean("recovery_mode", false) -> false
        else -> viewStrategy(viewPath) in NATIVE_VIEWS
    }

    /**
     * True when [url] opens a view of the Home panel that's HA's frontend's to show ([drawsView]), or HA's own editor on
     * it (`?edit=1`): a load goes straight there. With [handBack], HA's page going anywhere on the panel stays HA's page:
     * HA's router replaces routes with the panel (`/home?<query>`) and its page doesn't say it replaced one, so the
     * route handed back from would be a step back that HA's router sends here again, a loop (the lululemon Mirror's Back
     * goes to the panel's dashboard, natively). A view Vitro would only send back is never reloaded, and a config read
     * before Home Assistant started can't take the page from HA's starting card.
     */
    fun webOnly(url: String, haConfig: JSONObject?, handBack: Boolean = false): Boolean =
        LovelaceParser.parseRoute(url).let { (dash, view) ->
            val editing = runCatching { java.net.URI(url).rawQuery }.getOrNull().orEmpty().split('&').any { it.startsWith("edit=") }
            dash == PANEL && (handBack || editing || !drawsView(view, haConfig))
        }

    /**
     * Where HA's frontend sends Overview when it has no saved config and HA no dashboard called `lovelace`
     * (`ha-panel-lovelace.ts` `_redirectToHome`, `navigate("/home" + location.search, {replace: true})`): the Home
     * panel on [url]'s origin, with its query. Overview's view and fragment go. Null for no URL.
     */
    fun sentHome(url: String): String? = runCatching { java.net.URI(url) }.getOrNull()?.takeIf { it.scheme != null && it.rawAuthority != null }
        ?.let { u -> "${u.scheme}://${u.rawAuthority}/$PANEL" + (u.rawQuery?.let { "?$it" } ?: "") }

    /**
     * Where a `fire-dom-event`'s Home panel event ([ActionConfig.homePanelEvent], `home_panel.type`) hands off to HA's
     * frontend, or null for none. `ha-panel-home.ts` `_handleLLCustomEvent` answers `add_integration` with
     * `showAddIntegrationDialog`. No URL opens that dialog without a brand or a domain (the integrations page's `/add`
     * just returns), so the tap opens the integrations page, whose "Add integration" opens it. Only on the Home panel
     * ([pageUrl] on [PANEL]): nothing else in HA's frontend listens for these events, so the tap does nothing there.
     * `assign_area` opens HA's own dialog in place ([assigns]).
     */
    fun eventPath(type: String?, pageUrl: String?): String? =
        ADD_INTEGRATION_PATH.takeIf { type == "add_integration" && pageUrl != null && LovelaceParser.parseRoute(pageUrl).first == PANEL }

    /** HA's integrations page (`/config/integrations/dashboard`), which holds the add-integration dialog. */
    const val ADD_INTEGRATION_PATH = "/config/integrations/dashboard"

    /** A sections view of one section holding one card of [type] (HA's starting and recovery-mode dashboards). */
    private fun oneCardView(type: String): JSONObject {
        val section = JSONObject().put("cards", JSONArray().put(JSONObject().put("type", type)))
        val view = JSONObject().put("type", "sections").put("sections", JSONArray().put(section))
        return JSONObject().put("views", JSONArray().put(view))
    }
}
