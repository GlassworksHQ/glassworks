/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

/**
 * HA's energy usage chart (hui-energy-usage-graph-card.ts, frontend 20261125.5): what each source gave the home over
 * its periods, stacked up, and what went back to the grid or into the battery, stacked down.
 */
object EnergyUsageGraph {
    /** The flows by HA's names, in the order they're looked up, with their color and place in the stack. */
    private enum class Flow(val key: String, val color: String, val order: Int) {
        TO_GRID("to_grid", "--energy-grid-return-color", 2),
        TO_BATTERY("to_battery", "--energy-battery-in-color", 1),
        FROM_GRID("from_grid", "--energy-grid-consumption-color", 5),
        USED_GRID("used_grid", "--energy-grid-consumption-color", 5),
        USED_SOLAR("used_solar", "--energy-solar-color", 3),
        FROM_BATTERY("from_battery", "--energy-battery-out-color", 4),
        USED_BATTERY("used_battery", "--energy-battery-out-color", 4),
        USED_HOME("used_home", "--primary-color", 6),
    }

    /** The preferences' statistics by flow, their names, and the batteries with a meter per direction. */
    private class Sources(input: EnergyGraphInput, combine: Set<Flow>) {
        val ids = LinkedHashMap<Flow, MutableList<String>>()
        val names = HashMap<Flow, HashMap<String, String>>()
        val solar = input.data.prefs.sources.any { it.type == "solar" }

        /** Each measured battery's series, by what it's summed from. */
        val measured = mapOf(Flow.TO_BATTERY to HashMap<String, List<String?>>(), Flow.FROM_BATTERY to HashMap())

        /** Every battery's statistics, for one series of them all. */
        val batteries = mapOf(Flow.TO_BATTERY to ArrayList<String?>(), Flow.FROM_BATTERY to ArrayList())

        init {
            fun name(flow: Flow, id: String, name: String) { names.getOrPut(flow) { HashMap() }[id] = name }
            fun flow(flow: Flow, id: String) { ids.getOrPut(flow) { ArrayList() } += id }
            for (source in input.data.prefs.sources) {
                val named = (source.raw.opt("name") as? String)?.ifEmpty { null }
                if (source.type == "battery") {
                    val (charge, discharge) = EnergyStatIds.batteryEnergyStatIds(source)
                    val into = charge.firstOrNull().toString()
                    val out = discharge.firstOrNull().toString()
                    flow(Flow.TO_BATTERY, into)
                    flow(Flow.FROM_BATTERY, out)
                    batteries.getValue(Flow.TO_BATTERY) += charge
                    batteries.getValue(Flow.FROM_BATTERY) += discharge
                    EnergyStatIds.batteryFlowStatIds(source)?.let { flows ->
                        measured.getValue(Flow.TO_BATTERY)[into] = charge
                        // What it gave is only what reached the home.
                        measured.getValue(Flow.FROM_BATTERY)[out] = listOfNotNull(flows["battery_to_home"])
                    }
                    val name = named ?: if (EnergyStatIds.isBatteryDirections(source)) input.names.energy(discharge.firstOrNull() ?: charge.firstOrNull() ?: "") else null
                    if (name != null) {
                        name(Flow.TO_BATTERY, into, input.say("energy_sources_table.named_battery_charged", mapOf("name" to name)))
                        name(Flow.FROM_BATTERY, out, input.say("energy_sources_table.named_battery_discharged", mapOf("name" to name)))
                    }
                } else if (source.type == "grid") {
                    val from = source.stat("stat_energy_from")?.ifEmpty { null }
                    val to = source.stat("stat_energy_to")?.ifEmpty { null }
                    if (from != null) {
                        flow(Flow.FROM_GRID, from)
                        if (named != null) name(Flow.FROM_GRID, from, if (to != null) input.say("energy_usage_graph.named_grid_consumed", mapOf("name" to named)) else named)
                    }
                    if (to != null) {
                        flow(Flow.TO_GRID, to)
                        if (named != null) name(Flow.TO_GRID, to, if (from != null) input.say("energy_usage_graph.named_grid_exported", mapOf("name" to named)) else named)
                    }
                }
            }
            if (Flow.FROM_GRID in combine) {
                val grid = input.say("energy_distribution.grid", emptyMap())
                val both = Flow.TO_GRID in ids && Flow.FROM_GRID in ids
                ids[Flow.FROM_GRID]?.let { name(Flow.FROM_GRID, it[0], if (both) input.say("energy_usage_graph.named_grid_consumed", mapOf("name" to grid)) else grid) }
                ids[Flow.TO_GRID]?.let { name(Flow.TO_GRID, it[0], if (both) input.say("energy_usage_graph.named_grid_exported", mapOf("name" to grid)) else grid) }
            }
            if (Flow.FROM_BATTERY in combine) {
                val battery = input.say("energy_distribution.battery", emptyMap())
                ids[Flow.TO_BATTERY]?.let { name(Flow.TO_BATTERY, it[0], input.say("energy_sources_table.named_battery_charged", mapOf("name" to battery))) }
                ids[Flow.FROM_BATTERY]?.let { name(Flow.FROM_BATTERY, it[0], input.say("energy_sources_table.named_battery_discharged", mapOf("name" to battery))) }
            }
        }
    }

    fun of(input: EnergyGraphInput, homeName: String): EnergyGraph {
        val data = input.data
        val combine = HashSet<Flow>()
        if (input.combine) for ((type, flows) in listOf("grid" to listOf(Flow.FROM_GRID, Flow.TO_GRID), "battery" to listOf(Flow.FROM_BATTERY, Flow.TO_BATTERY))) {
            if (data.prefs.sources.count { it.type == type } > 1) combine += flows
        }
        val sources = Sources(input, combine)
        val (summed, summedCompare) = EnergySums.summedData(data.prefs, data.stats, data.statsCompare)
        val (used, usedCompare) = EnergySums.consumptionData(summed, summedCompare)
        val home = (data.prefs.sources.firstOrNull { it.type == "home" }?.raw?.opt("name") as? String)?.ifEmpty { null } ?: homeName

        val series = ArrayList<Pair<Int, EnergySeries>>()
        if (data.statsCompare != null) series += bars(input, sources, combine, data.statsCompare, summedCompare!!, usedCompare!!, home, compare = true)
        // Empty, so that the compared period's bars, once there are some, stand before the others.
        series += 0 to EnergySeries("compare-placeholder", "", if (data.statsCompare != null) "compare" else "usage", null, true, emptyList())
        series += bars(input, sources, combine, data.stats, summed, used, home, compare = false)
        val sorted = series.sortedBy { it.first }.map { it.second }
        input.dates.fill(sorted, input.dates.buckets(sorted, input.start, input.end, input.period))
        return EnergyGraph(
            sorted, input.start, input.end, data.compared, legend(sorted), used.usedTotal.takeIf { it > 0 }, netCost(data), "kWh",
        )
    }

    /** `_getLegendData`: each series that has data, itself or in the period it's compared with. */
    private fun legend(series: List<EnergySeries>): List<EnergyGraph.Entry> {
        val byId = series.associateBy { it.id }
        return series.filter { !it.compare && (it.points.isNotEmpty() || byId["compare-" + it.id]?.points?.isNotEmpty() == true) }
            .map { s -> EnergyGraph.Entry(s.id, listOfNotNull(byId["compare-" + s.id]?.id), s.name) }
    }

    /** `calculateGridNetCost`: what the grid's energy cost less what it paid for, or null for a home without prices. */
    private fun netCost(data: EnergyData): Double? {
        var total: Double? = null
        fun growth(id: String) = EnergySums.sumGrowth(data.stats, listOf(id))
        fun add(energy: String?, cost: String?, sign: Int) {
            if (energy.isNullOrEmpty()) return
            val id = cost?.ifEmpty { null } ?: data.info.costSensor(energy)?.ifEmpty { null } ?: return
            val spent = growth(id)
            if (growth(energy) == null && (spent == null || spent == 0.0)) return
            total = (total ?: 0.0) + sign * (spent ?: 0.0)
        }
        for (source in data.prefs.sources.filter { it.type == "grid" }) {
            add(source.stat("stat_energy_from"), source.stat("stat_cost"), 1)
            add(source.stat("stat_energy_to"), source.stat("stat_compensation"), -1)
        }
        return total
    }

    private fun bars(
        input: EnergyGraphInput, sources: Sources, combine: Set<Flow>, stats: Map<String, List<StatisticValue>>,
        summed: EnergySumData, used: EnergyConsumptionData, home: String, compare: Boolean,
    ): List<Pair<Int, EnergySeries>> {
        val flows = LinkedHashMap<Flow, Map<String, MutableMap<Long, Double>>>()
        for ((flow, ids) in sources.ids) flows[flow] = byStatistic(sources, flow, ids, flow in combine, stats)
        fun series(key: String) = used.series.getValue(key)
        val times = summed.timestamps
        if (sources.solar) flows[Flow.USED_SOLAR] = mapOf(Flow.USED_SOLAR.key to series("used_solar").toMutableMap())

        val toHome = summed.series["battery_to_home"]
        flows[Flow.FROM_BATTERY]?.let { all ->
            // What the batteries gave that never reached the home.
            val lost = LinkedHashMap<Long, Double>()
            var bySource = all
            var usedBattery = series("used_battery")
            if (toHome != null && Flow.FROM_BATTERY !in combine) {
                // A measured battery has bars of its own: only the rest is estimated.
                bySource = all.filterKeys { it !in sources.measured.getValue(Flow.FROM_BATTERY) }
                usedBattery = times.associateWith { usedBattery.getValue(it) - maxOf(toHome[it] ?: 0.0, 0.0) }
                for (t in times) lost[t] = (summed.series["from_battery_totals"]?.get(t) ?: 0.0) - usedBattery.getValue(t)
            } else {
                for (t in times) lost[t] = (summed.series["from_battery"]?.get(t) ?: 0.0) - usedBattery.getValue(t)
            }
            flows[Flow.USED_BATTERY] = mapOf(Flow.USED_BATTERY.key to combinedUsed(bySource, lost, usedBattery))
        }
        flows[Flow.FROM_GRID]?.takeIf { "to_battery" in summed.series }?.let { bySource ->
            // Measured flows can leave some of the grid's energy that no estimate covers.
            val lost = if (toHome == null) series("grid_to_battery") else times.associateWith { (summed.series["from_grid"]?.get(it) ?: 0.0) - series("used_grid").getValue(it) }
            flows[Flow.USED_GRID] = mapOf(Flow.USED_GRID.key to combinedUsed(bySource, lost, series("used_grid")))
        }
        if ("home" in summed.series) {
            flows[Flow.USED_HOME] = mapOf(Flow.USED_HOME.key to times.associateWithTo(LinkedHashMap()) {
                maxOf(0.0, series("used_total").getValue(it) - series("used_grid").getValue(it) - series("used_solar").getValue(it) - series("used_battery").getValue(it))
            })
        }

        val offset = input.dates.midpointOffset(input.period, times)
        return flows.flatMap { (flow, byId) ->
            byId.map { (id, values) ->
                val down = flow == Flow.TO_GRID || flow == Flow.TO_BATTERY
                val points = if (values.isEmpty()) emptyList() else times.map { t ->
                    val v = values[t]?.takeIf { !it.isNaN() } ?: 0.0
                    EnergyPoint((if (compare) input.moved(t) else t) + offset, if (down && v != 0.0) -v else v, t)
                }
                flow.order to EnergySeries(
                    (if (compare) "compare-" else "") + id + "-" + flow.key, name(input, sources, flow, id, home), if (compare) "compare" else "usage",
                    EnergyColor(flow.color, sources.ids[flow]?.lastIndexOf(id)), compare, points,
                )
            }
        }
    }

    /** Each of a flow's statistics by period, in the preferences' order: all in the first one when they're one series. */
    private fun byStatistic(sources: Sources, flow: Flow, ids: List<String>, combined: Boolean, stats: Map<String, List<StatisticValue>>): Map<String, MutableMap<Long, Double>> {
        val sets = ids.associateWithTo(LinkedHashMap<String, MutableMap<Long, Double>>()) { LinkedHashMap() }
        fun put(id: String, values: List<StatisticValue>) { for (v in values) sets.getValue(id)[v.start] = v.change ?: 0.0 }
        if (combined) {
            // The others stay as empty series.
            put(ids[0], EnergyMeterGraph.sum(stats, sources.batteries[flow] ?: ids))
            return sets
        }
        for (id in ids) {
            val summed = sources.measured[flow]?.get(id)
            if (summed != null) put(id, EnergyMeterGraph.sum(stats, summed))
            else {
                val set = sets.getValue(id)
                for (v in stats[id].orEmpty()) if (v.start !in set) set[v.start] = v.change ?: continue
            }
        }
        return sets
    }

    /**
     * `buildCombinedUsed`: in a period where some of the energy never reached the home ([lost]) nobody can say whose it
     * was. With one source its own bar shows what was [used]; with more they lose theirs, and what's used is handed back
     * as a series of its own.
     */
    private fun combinedUsed(bySource: Map<String, MutableMap<Long, Double>>, lost: Map<Long, Double>, used: Map<Long, Double>): MutableMap<Long, Double> {
        val combined = LinkedHashMap<Long, Double>()
        for ((t, notUsed) in lost) {
            if (thousandths(notUsed) == 0.0) continue
            val total = bySource.values.fold(0.0) { sum, s -> sum + (s[t] ?: 0.0) }
            // One with under a hundredth of the energy can't be seen in the bar.
            val giving = bySource.filterValues { (it[t] ?: return@filterValues false) > total * 0.01 }.keys
            for (s in bySource.values) s.remove(t)
            if (giving.size == 1) bySource.getValue(giving.first())[t] = used.getValue(t)
            else if (thousandths(used.getValue(t)) != 0.0) combined[t] = used.getValue(t)
        }
        return combined
    }

    /** Whether [v] is more than noise: HA's `round(v, 3)`. */
    private fun thousandths(v: Double) = Math.floor(v * 1000 + 0.5) / 1000

    private fun name(input: EnergyGraphInput, sources: Sources, flow: Flow, id: String, home: String): String = when (flow) {
        Flow.USED_GRID -> input.say("energy_usage_graph.combined_from_grid", emptyMap())
        Flow.USED_SOLAR -> input.say("energy_usage_graph.consumed_solar", emptyMap())
        Flow.USED_BATTERY -> input.say("energy_usage_graph.consumed_battery", emptyMap())
        Flow.USED_HOME -> home
        else -> sources.names[flow]?.get(id) ?: input.names.label(id)
    }
}
