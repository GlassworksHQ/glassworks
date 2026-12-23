/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.energy.CompareMode
import dev.glassworks.engine.vitro.energy.EnergyCap
import dev.glassworks.engine.vitro.energy.EnergyColor
import dev.glassworks.engine.vitro.energy.EnergyConsumptionData
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyDeviceGraphs
import dev.glassworks.engine.vitro.energy.EnergyDistribution
import dev.glassworks.engine.vitro.energy.EnergyGraph
import dev.glassworks.engine.vitro.energy.EnergyGraphInput
import dev.glassworks.engine.vitro.energy.EnergyInfo
import dev.glassworks.engine.vitro.energy.EnergyMeter
import dev.glassworks.engine.vitro.energy.EnergyMeterGraph
import dev.glassworks.engine.vitro.energy.EnergyNames
import dev.glassworks.engine.vitro.energy.EnergyPeriod
import dev.glassworks.engine.vitro.energy.EnergyPowerGraph
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergyRange
import dev.glassworks.engine.vitro.energy.EnergyRanges
import dev.glassworks.engine.vitro.energy.EnergySankey
import dev.glassworks.engine.vitro.energy.EnergySeries
import dev.glassworks.engine.vitro.energy.EnergyStatIds
import dev.glassworks.engine.vitro.energy.FlowRates
import dev.glassworks.engine.vitro.energy.EnergySumData
import dev.glassworks.engine.vitro.energy.EnergySums
import dev.glassworks.engine.vitro.energy.EnergyTotals
import dev.glassworks.engine.vitro.energy.EnergyUsageGraph
import dev.glassworks.engine.vitro.energy.EnergyZones
import dev.glassworks.engine.vitro.energy.Sankey
import dev.glassworks.engine.vitro.energy.SankeyInput
import dev.glassworks.engine.vitro.energy.SankeyLayout
import dev.glassworks.engine.vitro.energy.SankeyPlace
import dev.glassworks.engine.vitro.energy.StatisticValue
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Vitro's energy model (`dev.glassworks.engine.vitro.energy`) against HA's own: each fixture under `energy/` holds
 * inputs and, as `expected`, what HA's src/data/energy.ts and calc_date.ts (frontend 20261125.1) give for them, as
 * `tools/vitro-parity/energy-oracle.mjs` ran them in the fixture's browser time zone:
 *  - `sums-*`: the preferences' referenced statistics, their batteries, `getSummedData`, `computeConsumptionData` and
 *    the Home overview energy summary's `formatConsumptionShort(locale, used_total, "kWh")`, the solar consumed gauge,
 *    the statistics' growth and the energy distribution card's home ring;
 *  - `format-*`: `formatConsumptionShort`;
 *  - `period-*`: the energy collection's day period, `getSuggestedPeriod` and `shiftToServerTimeZone`;
 *  - `graph-*`: what each of HA's energy charts draws ([dev.glassworks.engine.vitro.energy.EnergyGraph]);
 *  - `sankey-*`: the flow cards' nodes and links, and where HA's layout puts them.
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

    /** HA's charts' series, legend and totals, as the oracle writes them down. */
    private fun graph(fx: JSONObject): Any {
        val stats = stats(fx.getJSONObject("stats"))!!
        val compared = if (fx.has("start_compare")) EnergyRange(ms(fx.getString("start_compare")), ms(fx.getString("end_compare"))) else null
        val metadata = fx.getJSONObject("metadata")
        val states = fx.getJSONObject("states")
        val theme = fx.getJSONObject("theme")
        val local = ZoneId.of(fx.getString("local_time_zone"))
        val data = EnergyData(
            ms(fx.getString("start")), (fx.opt("end") as? String)?.let(::ms), EnergyPrefs.parse(fx.getJSONObject("prefs")), EnergyInfo(fx.getJSONObject("info")), stats, emptyMap(),
            gasUnit = fx.getString("gas_unit"), waterUnit = fx.getString("water_unit"), compared = compared, statsCompare = stats(fx.optJSONObject("stats_compare")),
        )
        val names = object : EnergyNames {
            override fun label(id: String) = states.optJSONObject(id)?.getString("name") ?: metadata.optJSONObject(id)?.getString("name")?.ifEmpty { null } ?: id
            override fun device(id: String) = states.optJSONObject(id)?.opt("device") as? String
        }
        // As `JSON.stringify` writes them.
        val say = { key: String, args: Map<String, Any?> -> key + if (args.isEmpty()) "" else args.entries.joinToString(",", "{", "}") { (k, v) -> JSONObject.quote(k) + ":" + JSONObject.quote(v.toString()) } }
        val now = ms(fx.getString("now"))
        fun input(combine: Boolean = false) = EnergyGraphInput(data, local, now, EnergyPeriod.endOfDay(now, dev.glassworks.engine.vitro.energy.Wall(local)), say, names, combine)
        fun color(c: EnergyColor?, compare: Boolean = false, line: EnergySeries.Line? = null) = when {
            line == EnergySeries.Line.FORECAST -> theme.getString("--primary-text-color")
            c == null -> null
            else -> "#%06x".format(c.of(fx.getBoolean("dark")) { (theme.opt(it) as? String)?.let { hex -> hex.removePrefix("#").toInt(16) } }) + if (compare) "7F" else ""
        }
        fun series(g: EnergyGraph) = g.series.map { s ->
            val line = s.line
            // A tap on a line says the time its point is at, which HA has nothing else for.
            if (line != null) for (p in s.points) assertTrue("${s.id} at ${p.x}", p.start == null || p.start == p.x)
            mapOf(
                // HA leaves out the stack of the lines that aren't on one.
                "id" to s.id, "name" to s.name, "stack" to if (line == EnergySeries.Line.USAGE || line == EnergySeries.Line.ZERO) "" else s.stack, "type" to if (line == null) "bar" else "line",
                "color" to color(s.color, s.compare, line), "z" to if (line == null || line == EnergySeries.Line.FORECAST) null else s.z,
                "data" to s.points.map { p ->
                    // A line's points carry no period; a bar's do, unless HA filled it in.
                    listOf(p.x, p.y, if (line == null) p.start else null, mapOf(EnergyCap.FLAT to "flat", EnergyCap.TOP to "top", EnergyCap.BOTTOM to "bottom")[p.cap] ?: "")
                },
            )
        }
        val english = locale(fx.getJSONObject("locale"))
        fun watts(id: String) = states.optJSONObject(id)?.let { EnergyPowerGraph.watts(it.getString("state"), it.getJSONObject("attributes").getString("unit_of_measurement")) }
        val opens = { id: String -> ":" !in id && states.has(id) }
        val total = { v: Double -> EnergySums.kWh(v, english) }
        fun legend(g: EnergyGraph, values: Map<String, String> = emptyMap(), opens: Boolean = false) = g.legend.map { l ->
            mapOf("id" to l.id, "secondary" to l.secondary, "name" to l.name, "value" to (values[l.id] ?: l.value), "opens" to if (opens) l.opens else null)
        }
        fun all(combine: Boolean): Map<String, Any?> {
            val i = input(combine)
            fun meter(m: EnergyMeter, forecasts: Map<String, Map<String, Double>>? = null) = EnergyMeterGraph.of(m, i, forecasts).let { mapOf("series" to series(it), "total" to it.total) }
            val usage = EnergyUsageGraph.of(i, "Home")
            val power = EnergyPowerGraph.of(i, today = LocalDate.ofInstant(Instant.ofEpochMilli(now), local) == LocalDate.ofInstant(Instant.ofEpochMilli(data.start), local), watts = ::watts)
            val values = EnergyPowerGraph.now(data.prefs, combine, ::watts).mapValues { EnergyPowerGraph.short(it.value, english) }
            return mapOf(
                "solar" to meter(EnergyMeter.SOLAR, fx.optJSONObject("forecasts")?.let(EnergyMeterGraph::forecasts)), "gas" to meter(EnergyMeter.GAS), "water" to meter(EnergyMeter.WATER),
                "usage" to mapOf("series" to series(usage), "legend" to legend(usage), "total" to usage.total, "cost" to usage.cost),
                "power" to mapOf("series" to series(power), "legend" to legend(power, values)),
            )
        }
        fun detail(max: Int?) = EnergyDeviceGraphs.detail(input(), max, total, opens).let { mapOf("series" to series(it), "legend" to legend(it, opens = true)) }
        fun devices(hide: Boolean, max: Int?, pie: Boolean): Map<String, Any?> {
            val name = EnergyDeviceGraphs.names(input(), "energy_devices_graph.untracked")
            val all = EnergyDeviceGraphs.totals(input(), hide, pie)
            val shown = all.sortedByDescending { it.value }.take(max ?: all.size)
            fun called(id: String) = if (id == EnergyDeviceGraphs.UNTRACKED) say("energy_devices_graph.untracked_consumption", emptyMap()) else name(id)
            return mapOf(
                "slices" to shown.map { mapOf("id" to it.id, "name" to called(it.id), "value" to it.value, "color" to color(it.color), "compared" to it.compared) },
                "legend" to shown.map { mapOf("id" to it.id, "name" to called(it.id), "value" to EnergySums.kWh(it.value, english), "opens" to (it.id != EnergyDeviceGraphs.UNTRACKED && opens(it.id))) },
                "total" to if (pie) all.fold(0.0) { sum, d -> sum + d.value } else null,
            )
        }
        fun axis(fine: Boolean) = input().axis(fine).let { mapOf("min" to it.min, "max" to it.max, "splits" to it.splits) }
        return mapOf(
            "axis" to axis(false), "axis_fine" to axis(true),
            "apart" to all(false), "combined" to all(true), "detail" to detail(null), "detail_two" to detail(2),
            "devices" to devices(hide = false, max = null, pie = false), "devices_apart" to devices(hide = true, max = 2, pie = false), "devices_pie" to devices(hide = false, max = null, pie = true),
        )
    }

    /** HA's flow cards' nodes and links, and where its layout puts them, as the oracle writes them down. */
    private fun sankey(fx: JSONObject): Any {
        val states = fx.getJSONObject("states")
        val rooms = fx.getJSONObject("registries")
        val theme = fx.getJSONObject("theme")
        fun has(id: String, key: String) = (states.optJSONObject(id)?.opt(key) as? String)
        val names = object : EnergyNames {
            override fun label(id: String) = has(id, "name") ?: (fx.getJSONObject("metadata").optJSONObject(id)?.opt("name") as? String)?.ifEmpty { null } ?: id
            override fun device(id: String) = has(id, "device")
        }
        val place = place@{ id: String ->
            val entity = rooms.getJSONObject("entities").optJSONObject(id)?.takeIf { states.has(id) } ?: return@place null
            val area = (entity.opt("area_id") as? String) ?: (entity.opt("device_id") as? String)?.let { rooms.getJSONObject("devices").getJSONObject(it).opt("area_id") as? String } ?: return@place null
            val room = rooms.getJSONObject("areas").getJSONObject(area)
            val floor = (room.opt("floor_id") as? String)?.let { rooms.getJSONObject("floors").getJSONObject(it) }
            SankeyPlace(area, room.getString("name"), floor?.getString("floor_id"), floor?.getString("name"), floor?.opt("level") as? Int)
        }
        val say = { key: String, args: Map<String, Any?> -> key + if (args.isEmpty()) "" else args.entries.joinToString(",", "{", "}") { (k, v) -> JSONObject.quote(k) + ":" + JSONObject.quote(v.toString()) } }
        val prefs = EnergyPrefs.parse(fx.getJSONObject("prefs"))
        val stats = stats(fx.getJSONObject("stats"))!!
        val data = EnergyData(0L, 86_400_000L, prefs, EnergyInfo(JSONObject()), stats, emptyMap())
        fun boxes(sankey: Sankey, vertical: Boolean): Any {
            val box = fx.getJSONArray("boxes").getJSONArray(if (vertical) 1 else 0)
            val layout = SankeyLayout(sankey, vertical, box.getDouble(0), box.getDouble(1))
            fun at(across: Double, along: Double) = if (vertical) listOf(across, along) else listOf(along, across)
            return mapOf(
                "boxes" to layout.boxes.sortedBy { it.node.id }.map { listOf(it.node.id) + at(it.at, it.along) + at(it.size, SankeyLayout.DEEP) },
                "bands" to layout.bands.sortedBy { "${it.from.id} > ${it.to.id}" }.map { b ->
                    listOf("${b.from.id} > ${b.to.id}", b.size) + at(b.points[0].at, b.points[0].along) + b.points.drop(1).flatMap { at(it.at, it.along) + if (it.bend) 1 else 0 }
                },
            )
        }
        fun drawn(sankey: Sankey) = if (!sankey.flows) null else mapOf(
            "nodes" to sankey.nodes.map { n ->
                val color = "#%06x".format(n.color.of(fx.getBoolean("dark")) { (theme.opt(it) as? String)?.let { hex -> hex.removePrefix("#").toInt(16) } })
                mapOf("id" to n.id, "label" to n.label, "value" to n.value, "color" to color, "index" to n.index, "opens" to n.opens, "group" to n.group)
            },
            "links" to sankey.links.map { listOf(it.source, it.target, it.value) }, "wide" to boxes(sankey, false), "tall" to boxes(sankey, true),
        )
        return fx.getJSONArray("configs").let { a -> List(a.length()) { a.getJSONObject(it) } }.map { config ->
            val input = SankeyInput(
                prefs, say, names, place, states::has, { states.optJSONObject(it)?.getJSONObject("attributes")?.getString("friendly_name") }, "Home",
                config.optBoolean("combine_sources", !fx.optBoolean("meters")), config.optBoolean("group_by_floor", true), config.optBoolean("group_by_area", true), config.optDouble("max_devices", EnergySankey.MOST_DEVICES.toDouble()),
            )
            fun flow(type: String, unit: String?) = drawn(EnergySankey(input).flowing(type) { id -> states.optJSONObject(id)?.let { FlowRates.rate(it.getString("state"), it.getJSONObject("attributes").opt("unit_of_measurement") as? String, unit) } })
            if (fx.optBoolean("meters")) mapOf(
                "water" to drawn(EnergySankey(input).metered("water", data)), "gas" to drawn(EnergySankey(input).metered("gas", data)),
                "water-flow" to flow("water", null), "gas-flow" to flow("gas", fx.optString("gas_unit").ifEmpty { null }),
            ) else mapOf(
                "energy" to drawn(EnergySankey(input).energy(data)),
                "power" to drawn(EnergySankey(input).power { id -> states.optJSONObject(id)?.let { EnergyPowerGraph.watts(it.getString("state"), it.getJSONObject("attributes").getString("unit_of_measurement")) } }),
            )
        }
    }

    /** `badges-*.json`: what each energy badge says of a home, its label and its number. */
    private fun badges(fx: JSONObject): Any = fx.getJSONArray("homes").let { homes ->
        (0 until homes.length()).map { i ->
            val home = homes.getJSONObject(i)
            val prefs = EnergyPrefs.parse(home.getJSONObject("prefs"))
            val locale = locale(home.optJSONObject("locale") ?: fx.getJSONObject("locale"))
            val states = home.getJSONObject("states")
            val read = { id: String -> states.optJSONObject(id)?.let { EnergyTotals.Reading(it.getString("state"), it.getJSONObject("attributes").opt("unit_of_measurement") as? String) } }
            fun label(own: String) = home.optJSONObject("config")?.optString("title")?.ifEmpty { null } ?: own
            mapOf(
                "power" to listOf(label("power_total_title"), EnergyTotals.powerText(EnergyTotals.power(prefs, read), locale)),
                "gas" to listOf(label("gas_total_title"), EnergyTotals.flowText(EnergyTotals.flow(prefs, EnergyTotals.GAS, read), locale)),
                "water" to listOf(label("water_total_title"), EnergyTotals.flowText(EnergyTotals.flow(prefs, EnergyTotals.WATER, read), locale)),
            )
        }
    }

    /** Where [expected] and [actual] first differ, by its path. */
    private fun difference(expected: Any?, actual: Any?, at: String = ""): String? = when {
        expected is Map<*, *> && actual is Map<*, *> ->
            if (expected.keys != actual.keys) "$at: ${expected.keys} is ${actual.keys}" else expected.keys.firstNotNullOfOrNull { difference(expected[it], actual[it], "$at.$it") }
        expected is List<*> && actual is List<*> ->
            expected.indices.firstNotNullOfOrNull { i -> if (i < actual.size) difference(expected[i], actual[i], "$at[$i]") else "$at[$i]: ${expected[i]} is missing" }
                ?: if (actual.size > expected.size) "$at: ${actual[expected.size]} is extra" else null
        expected == actual -> null
        else -> "$at: $expected is $actual"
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
                "graph" -> graph(fx)
                "sankey" -> sankey(fx)
                "badges" -> badges(fx)
                else -> error("${f.name}: a fixture's name starts with sums-, format-, period-, ranges-, graph-, sankey- or badges-")
            }
            difference(canon(fx.get("expected")), canon(actual))?.let { throw AssertionError("${f.name}$it") }
            assertEquals(f.name, canon(fx.get("expected")), canon(actual))
        }
    }
}
