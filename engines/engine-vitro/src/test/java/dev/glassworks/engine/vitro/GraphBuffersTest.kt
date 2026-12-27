/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.HaGraph
import dev.glassworks.engine.vitro.energy.EnergyCap
import dev.glassworks.engine.vitro.energy.EnergyGraphDates
import dev.glassworks.engine.vitro.energy.EnergyPoint
import dev.glassworks.engine.vitro.energy.EnergySeries
import dev.glassworks.engine.vitro.energy.Wall
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneOffset
import kotlin.math.floor
import kotlin.random.Random

/** Compare the chart worker's results bit for bit, including signed zero, duplicate times and gaps. */
class GraphBuffersTest {
    @Test fun samplesMatchTheFramesInOrderOfFirstAppearance() {
        val random = Random(4658)
        repeat(250) { trial ->
            val data = List(80) {
                val x = random.nextInt(0, 200).toDouble()
                val y = when (random.nextInt(6)) {
                    0 -> Double.NaN
                    1 -> -0.0
                    else -> random.nextInt(-5, 6).toDouble()
                }
                doubleArrayOf(x, y)
            }.let { if (trial % 2 == 0) it.sortedBy { row -> row[0] } else it }
            for (hold in listOf(true, false)) {
                val want = frames(data, hold)
                val actual = HaGraph.downSample(data, 10.0, 0.0, 200.0, false, hold)
                assertEquals("trial $trial, hold $hold", bits(want), bits(actual))
            }
            val means = data.filter { !it[1].isNaN() }.groupBy { floor(it[0] / 20) }.values.map { points ->
                DoubleArray(2) { i -> points.map { it[i] }.reduce(Double::plus) / points.size }
            }
            assertEquals(bits(means), bits(HaGraph.downSample(data, 10.0, 0.0, 200.0, true)))
        }
    }

    private fun bits(data: List<DoubleArray>) = data.map { it[0].toRawBits() to it[1].toRawBits() }

    private fun frames(data: List<DoubleArray>, hold: Boolean): List<DoubleArray> {
        val frames = data.groupBy { floor(it[0] / 20) }
        return buildList {
            for ((key, points) in frames) {
                val values = points.filter { !it[1].isNaN() }
                val gap = points.lastOrNull { it[1].isNaN() }
                if (values.isEmpty()) {
                    if (!hold || gap!![0] >= points.first()[0]) add(points.last())
                    continue
                }
                val low = values.reduce { a, b -> if (b[1] < a[1]) b else a }
                val high = values.reduce { a, b -> if (b[1] > a[1]) b else a }
                if (high[0] < low[0]) add(high)
                add(low)
                if (high[0] > low[0]) add(high)
                val extreme = last()
                val last = values.last()
                if (gap != null && gap[0] >= (if (hold) last[0] else extreme[0])) add(gap)
                else if (hold && key + 1 !in frames && extreme[1] != last[1]) add(last)
            }
        }
    }

    @Test fun fillingDatesMatchesInsertingMissingBuckets() {
        val random = Random(4039)
        val dates = EnergyGraphDates(Wall(ZoneOffset.UTC))
        repeat(100) { trial ->
            val series = List(5) { i ->
                val points = List(random.nextInt(30)) {
                    EnergyPoint(random.nextLong(60), random.nextInt(-2, 3).toDouble(), it.toLong())
                }
                EnergySeries("$i", "$i", "${i % 2}", null, false, if (trial % 2 == 0) points.sortedBy { it.x } else points)
            }
            val buckets = List(20) { random.nextLong(60) }
            val times = (series.flatMap { s -> s.points.map { it.x } } + buckets).distinct().sorted()
            val expected = series.map { it.points.toMutableList() }
            for ((index, time) in times.withIndex()) {
                val capped = mutableSetOf<Pair<String, EnergyCap>>()
                for (i in series.indices.reversed()) {
                    val points = expected[i]
                    if (points.isEmpty()) continue
                    val point = points.getOrNull(index)
                    if (point == null || point.x != time) {
                        points.add(index, EnergyPoint(time, 0.0, null, EnergyCap.FLAT))
                        continue
                    }
                    val end = when {
                        point.y == 0.0 -> EnergyCap.FLAT
                        point.y > 0 -> EnergyCap.TOP
                        else -> EnergyCap.BOTTOM
                    }
                    if (end == EnergyCap.FLAT || capped.add(series[i].stack to end)) {
                        points[index] = EnergyPoint(time, point.y, point.start, end)
                    }
                }
            }
            dates.fill(series, buckets)
            fun rows(points: List<EnergyPoint>) = points.map { listOf(it.x, it.y.toRawBits(), it.start, it.cap) }
            for (i in series.indices) assertEquals("trial $trial, series $i", rows(expected[i]), rows(series[i].points))
        }
    }
}
