/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.energy

import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaFormat

/** How fast water or gas flows, as HA's energy cards read and write it (`src/data/energy.ts`, frontend 20261125.5). */
object FlowRates {
    private const val LITERS_PER_GALLON = 3.785411784
    private const val METRIC = "L/min"
    private const val IMPERIAL = "gal/min"

    /** `FLOW_RATE_TO_LMIN`. */
    private val TO_LITERS_PER_MINUTE = mapOf(
        "m\u00B3/h" to 1000.0 / 60, "m\u00B3/min" to 1000.0, "m\u00B3/s" to 60000.0, "ft\u00B3/min" to 28.316846592, "L/h" to 1.0 / 60, METRIC to 1.0, "L/s" to 60.0,
        "gal/h" to LITERS_PER_GALLON / 60, IMPERIAL to LITERS_PER_GALLON, "gal/d" to LITERS_PER_GALLON / 1440, "mL/s" to 60.0 / 1000,
    )

    /** How many liters a minute one of [unit] is; null for a unit HA doesn't know. */
    internal fun litersPerMinute(unit: String): Double? = TO_LITERS_PER_MINUTE[unit]

    /**
     * `getFlowRateInUnit` (and `getFlowRateFromState` without [into], liters a minute): a sensor's rate, or null for a state
     * that isn't a number. A unit HA doesn't know is taken as it is.
     */
    fun rate(state: String, unit: String?, into: String? = null): Double? {
        val value = EnergyPowerGraph.number(state) ?: return null
        val liters = TO_LITERS_PER_MINUTE[unit]?.let { value * it } ?: value
        return into?.let(TO_LITERS_PER_MINUTE::get)?.let { liters / it } ?: liters
    }

    /** `formatFlowRateShort`: liters a minute, or gallons where a mile is the unit of length. */
    fun short(litersPerMinute: Double, metric: Boolean, locale: FrontendLocale): String =
        HaFormat.formatNumberWithUnit(if (metric) litersPerMinute else litersPerMinute / LITERS_PER_GALLON, if (metric) METRIC else IMPERIAL, locale, HaFormat.NumberOptions(maximumFractionDigits = 1))
}
