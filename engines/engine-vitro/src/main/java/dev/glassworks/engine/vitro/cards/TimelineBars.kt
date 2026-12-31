/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.ceil
import kotlin.math.floor

/**
 * A timeline's bars, for as long as its data and range are the same: which there are, their colors and how wide their
 * labels are don't change as it zooms (#3783). Kept for the last width asked for.
 */
class TimelineBars(
    private val ctx: VitroCardContext,
    private val rows: List<TimelineRow>,
    private val start: Long,
    private val end: Long,
    private val palette: GraphPalette? = null,
) {
    private val resolvedColors = HashMap<Pair<String, String>, Int>()

    /** Its color and its label's width are worked out once it's in view. */
    internal inner class Bar(entityId: String, seg: HaTimelineChart.Segment) {
        val start = seg.start
        val end = seg.end
        val label = seg.label.replace("\n", " ")
        val color by lazy(LazyThreadSafetyMode.NONE) {
            HaTimelineChart.stateColor(ctx, entityId, seg.state, palette).also { resolvedColors[entityId to seg.state] = it }
        }
        val labelWidth by lazy(LazyThreadSafetyMode.NONE) { ChartView.measure(label) }
    }

    /** True when any drawn bar's state now resolves to a different color under [current]. */
    internal fun anyColorChanged(current: GraphPalette): Boolean =
        resolvedColors.any { (key, old) -> HaTimelineChart.stateColor(ctx, key.first, key.second, current) != old }

    private var width = Float.NaN
    private var bars: List<List<Bar>> = emptyList()

    /** Each row's bars as they were last drawn. */
    internal val shown: List<List<Bar>> get() = bars

    /** Each row's bars in a chart [widthCss] wide. */
    internal fun at(widthCss: Float): List<List<Bar>> {
        if (widthCss == width) return bars
        // Frames are as wide as one device pixel of the whole axis, zoomed or not, snapped to the clock (downSampleTimelineSegments).
        val rawFrame = ceil((end - start).toDouble().coerceAtLeast(1.0) / floor(widthCss * ctx.dp))
        val frameMs = if (rawFrame.isFinite() && rawFrame > 0) HaGraph.snapFrameSize(rawFrame) else 0.0
        val since202612 = HaRelease.has(HaChange.TIMELINE_DOWN_SAMPLING, ctx.haConfig())
        width = widthCss
        bars = rows.map { row ->
            HaTimelineChart.downSample(HaTimelineChart.segments(row, start.toDouble(), end.toDouble()), frameMs, since202612).map { Bar(row.entityId, it) }
        }
        return bars
    }
}
