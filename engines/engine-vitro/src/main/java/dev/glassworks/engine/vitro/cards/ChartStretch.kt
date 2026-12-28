/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A value axis: its scale, its labels, and the room they take where the chart asks. */
internal typealias ChartAxis = Triple<ECharts.ValueScale, List<String>, Float>

/**
 * How a chart is drawn while fingers move it (#4221): its lines or bars apart from the rest ([ChartScene.series]), those of
 * the window [drawn], or none of them, on the value [axis] the last ones were drawn on.
 */
class ChartPan(val drawn: ChartZoom?, var axis: Triple<ECharts.ValueScale, List<String>, Float>? = null) {
    /** How far out the window can go before something drawn beyond it leaves the axis, percent of the time. */
    var from = Double.NEGATIVE_INFINITY
        private set
    var to = Double.POSITIVE_INFINITY
        private set

    /** Something that isn't on the axis takes the time from [first] to [last]; the window goes from [start] to [end]. [percent]: a time's place. */
    internal fun leaves(first: Double, last: Double, start: Double, end: Double, percent: (Double) -> Double) {
        if (first >= end) to = min(to, percent(first)) else if (last <= start) from = max(from, percent(last))
    }

    /** The same for the values of [lines] off the axis from [low] to [high]: a line starts for one at the value before it. */
    internal fun fits(lines: List<ChartLine>, start: Double, end: Double, low: Double, high: Double, percent: (Double) -> Double) {
        for (l in lines) for (i in l.xs.indices) {
            val v = l.ys[i]
            if (!v.isNaN() && v !in low..high) leaves(l.xs[max(0, i - 1)], l.xs[min(l.xs.size - 1, i + 1)], start, end, percent)
        }
    }
}

/**
 * For a chart whose lines are made on the graph thread. [lines], for a window, its size and a [ChartPan] to fill in: what makes
 * them there. [whole] makes all of the chart for a window and calls back once the chart has it.
 */
internal class ChartAside(
    val lines: (ChartZoom, Float, Float, ChartPan) -> () -> ChartScene,
    val whole: (ChartZoom, Float, Float, () -> Unit) -> Unit,
)

/** Only the series, at their device resolution. Made on the graph thread and never written to after publication. */
internal class ChartPicture private constructor(val bitmap: Bitmap, val bounds: RectF) {
    companion object {
        /** At most 2 MiB per picture. Only a moving chart needs one, plus its replacement while that's being painted. */
        private const val PIXELS = 512 * 1024

        fun paint(scene: ChartScene, zoom: ChartZoom, drawn: ChartZoom, px: Float, py: Float, widest: Int): ChartPicture? {
            val plot = scene.plot ?: return null
            if (plot.isEmpty || scene.series.isEmpty()) return null
            // Only paint the padding that actually has data. The chart may start or end at the edge of the plot.
            val step = plot.width() / (zoom.end - zoom.start)
            val bounds = RectF(
                plot.left - ((zoom.start - drawn.start) * step).toFloat(), plot.top - 1f,
                plot.right + ((drawn.end - zoom.end) * step).toFloat(), plot.bottom + 1f,
            )
            val w = min(widest, ceil(bounds.width() * px).toInt())
            val h = min(widest, ceil(bounds.height() * py).toInt())
            if (w <= 0 || h <= 0) return null
            val scale = min(1.0, sqrt(PIXELS.toDouble() / w / h))
            val bitmap = try {
                Bitmap.createBitmap(max(1, (w * scale).toInt()), max(1, (h * scale).toInt()), Bitmap.Config.ARGB_8888)
            } catch (_: OutOfMemoryError) {
                return null // The original paths still work without a bitmap.
            }
            val canvas = Canvas(bitmap)
            canvas.scale(bitmap.width / bounds.width(), bitmap.height / bounds.height())
            canvas.translate(-bounds.left, -bounds.top)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            for (item in scene.series) ChartScene.paint(canvas, item, paint)
            bitmap.prepareToDraw()
            return ChartPicture(bitmap, bounds)
        }
    }
}

/**
 * A chart's lines or bars in a layer of their own over it, which each frame of a pinch only moves and stretches: the render
 * thread then places a picture instead of painting them. They're drawn anew once they'd be stretched too far, an end of them
 * would show, or one of them would be cut off at the axis. The layer is there only while it's shown, and TalkBack never
 * sees it: the chart under it says what it always does.
 *
 * [widest]: the widest layer there can be, px. Android 6 and 7 throw for a wider one (RenderNode.cpp's `pushLayerUpdate`);
 * later ones paint it without a layer.
 */
internal class ChartStretch(private val ctx: VitroCardContext, private val widest: () -> Int) : ViewGroup(ctx.context) {
    private var scene: ChartScene? = null
    private var picture: ChartPicture? = null

    /** The window the lines were drawn for. */
    var at = ChartZoom.WHOLE
        private set
    private var drawn = ChartZoom.WHOLE
    private var x0 = 0f

    /** The time at [x0]. */
    private var t0 = 0.0
    private var sx = 1f
    private var sy = 1f

    private var from = Double.NEGATIVE_INFINITY
    private var to = Double.POSITIVE_INFINITY

    /** The axis the lines were drawn on. */
    var axis: ChartAxis? = null
        private set

    private val lines = object : View(ctx.context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val filter = Paint(Paint.FILTER_BITMAP_FLAG)

        override fun onDraw(canvas: Canvas) {
            val s = scene ?: return
            canvas.scale(ctx.dp * sx, ctx.dp * sy)
            canvas.translate(-x0, 0f)
            picture?.let { return canvas.drawBitmap(it.bitmap, null, it.bounds, filter) }
            for (item in s.series) ChartScene.paint(canvas, item, paint)
        }
    }

    init {
        lines.pivotX = 0f
        lines.pivotY = 0f
        addView(lines)
        visibility = INVISIBLE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    /** How often the lines were drawn (tests). */
    internal var drawings = 0
        private set

    /** The plot they were drawn on (tests). */
    internal val drawnPlot get() = scene?.plot

    val shows: Boolean get() = visibility == VISIBLE

    /** The graph thread can start before this overlay's first layout. It fills the chart. */
    private val box get() = if (height == 0) parent as? View ?: this else this

    /** How much more than the plot is drawn at both ends, of its width: [PAD], or what the [widest] layer has room for. */
    private val pad: Float get() = if (box.width == 0) 0f else ((widest() / box.width.toFloat() - 1) / 2).coerceIn(0f, PAD)

    /** Whether the lines drawn last do for [zoom] too. */
    fun does(zoom: ChartZoom): Boolean {
        val k = (at.end - at.start) / (zoom.end - zoom.start)
        return shows && k in 1 / MOST..MOST && zoom.start > from && zoom.end < to && zoom.start >= drawn.start - SLACK && zoom.end <= drawn.end + SLACK
    }

    /** The window to draw for [zoom]: a little more than it when it gets narrower, [pad] more at both ends when it widens. */
    fun around(zoom: ChartZoom): ChartZoom {
        val span = zoom.end - zoom.start
        val more = span * if (span < at.end - at.start) min(0.12, pad.toDouble()) else pad.toDouble()
        return ChartZoom(max(0.0, zoom.start - more), min(100.0, zoom.end + more))
    }

    /** While a wider picture is on its way, move the lines and the grid together only as far as the last one reaches. */
    fun covered(zoom: ChartZoom): ChartZoom {
        if (zoom.start >= drawn.start && zoom.end <= drawn.end) return zoom
        val span = zoom.end - zoom.start
        if (span >= drawn.end - drawn.start) return drawn
        val start = zoom.start.coerceIn(drawn.start, drawn.end - span)
        return ChartZoom(start, start + span)
    }

    /** Shows the lines of [scene], drawn for [zoom] with those of [drawn], in a chart stretched by [sx] and [sy]. */
    fun take(scene: ChartScene, zoom: ChartZoom, pan: ChartPan, sx: Float, sy: Float, picture: ChartPicture? = null) {
        val plot = scene.plot ?: return
        this.scene = scene
        this.picture = picture
        if (picture != null) scene.series.clear()
        axis = pan.axis
        from = pan.from
        to = pan.to
        drawings++
        this.sx = sx
        this.sy = sy
        at = zoom
        drawn = pan.drawn!!
        x0 = picture?.bounds?.left ?: (plot.left - pad * plot.width())
        t0 = scene.timeAt(x0)
        val most = widest()
        val across = picture?.bounds?.width() ?: (plot.width() * (1 + 2 * pad))
        val pixels = ceil(across * ctx.dp * sx).toInt()
        lines.layout(0, 0, if (picture == null) min(most, pixels) else pixels, box.height)
        // A bitmap is already a texture. A hardware layer would make another copy of it.
        lines.setLayerType(if (picture != null || box.width > most || box.height > most) LAYER_TYPE_NONE else LAYER_TYPE_HARDWARE, null)
        visibility = VISIBLE
        lines.invalidate()
        place(scene)
    }

    /** Moves and stretches them to where their times and values are on the plot of [now], which has their axis. */
    fun place(now: ChartScene) {
        val then = scene ?: return
        val was = then.plot ?: return
        val plot = now.plot ?: return
        val px = ctx.dp * sx
        val py = ctx.dp * sy
        lines.scaleX = (plot.width() / now.span / (was.width() / then.span)).toFloat()
        lines.translationX = now.xOf(t0) * px
        // The plot gets higher as the slider goes, and lower as it comes.
        if (was.height() > 0f) lines.scaleY = plot.height() / was.height()
        lines.translationY = (plot.top - was.top * lines.scaleY) * py
        // Half a line's width past the plot, as the chart itself cuts them.
        clipBounds = Rect(floor(plot.left * px).toInt(), floor((plot.top - EDGE) * py).toInt(), ceil(plot.right * px).toInt(), ceil((plot.bottom + EDGE) * py).toInt())
    }

    fun drop() {
        if (!shows) return
        visibility = INVISIBLE
        lines.setLayerType(LAYER_TYPE_NONE, null)
        scene = null
        picture = null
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

        /** CSS px. */
        private const val EDGE = 1f
    }
}
