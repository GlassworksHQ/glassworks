/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.model.text
import org.json.JSONObject

/** `ClimateEntityFeature.TARGET_HUMIDITY`. */
private const val CLIMATE_TARGET_HUMIDITY = 4

/**
 * `hui-target-humidity-card-feature.ts`, for any humidifier and a climate that takes a target humidity: a slider in the
 * feature color, or `ha-control-number-buttons` with `style: buttons`, over `min_humidity`..`max_humidity` (0..100) in
 * steps of `target_humidity_step` (1). A change is sent at once, through the entity's own domain.
 */
internal fun FeatureHost.buildTargetHumidityFeature(cfg: JSONObject?, entityId: String): View {
    fun num(s: EntityState, key: String): Double? = (s.attributes[key] as? Number)?.toDouble()
    fun min(s: EntityState) = num(s, "min_humidity") ?: 0.0
    fun max(s: EntityState) = num(s, "max_humidity") ?: 100.0
    fun step(s: EntityState) = num(s, "target_humidity_step")?.takeIf { it > 0 } ?: 1.0
    fun shown(s: EntityState?) = s != null && (s.domain == "humidifier" || (s.domain == "climate" && supports(s, CLIMATE_TARGET_HUMIDITY)))

    fun send(s: EntityState, humidity: Double) {
        val value: Number = if (humidity % 1.0 == 0.0) humidity.toInt() else humidity
        ctx.callOptimistic(s.copy(attributes = s.attributes + ("humidity" to value)), s.domain, "set_humidity",
            JSONObject().put("entity_id", entityId).put("humidity", value))
    }

    if (cfg?.text("style") == "buttons") {
        val buttons = ControlNumberButtons(ctx) { sign ->
            val s = ctx.store[entityId]?.takeIf { it.state != "unavailable" && shown(it) } ?: return@ControlNumberButtons
            // `_boundedValue`: snapped to a multiple of the step, then held in the range; no target counts from 0.
            val next = Math.round(((num(s, "humidity") ?: 0.0) + sign * step(s)) / step(s)) * step(s)
            send(s, maxOf(min(s), minOf(max(s), ClimateTargets.roundToStep(next, step(s)))))
        }
        featureBinders += { s ->
            buttons.visibility = if (shown(s)) VISIBLE else GONE
            if (s != null && shown(s)) {
                val v = num(s, "humidity")
                buttons.bind(HaDisplay.attributeName(s, "humidity"), v, v?.let { HaFormat.formatNumber(EntityRowControls.jsNumberText(it)) }, "%",
                    min(s), max(s), s.state == "unavailable")
            }
        }
        return buttons
    }

    val slider = HaHorizontalSliderView(ctx, ctx.theme.stateInactiveColor, haGeometry = true) { frac ->
        val s = ctx.store[entityId]?.takeIf { it.state != "unavailable" && shown(it) } ?: return@HaHorizontalSliderView
        send(s, steppedSliderValue(frac, min(s), max(s), step(s)))
    }.apply { keepBar = true }
    featureBinders += { s ->
        slider.visibility = if (shown(s)) VISIBLE else GONE
        if (s != null && shown(s)) {
            val color = featureColor(s)
            slider.setAccentColor(color)
            slider.trackColor = color
            slider.inactiveColor = color
            slider.isEnabled = s.state != "unavailable"
            slider.contentDescription = HaDisplay.attributeName(s, "humidity")
            val v = num(s, "humidity")
            val lo = min(s)
            val hi = max(s)
            slider.setValue(if (v != null && hi > lo) ((v.coerceIn(lo, hi) - lo) / (hi - lo)).toFloat() else 0f, active = v != null)
        }
    }
    return slider
}
