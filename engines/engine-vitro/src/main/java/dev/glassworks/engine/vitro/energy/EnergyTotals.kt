/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaRelease
import org.json.JSONObject

/**
 * What Home Assistant's energy badges say of now (frontend 20261125.5, `src/panels/lovelace/badges/energy/`): the home's power,
 * and how fast its gas and its water flow, from the sensors in its energy settings.
 */
object EnergyTotals {
    /** A sensor's state and unit. */
    class Reading(val state: String, val unit: String?)

    /** The kinds of source a total reads: `hui-power-total-badge`'s own, or the one of a meter ([GAS], [WATER]). */
    val POWER = setOf("solar", "home", "grid", "battery")
    val GAS = setOf("gas")
    val WATER = setOf("water")
    val HEAT = setOf("heat")

    /** The meters a badge can name since 2027.1 (`resource`), whatever its type. */
    val METERS = setOf("gas", "water", "heat")

    /**
     * The meter a badge of [type] shows, or null when it's none of these. [resource] counts from 2027.1, and one HA has no rate
     * for is its error (NewerCards).
     */
    internal fun meterOf(type: String, resource: Any?, haConfig: JSONObject): String? {
        val own = when (type) { "gas-total" -> "gas"; "water-total" -> "water"; "energy-rate-total" -> null; else -> return null }
        if (!HaRelease.has(HaChange.ENERGY_RESOURCES, haConfig)) return own
        return if (resource == null || resource == JSONObject.NULL) own else (resource as? String)?.takeIf { it in METERS }
    }

    /** The sensors [types]' sources are read from now. */
    fun sensors(prefs: EnergyPrefs, types: Set<String>): Set<String> = prefs.sources.filter { it.type in types }.mapNotNullTo(LinkedHashSet()) { rate(it) }

    private fun rate(source: EnergyPrefs.Source): String? = source.stat("stat_rate")?.ifEmpty { null }

    /**
     * `_computeTotalPower`, in watts: what the home's own sensor says, if the settings have one that says a number. Else what comes
     * in from the sun, the grid and the battery, less what goes out. Never less than nothing.
     */
    fun power(prefs: EnergyPrefs, read: (String) -> Reading?, january: Boolean): Double {
        fun watts(source: EnergyPrefs.Source): Double? = rate(source)?.let(read)?.let { EnergyPowerGraph.watts(it.state, it.unit, january) }
        prefs.sources.firstOrNull { it.type == "home" && rate(it) != null }?.let(::watts)?.let { return maxOf(0.0, it) }
        // HA adds the subtotals in this order. A running sum can round differently at half a display unit.
        var solar = 0.0
        var fromGrid = 0.0
        var toGrid = 0.0
        var fromBattery = 0.0
        var toBattery = 0.0
        for (source in prefs.sources) {
            if (source.type !in POWER || source.type == "home") continue
            val value = watts(source) ?: continue
            when (source.type) {
                "solar" -> solar += maxOf(0.0, value)
                "grid" -> if (value > 0) fromGrid += value else toGrid -= value
                "battery" -> if (value > 0) fromBattery += value else toBattery -= value
            }
        }
        return maxOf(0.0, fromGrid + solar + fromBattery - toGrid - toBattery)
    }

    /** 2027.1's `computeTotalPower`: [types]' meters added up in watts, each never less than nothing. */
    fun metered(prefs: EnergyPrefs, types: Set<String>, read: (String) -> Reading?): Double =
        prefs.sources.filter { it.type in types }.mapNotNull(::rate).mapNotNull(read)
            .fold(0.0) { sum, r -> sum + maxOf(0.0, EnergyPowerGraph.watts(r.state, r.unit, january = true) ?: 0.0) }

    /**
     * `computeTotalFlowRate`: [types]' sensors added up in the unit of the first that says a number and has one, "" without any.
     * A unit HA doesn't know is added as it is.
     */
    fun flow(prefs: EnergyPrefs, types: Set<String>, read: (String) -> Reading?): Pair<Double, String> {
        var into: String? = null
        var total = 0.0
        for (s in prefs.sources) {
            if (s.type !in types) continue
            val r = rate(s)?.let(read) ?: continue
            val value = maxOf(0.0, EnergyPowerGraph.number(r.state) ?: continue)
            val unit = r.unit?.ifEmpty { null } ?: continue
            if (into == null) into = unit
            val from = FlowRates.litersPerMinute(unit)
            val to = FlowRates.litersPerMinute(into)
            total += if (unit == into || from == null || to == null) value else value * from / to
        }
        return total to into.orEmpty()
    }

    /** The badge's number: watts, or kilowatts with two decimals at most from 1000 up, however it rounds. */
    fun powerText(watts: Double, locale: FrontendLocale): String =
        if (watts >= 1000) HaFormat.formatNumberWithUnit(watts / 1000, "kW", locale, HaFormat.NumberOptions(maximumFractionDigits = 2))
        else HaFormat.formatNumberWithUnit(watts, "W", locale, HaFormat.NumberOptions(maximumFractionDigits = 0))

    /** The badge's number for a [flow], with one decimal at most. */
    fun flowText(flow: Pair<Double, String>, locale: FrontendLocale): String =
        HaFormat.formatNumberWithUnit(flow.first, flow.second, locale, HaFormat.NumberOptions(maximumFractionDigits = 1))
}
