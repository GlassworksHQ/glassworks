/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * The labels' places follow Apache ECharts 6.1.0 (https://github.com/apache/echarts), Copyright 2017-2026 The Apache
 * Software Foundation, under the Apache License 2.0 (LICENSES/Apache-2.0.txt): `src/label/labelLayoutHelper.ts` and
 * `src/component/axis/AxisBuilder.ts`. Changed: ported to Kotlin, and only what Home Assistant's charts use.
 */

package dev.glassworks.engine.vitro.cards

import android.graphics.Paint

/**
 * The time labels under a chart, after ECharts' overlap hiding (`hideOverlap`: higher level first, then in order).
 *
 * ECharts 6 lays an axis' labels out twice when the grid's outer bounds move it (`layOutGridByOuterBounds`): an
 * estimate over the grid as configured, [estimateXOf], then the final layout over the grid that fits the labels,
 * [xOf]. The final pass takes the labels the estimate hid first (`suggestIgnore`), then the rest by level, so where
 * two labels overlap in both passes, the one the estimate dropped is the one drawn: a month's first day loses to the
 * next tick (`AxisBuilder.updateAxisLabelChangableProps`, `labelLayoutHelper.hideOverlap`). Null when the grid doesn't
 * move, where the estimate stands.
 */
internal fun timeLabels(
    ticks: List<TimeAxis.TimeTick>, xOf: (Long) -> Double, minutes: Double, y: Float, color: Int,
    estimateXOf: ((Long) -> Double)? = null, period: String? = null, density: Float = 0f,
): List<ChartScene.Text> = timeLabelTexts(timeLabelLayout(ticks, xOf, minutes, estimateXOf, period, density), y, color)

/** The texts of time labels [timeLabelLayout] placed, centered on [y]. */
internal fun timeLabelTexts(labels: List<TimeLabel>, y: Float, color: Int): List<ChartScene.Text> = labels.map {
    ChartScene.Text(it.text, it.x.toFloat(), y, Paint.Align.CENTER, color, it.bold)
}

/** A time label ECharts draws: its tick, text, text width (CSS px, unrounded) and center. */
internal class TimeLabel(val tick: TimeAxis.TimeTick, val text: String, val bold: Boolean, val w: Float) {
    var x = 0.0
    /** Its box: the text plus axisLabel's textMargin, 3 px on each side. */
    val left get() = x - w / 2 - ChartText.LABEL_PAD_X
    val right get() = x + w / 2 + ChartText.LABEL_PAD_X
}

/** [timeLabels]' labels, in order along the axis. */
internal fun timeLabelLayout(
    ticks: List<TimeAxis.TimeTick>, xOf: (Long) -> Double, minutes: Double,
    estimateXOf: ((Long) -> Double)? = null, period: String? = null, density: Float = 0f,
): List<TimeLabel> = placeTimeLabels(timeLabelsOf(ticks, minutes, period, density), xOf, estimateXOf)

/** The label of each of [ticks], not placed yet: writing and measuring them costs far more than placing them. */
internal fun timeLabelsOf(ticks: List<TimeAxis.TimeTick>, minutes: Double, period: String? = null, density: Float = 0f): List<TimeLabel> = ticks.map {
    val (text, bold) = HaChartFormat.timeLabel(it.value, minutes, period)
    TimeLabel(it, text, bold, ChartView.width(text, 12f, bold, density))
}

/** The ones of [labels] that show, moved to their places: what an earlier call for the same [labels] gave moves too. */
internal fun placeTimeLabels(labels: List<TimeLabel>, xOf: (Long) -> Double, estimateXOf: ((Long) -> Double)? = null): List<TimeLabel> {
    // labelIntersect, with a touch threshold on each box.
    fun overlap(a: TimeLabel, b: TimeLabel, touch: Double) = a.left + touch <= b.right - touch && b.left + touch <= a.right - touch

    /**
     * One pass over the labels where [at] puts them, [ignored] the ones the pass before it dropped: `fixMinMaxLabelShow` first
     * (the axis' first and last label go when they aren't on a nice time, or were dropped before, or touch the next one),
     * then `hideOverlap` over the rest.
     */
    fun pass(at: (Long) -> Double, ignored: Set<TimeLabel>): Set<TimeLabel> {
        for (l in labels) l.x = at(l.tick.value)
        val gone = HashSet<TimeLabel>()
        fun outmost(out: TimeLabel?, inner: TimeLabel?) {
            if (out == null || inner == null) return
            if (out.tick.notNice || out in ignored) gone += out
            else if (inner in ignored) gone += inner
            else if (out !in gone && inner !in gone && overlap(out, inner, 0.1)) gone += out
        }
        outmost(labels.getOrNull(0), labels.getOrNull(1))
        outmost(labels.getOrNull(labels.size - 1), labels.getOrNull(labels.size - 2))
        val shown = LinkedHashSet<TimeLabel>()
        for (l in labels.filter { it !in gone && !it.tick.notNice }.sortedWith(compareByDescending<TimeLabel> { it in ignored }.thenByDescending { it.tick.level })) {
            if (shown.none { overlap(l, it, 0.05) }) shown += l
        }
        return shown
    }
    var shown = pass(estimateXOf ?: xOf, emptySet())
    if (estimateXOf != null) shown = pass(xOf, labels.toSet() - shown)
    return shown.sortedBy { it.x }
}
