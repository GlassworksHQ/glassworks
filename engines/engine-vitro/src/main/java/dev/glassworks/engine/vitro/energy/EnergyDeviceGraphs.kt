/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

/**
 * What HA's two device charts draw: what each device used of [resource] beside or over what no device took. Electricity's is
 * measured against the home's own use, any other's against what its meters gave.
 */
class EnergyDeviceGraphs(private val input: EnergyGraphInput, private val resource: String = EnergyPrefs.ELECTRICITY) {
    /** A device's total over the period, and over the one it's compared with. */
    class Device(val id: String, val color: EnergyColor, val value: Double, val compared: Double?)

    private class Devices(val listed: List<EnergyPrefs.DeviceConsumption>) {
        val all = listed.mapNotNull { d -> d.statConsumption?.let { it to (d.raw.opt("included_in_stat") as? String)?.ifEmpty { null } } }
        val children = all.filter { it.second != null }.groupBy({ it.second!! }, { it.first })
    }

    private val devices = Devices(input.data.prefs.devicesOf(resource))

    /** The meters of a resource that isn't electricity. */
    private val meters: List<String>? = if (resource == EnergyPrefs.ELECTRICITY) null
        else input.data.prefs.sources.filter { it.type == resource }.mapNotNull { it.stat("stat_energy_from") }

    /** What the home used by period and in all, in the compared period too; null where nothing says so (`showUntracked`). */
    private class Used(val byPeriod: Map<Long, Double>, val total: Double)

    private val used: Pair<Used, Used?>? by lazy {
        val data = input.data
        if (meters != null) return@lazy if (meters.isEmpty()) null else gave(data.stats) to data.statsCompare?.let(::gave)
        val (sums, sumsCompared) = EnergySums.summedData(data.prefs, data.stats, data.statsCompare)
        if (listOf("from_grid", "solar", "from_battery", "home").none { it in sums.series }) return@lazy null
        fun of(c: EnergyConsumptionData) = Used(c.series.getValue(EnergyConsumptionData.USED_TOTAL), c.usedTotal)
        EnergySums.consumptionData(sums, sumsCompared).let { (now, then) -> of(now) to then?.let(::of) }
    }

    /** `computeSourceConsumption`. */
    private fun gave(stats: Map<String, List<StatisticValue>>): Used {
        val out = HashMap<Long, Double>()
        for (id in meters.orEmpty()) for (p in stats[id].orEmpty()) p.change?.let { out[p.start] = (out[p.start] ?: 0.0) + it }
        return Used(out, meters.orEmpty().fold(0.0) { sum, id -> sum + growth(stats, id) })
    }

    /** The devices' names (`computeEnergyDeviceLabels`), with what's said of one that others are behind. */
    fun names(behind: String): (String) -> String {
        val labels = input.names.devices(devices.listed) { it.statConsumption }
        return { id -> (labels[id] ?: input.names.label(id)) + if (id in devices.children) " (" + input.say(behind, emptyMap()) + ")" else "" }
    }

    private fun growth(stats: Map<String, List<StatisticValue>>, id: String) = EnergySums.sumGrowth(stats, listOf(id)) ?: 0.0

    /**
     * hui-energy-devices-graph-card.ts: the devices' totals in the preferences' order, each without the devices behind it
     * ([hideCompound] leaves out one that has some), and what no device took ([untracked]) when the whole is drawn.
     */
    fun totals(hideCompound: Boolean, untracked: Boolean): List<Device> {
        val data = input.data
        val compared = data.statsCompare
        fun own(stats: Map<String, List<StatisticValue>>, id: String): Double {
            val value = growth(stats, id)
            return value - minOf(value, devices.children[id].orEmpty().fold(0.0) { sum, child -> sum + growth(stats, child) })
        }
        val out = ArrayList<Device>()
        devices.all.forEachIndexed { idx, (id, _) ->
            if (hideCompound && id in devices.children) return@forEachIndexed
            // HA keeps negative corrections on leaf meters here. The comparison still subtracts children.
            val current = if (hideCompound) growth(data.stats, id) else own(data.stats, id)
            out += Device(id, EnergyColor(graph = idx), current, compared?.let { own(it, id) })
        }
        if (untracked) {
            val rest = used?.let { it.first.total - out.fold(0.0) { sum, d -> sum + d.value } } ?: 0.0
            if (rest > 0) out += Device(UNTRACKED, EnergyColor("--history-unknown-color"), rest, used?.second?.let { u -> (u.total - out.fold(0.0) { sum, d -> sum + (d.compared ?: 0.0) }).takeIf { it > 0 } })
        }
        return out
    }

    /**
     * energy-devices-detail-graph-data.ts: each device's energy by period, without the devices behind it, the largest
     * first and at most [maxDevices], and on them what no device took; where they took more than the home did, that much
     * below the axis.
     */
    fun detail(maxDevices: Int?, total: (Double) -> String, opens: (String) -> Boolean): EnergyGraph {
        val data = input.data
        val own = devices.all.associate { (id, _) -> id to devices.children[id].orEmpty().fold(growth(data.stats, id)) { sum, child -> sum - growth(data.stats, child) } }
        val order = devices.all.map { it.first }.sortedByDescending { own.getValue(it) }
        val known = used

        val series = ArrayList<EnergySeries>()
        var overCompared = false
        val compared = data.statsCompare
        if (compared != null) {
            val bars = bars(order, maxDevices, compared, compare = true)
            series += bars
            if (known != null) {
                val (rest, over) = untracked(bars, known.second!!, compare = true)
                series += rest
                overCompared = over.points.isNotEmpty()
                if (overCompared) series += over
            }
        }
        // Empty, so that the compared period's bars, once there are some, stand before the others.
        series += EnergySeries("compare-placeholder", "", if (compared != null) "devicesCompare" else "devices", null, true, emptyList())
        val bars = bars(order, maxDevices, data.stats, compare = false)
        series += bars
        fun entry(s: EnergySeries, opens: Boolean) = EnergyGraph.Entry(
            s.id, listOf("compare-" + s.id), s.name, s.points.takeIf { it.isNotEmpty() }?.let { p -> total(p.fold(0.0) { sum, v -> sum + v.y }) }, opens,
        )
        val legend = bars.mapTo(ArrayList()) { s -> entry(s, opens(statistic(s.id))) }
        if (known != null) {
            val (rest, over) = untracked(bars, known.first, compare = false)
            series += rest
            legend += entry(rest, false)
            if (over.points.isNotEmpty()) series += over
            if (over.points.isNotEmpty() || overCompared) legend += entry(over, false)
        }
        input.dates.fill(series, input.dates.buckets(series, input.start, input.end, input.period))
        return EnergyGraph(series, input.start, input.end, data.compared, legend, unit = data.unitOf(resource))
    }

    private fun bars(
        order: List<String>, maxDevices: Int?, stats: Map<String, List<StatisticValue>>, compare: Boolean,
    ): List<EnergySeries> {
        val changes = HashMap<String, Map<Long, Double?>>()
        fun change(id: String, at: Long): Double = changes.getOrPut(id) {
            LinkedHashMap<Long, Double?>().also { m -> for (v in stats[id].orEmpty()) if (v.start !in m) m[v.start] = v.change }
        }[at] ?: 0.0
        val byId = LinkedHashMap<String, EnergySeries>()
        val name = names("energy_devices_detail_graph.untracked")
        devices.all.forEachIndexed { idx, (id, _) ->
            val place = order.indexOf(id)
            if (maxDevices != null && maxDevices != 0 && place >= maxDevices) return@forEachIndexed
            val points = ArrayList<EnergyPoint>()
            var before: Long? = null
            for (p in stats[id].orEmpty()) {
                val v = p.change
                if (v == null || v == 0.0 || p.start == before) continue
                val behind = devices.children[id].orEmpty().fold(0.0) { sum, child -> sum + change(child, p.start) }
                points += EnergyPoint(input.dates.midpoint(p.start, p.end, input.period, input.moved.takeIf { compare }), maxOf(v - behind, 0.0), p.start)
                before = p.start
            }
            val series = EnergySeries((if (compare) "compare-" else "") + "$id-$place", name(id), if (compare) "devicesCompare" else "devices", EnergyColor(graph = idx), compare, points)
            val statistic = statistic(series.id)
            if (statistic !in byId) byId[statistic] = series
        }
        return order.mapNotNull { byId[it] }
    }

    /** `processUntracked`: what no device took by period, and what they took beyond the home's own use, below zero. */
    private fun untracked(bars: List<EnergySeries>, used: Used, compare: Boolean): Pair<EnergySeries, EnergySeries> {
        val taken = HashMap<Long, Double>()
        for (d in bars) for (p in d.points) taken[p.start!!] = (taken[p.start] ?: 0.0) + p.y
        val total = used.byPeriod
        val times = total.keys.sorted()
        val offset = input.dates.midpointOffset(input.period, times)
        val rest = ArrayList<EnergyPoint>()
        val over = ArrayList<EnergyPoint>()
        for (t in times) {
            val x = (if (compare) input.moved(t) else t) + offset
            val left = total.getValue(t) - (taken[t] ?: 0.0)
            rest += EnergyPoint(x, maxOf(0.0, left), t)
            if (left < 0) over += EnergyPoint(x, left, t)
        }
        fun series(id: String, name: String, points: List<EnergyPoint>) = EnergySeries(
            (if (compare) "compare-" else "") + id, input.say("energy_devices_detail_graph.$name", emptyMap()), if (compare) "devicesCompare" else "devices",
            EnergyColor("--history-unknown-color"), compare, points,
        )
        return series("$UNTRACKED-0", "untracked_consumption", rest) to series("$UNTRACKED-negative-0", "over_reported_consumption", over)
    }

    companion object {
        const val UNTRACKED = "untracked"

        /** The statistic a series is of (`getStatIdFromId`): without `compare-` and its place among the devices. */
        fun statistic(id: String): String = id.removePrefix("compare-").replace(Regex("-\\d+$"), "")
    }
}
