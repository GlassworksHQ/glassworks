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
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.text
import org.json.JSONObject

// The humidity card features ported from HA frontend 20261125.5: `target-humidity` and `humidifier-toggle`. The
// humidifier's modes are in ModeSelectFeatures.kt.

/**
 * HA's `PendingValueSync` (`common/util/pending-value-sync.ts`): while the latest call is on its way, the value a control
 * was set to stays, whatever state comes in. A call that fails brings the entity's value back ([run]'s `resync`); one
 * that a newer call or [reset] overtook changes nothing.
 */
internal class PendingValueSync {
    private var latest: Any? = null

    /** Whether an incoming state may be taken over. */
    val synced: Boolean get() = latest == null

    fun reset() { latest = null }

    fun run(call: (answered: (Boolean) -> Unit) -> Unit, resync: () -> Unit) {
        val mine = Any()
        latest = mine
        call { ok ->
            if (latest === mine) {
                latest = null
                if (!ok) resync()
            }
        }
    }
}

/** `ClimateEntityFeature.TARGET_HUMIDITY`. */
private const val CLIMATE_TARGET_HUMIDITY = 4

/**
 * `hui-target-humidity-card-feature.ts`, for any humidifier and a climate that takes a target humidity: a slider in the
 * feature color, or `ha-control-number-buttons` with `style: buttons`, over `min_humidity`..`max_humidity` (0..100) in
 * steps of `target_humidity_step` (1). A change is sent at once, through the entity's own domain, and shows until HA has
 * answered the latest one ([PendingValueSync]), so quick taps add up. It goes with the card, or its entity.
 */
internal fun FeatureHost.buildTargetHumidityFeature(cfg: JSONObject?, entityId: String): View {
    fun num(s: EntityState, key: String): Double? = (s.attributes[key] as? Number)?.toDouble()
    fun min(s: EntityState) = num(s, "min_humidity") ?: 0.0
    fun max(s: EntityState) = num(s, "max_humidity") ?: 100.0
    fun step(s: EntityState) = num(s, "target_humidity_step")?.takeIf { it > 0 } ?: 1.0
    fun shown(s: EntityState?) = s != null && (s.domain == "humidifier" || (s.domain == "climate" && supports(s, CLIMATE_TARGET_HUMIDITY)))

    val sync = PendingValueSync()
    var target: Double? = null
    var show: (EntityState?) -> Unit = {}
    fun resync() {
        val s = ctx.store[entityId]
        target = s?.let { num(it, "humidity") }
        show(s)
    }
    renewingSubscription {
        {
            sync.reset()
            resync()
        }
    }
    featureBinders += { s ->
        if (s == null) sync.reset()
        if (sync.synced) target = s?.let { num(it, "humidity") }
        show(s)
    }

    fun send(s: EntityState, humidity: Double) {
        val value: Number = if (humidity % 1.0 == 0.0) humidity.toInt() else humidity
        target = humidity
        sync.run({ answered ->
            ctx.callOptimistic(s.copy(attributes = s.attributes + ("humidity" to value)), s.domain, "set_humidity",
                JSONObject().put("entity_id", entityId).put("humidity", value), answered = answered)
        }, ::resync)
    }

    if (cfg?.text("style") == "buttons") {
        val buttons = ControlNumberButtons(ctx) { sign ->
            val s = ctx.store[entityId]?.takeIf { it.state != "unavailable" && shown(it) } ?: return@ControlNumberButtons
            // `_boundedValue`: snapped to a multiple of the step, then held in the range; no target counts from 0.
            val next = Math.round(((target ?: 0.0) + sign * step(s)) / step(s)) * step(s)
            send(s, maxOf(min(s), minOf(max(s), ClimateTargets.roundToStep(next, step(s)))))
        }
        show = { s ->
            buttons.visibility = if (shown(s)) VISIBLE else GONE
            if (s != null && shown(s)) {
                val v = target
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
    show = { s ->
        slider.visibility = if (shown(s)) VISIBLE else GONE
        if (s != null && shown(s)) {
            val color = featureColor(s)
            slider.setAccentColor(color)
            slider.trackColor = color
            slider.inactiveColor = color
            slider.isEnabled = s.state != "unavailable"
            slider.contentDescription = HaDisplay.attributeName(s, "humidity")
            val v = target
            val lo = min(s)
            val hi = max(s)
            slider.scale = SliderScale(lo, hi, step(s), "%", v) { humidity ->
                ctx.store[entityId]?.takeIf { it.state != "unavailable" && shown(it) }?.let { send(it, humidity) }
            }
            slider.setValue(if (v != null && hi > lo) ((v.coerceIn(lo, hi) - lo) / (hi - lo)).toFloat() else 0f, active = v != null)
        }
    }
    return slider
}

/**
 * `hui-humidifier-toggle-card-feature.ts`: an `ha-control-select` of off and on, as icons in the humidifier's state
 * color. A pick shows at once and calls `humidifier.turn_on` or `turn_off`.
 */
internal fun FeatureHost.buildHumidifierToggleFeature(entityId: String): View {
    val select = HaControlSelect(ctx)
    var names: List<String>? = null
    fun pick(state: String) {
        val cur = ctx.store[entityId] ?: return
        if (cur.state == "unavailable" || cur.state == state) return
        ctx.callOptimistic(cur.copy(state = state), "humidifier", if (state == "on") "turn_on" else "turn_off", JSONObject().put("entity_id", entityId))
    }
    featureBinders += { s ->
        val shown = s != null && s.domain == "humidifier"
        select.visibility = if (shown) VISIBLE else GONE
        if (s != null && shown) {
            val labels = listOf("off", "on").map { HaDisplay.stateLabel(s.copy(state = it)) ?: it }
            if (labels != names) {
                names = labels
                select.setOptions(listOf(
                    HaControlSelect.Option("off", "mdi:power", null, labels[0], onSelect = ::pick),
                    HaControlSelect.Option("on", "mdi:water-percent", null, labels[1], onSelect = ::pick),
                ))
            }
            select.contentDescription = HaText.ui("ui.card.humidifier.state")
            select.bind(s.state, HaStateColor.of(ctx, s) ?: featureColor(s), s.state == "unavailable", background = ctx.featureDisabled)
        }
    }
    return select
}
