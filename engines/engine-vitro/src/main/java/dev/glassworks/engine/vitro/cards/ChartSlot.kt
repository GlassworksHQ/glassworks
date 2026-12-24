/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.model.CardConfig
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * [legend] in a vertical scroller, as HA's `.chart-legend` (`max-height: 60%; overflow-y: auto`): as tall as the legend
 * anywhere but a fixed slot, where [measureInSlot] caps it and its rows past the cap (an expanded legend's "Less"
 * included) scroll into view.
 */
internal fun scrollingLegend(legend: View): View = android.widget.ScrollView(legend.context).apply {
    isFillViewport = false
    overScrollMode = View.OVER_SCROLL_NEVER
    addView(legend, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
}

/** A graph card's line chart and its legend, for [measureInSlot]; [naturalCss] is the chart's height outside one. */
internal class SlotChart(val chart: ChartView, val legend: View?, val naturalCss: Float)

/** Whether a graph card sits in a fixed slot: `grid_options.rows` is a number (HA's `hasFixedHeight`). */
internal fun hasFixedHeight(config: CardConfig): Boolean = config.raw.optJSONObject("grid_options")?.opt("rows") is Number

/**
 * HA's graph cards in a fixed `grid_options.rows` slot (`height: 100%`, `--chart-max-height: 100%`): each line chart
 * takes an equal share of what the rest of the card leaves of the slot (`flex: 1`), and its legend keeps its own
 * height, at most 60 % of that share (`.chart-legend`), so the chart shrinks until chart and legend fill the slot.
 * [card] is measured at its natural height first, then at the slot's with the charts sized ([superMeasure] is the
 * card's own `super.onMeasure`). Each chart builds its paths again for its new height. HA's chart keeps it wherever the
 * card starts, so the px a title rounds up by from there ([title]) aren't taken from the chart.
 */
internal fun measureInSlot(card: ViewGroup, charts: List<SlotChart>, widthSpec: Int, heightSpec: Int, dp: Float, title: CardHeaderRow? = null, superMeasure: (Int, Int) -> Unit) {
    // Views between a chart and the card measure again even when their own measure spec stays the same.
    fun touch(v: View) {
        var p: View? = v
        while (p != null && p !== card) { p.forceLayout(); p = p.parent as? View }
    }
    for (c in charts) {
        c.chart.sizeInMeasure(c.naturalCss)
        c.legend?.let { it.layoutParams?.height = ViewGroup.LayoutParams.WRAP_CONTENT; touch(it) }
        touch(c.chart)
    }
    superMeasure(widthSpec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
    fun legendH(c: SlotChart) = c.legend?.takeIf { it.visibility != View.GONE }?.measuredHeight ?: 0
    val used = charts.sumOf { it.chart.measuredHeight + legendH(it) }
    val rest = card.measuredHeight - used - (title?.roundedUpPx ?: 0)
    val share = max(0, View.MeasureSpec.getSize(heightSpec) - rest).toFloat() / charts.size
    for (c in charts) {
        val legend = legendH(c)
        val shown = min(legend.toFloat(), floor(0.6f * share))
        if (shown < legend) c.legend?.layoutParams?.height = shown.toInt()
        c.chart.sizeInMeasure(max(0f, share - shown) / dp)
        c.legend?.let(::touch)
        touch(c.chart)
    }
    superMeasure(widthSpec, heightSpec)
}

// ---------------------------------------------------------------------------------------------
// statistics-graph
// ---------------------------------------------------------------------------------------------
