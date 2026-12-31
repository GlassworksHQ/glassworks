/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.MAX_RUNTIME_ENTITIES
import dev.glassworks.engine.vitro.energy.EnergyInfo
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergyRequests
import dev.glassworks.engine.vitro.energy.EnergyStatIds
import dev.glassworks.engine.vitro.energy.EnergyTotals
import org.json.JSONArray
import org.json.JSONObject

/**
 * HA frontend 20261125.5, panels/energy/strategies, and 20261223.0's for settings by resource. Decide every tab before
 * claiming the panel.
 */
internal object EnergyPanel {
    const val PANEL = "energy"
    const val NOW = "energy_dashboard_now"
    const val DATED = "energy_dashboard"

    /** The catalog keys are also HA's hidden_cards tokens, including the graph keys for device-only summaries. */
    internal class Catalog(prefs: EnergyPrefs, private val hidden: Set<String>) {
        private val sources = prefs.sources
        private fun has(type: String) = sources.any { it.type == type }
        private val grid = sources.any { it.type == "grid" && (!it.stat("stat_energy_from").isNullOrEmpty() || !it.stat("stat_energy_to").isNullOrEmpty()) }
        private val export = sources.any { it.type == "grid" && !it.stat("stat_energy_to").isNullOrEmpty() }
        private val solar = has("solar")
        private val distribution = grid || solar || has("battery")
        private val usage = grid || has("battery") || has("home")
        private val electricity = distribution || usage
        // HA Core resolves grid and battery power_config to a source stat_rate when saving preferences.
        val power = sources.any { it.type in EnergyTotals.POWER && !it.stat("stat_rate").isNullOrEmpty() }
        private val devices = prefs.deviceConsumption
        private val january = prefs.byResource

        /** The metered resources with a meter or a device, in the tabs' order. */
        private val metered = METERED.filter { has(it) || prefs.devicesOf(it).isNotEmpty() }
        private val flows = metered.filter { resource -> prefs.devicesOf(resource).any { !it.statRate.isNullOrEmpty() } }
        private val live = power || sources.any { it.type in metered && !it.stat("stat_rate").isNullOrEmpty() } ||
            devices.any { !it.statRate.isNullOrEmpty() } || flows.isNotEmpty()

        private val candidates = buildMap<String, List<String>> {
            if (power || metered.size + (if (electricity) 1 else 0) > 1) put("overview", buildList {
                if (distribution) add("energy-distribution")
                if (sources.isNotEmpty()) add("energy-sources-table")
                if (power) add("power-sources-graph")
                if (usage) add("energy-usage-graph")
                for (resource in metered) add(graphOf(resource))
            })
            if (electricity || devices.isNotEmpty()) put("electricity", buildList {
                if (distribution) add("energy-distribution")
                if (export) {
                    add("energy-grid-balance")
                    add("energy-grid-neutrality-gauge")
                    if (solar) add("energy-solar-consumed-gauge")
                }
                if (solar && grid) add("energy-self-sufficiency-gauge")
                if (grid) add("energy-carbon-consumed-gauge")
                if (usage) add("energy-usage-graph")
                if (solar) add("energy-solar-graph")
                if (electricity) add("energy-sources-table")
                if (devices.isNotEmpty()) {
                    add("energy-devices-detail-graph")
                    add("energy-devices-graph")
                    add("energy-sankey")
                }
            })
            for (resource in metered) put(resource, utility(resource, prefs.devicesOf(resource)))
            if (live) put("now", buildList {
                if (power) add("power-sources-graph")
                if (devices.any { !it.statRate.isNullOrEmpty() }) add("power-sankey")
                // Before 2027.1 the water comes first.
                for (resource in if (january) flows else flows.reversed()) add("$resource-flow-sankey")
            })
        }

        private fun utility(type: String, devices: List<EnergyPrefs.DeviceConsumption>) = buildList {
            if (has(type)) {
                add(graphOf(type))
                add("energy-sources-table")
            }
            if (devices.isNotEmpty()) {
                if (january) {
                    add("$type-devices-detail-graph")
                    add("$type-devices-graph")
                }
                add("$type-sankey")
            }
        }

        // A badge-only Now has no catalog cards. HA keeps it, and restores the candidates if all tabs were hidden.
        val views = candidates.mapValues { (path, cards) -> cards.filterNot { "$path.$it" in hidden } }.let { all ->
            all.filter { (path, cards) -> cards.isNotEmpty() || candidates.getValue(path).isEmpty() }.ifEmpty { all }
        }
    }

    /** `METERED_RESOURCES`. Only settings from 2027.1 on have heat. */
    val METERED = listOf("gas", "water", "heat")

    /** The key of [resource]'s usage graph, a card type and a `hidden_cards` token. */
    fun graphOf(resource: String) = "energy-" + resource + "-graph"

    private val ENTITY_ID = Regex("[a-z0-9_]+\\.[a-z0-9_]+")

    /** All known meter IDs for the generated page, including any cost sensors HA has assigned. */
    fun runtimeEntities(prefs: EnergyPrefs, co2Entities: Collection<String>, info: EnergyInfo): Set<String> {
        val ids = LinkedHashSet<String>()
        fun add(id: String?) { if (id != null && ENTITY_ID.matches(id)) ids += id }
        EnergyRequests.metadataIds(prefs, info).forEach(::add)
        for (source in prefs.sources) if (source.type == "battery") {
            EnergyStatIds.batteryFlowPowerIds(source)?.values?.forEach(::add)
            add(source.stat("stat_soc"))
            add(source.stat("entity_capacity"))
        }
        // Heat's power is only ever read live: no statistics are asked for it.
        prefs.sources.filter { it.type == "heat" }.forEach { add(it.stat("stat_rate")) }
        prefs.devicesOf("heat").forEach { add(it.statRate) }
        co2Entities.forEach(::add)
        return ids
    }

    /** Upper bound on runtime entity subscriptions this Energy setup needs. */
    fun runtimeEntityCount(prefs: EnergyPrefs, co2Entities: Collection<String> = emptyList()): Int {
        // Reserve space even for generated cost sensors HA might not create. A partial panel would lose live updates.
        var generatedCosts = prefs.fixedCosts.size
        fun hasPrice(raw: JSONObject, entityKey: String, numberKey: String) =
            !(raw.opt(entityKey) as? String).isNullOrEmpty() || (raw.opt(numberKey) as? Number) != null
        for (source in prefs.sources) {
            when (source.type) {
                "grid" -> {
                    if (!source.stat("stat_energy_from").isNullOrEmpty() && source.stat("stat_cost").isNullOrEmpty() &&
                        hasPrice(source.raw, "entity_energy_price", "number_energy_price")) generatedCosts++
                    if (!source.stat("stat_energy_to").isNullOrEmpty() && source.stat("stat_compensation").isNullOrEmpty() &&
                        hasPrice(source.raw, "entity_energy_price_export", "number_energy_price_export")) generatedCosts++
                }
                in METERED -> {
                    if (!source.stat("stat_energy_from").isNullOrEmpty() && source.stat("stat_cost").isNullOrEmpty() &&
                        hasPrice(source.raw, "entity_energy_price", "number_energy_price")) generatedCosts++
                }
            }
        }
        return runtimeEntities(prefs, co2Entities, EnergyInfo.EMPTY).size + generatedCosts
    }

    /** Reject malformed source or device entries so they never turn into a smaller setup. */
    fun supported(prefs: EnergyPrefs): Boolean {
        if ((listOf(EnergyPrefs.ELECTRICITY) + METERED).map(prefs::devicesOf)
                .any { group -> group.any { it.statConsumption.isNullOrEmpty() } }) return false
        return prefs.sources.all {
            when (it.type) {
                "grid" -> !it.stat("stat_energy_from").isNullOrEmpty() || !it.stat("stat_energy_to").isNullOrEmpty() ||
                    !it.stat("stat_rate").isNullOrEmpty()
                "battery" -> EnergyStatIds.isBatteryDirections(it) ||
                    (!it.stat("stat_energy_to").isNullOrEmpty() && !it.stat("stat_energy_from").isNullOrEmpty())
                "home" -> !it.stat("stat_energy_to").isNullOrEmpty()
                "solar", in METERED -> !it.stat("stat_energy_from").isNullOrEmpty()
                else -> false
            }
        }
    }

    /** Null gives the entire page to HA, including setup, unimplemented tabs, over-limit live sensors and missing translations. */
    fun dashboard(
        prefs: EnergyPrefs,
        hidden: Set<String>,
        areaOf: (String) -> String?,
        co2Entities: Collection<String> = emptyList(),
        text: (String) -> String,
    ): JSONObject? {
        if (!supported(prefs) || runtimeEntityCount(prefs, co2Entities) > MAX_RUNTIME_ENTITIES) return null
        val catalog = Catalog(prefs, hidden)
        val tabs = catalog.views
        val views = JSONArray()
        for ((path, cards) in tabs) {
            val view = when (path) {
                "overview" -> EnergyPowerViews.summary(prefs, cards, text)
                "electricity" -> ElectricityView.generate(prefs, cards, areaOf, text)
                in METERED -> EnergyPowerViews.utility(path, prefs, cards, areaOf, text)
                "now" -> EnergyPowerViews.now(prefs, catalog.power, cards, areaOf, text)
                else -> null
            } ?: return null
            views.put(view.put("path", path))
        }
        return if (views.length() == 0) null else JSONObject().put("views", views)
    }

    /** HA's shouldShowFloorsAndAreas keeps nested devices together unless both rooms are known and differ. */
    fun groupDevices(
        devices: List<EnergyPrefs.DeviceConsumption>,
        areaOf: (String) -> String?,
        entity: (EnergyPrefs.DeviceConsumption) -> String?,
    ): Boolean {
        val meters = devices.associateBy { it.statConsumption }
        for (device in devices) {
            val parent = (device.raw.opt("included_in_stat") as? String)?.takeIf { it.isNotEmpty() } ?: continue
            val meter = meters[parent] ?: continue
            val childArea = areaOf(entity(device) ?: continue) ?: continue
            val parentArea = areaOf(entity(meter) ?: continue) ?: continue
            if (childArea != parentArea) return false
        }
        return true
    }
}
