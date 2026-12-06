/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * mini-graph-card 0.13.0's `Graph` (`src/graph.js`), one per entity: its history grouped into `points_per_hour`
 * intervals, each interval's value by `aggregate_func`, and the line, fill and points it draws in the card's SVG, whose
 * viewBox is 500 wide and `height` tall (`main.js:549`). Everything here is in viewBox units; the chart scales it to the
 * card's width as the SVG does. Plain arithmetic in the same order as the card's JavaScript, so a coordinate comes out
 * the same double.
 */
internal class MiniGraphGraph(
    /** `hours_to_show` and `points_per_hour` (`graph.js:28-29`). */
    val hours: Double,
    val points: Double,
    /** The entity's `aggregate_func`, else the card's (`main.js:117`). */
    val aggregate: String,
    /** `getFirstDefinedItem(entity.smoothing, config.smoothing, !binary_sensor)` (`main.js:119-123`). */
    val smoothing: Boolean,
    /** `[show.fill ? 0 : line_width, line_width]` (`main.js:114`). */
    val marginX: Double,
    val marginY: Double,
    /** The card's `height` (`main.js:113`). */
    val svgHeight: Double,
) {
    /** `this.width = width - margin[X] * 2` with the card's 500 (`graph.js:23`, `main.js:112`). */
    val width: Double = SVG_WIDTH - marginX * 2

    /** `this.height = height - margin[Y] * 4` (`graph.js:24`). */
    val height: Double = svgHeight - marginY * 4

    /** One interval each: its x and value (`coords`, `graph.js:79-96`). Empty until [update] has history. */
    var xs = DoubleArray(0)
        private set
    var values = DoubleArray(0)
        private set

    /** The coords' lowest and highest value (`graph.js:62-63`), then the axis' bounds the card sets (`main.js:800`). */
    var min = 0.0
    var max = 0.0

    /** Whether [update] has had any history (`this._history`, which `renderGraph` waits for: `main.js:330-334`). */
    var hasHistory = false
        private set

    /**
     * `update(history)` (`graph.js:48-64`): [times] (ms) and [states] are the entity's numeric history in time order, and
     * [endMs] the end of the window (`_updateEndTime`, `new Date()` for `group_by: interval`).
     */
    fun update(times: DoubleArray, states: DoubleArray, endMs: Double) {
        if (times.isEmpty()) return
        hasHistory = true
        // _reducer (graph.js:66-77): an item's interval counts back from the end; an item older than the window
        // replaces interval 0, so the state the window opens with stands for it.
        val required = ceil(hours * points).toInt().coerceAtLeast(0)
        val groups = arrayOfNulls<ArrayList<Double>>(required)
        for (i in times.indices) {
            val age = endMs - times[i]
            val interval = (age / ONE_HOUR * points) - hours * points
            if (interval < 0) {
                val key = floor(abs(interval))
                // `histGroups.length = requiredNumOfPoints` drops the groups past the window's end (graph.js:58-59).
                if (key >= required) continue
                val k = key.toInt()
                (groups[k] ?: ArrayList<Double>().also { groups[k] = it }).add(states[i])
            } else if (required > 0) {
                groups[0] = arrayListOf(states[i])
            }
        }
        calcPoints(groups)
        if (values.isEmpty()) {
            // Math.min() of nothing is Infinity (graph.js:62-63).
            min = Double.POSITIVE_INFINITY
            max = Double.NEGATIVE_INFINITY
            return
        }
        min = values.min()
        max = values.max()
    }

    /** `_calcPoints` (`graph.js:79-96`): an empty interval repeats the last value before it. */
    private fun calcPoints(groups: Array<ArrayList<Double>?>) {
        var xRatio = width / (hours * points - 1)
        if (!xRatio.isFinite()) xRatio = width
        val n = groups.size
        val x = DoubleArray(n)
        val v = DoubleArray(n)
        var last: List<Double>? = groups.firstOrNull { it != null }
        for (i in 0 until n) {
            x[i] = xRatio * i + marginX
            val g = groups[i]
            if (g != null) {
                last = g
                v[i] = aggregate(g)
            } else {
                v[i] = lastValue(last)
            }
        }
        xs = x
        values = v
    }

    /** The aggregate functions (`graph.js:9-19`, `213-251`); an unknown name averages. */
    private fun aggregate(items: List<Double>): Double = when (aggregate) {
        "median" -> {
            // `[...items].sort((a, b) => parseFloat(a) - parseFloat(b))` compares the items (objects), not their
            // states: NaN every time, so the order stays as it came (graph.js:218).
            val mid = (items.size - 1) / 2
            if (items.size % 2 == 1) items[mid] else (items[mid] + items[mid + 1]) / 2
        }
        "max" -> items.max()
        "min" -> items.min()
        "first" -> items[0]
        "last" -> items[items.size - 1]
        "sum" -> items.fold(0.0) { s, e -> s + e }
        "delta" -> items.max() - items.min()
        "diff" -> items[items.size - 1] - items[0]
        else -> items.fold(0.0) { s, e -> s + e } / items.size
    }

    /** `_lastValue` (`graph.js:253-259`): 0 for `delta` and `diff`, else the last item's state (0 if none). */
    private fun lastValue(items: List<Double>?): Double {
        if (aggregate == "delta" || aggregate == "diff") return 0.0
        val v = items?.lastOrNull() ?: return 0.0
        return if (v.isNaN() || v == 0.0) 0.0 else v
    }

    /**
     * The coords `getPath`, `getPoints` and `getFill` draw: one interval alone gets a second at the right edge
     * (`graph.js:115-117`, `136-138`), and `_calcY` puts each value between the axis' [min] and [max] (`graph.js:98-111`).
     */
    fun drawnCoords(): Coords {
        if (xs.size == 1) {
            xs = doubleArrayOf(xs[0], width + marginX)
            values = doubleArrayOf(values[0], values[0])
        }
        val yRatio = ((max - min) / height).let { if (it == 0.0 || it.isNaN()) 1.0 else it }
        val ys = DoubleArray(xs.size) { i -> height - ((values[i] - min) / yRatio) + marginY * 2 }
        return Coords(xs.copyOf(), ys, values.copyOf())
    }

    /** The coords in viewBox units, each with its value. */
    class Coords(val x: DoubleArray, val y: DoubleArray, val v: DoubleArray) {
        val size: Int get() = x.size
    }

    /**
     * `getPath()` (`graph.js:134-154`) as its segments: `M p0 L p0`, then a quadratic curve per point whose control is
     * the point and whose end is the midpoint to the next (with [smoothing]; else the next point itself), closed by
     * `Q pn pn`. [Path.ops] holds one entry per segment: [MOVE], [LINE] or [QUAD], with its numbers in [Path.args].
     */
    fun path(c: Coords): Path {
        val p = Path()
        if (c.size == 0) return p
        var lastX = c.x[0]
        var lastY = c.y[0]
        p.move(lastX, lastY)
        // ` ${Z}` right after M is a lineto (SVG's implicit command), and every later ` ${Z}` ends the Q before it.
        var pendingCtrlX = Double.NaN
        var pendingCtrlY = Double.NaN
        for (i in 0 until c.size) {
            val nx = c.x[i]
            val ny = c.y[i]
            val zx: Double
            val zy: Double
            if (smoothing) {
                zx = (lastX - nx) / 2 + nx
                zy = (lastY - ny) / 2 + ny
            } else {
                zx = nx
                zy = ny
            }
            if (pendingCtrlX.isNaN()) p.line(zx, zy) else p.quad(pendingCtrlX, pendingCtrlY, zx, zy)
            pendingCtrlX = nx
            pendingCtrlY = ny
            lastX = nx
            lastY = ny
        }
        // `path += ` ${next[X]},${next[Y]}``: the last Q ends on the last point.
        p.quad(pendingCtrlX, pendingCtrlY, lastX, lastY)
        return p
    }

    /** `getFill(path)` (`graph.js:187-193`): the line, down to the SVG's bottom at its right edge and back to the first x. */
    fun fill(line: Path, c: Coords): Path {
        val p = line.copy()
        val bottom = height + marginY * 4
        p.line(width - marginX * 2, bottom)
        p.line(c.x[0], bottom)
        p.close()
        return p
    }

    /**
     * `getPoints()` (`graph.js:113-131`): with smoothing, the midpoint of each pair of coords and the mean of their
     * values; else the coords themselves. Each is x, y, value.
     */
    fun points(c: Coords): Coords {
        if (!smoothing) return Coords(c.x.copyOf(), c.y.copyOf(), c.v.copyOf())
        val n = (c.size - 1).coerceAtLeast(0)
        val x = DoubleArray(n)
        val y = DoubleArray(n)
        val v = DoubleArray(n)
        for (i in 0 until n) {
            x[i] = (c.x[i] - c.x[i + 1]) / 2 + c.x[i + 1]
            y[i] = (c.y[i] - c.y[i + 1]) / 2 + c.y[i + 1]
            v[i] = (c.v[i] + c.v[i + 1]) / 2
        }
        return Coords(x, y, v)
    }

    /** A path's segments in viewBox units, the numbers of each in order. */
    class Path {
        val ops = ArrayList<Int>()
        val args = ArrayList<Double>()

        fun move(x: Double, y: Double) { ops += MOVE; args += x; args += y }
        fun line(x: Double, y: Double) { ops += LINE; args += x; args += y }
        fun quad(cx: Double, cy: Double, x: Double, y: Double) { ops += QUAD; args += cx; args += cy; args += x; args += y }
        fun close() { ops += CLOSE }

        fun copy(): Path = Path().also { it.ops.addAll(ops); it.args.addAll(args) }
    }

    companion object {
        const val SVG_WIDTH = 500.0
        const val ONE_HOUR = 1000.0 * 3600
        const val MOVE = 0
        const val LINE = 1
        const val QUAD = 2
        const val CLOSE = 3
    }
}
