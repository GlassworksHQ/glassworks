/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * mini-graph-card 0.13.0's SVG (`src/main.js:546-563`) on a canvas: a viewBox 500 wide and `height` tall, scaled to the
 * view's width as the card's `<svg width='100%' viewBox=…>` is, its height following. Per entity, in the card's order:
 * every fill, then every line, then every entity's points. A fill is the entity's color (or its threshold gradient)
 * through the fill path at 15% (`style.js:398-401`), or with `fill: fade` at 40% fading to 6% down the graph
 * (`main.js:407-410`, `style.js:402-405`); a line is the color through a `line_width` stroke (butt ends and mitred
 * joins when filled, `style.js:41-44`, else round); a point is a `line_width` circle in the page's background with a
 * half-width ring of the color (`main.js:450-481`, `style.js:276-280`). The paths are scaled when the data or the size
 * changes, never while drawing.
 */
internal class MiniGraphChart(
    context: Context,
    /** `--primary-background-color`, the points' fill (`style.js:278`). */
    private val pointFill: Int,
) : View(context) {
    /** One entity's drawing, in viewBox units. Null parts aren't drawn. */
    class Series(
        val line: MiniGraphGraph.Path?,
        val fill: MiniGraphGraph.Path?,
        val points: MiniGraphGraph.Coords?,
        /** Its color, `computeColor(state, i)`, when it has no [gradient]. */
        val color: Int,
        /** Its `color_thresholds` gradient (`computeGradient`), offsets in percent of the SVG's height. */
        val gradient: List<MiniGraphColors.GradientStop>?,
        /** With a [gradient], each point's own color (`renderSvgPoint`, `main.js:451`). */
        val pointColors: IntArray?,
        /** `show.graph: bar`: its bars in place of the rest, each in its value's own of [barColors] (`renderSvgBars`). */
        val bars: MiniGraphGraph.Bars? = null,
        val barColors: IntArray? = null,
    )

    private var series: List<Series> = emptyList()
    private var svgHeight = 100.0
    private var lineWidth = 5.0
    private var filled = true
    private var fade = false

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pointFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pointRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    // Built per data or size change: each series' scaled paths and shaders, and the points' centres.
    private val fillPaths = ArrayList<Path?>()
    private val linePaths = ArrayList<Path?>()
    private val fillShaders = ArrayList<Shader?>()
    private val lineShaders = ArrayList<Shader?>()
    private val pointXs = ArrayList<FloatArray?>()
    private val pointYs = ArrayList<FloatArray?>()
    private var builtW = -1
    private var builtH = -1

    fun setGraph(series: List<Series>, svgHeight: Double, lineWidth: Double, filled: Boolean, fade: Boolean) {
        this.series = series
        this.svgHeight = svgHeight
        this.lineWidth = lineWidth
        this.filled = filled
        this.fade = fade
        builtW = -1
        requestLayout()
        invalidate()
    }

    /** The SVG's height for a width: `width * height / 500`, its viewBox's aspect ratio. */
    fun heightFor(widthPx: Int): Int = Math.round(exactHeightFor(widthPx.toFloat()))

    /** [heightFor] an exact width, before rounding. */
    fun exactHeightFor(widthPx: Float): Float = (widthPx * svgHeight / MiniGraphGraph.SVG_WIDTH).toFloat()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, heightFor(w))
    }

    /** The graph swallows taps, as the card's SVG stops their propagation (`main.js:550`). */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = true

    private fun rebuild() {
        builtW = width
        builtH = height
        val s = width / MiniGraphGraph.SVG_WIDTH
        fillPaths.clear(); linePaths.clear(); fillShaders.clear(); lineShaders.clear(); pointXs.clear(); pointYs.clear()
        // The gradients run down the whole SVG: `<rect height='100%'>` with `gradientTransform='rotate(90)'`.
        val bottom = (svgHeight * s).toFloat()
        // In a view a px taller than the graph the fills' bottom edge goes on to the view's; the curve stays on its line.
        val floor = if (height > bottom && height - bottom < 2f) height.toFloat() else bottom
        for (se in series) {
            fillPaths += se.fill?.let { scaled(it, s, floor) }
            linePaths += se.line?.let { scaled(it, s) }
            val colorShader = se.gradient?.let { thresholdShader(it, bottom) }
            fillShaders += se.fill?.let {
                val fillAlpha = if (fade) FADE_OPACITY else FILL_OPACITY
                if (!fade) {
                    colorShader
                } else {
                    // The fade mask: white from opacity 1 at the top to .15 at the bottom (main.js:407-410).
                    val maskTop = alpha(0xFFFFFFFF.toInt(), fillAlpha)
                    val maskBottom = alpha(0xFFFFFFFF.toInt(), fillAlpha * FADE_BOTTOM)
                    if (colorShader == null) {
                        LinearGradient(0f, 0f, 0f, bottom, alpha(se.color, fillAlpha), alpha(se.color, fillAlpha * FADE_BOTTOM), Shader.TileMode.CLAMP)
                    } else {
                        ComposeShader(colorShader, LinearGradient(0f, 0f, 0f, bottom, maskTop, maskBottom, Shader.TileMode.CLAMP), PorterDuff.Mode.DST_IN)
                    }
                }
            }
            lineShaders += colorShader?.let { thresholdShader(se.gradient!!, bottom) }
            val pts = se.points
            pointXs += pts?.let { p -> FloatArray(p.size) { (p.x[it] * s).toFloat() } }
            pointYs += pts?.let { p -> FloatArray(p.size) { (p.y[it] * s).toFloat() } }
        }
        val lw = (lineWidth * s).toFloat()
        linePaint.strokeWidth = lw
        linePaint.strokeCap = if (filled) Paint.Cap.BUTT else Paint.Cap.ROUND
        linePaint.strokeJoin = if (filled) Paint.Join.MITER else Paint.Join.ROUND
        linePaint.strokeMiter = 4f
        pointRingPaint.strokeWidth = lw / 2
        pointFillPaint.color = pointFill
    }

    /**
     * The threshold gradient over the SVG's height. SVG clamps each offset into 0–100% and never lets one fall below
     * the one before; a stop past either end still colors that end.
     */
    private fun thresholdShader(stops: List<MiniGraphColors.GradientStop>, bottom: Float): Shader {
        if (stops.size == 1) return LinearGradient(0f, 0f, 0f, bottom, stops[0].color, stops[0].color, Shader.TileMode.CLAMP)
        val colors = IntArray(stops.size) { stops[it].color }
        val positions = FloatArray(stops.size)
        var prev = 0f
        for (i in stops.indices) {
            val o = (stops[i].offset / 100).toFloat().coerceIn(0f, 1f).coerceAtLeast(prev)
            positions[i] = o
            prev = o
        }
        return LinearGradient(0f, 0f, 0f, bottom, colors, positions, Shader.TileMode.CLAMP)
    }

    /** [p] at [s] device px an SVG unit, a fill's closing edge at [floor]: a point of the curve that low stays on its line. */
    private fun scaled(p: MiniGraphGraph.Path, s: Double, floor: Float = (svgHeight * s).toFloat()): Path {
        val out = Path()
        var a = 0
        fun y(i: Int) = if (i >= p.closesAt) floor else (p.args[i] * s).toFloat()
        for (op in p.ops) {
            when (op) {
                MiniGraphGraph.MOVE -> { out.moveTo((p.args[a] * s).toFloat(), y(a + 1)); a += 2 }
                MiniGraphGraph.LINE -> { out.lineTo((p.args[a] * s).toFloat(), y(a + 1)); a += 2 }
                MiniGraphGraph.QUAD -> {
                    out.quadTo((p.args[a] * s).toFloat(), y(a + 1), (p.args[a + 2] * s).toFloat(), y(a + 3))
                    a += 4
                }
                MiniGraphGraph.CLOSE -> out.close()
            }
        }
        return out
    }

    override fun onDraw(canvas: Canvas) {
        if (series.isEmpty() || width <= 0 || height <= 0) return
        if (builtW != width || builtH != height) rebuild()
        for (i in series.indices) {
            val path = fillPaths[i] ?: continue
            val shader = fillShaders[i]
            fillPaint.shader = shader
            if (shader == null) fillPaint.color = alpha(series[i].color, FILL_OPACITY)
            else fillPaint.color = if (fade) 0xFF000000.toInt() else alpha(0xFF000000.toInt(), FILL_OPACITY)
            canvas.drawPath(path, fillPaint)
        }
        for (s in series) drawBars(canvas, s.bars ?: continue, s.barColors ?: continue)
        // `stroke-width: 0` and `r: 0` draw nothing in the card's SVG, where Android strokes a width of 0 as a one-pixel
        // hairline: with `line_width: 0` there is no line and no point (main.js:439, 459).
        if (lineWidth <= 0.0) return
        for (i in series.indices) {
            val path = linePaths[i] ?: continue
            val shader = lineShaders[i]
            linePaint.shader = shader
            linePaint.color = if (shader == null) series[i].color else 0xFF000000.toInt()
            canvas.drawPath(path, linePaint)
        }
        val r = (lineWidth * width / MiniGraphGraph.SVG_WIDTH).toFloat()
        for (i in series.indices) {
            val xs = pointXs[i] ?: continue
            val ys = pointYs[i] ?: continue
            val colors = series[i].pointColors
            for (k in xs.indices) {
                pointRingPaint.color = if (colors != null && k < colors.size) colors[k] else series[i].color
                canvas.drawCircle(xs[k], ys[k], r, pointFillPaint)
                canvas.drawCircle(xs[k], ys[k], r, pointRingPaint)
            }
        }
    }

    /** `<rect>`s where the browser puts them, their edges between two px too; one with no width or height draws nothing. */
    private fun drawBars(canvas: Canvas, bars: MiniGraphGraph.Bars, colors: IntArray) {
        if (bars.width <= 0) return
        val s = width / MiniGraphGraph.SVG_WIDTH
        val thin = bars.width * s < THIN_BAR
        fun start(px: Double) = px.toFloat().let { if (thin) startOf(it) else it }
        fun end(px: Double) = px.toFloat().let { if (thin) endOf(it) else it }
        for (i in 0 until bars.size) {
            if (!(bars.height[i] > 0)) continue
            val left = start(bars.x[i] * s)
            val right = end((bars.x[i] + bars.width) * s)
            val top = start(bars.y[i] * s)
            val bottom = end((bars.y[i] + bars.height[i]) * s)
            if (left >= right || top >= bottom) continue
            barPaint.color = colors[i]
            canvas.drawRect(left, top, right, bottom, barPaint)
        }
    }

    private companion object {
        /** `@keyframes reveal` ends at .15, `reveal-2` (the fade) at .4 (`style.js:398-405`). */
        const val FILL_OPACITY = 0.15f
        const val FADE_OPACITY = 0.4f

        /** The fade mask's bottom stop: `stop-opacity='.15'` (`main.js:409`). */
        const val FADE_BOTTOM = 0.15f

        /**
         * Bars under 2 device px wide (96 of them in a 150 px card) are filled as WebRender fills a rect: the px whose
         * middle is in it, each as far as it's covered, and none covered less than half. Their gaps, half a px wide, stay
         * dark then, where blending both edges runs the bars together. GeckoView draws a chart's rects either that way or
         * blended (its WebRenderCommandBuilder picks by the items around each); the wider bars of the device run are blended.
         * The 2 px limit is measured from the device run's pictures; it isn't in GeckoView's source.
         */
        const val THIN_BAR = 2.0

        /** Where a thin bar's left or top edge at [px] starts to show. */
        fun startOf(px: Float): Float = max(px, ceil(px - 0.5f))

        /** The same for its right or bottom edge. */
        fun endOf(px: Float): Float = min(px, floor(px - 0.5f) + 1f)

        fun alpha(color: Int, a: Float): Int = (Math.round(((color ushr 24) and 0xFF) * a) shl 24) or (color and 0xFFFFFF)
    }
}
