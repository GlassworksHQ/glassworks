/* SPDX-License-Identifier: MIT
 *
 * Ported from button-card: custom-cards/button-card, tag v7.1.1. Copyright (c) 2018, Alexandre Garcia.
 * The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: rewritten in Kotlin for Vitro's native views; its `styles:` lists read as lit's styleMap would, plus what Vitro draws. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.compat.VitroSupport
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.CssShadow
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import dev.glassworks.engine.vitro.ui.HostViewport

/**
 * The CSS in button-card's `styles:` lists, read the way the browser reads lit's `styleMap` on each element: each
 * entry is one declaration, a value the browser rejects (unbalanced brackets, a brace) is dropped, ` !important` is
 * kept apart, and a number becomes its text. lit writes an element's first render as its `style` attribute's text,
 * `name:value;` per entry, so a value that ends in `;` (`width: 24px;`) is a whole declaration there and applies; later
 * renders set each property with `setProperty`, which rejects it and leaves the first render's value in place. A value
 * with more after its `;` sets more than its own property in that text: [spills] finds it, and the checker sends it to
 * an island. The checker ([dev.glassworks.engine.vitro.compat.CardCompat]) and the
 * native card read styles through here, so they agree on what's drawn.
 */
object ButtonCardCss {
    /** A declaration's normalized property name (custom properties keep their case) and value. */
    data class Decl(val name: String, val value: String, val important: Boolean)

    internal enum class RowAlignment { START, CENTER, END, STRETCH }

    /** Grid's normal alignment stretches auto tracks. Distributed spacing and unresolved values need the browser. */
    internal fun rowAlignment(value: String?): RowAlignment? = when (value?.lowercase(Locale.ROOT)) {
        "start", "flex-start" -> RowAlignment.START
        "center" -> RowAlignment.CENTER
        "end", "flex-end" -> RowAlignment.END
        "normal", "stretch", "initial", "unset", "inherit", "revert" -> RowAlignment.STRETCH
        else -> null
    }

    /** One style list for the compatibility check. A non-list that button-card can't spread gives null. */
    fun declarations(list: Any?): List<Decl>? {
        if (list == null || list == JSONObject.NULL) return emptyList()
        if (list !is JSONArray) return null
        return merged(list, null).values.toList()
    }

    /** The card's style part and its matched state's, as in _buildStyleGeneric and the custom field lists. */
    fun part(config: JSONObject, state: JSONObject?, part: String, field: String? = null): Map<String, Decl> {
        val base = config.optJSONObject("styles")
        val active = state?.optJSONObject("styles")
        if (field == null) return merged(base?.optJSONArray(part), active?.optJSONArray(part))
        // mergeDeep concatenates two field lists, but a state with a non-list replaces the whole field.
        val replacement = active?.optJSONObject("custom_fields")?.opt(field)
        if (replacement != null && replacement !is JSONArray) return emptyMap()
        return merged(base?.optJSONObject("custom_fields")?.optJSONArray(field), replacement as? JSONArray)
    }

    /** Whether the card's list for [part] ends with nothing for [name]: then it has not even what button-card itself puts there. */
    fun drops(config: JSONObject, state: JSONObject?, part: String, name: String): Boolean {
        var last: Any? = null
        for (from in listOf(config, state)) {
            val list = from?.optJSONObject("styles")?.optJSONArray(part) ?: continue
            for (i in 0 until list.length()) list.optJSONObject(i)?.let { if (it.has(name)) last = it.opt(name) }
        }
        return last == JSONObject.NULL || last == ""
    }

    private val camelBoundary = Regex("""^(?:webkit|moz|ms|o)(?=[A-Z])|[A-Z]""")

    // Lit leaves dashed names alone, and turns DOM names such as backgroundColor into CSS names.
    private fun property(key: String): String? {
        val name = key.trim()
        if (name.startsWith("--")) return name
        if ('-' in name) return name.lowercase(Locale.ROOT)
        if (name.isEmpty() || name[0] in 'A'..'Z') return null // Height would be -height, which CSS ignores.
        return if (name.any { it in 'A'..'Z' }) camelBoundary.replace(name) { "-" + it.value }.lowercase(Locale.ROOT) else name
    }

    private fun merged(base: JSONArray?, state: JSONArray?): Map<String, Decl> {
        if (base == null && state == null) return emptyMap()
        // Object.assign keeps an exact key's first position and last value, even null or an empty string.
        val raw = LinkedHashMap<String, Any>()
        fun append(list: JSONArray?) {
            if (list == null) return
            for (i in 0 until list.length()) {
                val entry = list.optJSONObject(i) ?: continue
                for (k in entry.keys()) raw[k] = entry.get(k)
            }
        }
        append(base)
        append(state)
        // On update Lit sets each key separately. A later spelling replaces even an important declaration.
        val out = LinkedHashMap<String, Decl>()
        for ((key, value) in raw) {
            if (value == JSONObject.NULL) continue
            val name = property(key) ?: continue
            val text = ButtonCardJs.value(if (value is String) value else jsString(value)) as String
            if (text.isEmpty()) {
                out.remove(name)
                continue
            }
            val d = toDecl(name, text) ?: continue
            out.remove(name)
            out[name] = d
        }
        return out
    }

    /** A declaration the browser takes, or null for one it drops (lit's styleMap then sets nothing). */
    private fun toDecl(name: String, rawValue: String): Decl? {
        // Comments first, quote-aware: a quoted `/*` is text, and a comment after `!important` doesn't hide it.
        var v = ThemeResolver.stripCssComments(rawValue).trim()
        // `24px;`: the attribute text lit's first render writes is `width:24px;;`, where the empty declaration is nothing.
        trailingSemicolon(v)?.let { v = it } ?: return null
        var important = false
        if (v.endsWith("!important", ignoreCase = true)) {
            important = true
            v = v.dropLast("!important".length).trim()
        }
        if (v.isEmpty() || !balanced(v)) return null
        return Decl(name, v, important)
    }

    /**
     * [v] without the `;`s it ends in (outside quotes and brackets), or null when text follows its first `;`: more
     * declarations in the attribute's text ([spills]), which this port doesn't apply.
     */
    private fun trailingSemicolon(v: String): String? {
        val i = topLevelSemicolon(v)
        if (i < 0) return v
        val rest = v.substring(i)
        return if (rest.all { it == ';' || it.isWhitespace() }) v.substring(0, i).trim() else null
    }

    /** The index of [v]'s first `;` outside quotes and brackets, or -1. */
    private fun topLevelSemicolon(v: String): Int {
        var depth = 0
        var quote = 0.toChar()
        for ((i, c) in v.withIndex()) {
            if (quote != 0.toChar()) {
                if (c == quote) quote = 0.toChar()
                continue
            }
            when (c) {
                '"', '\'' -> quote = c
                '(' -> depth++
                ')' -> depth--
                ';' -> if (depth <= 0) return i
            }
        }
        return -1
    }

    /**
     * Whether a style list holds a value that goes on past its `;` (`red; font-size: 20px`): in the `style` attribute's
     * text lit's first render writes, that sets more properties than its own, which this port doesn't apply.
     */
    fun spills(list: Any?): Boolean {
        if (list !is JSONArray) return false
        for (i in 0 until list.length()) {
            val entry = list.opt(i) as? JSONObject ?: continue
            for (k in entry.keys()) {
                val raw = entry.opt(k) as? String ?: continue
                if (ButtonCardJs.isJs(raw)) continue
                val v = ThemeResolver.stripCssComments(raw).trim()
                if (topLevelSemicolon(v) >= 0 && trailingSemicolon(v) == null) return true
            }
        }
        return false
    }

    /** No `;`, `{` or `}` outside quotes, and brackets that close: anything else is a value the browser rejects. */
    private fun balanced(v: String): Boolean {
        var depth = 0
        var quote = 0.toChar()
        for (c in v) {
            if (quote != 0.toChar()) {
                if (c == quote) quote = 0.toChar()
                continue
            }
            when (c) {
                '"', '\'' -> quote = c
                '(' -> depth++
                ')' -> if (--depth < 0) return false
                ';', '{', '}' -> return false
            }
        }
        return depth == 0 && quote == 0.toChar()
    }

    // ---------------------------------------------------------------------------------------------------------
    // Values
    // ---------------------------------------------------------------------------------------------------------

    /** A CSS length: [value] in [unit] (`px`, `%`, `em`, `rem`, `vw`, `vh`), or `auto`. */
    data class Length(val value: Float, val unit: String, val page: HostViewport? = null) {
        val isAuto: Boolean get() = unit == "auto"

        /**
         * In CSS px: % of [percentOf], em of [fontPx], rem of HA's root font (14 px: button-card's `1.2rem` is 16.8 px),
         * vw and vh of the window ([page]).
         */
        fun px(percentOf: Float, fontPx: Float = 16f): Float = when (unit) {
            "%" -> value * percentOf / 100f
            "em" -> value * fontPx
            "rem" -> value * ROOT_FONT_PX
            "vw" -> value * (page?.widthCss ?: 0f) / 100f
            "vh" -> value * (page?.heightCss ?: 0f) / 100f
            "pt" -> value * 4f / 3f
            "auto" -> Float.NaN
            else -> value
        }
    }

    /** HA's root font size: `html { font-size }` in its frontend (`1.2rem` measures 16.8 px, 2026-11-24). */
    const val ROOT_FONT_PX = 14f

    private val LENGTH = Regex("""^([+-]?(?:\d+\.?\d*|\.\d+))(px|%|em|rem|vw|vh|pt)?$""", RegexOption.IGNORE_CASE)

    /** The card itself goes through the CSS corner reader, which also knows these fixed lengths. */
    private val EXTRA_RADIUS = Regex("""^[+-]?(?:\d+(?:\.\d+)?|\.\d+)(?:pc|in|cm|mm|q)$""")

    private fun cardRadius(value: String): Boolean {
        val axes = value.split('/', limit = 3)
        return axes.size <= 2 && axes.all { axis ->
            val parts = axis.trim().split(SPACES)
            parts.size in 1..4 && parts.all { length(it) != null || EXTRA_RADIUS.matches(it) }
        }
    }

    /** A single length (`12px`, `40%`, `1.2em`, `0`), `auto` when [auto], else null. A unitless number is only 0. */
    fun length(raw: String, auto: Boolean = false, page: HostViewport? = null): Length? {
        val s = raw.trim().lowercase(Locale.ROOT)
        if (auto && s == "auto") return Length(0f, "auto")
        val m = LENGTH.matchEntire(s) ?: return null
        val n = m.groupValues[1].toFloatOrNull() ?: return null
        val unit = m.groupValues[2]
        if (unit.isEmpty() && n != 0f) return null
        return Length(n, unit.ifEmpty { "px" }, page)
    }

    /** One to four lengths (`padding: 4px 8px`), as top, right, bottom, left. */
    fun box(raw: String, auto: Boolean = false, page: HostViewport? = null): List<Length>? {
        val parts = raw.trim().split(SPACES).filter { it.isNotEmpty() }
        if (parts.isEmpty() || parts.size > 4) return null
        val l = parts.map { length(it, auto, page) ?: return null }
        return when (l.size) {
            1 -> listOf(l[0], l[0], l[0], l[0])
            2 -> listOf(l[0], l[1], l[0], l[1])
            3 -> listOf(l[0], l[1], l[2], l[1])
            else -> l
        }
    }

    private val SPACES = Regex("""\s+""")

    /**
     * A CSS color after `var()` substitution ([vars]): `#hex`, `rgb[a]()`, `hsl[a]()`, a CSS named color (CSS's
     * own values: `red` is #ff0000, `grey` #808080) or `transparent`. Null for anything else (`inherit` and
     * `currentcolor` are the caller's).
     */
    fun color(raw: String, vars: Map<String, String> = emptyMap()): Int? {
        return CssColors.parse(ThemeResolver.resolveValue(raw, vars, 0))
    }

    /** True when [raw] could be a color once its `var()`s are known: a color, `var(…)`, or a keyword that inherits. */
    fun colorLike(raw: String): Boolean {
        val s = raw.trim().lowercase(Locale.ROOT)
        return s.startsWith("var(") || s in COLOR_KEYWORDS || color(s) != null
    }

    private val COLOR_KEYWORDS = setOf("inherit", "currentcolor", "initial", "unset")

    // ---------------------------------------------------------------------------------------------------------
    // What Vitro draws
    // ---------------------------------------------------------------------------------------------------------

    private val ALIGN = setOf("start", "end", "center", "stretch", "normal", "left", "right", "self-start", "self-end", "flex-start", "flex-end", "baseline", "auto")
    private val FLEX_ALIGN = setOf("center", "flex-start", "flex-end", "start", "end", "normal", "stretch", "left", "right")
    private val TRANSFORM_TRANSLATE = Regex("""^translate(x|y)?\(([^)]*)\)$""", RegexOption.IGNORE_CASE)

    /**
     * Why [d] in the style part [part] can't be drawn natively, or null when Vitro draws it (or it doesn't change the
     * look). [part] is a key of [VitroSupport.BUTTON_CARD_STYLE_PROPERTIES] (`custom_field` for any custom field).
     */
    fun problem(part: String, d: Decl): String? {
        val name = d.name.lowercase(Locale.ROOT)
        val v = d.value.trim()
        val lv = v.lowercase(Locale.ROOT)
        if (name.startsWith("--")) return null
        if (name in VitroSupport.BENIGN_PROPERTIES) return null
        VitroSupport.BENIGN_VALUES[name]?.let { ok -> if (lv in ok) return null }
        if (lv in GLOBAL_KEYWORDS && name !in INHERITING) return null
        val allowed = VitroSupport.BUTTON_CARD_STYLE_PROPERTIES[part] ?: return "a style part Vitro doesn't draw natively"
        if (name !in allowed) return "`${propertyName(name)}`, which Vitro doesn't draw natively"
        if (name == "align-content") return if (rowAlignment(v) != null) null else notDrawn(name)
        if (CssVarCalls.contains(v)) return null
        val ok = when (name) {
            "color", "background-color", "border-color" -> colorLike(v)
            "background" -> colorLike(v) || lv == "none" || backgroundOk(lv) || part == "card" && ButtonCardPicture.url(v) != null
            "background-image" -> lv == "none" || backgroundOk(lv) || part == "card" && ButtonCardPicture.url(v) != null
            "background-size" -> ButtonCardPicture.size(v) != null
            "background-repeat" -> ButtonCardPicture.repeat(v) != null
            "opacity" -> lv.removeSuffix("%").toFloatOrNull() != null
            "font-size" -> length(lv) != null || lv in FONT_SIZE_WORDS
            "font-weight" -> lv in FONT_WEIGHTS || lv.toIntOrNull()?.let { it in 1..1000 } == true
            "font-family" -> true
            "font-style" -> lv in setOf("normal", "italic", "oblique")
            "text-transform" -> lv in setOf("none", "uppercase", "lowercase", "capitalize")
            "letter-spacing" -> lv == "normal" || length(lv) != null
            "line-height" -> lv == "normal" || lv.toFloatOrNull() != null || length(lv) != null
            "text-align" -> lv in setOf("left", "right", "center", "start", "end", "justify")
            "white-space" -> lv in setOf("normal", "nowrap", "pre", "pre-wrap", "pre-line", "break-spaces")
            "text-overflow" -> lv in setOf("ellipsis", "clip")
            "overflow" -> lv in setOf("hidden", "visible", "clip", "auto")
            "justify-self", "align-self", "justify-items", "align-items" -> lv in ALIGN
            "justify-content" -> lv in FLEX_ALIGN
            "display" -> lv in setOf("none", "block", "flex", "inline-block", "inline-flex", "grid", "inline")
            "padding", "padding-top", "padding-right", "padding-bottom", "padding-left" -> box(lv) != null
            "margin", "margin-top", "margin-right", "margin-bottom", "margin-left" -> box(lv, auto = true) != null
            "width", "height" ->
                length(lv, auto = true)?.let { it.isAuto || it.value >= 0f } == true || lv == "fit-content"
            "min-height", "min-width" ->
                length(lv, auto = true)?.let { it.isAuto || it.value >= 0f } == true
            "max-width", "max-height" ->
                length(lv)?.let { it.value >= 0f } == true || lv == "none"
            "top", "right", "bottom", "left" ->
                length(lv, auto = true) != null
            "border-radius" -> if (part == "card") cardRadius(lv) else box(lv) != null
            "border" -> lv == "none" || lv == "0" || borderOk(lv)
            "border-width" -> length(lv) != null
            "border-style" -> lv in setOf("solid", "none", "hidden")
            "box-shadow" -> CssShadow.kind(v) != CssShadow.Kind.BROWSER
            "transform" -> lv == "none" || TRANSFORM_TRANSLATE.matchEntire(lv)?.groupValues?.get(2)?.split(',')?.all { length(it.trim()) != null } == true
            "animation" -> lv == "none" || animation(lv) != null
            "position" -> lv in setOf("absolute", "relative", "static")
            "box-sizing" -> true
            "grid-template-areas" -> CssGridSpec.areas(v) != null
            "grid-template-columns", "grid-template-rows" -> CssGridSpec.tracks(v) != null
            "gap", "grid-gap" -> box(lv)?.let { true } == true && lv.split(SPACES).size <= 2
            "column-gap", "row-gap", "grid-column-gap", "grid-row-gap" -> length(lv) != null || lv == "normal"
            "grid-area" -> CssGridSpec.IDENT.matches(lv)
            else -> true
        }
        // The property, never its value: a value is the dashboard's text (an address with a signature, a CSS escape that
        // hides one), and diagnostics go to logcat and the HUD.
        return if (ok) null else notDrawn(name)
    }

    /** Whether a card whose styles are [decls], in any of its states, may lay a gradient out by `background-size` or `background-repeat`. */
    fun placesGradient(decls: List<Decl>): Boolean {
        val lower = decls.map { it.name.lowercase(Locale.ROOT) to it.value.lowercase(Locale.ROOT) }
        return lower.any { (n, _) -> n == "background-size" || n == "background-repeat" } && lower.any { (n, v) -> (n == "background" || n == "background-image") && ("gradient(" in v || "var(" in v) }
    }

    /** Why a value of [name] isn't drawn. */
    fun notDrawn(name: String): String = "`${propertyName(name)}` to a value Vitro doesn't draw natively"

    private val PROPERTY_NAME = Regex("""^-?[a-z][a-z-]{0,39}$""")

    /** A CSS property name as a reason may show it: a plain one as it is, anything else as "a property". */
    private fun propertyName(name: String): String = if (PROPERTY_NAME.matches(name)) name else "a property"

    private val GLOBAL_KEYWORDS = setOf("initial", "unset", "inherit", "revert")
    /** Properties whose keyword values change what's drawn in a way Vitro doesn't follow. */
    private val INHERITING = setOf("color", "font-size", "font-weight", "font-family")
    private val FONT_SIZE_WORDS = setOf("small", "medium", "large", "x-small", "x-large", "xx-small", "xx-large", "smaller", "larger")
    private val FONT_WEIGHTS = setOf("normal", "bold", "bolder", "lighter")

    /** `background`: one color, or a linear gradient of colors (the card surface draws those). */
    private fun backgroundOk(lv: String): Boolean =
        lv.startsWith("linear-gradient(") && "url(" !in lv

    /** `border: 1px solid <color>` in any order, width and color optional. */
    private fun borderOk(lv: String): Boolean = borderParts(lv) != null

    /** A `border` shorthand as width (px), style and color text, or null when it isn't one Vitro draws. */
    fun borderParts(lv: String): Triple<Length?, String?, String?>? {
        var width: Length? = null
        var style: String? = null
        var color: String? = null
        for (t in splitTopLevel(lv)) {
            when {
                t in setOf("solid", "none", "hidden") -> style = t
                t in setOf("dashed", "dotted", "double", "groove", "ridge", "inset", "outset") -> return null
                t in setOf("thin", "medium", "thick") -> width = Length(mapOf("thin" to 1f, "medium" to 3f, "thick" to 5f)[t]!!, "px")
                length(t) != null -> width = length(t)
                colorLike(t) -> color = t
                else -> return null
            }
        }
        return Triple(width, style, color)
    }

    /** One of button-card's own keyframes ([name]), [ms] long and run [times] over, null for `infinite`. */
    data class Animation(val name: String, val ms: Long, val times: Int?)

    /** `animation: blink 2s ease infinite`. A part of a run counts as one: `animation-iteration-count: 1.5` is two. */
    fun animation(lv: String): Animation? {
        var name: String? = null
        var ms = 0L
        var times: Int? = 1
        for (t in lv.trim().split(SPACES)) {
            when {
                t in VitroSupport.BUTTON_CARD_ANIMATIONS -> name = t
                t.endsWith("ms") && t.removeSuffix("ms").toFloatOrNull() != null -> if (ms == 0L) ms = t.removeSuffix("ms").toFloat().toLong()
                t.endsWith("s") && t.removeSuffix("s").toFloatOrNull() != null -> if (ms == 0L) ms = (t.removeSuffix("s").toFloat() * 1000).toLong()
                t == "infinite" -> times = null
                t in setOf("linear", "ease", "ease-in", "ease-out", "ease-in-out", "normal", "both", "forwards") -> Unit
                t.toFloatOrNull() != null -> times = kotlin.math.ceil(t.toFloat()).toInt()
                else -> return null
            }
        }
        return name?.let { Animation(it, ms, times) }
    }

    /** Splits on spaces outside brackets (`1px solid rgba(0, 0, 0, 0.4)` is three tokens). */
    fun splitTopLevel(s: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        val cur = StringBuilder()
        for (c in s.trim()) {
            when {
                c == '(' -> { depth++; cur.append(c) }
                c == ')' -> { depth--; cur.append(c) }
                c.isWhitespace() && depth == 0 -> if (cur.isNotEmpty()) { out += cur.toString(); cur.clear() }
                else -> cur.append(c)
            }
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }
}

/** The CSS grid of a button-card (`grid-template-areas`, `-columns` and `-rows`), parsed. */
object CssGridSpec {
    /** One track size: `px`/`%` ([fixed]), `fr` ([fr]), or sized to its content (`auto`, `min-content`, `max-content`). */
    data class Track(val fixed: ButtonCardCss.Length? = null, val fr: Float = 0f, val content: String? = null)

    val IDENT = Regex("""^[a-zA-Z_][\w-]*$""")
    private val QUOTED = Regex(""""([^"]*)"|'([^']*)'""")

    /**
     * `grid-template-areas: "i n" "i s"` as rows of cell names (`.` an empty cell), or null when it isn't valid
     * (rows of different lengths, an area that isn't a rectangle).
     */
    fun areas(raw: String): List<List<String>>? {
        val rows = QUOTED.findAll(raw).map { m -> (m.groupValues[1].ifEmpty { m.groupValues[2] }).trim().split(Regex("""\s+""")).filter { it.isNotEmpty() } }.toList()
        if (rows.isEmpty() || rows.any { it.isEmpty() }) return null
        if (QUOTED.replace(raw, "").isNotBlank()) return null
        val cols = rows[0].size
        if (rows.any { it.size != cols }) return null
        if (rows.flatten().any { it != "." && !IDENT.matches(it) && !Regex("""^\.+$""").matches(it) }) return null
        // Every named area must be a rectangle.
        for (name in rows.flatten().toSet().filter { !it.startsWith(".") }) {
            val cells = rows.flatMapIndexed { r, row -> row.mapIndexedNotNull { c, n -> if (n == name) r to c else null } }
            val r0 = cells.minOf { it.first }; val r1 = cells.maxOf { it.first }
            val c0 = cells.minOf { it.second }; val c1 = cells.maxOf { it.second }
            if (cells.size != (r1 - r0 + 1) * (c1 - c0 + 1)) return null
        }
        return rows
    }

    /** Track sizes (`40% 1fr`, `1fr min-content min-content`, `repeat(2, 1fr)`), or null for one Vitro doesn't size. [length] reads a fixed one. */
    fun tracks(raw: String, length: (String) -> ButtonCardCss.Length? = { ButtonCardCss.length(it) }): List<Track>? {
        val s = raw.trim().lowercase(Locale.ROOT)
        if (s == "none" || s.isEmpty()) return null
        val out = ArrayList<Track>()
        for (t in ButtonCardCss.splitTopLevel(expandRepeat(s) ?: return null)) {
            out += when {
                t.endsWith("fr") -> Track(fr = t.removeSuffix("fr").toFloatOrNull()?.takeIf { it >= 0f } ?: return null)
                t == "auto" || t == "min-content" || t == "max-content" || t == "fit-content" -> Track(content = t)
                else -> Track(fixed = length(t)?.takeIf { it.value >= 0f } ?: return null)
            }
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private val REPEAT = Regex("""repeat\(\s*(\d+)\s*,\s*([^()]+)\)""")

    /** The most tracks a `repeat()` may make natively: more is a grid Vitro doesn't draw (null). */
    private const val MAX_REPEAT = 24

    private fun expandRepeat(s: String): String? {
        var bad = false
        val out = REPEAT.replace(s) { m ->
            val n = m.groupValues[1].toIntOrNull()
            if (n == null || n > MAX_REPEAT) { bad = true; "" } else List(n) { m.groupValues[2].trim() }.joinToString(" ")
        }
        return if (bad || "(" in out) null else out
    }
}

/** One card's lengths and boxes: one in `vw` or `vh` is of its page's window ([page]), and the card then follows that ([askPage]). */
internal class PageLengths(private val page: () -> HostViewport) {
    var askPage = false
        private set

    fun length(raw: String, auto: Boolean = false) = ButtonCardCss.length(raw, auto, page())?.also(::note)
    fun box(raw: String, auto: Boolean = false) = ButtonCardCss.box(raw, auto, page())?.onEach(::note)
    fun tracks(raw: String) = CssGridSpec.tracks(raw) { length(it) }

    /** A fluid length (`vw`/`vh`, `clamp`/`min`/`max`, [dev.glassworks.engine.vitro.theme.CssFluidLength]), noting if it read the page's size. */
    fun fluid(raw: String, em: Float): Float? = page().let { p ->
        dev.glassworks.engine.vitro.theme.CssFluidLength.dp(raw, em, p.widthCss, p.heightCss) { askPage = true }
    }

    /** A CSS `font-size` in px, resolving viewport units (`vw`, `vh`, `vmin`, `vmax`, `dvh`, …) against the window. */
    fun fontSize(raw: String, parentPx: Float): Float? {
        val p = page()
        if (VIEWPORT_UNIT.containsMatchIn(raw)) askPage = true
        return dev.glassworks.engine.vitro.theme.parseCardFontSizeDp(raw, parentPx, p.widthCss, p.heightCss)
    }

    private fun note(length: ButtonCardCss.Length) { if (length.unit == "vw" || length.unit == "vh") askPage = true }

    companion object {
        private val VIEWPORT_UNIT = Regex("""\d(?:[sld]?v(?:w|h|i|b|min|max))\b""", RegexOption.IGNORE_CASE)
    }

    /** A `transform` of one `translate()`, across and down; null for any other. */
    fun translate(v: String): Pair<ButtonCardCss.Length, ButtonCardCss.Length>? {
        val m = Regex("""^translate(x|y)?\(([^)]*)\)$""", RegexOption.IGNORE_CASE).matchEntire(v.trim()) ?: return null
        val parts = m.groupValues[2].split(',').map { length(it.trim()) ?: return null }
        val zero = ButtonCardCss.Length(0f, "px")
        return when (m.groupValues[1].lowercase(Locale.ROOT)) {
            "x" -> parts[0] to zero
            "y" -> zero to parts[0]
            else -> parts[0] to (parts.getOrNull(1) ?: zero)
        }
    }
}
