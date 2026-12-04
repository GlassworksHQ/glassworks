/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import org.json.JSONObject
import kotlin.math.abs

/**
 * Which of FullCalendar's outcomes a Vitro month grid draws on a device run's screen (#1453). HA's page leaves a grid
 * whose weeks don't fit at one of two scrolls from run to run, a race inside HA (`MonthScroll` in CalendarCard.kt), and
 * under the parity triage rule both are what HA draws. So the run (DeviceParityRun) reads where HA's grid stopped on
 * the screen it captured, and when that's one of Vitro's other outcomes, draws Vitro's there before its own capture.
 * Anything else (HA's grid where neither outcome is, or no grid) leaves Vitro on its own rule, and the gates judge it
 * as before. Apart from the run, so a unit test on the computer checks it too (src/deviceParity is in both source sets).
 */
object CalendarScrollPick {
    /** How near HA's `scrollTop` has to be to an outcome, CSS px: Vitro's and HA's agree within 0.3 (CalendarScrollTest). */
    const val TOLERANCE_CSS = 0.5

    /**
     * Where each of HA's calendars on a web dump stopped scrolling, by the section it sits in (-1 outside a Sections
     * view), in the page's order: the `scrollTop` of its month grid's scroller (its tallest, lib/devicepage.mjs's
     * `calendars[].scrollers`), or 0 for a calendar with none (nothing scrolls).
     */
    fun webScrolls(dump: JSONObject): Map<Int, List<Double>> {
        val out = LinkedHashMap<Int, MutableList<Double>>()
        val cals = dump.optJSONArray("calendars") ?: return out
        for (i in 0 until cals.length()) {
            val c = cals.optJSONObject(i) ?: continue
            val scrollers = c.optJSONArray("scrollers")
            val grid = (0 until (scrollers?.length() ?: 0)).mapNotNull { scrollers!!.optJSONObject(it) }.maxByOrNull { it.optDouble("height", 0.0) }
            out.getOrPut(c.optInt("section", -1)) { ArrayList() } += grid?.optDouble("top", 0.0) ?: 0.0
        }
        return out
    }

    /**
     * The outcome to draw instead of [drawn] (Vitro's own) for HA's grid at [web] (CSS px; null: unknown), from
     * [outcomes] (each FullCalendar outcome Vitro has for the grid, CSS px), or null to keep Vitro's own: when HA's is
     * where Vitro's own outcome is, or where none is. The nearest wins when two are within [TOLERANCE_CSS].
     */
    fun <K> pick(web: Double?, drawn: K, outcomes: Map<K, Double>): K? {
        if (web == null) return null
        outcomes[drawn]?.let { if (abs(it - web) <= TOLERANCE_CSS) return null }
        return outcomes.filter { (k, v) -> k != drawn && abs(v - web) <= TOLERANCE_CSS }.minByOrNull { abs(it.value - web) }?.key
    }
}
