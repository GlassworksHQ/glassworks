/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import kotlin.math.max
import kotlin.math.min

/**
 * What HA's energy distribution card shows of [data] (hui-energy-distribution-card.ts `render()`, frontend 20261125.5):
 * each source's energy, the flows between them, the home's ring and the unit they share. Energies are in kWh; a source
 * the preferences don't have is null.
 */
class EnergyDistribution(private val data: EnergyData) {
    private val types = EnergyStatIds.sourcesByType(data.prefs)
    private fun growth(type: String): Double? = types[type]?.let { list -> EnergySums.sumGrowth(data.stats, list.map { it.stat("stat_energy_from") }) ?: 0.0 }

    val hasGrid = types["grid"].orEmpty().any { !it.stat("stat_energy_from").isNullOrEmpty() || !it.stat("stat_energy_to").isNullOrEmpty() }
    val hasReturn = types["grid"].orEmpty().any { !it.stat("stat_energy_to").isNullOrEmpty() }
    val hasSolar = "solar" in types
    val hasBattery = "battery" in types

    /** The home source's own name, for the home's label; null for Home Assistant's own. */
    val homeName: String? = types["home"]?.firstOrNull()?.stat("name")?.takeIf { it.isNotEmpty() }

    /** The batteries, whose charge the card shows while the period is still going. */
    val batteries: List<EnergyPrefs.Source> = types["battery"].orEmpty()

    /** Gas and water, in [EnergyData.gasUnit] and [EnergyData.waterUnit]. */
    val gas: Double? = growth("gas")
    val water: Double? = growth("water")

    private val sums = EnergySums.summedData(data.prefs, data.stats, null).first
    private val used = EnergySums.consumptionData(sums).first.total
    private fun total(key: String) = sums.total[key] ?: 0.0
    private fun flow(key: String) = used.getValue(key)

    val fromGrid: Double = total("from_grid")
    val returned: Double? = if (hasReturn) total("to_grid") else null
    val solar: Double? = if (hasSolar) total("solar") else null
    val batteryIn: Double? = if (hasBattery) total("to_battery") else null
    val batteryOut: Double? = if (hasBattery) total("from_battery") else null
    val home: Double = max(0.0, flow("used_total"))

    val solarToHome: Double = if (hasSolar) flow("used_solar") else 0.0
    val solarToGrid: Double = if (hasSolar && hasGrid) flow("solar_to_grid") else 0.0
    val solarToBattery: Double = if (hasSolar && hasBattery) flow("solar_to_battery") else 0.0
    val batteryToHome: Double = if (hasBattery) max(flow("used_battery"), 0.0) else 0.0
    val batteryToGrid: Double = if (hasBattery && hasGrid) flow("battery_to_grid") else 0.0
    val gridToBattery: Double = if (hasBattery && hasGrid) flow("grid_to_battery") else 0.0
    val gridToHome: Double = if (hasGrid) max(flow("used_grid"), 0.0) else 0.0

    /** What's returned beyond the solar and the battery's: a generator the preferences don't name. */
    val homeToGrid: Double = max((returned ?: 0.0) - solarToGrid - batteryToGrid, 0.0)

    /** The grid energy made from fossil fuel, null without a CO2 signal. */
    private val fossil: Double? = if (hasGrid && data.co2SignalEntity != null) data.fossilEnergyConsumption?.values?.sum() else null

    /** The grid energy made without it: the card's low-carbon circle. */
    val lowCarbon: Double? = fossil?.let { fromGrid - it }

    /** The home's ring, by where its energy came from. */
    val ring: Map<String, Double> = ring(
        solarToHome, batteryToHome, gridToHome, hasSolar, hasGrid,
        // Only the part the home used, not what the grid charged the battery with.
        fossil?.let { if (gridToHome != fromGrid) it * (gridToHome / fromGrid) else it },
    )

    private val all = gridToHome + homeToGrid + solarToHome + solarToGrid + solarToBattery + batteryToHome + gridToBattery + batteryToGrid

    /** How long a dot takes along a [flow]'s line, in seconds: 1 for all the energy there is, up to 6 for next to none. */
    private fun seconds(flow: Double): Double = 6 - flow / all * 5

    /** A dot moving along the line [path], in [seconds], the theme's `--energy-[color]-color`: from its end with [reverse]. */
    data class Dot(val path: String, val color: String, val seconds: Double, val reverse: Boolean = false)

    /** Every dot the card moves, one per flow (`renderEnergyFlowDots`), by HA's path ids. */
    fun dots(): List<Dot> {
        fun dot(path: String, color: String, value: Double, reverse: Boolean = false) = if (flows(value)) Dot(path, color, seconds(value), reverse) else null
        return listOfNotNull(
            // Gas and water run at one speed, whatever they are, and with any use at all.
            gas?.takeIf { it != 0.0 }?.let { Dot("gas", "gas", 2.0) },
            water?.takeIf { it != 0.0 }?.let { Dot("water", "water", 2.0) },
            dot("return", "grid-return", solarToGrid),
            dot("solar", "solar", solarToHome),
            dot("grid", "grid-consumption", gridToHome),
            dot("grid", "grid-return", homeToGrid, reverse = true),
            dot("battery-solar", "battery-in", solarToBattery),
            dot("battery-house", "battery-out", batteryToHome),
            dot("battery-grid", "grid-consumption", gridToBattery, reverse = true),
            dot("battery-grid", "grid-return", batteryToGrid),
        )
    }

    private val largest = listOf(lowCarbon ?: 0.0, solar ?: 0.0, returned ?: 0.0, fromGrid, home, batteryIn ?: 0.0, batteryOut ?: 0.0).max()

    /** The unit every circle in kWh is written in: the one the largest takes. */
    val unit: String = EnergySums.shortUnit(largest, "kWh")

    companion object {
        /** The circumference of the home's ring: a radius of 38 px (`ENERGY_DISTRIBUTION_HOME_CIRCLE_CIRCUMFERENCE`). */
        const val CIRCUMFERENCE = 238.76104

        /** `hasFlow`: a difference of sums that rounds to 0 Wh is noise. */
        fun flows(value: Double): Boolean = Math.round(value * 1000) > 0

        /**
         * `computeEnergyDistributionHomeCircleArcs`: the length of each part of the ring, by HA's names (`solar`, `battery`,
         * `lowCarbon`, `highCarbon`, `grid`); none when the home used nothing.
         */
        fun ring(solar: Double, battery: Double, grid: Double, hasSolar: Boolean, hasGrid: Boolean, highCarbon: Double?): Map<String, Double> {
            val s = max(solar, 0.0)
            val b = max(battery, 0.0)
            val g = max(grid, 0.0)
            val sum = s + b + g
            if (sum <= 0) return emptyMap()
            fun share(v: Double) = CIRCUMFERENCE * (v / sum)
            val out = LinkedHashMap<String, Double>()
            if (hasSolar) out["solar"] = share(s)
            if (b > 0) out["battery"] = share(b)
            if (hasGrid && highCarbon != null) {
                val high = min(max(highCarbon, 0.0), g)
                out["highCarbon"] = share(high)
                out["lowCarbon"] = share(g - high)
                out["grid"] = share(high)
            } else if (hasGrid) {
                out["grid"] = share(g)
            }
            return out
        }

        /**
         * The batteries' charge together, in percent, each weighted by its capacity (one without a capacity counts as the
         * mean of those that have one); null when none says its own. [state] gives a sensor's state and unit.
         */
        fun charge(batteries: List<EnergyPrefs.Source>, state: (String) -> Pair<String, String?>?): Double? {
            val known = batteries.mapNotNull { b ->
                val soc = b.stat("stat_soc")?.takeIf { it.isNotEmpty() }?.let(state)?.first?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }
                soc?.let { it to capacity(b, state) }
            }
            if (known.isEmpty()) return null
            val capacities = known.mapNotNull { it.second }
            val mean = if (capacities.isEmpty()) 1.0 else capacities.average()
            return known.sumOf { (soc, c) -> soc * (c ?: mean) } / known.sumOf { (_, c) -> c ?: mean }
        }

        /** `getBatteryCapacity`, in kWh. */
        private fun capacity(b: EnergyPrefs.Source, state: (String) -> Pair<String, String?>?): Double? {
            val entity = b.stat("entity_capacity")?.takeIf { it.isNotEmpty() }
            val c = if (entity == null) (b.raw.opt("capacity") as? Number)?.toDouble() else state(entity)?.let { (value, unit) ->
                EnergySums.kwhIn(unit)?.let { f -> value.trim().toDoubleOrNull()?.times(f) }
            }
            return c?.takeIf { it.isFinite() && it > 0 }
        }
    }
}
