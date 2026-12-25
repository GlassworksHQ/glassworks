/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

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

    fun scene(ctx: VitroCardContext): ChartScene {
        val s = ChartScene()
        val colors = boxes.associate { (n, _) -> n.id to n.color.of(ctx.theme) }
        for ((b, path) in bands) {
            val r = RectF().also { path.computeBounds(it, true) }
            val from = EnergyChart.see(colors.getValue(b.from.id), FAINT)
            val to = EnergyChart.see(colors.getValue(b.to.id), FAINT)
            val shade = if (vertical) LinearGradient(0f, r.top, 0f, r.bottom, from, to, Shader.TileMode.CLAMP) else LinearGradient(r.left, 0f, r.right, 0f, from, to, Shader.TileMode.CLAMP)
            // The paint's own alpha counts too: opaque.
            s.fill(ChartScene.Fill(path, -0x1000000, null, shade))
        }
        for ((n, r) in boxes) s.rect(ChartScene.Rect(r, colors.getValue(n.id)))
        for ((n, r) in boxes) name(s, ctx, n, r)
        // The names alone don't say how much each is.
        s.said = boxes.joinToString(", ") { (n, _) -> (n.label + " " + written(n.value)).trim() }.ifEmpty { null }
        return s
    }

    private fun name(s: ChartScene, ctx: VitroCardContext, n: SankeyNode, r: RectF) {
        val text = n.label + if (values) "\n\u200E" + written(n.value).trim() else ""
        val au = GeckoTextCut.appUnitsPerDevPx(ctx.dp)
        val size: Float
        val lines: List<String>
        if (vertical) {
            // As small as its longest word needs to fit in the node's width and its share of the gaps.
            val word = text.filterNot { it.code == 0x200E || it.code == 0x200F || it.code in 0x202A..0x202E || it.code in 0x2066..0x2069 }.split(' ', '\n').filter { it.isNotEmpty() }
                .maxOfOrNull { ChartView.measure(it, SIZE) }?.takeIf { it > 0 } ?: 1f
            val room = r.width() + 6
            size = min(SIZE, max(room - MARGIN, 1f) / word * SIZE)
            if (size <= 1) return
            lines = ZrText.wrap(text, room.toDouble()) { ZrText.charWidth(it, size, au) }
        } else {
            size = ZrText.fit(text, SIZE, beside, r.height() + 8, au)
            if (size <= 0) return
            lines = ZrText.wrap(text, beside.toDouble()) { ZrText.charWidth(it, size, au) }
        }
        val x = if (vertical) r.centerX() else r.right + DISTANCE
        val top = if (vertical) r.bottom + DISTANCE - 2 else r.centerY() - lines.size * size / 2
        val align = if (vertical) Paint.Align.CENTER else Paint.Align.LEFT
        for ((i, line) in lines.withIndex()) {
            val cy = top + (i + 0.5f) * size
            val rtl = pageRtl()
            s.halo(ChartScene.Text(line, x, cy, align, ctx.theme.cardBackgroundColor, false, size, rtl = rtl, border = 2f))
            s.text(ChartScene.Text(line, x, cy, align, ctx.theme.primaryTextColor, false, size, rtl = rtl))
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
