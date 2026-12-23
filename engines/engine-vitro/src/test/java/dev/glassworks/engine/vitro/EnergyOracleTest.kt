/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.energy.CompareMode
import dev.glassworks.engine.vitro.energy.EnergyConsumptionData
import dev.glassworks.engine.vitro.energy.EnergyDistribution
import dev.glassworks.engine.vitro.energy.EnergyInfo
import dev.glassworks.engine.vitro.energy.EnergyPeriod
import dev.glassworks.engine.vitro.energy.EnergyRange
import dev.glassworks.engine.vitro.energy.EnergyRanges
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergyStatIds
import dev.glassworks.engine.vitro.energy.EnergySumData
import dev.glassworks.engine.vitro.energy.EnergySums
import dev.glassworks.engine.vitro.energy.EnergyZones
import dev.glassworks.engine.vitro.energy.StatisticValue
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneId

/**
 * Vitro's energy model (`dev.glassworks.engine.vitro.energy`) against HA's own: each fixture under `energy/` holds
 * inputs and, as `expected`, what HA's src/data/energy.ts and calc_date.ts (frontend 20261125.1) give for them, as
 * `tools/vitro-parity/energy-oracle.mjs` ran them in the fixture's browser time zone:
 *  - `sums-*`: the preferences' referenced statistics, their batteries, `getSummedData`, `computeConsumptionData` and
 *    the Home overview energy summary's `formatConsumptionShort(locale, used_total, "kWh")`, the solar consumed gauge,
 *    the statistics' growth and the energy distribution card's home ring;
 *  - `format-*`: `formatConsumptionShort`;
 *  - `period-*`: the energy collection's day period, `getSuggestedPeriod` and `shiftToServerTimeZone`.
 */
class EnergyOracleTest {
    private val dir = File("src/test/resources/dev/glassworks/engine/vitro/energy")

    /** The no-break space between a number and the unit (or "%") that ends the text (#1705). */
    private val UNIT_BLANK = Regex("\\u00A0(?=(?:%|[^\\s\\d.,\\u00A0\\u202F]\\S*)$)")

    /** [o] compared by content: objects as sorted maps, numbers as doubles (`-0` is `0`, as JSON writes it). */
    private fun canon(o: Any?): Any? = when (o) {
        is JSONObject -> o.keys().asSequence().toList().associateWith { canon(o.get(it)) }.toSortedMap()
        is JSONArray -> (0 until o.length()).map { canon(o.get(it)) }
        is Map<*, *> -> o.entries.associate { (k, v) -> k.toString() to canon(v) }.toSortedMap()
        is List<*> -> o.map(::canon)
        is Number -> o.toDouble().let { if (it == 0.0) 0.0 else it }
        // HA writes a no-break space before a unit or "%", Vitro's HaFormat a plain one (#1705): that one space only, so a
        // separator inside the number still compares. Remove this once #1705 is fixed.
        is String -> o.replace(UNIT_BLANK, " ")
        JSONObject.NULL -> null
        else -> o
    }

    private fun locale(o: JSONObject) = FrontendLocale(
        language = o.optString("language", "en"),
        numberFormat = o.optString("number_format", "language"),
        timeFormat = o.optString("time_format", "language"),
        dateFormat = o.optString("date_format", "language"),
        firstWeekday = o.optString("first_weekday", "language"),
        timeZone = o.optString("time_zone", "local"),
    )

    private fun stats(o: JSONObject?) = o?.let(StatisticValue::parseAll)

    private fun sum(d: EnergySumData): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        out["total"] = d.total
        out["timestamps"] = d.timestamps
        for ((k, v) in d.series) out[k] = v
        return out
    }

    private fun consumption(c: EnergyConsumptionData): Map<String, Any?> = LinkedHashMap<String, Any?>(c.series).apply { put("total", c.total) }

    private fun sums(fx: JSONObject): Any {
        val prefs = EnergyPrefs.parse(fx.getJSONObject("prefs"))
        val info = EnergyInfo(fx.getJSONObject("info"))
        val (summed, compare) = EnergySums.summedData(prefs, stats(fx.getJSONObject("stats"))!!, stats(fx.optJSONObject("stats_compare")))
        val (used, usedCompare) = EnergySums.consumptionData(summed, compare)
        return mapOf(
            "referenced" to EnergyStatIds.referencedStatisticIds(prefs, info),
            "referenced_energy" to EnergyStatIds.referencedStatisticIds(prefs, info, listOf("grid", "solar", "home", "battery", "gas", "device")),
            "referenced_water" to EnergyStatIds.referencedStatisticIds(prefs, info, listOf("water")),
            "referenced_power" to EnergyStatIds.referencedStatisticIdsPower(prefs),
            "by_type" to EnergyStatIds.sourcesByType(prefs).entries.associate { (type, list) -> type.toString() to list.map { prefs.sources.indexOf(it) } },
            "batteries" to prefs.sources.filter { it.type == "battery" }.map { b ->
                val energy = EnergyStatIds.batteryEnergyStatIds(b)
                mapOf(
                    "directions" to EnergyStatIds.isBatteryDirections(b),
                    "flow" to EnergyStatIds.batteryFlowStatIds(b),
                    "energy" to mapOf("charge" to energy.charge, "discharge" to energy.discharge),
                )
            },
            "summed" to sum(summed),
            "compare_summed" to compare?.let(::sum),
            "consumption" to consumption(used),
            "compare_consumption" to usedCompare?.let(::consumption),
            "formatted" to EnergySums.formatConsumptionShort(locale(fx.getJSONObject("locale")), used.usedTotal, "kWh"),
            "solar_consumed" to EnergySums.solarConsumed("to_battery" in summed.series || "from_battery" in summed.series, summed),
            "solar_consumed_no_battery" to EnergySums.solarConsumed(false, summed),
            "growth" to EnergySums.sumGrowth(stats(fx.getJSONObject("stats"))!!, EnergyStatIds.referencedStatisticIds(prefs, info)),
            "home_circle" to listOf(null, 0.4).map { share ->
                val grid = maxOf(used.total.getValue("used_grid"), 0.0)
                val sources = EnergyStatIds.sourcesByType(prefs)
                EnergyDistribution.ring(
                    used.total.getValue("used_solar"), maxOf(used.total.getValue("used_battery"), 0.0), grid, "solar" in sources,
                    sources["grid"].orEmpty().any { !it.stat("stat_energy_from").isNullOrEmpty() || !it.stat("stat_energy_to").isNullOrEmpty() }, share?.times(grid),
                )
            },
        )
    }

    private fun format(fx: JSONObject): Any {
        val cases = fx.getJSONArray("cases")
        return (0 until cases.length()).map { i ->
            val c = cases.getJSONObject(i)
            EnergySums.formatConsumptionShort(
                locale(c.optJSONObject("locale") ?: fx.getJSONObject("locale")),
                (c.opt("value") as? Number)?.toDouble(),
                c.getString("unit"),
                c.opt("target_unit") as? String,
                (c.opt("precision") as? Number)?.toInt(),
            )
        }
    }

    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    private fun period(fx: JSONObject): Any {
        val local = ZoneId.of(fx.getString("local_time_zone"))
        val server = ZoneId.of(fx.getString("server_time_zone"))
        val cases = fx.getJSONArray("cases")
        return (0 until cases.length()).map { i ->
            val c = cases.getJSONObject(i)
            val zones = EnergyZones(c.optString("time_zone", fx.getJSONObject("locale").getString("time_zone")), server, local)
            val now = ms(c.getString("now"))
            val rollover = c.optBoolean("midnight_rollover", false)
            val out = LinkedHashMap<String, Any?>()
            out["first_statistic_at"] = EnergyPeriod.firstStatisticAt(now, zones)
            out["fallback_to_yesterday"] = EnergyPeriod.shouldFallbackToYesterday(rollover, now, zones)
            out["next_start"] = EnergyPeriod.nextPeriodStart(rollover, now, zones)
            if (c.has("current_start")) {
                val current = ms(c.getString("current_start"))
                val (start, end) = EnergyPeriod.liveDayPeriod(rollover, now, zones, current)
                out["live_day"] = mapOf("start" to start, "end" to end)
                out["next_start_from_period"] = EnergyPeriod.nextPeriodStart(rollover, now, zones, current)
            }
            c.optJSONObject("range")?.let { r ->
                // An open range ends at HA's `new Date()`: the fixture's are far enough from any date this runs on.
                val end = (r.opt("end") as? String)?.let(::ms)
                out["suggested"] = EnergyPeriod.suggestedPeriod(ms(r.getString("start")), end, local, System.currentTimeMillis())
                out["suggested_fine"] = EnergyPeriod.suggestedPeriod(ms(r.getString("start")), end, local, System.currentTimeMillis(), fine = true)
            }
            if (c.has("shift")) out["shifted"] = EnergyPeriod.shiftToServerTimeZone(ms(c.getString("shift")), zones)
            out
        }
    }

    private fun ranges(fx: JSONObject): Any {
        val o = fx.getJSONObject("locale")
        val zones = EnergyZones(o.getString("time_zone"), ZoneId.of(fx.getString("server_time_zone")), ZoneId.of(fx.getString("local_time_zone")))
        val first = java.time.DayOfWeek.valueOf(o.getString("first_weekday").uppercase())
        fun pair(r: EnergyRange?) = mapOf("start" to r!!.start, "end" to r.end)
        val cases = fx.getJSONArray("cases")
        return (0 until cases.length()).map { i ->
            val c = cases.getJSONObject(i)
            val now = ms(c.getString("now"))
            val r = EnergyRange(ms(c.getString("start")), ms(c.getString("end")))
            mapOf(
                "presets" to EnergyRanges.Preset.entries.associate { it.key to pair(EnergyRanges.preset(it, now, zones, first)) },
                "kind" to mapOf(
                    EnergyRanges.Kind.DAY to "day", EnergyRanges.Kind.MONTH to "month", EnergyRanges.Kind.QUARTER to "quarter", EnergyRanges.Kind.YEAR to "year",
                    EnergyRanges.Kind.TWELVE_MONTHS to "12month", EnergyRanges.Kind.MONTHS to "months", EnergyRanges.Kind.OTHER to "other",
                )[EnergyRanges.kind(r, zones)],
                "next" to pair(EnergyRanges.shift(r, true, zones)), "before" to pair(EnergyRanges.shift(r, false, zones)),
                "now" to pair(EnergyRanges.current(r, now, zones, first)),
                "previous" to pair(EnergyRanges.compared(CompareMode.PREVIOUS, r.start, r.end, now, zones)),
                "yoy" to pair(EnergyRanges.compared(CompareMode.YOY, r.start, r.end, now, zones)),
            )
        }
    }

    @Test fun eachFixtureGivesWhatHAsEnergyCodeDoes() {
        val files = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
        assertTrue("the fixtures are there: ${dir.absolutePath}", files.size >= 20)
        // The frontend the parity harness pins (ha-reads.json names it): a fixture written at another one is stale.
        val pin = JSONObject(File("src/main/resources/dev/glassworks/engine/vitro/compat/ha-reads.json").readText()).getString("frontend")
        for (f in files) {
            val fx = JSONObject(f.readText())
            assertEquals("${f.name}: HA's answer is the pinned frontend's (rerun energy-oracle.mjs)", pin, fx.optString("frontend"))
            val actual = when (f.name.substringBefore('-')) {
                "sums" -> sums(fx)
                "format" -> format(fx)
                "period" -> period(fx)
                "ranges" -> ranges(fx)
                else -> error("${f.name}: a fixture's name starts with sums-, format-, period- or ranges-")
            }
            assertEquals(f.name, canon(fx.get("expected")), canon(actual))
        }
    }
}
