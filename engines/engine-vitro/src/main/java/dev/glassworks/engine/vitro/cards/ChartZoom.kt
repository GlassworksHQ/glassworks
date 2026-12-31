/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import dev.glassworks.engine.vitro.data.HaChange
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The part of a chart's time axis that shows, in percent of the whole: `ha-chart-base`'s `_zoomRange` (frontend
 * 20261125.5, #3783), and what each gesture makes of it. Where a gesture is one of ECharts' own (6.1.0,
 * `InsideZoomView.ts`), it follows that; places along the plot are shares of its width, 0 to 1.
 *
 * One thing isn't as there: ECharts zooms by a tenth with every touch event of a pinch, so how far depends on how often
 * the browser sends one. Here the window follows the fingers.
 */
data class ChartZoom(val start: Double, val end: Double) {
    val isZoomed: Boolean get() = start != 0.0 || end != 100.0
    private val span get() = end - start

    /**
     * Two taps at [x] of the chart's width: the 30 % around it, moved in from the ends ([within], from 2026.11 on; before,
     * cut there), and the whole axis again when it's zoomed (`_handleClickZoom`).
     */
    fun doubleTapped(x: Double, within: Boolean = true): ChartZoom {
        if (isZoomed) return WHOLE
        val from = x * 100 - TAP_SPAN / 2
        if (within) return from.coerceIn(0.0, 100 - TAP_SPAN).let { ChartZoom(it, it + TAP_SPAN) }
        return ChartZoom(from.coerceIn(0.0, 100.0), (from + TAP_SPAN).coerceIn(0.0, 100.0))
    }

    /** Two fingers [scale] times as far apart, around [x] of the plot: the time under it stays there. [least]: ECharts' `minSpan`. */
    fun pinched(scale: Double, x: Double, least: Double = 0.0): ChartZoom {
        if (!(scale > 0.0) || scale.isInfinite()) return this
        val at = start + x * span
        if (least > 0) return ChartZoom((at + (start - at) / scale).coerceIn(0.0, 100.0), (at + (end - at) / scale).coerceIn(0.0, 100.0)).widened(least)
        // Never narrower than [MIN_PINCH], which the point it's around keeps.
        val by = (1 / scale).coerceAtLeast(minOf(MIN_PINCH, span) / span)
        return ChartZoom((at + (start - at) * by).coerceIn(0.0, 100.0), (at + (end - at) * by).coerceIn(0.0, 100.0))
    }

    /** This, or [least] from its start on when it's narrower (ECharts' `sliderMove`). */
    fun widened(least: Double): ChartZoom {
        if (span >= least) return this
        val from = start.coerceIn(0.0, 100 - least)
        return ChartZoom(from, maxOf(end, from + least))
    }

    /** The plot dragged by [dx] of its width (ECharts' `pan`): the same span, kept within the axis. */
    fun panned(dx: Double): ChartZoom = moved(Part.RANGE, -dx * span)

    /** A part of the zoom bar moved by [shift] percent (`ha-chart-zoom-slider`'s `_move`), the ends [least] apart (`minRange`). */
    fun moved(part: Part, shift: Double, least: Double = MIN_RANGE): ChartZoom = when (part) {
        Part.RANGE -> shift.coerceIn(-start, 100 - end).let { ChartZoom(start + it, end + it) }
        // A window a pinch made narrower than [least] is never widened by the end that isn't held.
        Part.START -> copy(start = minOf(maxOf(start + shift, 0.0), maxOf(end - least, start)))
        Part.END -> copy(end = maxOf(minOf(end + shift, 100.0), minOf(start + least, end)))
    }

    /** A press on the bar's track at [percent], beside the range: the range centers there. */
    fun centeredOn(percent: Double): ChartZoom = moved(Part.RANGE, percent - (start + end) / 2)

    /** The window's times on an axis from [from] to [to]. */
    fun times(from: Long, to: Long): Pair<Double, Double> = (to - from).toDouble().let { from + it * start / 100 to from + it * end / 100 }

    /** [times] as an axis' whole ms, the axis itself when nothing is zoomed. */
    internal fun axis(from: Long, to: Long): Pair<Long, Long> =
        if (!isZoomed) from to to else times(from, to).let { (lo, hi) -> Math.round(lo) to Math.round(hi) }

    /** How much of the axis shows, 0 to 1. */
    val share: Double get() = span / 100

    enum class Part { START, END, RANGE }

    companion object {
        val WHOLE = ChartZoom(0.0, 100.0)

        /** What two taps show, percent. */
        private const val TAP_SPAN = 30.0

        /** The least the bar's ends can be dragged to, percent. */
        const val MIN_RANGE = 1.0

        /** The least of a bar chart that shows, percent (`BAR_MIN_ZOOM_SPAN`, [HaChange.CHART_BAR_ZOOM]). */
        const val MIN_BARS = 25.0

        /** The least a pinch leaves, percent. ECharts knows no end, and gets to a window of nothing. */
        const val MIN_PINCH = 0.05
    }
}

/** ECharts SankeyView's two-dimensional transform, in chart CSS pixels. Pan has no bounds. */
internal class SankeyZoom {
    var scale = 1f
        private set
    var labelScale = 1f
        private set
    var x = 0f
        private set
    var y = 0f
        private set
    val zoomed get() = scale > 1f

    fun reset() {
        scale = 1f
        labelScale = 1f
        x = 0f
        y = 0f
    }

    fun pan(dx: Float, dy: Float) {
        if (!zoomed) return
        labelScale = scale
        x += dx
        y += dy
    }

    /** Keep the point under the wheel or between the fingers in place. At 1x HA clears the center. */
    fun zoom(factor: Float, focusX: Float, focusY: Float, notifyLabels: Boolean = true): Boolean {
        val next = (scale * factor).coerceIn(1f, 4f)
        if (next == scale) return false
        if (next <= 1.000001f) reset() else {
            val ratio = next / scale
            x = focusX + (x - focusX) * ratio
            y = focusY + (y - focusY) * ratio
            scale = next
            if (notifyLabels) labelScale = next
        }
        return true
    }
}

/** ha-chart-base's Sankey gestures. At 1x leave the page free to intercept. Once we take
 * a pinch, keep it through the last lift so the remaining finger can't fling the page. */
internal class SankeyTouch(
    private val chart: View, private val dp: Float, private val zoom: SankeyZoom,
    private val modern: () -> Boolean, private val toggle: () -> Unit,
    private val changed: () -> Unit, private val tap: (Float, Float) -> Unit,
) : View.OnTouchListener, View.OnGenericMotionListener {
    private enum class Mode { TAP, PAN, PINCH, SPENT }
    private val slop = ViewConfiguration.get(chart.context).scaledTouchSlop
    private var mode = Mode.SPENT
    private var x = 0f
    private var y = 0f
    private var span = 0f
    private var lastTap = -1L
    private var previousTap = -1L
    private var held = false

    private fun hold() {
        if (!held) chart.parent?.requestDisallowInterceptTouchEvent(true)
        held = true
    }

    fun cancel() {
        lastTap = -1L
        end()
    }

    private fun end() {
        if (held) chart.parent?.requestDisallowInterceptTouchEvent(false)
        held = false
        mode = Mode.SPENT
    }

    override fun onTouch(v: View, e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode = Mode.TAP
                x = e.x
                y = e.y
                previousTap = lastTap
                lastTap = -1L
                // 20261028.8 and later act on the second touch-down. A mouse double-click
                // and 20260930.5's second touch click are recognized on release.
                if (secondTap(e) && modern() && e.getToolType(0) != MotionEvent.TOOL_TYPE_MOUSE) {
                    toggle()
                    mode = Mode.SPENT
                }
                if (zoom.zoomed) hold()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                hold()
                mode = if (e.pointerCount == 2 && mode != Mode.SPENT) Mode.PINCH else Mode.SPENT
                span = spread(e)
            }
            MotionEvent.ACTION_POINTER_UP -> mode = Mode.SPENT
            MotionEvent.ACTION_MOVE -> move(e)
            MotionEvent.ACTION_CANCEL -> cancel()
            MotionEvent.ACTION_UP -> {
                if (mode == Mode.TAP && e.eventTime - e.downTime < 500L) {
                    if (secondTap(e)) toggle() else {
                        lastTap = e.eventTime
                        tap(x / dp, y / dp)
                    }
                }
                end()
            }
        }
        return true
    }

    private fun secondTap(e: MotionEvent) = previousTap >= 0 && e.eventTime - previousTap in 0L until 300L

    private fun move(e: MotionEvent) {
        if (mode == Mode.PINCH && e.pointerCount == 2) {
            val next = spread(e)
            // ECharts 6.1 RoamController takes one tenth per pinch event.
            if (span > 0f && next > 0f && next != span) {
                val factor = if (next > span) 1.1f else 1f / 1.1f
                if (zoom.zoom(factor, (e.x + e.getX(1)) / (2 * dp), (e.y + e.getY(1)) / (2 * dp))) changed()
            }
            span = next
            return
        }
        if (mode == Mode.TAP && hypot(e.x - x, e.y - y) > slop) mode = if (zoom.zoomed) Mode.PAN else Mode.SPENT
        if (mode == Mode.PAN && (e.x != x || e.y != y)) {
            zoom.pan((e.x - x) / dp, (e.y - y) / dp)
            x = e.x
            y = e.y
            changed()
        }
    }

    private fun spread(e: MotionEvent) = hypot(e.x - e.getX(1), e.y - e.getY(1))

    override fun onGenericMotion(v: View, e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_SCROLL || e.metaState and (KeyEvent.META_CTRL_ON or KeyEvent.META_META_ON) == 0) return false
        val delta = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (delta == 0f) return false
        val step = when {
            abs(delta) > 3 -> 1.4f
            abs(delta) > 1 -> 1.2f
            else -> 1.1f
        }
        if (zoom.zoom(if (delta > 0) step else 1f / step, e.x / dp, e.y / dp)) changed()
        return true
    }
}
