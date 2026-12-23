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
    /** `getFirstDefinedItem(entity.smoothing, config.smoothing, …)` (`main.js:119-123`), true with neither. */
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
     * [endMs] the end of the window (`_updateEndTime`, [MiniGraphData.windowEnd]).
     */
    fun update(times: DoubleArray, states: DoubleArray, endMs: Double) {
        if (times.isEmpty()) return
        hasHistory = true
        // _reducer (graph.js:66-77): an item's interval counts back from the end; an item older than the window
        // replaces interval 0, so the state the window opens with stands for it. Kept in primitive arrays (a key per
        // item, then the items sorted by interval in their order), never a boxed list per interval: a dense graph
        // (744 hours at 120 points an hour) has some 89,000 intervals.
        val required = ceil(hours * points).toInt().coerceAtLeast(0)
        val n = times.size
        val key = IntArray(n)
        var lastReplace = -1
        for (i in 0 until n) {
            val age = endMs - times[i]
            val interval = (age / ONE_HOUR * points) - hours * points
            if (interval < 0) {
                val k = floor(abs(interval))
                // `histGroups.length = requiredNumOfPoints` drops the groups past the window's end (graph.js:58-59).
                key[i] = if (k >= required) -1 else k.toInt()
            } else if (required > 0) {
                key[i] = 0
                lastReplace = i
            } else {
                key[i] = -1
            }
        }
        // `res[0] = [item]`: interval 0 holds only what came at or after the last item that replaced it.
        for (i in 0 until lastReplace) if (key[i] == 0) key[i] = -1
        val count = IntArray(required)
        for (i in 0 until n) if (key[i] >= 0) count[key[i]]++
        val start = IntArray(required + 1)
        for (g in 0 until required) start[g + 1] = start[g] + count[g]
        val ordered = DoubleArray(start[required])
        val next = start.copyOf(required)
        for (i in 0 until n) if (key[i] >= 0) ordered[next[key[i]]++] = states[i]
        calcPoints(ordered, start, count)
        if (values.isEmpty()) {
            // Math.min() of nothing is Infinity (graph.js:62-63).
            min = Double.POSITIVE_INFINITY
            max = Double.NEGATIVE_INFINITY
            return
        }
        min = values.min()
        max = values.max()
    }

    /**
     * `_calcPoints` (`graph.js:79-96`): an empty interval repeats the last value before it. Interval `g`'s items are
     * `ordered[start[g] until start[g] + count[g]]`, in the order they came.
     */
    private fun calcPoints(ordered: DoubleArray, start: IntArray, count: IntArray) {
        var xRatio = width / (hours * points - 1)
        if (!xRatio.isFinite()) xRatio = width
        val n = count.size
        val x = DoubleArray(n)
        val v = DoubleArray(n)
        // `history.filter(Boolean)[0]`: before the first interval with items, the first such interval stands in.
        var last = (0 until n).firstOrNull { count[it] > 0 } ?: -1
        for (i in 0 until n) {
            x[i] = xRatio * i + marginX
            if (count[i] > 0) {
                last = i
                v[i] = aggregate(ordered, start[i], count[i])
            } else {
                v[i] = lastValue(ordered, start, count, last)
            }
        }
        xs = x
        values = v
    }

    /** The aggregate functions (`graph.js:9-19`, `213-251`) over `items[from until from + len]`; an unknown name averages. */
    private fun aggregate(items: DoubleArray, from: Int, len: Int): Double {
        val end = from + len
        return when (aggregate) {
            "median" -> {
                // `[...items].sort((a, b) => parseFloat(a) - parseFloat(b))` compares the items (objects), not their
                // states: NaN every time, so the order stays as it came (graph.js:218).
                val mid = (len - 1) / 2
                if (len % 2 == 1) items[from + mid] else (items[from + mid] + items[from + mid + 1]) / 2
            }
            "max" -> max(items, from, end)
            "min" -> min(items, from, end)
            "first" -> items[from]
            "last" -> items[end - 1]
            "sum" -> sum(items, from, end)
            "delta" -> max(items, from, end) - min(items, from, end)
            "diff" -> items[end - 1] - items[from]
            else -> sum(items, from, end) / len
        }
    }

    private fun sum(a: DoubleArray, from: Int, end: Int): Double { var s = 0.0; for (i in from until end) s += a[i]; return s }
    private fun max(a: DoubleArray, from: Int, end: Int): Double { var m = a[from]; for (i in from + 1 until end) m = Math.max(m, a[i]); return m }
    private fun min(a: DoubleArray, from: Int, end: Int): Double { var m = a[from]; for (i in from + 1 until end) m = Math.min(m, a[i]); return m }

    /** `_lastValue` (`graph.js:253-259`): 0 for `delta` and `diff`, else interval [last]'s last state (0 if none). */
    private fun lastValue(items: DoubleArray, start: IntArray, count: IntArray, last: Int): Double {
        if (aggregate == "delta" || aggregate == "diff") return 0.0
        if (last < 0) return 0.0
        val v = items[start[last] + count[last] - 1]
        return if (v.isNaN() || v == 0.0) 0.0 else v
    }
    /**
     * The coords `getPath`, `getPoints` and `getFill` draw: one interval alone gets a second at the right edge
     * (`graph.js:115-117`, `136-138`), and [calcY] says how high each is.
     */
    fun drawnCoords(): Coords {
        if (xs.size == 1) {
            xs = doubleArrayOf(xs[0], width + marginX)
            values = doubleArrayOf(values[0], values[0])
        }
        return Coords(xs.copyOf(), calcY(), values.copyOf())
    }

    /** `_calcY` (`graph.js:98-111`): each value between the axis' [min] and [max]. */
    private fun calcY(): DoubleArray {
        val yRatio = ((max - min) / height).let { if (it == 0.0 || it.isNaN()) 1.0 else it }
        return DoubleArray(xs.size) { i -> height - ((values[i] - min) / yRatio) + marginY * 2 }
    }

    /** `getBars`' rectangles in viewBox units, all as wide as [width], down to the SVG's bottom, each with its value. */
    class Bars(val x: DoubleArray, val y: DoubleArray, val height: DoubleArray, val width: Double, val v: DoubleArray) {
        val size: Int get() = x.size
    }

    /**
     * `getBars(position, total, spacing)` (`graph.js:195-205`): a bar an interval, side by side with the bars of the
     * [total] entities that have a graph, of which this is number [position].
     */
    fun bars(position: Int, total: Int, spacing: Double): Bars {
        val y = calcY()
        val xRatio = ((width - spacing) / ceil(hours * points)) / total
        return Bars(
            DoubleArray(y.size) { i -> (xRatio * i * total) + (xRatio * position) + spacing }, y,
            DoubleArray(y.size) { i -> height - y[i] + marginY * 4 }, xRatio - spacing, values.copyOf(),
        )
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
        if (c.size == 0) return Path(0, 0)
        // M and L, then one Q per point after the first, and the closing Q: exactly n + 2 segments, 4n + 4 numbers.
        val p = Path(c.size + 2, 4 * c.size + 4)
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
        val p = Path(line.ops.size + 3, line.args.size + 4)
        p.append(line)
        p.closing()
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

    /**
     * A path's segments in viewBox units: [ops] holds one entry per segment ([MOVE], [LINE], [QUAD] or [CLOSE]) and
     * [args] their numbers in order, both primitive arrays sized exactly for the path that fills them.
     */
    class Path(opCount: Int, argCount: Int) {
        val ops = IntArray(opCount)
        val args = DoubleArray(argCount)
        private var o = 0
        private var a = 0

        /** The first of [args] that closes a fill, not a point of its line: past them all for a line. */
        var closesAt = argCount
            private set

        fun move(x: Double, y: Double) { ops[o++] = MOVE; args[a++] = x; args[a++] = y }
        fun line(x: Double, y: Double) { ops[o++] = LINE; args[a++] = x; args[a++] = y }
        fun quad(cx: Double, cy: Double, x: Double, y: Double) {
            ops[o++] = QUAD; args[a++] = cx; args[a++] = cy; args[a++] = x; args[a++] = y
        }
        fun close() { ops[o++] = CLOSE }

        /** What follows closes the fill along the graph's bottom. */
        fun closing() { closesAt = a }

        /** [other]'s segments, appended. */
        fun append(other: Path) {
            System.arraycopy(other.ops, 0, ops, o, other.ops.size)
            System.arraycopy(other.args, 0, args, a, other.args.size)
            o += other.ops.size
            a += other.args.size
        }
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
