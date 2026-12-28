/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaText
import java.math.BigDecimal
import kotlin.math.ceil
import kotlin.math.pow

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
    /** The value the entity has, as it has it: the track's fraction is a float, a whole step off on a range of 65,535. */
    val value: Double?,
    /** `round-value`: read as a whole number, whatever its steps are (a fan's of 33.33 %). */
    private val whole: Boolean = false,
    /** Most controls count steps from zero. Brightness exposes its actual 1–100 percentages to Android. */
    val firstIndex: Int = 0,
    val set: (Double) -> Unit,
) {
    /** The decimals its values are kept to, enough for its step, its value and where the range starts. */
    private val decimals = 10.0.pow(maxOf(3, places(step), places(min), value?.let(::places) ?: 0))

    private fun places(d: Double): Int = if (d.isFinite()) BigDecimal(d.toString()).stripTrailingZeros().scale().coerceIn(0, 9) else 0

    /** [value] without the float's noise. */
    private fun clean(value: Double): Double = Math.round(value * decimals) / decimals

    /** How many steps [distance] is, the last one cut short where it isn't a whole number of them. [MOST] stands for more. */
    private fun count(distance: Double): Int = if (max > min && step > 0) ceil(distance / step - 1e-9).coerceIn(0.0, MOST).toInt() else 0

    /** The value at [fraction] of the track. */
    fun valueAt(fraction: Float): Double = clean(min + fraction * (max - min))

    fun fractionOf(value: Double): Float = if (max > min) ((value.coerceIn(min, max) - min) / (max - min)).toFloat() else 0f

    /** How many steps [value] is from the range's start. */
    fun index(value: Double): Int = count(value - min)

    /** The steps from the range's start to its end by way of [value], which needn't be on one: 7 of 0–10 by twos is 7, 9, 10. */
    fun steps(value: Double): Int = index(value) + count(max - value)

    /** A tenth of the range in steps, for the page keys: of all its steps, however many [steps] counts. */
    fun tenth(): Double = if (max > min && step > 0) minOf((max - min) / step / 10, MOST - 1) else 0.0

    /** [value] (null: HA has none, and counts from 0) moved to step [to]: `boundedValue(value + step)`, or an end. */
    fun moved(value: Double?, to: Int): Double = when {
        to <= 0 -> min
        to >= steps(value ?: min) -> max
        value == null -> step.coerceIn(min, max)
        else -> clean(value + (to - index(value)) * step).coerceIn(min, max)
    }

    /** [value] within the range. */
    fun bounded(value: Double): Double = value.coerceIn(min, maxOf(min, max))

    /** The same snapping as a drop, before rounding for display (notably a fan's fractional speeds). */
    fun dragText(fraction: Float): String = text(min + fraction * (max - min))

    /** `aria-valuetext`: the value on its step (`steppedValue`: a multiple of it, wherever the range starts) with its unit, or HA's "Unknown" for none. */
    fun text(value: Double?): String {
        if (value == null) return HaText.ui("state.default.unknown")
        val stepped = if (step > 0) ClimateTargets.roundToStep(Math.round(value / step) * step, step) else value
        return HaFormat.formatNumberWithUnit(bounded(stepped).let { if (whole) Math.round(it).toDouble() else it }, unit)
    }

    private companion object {
        /**
         * The most steps counted on either side of a value: both sides and a tenth of them fit an `Int`. A value with more
         * still moves by one step either way, since [moved] goes by how far a step is from [index].
         */
        const val MOST = 500_000_000.0
    }
}
