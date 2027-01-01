/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaFormat

/**
 * HA's power sources chart (power-sources-graph-data.ts, frontend 20261125.5): the power each source gives the home,
 * stacked up from the axis, what goes back to the grid and the batteries under it, and the home's use as a line.
 */
object EnergyPowerGraph {
    private enum class Type(val key: String, val color: String) {
        SOLAR("solar", "--energy-solar-color"), GRID("grid", "--energy-grid-consumption-color"), BATTERY("battery", "--energy-battery-out-color");

        companion object {
            fun of(key: String?) = entries.firstOrNull { it.key == key }
        }
    }

    /** One series up and one down: a type's sources together, or one of them. */
    private class Group(val id: String, val stats: MutableList<String>, val name: String, val up: String, val down: String, val color: EnergyColor)

    /** The types drawn a source at a time (`getSplitTypes`): those with several, unless they're combined. */
    private fun split(prefs: EnergyPrefs, combine: Boolean): Set<Type> =
        if (combine) emptySet() else prefs.sources.filter { rate(it) != null }.mapNotNull { Type.of(it.type) }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys

    private fun rate(source: EnergyPrefs.Source): String? = source.stat("stat_rate")?.ifEmpty { null }

    private const val BTU_PER_HOUR_TO_WATTS = 0.29307107

    /** `getPowerFromState`: a sensor's power in watts, null for a state that isn't a number. */
    fun watts(state: String, unit: String?, january: Boolean): Double? {
        val value = number(state) ?: return null
        if (january && unit == "BTU/h") return value * BTU_PER_HOUR_TO_WATTS
        return value * siPrefix(unit)
    }

    /** `normalizeValueBySIPrefix`: what a number in [unit] is multiplied by to have none (1000 for kW), 1 for a unit without one (a meter's "m"). */
    fun siPrefix(unit: String?): Double = unit?.takeIf { it.length > 1 }?.let { PREFIXES[it[0]] } ?: 1.0

    internal fun number(state: String): Double? = NUMBER.find(state)?.value?.toDoubleOrNull()

    /** What JavaScript's `parseFloat` reads at the start of a text. */
    private val NUMBER = Regex("^\\s*[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?")

    /** Both of Unicode's micro signs are among them. */
    private val PREFIXES = mapOf('T' to 1e12, 'G' to 1e9, 'M' to 1e6, 'k' to 1e3, 'm' to 1e-3, '\u00B5' to 1e-6, '\u03BC' to 1e-6)

    /** `formatPowerShort`: watts without decimals, and more with three at most. */
    fun short(watts: Double, locale: FrontendLocale): String {
        var v = watts
        var unit = 0
        while (Math.abs(v) >= 1000 && unit < UNITS.size - 1) { v /= 1000; unit++ }
        return HaFormat.formatNumberWithUnit(v, UNITS[unit], locale, HaFormat.NumberOptions(maximumFractionDigits = if (unit == 0) 0 else 3))
    }

    private val UNITS = listOf("W", "kW", "MW", "GW", "TW")

    /** `getPowerLegendValues`: each series' power now, and the home's, in watts. */
    fun now(prefs: EnergyPrefs, combine: Boolean, watts: (String) -> Double?): Map<String, Double> {
        val split = split(prefs, combine)
        val out = LinkedHashMap<String, Double>()
        var home: Double? = null
        for (source in prefs.sources) {
            val id = rate(source) ?: continue
            val w = watts(id) ?: continue
            if (source.type == "home") home = (home ?: 0.0) + w
            val type = Type.of(source.type) ?: continue
            val key = if (type in split) type.key + "-" + id else type.key
            out[key] = (out[key] ?: 0.0) + w
        }
        if (out.isEmpty() && home == null) return emptyMap()
        return out + (USAGE to maxOf(0.0, home ?: out.values.fold(0.0, Double::plus)))
    }

    /** The home's use, as a series and in the legend. */
    const val USAGE = "usage"

    /** The chart, with each source's power [watts] now as its last point when the period is [today]. */
    fun of(input: EnergyGraphInput, today: Boolean, watts: (String) -> Double?): EnergyGraph {
        val prefs = input.data.prefs
        val split = split(prefs, input.combine)
        val groups = Type.entries.associateWith { ArrayList<Group>() }
        val counts = HashMap<Type, Int>()
        var home: String? = null
        for (source in prefs.sources) {
            if (source.type == "home") home = rate(source)
            val type = Type.of(source.type) ?: continue
            val idx = counts[type] ?: 0
            counts[type] = idx + 1
            val id = rate(source) ?: continue
            val of = groups.getValue(type)
            if (type in split) of += one(input, type, source, id, idx)
            else {
                val name = input.say("power_graph.${type.key}", emptyMap())
                if (of.isEmpty()) of += Group(type.key, ArrayList(), name, name, name, EnergyColor(type.color, css = true))
                of[0].stats += id
            }
        }
        fun stats(id: String): List<StatisticValue> {
            val live = if (today) watts(id) else null
            return input.data.stats[id].orEmpty() + listOfNotNull(live?.let { StatisticValue(input.now, input.now, null, it / 1000) })
        }
        // Each series up from the axis or down from it: the two would break each other's stack.
        val sums = groups.values.flatten().associate { g -> g.id to sum(g.stats.map(::stats)) }
        val times = sums.values.flatMap { it.keys }.distinct().sorted()
        val series = ArrayList<EnergySeries>()
        fun add(type: Type, up: Boolean, z: Int) = groups.getValue(type).forEach { g ->
            val values = sums.getValue(g.id)
            series += EnergySeries(
                if (up) g.id else g.id + NEGATIVE, if (up) g.up else g.down, if (up) "positive" else "negative", g.color, false,
                times.map { t -> EnergyPoint(t, (values[t] ?: 0.0).let { if (up) maxOf(0.0, it) else minOf(0.0, it) }, t) }, EnergySeries.Line.POWER, z,
            )
        }
        // The grid under the battery under the sun, so that a source at 0 doesn't cover the others.
        add(Type.SOLAR, true, 3)
        add(Type.BATTERY, true, 2)
        add(Type.GRID, true, 1)
        add(Type.BATTERY, false, 4)
        add(Type.GRID, false, 3)

        val meter = home?.let(::stats).orEmpty().filter { it.mean != null }
        val usage = if (series.isEmpty()) meter.map { EnergyPoint((it.start + it.end) / 2, maxOf(0.0, it.mean!!)) } else {
            var at = 0
            times.mapIndexed { i, t ->
                while (at < meter.size - 1 && meter[at + 1].start <= t) at++
                val read = meter.getOrNull(at)?.takeIf { t in it.start..it.end }?.mean
                EnergyPoint(t, maxOf(0.0, read ?: series.fold(0.0) { sum, s -> sum + s.points[i].y }), t)
            }
        }
        val used = input.say("power_graph.usage", emptyMap())
        series += EnergySeries(USAGE, used, USAGE, EnergyColor("--primary-text-color", css = true), false, usage, EnergySeries.Line.USAGE, 5)
        // Above them all, so that a source at 0 doesn't cover the axis.
        if (usage.isNotEmpty()) {
            series += EnergySeries("zero-line", "", "zero", EnergyColor("--secondary-text-color", css = true), false, listOf(EnergyPoint(input.start, 0.0), EnergyPoint(input.end, 0.0)), EnergySeries.Line.ZERO, 6)
        }
        val legend = groups.flatMap { (type, of) -> of.map { g -> EnergyGraph.Entry(g.id, if (type == Type.SOLAR) emptyList() else listOf(g.id + NEGATIVE), g.name) } }
        return EnergyGraph(series, input.start, input.end, input.data.compared, legend + EnergyGraph.Entry(USAGE, emptyList(), used), unit = "kW")
    }

    private const val NEGATIVE = "-negative"

    /** `processData`: what several sources' statistics add up to at each period's middle. */
    private fun sum(stats: List<List<StatisticValue>>): Map<Long, Double> {
        val out = LinkedHashMap<Long, Double>()
        for (set in stats) for (p in set) {
            val middle = (p.start + p.end) / 2
            out[middle] = (out[middle] ?: 0.0) + (p.mean ?: continue)
        }
        return out
    }

    private fun one(input: EnergyGraphInput, type: Type, source: EnergyPrefs.Source, id: String, idx: Int): Group {
        val given = (source.raw.opt("name") as? String)?.ifEmpty { null }
        val name = given ?: input.names.label(id)
        var up = name
        var down = name
        fun words(key: String) = input.say("energy_sources_table.$key", mapOf("name" to name))
        if (given != null && type == Type.BATTERY) {
            up = words("named_battery_discharged")
            down = words("named_battery_charged")
        } else if (given != null && type == Type.GRID && !source.stat("stat_energy_from").isNullOrEmpty() && !source.stat("stat_energy_to").isNullOrEmpty()) {
            up = words("named_grid_imported")
            down = words("named_grid_exported")
        }
        return Group(type.key + "-" + id, mutableListOf(id), name, up, down, EnergyColor(type.color, idx))
    }
}
