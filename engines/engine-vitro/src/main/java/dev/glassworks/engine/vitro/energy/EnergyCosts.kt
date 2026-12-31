/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

/** HA data/energy.ts, calculateFlowCost, calculateGridNetCost and calculateResourceCost. */
internal class EnergyCosts(private val data: EnergyData) {
    class Charge(
        val name: String?, val sensor: String, val index: Int,
        val current: Double?, val previous: Double?,
    )

    /** A charge has a row when either period has data. A zero is data. Keep the configured order for its color. */
    fun charges(type: String): List<Charge> = data.prefs.fixedCosts.filter { it.sourceType == type }.mapIndexedNotNull { index, fixed ->
        val id = data.info.fixedCostSensor(fixed.id) ?: return@mapIndexedNotNull null
        val now = EnergySums.sumGrowth(data.stats, listOf(id))
        val then = data.statsCompare?.let { EnergySums.sumGrowth(it, listOf(id)) }
        if (now == null && then == null) null else Charge(fixed.name, id, index, now, then)
    }

    private fun flow(source: EnergyPrefs.Source, energyKey: String, costKey: String, stats: Map<String, List<StatisticValue>>): Double? {
        val energy = source.stat(energyKey)?.ifEmpty { null } ?: return null
        val id = source.stat(costKey)?.ifEmpty { null } ?: data.info.costSensor(energy)?.ifEmpty { null } ?: return null
        val value = EnergySums.sumGrowth(stats, listOf(id)) ?: 0.0
        if (value == 0.0 && EnergySums.sumGrowth(stats, listOf(energy)) == null) return null
        return value
    }

    fun gridNet(sources: List<EnergyPrefs.Source>, stats: Map<String, List<StatisticValue>>): Double? {
        var total: Double? = null
        for (source in sources) {
            val cost = flow(source, "stat_energy_from", "stat_cost", stats)
            val credit = flow(source, "stat_energy_to", "stat_compensation", stats)
            if (cost != null || credit != null) total = (total ?: 0.0) + (cost ?: 0.0) - (credit ?: 0.0)
        }
        return total
    }

    /** A fixed cost only counts alongside a source of its resource. */
    fun total(resource: String): Double? {
        val type = if (resource == "electricity") "grid" else resource
        val sources = data.prefs.sources.filter { it.type == type }
        if (sources.isEmpty()) return null
        val usage = if (type == "grid") gridNet(sources, data.stats)
            else sources.mapNotNull { flow(it, "stat_energy_from", "stat_cost", data.stats) }.reduceOrNull(Double::plus)
        val fixed = charges(type).mapNotNull { it.current }.reduceOrNull(Double::plus)
        return if (fixed == null) usage else (usage ?: 0.0) + fixed
    }
}
