/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

private const val PRECIP_MAX_BAR_WIDTH_CSS = 16f
private const val PRECIP_DOT_RADIUS_CSS = 1.5f
private const val PRECIP_MARK_OPACITY = 0.4f

/**
 * HA's `hui-precipitation-forecast-card-feature` (identical across HA 2026.10, 2026.11, and 2026.12):
 * - Daily / twice-daily: top-rounded bars (or 1.5px dots at 0 / missing) in a host-height (`42px`) SVG viewBox scaled
 *   into `.bars` (`preserveAspectRatio="none"`), filled with `--state-weather-rainy-color` (or custom `color`) at 0.4
 *   opacity, plus narrow weekday labels.
 * - Hourly: bars centered in `hours_to_show` hourly slots starting at `ceil(now / HOUR) * HOUR`, plus grid-aligned hour
 *   slot labels.
 */
internal class TilePrecipitationForecastFeatureView(
    ctx: VitroCardContext,
    config: JSONObject,
    entityId: String,
) : ForecastFeatureView(
    ctx = ctx,
    config = config,
    entityId = entityId,
    failedToLoadKey = "ui.panel.lovelace.editor.features.types.precipitation-forecast.failed_to_load",
    noForecastKey = "ui.panel.lovelace.editor.features.types.precipitation-forecast.no_forecast",
) {
    private val precipitationType: String = config.text("precipitation_type") ?: "amount"
    private var dailyValues: List<Double?> = emptyList()
    private var hourlyInRange: List<Pair<Long, Double?>> = emptyList()
    private var hourlyStartTimeMs: Long = 0L
    private var isHourlyMode = false

    private val chartView = object : View(ctx.context) {
        private val dp = ctx.dp
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val path = Path()
        private val rect = RectF()
        private val topRadii = FloatArray(8)

        override fun onDraw(canvas: Canvas) {
            val wPx = width.toFloat()
            val hPx = height.toFloat()
            if (wPx <= 0f || hPx <= 0f) return
            val baseColor = customColor
                ?: HaStateColor.rawCssColor(ctx, "var(--state-weather-rainy-color)")
                ?: HaStateColor.property(ctx, "state-weather-rainy-color")
                ?: ctx.theme.primaryColor
            paint.color = CardSurface.withAlpha(baseColor, PRECIP_MARK_OPACITY)
            // Intentional fix over HA (#4078, docs/vitro-differences.md): HA reverses the day/hour labels in RTL via
            // CSS flex/grid while leaving the SVG bars LTR; mirror the plot horizontally so each bar sits above its
            // own label.
            if (pageRtl(this)) {
                canvas.save()
                canvas.translate(wPx, 0f)
                canvas.scale(-1f, 1f)
                if (isHourlyMode) drawHourly(canvas, wPx, hPx) else drawDaily(canvas, wPx, hPx)
                canvas.restore()
            } else {
                if (isHourlyMode) drawHourly(canvas, wPx, hPx) else drawDaily(canvas, wPx, hPx)
            }
        }

        private fun drawTopRoundedBar(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, radius: Float) {
            val r = max(0f, min(radius, min(w / 2f, h)))
            topRadii[0] = r
            topRadii[1] = r
            topRadii[2] = r
            topRadii[3] = r
            rect.set(x, y, x + w, y + h)
            path.reset()
            path.addRoundRect(rect, topRadii, Path.Direction.CW)
            canvas.drawPath(path, paint)
        }

        private fun drawDaily(canvas: Canvas, wPx: Float, hPx: Float) {
            val values = dailyValues
            if (values.isEmpty()) return
            val hostW = (this@TilePrecipitationForecastFeatureView.width.takeIf { it > 0 } ?: width) / dp
            val hostH = (this@TilePrecipitationForecastFeatureView.height.takeIf { it > 0 } ?: height) / dp
            if (hostW <= 0f || hostH <= 0f) return
            val padding = 4f
            val minGap = 4f
            val slotWidth = hostW / values.size
            val barWidth = max(1f, min(PRECIP_MAX_BAR_WIDTH_CSS, slotWidth - minGap))
            val drawableHeight = hostH - padding * 2f

            var maxPrecip = if (precipitationType == "probability") 100.0 else referenceMaxAmount()
            if (precipitationType == "amount") {
                for (v in values) if (v != null && v.isFinite() && v > maxPrecip) maxPrecip = v
            }

            canvas.save()
            canvas.scale(wPx / hostW, hPx / hostH)
            for (i in values.indices) {
                val x = slotWidth * i + slotWidth / 2f
                val v = values[i]
                if (v == null || !v.isFinite() || v <= 0.0 || maxPrecip <= 0.0) {
                    canvas.drawCircle(x, padding + drawableHeight - PRECIP_DOT_RADIUS_CSS, PRECIP_DOT_RADIUS_CSS, paint)
                } else {
                    val barHeight = max(1f, ((v / maxPrecip) * drawableHeight).toFloat())
                    val y = padding + drawableHeight - barHeight
                    drawTopRoundedBar(canvas, x - barWidth / 2f, y, barWidth, barHeight, barWidth / 4f)
                }
            }
            canvas.restore()
        }

        private fun drawHourly(canvas: Canvas, wPx: Float, hPx: Float) {
            val entries = hourlyInRange
            if (entries.isEmpty()) return
            val hostW = (this@TilePrecipitationForecastFeatureView.width.takeIf { it > 0 } ?: width) / dp
            val hostH = (this@TilePrecipitationForecastFeatureView.height.takeIf { it > 0 } ?: height) / dp
            if (hostW <= 0f || hostH <= 0f) return
            val topPadding = 4f
            val drawableHeight = hostH - topPadding
            val timeRange = hoursToShow.toDouble() * TileForecastCommon.MS_PER_HOUR

            var maxPrecip = if (precipitationType == "probability") 100.0 else referenceMaxAmount()
            if (precipitationType == "amount") {
                for ((_, v) in entries) if (v != null && v.isFinite() && v > maxPrecip) maxPrecip = v
            }

            val slotWidth = hostW / hoursToShow
            val barWidth = max(1f, min(PRECIP_MAX_BAR_WIDTH_CSS, slotWidth - 2f))

            canvas.save()
            canvas.scale(wPx / hostW, hPx / hostH)
            for ((t, v) in entries) {
                val xCenter = (((t - hourlyStartTimeMs) / timeRange) * hostW + slotWidth / 2f).toFloat()
                if (v == null || !v.isFinite() || v <= 0.0 || maxPrecip <= 0.0) {
                    canvas.drawCircle(xCenter, hostH - PRECIP_DOT_RADIUS_CSS, PRECIP_DOT_RADIUS_CSS, paint)
                } else {
                    val barHeight = max(1f, ((v / maxPrecip) * drawableHeight).toFloat())
                    drawTopRoundedBar(canvas, xCenter - barWidth / 2f, hostH - barHeight, barWidth, barHeight, barWidth / 4f)
                }
            }
            canvas.restore()
        }
    }

    init {
        barsHost.addView(chartView, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun referenceMaxAmount(): Double {
        val s = stateObj
        val isImperial = s != null && WeatherForecastHelpers.weatherUnit(ctx.haConfig(), s, "precipitation") == "in"
        return when (subscribedType) {
            "hourly" -> if (isImperial) 0.1 else 2.5
            "twice_daily" -> if (isImperial) 0.25 else 6.0
            else -> if (isImperial) 0.4 else 10.0
        }
    }

    private fun precipValue(day: ForecastDay): Double? =
        if (precipitationType == "probability") day.precipitationProbability else day.precipitation

    override fun renderForecast(items: List<ForecastDay>): Boolean {
        val hourly = subscribedType == "hourly"
        isHourlyMode = hourly
        if (hourly) {
            val now = ctx.now()
            val startTime = ceil(now.toDouble() / TileForecastCommon.MS_PER_HOUR).toLong() * TileForecastCommon.MS_PER_HOUR
            val maxTime = startTime + hoursToShow.toLong() * TileForecastCommon.MS_PER_HOUR
            val inRange = ArrayList<Pair<Long, Double?>>()
            for (e in items) {
                val t = WeatherForecastHelpers.parseIsoMs(e.datetime) ?: continue
                if (t in startTime until maxTime) inRange += t to precipValue(e)
            }
            hourlyInRange = inRange
            hourlyStartTimeMs = startTime
            if (inRange.isEmpty()) return false
            if (showLabels) labelsRow.setGridSlots(hoursToShow, TileForecastCommon.hourSlotLabels(hoursToShow, now))
            chartView.invalidate()
            return true
        }

        val entriesPerDay = if (subscribedType == "twice_daily") 2 else 1
        val limit = min(items.size.toLong(), daysToShow.toLong() * entriesPerDay).toInt()
        val sliced = items.take(limit)
        dailyValues = sliced.map(::precipValue)
        if (sliced.isEmpty()) return false
        if (showLabels) labelsRow.setEqual(TileForecastCommon.dayLabels(sliced, entriesPerDay))
        chartView.invalidate()
        return true
    }

    /** Tests: number of daily/twice-daily slots or hourly bars currently plotted. */
    internal val plottedCountForTests: Int get() = if (isHourlyMode) hourlyInRange.size else dailyValues.size
}
