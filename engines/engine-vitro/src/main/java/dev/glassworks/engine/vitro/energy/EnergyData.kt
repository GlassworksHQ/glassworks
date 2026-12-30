/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * HA's `EnergyData` (src/data/energy.ts, frontend 20261125.1), as far as Vitro reads it: the period ([start], [end]),
 * the preferences and `energy/info`, each energy statistic's periods ([stats]) and the statistics' metadata. What only
 * some cards read ([EnergyPart]) comes as further fields with defaults, there when [parts] says it was asked for.
 */
class EnergyData(
    val start: Long,
    val end: Long?,
    val prefs: EnergyPrefs,
    val info: EnergyInfo,
    val stats: Map<String, List<StatisticValue>>,
    val statsMetadata: Map<String, JSONObject>,
    /** HA's `gasUnit`: the unit the gas statistics are read in. */
    val gasUnit: String? = null,
    /** The further parts this data was read with. */
    val parts: Set<EnergyPart> = emptySet(),
    /** HA's `waterUnit` ([EnergyPart.WATER]). */
    val waterUnit: String? = null,
    /** HA's `co2SignalEntity` ([EnergyPart.FOSSIL]): the sensor of the grid's share of fossil fuel, if there is one. */
    val co2SignalEntity: String? = null,
    /** HA's `fossilEnergyConsumption` ([EnergyPart.FOSSIL]): the grid energy made from fossil fuel, by period. */
    val fossilEnergyConsumption: Map<String, Double>? = null,
    /** HA's `compareMode`, and the period it's compared with (`startCompare`, `endCompare`), null without one. */
    val compareMode: CompareMode = CompareMode.NONE,
    val compared: EnergyRange? = null,
    /** HA's `statsCompare` ([EnergyPart.COMPARE]): the statistics of the period it's compared with, null without one. */
    val statsCompare: Map<String, List<StatisticValue>>? = null,
    /** Those of [parts] Home Assistant refused this time: what they'd hold isn't here, and isn't none either. */
    val missing: Set<EnergyPart> = emptySet(),
) {
    /**
     * HA's `combineSources`: whether a type's sources are one, as chosen for the whole collection. Null while nobody has
     * chosen, and where no type has two.
     */
    var combineSources: Boolean? = null
        internal set

    /** HA's `units`: what [resource] is shown in. */
    fun unitOf(resource: String): String = when (resource) { "gas" -> gasUnit; "water" -> waterUnit; else -> "kWh" }.orEmpty()

    /** `hasCombinableEnergySources`: whether a type has more than one source. */
    val combinable: Boolean get() = prefs.sources.distinctBy { it.type }.size < prefs.sources.size

    /** `getSummedData` then `computeConsumptionData`: the energy used over the period, HA's `used_total`. */
    fun usedTotal(): Double = EnergySums.consumptionData(EnergySums.summedData(prefs, stats, null).first).first.usedTotal
}

/**
 * What HA's energy collection always reads and Vitro's reads once something that shows it subscribes: the energy itself, which
 * every card shows ([ENERGY]), and what only some do: gas in an energy unit
 * of its own, water, the grid's share of fossil fuel, the period it's compared with, each source's and device's power (in
 * [EnergyData.stats], every 5 minutes for a day), and every statistic's entity, for its name. A home summary asks for
 * none of these.
 */
enum class EnergyPart { ENERGY, GAS, WATER, FOSSIL, COMPARE, POWER, NAMES }

/** HA's requests for the energy collection, field for field as HA's `callWS` sends them. */
object EnergyRequests {
    /** HA's `VOLUME_UNITS` (src/data/recorder.ts). */
    val VOLUME_UNITS = listOf("L", "gal", "ft³", "m³", "CCF", "MCF")

    /** HA's `ENERGY_UNITS` (src/data/recorder.ts). */
    val ENERGY_UNITS = listOf("J", "kJ", "MJ", "GJ", "mWh", "Wh", "kWh", "MWh", "GWh", "TWh", "cal", "kcal", "Mcal", "Gcal", "thm")

    private val ISO: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    /** JavaScript's `Date.toISOString()`: UTC, with milliseconds. */
    fun isoString(ms: Long): String = ISO.format(Instant.ofEpochMilli(ms))

    /**
     * The statistic ids `getEnergyData` asks metadata for (`allStatIDs`): energy (grid, solar, home, battery, gas and
     * devices), then water, then power, in HA's order. A statistic HA reads without checking is none (`null`).
     */
    fun metadataIds(prefs: EnergyPrefs, info: EnergyInfo): List<String?> =
        if (prefs.byResource) EnergyStatIds.referencedStatisticIds(prefs, info) + EnergyStatIds.referencedStatisticIdsPower(prefs)
        else EnergyStatIds.referencedStatisticIds(prefs, info, ENERGY_TYPES) +
            EnergyStatIds.referencedStatisticIds(prefs, info, listOf("water")) +
            EnergyStatIds.referencedStatisticIdsPower(prefs)

    /** The types `getEnergyData`'s energy statistics are of. */
    val ENERGY_TYPES = listOf("grid", "solar", "home", "battery", "gas", "device")

    /** `getDisplayUnit(states, id, metadata)`: the state's unit, else the statistic's. */
    fun displayUnit(stateUnit: (String) -> String?, id: String?, meta: JSONObject?): String? {
        val unit = id?.let(stateUnit)
        return unit ?: meta?.optString("statistics_unit_of_measurement")?.takeIf { meta.has("statistics_unit_of_measurement") && !meta.isNull("statistics_unit_of_measurement") }
    }

    /**
     * `getEnergyGasUnit`: the unit HA reads gas in. An energy unit when the gas statistics are energy (kWh when they're
     * shared with another energy statistic, or don't agree), else their volume unit when they all agree, else the
     * unit system's (`m³` metric, `ft³` otherwise), as HA has it even with no gas configured.
     */
    fun gasUnit(prefs: EnergyPrefs, meta: Map<String, JSONObject>, stateUnit: (String) -> String?, metricLength: Boolean): String {
        if (prefs.byResource) return ResourceStatistics.unit("gas", prefs, meta, stateUnit, metricLength)
        val gasIds = prefs.sources.filter { it.type == "gas" }.map { it.stat("stat_energy_from") } + prefs.deviceConsumptionGas.map { it.statConsumption }
        val units = gasIds.map { displayUnit(stateUnit, it, it?.let(meta::get)) }
        val unitClass = gasIds.firstNotNullOfOrNull { id -> meta[id]?.optString("unit_class")?.takeIf { it == "volume" || it == "energy" } }
        if (unitClass == "energy") {
            val kWhIds = HashSet<String?>()
            kWhIds += prefs.deviceConsumption.map { it.statConsumption }
            for (s in prefs.sources) when (s.type) {
                "solar" -> kWhIds += s.stat("stat_energy_from")
                "home" -> kWhIds += s.stat("stat_energy_to")
                "battery" -> EnergyStatIds.batteryEnergyStatIds(s).let { kWhIds += it.discharge; kWhIds += it.charge }
                // `.filter((id) => id !== null)`: an explicit null goes, a missing one (`undefined`) stays.
                "grid" -> for (key in listOf("stat_energy_from", "stat_energy_to")) if (s.raw.opt(key) != JSONObject.NULL) kWhIds += s.stat(key)
            }
            val first = units.firstOrNull()
            return if (gasIds.none { it in kWhIds } && first in ENERGY_UNITS && units.all { it == first }) first!! else "kWh"
        }
        val first = units.firstOrNull()
        if (first != null && first in VOLUME_UNITS && units.all { it == first }) return first
        return if (metricLength) "m³" else "ft³"
    }

    /** `getEnergyWaterUnit`: the water meters' volume unit when they all agree, else the unit system's (`L`, or `gal`). */
    fun waterUnit(prefs: EnergyPrefs, meta: Map<String, JSONObject>, stateUnit: (String) -> String?, metricLength: Boolean): String {
        if (prefs.byResource) return ResourceStatistics.unit("water", prefs, meta, stateUnit, metricLength)
        val units = prefs.sources.filter { it.type == "water" }.map { s -> s.stat("stat_energy_from").let { displayUnit(stateUnit, it, it?.let(meta::get)) } }
        val first = units.firstOrNull()
        if (first != null && first in VOLUME_UNITS && units.all { it == first }) return first
        return if (metricLength) "L" else "gal"
    }

    /** `getFossilEnergyConsumption(callWS, start, ids, co2, end, period)`: `energy/fossil_energy_consumption`. */
    fun fossil(start: Long, end: Long?, ids: List<String>, co2: String, period: String): JSONObject {
        val msg = JSONObject().put("type", "energy/fossil_energy_consumption").put("start_time", isoString(start))
        if (end != null) msg.put("end_time", isoString(end))
        return msg.put("energy_statistic_ids", ids.toJson()).put("co2_statistic_id", co2).put("period", period)
    }

    /** `energy/get_prefs`. */
    fun prefs() = JSONObject().put("type", "energy/get_prefs")

    /** `energy/info`. */
    fun info() = JSONObject().put("type", "energy/info")

    /** `recorder/get_statistics_metadata` for [ids]. */
    fun metadata(ids: List<String?>) = JSONObject().put("type", "recorder/get_statistics_metadata").put("statistic_ids", ids.toJson())

    /**
     * `fetchStatistics(callWS, start, end, ids, period, units, types)`: `recorder/statistics_during_period`. A unit
     * HA leaves `undefined` isn't sent, as `JSON.stringify` drops it.
     */
    fun statistics(start: Long, end: Long?, ids: List<String?>, period: String, units: Map<String, String?>, types: List<String>): JSONObject {
        val msg = JSONObject().put("type", "recorder/statistics_during_period").put("start_time", isoString(start))
        if (end != null) msg.put("end_time", isoString(end))
        msg.put("statistic_ids", ids.toJson()).put("period", period)
        msg.put("units", JSONObject().apply { for ((k, v) in units) if (v != null) put(k, v) })
        msg.put("types", JSONArray().apply { types.forEach { put(it) } })
        return msg
    }

    private fun List<String?>.toJson() = JSONArray().also { a -> forEach { a.put(it ?: JSONObject.NULL) } }
}
