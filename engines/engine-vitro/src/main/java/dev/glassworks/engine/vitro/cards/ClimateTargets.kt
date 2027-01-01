/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.i18n.Catalog
import org.json.JSONObject

private val T = Catalog("vitro")

/** `ha-control-circular-slider`'s modes: from the start, to the end, or the whole ring. */
internal enum class SliderMode { START, END, FULL }

/** One end of a heat/cool range: HA's `low` (`target_temp_low`) and `high` (`target_temp_high`) targets. */
internal enum class ClimateHandle {
    LOW, HIGH;

    /** HA's pushTargetTemperature. Meeting the other end exactly still edits just one end. */
    fun crosses(value: Double, other: Double) = if (this == LOW) value > other else value < other

    /** [value] is already within the device limits. Before 2027.1 the moving thumb stops at its peer. */
    fun move(value: Double, other: Double, push: Boolean): Pair<Double, Double> {
        if (crosses(value, other)) {
            val both = if (push) value else other
            return both to both
        }
        return if (this == LOW) value to other else other to value
    }

    companion object {
        /** The nearer thumb at the start of the gesture, with ties going to the lower one. */
        fun nearest(raw: Double, low: Double, high: Double): ClimateHandle = when {
            raw <= low -> LOW
            raw >= high -> HIGH
            raw - low <= high - raw -> LOW
            else -> HIGH
        }
    }
}

/**
 * A climate entity's targets the way HA's controls read them (`ha-state-control-climate-temperature`,
 * `hui-target-temperature-card-feature`, Mushroom's `climate-temperature-control`): one `temperature`, or, when there
 * is none and the entity supports `TARGET_TEMPERATURE_RANGE`, the `target_temp_low` / `target_temp_high` range that
 * `heat_cool` and `auto` use.
 */
internal data class ClimateTargets(val value: Double?, val low: Double?, val high: Double?) {
    /** HA's dual control: no single target, both ends of the range. */
    val isRange: Boolean get() = value == null && low != null && high != null

    companion object {
        /** `ClimateEntityFeature.TARGET_TEMPERATURE_RANGE`. */
        private const val TARGET_TEMPERATURE_RANGE = 2

        /** HA's names for the targets (`state_attributes.*.name`), which it gives the sliders and buttons. */
        val lowName get() = T("vitro.climate.low")
        val highName get() = T("vitro.climate.high")
        const val VALUE_NAME = "Target temperature"

        fun of(attrs: Map<String, Any?>): ClimateTargets {
            // HA's supportsFeature: the range needs TARGET_TEMPERATURE_RANGE in the bitmask (none means none).
            val features = (attrs["supported_features"] as? Number)?.toInt()
            val range = features != null && features and TARGET_TEMPERATURE_RANGE != 0
            fun num(key: String) = (attrs[key] as? Number)?.toDouble()
            return ClimateTargets(
                num("temperature"),
                num("target_temp_low")?.takeIf { range },
                num("target_temp_high")?.takeIf { range },
            )
        }

        /** `target_temp_step`, else HA's default: 1 in °F, 0.5 otherwise. */
        fun stepOf(attrs: Map<String, Any?>, unit: String): Double =
            (attrs["target_temp_step"] as? Number)?.toDouble()?.takeIf { it > 0 } ?: if ("F" in unit) 1.0 else 0.5

        /**
         * HA's range rule (`ha-control-circular-slider._boundedValue`, `_handleButton`): each end stays within the
         * device's [min] and [max], and the low end never passes the high one (they may meet, as HA's climate service
         * allows).
         */
        fun bound(handle: ClimateHandle, v: Double, low: Double, high: Double, min: Double, max: Double): Double {
            val lo = if (handle == ClimateHandle.HIGH) maxOf(min, low) else min
            val hi = if (handle == ClimateHandle.LOW) minOf(max, high) else max
            return maxOf(lo, minOf(hi, v))
        }

        /** HA's `_handleButton` adds a step and clamps the result to the device's limits. */
        fun stepped(
            handle: ClimateHandle, delta: Double, low: Double, high: Double, min: Double, max: Double, push: Boolean = false,
        ): Pair<Double, Double> {
            val from = if (handle == ClimateHandle.LOW) low else high
            val value = plus(from, delta).coerceIn(min, max)
            return handle.move(value, if (handle == ClimateHandle.LOW) high else low, push)
        }

        /**
         * The range to send for an edit of [handle] that proposes [low] / [high]: the edited end, bounded against the
         * other end as the entity reports it now ([s], newer than what a control last showed), so a change HA made to
         * the other end meanwhile isn't overwritten. A null [handle] is an edit of both ends. Null, so nothing is sent,
         * when [s] no longer has a range (the mode changed) or there's no state at all (the entity went).
         */
        fun rangeToSend(handle: ClimateHandle?, low: Double, high: Double, s: EntityState?): Pair<Double, Double>? {
            val attrs = s?.attributes ?: return null
            val now = of(attrs)
            val nl = now.low
            val nh = now.high
            if (!now.isRange || nl == null || nh == null) return null
            val min = (attrs["min_temp"] as? Number)?.toDouble() ?: Double.NEGATIVE_INFINITY
            val max = (attrs["max_temp"] as? Number)?.toDouble() ?: Double.POSITIVE_INFINITY
            // The untouched end as reported, brought within the device's limits (an integration can report one
            // outside them); the edited end is then bounded by it, so both ends are in range and in order.
            if (handle == null) {
                val end = maxOf(min, minOf(max, high))
                return bound(ClimateHandle.LOW, low, nl, end, min, max) to end
            }
            return if (handle == ClimateHandle.LOW) {
                val peer = maxOf(min, minOf(max, nh))
                bound(ClimateHandle.LOW, low, nl, peer, min, max) to peer
            } else {
                val peer = maxOf(min, minOf(max, nl))
                peer to bound(ClimateHandle.HIGH, high, peer, nh, min, max)
            }
        }

        /** `climate.set_temperature` for a range, as HA sends it: both ends, always. */
        fun rangeData(entityId: String, low: Double, high: Double): JSONObject =
            JSONObject().put("entity_id", entityId).put("target_temp_low", low).put("target_temp_high", high)

        /** What the entity looks like once HA takes the range: the optimistic write's state. */
        fun withRange(s: EntityState?, low: Double, high: Double): EntityState? =
            s?.copy(attributes = s.attributes + ("target_temp_low" to low) + ("target_temp_high" to high))

        /** What the entity looks like once HA takes a single target. */
        fun withValue(s: EntityState?, value: Double): EntityState? =
            s?.copy(attributes = s.attributes + ("temperature" to value))

        /** The decimals [step] has (`0.125` → 3, `0.5` → 1, `1` → 0): HA's `step.toString().split(".")[1].length`. */
        fun decimalsOf(step: Double): Int {
            val a = kotlin.math.abs(step)
            if (a == 1.0 || a == 2.0 || a == 5.0 || a == 10.0) return 0
            if (a == 0.5 || a == 0.1 || a == 0.2) return 1
            if (a == 0.25 || a == 0.05 || a == 0.01) return 2
            if (a == 0.125 || a == 0.005 || a == 0.001) return 3
            return runCatching { java.math.BigDecimal(a.toString()).stripTrailingZeros().scale().coerceAtLeast(0) }.getOrDefault(1)
        }

        /**
         * [v] and a step, whole decimals added: 20.5 and a step of 1 are 21.5, as HA's `temp += step` sends, and 20.1 and
         * 0.1 are 20.2, not the float sum's 20.200000000000003.
         */
        fun plus(v: Double, delta: Double): Double = java.math.BigDecimal(v.toString()).add(java.math.BigDecimal(delta.toString())).toDouble()

        /** [v] rounded to [step]'s decimals, so float sums (20 + 0.1 + 0.1) don't send 20.200000000000003. */
        fun roundToStep(v: Double, step: Double): Double {
            if (v.isFinite() && kotlin.math.abs(v) < 1e9) {
                val d = decimalsOf(step)
                if (d == 0) {
                    val r = Math.rint(v)
                    if (kotlin.math.abs(v - r) < 1e-6) return r
                } else if (d <= 3) {
                    val scale = when (d) {
                        1 -> 10.0
                        2 -> 100.0
                        else -> 1000.0
                    }
                    val s = v * scale
                    val r = Math.rint(s)
                    if (kotlin.math.abs(s - r) < 1e-6) return r / scale
                }
            }
            return java.math.BigDecimal(v).setScale(decimalsOf(step), java.math.RoundingMode.HALF_UP).toDouble()
        }

        /** The slider's mode (`SLIDER_MODES`): heat fills from the start, cool to the end, the rest the whole ring. */
        fun sliderMode(
            waterHeater: Boolean, humidifier: Boolean, dehumidifier: Boolean, hvacModes: List<String>, mode: String,
        ): SliderMode {
            // The water heater's slider has no mode: ha-control-circular-slider fills from the start.
            if (waterHeater) return SliderMode.START
            if (humidifier) return if (dehumidifier) SliderMode.END else SliderMode.START
            var only: String? = null
            for (hm in hvacModes) {
                if (hm != "heat" && hm != "cool" && hm != "heat_cool") continue
                if (only != null) {
                    only = null
                    break
                }
                only = hm
            }
            val m = if (only != null && (mode == "off" || mode == "auto")) only else mode
            return when (m) {
                "heat" -> SliderMode.START
                "cool" -> SliderMode.END
                else -> SliderMode.FULL
            }
        }
    }
}
