/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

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
        val drawn: String get() = if (rtl) "\u200F$text" else text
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

    /** [color] as a line of it is drawn under this ([lit]), whatever it's faded to. */
    fun lift(color: Int): Int = if (lit.none { it and 0xFFFFFF == color and 0xFFFFFF }) color else lifted(color)

    /** What [scene] draws, with this over it: the lines that are touched above its others, as ECharts has them (`Z2_EMPHASIS_LIFT`). */
    fun over(scene: ChartScene): List<Any> =
        (if (lit.isEmpty()) scene.order else scene.order.sortedBy { it is Stroke && it.dash == null && lift(it.color) != it.color }) + order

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
