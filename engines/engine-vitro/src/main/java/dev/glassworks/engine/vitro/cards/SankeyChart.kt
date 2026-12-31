/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * SankeyLines adapts ZrText's ports of zrender 6.1.0 parseText.ts (Copyright 2017 Baidu Inc.,
 * LICENSES/BSD-3-Clause.txt) and Home Assistant's fit-label-font-size.ts (Copyright Home Assistant
 * contributors, LICENSES/Apache-2.0.txt) to reuse line offsets across zoom levels.
 */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Region
import android.graphics.Shader
import dev.glassworks.engine.vitro.energy.Sankey
import dev.glassworks.engine.vitro.energy.SankeyLayout
import dev.glassworks.engine.vitro.energy.SankeyLink
import dev.glassworks.engine.vitro.energy.SankeyNode
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * HA's flow diagram (ha-sankey-chart.ts, frontend 20261125.5) in a box [widthCss] by [heightCss]: its [SankeyLayout], from
 * the left or the top ([vertical]), each link fading from one node's color to the other's, and the names under or beside
 * the nodes, as large as they fit.
 */
internal class SankeyChart(
    private val sankey: Sankey, private val vertical: Boolean, private val written: (Double) -> String,
    /** Whether each name has its value under it. */
    private val values: Boolean, private val widthCss: Float, private val heightCss: Float,
    /** Unrounded container width (`ResizeObserver.contentRect.width`) that HA's `ha-sankey-chart` uses for label room `d`. */
    private val labelWidthCss: Float = widthCss,
    private val modern: Boolean = true,
) {
    /** What a tap is on: a node, or a link and the nodes it joins. */
    class Hit(val node: SankeyNode?, val link: SankeyLink?, val from: SankeyNode?, val to: SankeyNode?)

    private val sections = sankey.nodes.filter { it.value > 0 }.distinctBy { it.index }.size

    /** The room a name has beside its node, before the next section (`ha-sankey-chart.ts`: `contentRect.width / sections - 30 - 5`). */
    private val beside = labelWidthCss / max(1, sections) - 30f - DISTANCE

    // HA's layout spreads the nodes over the whole canvas, and only moves them by its margins at the start.
    private val inX = if (vertical) EDGE else 0f
    private val inY = if (vertical) 0f else EDGE
    private val layout = SankeyLayout(sankey, vertical, widthCss.toDouble(), heightCss.toDouble())

    private fun rect(b: SankeyLayout.Box): RectF {
        val at = b.at.toFloat()
        val along = b.along.toFloat()
        val deep = SankeyLayout.DEEP.toFloat()
        return if (vertical) RectF(at, along, at + b.size.toFloat(), along + deep).apply { offset(inX, inY) }
            else RectF(along, at, along + deep, at + b.size.toFloat()).apply { offset(inX, inY) }
    }

    /** `sankey-path.ts`: one edge of the link along its points, and the other back, [SankeyLayout.Band.size] from it. */
    private fun path(b: SankeyLayout.Band): Path = Path().apply {
        fun x(at: Double, along: Double) = (inX + if (vertical) at else along).toFloat()
        fun y(at: Double, along: Double) = (inY + if (vertical) along else at).toFloat()
        fun side(points: List<SankeyLayout.Point>, by: Double, bends: List<Boolean>) {
            for (i in 1 until points.size) {
                val p = points[i - 1]
                val q = points[i]
                val half = (p.along + q.along) / 2
                if (bends[i]) cubicTo(x(p.at + by, half), y(p.at + by, half), x(q.at + by, half), y(q.at + by, half), x(q.at + by, q.along), y(q.at + by, q.along))
                else lineTo(x(q.at + by, q.along), y(q.at + by, q.along))
            }
        }
        val there = b.points
        moveTo(x(there[0].at, there[0].along), y(there[0].at, there[0].along))
        side(there, 0.0, there.map { it.bend })
        lineTo(x(there.last().at + b.size, there.last().along), y(there.last().at + b.size, there.last().along))
        // A point's bend is of the stretch that leads to it, whichever way it's gone.
        side(there.asReversed(), b.size, listOf(false) + there.drop(1).map { it.bend }.asReversed())
        close()
    }

    private val boxes = layout.boxes.map { it.node to rect(it) }
    private val bands = layout.bands.map { it to path(it) }
    internal val nodeColors: List<dev.glassworks.engine.vitro.energy.EnergyColor> get() = boxes.map { it.first.color }

    fun scene(ctx: VitroCardContext, colorOf: (dev.glassworks.engine.vitro.energy.EnergyColor) -> Int = { it.of(ctx.theme) }): ChartScene {
        val s = ChartScene()
        val colors = boxes.associate { (n, _) -> n.id to colorOf(n.color) }
        for ((b, path) in bands) {
            val r = RectF().also { path.computeBounds(it, true) }
            val from = EnergyChart.see(colors.getValue(b.from.id), FAINT)
            val to = EnergyChart.see(colors.getValue(b.to.id), FAINT)
            val shade = if (vertical) LinearGradient(0f, r.top, 0f, r.bottom, from, to, Shader.TileMode.CLAMP) else LinearGradient(r.left, 0f, r.right, 0f, from, to, Shader.TileMode.CLAMP)
            // The paint's own alpha counts too: opaque.
            s.fill(ChartScene.Fill(path, -0x1000000, null, shade))
        }
        for ((n, r) in boxes) s.rect(ChartScene.Rect(r, colors.getValue(n.id)))
        density = ctx.dp
        ink = ctx.primaryInk
        paper = ctx.chartTextBorder(ctx.theme.cardBackgroundColor)
        labels = Array(boxes.size) { i ->
            val (node, rect) = boxes[i]
            val text = node.label + if (values) "\n\u200E" + written(node.value).trim() else ""
            Name(text, rect).also { it.addTo(s) }
        }
        // The names alone don't say how much each is.
        s.said = boxes.joinToString(", ") { (n, _) -> (n.label + " " + written(n.value)).trim() }.ifEmpty { null }
        return s
    }

    /** ECharts centers a double-click on the series layout rectangle, independent of the click. */
    fun doubleTap(zoom: SankeyZoom) {
        val right = if (vertical) EDGE else beside + DISTANCE
        val bottom = if (!vertical) EDGE else if (values) 46f else 25f
        // October's double-click sets the scale without sending chart-sankeyroam.
        zoom.zoom(2f, (widthCss + inX - right) / 2, (heightCss + inY - bottom) / 2, notifyLabels = modern)
    }

    private var density = 1f
    private var ink = 0
    private var paper = 0
    private lateinit var labels: Array<Name>
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lettering = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        cssTypeface = VitroFonts.system(400)
        textAlign = if (vertical) Paint.Align.CENTER else Paint.Align.LEFT
        strokeWidth = 2f
    }

    fun drawZoomed(canvas: Canvas, scene: ChartScene, zoom: SankeyZoom) {
        canvas.save()
        canvas.translate(zoom.x, zoom.y)
        canvas.scale(zoom.scale, zoom.scale)
        for (i in scene.fills.indices) ChartScene.paint(canvas, scene.fills[i], paint)
        for (i in scene.rects.indices) ChartScene.paint(canvas, scene.rects[i], paint)
        canvas.restore()
        for (label in labels) label.draw(canvas, zoom)
    }

    /** Keep the text and line offsets with the node. Only a change of scale can rewrap it. */
    private inner class Name(val text: String, val rect: RectF) {
        private val au = GeckoTextCut.appUnitsPerDevPx(density)
        private val rtl = pageRtl()
        private val word = if (!vertical) 0f else text.filterNot {
            it.code == 0x200E || it.code == 0x200F || it.code in 0x202A..0x202E || it.code in 0x2066..0x2069
        }.split(' ', '\n').filter { it.isNotEmpty() }.maxOfOrNull { ChartView.measure(it, SIZE) }?.takeIf { it > 0 } ?: 1f
        private val lines = SankeyLines(text, au)
        private var scale = 0f
        private var gapScale = 0f
        private var size = 0f

        private fun layout(z: Float, gap: Float) {
            if (z == scale && gapScale == gap) return
            gapScale = gap
            scale = z
            // 20260930.5 scales the already zoomed rectangle again. Later tags scale only the gap.
            val box = if (modern) z else z * gap
            val room = if (!vertical) beside else rect.width() * box + 6 * gap
            val height = rect.height() * box + 8 * gap
            size = if (vertical) min(SIZE, max(room - MARGIN, 1f) / word * SIZE) else lines.fit(room, height, modern)
            lines.wrap(room.toDouble(), size)
        }

        private fun x(z: Float) = if (vertical) rect.centerX() * z else rect.right * z + DISTANCE
        private fun top(z: Float) = if (vertical) rect.bottom * z + DISTANCE - 2 else rect.centerY() * z - lines.count * size / 2

        fun addTo(scene: ChartScene) {
            layout(1f, 1f)
            if (size <= (if (vertical) 1f else 0f)) return
            for (i in 0 until lines.count) {
                val line = text.substring(lines.start(i), lines.end(i))
                val cy = top(1f) + (i + 0.5f) * size
                scene.halo(ChartScene.Text(line, x(1f), cy, lettering.textAlign, paper, false, size, rtl = rtl, border = 2f))
                scene.text(ChartScene.Text(line, x(1f), cy, lettering.textAlign, ink, false, size, rtl = rtl))
            }
        }

        private val chars = CharArray(text.length + 1)

        fun draw(canvas: Canvas, zoom: SankeyZoom) {
            layout(zoom.scale, zoom.labelScale)
            if (size <= (if (vertical) 1f else 0f)) return
            val left = x(scale) + zoom.x
            val top = top(scale) + zoom.y
            lettering.textSize = size
            for (i in 0 until lines.count) {
                val y = ChartView.baselineY(top + (i + 0.5f) * size, size, density)
                val start = lines.start(i)
                val end = lines.end(i)
                val offset = if (rtl) 1 else 0
                if (rtl) chars[0] = '\u200F'
                text.toCharArray(chars, offset, start, end)
                lettering.style = Paint.Style.STROKE
                lettering.color = paper
                canvas.drawText(chars, 0, end - start + offset, left, y, lettering)
                lettering.style = Paint.Style.FILL
                lettering.color = ink
                canvas.drawText(chars, 0, end - start + offset, left, y, lettering)
            }
        }
    }

    /** The home, or without one the largest node, for a tap that's nowhere, and its box. */
    fun main(): Pair<Hit, RectF>? = (boxes.firstOrNull { it.first.id == "home" } ?: boxes.maxByOrNull { it.first.value })?.let { Hit(it.first, null, null, null) to it.second }

    fun at(x: Float, y: Float): Hit? {
        boxes.lastOrNull { it.second.contains(x, y) }?.let { return Hit(it.first, null, null, null) }
        val all = Region(0, 0, floor(widthCss).toInt() + 1, floor(heightCss).toInt() + 1)
        return bands.lastOrNull { (_, path) -> Region().apply { setPath(path, all) }.contains(x.toInt(), y.toInt()) }?.first?.let { Hit(null, it.link, it.from, it.to) }
    }

    private companion object {
        const val EDGE = 5f
        const val SIZE = 12f

        /** From a node to its name. */
        const val DISTANCE = 5f

        /** `minMargin`. */
        const val MARGIN = 5f

        /** `lineStyle.opacity`: 0.4. */
        const val FAINT = 0x66
    }
}

/**
 * [ZrText.wrap] and [ZrText.fit] for a continuously changing box. Save ranges into the original
 * string so a pinch doesn't build strings, lists or lambdas for each font size it tries.
 */
internal class SankeyLines(private val text: String, private val au: Int) {
    private val starts = IntArray(text.length + 1)
    private val ends = IntArray(text.length + 1)
    private val plain = text.count { it == '\n' } + 1
    private val whole = plain * 12.0 + 2
    private var indent = false
    // fit-label-font-size.ts tests each word at 12 px against the scaled wrap width.
    private val longestWord = run {
        var widest = 0.0
        var width = 0.0
        for (ch in text) {
            width = if (ZrText.breaks(ch)) 0.0 else width + ZrText.charWidth(ch, 12f, au)
            widest = maxOf(widest, width)
        }
        widest
    }
    var count = 0
        private set
    fun start(i: Int) = starts[i]
    fun end(i: Int) = ends[i]

    private fun line(first: Int, end: Int) {
        if (first > 0 && first < text.length && text[first - 1] != '\n' && text[first] == ' ') indent = true
        starts[count] = first
        ends[count++] = end
    }

    fun wrap(room: Double, size: Float) {
        count = 0
        indent = false
        var first = 0
        var word = 0
        var used = 0.0
        var wordWidth = 0.0
        for (i in text.indices) {
            val ch = text[i]
            if (ch == '\n') {
                line(first, i)
                first = i + 1
                word = first
                used = 0.0
                wordWidth = 0.0
                continue
            }
            val width = ZrText.charWidth(ch, size, au)
            val letter = !ZrText.breaks(ch)
            if (used + width > room) {
                if (used == 0.0) {
                    if (letter) {
                        line(first, i)
                        first = i
                        word = i
                        wordWidth = width
                    } else {
                        line(first, i + 1)
                        first = i + 1
                        word = first
                        wordWidth = 0.0
                    }
                    continue
                }
                if (letter && word == first) {
                    word = i
                    wordWidth = 0.0
                }
                val cut = if (letter) word else i
                line(first, cut)
                first = cut
                used = if (letter) wordWidth else 0.0
            }
            used += width
            if (letter) wordWidth += width else {
                word = i + 1
                wordWidth = 0.0
            }
        }
        if (first < text.length) line(first, text.length)
    }

    fun fit(width: Float, height: Float, modern: Boolean): Float {
        val most = height / whole * 12
        var high = minOf(12.0, most)
        if (!modern) return high.toFloat()
        val room = maxOf(width - 1.0, 1.0) * 12
        var low = 0.0
        for (i in 0..10) {
            val size = if (i == 0) high else (low + high) / 2
            wrap(room / size, 12f)
            if (longestWord <= room / size && size <= most * (whole / (whole + (count - plain) * 12))) {
                low = size
                if (i == 0) break
            } else high = size
        }
        for (i in 0..2) {
            val at = room / low
            wrap(at, 12f)
            if (!indent) break
            low = room / (at + ZrText.charWidth(' ', 12f, au))
        }
        return low.toFloat()
    }
}
