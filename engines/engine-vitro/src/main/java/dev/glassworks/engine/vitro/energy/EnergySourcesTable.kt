/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

/**
 * HA's sources table (hui-energy-sources-table-card.ts, frontend 20261125.5): a row for each source of the home's energy,
 * gas and water, what it gave and what that cost, each type's total and what everything cost.
 */
class EnergySourcesTable(
    private val data: EnergyData,
    private val names: EnergyNames,
    /** HA's words, by key after `ui.panel.lovelace.cards.energy.`. */
    private val say: (key: String, args: Map<String, Any?>) -> String,
    private val homeName: String,
    /** The types shown (`types`), null for all of them. */
    types: Set<String>?,
    private val totalsOnly: Boolean,
    combine: Boolean,
    /** The unit a meter is in and the decimals it's shown with, by its statistic. */
    private val shown: (String) -> Pair<String?, Int?>,
) {
    /** A row: a source's, or a [total]. Null energies and costs are cells with nothing in them. */
    class Row(
        val color: EnergyColor?, val label: String, val energy: Double?, val compared: Double?, val unit: String,
        /** Its decimals, null for HA's own. */
        val precision: Int?,
        val cost: Double?, val comparedCost: Double?, val total: Boolean,
        /** What a tap on it opens. */
        val opens: String? = null,
    )

    private val sources = data.prefs.sources.filter { types == null || it.type in types }.groupBy { it.type.orEmpty() }
    private val combine = combine && !totalsOnly
    private val stats = data.stats
    private val before = data.statsCompare
    private val spending = EnergyCosts(data)

    /** Whether the rows have the compared period's numbers under their own. */
    val comparing: Boolean = before != null

    /** `showCosts`: whether any source shown has a cost, which gives the table its column. */
    val costs: Boolean = sources.any { (type, all) ->
        val keys = when (type) {
            "grid" -> listOf("stat_cost", "entity_energy_price", "number_energy_price", "stat_compensation", "entity_energy_price_export", "number_energy_price_export")
            "gas", "water", "heat" -> listOf("stat_cost", "entity_energy_price", "number_energy_price")
            else -> emptyList()
        }
        data.prefs.fixedCosts.any { it.sourceType == type } || all.any { s ->
            keys.any { truthy(s.raw.opt(it)) } ||
                data.prefs.byResource && type in METERED && s.raw.opt("number_energy_price") is Number
        }
    }

    private fun truthy(v: Any?): Boolean = when (v) { is String -> v.isNotEmpty(); is Number -> v.toDouble() != 0.0; else -> v == true }

    /** What some statistics add up to, with their cost, now and in the compared period; [known] when one has any. */
    private class Sum(val known: Boolean, val energy: Double, val compared: Double, val cost: Double, val comparedCost: Double)

    private fun growth(all: Map<String, List<StatisticValue>>?, id: String?): Double? = if (all == null || id == null) null else EnergySums.sumGrowth(all, listOf(id))

    private fun sum(ids: List<String?>, cost: String? = null): Sum {
        val now = ids.map { growth(stats, it) }
        val then = ids.map { growth(before, it) }
        return Sum(
            ids.indices.any { now[it] != null || then[it] != null },
            now.fold(0.0) { s, v -> s + (v ?: 0.0) }, then.fold(0.0) { s, v -> s + (v ?: 0.0) }, growth(stats, cost) ?: 0.0, growth(before, cost) ?: 0.0,
        )
    }

    private fun word(key: String, name: String? = null) = say("energy_sources_table.$key", if (name == null) emptyMap() else mapOf("name" to name))
    private fun kind(type: String) = say("energy_distribution.$type", emptyMap())
    private fun few(type: String) = combine && (sources[type]?.size ?: 0) > 1
    private fun EnergyPrefs.Source.name() = (raw.opt("name") as? String)?.ifEmpty { null }
    private fun EnergyPrefs.Source.id(key: String) = stat(key)?.ifEmpty { null }

    /** A cost statistic: the source's own, else the one Home Assistant keeps for its price. */
    private fun costOf(own: String?, energy: String?) = own ?: data.info.costSensor(energy)?.ifEmpty { null }

    /** The rows, in HA's order. */
    val rows: List<Row> = ArrayList<Row>().apply {
        for ((i, s) in sources["home"].orEmpty().withIndex()) {
            val id = s.stat("stat_energy_to")
            val v = sum(listOf(id))
            if (v.known) add(row(COLORS.getValue("home"), i, id, s.name() ?: homeName.ifEmpty { null }, v.energy, v.compared))
        }
        meters("solar", "kWh")
        batteries()
        val grid = grid()
        val gas = meters("gas", data.gasUnit.orEmpty())
        val water = meters("water", data.waterUnit.orEmpty())
        // HA adds them in this order, which changed in 2027.1. Another order can round a half cent differently.
        val heat = if (data.prefs.byResource) meters("heat", "kWh") else null
        val paid = if (data.prefs.byResource) listOfNotNull(grid, gas, water, heat) else listOfNotNull(gas, grid, water)
        if (paid.size > 1) add(Row(null, word("total_costs"), null, null, "", null, paid.sumOf { it.first }, paid.sumOf { it.second }, total = true))
    }

    private fun row(color: String, i: Int, id: String?, name: String?, energy: Double, compared: Double, unit: String = "kWh", precision: Int? = null, cost: Pair<Double, Double>? = null, opens: Boolean = true) =
        Row(EnergyColor(color, i), name ?: id?.let(names::label).orEmpty(), energy, compared, unit, precision, cost?.first, cost?.second, total = false, opens = id?.takeIf { opens && ':' !in it })

    /** `_renderSimpleCategory`: a row for each meter of [type] and their total; what they cost, null for no cost at all. */
    private fun MutableList<Row>.meters(type: String, unit: String): Pair<Double, Double>? {
        val all = sources[type] ?: return null
        val color = COLORS.getValue(type)
        var energy = 0.0
        var compared = 0.0
        var cost: Pair<Double, Double>? = null
        // Every metered resource follows its meters' decimals since 2027.1, as gas already did.
        val precise = type == "gas" || type in METERED && data.prefs.byResource
        fun decimals(id: String?) = id?.takeIf { precise }?.let(shown)?.let { (u, p) -> p.takeIf { u == unit } }
        for ((i, s) in all.withIndex()) {
            val id = s.stat("stat_energy_from")
            val costId = if (type == "solar") null else costOf(s.id("stat_cost"), id)
            val v = sum(listOf(id), costId)
            if (!v.known && v.cost == 0.0 && v.comparedCost == 0.0) continue
            energy += v.energy
            compared += v.compared
            if (costId != null) cost = (cost?.first ?: 0.0) + v.cost to (cost?.second ?: 0.0) + v.comparedCost
            if (totalsOnly || few(type)) continue
            add(row(color, i, id, s.name(), v.energy, v.compared, unit, decimals(id), if (costId == null) null else v.cost to v.comparedCost))
        }
        if (type != "solar") cost = fixedRows(type, color, cost)
        val precision = all.mapNotNull { decimals(it.stat("stat_energy_from")) }.maxOrNull()
        val alone = totalsOnly || few(type)
        add(Row(if (alone) EnergyColor(color, 0) else null, word("${type}_total"), energy, compared, unit, precision, cost?.first, cost?.second, total = !alone))
        return cost
    }

    private fun MutableList<Row>.batteries() {
        val all = sources["battery"] ?: return
        var energy = 0.0
        var compared = 0.0
        val both = listOf("battery_out" to "named_battery_discharged", "battery_in" to "named_battery_charged")
        val combined = arrayOfNulls<Pair<Double, Double>>(2)
        for ((i, s) in all.withIndex()) {
            val (charge, discharge) = EnergyStatIds.batteryEnergyStatIds(s)
            val out = sum(discharge)
            val into = sum(charge)
            if (!out.known && !into.known) continue
            energy += out.energy - into.energy
            compared += out.compared - into.compared
            if (totalsOnly) continue
            val name = s.name() ?: if (EnergyStatIds.isBatteryDirections(s)) (discharge + charge).firstOrNull()?.let(names::energy) else null
            for ((k, side) in listOf(Triple(discharge, out.energy, out.compared), Triple(charge, -into.energy, -into.compared)).withIndex()) {
                val (ids, v, was) = side
                if (few("battery")) combined[k] = combined[k].let { if (it == null) v to was else it.first + v to it.second + was }
                else add(row(COLORS.getValue(both[k].first), i, ids.firstOrNull(), name?.let { word(both[k].second, it) }, v, was, opens = ids.size == 1))
            }
        }
        for ((k, c) in combined.withIndex()) if (c != null) add(Row(EnergyColor(COLORS.getValue(both[k].first), 0), word(both[k].second, kind("battery")), c.first, c.second, "kWh", null, null, null, total = false))
        add(Row(if (totalsOnly) EnergyColor(COLORS.getValue("battery_out"), 0) else null, word("battery_total"), energy, compared, "kWh", null, null, null, total = !totalsOnly))
    }

    /** The grid's rows, what came in and what went back; its net cost (`calculateGridNetCost`), null without one. */
    private fun MutableList<Row>.grid(): Pair<Double, Double>? {
        val all = sources["grid"] ?: return null
        var energy = 0.0
        var compared = 0.0
        val seen = intArrayOf(0, 0)
        val combined = arrayOfNulls<DoubleArray>(2)
        for (s in all) for (k in 0..1) {
            val id = s.id(SIDES[k].first) ?: continue
            val i = seen[k]++
            val sign = if (k == 0) 1.0 else -1.0
            val v = sum(listOf(id), costOf(s.id(SIDES[k].second), id))
            if (!v.known && v.cost == 0.0 && v.comparedCost == 0.0) continue
            energy += sign * v.energy
            compared += sign * v.compared
            if (totalsOnly) continue
            val four = doubleArrayOf(sign * v.energy, sign * v.compared, sign * v.cost, sign * v.comparedCost)
            if (few("grid")) {
                combined[k] = combined[k]?.let { was -> DoubleArray(4) { was[it] + four[it] } } ?: four
                continue
            }
            val name = s.name()?.let { if (s.id(SIDES[1 - k].first) != null) word(GRID_WORDS[k], it) else it }
            add(row(COLORS.getValue(GRID[k]), i, id, name, four[0], four[1], cost = four[2] to four[3]))
        }
        for (k in 0..1) combined[k]?.let { c ->
            val name = if (all.any { it.id(SIDES[1 - k].first) != null }) word(GRID_WORDS[k], kind("grid")) else kind("grid")
            add(Row(EnergyColor(COLORS.getValue(GRID[k]), 0), name, c[0], c[1], "kWh", null, c[2], c[3], total = false))
        }
        val now = spending.gridNet(all, stats)
        val then = before?.let { spending.gridNet(all, it) }
        val net = if (now == null && then == null) null else (now ?: 0.0) to (then ?: 0.0)
        val color = COLORS.getValue(GRID[0])
        val cost = fixedRows("grid", color, net)
        val metered = all.any { it.id("stat_energy_from") != null || it.id("stat_energy_to") != null }
        if (metered || cost != null) {
            add(Row(if (totalsOnly) EnergyColor(color, 0) else null, word("grid_total"),
                energy.takeIf { metered }, compared.takeIf { metered }, "kWh", null, cost?.first, cost?.second, total = !totalsOnly))
        }
        return cost
    }

    /** HA places charges after the selected meters and before the resource total, even with combined sources. */
    private fun MutableList<Row>.fixedRows(type: String, color: String, initial: Pair<Double, Double>?): Pair<Double, Double>? {
        var total = initial
        for (charge in spending.charges(type)) {
            total = (total?.first ?: 0.0) + (charge.current ?: 0.0) to (total?.second ?: 0.0) + (charge.previous ?: 0.0)
            if (totalsOnly) continue
            val bullet = EnergyColor(color, sources.getValue(type).size + charge.index)
            add(Row(bullet, charge.name?.ifEmpty { null } ?: names.label(charge.sensor), null, null, "", null,
                charge.current, charge.previous, total = false, opens = charge.sensor.takeUnless { ':' in it }))
        }
        return total
    }

    private companion object {
        /** `colorPropertyMap`. */
        val COLORS = mapOf(
            "grid_return" to "--energy-grid-return-color", "grid_consumption" to "--energy-grid-consumption-color", "battery_in" to "--energy-battery-in-color",
            "battery_out" to "--energy-battery-out-color", "solar" to "--energy-solar-color", "gas" to "--energy-gas-color", "water" to "--energy-water-color", "heat" to "--energy-heat-color", "home" to "--primary-color",
        )
        val METERED = setOf("gas", "water", "heat")
        val GRID = listOf("grid_consumption", "grid_return")
        val GRID_WORDS = listOf("named_grid_imported", "named_grid_exported")

        /** A grid source's two sides: each one's energy and its cost or compensation. */
        val SIDES = listOf("stat_energy_from" to "stat_cost", "stat_energy_to" to "stat_compensation")
    }
}
