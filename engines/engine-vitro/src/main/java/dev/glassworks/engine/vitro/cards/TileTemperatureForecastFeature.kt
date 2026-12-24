/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

private const val TEMP_MAX_BAR_WIDTH_CSS = 8f

/**
 * HA's `hui-temperature-forecast-card-feature` (identical across HA 2026.10, 2026.11, and 2026.12):
 * - Daily / twice-daily: floating high–low temperature range bars with relative palette gradients (or custom `color`),
 *   drawn in a host-height (`42px`) SVG viewBox scaled into `.bars` (`preserveAspectRatio="none"`), plus narrow weekday labels.
 * - Hourly: smooth temperature line + fill (`hui-graph-base` style, 80% line / 10% fill, 8px bottom radius) using the
 *   absolute temperature palette vertical gradient (or custom `color`), plus hour labels.
 */
internal class TileTemperatureForecastFeatureView(
    ctx: VitroCardContext,
    config: JSONObject,
    entityId: String,
) : ForecastFeatureView(
    ctx = ctx,
    config = config,
    entityId = entityId,
    failedToLoadKey = "ui.panel.lovelace.editor.features.types.temperature-forecast.failed_to_load",
    noForecastKey = "ui.panel.lovelace.editor.features.types.temperature-forecast.no_forecast",
) {
    private var dailyEntries: List<ForecastDay> = emptyList()
    private var hourlyData: List<DoubleArray> = emptyList()
    private var hourlyNowMs: Long = 0L
    private var hourlyMaxTimeMs: Long = 0L
    private var isHourlyMode = false

    private val chartView = object : View(ctx.context) {
        private val dp = ctx.dp
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * dp
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val rect = RectF()
        private val clip = Path()
        private val clipRect = RectF()
        private val bottomRadii = FloatArray(8)

        override fun onDraw(canvas: Canvas) {
            val wPx = width.toFloat()
            val hPx = height.toFloat()
            if (wPx <= 0f || hPx <= 0f) return
            // Intentional fix over HA (#4078, docs/vitro-differences.md): HA reverses the day/hour labels in RTL via
            // CSS flex/grid while leaving the SVG plot LTR; mirror the plot horizontally so each bar/point sits above
            // its own label.
            if (pageRtl(this)) {
                canvas.save()
                canvas.translate(wPx, 0f)
                canvas.scale(-1f, 1f)
                if (isHourlyMode) drawHourly(canvas, wPx, hPx) else drawBars(canvas, wPx, hPx)
                canvas.restore()
            } else {
                if (isHourlyMode) drawHourly(canvas, wPx, hPx) else drawBars(canvas, wPx, hPx)
            }
        }

        private fun drawBars(canvas: Canvas, wPx: Float, hPx: Float) {
            val entries = dailyEntries
            if (entries.isEmpty()) return
            val hostW = (this@TileTemperatureForecastFeatureView.width.takeIf { it > 0 } ?: width) / dp
            val hostH = (this@TileTemperatureForecastFeatureView.height.takeIf { it > 0 } ?: height) / dp
            if (hostW <= 0f || hostH <= 0f) return
            val padding = 4f
            val minGap = 4f
            val slotWidth = hostW / entries.size
            val barWidth = max(1f, min(TEMP_MAX_BAR_WIDTH_CSS, slotWidth - minGap))
            val drawableHeight = hostH - padding * 2f

            var tempMin = Double.POSITIVE_INFINITY
            var tempMax = Double.NEGATIVE_INFINITY
            for (e in entries) {
                val lo = e.templow ?: continue
                val hi = e.temperature ?: continue
                if (lo < tempMin) tempMin = lo
                if (hi > tempMax) tempMax = hi
            }
            if (!tempMin.isFinite() || !tempMax.isFinite()) return
            if (tempMin == tempMax) {
                tempMin -= 1.0
                tempMax += 1.0
            }
            fun yFor(v: Double): Float =
                (padding + drawableHeight - ((v - tempMin) / (tempMax - tempMin)) * drawableHeight).toFloat()

            val scaleX = wPx / hostW
            val scaleY = hPx / hostH
            canvas.save()
            canvas.scale(scaleX, scaleY)
            for (i in entries.indices) {
                val e = entries[i]
                val lo = e.templow ?: continue
                val hi = e.temperature ?: continue
                val x = slotWidth * i + (slotWidth - barWidth) / 2f
                val yHigh = yFor(hi)
                val yLow = yFor(lo)
                val barHeight = max(1f, yLow - yHigh)
                val rx = min(barWidth / 2f, barHeight / 2f)
                rect.set(x, yHigh, x + barWidth, yHigh + barHeight)
                if (customColor != null) {
                    barPaint.shader = null
                    barPaint.color = customColor
                } else {
                    val (colors, positions) = TileForecastCommon.relativeGradient(toCelsius(lo), toCelsius(hi), nStops = 3)
                    barPaint.color = Color.WHITE
                    barPaint.shader = LinearGradient(0f, yHigh, 0f, yHigh + barHeight, colors, positions, Shader.TileMode.CLAMP)
                }
                canvas.drawRoundRect(rect, rx, rx, barPaint)
            }
            canvas.restore()
        }

        private fun drawHourly(canvas: Canvas, wPx: Float, hPx: Float) {
            val data = hourlyData
            if (data.isEmpty()) return
            val wCss = wPx / dp.toDouble()
            val hCss = hPx / dp.toDouble()
            var dataMin = data[0][1]
            var dataMax = data[0][1]
            for (p in data) {
                if (p[1] < dataMin) dataMin = p[1]
                if (p[1] > dataMax) dataMax = p[1]
            }
            val range = (dataMax - dataMin).takeIf { it != 0.0 } ?: (dataMin * 0.1)
            val minY = dataMin - range * 0.1
            val maxY = dataMax + range * 0.1

            val coords = HaGraph.calcCoords(
                data,
                wCss,
                hCss,
                hourlyNowMs.toDouble(),
                hourlyMaxTimeMs.toDouble(),
                minY,
                maxY,
            )
            // coordinates() pads with a trailing step-line point at x=width; drop it so the curve ends at the last forecast point.
            val pts = if (coords.points.size > 1) coords.points.subList(0, coords.points.size - 1) else coords.points
            val line = HaGraph.smoothPath(pts, dp) ?: return
            val origin = (coords.yAxisOrigin * dp).toFloat()
            val fill = Path().apply {
                addPath(line)
                lineTo((pts.last()[0] * dp).toFloat(), origin)
                lineTo(0f, origin)
                close()
            }

            if (customColor != null) {
                linePaint.shader = null
                fillPaint.shader = null
                linePaint.color = CardSurface.withAlpha(customColor, 0.8f)
                fillPaint.color = CardSurface.withAlpha(customColor, 0.1f)
            } else {
                val padRange = (maxY - minY).takeIf { it != 0.0 } ?: (minY * 0.1)
                val effMinY = minY - padRange * 0.1
                val effMaxY = maxY + padRange * 0.1
                val (lineColors, positions) = TileForecastCommon.absoluteGradient(
                    toCelsius(effMinY),
                    toCelsius(effMaxY),
                    nStops = 5,
                    alpha = (0.8f * 255).toInt(),
                )
                val (fillColors, _) = TileForecastCommon.absoluteGradient(
                    toCelsius(effMinY),
                    toCelsius(effMaxY),
                    nStops = 5,
                    alpha = (0.1f * 255).toInt(),
                )
                linePaint.color = Color.WHITE
                fillPaint.color = Color.WHITE
                linePaint.shader = LinearGradient(0f, 0f, 0f, hPx, lineColors, positions, Shader.TileMode.CLAMP)
                fillPaint.shader = LinearGradient(0f, 0f, 0f, hPx, fillColors, positions, Shader.TileMode.CLAMP)
            }

            val r = 8f * dp
            bottomRadii[4] = r
            bottomRadii[5] = r
            bottomRadii[6] = r
            bottomRadii[7] = r
            clipRect.set(0f, 0f, wPx, hPx)
            clip.reset()
            clip.addRoundRect(clipRect, bottomRadii, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clip)
            canvas.drawPath(fill, fillPaint)
            canvas.drawPath(line, linePaint)
            canvas.restore()
        }
    }

    init {
        barsHost.addView(chartView, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun toCelsius(temp: Double): Double {
        val s = stateObj ?: return temp
        val isF = WeatherForecastHelpers.weatherUnit(ctx.haConfig(), s, "temperature") == "°F"
        return if (isF) (temp - 32.0) * 5.0 / 9.0 else temp
    }

    override fun renderForecast(items: List<ForecastDay>): Boolean {
        val hourly = subscribedType == "hourly"
        isHourlyMode = hourly
        if (hourly) {
            val now = ctx.now()
            val maxTime = floor((now + hoursToShow * TileForecastCommon.MS_PER_HOUR).toDouble() / TileForecastCommon.MS_PER_HOUR).toLong() * TileForecastCommon.MS_PER_HOUR
            val data = ArrayList<DoubleArray>()
            TileForecastCommon.parseNumber(stateObj?.attributes?.get("temperature"))?.let {
                data += doubleArrayOf(now.toDouble(), it)
            }
            for (e in items) {
                val t = e.temperature?.takeIf { it.isFinite() } ?: continue
                val ms = WeatherForecastHelpers.parseIsoMs(e.datetime) ?: continue
                if (ms > maxTime) break
                if (ms < now) continue
                data += doubleArrayOf(ms.toDouble(), t)
            }
            hourlyData = data
            hourlyNowMs = now
            hourlyMaxTimeMs = maxTime
            if (data.isEmpty()) return false
            if (showLabels) labelsRow.setSpaceBetween(TileForecastCommon.hourLabels(hoursToShow, now))
            chartView.invalidate()
            return true
        }

        val entriesPerDay = if (subscribedType == "twice_daily") 2 else 1
        val limit = min(items.size.toLong(), daysToShow.toLong() * entriesPerDay).toInt()
        val filtered = items
            .filter { it.temperature != null && it.temperature.isFinite() && it.templow != null && it.templow.isFinite() }
            .take(limit)
        dailyEntries = filtered
        if (filtered.isEmpty()) return false
        if (showLabels) labelsRow.setEqual(TileForecastCommon.dayLabels(filtered, entriesPerDay))
        chartView.invalidate()
        return true
    }

    /** Tests: number of daily/twice-daily bars or hourly points currently drawn. */
    internal val plottedCountForTests: Int get() = if (isHourlyMode) hourlyData.size else dailyEntries.size
}
