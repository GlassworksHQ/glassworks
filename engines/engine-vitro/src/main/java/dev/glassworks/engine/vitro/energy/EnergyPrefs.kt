/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import org.json.JSONArray
import org.json.JSONObject

/**
 * Home Assistant's energy preferences (`energy/get_prefs`; HA's `EnergyPreferences`, src/data/energy.ts, frontend
 * 20261125.1), read as HA's frontend reads them: a source keeps its JSON, and each statistic is read where HA reads it.
 * A statistic that isn't a string is none (`undefined`), as it never is in an answer Home Assistant gives.
 */
class EnergyPrefs(
    val sources: List<Source>,
    val deviceConsumption: List<DeviceConsumption>,
    val deviceConsumptionWater: List<DeviceConsumption>,
    val deviceConsumptionGas: List<DeviceConsumption>,
    val raw: JSONObject = JSONObject(),
    /** January keeps devices in one ordered list. Null for the earlier format. */
    val resourceDevices: List<DeviceConsumption>? = null,
    val fixedCosts: List<FixedCost> = emptyList(),
    /** Whether these were read as January's, also when that answer couldn't be used. */
    private val january: Boolean = resourceDevices != null,
) {
    internal val byResource get() = resourceDevices != null

    /** `getResourceDevices`: the devices of electricity, gas, water or, since 2027.1, heat. */
    internal fun devicesOf(resource: String): List<DeviceConsumption> = when (resource) {
        ELECTRICITY -> deviceConsumption
        "gas" -> deviceConsumptionGas
        "water" -> deviceConsumptionWater
        else -> resourceDevices.orEmpty().filter { it.resource == resource }
    }

    /** Core records each charge. Its period never determines how many times Vitro adds it. */
    class FixedCost(val id: String, val resource: String, val name: String?, val period: String) {
        val sourceType: String get() = if (resource == "electricity") "grid" else resource
    }

    /** January's compatibility check, shared by all the views using this answer. */
    internal val resources by lazy { EnergyResources(this) }

    /** False once Home Assistant turns out to be, or is updated to, a release whose settings are read differently. */
    internal fun fits(config: JSONObject?): Boolean =
        config == null || january == HaRelease.hasReported(HaChange.ENERGY_RESOURCES, config)

    /** Whether [other] holds the same preference JSON, ignoring key order. */
    fun sameAs(other: EnergyPrefs): Boolean = january == other.january && sameJson(raw, other.raw)
    /** One of `energy_sources`: a grid, solar, home, battery, gas or water source. */
    class Source(val raw: JSONObject) {
        val type: String? = raw.opt("type") as? String

        /** The statistic at [key] (`stat_energy_from`, `stat_rate`, …), or null when it has none. */
        fun stat(key: String): String? = raw.opt(key) as? String

        /** The battery's `power_config` statistic at [key]. */
        fun powerStat(key: String): String? = raw.optJSONObject("power_config")?.opt(key) as? String
    }

    /** One of `device_consumption`, `device_consumption_water` or `device_consumption_gas`. */
    class DeviceConsumption(val raw: JSONObject) {
        val resource: String? = raw.opt("resource") as? String
        val statConsumption: String? = raw.opt("stat_consumption") as? String
        val statRate: String? = raw.opt("stat_rate") as? String
    }

    companion object {
        const val ELECTRICITY = "electricity"

        /** HA's `EMPTY_PREFERENCES`: what a Home Assistant without energy preferences (`not_found`) has. */
        val EMPTY = EnergyPrefs(emptyList(), emptyList(), emptyList(), emptyList())

        /** `energy/get_prefs`' answer. */
        fun parse(json: JSONObject?, config: JSONObject? = null): EnergyPrefs {
            if (config != null && HaRelease.hasReported(HaChange.ENERGY_RESOURCES, config)) {
                // An invalid answer has no usable readings. EnergyResources hands affected views to HA.
                return json?.let(EnergySettings::read) ?: EnergyPrefs(emptyList(), emptyList(), emptyList(), emptyList(), january = true)
            }
            fun <T> list(key: String, of: (JSONObject) -> T): List<T> {
                val a = json?.optJSONArray(key) ?: JSONArray()
                return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(of) }
            }
            return EnergyPrefs(
                list("energy_sources", ::Source),
                list("device_consumption", ::DeviceConsumption),
                list("device_consumption_water", ::DeviceConsumption),
                list("device_consumption_gas", ::DeviceConsumption),
                json ?: JSONObject(),
            )
        }

        internal fun sameJson(a: Any?, b: Any?): Boolean = when {
            a === b -> true
            a is JSONObject && b is JSONObject -> a.length() == b.length() && a.keys().asSequence().all { k -> b.has(k) && sameJson(a.opt(k), b.opt(k)) }
            a is JSONArray && b is JSONArray -> a.length() == b.length() && (0 until a.length()).all { i -> sameJson(a.opt(i), b.opt(i)) }
            a is Number && b is Number -> a.toDouble() == b.toDouble()
            else -> a == b
        }
    }
}

/** `energy/info`: HA's `EnergyInfo`, the cost statistics Home Assistant made for the sources that have prices. */
class EnergyInfo(val raw: JSONObject) {
    fun fixedCostSensor(id: String): String? =
        (raw.optJSONObject("fixed_cost_sensors")?.opt(id) as? String)?.ifEmpty { null }

    /** `info.cost_sensors[stat]`. */
    fun costSensor(stat: String?): String? = stat?.let { raw.optJSONObject("cost_sensors")?.opt(it) as? String }

    companion object {
        val EMPTY = EnergyInfo(JSONObject())
    }
}

/** The statistics a battery's energy goes in and out through: HA's `getBatteryEnergyStatIds`. */
data class BatteryEnergyStatIds(val charge: List<String?>, val discharge: List<String?>)

/**
 * HA's functions over the energy preferences that name their statistics (src/data/energy.ts): which statistics the
 * energy collection asks for, and how a battery's are read.
 */
object EnergyStatIds {
    /** HA's `BATTERY_FLOW_KEYS`. */
    val BATTERY_FLOW_KEYS = listOf("grid_to_battery", "solar_to_battery", "battery_to_home", "battery_to_grid")

    private fun truthy(s: String?) = !s.isNullOrEmpty()

    /** `isBatteryDirections`: a battery configured with direction statistics, not totals. */
    fun isBatteryDirections(source: EnergyPrefs.Source): Boolean =
        truthy(source.stat("stat_energy_from_grid")) || truthy(source.stat("stat_energy_from_solar")) ||
            truthy(source.stat("stat_energy_to_home")) || truthy(source.stat("stat_energy_to_grid"))

    /** `getBatteryFlowStatIds`: the direction statistics it has, by flow, or null for a battery with totals. */
    fun batteryFlowStatIds(source: EnergyPrefs.Source): Map<String, String>? {
        if (!isBatteryDirections(source)) return null
        val out = LinkedHashMap<String, String>()
        for ((key, stat) in BATTERY_FLOW_KEYS.zip(listOf("stat_energy_from_grid", "stat_energy_from_solar", "stat_energy_to_home", "stat_energy_to_grid"))) {
            source.stat(stat)?.takeIf(::truthy)?.let { out[key] = it }
        }
        return out
    }

    /** `getBatteryFlowPowerIds`: the direction power sensors it has, by flow, or null for a battery with totals. */
    fun batteryFlowPowerIds(source: EnergyPrefs.Source): Map<String, String>? {
        if (!isBatteryDirections(source)) return null
        val out = LinkedHashMap<String, String>()
        for ((key, stat) in BATTERY_FLOW_KEYS.zip(listOf("stat_rate_from_grid", "stat_rate_from_solar", "stat_rate_to_home", "stat_rate_to_grid"))) {
            source.powerStat(stat)?.takeIf(::truthy)?.let { out[key] = it }
        }
        return out
    }

    /** `getBatteryEnergyStatIds`: a battery with totals is its `stat_energy_to` in and `stat_energy_from` out. */
    fun batteryEnergyStatIds(source: EnergyPrefs.Source): BatteryEnergyStatIds {
        if (!isBatteryDirections(source)) return BatteryEnergyStatIds(listOf(source.stat("stat_energy_to")), listOf(source.stat("stat_energy_from")))
        fun ids(vararg keys: String): List<String?> = keys.mapNotNull { source.stat(it)?.takeIf(::truthy) }
        return BatteryEnergyStatIds(ids("stat_energy_from_grid", "stat_energy_from_solar"), ids("stat_energy_to_home", "stat_energy_to_grid"))
    }

    /**
     * `getReferencedStatisticIds(prefs, info, includeTypes)`: the energy, cost and device statistics, in HA's order. A
     * source that names no statistic where HA reads one without checking contributes none (HA's `undefined`).
     */
    fun referencedStatisticIds(prefs: EnergyPrefs, info: EnergyInfo, includeTypes: List<String>? = null): List<String?> {
        val ids = ArrayList<String?>()
        for (source in prefs.sources) {
            if (includeTypes != null && source.type !in includeTypes) continue
            when (source.type) {
                "solar" -> { ids += source.stat("stat_energy_from"); continue }
                "home" -> { ids += source.stat("stat_energy_to"); continue }
                "gas", "water", "heat" -> {
                    ids += source.stat("stat_energy_from")
                    source.stat("stat_cost")?.takeIf(::truthy)?.let { ids += it }
                    info.costSensor(source.stat("stat_energy_from"))?.takeIf(::truthy)?.let { ids += it }
                    continue
                }
                "battery" -> {
                    val (charge, discharge) = batteryEnergyStatIds(source)
                    ids += discharge
                    ids += charge
                    continue
                }
            }
            // A grid source (and any other type, as HA reads it).
            source.stat("stat_energy_from")?.takeIf(::truthy)?.let { from ->
                ids += from
                source.stat("stat_cost")?.takeIf(::truthy)?.let { ids += it }
                info.costSensor(from)?.takeIf(::truthy)?.let { ids += it }
            }
            source.stat("stat_energy_to")?.takeIf(::truthy)?.let { to ->
                ids += to
                source.stat("stat_compensation")?.takeIf(::truthy)?.let { ids += it }
                info.costSensor(to)?.takeIf(::truthy)?.let { ids += it }
            }
        }
        prefs.resourceDevices?.let { devices ->
            fun included(type: String?) = includeTypes == null || type in includeTypes
            for (device in devices) {
                if (included(if (device.resource == "electricity") "device" else device.resource)) ids += device.statConsumption
            }
            for (cost in prefs.fixedCosts) {
                if (included(cost.sourceType)) info.fixedCostSensor(cost.id)?.let { ids += it }
            }
            return ids
        }
        if (includeTypes == null || "device" in includeTypes) ids += prefs.deviceConsumption.map { it.statConsumption }
        if (includeTypes == null || "water" in includeTypes) ids += prefs.deviceConsumptionWater.map { it.statConsumption }
        if (includeTypes == null || "gas" in includeTypes) ids += prefs.deviceConsumptionGas.map { it.statConsumption }
        return ids
    }

    /** `getReferencedStatisticIdsPower`: each source's and device's power (`stat_rate`), the ones it has. */
    fun referencedStatisticIdsPower(prefs: EnergyPrefs): List<String> {
        val ids = ArrayList<String?>()
        for (source in prefs.sources) if (!prefs.byResource || source.type != "heat") ids += source.stat("stat_rate")
        prefs.resourceDevices?.let { devices ->
            for (device in devices) if (device.resource != "heat") ids += device.statRate
            return ids.filterNotNull().filter(::truthy)
        }
        ids += prefs.deviceConsumption.map { it.statRate }
        ids += prefs.deviceConsumptionWater.map { it.statRate }
        ids += prefs.deviceConsumptionGas.map { it.statRate }
        return ids.filterNotNull().filter(::truthy)
    }

    /** `energySourcesByType`: the sources by type, each type where its first source is. */
    fun sourcesByType(prefs: EnergyPrefs): Map<String?, List<EnergyPrefs.Source>> {
        val out = LinkedHashMap<String?, MutableList<EnergyPrefs.Source>>()
        for (s in prefs.sources) out.getOrPut(s.type) { ArrayList() } += s
        return out
    }
}
