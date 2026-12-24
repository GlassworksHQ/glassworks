/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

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
        internal fun draw(canvas: android.graphics.Canvas, paint: Paint) {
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

    val strokes = ArrayList<Stroke>()
    val fills = ArrayList<Fill>()
    val rects = ArrayList<Rect>()
    val texts = ArrayList<Text>()
    /** Draw order: fills, rects and strokes interleaved as added. */
    val order = ArrayList<Any>()

    fun stroke(s: Stroke) { strokes += s; order += s }
    fun fill(f: Fill) { fills += f; order += f }
    fun lines(l: Lines) { order += l }
    fun rect(r: Rect) { rects += r; order += r }
    fun text(t: Text) { texts += t; order += t }

    /** [t]'s own words behind it in a border, over what it's on: drawn, but not one of the chart's texts. */
    fun halo(t: Text) { order += t }
}
