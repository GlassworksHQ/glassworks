/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.TargetApi
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderNode
import android.os.Build

/** What a chart draws, in CSS px, built when its data or width changes; [ChartView] only replays it. */
class ChartScene {
    /** What TalkBack reads of the chart, null for its texts. */
    var said: String? = null

    /** Its labels are drawn as they are on a canvas GeckoView stretches: within half a px of theirs, for a scene drawn often. */
    var straight = false

    /** A line, [dash]ed (on, off), or a shape's border with sharp corners ([miter]). */
    class Stroke(val path: Path, val color: Int, val width: Float, val clip: RectF?, val dash: FloatArray? = null, val miter: Boolean = false) {
        internal val effect = dash?.let { android.graphics.DashPathEffect(it, 0f) }
    }
    class Fill(val path: Path, val color: Int, val clip: RectF?, val gradient: android.graphics.Shader? = null)
    class Rect(val rect: RectF, val color: Int)

    /**
     * Straight lines of one color and [width], four numbers each ([android.graphics.Canvas.drawLines]): each is drawn on
     * its own, so where they overlap a see-through one gets darker. For thousands of them: as one path, the S1's
     * graphics driver took 0.3 s (#3954).
     */
    class Lines(val points: FloatArray, val color: Int, val width: Float) {
        internal fun draw(canvas: Canvas, paint: Paint) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = width
            paint.strokeCap = Paint.Cap.BUTT
            paint.color = color
            canvas.drawLines(points, paint)
        }
    }
    /**
     * A label. [rtl]: drawn in a right-to-left paragraph, as ECharts' canvas draws in a right-to-left page, so a unit's
     * neutral sign sits on the right: `°C` reads `C°` in Hebrew (#3222).
     */
    class Text(
        val text: String, val x: Float, val cy: Float, val align: Paint.Align, val color: Int, val bold: Boolean,
        val size: Float = 12f, val rtl: Boolean = false,
        /** Not 0: only a border this wide on the glyphs' edges (ECharts' `textBorderWidth`), for [halo]. */
        val border: Float = 0f,
    ) {
        /** What's drawn: [text], led by a right-to-left mark when [rtl], which sets the paragraph's direction. */
        val drawn: String = if (rtl) "\u200F$text" else text
    }

    /** Where its series are drawn, for a touch on it. */
    var plot: RectF? = null

    /** The time at the plot's left edge and how much of it the plot shows, ms ([timeAt], [xOf]). */
    var from = 0.0
    var span = 0.0

    /** Where a value is on a line chart's plot. */
    var yOf: ((Double) -> Double)? = null

    fun plotted(area: RectF, from: Double, span: Double) { plot = area; this.from = from; this.span = span }

    /** The time at [x] on the [plot] (its start on one with no width left beside its labels), and where [time] is on it. */
    fun timeAt(x: Float): Double = plot?.let { if (it.width() > 0f) from + (x - it.left) / it.width() * span else from } ?: Double.NaN
    fun xOf(time: Double): Float = plot?.let { (it.left + (time - from) / span * it.width()).toFloat() } ?: Float.NaN

    /** Over another scene ([ChartView.over]): the lines of these colors and the areas under them are drawn brighter there, as ECharts' touched ones are (`_changePolyState`). */
    var lit: Set<Int> = emptySet()

    /** The one bar of that scene that's touched: brighter, too. */
    var litBar: Rect? = null

    /** Lazily populated hit-test geometry for [under] so repeated multi-series scrub moves skip path outlining. */
    internal var hoverCache: Array<HoverEntry?>? = null

    /** [color] as a line of it is drawn under this ([lit]), whatever it's faded to. */
    fun lift(color: Int): Int = if (lit.none { it and 0xFFFFFF == color and 0xFFFFFF }) color else lifted(color)

    /** [scene]'s base items reordered for this overlay's [lit] lines, without [order]. */
    internal fun baseOver(scene: ChartScene): List<Any> =
        if (lit.isEmpty()) scene.order else scene.order.sortedBy { it is Stroke && it.dash == null && lift(it.color) != it.color }

    /** What [scene] draws, with this over it: the lines that are touched above its others, as ECharts has them (`Z2_EMPHASIS_LIFT`). */
    fun over(scene: ChartScene): List<Any> = baseOver(scene) + order

    /** `liftColor`: a tenth more of each part. */
    private fun lifted(color: Int): Int {
        fun more(shift: Int) = minOf(255, ((color shr shift and 0xFF) * 1.1).toInt()) shl shift
        return color and (0xFF shl 24) or more(16) or more(8) or more(0)
    }

    val strokes = ArrayList<Stroke>()
    val fills = ArrayList<Fill>()
    val rects = ArrayList<Rect>()
    val texts = ArrayList<Text>()
    /** Its lines, areas and bars when they're drawn apart ([ChartStretch]), not in [order]. */
    val series = ArrayList<Any>()
    /** Draw order: fills, rects and strokes interleaved as added. */
    val order = ArrayList<Any>()

    fun stroke(s: Stroke) { strokes += s; order += s }
    fun fill(f: Fill) { fills += f; order += f }
    fun lines(l: Lines) { order += l }
    fun rect(r: Rect) { rects += r; order += r }
    fun text(t: Text) { texts += t; order += t }

    /** [t]'s own words behind it in a border, over what it's on: drawn, but not one of the chart's texts. */
    fun halo(t: Text) { order += t }

    internal companion object {
        /** Draws an [item] of a scene that isn't a text; a touched line's color, its area's and a touched bar's are brighter under [over]. */
        fun paint(canvas: Canvas, item: Any, paint: Paint, over: ChartScene? = null) {
            when (item) {
                is Fill -> {
                    paint.style = Paint.Style.FILL
                    paint.color = over?.lift(item.color) ?: item.color
                    paint.shader = item.gradient
                    clipped(canvas, item.clip) { canvas.drawPath(item.path, paint) }
                    paint.shader = null
                }
                is Rect -> {
                    paint.style = Paint.Style.FILL
                    paint.color = if (over != null && over.litBar === item) over.lifted(item.color) else item.color
                    canvas.drawRect(item.rect, paint)
                }
                is Stroke -> {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = item.width
                    paint.strokeJoin = if (item.miter) Paint.Join.MITER else Paint.Join.BEVEL
                    paint.strokeCap = Paint.Cap.BUTT
                    paint.color = over?.lift(item.color) ?: item.color
                    paint.pathEffect = item.effect
                    clipped(canvas, item.clip) { canvas.drawPath(item.path, paint) }
                    paint.pathEffect = null
                }
                is Lines -> item.draw(canvas, paint)
            }
        }

        private inline fun clipped(canvas: Canvas, clip: RectF?, draw: () -> Unit) {
            if (clip == null) return draw()
            canvas.save()
            canvas.clipRect(clip)
            draw()
            canvas.restore()
        }
    }
}

/**
 * Caches a [ChartView]'s static base scene on an offscreen GPU compositing layer while an overlay ([ChartView.over])
 * moves across it, so scrubbing only blits one texture plus the crosshair line instead of re-rasterizing all series.
 */
@TargetApi(Build.VERSION_CODES.Q)
internal class ChartBaseCache {
    private val node = RenderNode("chart-base").apply { setUseCompositingLayer(true, null) }
    private var scene: ChartScene? = null
    private var litRgb: IntArray = EMPTY_INT
    private var litBar: ChartScene.Rect? = null
    private var frame: Map<ChartScene.Text, StretchedLabel>? = null
    private var w = 0
    private var h = 0
    private var left = Float.NaN
    private var sw = Float.NaN
    private var sh = Float.NaN
    private var kx = Float.NaN
    private var ky = Float.NaN

    fun draw(
        canvas: Canvas, s: ChartScene, active: ChartScene, labels: Map<ChartScene.Text, StretchedLabel>?,
        nodeW: Int, nodeH: Int, canvasLeft: Float, shownW: Float, shownH: Float, scaleX: Float, scaleY: Float,
        record: (Canvas) -> Unit,
    ) {
        val same = scene === s && sameLitRgb(litRgb, active.lit) && litBar === active.litBar && frame === labels &&
            w == nodeW && h == nodeH && left == canvasLeft && sw == shownW && sh == shownH && kx == scaleX && ky == scaleY
        if (!same || !node.hasDisplayList()) {
            node.setPosition(0, 0, nodeW, nodeH)
            val c = node.beginRecording()
            try {
                if (canvasLeft != 0f) c.translate(canvasLeft, 0f)
                c.clipRect(0f, 0f, shownW, shownH)
                c.scale(scaleX, scaleY)
                record(c)
            } finally {
                node.endRecording()
            }
            scene = s; litRgb = normalizedRgb(active.lit); litBar = active.litBar; frame = labels
            w = nodeW; h = nodeH; left = canvasLeft; sw = shownW; sh = shownH; kx = scaleX; ky = scaleY
        }
        canvas.drawRenderNode(node)
    }

    fun release() {
        node.setUseCompositingLayer(false, null)
        node.discardDisplayList()
        scene = null; litRgb = EMPTY_INT; frame = null; litBar = null
    }

    private companion object {
        val EMPTY_INT = IntArray(0)

        fun normalizedRgb(lit: Set<Int>): IntArray =
            if (lit.isEmpty()) EMPTY_INT else lit.mapTo(HashSet()) { it and 0xFFFFFF }.toIntArray()

        fun sameLitRgb(cached: IntArray, lit: Set<Int>): Boolean =
            lit.all { c -> (c and 0xFFFFFF) in cached } && cached.all { rgb -> lit.any { (it and 0xFFFFFF) == rgb } }
    }
}
