/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * The donut and its labels are ported to Kotlin from Apache ECharts 6.1.0 (https://github.com/apache/echarts), Copyright
 * 2017-2026 The Apache Software Foundation, under the Apache License 2.0 (LICENSES/Apache-2.0.txt):
 * `src/chart/pie/pieLayout.ts` and `src/chart/pie/labelLayout.ts`. Its slices follow zrender 6.1.0
 * (https://github.com/ecomfe/zrender), Copyright (c) 2017, Baidu Inc., under the BSD 3-Clause License
 * (LICENSES/BSD-3-Clause.txt): `src/graphic/helper/roundSector.ts`. Changed: only what Home Assistant's devices chart uses,
 * on Android's own canvas.
 */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sqrt
import kotlin.math.tan

/** A device in its chart: its name, its color, what a tap on its name opens (null: nothing), and its [statistic]. */
internal class DeviceSlice(val name: String, val color: Int, val value: Double, val compared: Double?, val opens: String?, val statistic: String? = null)

/** A device chart as it's drawn: the scene, where each device's name is, and whose bar or slice is at a place, CSS px. */
internal class DeviceScene(val scene: ChartScene, val names: List<Pair<RectF, String>>, val at: (x: Float, y: Float) -> Hit?) {
    /** The device's bar or slice, or the one of the period it's [compared] with. */
    class Hit(val slice: DeviceSlice, val compared: Boolean)
}

/** One Gecko canvas font for the whole label, the truncation guesses and the final grid or collision box. */
private class DeviceText(private val density: Float, size: Float = 12f, private val bold: Boolean = false) {
    private val au = GeckoTextCut.appUnitsPerDevPx(density)

    // Firefox 159, CanvasRenderingContext2D::SetFont and QuantizeFontSize. Gecko removes the
    // page scale, keeps seven significant bits of the font size, then converts back through
    // whole app units. At 1.5× the 14 px total measures at 563/40 px, the 12 px names at 480/40.
    private val canvasSize: Float = run {
        val scaled = size * au / 60f
        val step = Math.ulp(scaled) * (1 shl 17)
        (round(scaled / step) * step * 60f).roundToInt().toFloat() / au
    }

    fun width(text: String) = ChartView.width(text, canvasSize, bold, density)
    // zrender's getLineHeight measures one full-width CJK glyph in that same canvas font.
    val lineHeight get() = canvasSize.toDouble()
    // Gecko exposes each canvas advance as a float before zrender adds it in double precision.
    // At 1× "circuit " adds up to 36.000000238 px, so the space starts a new line (#5032).
    fun letter(ch: Char) = ZrText.charWidth(ch, canvasSize, au).toFloat().toDouble()
    fun cut(name: String, room: Float) = ZrText.truncate(name, room.toDouble(), { width(it).toDouble() }, ::letter)
}

/**
 * HA's devices chart in bars (hui-energy-devices-graph-card.ts): ECharts' category axis down the side, the largest first. Since
 * 2027.1 the names are a legend beside it, with [rows] entries: the hidden devices' come last and have no bar.
 */
internal object DeviceBars {
    fun scene(devices: List<DeviceSlice>, compared: Boolean, widthCss: Float, heightCss: Float, mobile: Boolean, ctx: VitroCardContext, unit: String = "kWh", rows: Int? = null): DeviceScene {
        val primary = ctx.primaryInk
        val divider = ctx.liveColor("divider-color")
        val s = ChartScene()
        // A name is cut at `measureTextWidth(name, 12) + 5`, at most 100 px on a phone and 200 elsewhere, but takes only its own
        // width from the grid, and 3 px beside it (`labelLayout`'s margin).
        val font = DeviceText(ctx.dp)
        val most = min(if (mobile) 100f else 200f, ceil(devices.maxOfOrNull { font.width(it.name) } ?: 0f) + 5f)
        val written = devices.map { font.cut(it.name, most) }
        val names = (written.maxOfOrNull(font::width) ?: 0f) + ChartText.LABEL_PAD_X
        val top = devices.maxOfOrNull { max(it.value, it.compared ?: 0.0) } ?: 0.0
        val bottom = devices.minOfOrNull { it.value } ?: 0.0
        val scale = ECharts.valueScale(min(0.0, bottom), max(0.0, top), null, null, 0.0)
        val span = scale.max - scale.min
        fun fraction(v: Double) = (v - scale.min) / span
        // `layOutGridByOuterBounds`: over the grid as configured first, less what the names and the numbers' ends take from it.
        val whole = widthCss - EDGE - RIGHT
        val numbers = scale.ticks.map { it to font.width(plain(it)) }
        var shown = numbersShown(numbers, span, whole, null)
        val past = shown.maxOfOrNull { (v, w) -> fraction(v).toFloat().let { at -> if (at > 0f) (w / 2 + ChartText.LABEL_PAD_X - whole * (1 - at)) / at else 0f } }?.coerceAtLeast(0f) ?: 0f
        val before = names + NAME_GAP
        val room = whole - before - past
        // `expandOrShrinkRect`: with no room left the grid is a line where the two would meet by their shares.
        val left = EDGE + if (room >= 0f) before else whole * before / (before + past)
        // The legend's rows are laid out from this grid, so no label moves it (`outerBoundsMode: "none"`).
        val grid = if (rows != null) RectF(BESIDE_LEFT, BESIDE.top, max(BESIDE_LEFT, widthCss - RIGHT), heightCss - BESIDE.bottom)
            else RectF(left, EDGE, left + max(0f, room), heightCss - 8f - ChartText.X_LABEL_H)
        shown = numbersShown(numbers, span, grid.width(), if (rows != null) null else shown)
        fun x(v: Double) = (grid.left + fraction(v) * grid.width()).toFloat()
        fun snap(at: Float) = ECharts.subPixel(at.toDouble(), 1f)
        fun line(x0: Float, y0: Float, x1: Float, y1: Float) = s.stroke(ChartScene.Stroke(Path().apply { moveTo(x0, y0); lineTo(x1, y1) }, divider, 1f, null))
        // One by one, as ECharts draws them: on a grid without room they're all in one place, and darker for it.
        for (v in scale.ticks) snap(x(v)).let { line(it, grid.top, it, grid.bottom) }
        snap(grid.bottom).let { line(grid.left, it, grid.right, it) }
        for (v in scale.ticks) snap(x(v)).let { line(it, grid.bottom, it, grid.bottom + 5f) }

        val place = grid.height() / max(1, rows ?: devices.size)
        val bar = if (compared) 10f else 20f
        // Two bars, a tenth of one apart.
        val first = if (compared) -bar * 1.05f else -bar / 2
        fun bar(d: DeviceSlice, middle: Float, from: Float, value: Double, fill: Int, border: Int): RectF {
            val box = RectF(x(0.0), middle + from, x(value), middle + from + bar).apply { sort() }
            val r = min(4f, box.width())
            val path = Path().apply { addRoundRect(box, floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f), Path.Direction.CW) }
            // A bar of nothing is still its border, a line on the axis.
            if (box.width() <= 0f) path.apply { reset(); moveTo(box.left, box.top); lineTo(box.left, box.bottom) }
            s.fill(ChartScene.Fill(path, EnergyChart.see(d.color, fill), null))
            s.stroke(ChartScene.Stroke(path, EnergyChart.see(d.color, border), 1f, null, miter = true))
            return box
        }
        val hits = ArrayList<Pair<RectF, String>>()
        val bars = ArrayList<Pair<RectF, DeviceScene.Hit>>()
        fun middle(i: Int) = grid.top + (i + 0.5f) * place
        devices.forEachIndexed { i, d -> bars += bar(d, middle(i), first, d.value, 0x7F, 0xFF) to DeviceScene.Hit(d, false) }
        if (compared) devices.forEachIndexed { i, d -> d.compared?.let { bars += bar(d, middle(i), bar * 0.05f, it, 0x32, 0x7F) to DeviceScene.Hit(d, true) } }
        if (rows == null) devices.forEachIndexed { i, d ->
            s.text(ChartScene.Text(written[i], grid.left - NAME_GAP, middle(i), Paint.Align.RIGHT, primary, false, rtl = pageRtl()))
            if (d.opens != null) hits += RectF(EDGE, middle(i) - place / 2, grid.left - NAME_GAP, middle(i) + place / 2) to d.opens
        }
        for ((v, _) in shown) s.text(ChartScene.Text(plain(v), x(v), grid.bottom + 8f + ChartText.X_LABEL_H / 2, Paint.Align.CENTER, primary, false))
        s.text(ChartScene.Text(unit, grid.right + 15f, grid.bottom, Paint.Align.LEFT, primary, false))
        return DeviceScene(s, hits) { px, py -> bars.firstOrNull { it.first.contains(px, py) }?.second }
    }

    /**
     * `fixMinMaxLabelShow` for the axis' [numbers] (each with its width) on a grid [width] wide: the first and the last give way
     * to the one beside them where the two touch, and stay away when [before], the pass over the wider grid, dropped them.
     */
    private fun numbersShown(numbers: List<Pair<Double, Float>>, span: Double, width: Float, before: List<Pair<Double, Float>>?): List<Pair<Double, Float>> {
        val gone = HashSet<Pair<Double, Float>>()
        fun at(n: Pair<Double, Float>) = (n.first / span * width).toFloat()
        fun outmost(out: Pair<Double, Float>?, inner: Pair<Double, Float>?) {
            if (out == null || inner == null) return
            if (before != null && out !in before) gone += out
            else if (before != null && inner !in before) gone += inner
            else if (out !in gone && inner !in gone && abs(at(out) - at(inner)) + 0.2f <= (out.second + inner.second) / 2) gone += out
        }
        outmost(numbers.getOrNull(0), numbers.getOrNull(1))
        outmost(numbers.getOrNull(numbers.size - 1), numbers.getOrNull(numbers.size - 2))
        return numbers - gone
    }

    /** ECharts' own number: the decimals it needs, thousands between commas, in any language. */
    private fun plain(v: Double): String = if (v < 0) "-" + plain(-v) else java.math.BigDecimal(v.toString()).stripTrailingZeros().toPlainString().let { text ->
        text.substringBefore('.').reversed().chunked(3).joinToString(",").reversed() + if ('.' in text) "." + text.substringAfter('.') else ""
    }

    /** The grid of 2027.1's bars, from the top and the end of the chart. */
    val BESIDE = ChartLegendView.Beside(top = 0f, bottom = 24f)
    private const val BESIDE_LEFT = 8f
    private const val EDGE = 5f
    private const val RIGHT = 40f
    private const val NAME_GAP = 5f
}

/**
 * HA's devices chart as a donut, with the total in the middle and the names round it: ECharts' pie (`chart/pie/pieLayout.ts`)
 * with its labels moved off each other and wrapped in the room beside it (`chart/pie/labelLayout.ts`).
 */
internal class DevicePie(private val devices: List<DeviceSlice>, private val compared: Boolean, private val total: List<String>, private val mobile: Boolean) {
    private class Label(val font: DeviceText, val slice: DeviceSlice, var x: Double, var y: Double, val points: Array<DoubleArray>, val right: Boolean, val nx: Double, val ny: Double) {
        /** None for an empty name, which has no box either. */
        var lines = listOfNotNull(slice.name.ifEmpty { null })
            set(value) {
                field = value
                width = wide(value)
            }
        fun wide(lines: List<String>): Double = lines.maxOfOrNull { font.width(it) + BORDER } ?: 0.0
        var width = wide(lines)
            private set
        var target = 0.0
        val height get() = 2 + if (lines.isEmpty()) 0.0 else lines.size * font.lineHeight + BORDER

        /** The top of its box, which moves with it. */
        var top = 0.0
    }

    fun scene(widthCss: Float, heightCss: Float, ctx: VitroCardContext, totalColor: Int = ctx.secondaryInk): DeviceScene {
        val primary = ctx.primaryInk
        val fill = ctx.chartTextBorder(ctx.theme.cardBackgroundColor)
        val s = ChartScene()
        val size = min(widthCss, heightCss) / 2.0
        val cx = widthCss / 2.0
        val cy = heightCss / 2.0
        val r = size * 0.7
        val inner = size * if (compared) 0.5 else 0.4
        val hits = ArrayList<Pair<RectF, String>>()
        val slices = ArrayList<Pair<DoubleArray, DeviceScene.Hit>>()
        val large = HashMap<DeviceSlice, Double>()
        fun ring(values: List<Pair<DeviceSlice, Double>>, from: Double, to: Double, fill: Int, border: Int): List<Pair<DeviceSlice, Double>> {
            if (values.isEmpty()) {
                s.fill(ChartScene.Fill(sector(cx, cy, from, to, 0.0, 2 * PI), EMPTY, null))
                return emptyList()
            }
            return values.zip(turns(values.map { it.second })) { (d, _), (start, end) ->
                val reach = Reach()
                val path = sector(cx, cy, from, to, start, end, reach)
                if (fill == 0x7F) large[d] = reach.size
                s.fill(ChartScene.Fill(path, EnergyChart.see(d.color, fill), null))
                s.stroke(ChartScene.Stroke(path, EnergyChart.see(d.color, border), 1f, null))
                slices += doubleArrayOf(from, to, start, end) to DeviceScene.Hit(d, fill != 0x7F)
                d to if (end - start < LEAST_ANGLE) Double.NaN else (start + end) / 2
            }
        }
        val named = ring(devices.filter { it.value >= 0.0 }.map { it to it.value }, inner, r, 0x7F, 0xFF).filter { !it.second.isNaN() }
        if (compared) ring(devices.filter { it.compared != null }.map { it to it.compared!! }, size * 0.3, size * 0.5, 0x32, 0x7F)
        val names = labels(named, cx, cy, r, widthCss.toDouble(), heightCss.toDouble(), DeviceText(ctx.dp)).map { Named(it, large[it.slice] ?: 0.0, box(it)) }
        // The total is the name of a circle inside the ring, and gives way to a larger slice's or takes a smaller one's place.
        val middle = total.takeIf { it.isNotEmpty() }?.let {
            val hole = size * if (compared) 0.6 else 0.8
            val font = DeviceText(ctx.dp, TOTAL, bold = true)
            val half = (it.maxOf(font::width) + BORDER) / 2
            val tall = ((it.size - 1) * TOTAL_LINE + TOTAL + BORDER) / 2
            Named(null, hole * hole, doubleArrayOf(cx - half, cy - tall, cx + half, cy + tall))
        }
        val shown = apart((names + listOfNotNull(middle)).sortedByDescending { it.area })
        for (l in shown.mapNotNull { it.label }) {
            s.stroke(ChartScene.Stroke(Path().apply { l.points.forEachIndexed { i, p -> if (i == 0) moveTo(p[0].toFloat(), p[1].toFloat()) else lineTo(p[0].toFloat(), p[1].toFloat()) } }, EnergyChart.see(l.slice.color, 0x7F), 1f, null))
            val first = l.y - (l.lines.size - 1) * l.font.lineHeight / 2
            val left = if (l.right) l.x else l.x - l.width
            for ((i, line) in l.lines.withIndex()) {
                bordered(s, fill, ChartScene.Text(line, l.x.toFloat(), (first + i * l.font.lineHeight).toFloat(), if (l.right) Paint.Align.LEFT else Paint.Align.RIGHT, primary, false, rtl = pageRtl()))
            }
            l.slice.opens?.let { hits += RectF(left.toFloat(), (l.y - l.height / 2 - 8).toFloat(), (left + l.width).toFloat(), (l.y + l.height / 2 + 8).toFloat()) to it }
        }
        if (middle != null && middle in shown) for ((i, line) in total.withIndex()) {
            bordered(s, fill, ChartScene.Text(line, cx.toFloat(), (cy + (i - (total.size - 1) / 2.0) * TOTAL_LINE).toFloat(), Paint.Align.CENTER, totalColor, true, size = TOTAL, rtl = pageRtl()))
        }
        return DeviceScene(s, hits) { px, py ->
            val away = sqrt((px - cx) * (px - cx) + (py - cy) * (py - cy))
            // From the top, clockwise.
            val angle = atan2(py - cy, px - cx).let { if (it < -PI / 2) it + 2 * PI else it } + 2 * PI
            slices.firstOrNull { (a, _) -> away in a[0]..a[1] && angle >= a[2] && angle < a[3] }?.second
        }
    }

    /** The pie's texts have 2 px of the card's color round them. */
    private fun bordered(s: ChartScene, fill: Int, t: ChartScene.Text) {
        s.halo(ChartScene.Text(t.text, t.x, t.cy, t.align, fill, t.bold, t.size, rtl = t.rtl, border = BORDER.toFloat()))
        s.text(t)
    }

    /** `pieLabelLayout`: where each name goes, by the [named] slices' middles. On a phone they're at the chart's sides. */
    private fun labels(named: List<Pair<DeviceSlice, Double>>, cx: Double, cy: Double, r: Double, width: Double, height: Double, font: DeviceText): List<Label> {
        val all = named.map { (d, angle) ->
            val nx = cos(angle)
            val ny = sin(angle)
            val x2 = cx + nx * (r + LINE)
            val y2 = cy + ny * (r + LINE)
            val x3 = x2 + if (nx < 0) -LINE_2 else LINE_2
            // A name at the side reads toward it: on the right it ends there.
            val x = if (mobile) (if (nx < 0) SIDE else width - SIDE) else x3 + if (nx < 0) -LABEL_GAP else LABEL_GAP
            Label(font, d, x, y2, arrayOf(doubleArrayOf(cx + nx * r, cy + ny * r), doubleArrayOf(x2, y2), doubleArrayOf(x3, y2)), right = if (mobile) nx <= 0 else nx > 0, nx, ny).also { it.top = y2 - it.height / 2 }
        }
        val margin = if (min(width, height) > 200) 10.0 else 2.0
        for (l in all) {
            val left = l.x < cx
            l.target = when {
                mobile -> if (left) l.points[2][0] - LABEL_GAP - SIDE else width - SIDE - l.points[2][0] - LABEL_GAP
                left -> l.x - margin
                else -> width - l.x - margin
            }
            wrap(l, l.target, force = false)
        }
        for (dir in intArrayOf(1, -1)) {
            val side = all.filter { (it.x < cx) == (dir < 0) }
            val sorted = side.sortedBy { it.top }
            if (side.size >= 2 && shift(sorted, 0.0, height) && !mobile) onEllipse(sorted, cx, cy, r, dir)
        }
        for (l in all) {
            val (_, turn, end) = l.points
            val left = l.x < cx
            if (mobile) end[0] = if (left) SIDE + l.width + LABEL_GAP else width - SIDE - l.width - LABEL_GAP
            else {
                val between = turn[0] - end[0]
                end[0] = l.x + if (left) LABEL_GAP else -LABEL_GAP
                turn[0] = end[0] + between
            }
            turn[1] = l.y
            end[1] = l.y
            straighten(l.points)
            leave(l)
        }
        return all
    }

    /** A slice's name (none: the total), the size of the box round the slice, which decides whose stays, and its text's box. */
    private class Named(val label: Label?, val area: Double, val box: DoubleArray)

    private fun box(l: Label): DoubleArray {
        val left = if (l.right) l.x - BORDER / 2 else l.x + BORDER / 2 - l.width
        val half = l.height / 2 - 1
        return doubleArrayOf(left, l.y - half, left + l.width, l.y + half)
    }

    /** `hideOverlap`: of names still over each other, the first of [names]' alone, and no line to the others' slices. */
    private fun apart(names: List<Named>): List<Named> {
        val shown = ArrayList<Named>()
        for (n in names) {
            val a = n.box
            if (shown.none { val b = it.box; a[0] + TOUCH < b[2] && b[0] + TOUCH < a[2] && a[1] + TOUCH < b[3] && b[1] + TOUCH < a[3] }) shown += n
        }
        return shown
    }

    /**
     * `constrainTextWidth` with `overflow: "break"`: a name in lines no wider than the [room], and then once more in what the
     * widest of them really took. Letters other than ASCII's are taken for wider than they are, so the second time breaks
     * them further: even a name that fits the [room], which HA breaks too.
     */
    private fun wrap(l: Label, room: Double, force: Boolean) {
        if (room >= l.width && !force) return
        fun within(width: Double) = ZrText.wrap(l.slice.name, width, l.font::letter)
        val middle = l.top + l.height / 2
        l.lines = within(ceil(l.wide(within(room))))
        l.top = middle - l.height / 2
    }

    /** `shiftLayoutOnXY`: labels in order down a side, moved off each other and back inside it. Whether any moved. */
    private fun shift(list: List<Label>, from: Double, to: Double): Boolean {
        val n = list.size
        var moved = false
        fun move(by: Double, start: Int, end: Int) {
            if (by != 0.0) moved = true
            for (i in start until end) { list[i].top += by; list[i].y += by }
        }
        var last = 0.0
        for (l in list) {
            val under = l.top - last
            if (under < 0) { l.top -= under; l.y -= under; moved = true }
            last = l.top + l.height
        }
        fun before() = list[0].top - from
        fun after() = to - list[n - 1].top - list[n - 1].height
        fun squeeze(by: Double, most: Double) {
            val gaps = (1 until n).map { max(list[it].top - list[it - 1].top - list[it - 1].height, 0.0) }
            val all = gaps.sum()
            if (all == 0.0) return
            val share = min(abs(by) / all, most)
            if (by > 0) for (i in 0 until n - 1) move(gaps[i] * share, 0, i + 1)
            else for (i in n - 1 downTo 1) move(-gaps[i - 1] * share, i, n)
        }
        var low = before()
        var high = after()
        if (low < 0) squeeze(-low, 0.8)
        if (high < 0) squeeze(high, 0.8)
        low = before()
        high = after()
        fun take(here: Double, there: Double, dir: Int) {
            if (here >= 0) return
            val by = min(there, -here)
            if (by <= 0) return squeeze(-here * dir, 1.0)
            move(by * dir, 0, n)
            val left = by + here
            if (left < 0) squeeze(-left * dir, 1.0)
        }
        take(low, high, 1)
        take(high, low, -1)
        // No room for them all: over each other by as little as it takes.
        fun bail(by: Double) {
            var left = abs(by)
            val each = ceil(left / (n - 1))
            for (i in 0 until n - 1) {
                if (by > 0) move(each, 0, i + 1) else move(-each, n - i - 1, n)
                left -= each
                if (left <= 0) return
            }
        }
        low = before()
        high = after()
        if (low < 0) bail(-low)
        if (high < 0) bail(high)
        return moved
    }

    /** `recalculateX`: labels that moved up or down go back beside the donut, on an ellipse round it. */
    private fun onEllipse(side: List<Label>, cx: Double, cy: Double, r: Double, dir: Int) {
        val a = r + LINE
        for (half in listOf(side.filter { it.y <= cy }, side.filter { it.y > cy })) {
            var b = 0.0
            var farthest = 0.0
            for (l in half) {
                val dy = abs(l.y - cy)
                if (dy < farthest) continue
                val dx = l.x - cx - LINE_2 * dir
                b = if (abs(dx) < a) sqrt(dy * dy / (1 - dx * dx / a / a)) else a
                farthest = dy
            }
            for (l in half) {
                val dy = abs(l.y - cy)
                val x = cx + (sqrt(abs((1 - dy * dy / (b * b)) * a * a)) + LINE_2) * dir
                wrap(l, l.target - (x - l.x) * dir, force = true)
                l.x = x
            }
        }
    }

    /** `limitTurnAngle` at 90°: a line that would double back meets the name's straight from the slice instead. */
    private fun straighten(points: Array<DoubleArray>) {
        val (from, turn, end) = points
        val ax = from[0] - turn[0]
        val ay = from[1] - turn[1]
        val bx = end[0] - turn[0]
        val length = abs(bx)
        val other = sqrt(ax * ax + ay * ay)
        if (other < 1e-3 || length < 1e-3 || ax * bx <= 0) return
        turn[0] = (from[0]).coerceIn(min(turn[0], end[0]), max(turn[0], end[0]))
    }

    /** `limitSurfaceAngle` at 90°: a line that would leave its slice inward goes further along, or straight to the name. */
    private fun leave(l: Label) {
        val (from, turn, end) = l.points
        val along = end[0] - turn[0]
        if (abs(along) < 1e-3 || hypot(turn[0] - from[0], turn[1] - from[1]) < 1e-3) return
        if ((turn[0] - from[0]) * l.nx + (turn[1] - from[1]) * l.ny >= 0) return
        val out = l.nx * sign(along)
        turn[0] = if (out <= 0) end[0]
            else (from[0] + sign(along) * abs(turn[1] - from[1]) * tan(acos(min(out, 1.0)))).coerceIn(min(turn[0], end[0]), max(turn[0], end[0]))
    }

    companion object {
        /** The names' border in the card's color (`textBorderWidth`), which counts as theirs. */
        private const val BORDER = 2.0

        /** `touchThreshold`, for both of them. */
        private const val TOUCH = 0.1

        /** The total's font and line, CSS px: `--ha-font-size-m` and `lineHeight: 24`. */
        private const val TOTAL = 14f
        private const val TOTAL_LINE = 24

        /** `minShowLabelAngle: 15`. */
        private const val LEAST_ANGLE = PI / 12
        private const val LINE = 15.0
        private const val LINE_2 = 10.0
        private const val LABEL_GAP = 5.0
        private const val SIDE = 1.0

        /** CSS `lightgray`: every device hidden. */
        private val EMPTY = Color.rgb(0xD3, 0xD3, 0xD3)
        private const val CORNER = 4.0
        private const val E = 1e-4

        // As browsers work them out, to the last bit: slices of one size differ only there, and ECharts goes by it.
        private fun sin(x: Double) = StrictMath.sin(x)
        private fun cos(x: Double) = StrictMath.cos(x)
        private fun acos(x: Double) = StrictMath.acos(x)
        private fun atan2(y: Double, x: Double) = StrictMath.atan2(y, x)

        /** Where each of [values]' slices starts and ends, from the top and clockwise. Nothing at all is as much of each. */
        internal fun turns(values: List<Double>): List<Pair<Double, Double>> {
            val sum = values.sum()
            val unit = PI / (if (sum == 0.0) values.size.toDouble() else sum) * 2
            var at = -PI / 2 + 2 * PI
            return values.map { v -> (at to at + (if (sum == 0.0) unit else v * unit)).also { at = it.second } }
        }

        /** The box round a slice as zrender finds it (`core/PathProxy.ts`, `core/bbox.ts`), with its border. */
        internal class Reach {
            private var x0 = Double.POSITIVE_INFINITY
            private var y0 = Double.POSITIVE_INFINITY
            private var x1 = Double.NEGATIVE_INFINITY
            private var y1 = Double.NEGATIVE_INFINITY
            val size: Double get() = (x1 - x0 + 1) * (y1 - y0 + 1)

            fun at(x: Double, y: Double) {
                x0 = min(x0, x); y0 = min(y0, y)
                x1 = max(x1, x); y1 = max(y1, y)
            }

            private fun turned(angle: Double) = Math.round(angle / PI * 1e8) / 1e8 % 2 * PI

            fun arc(x: Double, y: Double, r: Double, start: Double, end: Double, clockwise: Boolean) {
                fun on(angle: Double) = at(cos(angle) * r + x, sin(angle) * r + y)
                // `normalizeArcAngles`, and the sweep it's kept as.
                val from = turned(start).let { if (it < 0) it + 2 * PI else it }
                var to = end + (from - start)
                if (clockwise && to - from >= 2 * PI) to = from + 2 * PI
                else if (!clockwise && from - to >= 2 * PI) to = from - 2 * PI
                else if (clockwise && from > to) to = from + (2 * PI - turned(from - to))
                else if (!clockwise && from < to) to = from - (2 * PI - turned(to - from))
                to = to - from + from
                val turn = abs(from - to)
                if (turn % (2 * PI) < 1e-4 && turn > 1e-4) { at(x - r, y - r); return at(x + r, y + r) }
                on(from)
                on(to)
                var a = (if (clockwise) from else to) % (2 * PI)
                var b = (if (clockwise) to else from) % (2 * PI)
                if (a < 0) a += 2 * PI
                if (b < 0) b += 2 * PI
                if (a > b) b += 2 * PI
                var quarter = 0.0
                while (quarter < b) {
                    if (quarter > a) on(quarter)
                    quarter += PI / 2
                }
            }
        }

        /** zrender's sector (`graphic/helper/roundSector.ts`): a slice of a ring with its corners rounded. */
        internal fun sector(cx: Double, cy: Double, inner: Double, outer: Double, start: Double, end: Double, reach: Reach? = null): Path {
            val path = Path()
            fun move(x: Double, y: Double) { path.moveTo(x.toFloat(), y.toFloat()); reach?.at(x, y) }
            fun line(x: Double, y: Double) { path.lineTo(x.toFloat(), y.toFloat()); reach?.at(x, y) }
            fun arc(x: Double, y: Double, r: Double, a0: Double, a1: Double, clockwise: Boolean) {
                reach?.arc(x, y, r, a0, a1, clockwise)
                val box = RectF((x - r).toFloat(), (y - r).toFloat(), (x + r).toFloat(), (y + r).toFloat())
                var sweep = a1 - a0
                if (abs(sweep) >= 2 * PI - 1e-9) {
                    // Android draws a whole turn as none.
                    val half = Math.toDegrees(if (clockwise) PI else -PI).toFloat()
                    path.arcTo(box, Math.toDegrees(a0).toFloat(), half, false)
                    path.arcTo(box, Math.toDegrees(a0).toFloat() + half, half, false)
                    return
                }
                while (clockwise && sweep < 0) sweep += 2 * PI
                while (!clockwise && sweep > 0) sweep -= 2 * PI
                path.arcTo(box, Math.toDegrees(a0).toFloat(), Math.toDegrees(sweep).toFloat(), false)
            }
            if (end - start > 2 * PI - E) {
                move(cx + outer * cos(start), cy + outer * sin(start))
                arc(cx, cy, outer, start, start + 2 * PI, true)
                path.close()
                if (inner > E) {
                    move(cx + inner * cos(start), cy + inner * sin(start))
                    arc(cx, cy, inner, start + 2 * PI, start, false)
                    path.close()
                }
                return path
            }
            val x0 = outer * cos(start); val y0 = outer * sin(start)
            val x1 = outer * cos(end); val y1 = outer * sin(end)
            val ix0 = inner * cos(start); val iy0 = inner * sin(start)
            val ix1 = inner * cos(end); val iy1 = inner * sin(end)
            if (end - start <= E) { move(cx + x0, cy + y0); line(cx + ix1, cy + iy1); path.close(); return path }
            val most = min((outer - inner) / 2, CORNER)
            var outerCorner = most
            var innerCorner = most
            if (end - start < PI) crossing(x0, y0, ix0, iy0, x1, y1, ix1, iy1)?.let { (ox, oy) ->
                val ax = x0 - ox; val ay = y0 - oy
                val bx = x1 - ox; val by = y1 - oy
                val a = 1 / sin(acos((ax * bx + ay * by) / (sqrt(ax * ax + ay * ay) * sqrt(bx * bx + by * by))) / 2)
                val b = sqrt(ox * ox + oy * oy)
                outerCorner = min(most, (outer - b) / (a + 1))
                innerCorner = min(most, (inner - b) / (a - 1))
            }
            if (outerCorner > E) {
                val c0 = Corner.of(ix0, iy0, x0, y0, outer, outerCorner)
                val c1 = Corner.of(x1, y1, ix1, iy1, outer, outerCorner)
                move(cx + c0.cx + c0.x0, cy + c0.cy + c0.y0)
                if (outerCorner < most) arc(cx + c0.cx, cy + c0.cy, outerCorner, atan2(c0.y0, c0.x0), atan2(c1.y0, c1.x0), true)
                else {
                    arc(cx + c0.cx, cy + c0.cy, outerCorner, atan2(c0.y0, c0.x0), atan2(c0.y1, c0.x1), true)
                    arc(cx, cy, outer, atan2(c0.cy + c0.y1, c0.cx + c0.x1), atan2(c1.cy + c1.y1, c1.cx + c1.x1), true)
                    arc(cx + c1.cx, cy + c1.cy, outerCorner, atan2(c1.y1, c1.x1), atan2(c1.y0, c1.x0), true)
                }
            } else {
                move(cx + x0, cy + y0)
                arc(cx, cy, outer, start, end, true)
            }
            if (inner > E && innerCorner > E) {
                val c0 = Corner.of(ix1, iy1, x1, y1, inner, -innerCorner)
                val c1 = Corner.of(x0, y0, ix0, iy0, inner, -innerCorner)
                line(cx + c0.cx + c0.x0, cy + c0.cy + c0.y0)
                if (innerCorner < most) arc(cx + c0.cx, cy + c0.cy, innerCorner, atan2(c0.y0, c0.x0), atan2(c1.y0, c1.x0), true)
                else {
                    arc(cx + c0.cx, cy + c0.cy, innerCorner, atan2(c0.y0, c0.x0), atan2(c0.y1, c0.x1), true)
                    arc(cx, cy, inner, atan2(c0.cy + c0.y1, c0.cx + c0.x1), atan2(c1.cy + c1.y1, c1.cx + c1.x1), false)
                    arc(cx + c1.cx, cy + c1.cy, innerCorner, atan2(c1.y1, c1.x1), atan2(c1.y0, c1.x0), true)
                }
            } else {
                line(cx + ix1, cy + iy1)
                if (inner > E) arc(cx, cy, inner, end, start, false)
            }
            path.close()
            return path
        }

        /** Where the lines through the first two and the last two points cross. */
        private fun crossing(x0: Double, y0: Double, x1: Double, y1: Double, x2: Double, y2: Double, x3: Double, y3: Double): Pair<Double, Double>? {
            val t = (y3 - y2) * (x1 - x0) - (x3 - x2) * (y1 - y0)
            if (t * t < E) return null
            val at = ((x3 - x2) * (y0 - y2) - (y3 - y2) * (x0 - x2)) / t
            return x0 + at * (x1 - x0) to y0 + at * (y1 - y0)
        }

        /** `computeCornerTangents`: a corner's circle, and where it meets the straight side and the ring from there. */
        private class Corner(val cx: Double, val cy: Double, val x0: Double, val y0: Double, val x1: Double, val y1: Double) {
            companion object {
                fun of(x0: Double, y0: Double, x1: Double, y1: Double, radius: Double, corner: Double): Corner {
                    val dx01 = x0 - x1
                    val dy01 = y0 - y1
                    val lo = corner / sqrt(dx01 * dx01 + dy01 * dy01)
                    val ox = lo * dy01
                    val oy = -lo * dx01
                    val x11 = x0 + ox; val y11 = y0 + oy
                    val x10 = x1 + ox; val y10 = y1 + oy
                    val dx = x10 - x11
                    val dy = y10 - y11
                    val d2 = dx * dx + dy * dy
                    val r = radius - corner
                    val s = x11 * y10 - x10 * y11
                    val d = (if (dy < 0) -1 else 1) * sqrt(max(0.0, r * r * d2 - s * s))
                    val a = (s * dy - dx * d) / d2 to (-s * dx - dy * d) / d2
                    val b = (s * dy + dx * d) / d2 to (-s * dx + dy * d) / d2
                    // The nearer to the side's middle of the two.
                    fun away(p: Pair<Double, Double>) = (p.first - (x11 + x10) / 2).let { it * it } + (p.second - (y11 + y10) / 2).let { it * it }
                    val (cx, cy) = if (away(a) > away(b)) b else a
                    return Corner(cx, cy, -ox, -oy, cx * (radius / r - 1), cy * (radius / r - 1))
                }
            }
        }
    }
}
