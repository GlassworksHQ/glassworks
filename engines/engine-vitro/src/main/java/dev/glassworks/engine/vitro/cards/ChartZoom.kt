/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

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

    /** Two fingers [scale] times as far apart, around [x] of the plot: the time under it stays there. */
    fun pinched(scale: Double, x: Double): ChartZoom {
        if (!(scale > 0.0) || scale.isInfinite()) return this
        val at = start + x * span
        // Never narrower than [MIN_PINCH], which the point it's around keeps.
        val by = (1 / scale).coerceAtLeast(minOf(MIN_PINCH, span) / span)
        return ChartZoom((at + (start - at) * by).coerceIn(0.0, 100.0), (at + (end - at) * by).coerceIn(0.0, 100.0))
    }

    /** The plot dragged by [dx] of its width (ECharts' `pan`): the same span, kept within the axis. */
    fun panned(dx: Double): ChartZoom = moved(Part.RANGE, -dx * span)

    /** A part of the zoom bar moved by [shift] percent (`ha-chart-zoom-slider`'s `_move`). */
    fun moved(part: Part, shift: Double): ChartZoom = when (part) {
        Part.RANGE -> shift.coerceIn(-start, 100 - end).let { ChartZoom(start + it, end + it) }
        // A window a pinch made narrower than [MIN_RANGE] is never widened by the end that isn't held.
        Part.START -> copy(start = minOf(maxOf(start + shift, 0.0), maxOf(end - MIN_RANGE, start)))
        Part.END -> copy(end = maxOf(minOf(end + shift, 100.0), minOf(start + MIN_RANGE, end)))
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

        /** The least a pinch leaves, percent. ECharts knows no end, and gets to a window of nothing. */
        const val MIN_PINCH = 0.05
    }
}
