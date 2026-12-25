/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/** One line series of a chart: points (ms, value; NaN breaks the line), its color and how it's drawn. */
class ChartLine(
    val xs: DoubleArray, val ys: DoubleArray, val color: Int,
    val width: Float = 1.5f, val step: Boolean = false, val smooth: Double = 0.0,
    /** A band: the area down to this other line, filled with [areaColor]. */
    val bandBottom: ChartLine? = null, val areaColor: Int = 0,
    /** An area down to the value axis' origin (ECharts' `areaStyle` with `origin: auto`), filled with [areaColor]. */
    val areaToOrigin: Boolean = false,
    /** Drawn at half opacity before this time (ms): the part of a history from its long-term statistics; NaN for none. */
    val fadedBefore: Double = Double.NaN,
    /** What a tap on a history's line reads; null for a line that says nothing (a fill). */
    val history: HistoryPoints? = null,
)

/** A history line's entity, its [id] in the legend and its name, and all its points, of which the chart has room for some. */
class HistoryPoints(val entity: LineEntity, val id: String, val name: String, private val xs: DoubleArray, private val ys: DoubleArray) {
    /** The last number at or before [time], and its time. */
    fun before(time: Double): Pair<Double, Double>? {
        for (i in xs.indices.reversed()) if (xs[i] <= time && !ys[i].isNaN()) return xs[i] to ys[i]
        return null
    }
}
