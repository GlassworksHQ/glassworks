/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.i18n.Catalog
import org.json.JSONObject

private val T = Catalog("vitro")

/**
 * The checks of a mini-graph-card config that `native-options.json` can't write as one option's spec: where two
 * options together make a drawing Vitro doesn't do, the card goes to its island.
 */
internal object MiniGraphCompat {
    /** What the card's own `buildConfig` throws for [raw] (`src/buildConfig.js:50-111`), or null when it takes it. */
    fun refused(raw: JSONObject): String? {
        fun set(key: String) = when (val v = raw.opt(key)) {
            null, JSONObject.NULL, false, "" -> false
            is Number -> v.toDouble() != 0.0
            else -> true
        }
        if (raw.optJSONArray("entities") == null) return cardError("Please provide the \"entities\" option as a list.\n See")
        if (set("line_color_above") || set("line_color_below")) {
            return cardError("\"line_color_above/line_color_below\" was removed, please use \"color_thresholds\".\n See")
        }
        // An empty `state_map` or threshold entry stops it before, in the browser's own words: [check] leaves that to the page.
        if (raw.optJSONArray("state_map")?.let { m -> (0 until m.length()).any(m::isNull) } == true) return null
        val stops = raw.optJSONArray("color_thresholds")?.takeIf { it.length() > 0 } ?: return null
        val ends = listOf(stops.opt(0), stops.opt(stops.length() - 1))
        if (ends.any { it == null || it == JSONObject.NULL }) return null
        if (ends.all { (it as? JSONObject)?.isNull("value") == false }) return null
        return cardError("The first and last thresholds must have a set \"value\".\n See")
    }

    /** The card's own words. Home Assistant shows them in its dashboard editor only, so Vitro never does. */
    private fun cardError(message: String) = "$message $DOCS"

    private const val DOCS = "https://github.com/kalkih/mini-graph-card/blob/master/README.md"

    fun check(raw: JSONObject, reasons: MutableSet<String>) {
        val entities = raw.optJSONArray("entities")
        if (entities == null || entities.length() == 0) reasons += "mini-graph-card with an empty `entities` list (the card shows nothing)"
        val hours = MiniGraphConfig.num(raw.opt("hours_to_show")) ?: 24.0
        // The card reads its window back from now by `hours_to_show`; Vitro's history reads whole hours.
        if (hours != Math.rint(hours) || hours < 1) reasons += "mini-graph-card `hours_to_show` that isn't a whole number of hours"
        val map = raw.optJSONArray("state_map")
        // `conf.state_map.forEach` reads a label off each (buildConfig.js:143-148), and an empty one has none.
        if (map != null && (0 until map.length()).any { map.isNull(it) }) reasons += "mini-graph-card with an empty `state_map` entry (the card shows an error)"
        if (entities != null) {
            // Without a `state_map` such an entity has no number to graph, and the card waits for one with its spinner.
            val numbers = map != null && map.length() > 0 || (0 until entities.length()).all { i ->
                val e = entities.opt(i)
                if (e is JSONObject && (e.opt("show_graph") == false || !(e.opt("attribute") as? String).isNullOrEmpty())) return@all true
                val id = if (e is JSONObject) e.opt("entity") else e
                id !is String || id.substringBefore('.') in NUMERIC
            }
            if (!numbers) reasons += T("vitro.mini_graph.states")
        }
        raw.optJSONArray("color_thresholds")?.let { th ->
            if (th.length() > 0) {
                fun valued(i: Int) = (th.opt(i) as? JSONObject)?.let { MiniGraphConfig.num(it.opt("value")) } != null
                // One that's no number has no place on the graph; the card throws for a missing one ([refused]).
                if (!valued(0) || !valued(th.length() - 1)) reasons += "mini-graph-card `color_thresholds` without a first and last `value`"
                // d3's interpolateRgb blends them, and it reads plain CSS colors only (no `var()`).
                for (i in 0 until th.length()) {
                    val c = (th.opt(i) as? JSONObject)?.optString("color").orEmpty()
                    if (ButtonCardCss.color(c) == null) reasons += "mini-graph-card `color_thresholds` color that isn't a plain CSS color"
                }
            }
        }
        // The SVG's colors: a CSS color or a theme's variable.
        val lineColor = raw.opt("line_color")
        val colors = buildList {
            when (lineColor) {
                is String -> add(lineColor)
                is org.json.JSONArray -> for (i in 0 until lineColor.length()) {
                    if (!lineColor.isNull(i)) add(lineColor.optString(i))
                }
            }
            if (entities != null) for (i in 0 until entities.length()) (entities.opt(i) as? JSONObject)?.text("color")?.let(::add)
        }
        // A bad literal is ignored by CSS, unlike an unresolved variable or a color only the browser understands.
        // Keep this outside drawableColor: an invalid fallback inside var() doesn't behave like an invalid literal.
        if (colors.any { !drawableColor(it) && !invalidLiteral(it) }) {
            reasons += T("vitro.mini_graph.paint")
        }
        val ownNames = HashSet<String>().apply {
            val css = ArrayList<String>()
            collectStrings(raw.opt("card_mod"), css)
            collectStrings(raw.opt("style"), css)
            for (s in css) CssVarCalls.forEachDeclaredName(s, ::add)
        }
        if (ownNames.isNotEmpty() && colors.any { c -> CssVarCalls.anyName(c) { it in ownNames } }) {
            reasons += "mini-graph-card color from a variable its own card_mod sets"
        }
    }

    private fun invalidLiteral(raw: String) = raw.length <= LONGEST &&
        NativeOptions.defReasons("miniGraphInvalidPaint", raw.trim().lowercase()).isEmpty()

    private fun collectStrings(value: Any?, out: MutableList<String>) {
        when (value) {
            is String -> out += value
            is JSONObject -> for (k in value.keys()) collectStrings(value.opt(k), out)
            is org.json.JSONArray -> for (i in 0 until value.length()) collectStrings(value.opt(i), out)
        }
    }

    /** The domains whose states are numbers. */
    private val NUMERIC = setOf("sensor", "input_number", "number", "counter")

    /**
     * A color the page and Vitro read alike: a plain CSS one, `currentColor`, a variable with or without a fallback that is
     * one too, or `rgb()` and `hsl()` of variables. What the variable holds is read as the card is drawn ([MiniGraphColors]).
     */
    fun drawableColor(raw: String): Boolean {
        val v = raw.trim()
        if (v.equals("currentColor", ignoreCase = true) || ButtonCardCss.color(v) != null) return true
        if (!CssVarCalls.contains(v) || v.length > LONGEST) return false
        if (OF_VARIABLES.matches(v)) return true
        if (!CssVarCalls.startsWith(v) || CssVarCalls.findClose(v, 4) != v.length - 1) return false
        val comma = CssVarCalls.findComma(v, 4, v.length - 1)
        if (CssVarCalls.customPropertyName(v, 4, if (comma >= 0) comma else v.length - 1) == null) return false
        return comma < 0 || v.substring(comma + 1, v.length - 1).let { it.isBlank() || drawableColor(it) }
    }

    /** Whether [value], what a theme's variable holds, is a color the page can draw and Vitro can't read. */
    fun unreadColor(value: String): Boolean = UNREAD.containsMatchIn(value.trim()) && CssColors.parse(value) == null

    private val UNREAD = Regex("""^(?:(?:color-mix|color|oklch|oklab|lch|lab|light-dark)\(|(?:rgb|hsl)a?\([\x20\t\r\n]*from[\x20\t\r\n])""", RegexOption.IGNORE_CASE)

    /** Far more than a color with variables needs: the patterns below never read a longer one. */
    private const val LONGEST = 200
    private val OF_VARIABLES = Regex("""(?:rgb|hsl)a?\((?:[\x20\t\r\n0-9.,%/]|var\([\x20\t\r\n]*--[A-Za-z0-9_-]+[\x20\t\r\n]*\))+\)""", RegexOption.IGNORE_CASE)
}
