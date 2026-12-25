/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * How a chart is drawn while fingers move it (#4221, a trial): its lines apart from the rest ([ChartScene.series]), those of
 * the window [drawn], or none of them, on the value axis the last ones were drawn on.
 */
class ChartPan(val drawn: ChartZoom?, var axis: Triple<ECharts.ValueScale, List<String>, Float>? = null)

/**
 * A chart's lines in a layer of their own over it, which each frame of a pinch only moves and stretches: the render thread
 * then places a picture instead of painting the lines. They're drawn anew once they'd be stretched too far, or an end of them
 * would show. The layer is there only while it's shown.
 */
internal class ChartStretch(private val ctx: VitroCardContext) : ViewGroup(ctx.context) {
    private var scene: ChartScene? = null
    private var at = ChartZoom.WHOLE
    private var drawn = ChartZoom.WHOLE
    private var x0 = 0f
    private var sx = 1f
    private var sy = 1f

    /** The axis the lines were drawn on. */
    var axis: Triple<ECharts.ValueScale, List<String>, Float>? = null
        private set

    private val lines = object : View(ctx.context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val s = scene ?: return
            canvas.scale(ctx.dp * sx, ctx.dp * sy)
            canvas.translate(-x0, 0f)
            for (item in s.series) when (item) {
                is ChartScene.Fill -> {
                    paint.style = Paint.Style.FILL
                    paint.color = item.color
                    canvas.save()
                    item.clip?.let(canvas::clipRect)
                    canvas.drawPath(item.path, paint)
                    canvas.restore()
                }
                is ChartScene.Stroke -> {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = item.width
                    paint.strokeJoin = Paint.Join.BEVEL
                    paint.color = item.color
                    canvas.save()
                    item.clip?.let(canvas::clipRect)
                    canvas.drawPath(item.path, paint)
                    canvas.restore()
                }
            }
        }
    }

    init {
        lines.pivotX = 0f
        lines.pivotY = 0f
        addView(lines)
        visibility = INVISIBLE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    val shows: Boolean get() = visibility == VISIBLE

    /** Whether the lines drawn last do for [zoom] too. */
    fun does(zoom: ChartZoom): Boolean {
        val k = (at.end - at.start) / (zoom.end - zoom.start)
        return shows && k in 1 / MOST..MOST && zoom.start >= drawn.start - SLACK && zoom.end <= drawn.end + SLACK
    }

    /** The window to draw for [zoom]: a little more than it when it gets narrower, half of it more at both ends when it widens. */
    fun around(zoom: ChartZoom): ChartZoom {
        val span = zoom.end - zoom.start
        val more = span * if (span < at.end - at.start) 0.12 else PAD.toDouble()
        return ChartZoom(max(0.0, zoom.start - more), min(100.0, zoom.end + more))
    }

    /** Shows the lines of [scene], drawn for [zoom] with those of [drawn], in a chart stretched by [sx] and [sy]. */
    fun take(scene: ChartScene, zoom: ChartZoom, drawn: ChartZoom, axis: Triple<ECharts.ValueScale, List<String>, Float>?, sx: Float, sy: Float) {
        val plot = scene.plot ?: return
        this.scene = scene
        this.axis = axis
        this.sx = sx
        this.sy = sy
        at = zoom
        this.drawn = drawn
        x0 = plot.left - PAD * plot.width()
        lines.layout(0, 0, ceil(plot.width() * (1 + 2 * PAD) * ctx.dp * sx).toInt(), height)
        if (!shows) {
            lines.setLayerType(LAYER_TYPE_HARDWARE, null)
            visibility = VISIBLE
        }
        lines.invalidate()
        place(scene, zoom)
    }

    /** Moves and stretches them to where [zoom] has them on the plot of [now]. */
    fun place(now: ChartScene, zoom: ChartZoom) {
        val was = scene?.plot ?: return
        val plot = now.plot ?: return
        val span = zoom.end - zoom.start
        val first = at.start - PAD * (at.end - at.start)
        val px = ctx.dp * sx
        lines.scaleX = (plot.width() / was.width() * (at.end - at.start) / span).toFloat()
        lines.translationX = ((plot.left + (first - zoom.start) / span * plot.width()) * px).toFloat()
        clipBounds = Rect(floor(plot.left * px).toInt(), 0, ceil(plot.right * px).toInt(), height)
    }

    fun drop() {
        if (!shows) return
        visibility = INVISIBLE
        lines.setLayerType(LAYER_TYPE_NONE, null)
        scene = null
        axis = null
    }

    /** As large as the chart under it: it asks for no room of its own, which would push the legend out of the card. */
    override fun onMeasure(w: Int, h: Int) {
        fun size(spec: Int) = if (MeasureSpec.getMode(spec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(spec) else 0
        setMeasuredDimension(size(w), size(h))
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit

    companion object {
        /** How far the lines are stretched before they're drawn anew. */
        const val MOST = 1.6
        private const val PAD = 0.5f
        private const val SLACK = 0.01
    }
}
