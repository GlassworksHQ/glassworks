/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import org.json.JSONObject
import java.time.LocalDateTime
import java.time.OffsetDateTime

/** What HA's solar chart, and its charts of a metered resource (energy-resource-graph-data.ts since 2027.1), draw of their meters. */
enum class EnergyMeter(val type: String, val color: String, val compareStack: String) {
    SOLAR("solar", "--energy-solar-color", "compare"),
    GAS("gas", "--energy-gas-color", "compare-gas"),
    WATER("water", "--energy-water-color", "compare"),
    HEAT("heat", "--energy-heat-color", "compare-heat"),
}

/** HA's solar, gas, water and heat charts: a bar per meter and period, in one stack, and the sun's forecast over them. */
object EnergyMeterGraph {
    private class Meter(val stat: String, val name: String?, val forecasts: List<String>)

    /** `energy/solar_forecast`'s answer: each forecast's watt-hours by time. */
    fun forecasts(answer: JSONObject): Map<String, Map<String, Double>> = answer.keys().asSequence().associateWith { entry ->
        val hours = answer.optJSONObject(entry)?.optJSONObject("wh_hours") ?: JSONObject()
        hours.keys().asSequence().associateWith { (hours.opt(it) as? Number)?.toDouble() ?: 0.0 }
    }

    /** Several sources' periods as one source's (`sumEnergyStatistics`). */
    fun sum(stats: Map<String, List<StatisticValue>>, ids: List<String?>): List<StatisticValue> {
        val summed = LinkedHashMap<Long, StatisticValue>()
        for (id in ids) {
            var before: Long? = null
            for (point in stats[id ?: continue].orEmpty()) {
                val change = point.change ?: continue
                if (point.start == before) continue
                before = point.start
                val there = summed[point.start]
                summed[point.start] = StatisticValue(point.start, there?.end ?: point.end, (there?.change ?: 0.0) + change)
            }
        }
        return summed.values.sortedBy { it.start }
    }

    fun of(meter: EnergyMeter, input: EnergyGraphInput, forecasts: Map<String, Map<String, Double>>? = null, alignForecasts: Boolean = false): EnergyGraph {
        val data = input.data
        val sources = data.prefs.sources.filter { it.type == meter.type }
        val ids = sources.map { it.stat("stat_energy_from") }
        val combined = input.combine && sources.size > 1
        val meters = if (combined) {
            listOf(Meter(meter.type, input.say("energy_distribution.${meter.type}", emptyMap()), sources.flatMap { it.forecasts }.distinct()))
        } else {
            sources.map { Meter(it.stat("stat_energy_from").toString(), it.raw.opt("name") as? String, it.forecasts) }
        }
        fun stats(all: Map<String, List<StatisticValue>>) = if (combined) mapOf(meter.type to sum(all, ids)) else all

        val series = ArrayList<EnergySeries>()
        val compared = data.statsCompare
        if (compared != null) series += bars(meter, input, meters, stats(compared), compare = true)
        // An empty series first, so that the compared period's bars, once there are some, stand before the others.
        else series += EnergySeries("compare-" + (meters.firstOrNull()?.stat ?: "placeholder"), "", meter.type, null, true, emptyList())
        series += bars(meter, input, meters, stats(data.stats), compare = false)
        input.dates.fill(series, input.dates.buckets(series, input.start, input.end, input.period))
        if (meter == EnergyMeter.SOLAR && forecasts != null) series += forecast(input, meters, forecasts, alignForecasts)
        return EnergyGraph(
            series, input.start, input.end, data.compared,
            total = ids.fold(0.0) { sum, id -> sum + (data.stats[id]?.fold(0.0) { acc, p -> acc + (p.change ?: 0.0) } ?: 0.0) },
            // Only 2027.1's charts say what their resource cost.
            cost = if (data.prefs.byResource && meter != EnergyMeter.SOLAR) EnergyCosts(data).total(meter.type) else null,
            unit = when (meter) { EnergyMeter.SOLAR, EnergyMeter.HEAT -> "kWh"; EnergyMeter.GAS -> data.gasUnit; EnergyMeter.WATER -> data.waterUnit },
        )
    }

    private val EnergyPrefs.Source.forecasts: List<String>
        get() = raw.optJSONArray("config_entry_solar_forecast")?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? String } }.orEmpty()

    private fun named(input: EnergyGraphInput, m: Meter): String = m.name?.ifEmpty { null } ?: input.names.label(m.stat)

    private fun bars(meter: EnergyMeter, input: EnergyGraphInput, meters: List<Meter>, stats: Map<String, List<StatisticValue>>, compare: Boolean): List<EnergySeries> =
        meters.mapIndexed { idx, m ->
            val points = ArrayList<EnergyPoint>()
            var before: Long? = null
            for (p in stats[m.stat].orEmpty()) {
                val change = p.change
                if (change == null || change == 0.0 || p.start == before) continue
                points += EnergyPoint(input.dates.midpoint(p.start, p.end, input.period, input.moved.takeIf { compare }), change, p.start)
                before = p.start
            }
            val name = named(input, m).let { if (meter == EnergyMeter.SOLAR) input.say("energy_solar_graph.production", mapOf("name" to it)) else it }
            val stack = when {
                !compare -> meter.type
                input.data.prefs.byResource && meter == EnergyMeter.WATER -> "compare-water"
                else -> meter.compareStack
            }
            EnergySeries((if (compare) "compare-" else "") + m.stat, name, stack, EnergyColor(meter.color, idx), compare, points)
        }

    /** `processForecast`: align each stacked line to the union of the nonempty sources' buckets. */
    private fun forecast(
        input: EnergyGraphInput, meters: List<Meter>, forecasts: Map<String, Map<String, Double>>, align: Boolean,
    ): List<EnergySeries> {
        val until = input.data.end
        val period = EnergyPeriod.suggestedPeriod(input.start, until, input.local, input.now)
        val wall = Wall(input.local)
        val sources = meters.mapNotNull { m ->
            val sums = java.util.TreeMap<Long, Double>()
            for (entry in m.forecasts) for ((date, wh) in forecasts[entry].orEmpty()) {
                val at = time(date, wall) ?: continue
                if (at < input.start || until != null && at > until) continue
                val day = wall.local(at).let { if (period == "month") it.withDayOfMonth(1) else it }
                val floor = if (period == "month" || period == "day") day.toLocalDate().atStartOfDay() else day.withMinute(0).withSecond(0).withNano(0)
                val from = wall.at(floor)
                sums[from] = (sums[from] ?: 0.0) + wh
            }
            if (sums.isEmpty()) null else m to sums
        }
        val shared = if (align) sources.flatMap { it.second.keys }.toSortedSet().toList() else null
        return sources.map { (m, sums) ->
            val times = shared ?: sums.keys.toList()
            val offset = input.dates.midpointOffset(period, times)
            EnergySeries(
                "forecast-" + m.stat, input.say("energy_solar_graph.forecast", mapOf("name" to named(input, m))), "forecast", null, false,
                times.map { at -> EnergyPoint(at + offset, (sums[at] ?: 0.0) / 1000) }, EnergySeries.Line.FORECAST,
            )
        }
    }

    /** JavaScript's `new Date(text)`: the browser's own time for one that names no zone. */
    private fun time(text: String, wall: Wall): Long? =
        runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull() ?: runCatching { wall.at(LocalDateTime.parse(text)) }.getOrNull()
}
