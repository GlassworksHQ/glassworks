/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import org.json.JSONObject

/**
 * The checks of a mini-graph-card config that `native-options.json` can't write as one option's spec: where two
 * options together make a drawing Vitro doesn't do, the card goes to its island.
 */
internal object MiniGraphCompat {
    fun check(raw: JSONObject, reasons: MutableSet<String>) {
        val entities = raw.optJSONArray("entities")
        if (entities == null || entities.length() == 0) reasons += "mini-graph-card without `entities` (the card shows an error)"
        val hours = MiniGraphConfig.num(raw.opt("hours_to_show")) ?: 24.0
        // The card reads its window back from now by `hours_to_show`; Vitro's history reads whole hours.
        if (hours != Math.rint(hours) || hours < 1) reasons += "mini-graph-card `hours_to_show` that isn't a whole number of hours"
        val map = raw.optJSONArray("state_map")
        // `conf.state_map.forEach` reads a label off each (buildConfig.js:143-148), and an empty one has none.
        if (map != null && (0 until map.length()).any { map.isNull(it) }) reasons += "mini-graph-card with an empty `state_map` entry (the card shows an error)"
        if (entities != null) {
            // Without a `state_map` such an entity has no number to graph, and the card waits for one with its spinner.
            val numbers = map != null && map.length() > 0 || (0 until entities.length()).all { i ->
                val id = entities.opt(i).let { if (it is JSONObject) it.opt("entity") else it }
                id !is String || id.substringBefore('.') in NUMERIC
            }
            if (!numbers) reasons += "mini-graph-card graphs only numbers without a `state_map`"
            var secondaries = 0
            for (i in 1 until entities.length()) {
                if ((entities.opt(i) as? JSONObject)?.optBoolean("show_state", false) == true) secondaries++
            }
            // Two or more secondary states are drawn small, with their dots (`.state--small`, style.js:173-196).
            if (secondaries > 1) reasons += "mini-graph-card with `show_state` on more than one secondary entity"
        }
        raw.optJSONArray("color_thresholds")?.let { th ->
            if (th.length() > 0) {
                fun valued(i: Int) = (th.opt(i) as? JSONObject)?.let { MiniGraphConfig.num(it.opt("value")) } != null
                // `interpolateStops` throws without them (buildConfig.js:54-56): the card shows an error.
                if (!valued(0) || !valued(th.length() - 1)) reasons += "mini-graph-card `color_thresholds` without a first and last `value`"
                // d3's interpolateRgb blends them, and it reads plain CSS colors only (no `var()`).
                for (i in 0 until th.length()) {
                    val c = (th.opt(i) as? JSONObject)?.optString("color").orEmpty()
                    if (ButtonCardCss.color(c) == null) reasons += "mini-graph-card `color_thresholds` color that isn't a plain CSS color"
                }
            }
        }
        // The SVG's colors: a CSS color, or the theme's accent or primary color.
        val lineColor = raw.opt("line_color")
        val colors = buildList {
            when (lineColor) {
                is String -> add(lineColor)
                is org.json.JSONArray -> for (i in 0 until lineColor.length()) add(lineColor.optString(i))
            }
            if (entities != null) for (i in 0 until entities.length()) (entities.opt(i) as? JSONObject)?.optString("color")?.takeIf { it.isNotEmpty() }?.let(::add)
        }
        if (colors.any { !drawableColor(it) }) reasons += "mini-graph-card color that isn't a CSS color or the theme's accent or primary color"
    }

    /** The domains whose states are numbers. */
    private val NUMERIC = setOf("sensor", "input_number", "number", "counter")

    private fun drawableColor(raw: String): Boolean {
        val v = raw.trim().replace(" ", "")
        return v == "var(--accent-color)" || v == "var(--primary-color)" || ButtonCardCss.color(raw) != null
    }
}
