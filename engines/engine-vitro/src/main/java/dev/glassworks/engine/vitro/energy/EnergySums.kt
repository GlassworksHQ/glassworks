/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaFormat
import org.json.JSONArray
import org.json.JSONObject

/** One of a statistic's periods (`recorder/statistics_during_period`): its start and end (epoch ms) and its `change`, or its `mean`. */
class StatisticValue(val start: Long, val end: Long, val change: Double?, val mean: Double? = null) {
    companion object {
        /** A period as `recorder/statistics_during_period` answers it, or null without a start. */
        fun parse(o: JSONObject): StatisticValue? {
            val start = (o.opt("start") as? Number)?.toLong() ?: return null
            val end = (o.opt("end") as? Number)?.toLong() ?: start
            val change = (o.opt("change") as? Number)?.toDouble()
            return StatisticValue(start, end, change, (o.opt("mean") as? Number)?.toDouble())
        }

        /** `recorder/statistics_during_period`'s answer: each statistic's periods, in its order. */
        fun parseAll(result: JSONObject?): Map<String, List<StatisticValue>> {
            val out = LinkedHashMap<String, List<StatisticValue>>()
            result?.keys()?.forEach { id ->
                val a = result.optJSONArray(id) ?: JSONArray()
                out[id] = (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::parse) }
            }
            return out
        }
    }
}

/**
 * HA's `EnergySumData`: each flow's energy by period start (`from_grid`, `to_grid`, `solar`, `to_battery`, …, only the
 * flows the preferences have), its total, and every period start, in HA's order.
 */
class EnergySumData(
    val series: Map<String, Map<Long, Double>>,
    val total: Map<String, Double>,
    val timestamps: List<Long>,
)

/** HA's `EnergyConsumptionData`: where the energy used came from, by period start, and in total. */
class EnergyConsumptionData(val series: Map<String, Map<Long, Double>>, val total: Map<String, Double>) {
    /** `consumption.total.used_total`: the energy used over the whole period. */
    val usedTotal: Double get() = total.getValue(USED_TOTAL)

    companion object {
        const val USED_TOTAL = "used_total"

        /** HA's `outData` keys, in its order. */
        val KEYS = listOf(USED_TOTAL, "grid_to_battery", "battery_to_grid", "solar_to_battery", "solar_to_grid", "used_solar", "used_grid", "used_battery")
    }
}

/**
 * HA's sums of the energy statistics (src/data/energy.ts, frontend 20261125.1): `getSummedData`,
 * `computeConsumptionData`, `computeConsumptionSingle` and `formatConsumptionShort`. Sums are added in HA's order, as
 * floating-point sums depend on it.
 */
object EnergySums {
    /** `getSummedData(data)`: [stats] summed, and [statsCompare] too when there is one. */
    fun summedData(prefs: EnergyPrefs, stats: Map<String, List<StatisticValue>>, statsCompare: Map<String, List<StatisticValue>>?): Pair<EnergySumData, EnergySumData?> =
        summedDataPartial(prefs, stats) to statsCompare?.let { summedDataPartial(prefs, it) }

    private fun summedDataPartial(prefs: EnergyPrefs, stats: Map<String, List<StatisticValue>>): EnergySumData {
        val statIds = LinkedHashMap<String, MutableList<String?>>()
        val batteries = ArrayList<EnergyPrefs.Source>()
        for (source in prefs.sources) {
            when (source.type) {
                "solar" -> { statIds.getOrPut("solar") { ArrayList() } += source.stat("stat_energy_from"); continue }
                "home" -> { statIds["home"] = mutableListOf(source.stat("stat_energy_to")); continue }
                "battery" -> {
                    batteries += source
                    val (charge, discharge) = EnergyStatIds.batteryEnergyStatIds(source)
                    val toBattery = statIds["to_battery"]
                    if (toBattery != null) {
                        toBattery += charge
                        statIds.getValue("from_battery") += discharge
                    } else {
                        statIds["to_battery"] = charge.toMutableList()
                        statIds["from_battery"] = discharge.toMutableList()
                    }
                    continue
                }
                "grid" -> {}
                else -> continue
            }
            source.stat("stat_energy_from")?.takeIf { it.isNotEmpty() }?.let { statIds.getOrPut("from_grid") { ArrayList() } += it }
            source.stat("stat_energy_to")?.takeIf { it.isNotEmpty() }?.let { statIds.getOrPut("to_grid") { ArrayList() } += it }
        }
        if (batteries.any(EnergyStatIds::isBatteryDirections)) {
            for (key in EnergyStatIds.BATTERY_FLOW_KEYS) {
                statIds[key] = batteries.flatMap { b -> listOfNotNull(EnergyStatIds.batteryFlowStatIds(b)?.get(key)) }.toMutableList()
            }
            val totals = batteries.filter { !EnergyStatIds.isBatteryDirections(it) }
            statIds["to_battery_totals"] = totals.flatMap { EnergyStatIds.batteryEnergyStatIds(it).charge }.toMutableList()
            statIds["from_battery_totals"] = totals.flatMap { EnergyStatIds.batteryEnergyStatIds(it).discharge }.toMutableList()
        }

        val series = LinkedHashMap<String, Map<Long, Double>>()
        val total = LinkedHashMap<String, Double>()
        val timestamps = LinkedHashSet<Long>()
        for ((key, ids) in statIds) {
            val byStart = LinkedHashMap<Long, Double>()
            var sum = 0.0
            for (id in ids) {
                for (stat in stats[id ?: continue] ?: continue) {
                    val v = stat.change ?: continue
                    sum += v
                    byStart[stat.start] = byStart[stat.start]?.let { it + v } ?: v
                    timestamps += stat.start
                }
            }
            series[key] = byStart
            total[key] = sum
        }
        // `Array.from(timestamps).sort()`: JavaScript's default sort, which compares numbers as text.
        return EnergySumData(series, total, timestamps.sortedBy { it.toString() })
    }

    /** `computeConsumptionData(data, compareData)`. */
    fun consumptionData(data: EnergySumData, compareData: EnergySumData? = null): Pair<EnergyConsumptionData, EnergyConsumptionData?> =
        consumptionDataPartial(data) to compareData?.let(::consumptionDataPartial)

    private fun consumptionDataPartial(data: EnergySumData): EnergyConsumptionData {
        val series = LinkedHashMap<String, LinkedHashMap<Long, Double>>()
        val total = LinkedHashMap<String, Double>()
        for (k in EnergyConsumptionData.KEYS) { series[k] = LinkedHashMap(); total[k] = 0.0 }
        // `data[key]` is an object when the key is there, even an empty one: truthy.
        val measured = EnergyStatIds.BATTERY_FLOW_KEYS.any { it in data.series }
        val fromGrid = data.series["from_grid"]
        val toGrid = data.series["to_grid"]
        val solar = data.series["solar"]
        val toBattery = if (measured) data.series["to_battery_totals"] else data.series["to_battery"]
        val fromBattery = if (measured) data.series["from_battery_totals"] else data.series["from_battery"]
        for (t in data.timestamps) {
            val homeUsed = data.series["home"]?.get(t)
            val r = consumptionSingle(
                ConsumptionInput(
                    fromGrid = fromGrid?.let { it[t] ?: 0.0 },
                    toGrid = toGrid?.let { it[t] ?: 0.0 },
                    solar = solar?.let { it[t] ?: 0.0 },
                    toBattery = toBattery?.let { it[t] ?: 0.0 },
                    fromBattery = fromBattery?.let { it[t] ?: 0.0 },
                ),
                measured = if (!measured) null else EnergyStatIds.BATTERY_FLOW_KEYS.associateWith { data.series[it]?.get(t) ?: 0.0 },
            )
            val usedTotal = if (homeUsed != null) maxOf(homeUsed, 0.0) else r.usedTotal
            fun put(key: String, v: Double) { series.getValue(key)[t] = v; total[key] = total.getValue(key) + v }
            put("used_total", usedTotal)
            put("used_grid", r.usedGrid)
            put("used_solar", r.usedSolar)
            put("used_battery", r.usedBattery)
            put("grid_to_battery", r.gridToBattery)
            put("battery_to_grid", r.batteryToGrid)
            put("solar_to_battery", r.solarToBattery)
            put("solar_to_grid", r.solarToGrid)
        }
        return EnergyConsumptionData(series, total)
    }

    /** One period's meters: null for a meter the preferences don't have (HA's `undefined`), not 0. */
    data class ConsumptionInput(val fromGrid: Double?, val toGrid: Double?, val solar: Double?, val toBattery: Double?, val fromBattery: Double?)

    /** One period's flows: HA's `ConsumptionResult`. */
    data class ConsumptionResult(
        val usedSolar: Double,
        val usedGrid: Double,
        val usedBattery: Double,
        val usedTotal: Double,
        val gridToBattery: Double,
        val batteryToGrid: Double,
        val solarToBattery: Double,
        val solarToGrid: Double,
    )

    /** JavaScript's `x || 0` for a number. */
    private fun or0(x: Double?): Double = if (x == null || x.isNaN() || x == 0.0) 0.0 else x

    /** `inferConsumption(data, usedTotal)`: HA's consumption priority, solar first, then the battery, then the grid. */
    private fun inferConsumption(data: ConsumptionInput, usedTotalIn: Double?): ConsumptionResult {
        var toGrid = maxOf(or0(data.toGrid), 0.0)
        var toBattery = maxOf(or0(data.toBattery), 0.0)
        var solar = maxOf(or0(data.solar), 0.0)
        var fromGrid = maxOf(or0(data.fromGrid), 0.0)
        var fromBattery = maxOf(or0(data.fromBattery), 0.0)
        val usedTotal = usedTotalIn ?: (or0(fromGrid) + or0(solar) + or0(fromBattery) - or0(toGrid) - or0(toBattery))
        var gridToBattery = 0.0
        var remaining = maxOf(usedTotal, 0.0)
        // Grid input beyond the consumption must be charging the battery, before solar fills it.
        val excessGridIn = maxOf(0.0, minOf(toBattery, fromGrid - remaining))
        gridToBattery += excessGridIn
        toBattery -= excessGridIn
        fromGrid -= excessGridIn
        val solarToBattery = minOf(solar, toBattery)
        toBattery -= solarToBattery
        solar -= solarToBattery
        val solarToGrid = minOf(solar, toGrid)
        toGrid -= solarToGrid
        solar -= solarToGrid
        val batteryToGrid = minOf(fromBattery, toGrid)
        fromBattery -= batteryToGrid
        val gridToBattery2 = minOf(fromGrid, toBattery)
        gridToBattery += gridToBattery2
        fromGrid -= gridToBattery2
        val usedSolar = minOf(remaining, solar)
        remaining -= usedSolar
        val usedBattery = minOf(fromBattery, remaining)
        remaining -= usedBattery
        val usedGrid = minOf(remaining, fromGrid)
        return ConsumptionResult(usedSolar, usedGrid, usedBattery, usedTotal, gridToBattery, batteryToGrid, solarToBattery, solarToGrid)
    }

    /**
     * `computeConsumptionSingle(data, {measured, used_total})`: one period split into flows. Batteries with direction
     * statistics give [measured] (by [EnergyStatIds.BATTERY_FLOW_KEYS]), and only what they leave over is estimated.
     */
    fun consumptionSingle(data: ConsumptionInput, measured: Map<String, Double?>? = null, usedTotal: Double? = null): ConsumptionResult {
        if (measured == null) return inferConsumption(data, usedTotal)
        fun clamp(v: Double?) = maxOf(or0(v), 0.0)
        val gridToBattery = clamp(measured["grid_to_battery"])
        val solarToBattery = clamp(measured["solar_to_battery"])
        val batteryToHome = clamp(measured["battery_to_home"])
        val batteryToGrid = clamp(measured["battery_to_grid"])
        val fromGrid = clamp(data.fromGrid)
        val toGrid = clamp(data.toGrid)
        val solar = clamp(data.solar)
        // A flow without a configured meter never passed one, so it stays out of the home load.
        fun metered(meter: Double?, flow: Double) = if (meter == null) 0.0 else flow
        val toBattery = clamp(data.toBattery) + metered(data.fromGrid, gridToBattery) + metered(data.solar, solarToBattery)
        val fromBattery = clamp(data.fromBattery) + batteryToHome + metered(data.toGrid, batteryToGrid)
        val used = usedTotal ?: (fromGrid + solar + fromBattery - toGrid - toBattery)
        val inferred = inferConsumption(
            ConsumptionInput(
                fromGrid = maxOf(fromGrid - gridToBattery, 0.0),
                toGrid = maxOf(toGrid - batteryToGrid, 0.0),
                solar = maxOf(solar - solarToBattery, 0.0),
                toBattery = data.toBattery,
                fromBattery = data.fromBattery,
            ),
            maxOf(used - batteryToHome, 0.0),
        )
        return inferred.copy(
            gridToBattery = inferred.gridToBattery + gridToBattery,
            solarToBattery = inferred.solarToBattery + solarToBattery,
            batteryToGrid = inferred.batteryToGrid + batteryToGrid,
            usedBattery = inferred.usedBattery + batteryToHome,
            usedTotal = used,
        )
    }

    /** `calculateStatisticsSumGrowth(stats, ids)`: the change of every one of [ids] over the period; null when none has one. */
    fun sumGrowth(stats: Map<String, List<StatisticValue>>, ids: List<String?>): Double? =
        ids.mapNotNull { id -> stats[id]?.mapNotNull { it.change }?.takeIf { it.isNotEmpty() }?.reduce(Double::plus) }.takeIf { it.isNotEmpty() }?.reduce(Double::plus)

    /**
     * `calculateSolarConsumedGauge(hasBattery, data)`: the share of the solar energy used at home, in percent, null when
     * none was made. Solar energy that goes through a battery is followed, what went in last coming out first; what
     * comes out of a battery that's empty of it was stored before the period, and isn't counted.
     */
    fun solarConsumed(hasBattery: Boolean, data: EnergySumData): Double? {
        val made = or0(data.total["solar"])
        if (made == 0.0) return null
        val flows = consumptionData(data).first
        if (!hasBattery) return flows.total.getValue("used_solar") / made * 100
        var consumed = 0.0
        var returned = 0.0
        class Stored(val solar: Boolean, var value: Double)
        val battery = ArrayDeque<Stored>()
        for (t in data.timestamps) {
            fun flow(key: String) = or0(flows.series.getValue(key)[t])
            consumed += flow("used_solar")
            returned += flow("solar_to_grid")
            flow("grid_to_battery").let { if (it != 0.0) battery += Stored(false, it) }
            flow("solar_to_battery").let { if (it != 0.0) battery += Stored(true, it) }
            /** Takes [amount] out of the battery; how much of it was solar. */
            fun drain(amount: Double): Double {
                var rest = amount
                var solar = 0.0
                while (rest > 0 && battery.isNotEmpty()) {
                    val last = battery.last()
                    val taken = if (rest >= last.value) battery.removeLast().value else rest.also { last.value -= it }
                    if (last.solar) solar += taken
                    rest -= taken
                }
                return solar
            }
            consumed += drain(flow("used_battery"))
            returned += drain(flow("battery_to_grid"))
        }
        val total = consumed + returned
        return if (total != 0.0) consumed / total * 100 else null
    }

    private val ENERGY_UNITS = listOf("Wh", "kWh", "MWh", "GWh", "TWh")

    /** The kWh in one [unit] of a battery's capacity (`BATTERY_CAPACITY_UNITS`: Wh, kWh or MWh), null for another. */
    fun kwhIn(unit: String?): Double? = ENERGY_UNITS.take(3).indexOf(unit).takeIf { it >= 0 }?.let { Math.pow(1000.0, it - 1.0) }

    /**
     * `formatConsumptionShort(locale, consumption, unit, targetUnit, displayPrecision)`: an energy in the unit that keeps
     * it between 1 and 1000 (or [targetUnit]), with 2, 1 or no decimals for under 10, under 100 and more. Another unit
     * (m³) is written as it is.
     */
    fun formatConsumptionShort(locale: FrontendLocale, consumption: Double?, unit: String, targetUnit: String? = null, displayPrecision: Int? = null): String {
        val (v, picked) = inUnit(consumption, unit, targetUnit)
        val options = if (displayPrecision != null && picked == unit) {
            HaFormat.NumberOptions(minimumFractionDigits = displayPrecision, maximumFractionDigits = displayPrecision)
        } else {
            HaFormat.NumberOptions(maximumFractionDigits = shortFractionDigits(v))
        }
        return HaFormat.formatNumberWithUnit(v, picked, locale, options)
    }

    /** `formatNumberWithUnit(value, "kWh", locale)`: two decimals at most, as the charts' legends and totals have it. */
    fun kWh(value: Double, locale: FrontendLocale): String = used(value, "kWh", locale)

    /** The same in another resource's [unit]. */
    fun used(value: Double, unit: String, locale: FrontendLocale): String = HaFormat.formatNumberWithUnit(value, unit, locale, HaFormat.NumberOptions(maximumFractionDigits = 2))

    /** The unit [formatConsumptionShort] writes [consumption] in. */
    fun shortUnit(consumption: Double?, unit: String): String = inUnit(consumption, unit, null).second

    private fun inUnit(consumption: Double?, unit: String, targetUnit: String?): Pair<Double, String> {
        var v = or0(consumption)
        val target = targetUnit?.let { ENERGY_UNITS.indexOf(it) } ?: -1
        var index = ENERGY_UNITS.indexOf(unit)
        if (index >= 0) {
            while (if (target > -1) target < index else Math.abs(v) < 1 && index > 0) { v *= 1000; index-- }
            while (if (target > -1) target > index else Math.abs(v) >= 1000 && index < ENERGY_UNITS.size - 1) { v /= 1000; index++ }
        }
        return v to (if (index >= 0) ENERGY_UNITS[index] else unit)
    }

    private fun shortFractionDigits(value: Double): Int {
        val abs = Math.abs(value)
        return if (abs < 10) 2 else if (abs < 100) 1 else 0
    }
}
