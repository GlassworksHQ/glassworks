/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.model.ClimatePanel
import dev.glassworks.engine.vitro.model.HomeEntityFilters
import dev.glassworks.engine.vitro.model.HomeSummaries
import dev.glassworks.engine.vitro.model.LightPanel
import dev.glassworks.engine.vitro.model.MaintenancePanel
import dev.glassworks.engine.vitro.model.SecurityPanel
import org.json.JSONArray
import org.json.JSONObject

/** What HA's Lights, Climate, Security and Maintenance panels are made of, and their pages from it. Energy has its own ([EnergyPanelRead]). */
internal object SummaryPanelRead {
    /** What [panel] asks for each time it's generated, by the name [generate] finds its answer under. */
    fun commands(panel: String, config: JSONObject, settings: HomePanelSettings): Map<String, JSONObject> {
        val commands = linkedMapOf(
            "states" to JSONObject().put("type", "get_states"),
            "areas" to JSONObject().put("type", HassRegistries.Kind.AREAS.command),
            "floors" to JSONObject().put("type", HassRegistries.Kind.FLOORS.command),
        )
        // The Security panel's `_loadConfig`: its `security` system data, the alerts and favorites its strategy shows.
        if (panel == SecurityPanel.PANEL) commands["security"] = JSONObject().put("type", "frontend/get_system_data").put("key", "security")
        // From 2027.1 Maintenance leaves out the home batteries of the energy settings.
        if (panel == MaintenancePanel.PANEL && settings.hidden != null && HomeOverviewRead.loaded(config, "energy")) {
            commands["energy"] = JSONObject().put("type", "energy/get_prefs")
        }
        return commands
    }

    /**
     * [panel]'s page. [answers] are [commands]' and [reg] the registry feed's. [security]: the Security panel's settings,
     * null without. Malformed ones throw, as HA's strategy does for its error card.
     */
    fun generate(
        panel: String, answers: Map<String, JSONObject?>, reg: JSONObject, config: JSONObject, homePanel: Boolean,
        settings: HomePanelSettings, security: JSONObject?, localize: (String, Map<String, String>) -> String,
    ): JSONObject {
        fun result(key: String) = answers[key]?.takeIf { it.optBoolean("success", false) }
        fun list(key: String): JSONArray? = result(key)?.optJSONArray("result")
        fun objects(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }
        // `hass.states`: each state's attributes by its id, in Home Assistant's order.
        val attributes = LinkedHashMap<String, JSONObject>()
        for (st in objects(list("states"))) {
            val id = st.optString("entity_id").ifEmpty { null } ?: continue
            attributes[id] = st.optJSONObject("attributes") ?: JSONObject()
        }
        val ids = attributes.keys.toList()
        val registries = HomeEntityFilters.Registries.of(
            reg.optJSONObject(HassRegistries.Kind.ENTITIES.key), reg.optJSONObject(HassRegistries.Kind.DEVICES.key),
            objects(list("areas")), objects(list("floors")),
        )
        val hidden = settings.hidden?.get(panel).orEmpty()
        return when (panel) {
            ClimatePanel.PANEL -> ClimatePanel.dashboard(ids, { attributes[it] }, registries, localize, homePanel, settings.hidden?.let { hidden })
            MaintenancePanel.PANEL -> {
                val exclusions = settings.hidden?.let { HomeSummaries.Exclusions(hidden, HomeSummaries.homeBatteries(result("energy")?.optJSONObject("result"))) }
                MaintenancePanel.dashboard(attributes, registries, localize, homePanel, exclusions)
            }
            SecurityPanel.PANEL -> SecurityPanel.dashboard(ids, { attributes[it] }, registries, localize, homePanel,
                SecurityPanel.Config.of(security), HomeOverviewRead.loaded(config, "logbook"), settings.withSecurity(security).hidden?.get(panel).orEmpty())
            else -> LightPanel.dashboard(ids, registries, localize, homePanel, settings.lights)
        }
    }
}
