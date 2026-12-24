/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * Ported from Home Assistant's frontend 20261125.5 (https://github.com/home-assistant/frontend), Home Assistant
 * contributors, under the Apache License 2.0 (LICENSES/Apache-2.0.txt): `src/resources/echarts/components/sankey/
 * sankey-layout.ts` and the nodes' order in `src/components/chart/ha-sankey-chart.ts`. Changed: sections stand in the
 * order of their numbers, not of their numbers as text.
 */

package dev.glassworks.engine.vitro.energy

import kotlin.math.floor
import kotlin.math.max

/**
 * Where a flow's nodes and links go in a box: HA's own layout of ECharts' sankey (ha-sankey-chart.ts and
 * resources/echarts/components/sankey/sankey-layout.ts, frontend 20261125.5). The nodes stand in sections along the
 * flow, spread in each with the same room between them, and in an order that crosses as few links as it can.
 */
class SankeyLayout(sankey: Sankey, private val vertical: Boolean, width: Double, height: Double) {
    /** A node's box: across the flow from [at], [size] wide, and along it from [along]. */
    class Box(val node: SankeyNode, val at: Double, val size: Double, val along: Double)

    /** A link's edge nearest the start, point by point along the flow, and how wide it is all the way: a point with a [Point.bend] is reached by a curve. */
    class Band(val link: SankeyLink, val from: SankeyNode, val to: SankeyNode, val points: List<Point>, val size: Double)

    /** [at] across the flow and [along] it. */
    class Point(val at: Double, val along: Double, val bend: Boolean)

    /** What takes a place in a section: a node, or a link on its way past it. */
    private class Item(val id: String, val value: Double, val node: SankeyNode?, val source: String, val target: String) {
        var size = 0.0
        var at = 0.0
        var along = 0.0
    }

    private class Edge(val link: SankeyLink, val source: Item, val target: Item, val from: Int, val to: Int) {
        val value = link.value!!
        val id = source.id + "-" + target.id
        var size = 0.0
        var start = 0.0
        var end = 0.0
    }

    private val shown = sankey.nodes.filter { it.value > 0 }

    /** The places along the flow anything is at. (HA sorts them as text, so it draws a tenth section before the second.) */
    private val places = shown.map { it.index }.distinct().sorted()
    val sections: Int get() = places.size

    val boxes: List<Box>
    val bands: List<Band>

    init {
        val ordered = ordered(sankey.links)
        val filled = EnergySankey.filled(shown, sankey.links)
        // ECharts' `computeNodeValues`: a node is as large as what goes through it, if that's more.
        val out = filled.groupBy { it.source }.mapValues { (_, l) -> l.fold(0.0) { s, it -> s + it.value!! } }
        val into = filled.groupBy { it.target }.mapValues { (_, l) -> l.fold(0.0) { s, it -> s + it.value!! } }
        val items = LinkedHashMap<String, Item>()
        val depth = HashMap<String, Int>()
        for (n in ordered) {
            items[n.id] = Item(n.id, maxOf(out[n.id] ?: 0.0, into[n.id] ?: 0.0, n.value), n, n.id, n.id)
            depth[n.id] = places.indexOf(n.index)
        }
        val edges = filled.map { l -> Edge(l, items.getValue(l.source), items.getValue(l.target), depth.getValue(l.source), depth.getValue(l.target)) }
        val all = List(places.size) { d -> items.values.filterTo(ArrayList()) { depth[it.id] == d } }
        val passing = HashMap<Pair<Edge, Int>, Item>()
        for (e in edges) for (d in e.from + 1 until e.to) passing[e to d] = Item("${e.id}-$d", e.value, null, e.source.id, e.target.id).also { all[d] += it }
        val order = if (all.isEmpty()) all else Order(all, edges).best()

        val across = (if (vertical) width else height) - 2 * GAP
        val step = (if (vertical) height else width) / max(1, places.size)
        sizes(order, across)
        order.forEachIndexed { d, section ->
            val free = (across - section.fold(0.0) { s, it -> s + it.size }) / (section.size + 1)
            var at = free
            for (it in section) {
                it.at = at
                it.along = d * step
                at += it.size + free
            }
        }
        for (e in edges) e.size = e.value / e.source.value * e.source.size
        for (item in items.values) {
            var at = 0.0
            for (e in edges.filter { it.source === item }.sortedBy { it.target.at }) { e.start = item.at + at; at += e.size }
            at = 0.0
            for (e in edges.filter { it.target === item }.sortedBy { it.source.at }) { e.end = item.at + at; at += e.size }
        }
        boxes = items.values.map { Box(it.node!!, it.at, it.size, it.along) }
        bands = edges.map { e ->
            val points = arrayListOf(Point(e.start, e.source.along + DEEP, false))
            for (d in e.from + 1 until e.to) passing.getValue(e to d).let { p ->
                points += Point(p.at, p.along, true)
                points += Point(p.at, p.along + DEEP, false)
            }
            points += Point(e.end, e.target.along, true)
            Band(e.link, e.source.node!!, e.target.node!!, points, e.size)
        }
    }

    /** `_computeData`: each section's nodes by where the ones they come from are, those that come from none last. */
    private fun ordered(links: List<SankeyLink>): List<SankeyNode> {
        val parents = links.groupBy({ it.target }, { it.source })
        val sections = ArrayList<List<SankeyNode>>()
        /** `_findParentIndex`: the mean place of a node's parents, sources of one type taking a single one. */
        fun place(id: String): Double {
            val counted = HashSet<String>()
            var sum = 0
            var count = 0
            for (parent in parents[id].orEmpty()) {
                var offset = 0
                for (section in sections.asReversed()) {
                    val positions = section.map { it.group ?: it.id }.distinct()
                    val node = section.firstOrNull { it.id == parent }
                    if (node != null) {
                        if (node.group == null || counted.add(node.group)) {
                            sum += offset + positions.indexOf(node.group ?: node.id)
                            count++
                        }
                        break
                    }
                    offset += positions.size
                }
            }
            return if (count > 0) sum.toDouble() / count else Double.POSITIVE_INFINITY
        }
        for (index in places) {
            val nodes = shown.filter { it.index == index }
            sections += if (sections.isEmpty()) nodes else nodes.map { it to place(it.id) }.sortedBy { it.second }.map { it.first }
        }
        return sections.flatten()
    }

    /** `setNodeSizes`: whole px by one scale for them all, the largest any section needs, and a px at least. */
    private fun sizes(order: List<List<Item>>, across: Double) {
        var scale = 0.0
        val own = order.map { section ->
            val room = across - (section.size + 1) * GAP
            val total = section.fold(0.0) { s, it -> s + it.value }
            var spare = room
            var mine: Double
            val least = HashSet<Item>()
            while (true) {
                mine = max(total / spare, scale)
                var short = 0.0
                for (it in section) if (it !in least) {
                    it.size = floor(it.value / mine)
                    // What a tiny node takes over its share comes off the others'.
                    if (it.size < LEAST) { short += LEAST - it.size; it.size = LEAST }
                    if (it.size == LEAST) least += it
                }
                if (short <= 0) break
                spare -= short
                scale = max(scale, mine)
            }
            scale = max(scale, mine)
            mine
        }
        for ((i, section) in order.withIndex()) if (own[i] != scale) for (it in section) it.size = max(LEAST, floor(it.value / scale))
    }

    /** `sortNodesInSections`: the order of each section's items, from [seed]. */
    private class Order(seed: List<List<Item>>, private val edges: List<Edge>) {
        private val sections = seed.toMutableList()
        private val places = sections.mapTo(ArrayList(), ::index)
        private fun index(section: List<Item>) = HashMap<String, Int>().apply { section.forEachIndexed { i, it -> put(it.id, i) } }

        /** What an item is linked with in the section [d] before it ([back]) or after it, and how much goes between. */
        private fun neighbors(item: Item, back: Boolean, d: Int): List<Pair<String, Double>> {
            if (item.node == null) return listOf((if (back) item.source else item.target) to item.value, "${item.source}-${item.target}-$d" to item.value)
            return edges.mapNotNull { e ->
                if ((if (back) e.target else e.source) !== item) return@mapNotNull null
                val at = if (back) e.from else e.to
                when {
                    at == d -> (if (back) e.source.id else e.target.id) to e.value
                    if (back) at < d else at > d -> "${e.id}-$d" to e.value
                    else -> null
                }
            }
        }

        /** [section] by the weighted middle of each item's neighbors, then by its largest one's place. */
        private fun sorted(section: List<Item>, by: Map<String, Int>, back: Boolean, d: Int): List<Item> = section.mapIndexed { i, it ->
            val near = neighbors(it, back, d).mapNotNull { (id, w) -> by[id]?.let { at -> at to w } }
            val weight = near.fold(0.0) { s, n -> s + n.second }
            val middle = if (weight > 0) near.fold(0.0) { s, n -> s + n.first * n.second } / weight else i.toDouble()
            Triple(it, middle, near.maxByOrNull { n -> n.second }?.first ?: i)
        }.sortedWith(compareBy({ it.second }, { it.third })).map { it.first }

        /** How many links cross between the sections [i] and the one after it. */
        private fun crossings(i: Int, sections: List<List<Item>>, places: List<Map<String, Int>>): Int {
            if (i < 0 || i >= sections.size - 1) return 0
            val between = edges.mapNotNull { e ->
                if (e.from > i || e.to < i + 1) return@mapNotNull null
                val a = places[i][if (e.from == i) e.source.id else "${e.id}-$i"]
                val b = places[i + 1][if (e.to == i + 1) e.target.id else "${e.id}-${i + 1}"]
                if (a == null || b == null) null else a to b
            }
            var n = 0
            for (x in between.indices) for (y in x + 1 until between.size) {
                val (a, b) = between[x]
                val (c, d) = between[y]
                if ((a - c) * (b - d) < 0) n++
            }
            return n
        }

        private fun all(sections: List<List<Item>>, places: List<Map<String, Int>>) = (0 until sections.size - 1).sumOf { crossings(it, sections, places) }

        fun best(): List<List<Item>> {
            // Only the sources' and the home's sections have nodes that several others lead to.
            val several = sections.indices.map { i -> i > 0 && sections[i].any { it.node != null && neighbors(it, true, i - 1).distinctBy { n -> n.first }.size > 1 } }
            var live = all(sections, places)
            var fewest = live
            var kept: List<List<Item>> = sections.toList()
            fun take(i: Int, order: List<Item>): Boolean {
                fun near() = crossings(i - 1, sections, places) + crossings(i, sections, places)
                val before = near()
                val old = sections[i] to places[i]
                sections[i] = order
                places[i] = index(order)
                val after = near()
                if (after > before) {
                    sections[i] = old.first
                    places[i] = old.second
                    return false
                }
                live += after - before
                if (live < fewest) {
                    fewest = live
                    kept = sections.toList()
                }
                return true
            }
            if (several.any { it }) for (turn in 0 until TURNS) {
                var changed = false
                for (i in 1 until sections.size) if (several[i]) {
                    val order = sorted(sections[i], places[i - 1], true, i - 1)
                    if (order != sections[i] && take(i, order)) changed = true
                }
                for (i in sections.size - 2 downTo 1) if (several[i] && several[i + 1]) {
                    val order = sorted(sections[i], places[i + 1], false, i + 1)
                    if (order != sections[i] && take(i, order)) changed = true
                }
                if (!changed || fewest == 0) break
            }
            // The rest is a tree: each node's own stay together, in its place.
            val last = kept.toMutableList()
            val at = last.mapTo(ArrayList(), ::index)
            for (i in 1 until last.size) if (!several[i]) {
                last[i] = sorted(last[i], at[i - 1], true, i - 1)
                at[i] = index(last[i])
            }
            return if (all(last, at) <= fewest) last else kept
        }
    }

    companion object {
        /** `nodeWidth`: how deep a node is along the flow. */
        const val DEEP = 15.0
        private const val GAP = 6.0
        private const val LEAST = 1.0
        private const val TURNS = 4
    }
}
