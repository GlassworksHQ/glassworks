/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.EnergyDeviceGraphs
import dev.glassworks.engine.vitro.energy.EnergyGraphInput
import dev.glassworks.engine.vitro.energy.EnergyPoint
import dev.glassworks.engine.vitro.energy.EnergySeries
import dev.glassworks.engine.vitro.energy.Wall

/**
 * What an energy chart's tooltip says of a period (`getCommonOptions`' formatter, energy-chart-options.ts): each series
 * that isn't 0 there, what they add up to, and the same for the period it's compared with.
 */
internal class EnergyChartWords(
    private val kind: EnergyGraphCardView.Kind,
    private val input: EnergyGraphInput,
    private val unit: String?,
    private val palette: EnergyHostPalette,
    /** The words round a total of several bars, null for a chart without one. */
    private val total: ((Double) -> String)?,
) {
    private class At(val series: EnergySeries, val point: EnergyPoint, val name: String = series.name, val known: Boolean = true)

    private val locale = HaLocale.current
    private val period = input.axisPeriod(fine = kind == EnergyGraphCardView.Kind.POWER)

    fun tip(chart: EnergyChart, time: Long): ChartTip? {
        val here = chart.stacked.filter { it.series.line != EnergySeries.Line.ZERO }.mapNotNull { d -> d.points.firstOrNull { it.x == time }?.let { At(d.series, it) } }
        // The usage chart's from the top of its stack down, then what's under the axis.
        val sorted = if (kind != EnergyGraphCardView.Kind.USAGE) here else here.filter { it.point.y > 0 }.asReversed() + here.filter { it.point.y <= 0 }
        val parts = listOf(sorted.filter { !it.series.compare }, sorted.filter { it.series.compare }).mapNotNull { part(if (kind == EnergyGraphCardView.Kind.DEVICES) largest(it) else it) }
        return if (parts.isEmpty()) null else ChartTip(parts)
    }

    /** `formatNumber`, with a third decimal for less than a tenth. */
    private fun options(v: Double) = if (v < 0.1) HaFormat.NumberOptions(maximumFractionDigits = 3) else null

    /**
     * Compare in English to skip zero in every locale (as in energy-chart-options.ts, 20261230.1).
     * This also skips numbers rounded to a localized zero.
     */
    private fun zero(v: Double) = HaFormat.formatNumber(v, ENGLISH, options(v)) == "0"

    private fun part(all: List<At>): ChartTip.Part? {
        val shown = all.filter { !zero(it.point.y) }
        if (shown.isEmpty()) return null
        val bars = shown.filter { it.series.line == null && it.point.y > 0 }
        val at = all.firstNotNullOfOrNull { it.point.start } ?: all[0].point.x
        val live = palette.isLive
        return ChartTip.Part(
            title(at, all[0].series.line == null),
            shown.map {
                val area = if (kind == EnergyGraphCardView.Kind.DEVICES && it.known) area(it.series.id) else null
                val dot = if (live && it.known) ({ color(it) }) else null
                ChartTip.Row(if (dot == null) color(it) else null, it.name, HaFormat.formatNumberWithUnit(it.point.y, unit, locale, options(it.point.y)), area, liveDot = dot)
            },
            if (bars.size > 1) total?.invoke(bars.fold(0.0) { sum, b -> sum + b.point.y }) else null,
        )
    }

    private fun color(at: At): Int {
        if (!at.known) return Color.TRANSPARENT
        val own = at.series.color?.let(palette::colorOf) ?: palette.primaryText()
        return if (at.series.line != null) own else EnergyChart.see(own, if (at.series.compare) 0x32 else 0x7F)
    }

    /** The period's name: its month, its day, or its hours. */
    private fun title(at: Long, bar: Boolean): String {
        // HA's power card never says what the period is compared with.
        val compared = input.data.compared.takeIf { kind != EnergyGraphCardView.Kind.POWER }
        val wall = Wall(input.local)
        val years = compared != null && wall.local(input.start).year != wall.local(compared.start).year
        if (period == "month") return HaFormat.formatDateMonthYear(at)
        if (period == "day") return if (years) HaFormat.formatDateWeekdayShortDateYear(at) else HaFormat.formatDateWeekdayShortDate(at)
        val day = if (compared == null) "" else (if (years) HaFormat.formatDateShort(at) else HaFormat.formatDateVeryShort(at)) + ": "
        return day + HaFormat.formatTime(at) + if (bar) " – " + HaFormat.formatTime(at + 3_600_000L) else ""
    }

    /** `limitTooltipParams`: the ten largest devices, the others in one row, and what no device took. */
    private fun largest(all: List<At>): List<At> {
        val (devices, rest) = all.partition { it.point.y >= 0.0005 && !it.series.id.removePrefix("compare-").startsWith(EnergyDeviceGraphs.UNTRACKED + "-") }
        val sorted = devices.sortedByDescending { it.point.y }
        if (sorted.size < MOST + 2) return sorted + rest
        val others = sorted.drop(MOST)
        val first = others[0]
        val sum = EnergyPoint(first.point.x, others.fold(0.0) { v, o -> v + o.point.y }, first.point.start)
        val label = HaText.ui("ui.panel.lovelace.cards.energy.energy_devices_detail_graph.other_devices", "count" to others.size).ifEmpty {
            val base = HaText.ui("ui.panel.lovelace.strategy.climate.other_devices")
                .ifEmpty { HaText.ui("ui.panel.lovelace.cards.energy.energy_devices_detail_graph.other") }
            if (base.isEmpty()) "" else "$base (${HaFormat.formatNumber(others.size.toDouble(), locale)})"
        }
        return sorted.take(MOST) + At(first.series, sum, label, known = false) + rest
    }

    private fun area(series: String): String? = areaName(EnergyDeviceGraphs.statistic(series))

    companion object {
        private val ENGLISH = FrontendLocale()
        private const val MOST = 10

        /** `computeEnergyStatisticArea`: the area of a statistic's entity. */
        fun areaName(id: String): String? = HaDisplay.areaOf(id)?.let { HaDisplay.areas[it]?.name }?.trim()?.ifEmpty { null }
    }
}
