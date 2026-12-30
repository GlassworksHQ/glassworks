/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Path
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.energy.Wall
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.ceil
import kotlin.math.floor
import org.json.JSONArray
import org.json.JSONObject

/** One entry of a `history/stream` answer, minimal and compressed (HA's `EntityHistoryState`): state, `lu` in seconds. */
class HistoryState(val s: String, var lu: Double, val a: JSONObject? = null) {
    /** `lc` in seconds, when it differs from [lu]; NaN when absent. */
    var lc: Double = Double.NaN
}

/**
 * The data side of Home Assistant's graphs, ported from its frontend (home-assistant/frontend 20261125.1, the release
 * HA 2026.12 ships; 20261028.x's down-sampling is kept for HA 2026.11) so Vitro asks for the same data and draws the
 * same points:
 * `src/data/history.ts` (the `history/stream` request and `HistoryStream`), `src/components/chart/down-sample.ts`
 * (`downSampleLineData`), `src/panels/lovelace/common/graph/coordinates.ts` (`calcPoints`) and `get-path.ts`.
 */
object HaGraph {
    const val HOUR_MS = 3_600_000.0

    /** Domains whose history needs attributes (`NEED_ATTRIBUTE_DOMAINS`, history.ts). */
    private val NEED_ATTRIBUTE_DOMAINS = setOf("climate", "humidifier", "input_datetime", "water_heater", "person", "device_tracker")

    /** `Date.prototype.toISOString`: UTC with milliseconds. */
    fun isoString(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }
        .format(Date(ms))

    /** `entityIdHistoryNeedsAttributes`: no state yet, or a domain whose history graph reads attributes. */
    fun needsAttributes(entityId: String, hasState: Boolean): Boolean =
        !hasState || entityId.substringBefore('.') in NEED_ATTRIBUTE_DOMAINS

    /**
     * `subscribeHistoryStatesTimeWindow`'s message: the stream of [entityIds] from [hoursToShow] hours before [nowMs].
     * [hasState] says whether the frontend holds a state for an entity (it asks for attributes when it doesn't).
     */
    fun historyStreamMessage(entityIds: List<String>, hoursToShow: Double, nowMs: Long, hasState: (String) -> Boolean): JSONObject =
        JSONObject()
            .put("type", "history/stream")
            .put("entity_ids", JSONArray(entityIds))
            // new Date(new Date().getTime() - 60 * 60 * hoursToShow * 1000): a Date keeps whole milliseconds.
            .put("start_time", isoString(jsDateMs(nowMs - 60.0 * 60.0 * hoursToShow * 1000.0)))
            .put("minimal_response", true)
            .put("significant_changes_only", true)
            .put("no_attributes", !entityIds.any { needsAttributes(it, hasState(it)) })

    /** `new Date(x).getTime()`: a time value is truncated toward zero to whole milliseconds. */
    fun jsDateMs(x: Double): Long = x.toLong()

    /**
     * Where a history graph's link and statistics start, [hours] before [now]. [exact] ([HaChange.HISTORY_EXACT_HOURS]): date-fns'
     * `subHours`. Earlier it's `setHours(getHours() - hours)`: back on the local clock, an hour more or less over a clock
     * change, and `setHours` cuts a fraction off the hour it's given.
     */
    fun hoursBefore(now: Long, hours: Double, exact: Boolean, zone: ZoneId = ZoneId.systemDefault()): Long {
        if (exact) return jsDateMs(now - hours * HOUR_MS)
        val local = LocalDateTime.ofInstant(Instant.ofEpochMilli(now), zone)
        return Wall.jsLocal(local.withHour(0).plusHours((local.hour - hours).toLong()), zone)
    }

    /** JavaScript's `Number(string)`: NaN for anything that isn't a whole numeric literal (`""` is 0). */
    fun jsNumber(s: String): Double = HaFormat.jsNumberOrNaN(s)

    /** One entity's states of a stream message. */
    fun parseStates(arr: JSONArray?): MutableList<HistoryState> {
        if (arr == null) return ArrayList()
        val out = ArrayList<HistoryState>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val s = o.opt("s")
            out += HistoryState(if (s == null || s == JSONObject.NULL) "null" else s.toString(), o.optDouble("lu", o.optDouble("lc", 0.0)), o.optJSONObject("a"))
                .also { it.lc = o.optDouble("lc", Double.NaN) }
        }
        return out
    }

    /** HA's `HistoryStream`: merges the messages of one `history/stream` subscription, dropping what ages out. */
    class Stream(private val hoursToShow: Double?) {
        var combined: LinkedHashMap<String, MutableList<HistoryState>> = LinkedHashMap()
            private set

        /**
         * The stream starts over: its subscription was sent again on a new connection, with a fresh window, and the
         * next message is that window whole (`first` of a held subscription). What came before goes.
         */
        fun restart() {
            combined = LinkedHashMap()
        }

        /** [message] is one event (`{states, start_time, end_time}`); [nowMs] the frontend's clock when it arrives. */
        fun process(message: JSONObject, nowMs: Long): Map<String, List<HistoryState>> {
            val statesObj = message.optJSONObject("states") ?: JSONObject()
            val stream = LinkedHashMap<String, MutableList<HistoryState>>()
            for (k in statesObj.keys()) stream[k] = parseStates(statesObj.optJSONArray(k))
            if (combined.isEmpty()) {
                combined = stream
                return combined
            }
            if (stream.isEmpty()) return combined
            val purgeBefore = hoursToShow?.takeIf { it != 0.0 }?.let { (nowMs - 60 * 60 * it * 1000) / 1000.0 }
            val next = LinkedHashMap<String, MutableList<HistoryState>>()
            fun processEntity(id: String) {
                val inCombined = id in combined
                val fresh = stream[id]
                if (inCombined && fresh != null) {
                    val old = combined.getValue(id)
                    val merged = ArrayList(old).apply { addAll(fresh) }
                    if (fresh.isNotEmpty() && old.isNotEmpty() && fresh[0].lu < old.last().lu) merged.sortBy { it.lu }
                    next[id] = merged
                } else if (inCombined) {
                    next[id] = combined.getValue(id)
                } else {
                    next[id] = fresh ?: ArrayList()
                    return
                }
                if (purgeBefore == null) return
                val kept = ArrayList<HistoryState>()
                var lastExpired: HistoryState? = null
                for (st in next.getValue(id)) if (st.lu < purgeBefore) lastExpired = st else kept += st
                if (lastExpired == null) return
                next[id] = kept
                if (kept.isNotEmpty() && kept[0].lu == purgeBefore) return
                lastExpired.lu = purgeBefore
                lastExpired.lc = Double.NaN
                kept.add(0, lastExpired)
            }
            for (id in combined.keys.toList()) processEntity(id)
            for (id in stream.keys) if (id !in combined) processEntity(id)
            combined = next
            return combined
        }
    }

    // --- down-sample.ts --------------------------------------------------------------------------------------------

    private const val SECOND = 1000.0
    private const val MINUTE = 60 * SECOND
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR
    private val FRAME_SIZES: DoubleArray = (
        listOf(1, 2, 3, 5, 10, 20, 30, 50, 100, 200, 300, 500).map { it.toDouble() } +
            listOf(1, 2, 3, 5, 10, 15, 20, 30).map { it * SECOND } +
            listOf(1, 2, 3, 5, 10, 15, 20, 30).map { it * MINUTE } +
            listOf(1, 2, 3, 4, 6, 8, 12).map { it * HOUR } +
            listOf(DAY)
        ).toDoubleArray()

    /** `snapFrameSize`: the largest frame size that divides the clock and isn't above [step]. */
    fun snapFrameSize(step: Double): Double {
        if (step >= DAY) return floor(step / DAY) * DAY
        var snapped = FRAME_SIZES[0]
        for (size in FRAME_SIZES) {
            if (size > step) break
            snapped = size
        }
        return snapped
    }

    /**
     * `downSampleLineData` for `[x, y]` points (y NaN for a gap marker, as the chart data's `null`): at most
     * [maxDetails] frames on absolute time, the mean of each ([useMean]) or its min and max in order.
     *
     * [holdLast] is HA 2026.12's rule (frontend 20261125.1): a frame's last value also stays when it differs from the
     * frame's later extreme and no point falls in the next frame, because a step line holds it until the next point;
     * a gap marker then counts against the frame's last value, not its later extreme. Before 2026.12 neither held.
     */
    fun downSample(
        data: List<DoubleArray>,
        maxDetails: Double,
        minX: Double?,
        maxX: Double?,
        useMean: Boolean,
        holdLast: Boolean = true,
    ): List<DoubleArray> {
        if (data.isEmpty() || data.size <= maxDetails) return data
        val step = sampleStep(minX ?: data.first()[0], maxX ?: data.last()[0], maxDetails) ?: return data
        val out = ArrayList<DoubleArray>()
        frames(data.size, step, useMean, { data[it][0] }, { data[it][1] }) { frame, next ->
            if (useMean) out += doubleArrayOf(frame.sumX / frame.count, frame.sumY / frame.count)
            else frame.keep(holdLast, next, { data[it][0] }, { data[it][1] }) { out += data[it] }
        }
        return out
    }

    /** Sample a statistics line in its original arrays, without a pair of coordinates per input point. */
    internal fun downSample(
        xs: DoubleArray, ys: DoubleArray, maxDetails: Double, minX: Double, maxX: Double?, holdLast: Boolean,
    ): Pair<DoubleArray, DoubleArray> {
        if (xs.isEmpty() || xs.size <= maxDetails) return xs to ys
        val step = sampleStep(minX, maxX ?: xs.last(), maxDetails) ?: return xs to ys
        val size = maxDetails.toInt().coerceIn(0, xs.size)
        val times = ChartValues(size)
        val values = ChartValues(size)
        frames(xs.size, step, false, { xs[it] }, { ys[it] }) { frame, next ->
            frame.keep(holdLast, next, { xs[it] }, { ys[it] }) { i ->
                times.add(xs[i])
                values.add(ys[i])
            }
        }
        return times.array() to values.array()
    }

    private fun sampleStep(min: Double, max: Double, details: Double): Double? {
        val step = ceil((max - min) / floor(details))
        return if (step.isFinite() && step > 0) snapFrameSize(step) else null
    }

    /**
     * Recorder times normally increase. Keep just one frame until we know if the next one is present.
     * For unordered times preserve the order frames first appeared in, including later returns to a frame.
     */
    private inline fun frames(
        size: Int, step: Double, mean: Boolean, x: (Int) -> Double, y: (Int) -> Double, emit: (Frame, Boolean) -> Unit,
    ) {
        var previous = 0.0
        for (i in 0 until size) {
            val time = x(i)
            if (time.isNaN()) continue
            // The map distinguishes signed zeros. Above 2^53, adding one needn't advance the frame.
            if (time.compareTo(previous) < 0 || time >= (1L shl 53)) {
                val frames = LinkedHashMap<Double, Frame>()
                for (j in 0 until size) {
                    val t = x(j)
                    val v = y(j)
                    if (t.isNaN() || mean && v.isNaN()) continue
                    frames.getOrPut(floor(t / step)) { Frame() }.add(j, t, v, mean, y)
                }
                for ((key, frame) in frames) emit(frame, frames.containsKey(key + 1))
                return
            }
            previous = time
        }
        val frame = Frame()
        var key = Double.NaN
        for (i in 0 until size) {
            val time = x(i)
            val value = y(i)
            if (time.isNaN() || mean && value.isNaN()) continue
            val at = floor(time / step)
            if (at != key) {
                if (!key.isNaN()) emit(frame, key + 1 == at)
                frame.reset()
                key = at
            }
            frame.add(i, time, value, mean, y)
        }
        if (!key.isNaN()) emit(frame, false)
    }

    private class Frame {
        var count = 0
        var sumX = 0.0
        var sumY = 0.0
        private var low = 0
        private var high = 0
        private var last = 0
        private var gap = -1
        fun reset() {
            count = 0
            gap = -1
        }

        inline fun add(index: Int, x: Double, y: Double, mean: Boolean, value: (Int) -> Double) {
            if (mean) {
                sumX = if (count == 0) x else sumX + x
                sumY = if (count == 0) y else sumY + y
            } else if (y.isNaN()) {
                // In a frame of gaps only, HA compares the last gap with the first.
                if (count == 0 && gap < 0) last = index
                gap = index
                return
            } else {
                if (count == 0 || y < value(low)) low = index
                if (count == 0 || y > value(high)) high = index
                last = index
            }
            count++
        }

        inline fun keep(holdLast: Boolean, next: Boolean, x: (Int) -> Double, y: (Int) -> Double, take: (Int) -> Unit) {
            val keepGap = gap >= 0 && if (holdLast) x(gap) >= x(last) else count == 0 || x(gap) >= maxOf(x(low), x(high))
            if (count > 0) {
                if (x(low) > x(high)) take(high)
                take(low)
                if (x(low) < x(high)) take(high)
                val later = if (x(low) < x(high)) high else low
                if (holdLast && !keepGap && !next && y(last) != y(later)) take(last)
            }
            if (keepGap) take(gap)
        }
    }

    // --- coordinates.ts / get-path.ts ------------------------------------------------------------------------------

    /** Graph coordinates and the y the fill closes on (`hui-graph-base`'s `yAxisOrigin`: the bottom, or zero). */
    class Coords(val points: List<DoubleArray>, val yAxisOrigin: Double)

    /** `calcPoints`: [history] (x ms, y) scaled into [width] x [height], y down, plus the last value held to the right edge. */
    fun calcPoints(history: List<DoubleArray>, width: Double, height: Double, minXLimit: Double?, maxXLimit: Double?, minYLimit: Double?, maxYLimit: Double?): List<DoubleArray> =
        calcCoords(history, width, height, minXLimit, maxXLimit, minYLimit, maxYLimit).points

    /**
     * `calcPoints` with its `yAxisOrigin`: the bottom while every value is positive, the top while all are negative,
     * zero's height between them. The footer draws its fill to the bottom (it doesn't pass the origin on); the tile's
     * trend graph closes it on the origin.
     */
    fun calcCoords(history: List<DoubleArray>, width: Double, height: Double, minXLimit: Double?, maxXLimit: Double?, minYLimit: Double?, maxYLimit: Double?): Coords {
        if (history.isEmpty()) return Coords(emptyList(), height)
        var yAxisOrigin = height
        var minY = minYLimit ?: history[0][1]
        var maxY = maxYLimit ?: history[0][1]
        val minX = minXLimit ?: history[0][0]
        val maxX = maxXLimit ?: history[history.size - 1][0]
        for (p in history) {
            if (p[1] < minY) minY = p[1] else if (p[1] > maxY) maxY = p[1]
        }
        val rangeY = (maxY - minY).takeIf { it != 0.0 && !it.isNaN() } ?: (minY * 0.1)
        maxY += rangeY * 0.1
        minY -= rangeY * 0.1
        if (maxY < 0) {
            maxY = minOf(0.0, maxY)
            yAxisOrigin = 0.0
        } else if (minY < 0) {
            yAxisOrigin = maxY / ((maxY - minY).takeIf { it != 0.0 && !it.isNaN() } ?: 1.0) * height
        } else {
            minY = maxOf(0.0, minY)
        }
        val yDenom = (maxY - minY).takeIf { it != 0.0 && !it.isNaN() } ?: 1.0
        val xDenom = (maxX - minX).takeIf { it != 0.0 && !it.isNaN() } ?: 1.0
        val points = ArrayList<DoubleArray>(history.size + 1)
        for (p in history) points += doubleArrayOf((p[0] - minX) / xDenom * width, height - (p[1] - minY) / yDenom * height)
        points += doubleArrayOf(width, points.last()[1])
        return Coords(points, yAxisOrigin)
    }

    /**
     * `coordinatesMinimalResponseCompressedState`: an entity's states to footer coordinates. [since202612] draws as
     * HA 2026.12 does: the line holds the value flat across a stretch where the sensor went quiet ([holdQuiet]), and
     * the down-sampling keeps a frame's held value ([downSample]'s `holdLast`).
     */
    fun footerCoordinates(
        states: List<HistoryState>,
        width: Double,
        height: Double,
        maxDetails: Double,
        minX: Double?,
        maxX: Double?,
        minY: Double?,
        maxY: Double?,
        useMean: Boolean,
        since202612: Boolean = true,
    ): List<DoubleArray> = graphCoords(states, width, height, maxDetails, minX, maxX, minY, maxY, useMean, since202612).points

    /** `coordinatesMinimalResponseCompressedState` with its `yAxisOrigin` (no states: none, at 0, as HA's). */
    fun graphCoords(
        states: List<HistoryState>,
        width: Double,
        height: Double,
        maxDetails: Double,
        minX: Double?,
        maxX: Double?,
        minY: Double?,
        maxY: Double?,
        useMean: Boolean,
        since202612: Boolean = true,
    ): Coords {
        if (states.isEmpty()) return Coords(emptyList(), 0.0)
        val mapped = ArrayList<DoubleArray>(states.size)
        // Whether a state that isn't a number (unavailable) follows each reading: the value is unknown from there.
        val unknownAfter = ArrayList<Boolean>(states.size)
        for (st in states) {
            val v = jsNumber(st.s)
            if (v.isNaN()) {
                if (unknownAfter.isNotEmpty()) unknownAfter[unknownAfter.size - 1] = true
                continue
            }
            mapped += doubleArrayOf(st.lu * 1000, v)
            unknownAfter += false
        }
        val sampled = downSample(mapped, maxDetails, minX, maxX, useMean, since202612)
        val points = if (since202612) holdQuiet(mapped, unknownAfter, sampled, maxDetails, useMean, minX, maxX) else sampled
        return calcCoords(points, width, height, minX, maxX, minY, maxY)
    }

    // A stretch without readings is quiet when it is this many times the average distance between the other readings
    // and this much of the graph (coordinates.ts, HA 2026.12).
    private const val QUIET_DISTANCE = 3.0
    private const val QUIET_WIDTH = 0.1

    /** `findQuietStretches`: the readings the sensor went quiet after (the last one's stretch runs to [maxX]). */
    private fun quietStretches(history: List<DoubleArray>, unknownAfter: List<Boolean>, maxX: Double, frame: Double, startsAtWindow: Boolean): List<Int> {
        if (history.size < 2) return emptyList()
        val width = maxX - history[0][0]
        if (width <= 0) return emptyList()
        val quiet = ArrayList<Int>()
        for (i in history.indices) {
            val nextX = if (i + 1 < history.size) history[i + 1][0] else maxX
            val distance = nextX - history[i][0]
            // `Math.max(…) || distance / 10`: 0 (or NaN) falls back to a tenth of the stretch.
            val spacing = maxOf((width - distance) / (history.size - 1), 0.0).takeIf { it != 0.0 && !it.isNaN() } ?: (distance / 10)
            if (!unknownAfter[i] && distance > QUIET_DISTANCE * spacing &&
                ((i == 0 && startsAtWindow) || (distance > QUIET_WIDTH * width && distance > frame))
            ) quiet += i
        }
        return quiet
    }

    /**
     * `holdQuietStretches` (HA 2026.12): [sampled] with the value held flat across each quiet stretch of [history]:
     * the reading before it, a held line from one average distance after it to two and one before the next reading,
     * and that reading too unless the graph shows means.
     */
    internal fun holdQuiet(
        history: List<DoubleArray>,
        unknownAfter: List<Boolean>,
        sampled: List<DoubleArray>,
        maxDetails: Double,
        useMean: Boolean,
        minXLimit: Double?,
        maxXLimit: Double?,
    ): List<DoubleArray> {
        if (history.isEmpty()) return sampled
        val minX = minXLimit ?: history[0][0]
        val maxX = maxXLimit ?: history[history.size - 1][0]
        val quiet = quietStretches(
            history, unknownAfter, maxX,
            ceil((maxX - minX) / maxOf(floor(maxDetails), 1.0)),
            minXLimit != null && history[0][0] <= minXLimit,
        )
        if (quiet.isEmpty()) return sampled
        val ends = quiet.map { history.getOrNull(it + 1)?.get(0) ?: maxX }
        val quietWidth = quiet.indices.sumOf { ends[it] - history[quiet[it]][0] }
        val spacing = (maxX - history[0][0] - quietWidth) / maxOf(sampled.size - 1, 1)
        val out = ArrayList<DoubleArray>()
        var next = 0
        quiet.forEachIndexed { i, index ->
            val settled = history[index]
            val resumed = history.getOrNull(index + 1)
            val endX = ends[i]
            val step = minOf(spacing.takeIf { it != 0.0 && !it.isNaN() } ?: ((endX - settled[0]) / 10), (endX - settled[0]) / 4)
            while (next < sampled.size && sampled[next][0] <= settled[0]) out += sampled[next++]
            val last = out.lastOrNull()
            if (last == null || last[0] != settled[0] || last[1] != settled[1]) out += settled
            // A frame's mean that lands inside the stretch stands for the readings after it: it moves to where they start.
            val moved = ArrayList<DoubleArray>()
            while (next < sampled.size && sampled[next][0] < endX) moved += doubleArrayOf(endX, sampled[next++][1])
            out += doubleArrayOf(settled[0] + step, settled[1])
            out += doubleArrayOf(endX - 2 * step, settled[1])
            out += doubleArrayOf(endX - step, settled[1])
            out += moved
            val kept = sampled.getOrNull(next)
            if (resumed != null && !useMean && (kept == null || kept[0] != resumed[0] || kept[1] != resumed[1])) out += resumed
        }
        while (next < sampled.size) out += sampled[next++]
        return out
    }

    /**
     * `getPath`: a smooth line through [coords], quadratic curves through the midpoints, scaled by [scale] (CSS px to
     * device px). Returns null for no points.
     */
    fun smoothPath(coords: List<DoubleArray>, scale: Float, path: Path = Path()): Path? {
        if (coords.isEmpty()) return null
        path.reset()
        fun x(p: DoubleArray) = (p[0] * scale).toFloat()
        fun y(p: DoubleArray) = (p[1] * scale).toFloat()
        var last = coords[0]
        path.moveTo(x(last), y(last))
        path.lineTo(x(last), y(last))
        for (next in coords) {
            val mx = ((last[0] - next[0]) / 2 + next[0])
            val my = ((last[1] - next[1]) / 2 + next[1])
            // " Zx,Zy Q nx,ny": the Q's control point is the previous point, its end the midpoint (see getPath's tokens).
            path.quadTo(x(last), y(last), (mx * scale).toFloat(), (my * scale).toFloat())
            last = next
        }
        path.quadTo(x(last), y(last), x(last), y(last))
        return path
    }
}

/** Primitive chart coordinates. Only gaps or repeats normally take a series past the initial row count. */
internal class ChartValues(capacity: Int) {
    private var values = DoubleArray(capacity)
    private var size = 0

    fun add(value: Double) {
        if (size == values.size) values = values.copyOf(size + size / 2 + 1)
        values[size++] = value
    }

    fun array(): DoubleArray = if (size == values.size) values else values.copyOf(size)
}
