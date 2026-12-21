/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaText
import kotlin.math.ceil

/**
 * An `ha-control-slider`'s values as its entity has them (`min`, `max`, `step`, `unit`), for TalkBack and keys: a
 * 30–80 % humidity at 45 reads "45%", not its place on the track, and an arrow moves it one step from where it is
 * (`boundedValue(value + step)`), sent through [set]. A slider without one is a 0–100 % track.
 */
internal class SliderScale(
    private val min: Double,
    private val max: Double,
    private val step: Double,
    private val unit: String,
    val set: (Double) -> Unit,
) {
    /** How many steps the range has, the last one cut short where the range isn't a whole number of them. */
    val steps: Int = if (max > min && step > 0) ceil((max - min) / step - 1e-9).toInt().coerceAtLeast(1) else 0

    /** The value at [fraction] of the track, without the float's noise. */
    fun valueAt(fraction: Float): Double = Math.round((min + fraction * (max - min)) * 1000) / 1000.0

    fun fractionOf(value: Double): Float = if (max > min) ((value - min) / (max - min)).toFloat() else 0f

    /** [value]'s step, only a range's ends being its first and last, so a value between two steps can still reach them. */
    fun index(value: Double): Int = when {
        value <= min || steps < 2 -> 0
        value >= max -> steps
        else -> Math.round((value - min) / step).toInt().coerceIn(1, steps - 1)
    }

    /** [value] (null: HA has none, and counts from 0) moved to step [to]. */
    fun moved(value: Double?, to: Int): Double = when {
        to <= 0 -> min
        to >= steps -> max
        value == null -> step.coerceIn(min, max)
        else -> (value + (to - index(value)) * step).coerceIn(min, max)
    }

    /** `aria-valuetext`: the value on its step with its unit, or HA's "Unknown" for none. */
    fun text(value: Double?): String {
        if (value == null) return HaText.ui("state.default.unknown")
        val stepped = if (step > 0) ClimateTargets.roundToStep(Math.round(value / step) * step, step) else value
        return HaFormat.formatNumberWithUnit(stepped.coerceIn(min, maxOf(min, max)), unit)
    }
}
