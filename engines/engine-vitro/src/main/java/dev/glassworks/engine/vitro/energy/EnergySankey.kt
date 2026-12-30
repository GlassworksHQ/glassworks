/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * Ported from Home Assistant's frontend 20261125.5 (https://github.com/home-assistant/frontend), Copyright Home Assistant
 * contributors, under the Apache License 2.0 (LICENSES/Apache-2.0.txt): `src/panels/lovelace/cards/energy/common/sankey.ts`,
 * `hui-energy-sankey-card.ts` and `hui-power-sankey-card.ts` beside it, and `water-gas/hui-water-gas-sankey-card.ts` and
 * `hui-water-gas-flow-sankey-card.ts`. Changed: translated to Kotlin, its inputs passed in.
 */

package dev.glassworks.engine.vitro.energy

/** One of an energy flow's nodes (ha-sankey-chart.ts' `Node`): [index] is how far along the flow it is, [group] the sources it's one of. */
class SankeyNode(val id: String, val label: String, val value: Double, val color: EnergyColor, val index: Int, val opens: String? = null, val group: String? = null)

/** What goes from one node to another; without a [value], what's left of both. */
class SankeyLink(val source: String, val target: String, val value: Double? = null)

class Sankey(val nodes: List<SankeyNode>, val links: List<SankeyLink>) {
    /** `hasData`: whether anything flows. */
    val flows: Boolean get() = nodes.any { it.value > 0 }
}

/** Where a device is: its area, and the floor that's on. */
class SankeyPlace(val area: String, val areaName: String, val floor: String?, val floorName: String?, val level: Int?)

/** What an energy flow is worked out from beside its numbers. */
class SankeyInput(
    val prefs: EnergyPrefs,
    /** HA's words, by key after `ui.panel.lovelace.cards.energy.`. */
    val say: (key: String, args: Map<String, Any?>) -> String,
    val names: EnergyNames,
    /** Where a statistic's entity is, null for one without a state or a room. */
    val place: (String) -> SankeyPlace?,
    /** Whether Home Assistant has a state for it. */
    val known: (String) -> Boolean,
    /** Its entity's friendly name, null without a state. */
    val friendly: (String) -> String?,
    val homeName: String,
    /** Several sources of a kind as one node. */
    val combine: Boolean, val byFloor: Boolean, val byArea: Boolean, val maxDevices: Double,
    /** 2027.1's flows: what a device leaves is called after it and stands right behind it, and [untracked] can hide it. */
    val january: Boolean = false, val untracked: Boolean = true,
)

/**
 * HA's energy, power, water and gas flows (hui-energy-sankey-card.ts, hui-power-sankey-card.ts, hui-water-gas-sankey-card.ts,
 * hui-water-gas-flow-sankey-card.ts and common/sankey.ts, frontend 20261125.5): from the sources through the home to its floors,
 * areas and devices, with what no device took.
 */
class EnergySankey(private val input: SankeyInput) {
    private val prefs = input.prefs
    private val sources = prefs.sources.groupBy { it.type.orEmpty() }
    private val nodes = ArrayList<SankeyNode>()
    private val links = ArrayList<SankeyLink>()

    /** `rootNodeId`: the node the devices hang from. */
    private var root = HOME

    private fun kind(type: String) = input.say("energy_distribution.$type", emptyMap())
    private fun named(key: String, name: String) = input.say("energy_sources_table.$key", mapOf("name" to name))
    private fun EnergyPrefs.Source.name() = (raw.opt("name") as? String)?.ifEmpty { null }
    private fun EnergyPrefs.Source.id(key: String) = stat(key)?.ifEmpty { null }

    private fun home(used: Double) = SankeyNode(HOME, sources["home"]?.firstOrNull()?.name() ?: input.homeName, maxOf(0.0, used), EnergyColor("--primary-color", css = true), 1)

    /** `getBatteryName`: its own name, or for one measured by direction its device's. */
    private fun batteryName(s: EnergyPrefs.Source): String? = s.name() ?: if (!EnergyStatIds.isBatteryDirections(s)) null
        else EnergyStatIds.batteryEnergyStatIds(s).let { (it.discharge + it.charge).firstOrNull() }?.let(input.names::energy)

    /** A flow's split links, by pair (`addSplitSankeyLinks`). */
    private class Split {
        private val parts = LinkedHashMap<Pair<String, String>, Double>()

        fun add(value: Double, from: List<Pair<String, Double>>, to: List<Pair<String, Double>>) {
            fun sum(shares: List<Pair<String, Double>>) = shares.fold(0.0) { s, (_, w) -> s + maxOf(w, 0.0) }
            val a = sum(from)
            val b = sum(to)
            if (!(value > 0) || a <= 0 || b <= 0) return
            for ((source, x) in from) if (x > 0) for ((target, y) in to) if (y > 0) {
                parts[source to target] = (parts[source to target] ?: 0.0) + value * x * y / (a * b)
            }
        }

        val links get() = parts.map { (k, v) -> SankeyLink(k.first, k.second, v) }
    }

    private fun node(type: String, name: String, value: Double, index: Int) = SankeyNode(type, kind(name), value, EnergyColor(COLORS.getValue(type), css = true), index)

    // ------------------------------------------------------------------ water and gas

    /** The water or gas ([type]) that went through its meters over the period of [data]. */
    fun metered(type: String, data: EnergyData): Sankey {
        val all = devicesOf(type)
        val own = sources[type].orEmpty()
        fun used(id: String?) = id?.takeIf { it in data.stats }?.let { EnergySums.sumGrowth(data.stats, listOf(it)) } ?: 0.0
        val behind = behind(all) { used(it.statConsumption) > 0 }
        val supply = own.fold(0.0) { s, it -> s + used(it.stat("stat_energy_from")) }
        val taken = all.filter { behind[it] == null }.fold(0.0) { s, d -> s + used(d.statConsumption) }
        val total = maxOf(0.0, taken, supply)
        nodes += SankeyNode(HOME, input.homeName, total, EnergyColor("--primary-color", css = true), 1)
        val color = EnergyColor(COLORS.getValue(type), css = true)
        fun source(id: String, label: String, value: Double) {
            nodes += SankeyNode("source-$id", label, value, color, 0)
            links += SankeyLink("source-$id", HOME, value)
        }
        val combined = own.size > 1 && input.combine
        if (combined && supply > 0) source(type, kind(type), supply)
        if (!combined) for (s in own) {
            val id = s.stat("stat_energy_from") ?: continue
            val value = used(id)
            if (value > 0) source(id, s.name() ?: input.names.label(id), value)
        }
        val labels = input.names.devices(all) { it.statConsumption }
        devices(
            total * LEAST, untrackedFloor = 0.0, roundOther = false, total, { it.statConsumption }, ::used,
            { labels[it]?.ifEmpty { null } ?: input.names.label(it) }, { id -> id.takeIf { ':' !in it } }, all, { behind[it] },
        )
        return Sankey(nodes, links)
    }

    /**
     * The water or gas ([type]) that flows right now, by what each sensor reads in [rate] (null: nothing). One meter is where it
     * all comes from, with no home after it; so are several drawn as one. With no meter the home has what its devices take.
     */
    fun flowing(type: String, rate: (String) -> Double?): Sankey {
        val all = devicesOf(type)
        fun EnergyPrefs.DeviceConsumption.sensor() = statRate?.ifEmpty { null }
        fun now(id: String?) = id?.let(rate) ?: 0.0
        val own = sources[type].orEmpty().mapNotNull { s -> s.id("stat_rate")?.takeIf { rate(it) != null } }
        val behind = behind(all) { now(it.sensor()) > 0 }
        val total = if (own.isNotEmpty()) own.fold(0.0) { s, id -> s + maxOf(0.0, now(id)) }
            else all.filter { behind[it] == null }.fold(0.0) { s, d -> s + maxOf(0.0, now(d.sensor())) }
        val color = EnergyColor(COLORS.getValue(type), css = true)
        fun named(id: String) = input.friendly(id)?.ifEmpty { null } ?: id
        if (own.size > 1 && input.combine) {
            root = "${type}_source"
            nodes += SankeyNode(root, kind(type), total, color, 0)
        } else if (own.size == 1) {
            root = own[0]
            nodes += SankeyNode(root, named(root), total, color, 0, root)
        } else {
            for (id in own) if (now(id) > 0) {
                nodes += SankeyNode("${type}_source_$id", named(id), now(id), color, 0, id)
                links += SankeyLink("${type}_source_$id", HOME)
            }
            nodes += SankeyNode(HOME, input.homeName, total, EnergyColor("--primary-color", css = true), 1)
        }
        val least = total * LEAST
        val labels = input.names.devices(all) { it.statRate }
        // A whole liter a minute is little; a gas meter in m³/h is often below 1.
        devices(least, untrackedFloor = if (type == "water") 1.0 else least, roundOther = type == "water", total, { it.sensor() }, ::now, { labels[it]?.ifEmpty { null } ?: named(it) }, { it }, all, { behind[it] })
        return Sankey(nodes, links)
    }

    /** `getWaterGasDevices`. */
    private fun devicesOf(type: String) = if (type == "gas") prefs.deviceConsumptionGas else prefs.deviceConsumptionWater

    /** `resolveSankeyParents`: what each device is behind, the nearest one with something to show ([usable]); null for none. */
    private fun behind(devices: List<EnergyPrefs.DeviceConsumption>, usable: (EnergyPrefs.DeviceConsumption) -> Boolean): Map<EnergyPrefs.DeviceConsumption, String?> {
        val good = devices.filter(usable).mapTo(HashSet()) { it.statConsumption.orEmpty() }
        val within = devices.associate { it.statConsumption.orEmpty() to it.within() }
        return devices.associateWith { d ->
            val seen = hashSetOf(d.statConsumption.orEmpty())
            var at = d.within()
            while (at != null && at !in good && seen.add(at)) at = within[at]
            at?.takeIf { it in good }
        }
    }

    // ------------------------------------------------------------------ energy

    /** The flow over the period of [data]. */
    fun energy(data: EnergyData): Sankey {
        val sums = EnergySums.summedData(prefs, data.stats, null).first
        val used = EnergySums.consumptionData(sums).first
        fun total(key: String) = sums.total[key] ?: 0.0
        fun flow(key: String) = used.total.getValue(key)
        val home = home(used.usedTotal)
        nodes += home
        val types = ArrayList<SankeyNode>()
        val flows = ArrayList<SankeyLink>()
        if ("battery" in sources) {
            types += node("battery", "battery", total("from_battery"), 0)
            flows += SankeyLink("battery", HOME, flow("used_battery"))
            types += node("battery_in", "battery", total("to_battery"), 1)
            if (flow("grid_to_battery") > 0) flows += SankeyLink("grid", "battery_in", flow("grid_to_battery"))
            if (flow("solar_to_battery") > 0) flows += SankeyLink("solar", "battery_in", flow("solar_to_battery"))
        }
        if ("grid" in sources) {
            types += node("grid", "grid", total("from_grid"), 0)
            flows += SankeyLink("grid", HOME, flow("used_grid"))
        }
        if ("solar" in sources) {
            types += node("solar", "solar", total("solar"), 0)
            flows += SankeyLink("solar", HOME, flow("used_solar"))
        }
        if (sources["grid"].orEmpty().any { it.id("stat_energy_to") != null }) {
            types += node("grid_return", "grid", total("to_grid"), 1)
            if (flow("battery_to_grid") > 0) flows += SankeyLink("battery", "grid_return", flow("battery_to_grid"))
            if (flow("solar_to_grid") > 0) flows += SankeyLink("solar", "grid_return", flow("solar_to_grid"))
        }
        val apart = SPLIT.filter { !input.combine && (sources[it]?.size ?: 0) > 1 }.toSet()
        if (apart.isEmpty()) {
            nodes += types
            links += flows
        } else sourcesApart(data, apart, types, flows, used, sums)

        val devices = prefs.deviceConsumption
        val labels = input.names.devices(devices) { it.statConsumption }
        devices(
            home.value * LEAST, untrackedFloor = 0.0, roundOther = false, home.value, { it.statConsumption },
            { id -> data.stats[id]?.let { EnergySums.sumGrowth(data.stats, listOf(id)) } ?: 0.0 }, { labels[it] ?: input.names.label(it) }, { id -> id.takeIf { ':' !in it } },
        )
        return Sankey(nodes, links)
    }

    /** One of the sources drawn apart: its energy by period, and for a battery measured by direction its flows by the other node. */
    private class Apart(val id: String, val values: Map<Long, Double>? = null, val measured: Map<String, Map<Long, Double>>? = null)

    /** `_computeSeparateSources`: a node for each source of the types [apart], with its share of the flows in each period. */
    private fun sourcesApart(data: EnergyData, apart: Set<String>, types: List<SankeyNode>, flows: List<SankeyLink>, used: EnergyConsumptionData, sums: EnergySumData) {
        fun series(ids: List<String?>): Pair<Map<Long, Double>, Double> {
            val values = LinkedHashMap<Long, Double>()
            var total = 0.0
            for (id in ids) for (p in data.stats[id ?: continue].orEmpty()) {
                val v = p.change ?: continue
                values[p.start] = (values[p.start] ?: 0.0) + v
                total += v
            }
            return values to total
        }
        fun add(type: String, ids: List<String?>, i: Int, index: Int, name: String?, measured: Map<String, String?>? = null): Apart {
            val id = ids.firstOrNull().orEmpty()
            val (values, total) = series(ids)
            nodes += SankeyNode("$type:$id", name ?: input.names.label(id), total, EnergyColor(COLORS.getValue(type), i), index, id.takeIf { ids.size == 1 && input.known(it) }, type)
            return Apart("$type:$id", values, measured?.mapValues { series(listOf(it.value)).first })
        }
        fun group(type: String, of: String, side: List<EnergyPrefs.Source>.() -> List<EnergyPrefs.Source> = { this }, make: (EnergyPrefs.Source, Int) -> Apart): List<Apart> {
            if (of !in apart) {
                nodes += types.filter { it.id == type }
                return listOf(Apart(type))
            }
            return sources.getValue(of).side().mapIndexed { i, s -> make(s, i) }
        }
        val groups = LinkedHashMap<String, List<Apart>>()
        groups[HOME] = listOf(Apart(HOME))
        groups["battery"] = group("battery", "battery") { s, i ->
            val by = EnergyStatIds.batteryFlowStatIds(s)
            add("battery", EnergyStatIds.batteryEnergyStatIds(s).discharge, i, 0, batteryName(s)?.let { named("named_battery_discharged", it) }, by?.let { mapOf(HOME to it["battery_to_home"], "grid_return" to it["battery_to_grid"]) })
        }
        groups["battery_in"] = group("battery_in", "battery") { s, i ->
            val by = EnergyStatIds.batteryFlowStatIds(s)
            add("battery_in", EnergyStatIds.batteryEnergyStatIds(s).charge, i, 1, batteryName(s)?.let { named("named_battery_charged", it) }, by?.let { mapOf("grid" to it["grid_to_battery"], "solar" to it["solar_to_battery"]) })
        }
        groups["grid"] = group("grid", "grid", { filter { it.id("stat_energy_from") != null } }) { s, i ->
            add("grid", listOf(s.id("stat_energy_from")), i, 0, s.name()?.let { if (s.id("stat_energy_to") != null) named("named_grid_imported", it) else it })
        }
        groups["solar"] = group("solar", "solar") { s, i -> add("solar", listOf(s.stat("stat_energy_from")), i, 0, s.name()) }
        groups["grid_return"] = group("grid_return", "grid", { filter { it.id("stat_energy_to") != null } }) { s, i ->
            add("grid_return", listOf(s.id("stat_energy_to")), i, 1, s.name()?.let { if (s.id("stat_energy_from") != null) named("named_grid_exported", it) else it })
        }
        fun split(id: String) = groups.getValue(id).firstOrNull()?.id != id
        for (link in flows) {
            if (!split(link.source) && !split(link.target)) { links += link; continue }
            val from = groups.getValue(link.source)
            val to = groups.getValue(link.target)
            val (flow, metered) = FLOWS.getValue(link.source to link.target)
            // Batteries measured by direction have their own flows, and the rest of a flow is shared by the others.
            fun shares(all: List<Apart>, t: Long) = all.filter { it.measured == null }.map { it.id to if (it.values == null) 1.0 else it.values[t] ?: 0.0 }
            fun exact(a: Apart, other: String, t: Long) = maxOf(a.measured?.get(other)?.get(t) ?: 0.0, 0.0)
            val known = if ((from + to).any { it.measured != null }) metered?.let { sums.series[it] } else null
            val parts = Split()
            for (t in sums.timestamps) {
                for (a in from) if (a.measured != null) parts.add(exact(a, link.target, t), listOf(a.id to 1.0), shares(to, t))
                for (a in to) if (a.measured != null) parts.add(exact(a, link.source, t), shares(from, t), listOf(a.id to 1.0))
                parts.add((used.series.getValue(flow)[t] ?: 0.0) - maxOf(known?.get(t) ?: 0.0, 0.0), shares(from, t), shares(to, t))
            }
            links += parts.links
        }
    }

    // ------------------------------------------------------------------ power

    /** The flow right now, by what each sensor reads in [watts] (null: nothing). */
    fun power(watts: (String) -> Double?): Sankey {
        fun now(id: String?) = id?.let(watts) ?: 0.0
        fun rate(s: EnergyPrefs.Source) = s.id("stat_rate")
        val solar = sources["solar"].orEmpty().fold(0.0) { sum, s -> sum + maxOf(0.0, now(rate(s))) }
        val grid = sources["grid"].orEmpty().mapNotNull(::rate).map(::now)
        val fromGrid = grid.fold(0.0) { sum, v -> sum + maxOf(0.0, v) }
        val toGrid = grid.fold(0.0) { sum, v -> sum + maxOf(0.0, -v) }
        // The batteries go one way at a time, all together; those measured by direction say so themselves.
        var net = 0.0
        val measured = EnergyStatIds.BATTERY_FLOW_KEYS.associateWithTo(LinkedHashMap()) { 0.0 }
        var directed = false
        for (s in sources["battery"].orEmpty()) {
            val by = EnergyStatIds.batteryFlowPowerIds(s)
            if (by == null) net += now(rate(s)) else {
                directed = true
                for ((key, id) in by) measured[key] = measured.getValue(key) + maxOf(now(id), 0.0)
            }
        }
        val meter = sources["home"].orEmpty().firstNotNullOfOrNull(::rate)?.let(watts)
        val r = EnergySums.consumptionSingle(
            EnergySums.ConsumptionInput(
                fromGrid.takeIf { grid.isNotEmpty() }, toGrid.takeIf { grid.isNotEmpty() }, solar.takeIf { sources["solar"].orEmpty().any { rate(it) != null } }, maxOf(0.0, -net), maxOf(0.0, net),
            ),
            if (directed) measured else null, meter,
        )
        val fromBattery = maxOf(0.0, net) + measured.getValue("battery_to_home") + measured.getValue("battery_to_grid")
        val toBattery = maxOf(0.0, -net) + measured.getValue("grid_to_battery") + measured.getValue("solar_to_battery")
        val home = home(r.usedTotal)
        nodes += home
        val types = ArrayList<SankeyNode>()
        val flows = ArrayList<SankeyLink>()
        if (fromBattery > 0) {
            types += node("battery", "battery", fromBattery, 0)
            flows += SankeyLink("battery", HOME, r.usedBattery)
        }
        if (toBattery > 0) {
            types += node("battery_in", "battery", toBattery, 1)
            if (r.gridToBattery > 0) flows += SankeyLink("grid", "battery_in", r.gridToBattery)
            if (r.solarToBattery > 0) flows += SankeyLink("solar", "battery_in", r.solarToBattery)
        }
        if (fromGrid > 0) {
            types += node("grid", "grid", fromGrid, 0)
            flows += SankeyLink("grid", HOME, r.usedGrid)
        }
        if (solar > 0) {
            types += node("solar", "solar", solar, 0)
            flows += SankeyLink("solar", HOME, r.usedSolar)
        }
        if (toGrid > 0) {
            types += node("grid_return", "grid", toGrid, 1)
            if (r.batteryToGrid > 0) flows += SankeyLink("battery", "grid_return", r.batteryToGrid)
            if (r.solarToGrid > 0) flows += SankeyLink("solar", "grid_return", r.solarToGrid)
        }
        val apart = SPLIT.filter { type -> !input.combine && sources[type].orEmpty().count { rate(it) != null } > 1 }.toSet()
        if (apart.isEmpty()) {
            nodes += types
            links += flows
        } else sensorsApart(apart, types, filled((listOf(home) + types).filter { it.value > 0 }, flows), measured.takeIf { directed }, ::now)

        val devices = prefs.deviceConsumption
        val labels = input.names.devices(devices) { it.statRate }
        devices(home.value * LEAST, untrackedFloor = 1.0, roundOther = true, home.value, { it.statRate?.ifEmpty { null } }, ::now, { labels[it]?.ifEmpty { null } ?: input.friendly(it)?.ifEmpty { null } ?: it }, { it })
        return Sankey(nodes, links)
    }

    /** `_computeSeparateSources` of the power flow: a node for each sensor of the types [apart] that has any, now. */
    private fun sensorsApart(apart: Set<String>, types: List<SankeyNode>, flows: List<SankeyLink>, measured: Map<String, Double>?, now: (String?) -> Double) {
        fun flowOf(id: String?) = maxOf(now(id), 0.0)
        fun ids(s: EnergyPrefs.Source, a: String, b: String) = EnergyStatIds.batteryFlowPowerIds(s)?.let { listOfNotNull(it[a], it[b]) }
        fun add(type: String, of: String, sign: Int, index: Int, name: (EnergyPrefs.Source) -> String?, directed: (EnergyPrefs.Source) -> List<String>? = { null }): List<Pair<String, Double>> {
            if (of !in apart) {
                nodes += types.filter { it.id == type }
                return listOf(type to 1.0)
            }
            val shares = ArrayList<Pair<String, Double>>()
            sources.getValue(of).forEachIndexed { i, s ->
                val by = directed(s)
                val id = (if (by != null) by.firstOrNull() else s.id("stat_rate")) ?: return@forEachIndexed
                val value = if (by != null) by.fold(0.0) { sum, it -> sum + flowOf(it) } else sign * now(id)
                if (value <= 0) return@forEachIndexed
                nodes += SankeyNode("$type:$id", name(s) ?: input.names.label(id), value, EnergyColor(COLORS.getValue(type), i), index, id.takeIf { (by == null || by.size == 1) && input.known(it) }, type)
                if (by == null) shares += "$type:$id" to value
            }
            return shares
        }
        fun both(s: EnergyPrefs.Source) = s.id("stat_energy_from") != null && s.id("stat_energy_to") != null
        val shares = LinkedHashMap<String, List<Pair<String, Double>>>()
        shares[HOME] = listOf(HOME to 1.0)
        shares["battery"] = add("battery", "battery", 1, 0, { s -> batteryName(s)?.let { named("named_battery_discharged", it) } }) { ids(it, "battery_to_home", "battery_to_grid") }
        shares["battery_in"] = add("battery_in", "battery", -1, 1, { s -> batteryName(s)?.let { named("named_battery_charged", it) } }) { ids(it, "grid_to_battery", "solar_to_battery") }
        shares["grid"] = add("grid", "grid", 1, 0, { s -> s.name()?.let { if (both(s)) named("named_grid_imported", it) else it } })
        shares["solar"] = add("solar", "solar", 1, 0, { it.name() })
        shares["grid_return"] = add("grid_return", "grid", -1, 1, { s -> s.name()?.let { if (both(s)) named("named_grid_exported", it) else it } })
        val parts = Split()
        if ("battery" in apart) {
            fun sum(type: String) = shares.getValue(type).fold(0.0) { s, (_, v) -> s + v }
            parts.add(minOf(sum("battery"), sum("battery_in")), shares.getValue("battery"), shares.getValue("battery_in"))
            for (s in sources.getValue("battery")) {
                val by = EnergyStatIds.batteryFlowPowerIds(s) ?: continue
                ids(s, "battery_to_home", "battery_to_grid")?.firstOrNull()?.let { id ->
                    parts.add(flowOf(by["battery_to_home"]), listOf("battery:$id" to 1.0), shares.getValue(HOME))
                    parts.add(flowOf(by["battery_to_grid"]), listOf("battery:$id" to 1.0), shares.getValue("grid_return"))
                }
                ids(s, "grid_to_battery", "solar_to_battery")?.firstOrNull()?.let { id ->
                    parts.add(flowOf(by["grid_to_battery"]), shares.getValue("grid"), listOf("battery_in:$id" to 1.0))
                    parts.add(flowOf(by["solar_to_battery"]), shares.getValue("solar"), listOf("battery_in:$id" to 1.0))
                }
            }
        }
        for (link in flows) {
            val known = if ("battery" in apart) FLOWS.getValue(link.source to link.target).second?.let { measured?.get(it) } else null
            parts.add(link.value!! - (known ?: 0.0), shares.getValue(link.source), shares.getValue(link.target))
        }
        links += parts.links
    }

    // ------------------------------------------------------------------ devices

    private class Device(val id: String, val stat: String, val within: String?, val value: Double, val i: Int)

    /**
     * `buildSankeyDeviceNodes` and `buildSankeyLayout`: a node per device under the one it's behind, the small ones and
     * those past the most a node has as one "Other", what's left of a device or the home that no other took, and the floors
     * and areas between them and the home.
     */
    private fun devices(
        least: Double, untrackedFloor: Double, roundOther: Boolean, home: Double, id: (EnergyPrefs.DeviceConsumption) -> String?,
        value: (String) -> Double, label: (String) -> String, opens: (String) -> String?,
        from: List<EnergyPrefs.DeviceConsumption> = prefs.deviceConsumption, behind: (EnergyPrefs.DeviceConsumption) -> String? = { it.within() },
    ) {
        val all = from.mapIndexedNotNull { i, d ->
            val node = id(d)
            if (node == null) null else Device(node, d.statConsumption.orEmpty(), behind(d), value(node), i)
        }
        // `included_in_stat` names a consumption statistic, whatever a node is named by.
        val within = from.associate { it.statConsumption.orEmpty() to behind(it) }
        val nodeOf = from.associate { it.statConsumption.orEmpty() to id(it) }
        val own = all.filter { it.value >= least }.mapTo(LinkedHashSet()) { it.id }
        fun drawn(stat: String) = nodeOf[stat]?.takeIf { it in own }

        /** The first one it's behind that has a node, as far up as there are devices: the preferences can go round. */
        fun parent(d: Device): String? {
            var at = d.within
            repeat(within.size) {
                val stat = at ?: return null
                drawn(stat)?.let { return it }
                if (stat !in within) return null
                at = within[stat]
            }
            return null
        }
        own -= past(all.filter { it.id in own }.distinctBy { it.id }, ::parent)

        val out = ArrayList<SankeyNode>()
        val parents = LinkedHashMap<String, String>()
        var untracked = home
        fun place(node: SankeyNode, parent: String?) {
            if (parent != null) {
                parents[node.id] = parent
                links += SankeyLink(parent, node.id)
            } else untracked -= node.value
            out += node
        }
        fun node(d: Device) = SankeyNode(d.id, label(d.id), d.value, EnergyColor(graph = d.i), 4, opens(d.id))
        val small = LinkedHashMap<String, ArrayList<Device>>()
        for (d in all) if (d.id in own) place(node(d), parent(d)) else small.getOrPut(parent(d) ?: HOME) { ArrayList() } += d
        val smallStats = small.values.flatten().mapTo(HashSet()) { it.stat }
        for ((parent, list) in small) {
            // One behind another small one is in that one's number already.
            val counted = list.filter { d ->
                var at = d.within
                var alone = true
                for (hop in within) {
                    val stat = at ?: break
                    if (drawn(stat) != null) break
                    if (stat in smallStats) { alone = false; break }
                    at = within[stat]
                }
                alone
            }
            val sum = counted.fold(0.0) { s, d -> s + d.value }
            if (sum <= 0) continue
            val to = parent.takeIf { it != HOME }
            if (counted.size == 1) place(node(counted[0]), to)
            else {
                val other = SankeyNode("other_${if (parent == HOME) root else parent}", input.say("energy_devices_detail_graph.other", emptyMap()), if (roundOther) Math.ceil(sum) else sum, EnergyColor(NONE, css = true), 4)
                place(other, to)
                // What it's rounded up by isn't taken from what's left.
                if (to == null) untracked += other.value - sum
            }
        }
        for (parent in parents.values.toSet()) {
            val node = out.firstOrNull { it.id == parent } ?: continue
            val rest = node.value - out.fold(0.0) { s, n -> if (parents[n.id] == parent) s + n.value else s }
            if (input.untracked && rest > untrackedFloor) {
                out += SankeyNode("untracked_$parent", leftBy(node), rest, EnergyColor(NONE, css = true), 4)
                parents["untracked_$parent"] = parent
                links += SankeyLink(parent, "untracked_$parent", rest)
            }
        }
        rooms(out.filter { it.id !in parents })
        val sections = if (input.january) sectionsBehind(parents, out) else sections(parents, out)
        sections.forEachIndexed { i, section -> section.forEach { nodes += SankeyNode(it.id, it.label, it.value, it.color, 4 + i, it.opens) } }
        if (input.untracked && untracked > untrackedFloor) {
            nodes += SankeyNode("untracked", input.say(UNTRACKED, emptyMap()), untracked, EnergyColor(NONE, css = true), 3 + sections.size)
            links += SankeyLink(root, "untracked", untracked)
        }
    }

    /** `findDevicesOverCap`: the smallest of a node's devices past [SankeyInput.maxDevices], with what's behind them. */
    private fun past(devices: List<Device>, parent: (Device) -> String?): Set<String> {
        val out = LinkedHashSet<String>()
        val most = input.maxDevices
        if (most.isNaN() || most.isInfinite() || most <= 0) return out
        val children = devices.groupBy { parent(it) ?: HOME }
        fun take(id: String) { if (out.add(id)) children[id]?.forEach { take(it.id) } }
        val queue = ArrayDeque(listOf(HOME))
        val seen = HashSet(queue)
        while (queue.isNotEmpty()) {
            val list = children[queue.removeFirst()] ?: continue
            // Two at least: a single one would have its name again. (`+ 0.0`: -0 is as large as 0.)
            if (list.size > most) list.sortedWith(compareBy({ it.value + 0.0 }, { it.i })).take(maxOf((list.size - most).toInt(), 2)).forEach { take(it.id) }
            for (d in list) if (d.id !in out && seen.add(d.id)) queue += d.id
        }
        return out
    }

    /** The floors, highest first, and areas of the [devices] that aren't behind another, linked from the [root] to each of them. */
    private fun rooms(devices: List<SankeyNode>) {
        if (!input.byArea && !input.byFloor) {
            devices.forEach { links += SankeyLink(root, it.id, it.value) }
            return
        }
        class Area(val name: String?) { val inside = ArrayList<SankeyNode>() }
        class Floor(val name: String?, val level: Double) { var value = 0.0; val areas = ArrayList<String>() }
        val areas = linkedMapOf(NOWHERE to Area(null))
        val floors = linkedMapOf(NOWHERE to Floor(null, Double.NEGATIVE_INFINITY).apply { this.areas += NOWHERE })
        for (d in devices) {
            val at = input.place(d.id)
            areas.getOrPut(at?.area ?: NOWHERE) { Area(at?.areaName) }.inside += d
            if (at == null) continue
            val on = floors.getOrPut(at.floor ?: NOWHERE) { Floor(at.floorName, at.level?.toDouble() ?: Double.NEGATIVE_INFINITY) }
            on.value += d.value
            // An area on no floor comes before what's in no area.
            if (at.area !in on.areas) if (at.floor == null) on.areas.add(0, at.area) else on.areas += at.area
        }
        for ((id, floor) in floors.entries.sortedByDescending { it.value.level }) {
            var from = root
            if (id != NOWHERE && input.byFloor) {
                from = "floor_$id"
                nodes += SankeyNode(from, floor.name.orEmpty(), floor.value, EnergyColor("--primary-color", css = true), 2)
                links += SankeyLink(root, from)
            }
            for (a in floor.areas) {
                val area = areas.getValue(a)
                val value = area.inside.fold(0.0) { s, d -> s + d.value }
                var to = from
                if (a != NOWHERE && input.byArea) {
                    to = "area_$a"
                    nodes += SankeyNode(to, area.name ?: a, value, EnergyColor("--primary-color", css = true), 3)
                    links += SankeyLink(from, to, value)
                }
                area.inside.forEach { links += SankeyLink(to, it.id, it.value) }
            }
        }
    }

    /** The name of what [parent]'s own devices don't take. */
    private fun leftBy(parent: SankeyNode): String =
        if (input.january && parent.label.isNotEmpty()) "${parent.label} (${input.say("energy_devices_detail_graph.untracked", emptyMap())})"
        else input.say(UNTRACKED, emptyMap())

    /** `getSankeyDeviceSections` since 2027.1: what a device leaves is in the section right after the device's own. */
    private fun sectionsBehind(parents: Map<String, String>, devices: List<SankeyNode>): List<List<SankeyNode>> {
        val (left, drawn) = devices.partition { it.id == "untracked_${parents[it.id]}" }
        val gone = left.mapTo(HashSet()) { it.id }
        val out = sections(parents.filterKeys { it !in gone }, drawn).mapTo(ArrayList()) { it.toMutableList() }
        for (node in left) {
            val at = out.indexOfFirst { section -> section.any { it.id == parents[node.id] } } + 1
            if (at >= out.size) out += ArrayList<SankeyNode>()
            out[at] += node
        }
        return out
    }

    /** `getSankeyDeviceSections`: the devices others are behind, then those, and so on. */
    private fun sections(parents: Map<String, String>, devices: List<SankeyNode>): List<List<SankeyNode>> {
        val heads = parents.values.toSet()
        val (first, rest) = devices.partition { it.id in heads && it.id !in parents }
        if (first.isEmpty()) return listOf(devices)
        val done = first.mapTo(HashSet()) { it.id }
        return listOf(first) + sections(parents.filterValues { it !in done }, rest)
    }

    private fun EnergyPrefs.DeviceConsumption.within() = (raw.opt("included_in_stat") as? String)?.ifEmpty { null }

    companion object {
        const val HOME = "home"

        /** `DEFAULT_MAX_SANKEY_DEVICES`. */
        const val MOST_DEVICES = 20

        /** `MIN_SANKEY_THRESHOLD_FACTOR`: a smaller share of the home's is one of the others. */
        private const val LEAST = 0.001
        private const val NONE = "--state-unavailable-color"
        private const val NOWHERE = ""
        private const val UNTRACKED = "energy_devices_detail_graph.untracked_consumption"
        private val SPLIT = listOf("battery", "grid", "solar")
        private val COLORS = mapOf(
            "battery" to "--energy-battery-out-color", "battery_in" to "--energy-battery-in-color", "grid" to "--energy-grid-consumption-color",
            "solar" to "--energy-solar-color", "grid_return" to "--energy-grid-return-color", "water" to "--energy-water-color", "gas" to "--energy-gas-color",
        )

        /** Each flow's series, and the one a battery measured by direction has for it. */
        private val FLOWS: Map<Pair<String, String>, Pair<String, String?>> = mapOf(
            ("battery" to HOME) to ("used_battery" to "battery_to_home"), ("grid" to "battery_in") to ("grid_to_battery" to "grid_to_battery"),
            ("solar" to "battery_in") to ("solar_to_battery" to "solar_to_battery"), ("grid" to HOME) to ("used_grid" to null), ("solar" to HOME) to ("used_solar" to null),
            ("battery" to "grid_return") to ("battery_to_grid" to "battery_to_grid"), ("solar" to "grid_return") to ("solar_to_grid" to null),
        )

        /** `fillSankeyLinkValues`: each link with what it carries, never more than its nodes have left; those with nothing go. */
        fun filled(nodes: List<SankeyNode>, links: List<SankeyLink>): List<SankeyLink> {
            val values = nodes.associate { it.id to it.value }
            val out = HashMap<String, Double>()
            val into = HashMap<String, Double>()
            return links.mapNotNull { l ->
                val from = (values[l.source] ?: return@mapNotNull null) - (out[l.source] ?: 0.0)
                val to = (values[l.target] ?: return@mapNotNull null) - (into[l.target] ?: 0.0)
                val v = minOf(l.value ?: from, from, to)
                into[l.target] = (into[l.target] ?: 0.0) + v
                out[l.source] = (out[l.source] ?: 0.0) + v
                if (v > 0) SankeyLink(l.source, l.target, v) else null
            }
        }
    }
}
