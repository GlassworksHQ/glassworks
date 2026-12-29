/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.View.INVISIBLE
import android.view.View.VISIBLE
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import org.json.JSONObject

/**
 * HA's `hui-bar-gauge-card-feature`: how far a numeric sensor is between `min` and `max`, as a bar in the card's color, or in
 * the one its `segments` or `severity` give the value. It takes no touches.
 */
internal fun TileCardView.buildBarGaugeFeature(cfg: JSONObject): View {
    val ctx = cardContext
    val bar = BarGauge(ctx)
    val min = number(cfg.opt("min")) ?: 0.0
    val max = number(cfg.opt("max")) ?: 100.0
    // `min >= max`: two texts are compared as texts.
    val none = if (cfg.opt("min") is String && cfg.opt("max") is String) cfg.getString("min") >= cfg.getString("max") else min >= max
    featureBinders += { s ->
        val value = s?.takeIf(::isNumericSensor)?.let { parseFloat(it.state) }
        val shown = value != null && !none && min < max
        // Its element is as tall as a feature even while it draws nothing.
        bar.visibility = if (shown) VISIBLE else INVISIBLE
        if (s != null && value != null && shown) {
            val thresholdColor = if (HaRelease.has(HaChange.BAR_GAUGE_THRESHOLDS, ctx.haConfig())) barColor(ctx, cfg, value) else null
            bar.show(((value - min) / (max - min)).coerceIn(0.0, 1.0), thresholdColor ?: featureColor(s))
        }
    }
    return bar
}

/** A number in a card's config, or a text that is one, as JavaScript counts with it. */
private fun number(v: Any?): Double? = (v as? Number)?.toDouble() ?: (v as? String)?.trim()?.toDoubleOrNull()

/** `isNumericFromAttributes`, of a sensor. */
private fun isNumericSensor(s: EntityState): Boolean =
    s.domain == "sensor" && listOf("unit_of_measurement", "state_class").any { !s.attributes[it]?.toString().isNullOrEmpty() }

/** JavaScript's `parseFloat`: the number a text starts with, or null. */
internal fun parseFloat(text: String): Double? =
    Regex("""^\s*([+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?)""").find(text)?.groupValues?.get(1)?.toDoubleOrNull()

/** The color `segments`, or else `severity`, give [value]: that of the highest level it has reached. */
internal fun barColor(ctx: VitroCardContext, cfg: JSONObject, value: Double): Int? {
    val segments = cfg.optJSONArray("segments")
    if (segments != null) {
        return (0 until segments.length()).mapNotNull(segments::optJSONObject)
            .mapNotNull { s -> number(s.opt("from"))?.takeIf { value >= it }?.let { it to s.opt("color")?.toString() } }
            .sortedBy { it.first }.lastOrNull()?.second?.let { HaStateColor.cssColor(ctx, it) }
    }
    val severity = cfg.optJSONObject("severity") ?: return null
    var best: Pair<Double, Int>? = null
    for (key in severity.keys()) {
        // `typeof level === "number"`: HA passes over a level written as a text, unlike a segment's.
        val level = (severity.opt(key) as? Number)?.toDouble() ?: continue
        val color = when (key) {
            "red" -> ctx.theme.color("error-color")
            "green" -> ctx.theme.color("success-color")
            "yellow" -> ctx.theme.color("warning-color")
            else -> continue
        }
        if (value >= level && level >= (best?.first ?: level)) best = level to color
    }
    return best?.second
}

/** The bar, from the page's start, and the rest of its row in the same color at 20 %, with a feature's corners. */
@SuppressLint("ViewConstructor")
internal class BarGauge(private val ctx: VitroCardContext) : View(ctx.context) {
    var part = 0.0
        private set
    var color = 0
        private set
    private val paint = Paint()
    private val round = RoundClip(this)

    fun show(part: Double, color: Int) {
        if (part == this.part && color == this.color) return
        this.part = part
        this.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val rtl = pageRtl(this)
        val end = ExactOrigin.roundHalfUp(if (rtl) width * (1 - part) else width * part).toFloat()
        round.clip(canvas, ctx.featureCorners(), ctx.dp)
        paint.color = color
        if (rtl) canvas.drawRect(end, 0f, w, h, paint) else canvas.drawRect(0f, 0f, end, h, paint)
        // `opacity: 0.2` over the color: a see-through one's track is as much fainter.
        paint.color = CardSurface.withAlpha(color, 0.2f * Color.alpha(color) / 255f)
        if (rtl) canvas.drawRect(0f, 0f, end, h, paint) else canvas.drawRect(end, 0f, w, h, paint)
    }
}
