/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import java.util.Locale

private val CSS_WIDE = setOf("inherit", "initial", "unset", "revert", "revert-layer")
private val BORDER_WORDS = mapOf("thin" to 1f, "medium" to 3f, "thick" to 5f)
private val OTHER_LENGTH = Regex("""\d(%|[a-z])""", RegexOption.IGNORE_CASE)
private val EM_UNIT = Regex("""(?<![a-z])em(?![a-z])""", RegexOption.IGNORE_CASE)

/** True when [raw] contains an `em` unit (and not only `rem`). */
internal fun hasEmUnit(raw: String?): Boolean = raw != null && EM_UNIT.containsMatchIn(raw)

/** CSS border-width length in dp (`em` against [em], `rem` against 14 px, `calc()`/`min()`/`max()`/`clamp()` included); null when not a valid non-negative length (math functions clamp below 0 to 0). */
internal fun borderWidthLengthDp(raw: String, em: Float): Float? {
    val trimmed = raw.trim()
    val v = CssRadiusReader.length(trimmed, em)?.takeIf { it.isFinite() } ?: return null
    return when {
        v == 0f -> 0f
        v > 0f -> v
        isBorderMathFunction(trimmed.lowercase(Locale.ROOT)) -> 0f
        else -> null
    }
}

/** True when [token] (lowercased) opens a CSS math function valid as a border-width length. */
internal fun isBorderMathFunction(token: String): Boolean =
    token.startsWith("calc(") || token.startsWith("min(") || token.startsWith("max(") || token.startsWith("clamp(")

/** The widths CSS gives `thin`, `medium` and `thick` (CSS Backgrounds 3, §4.3; Gecko's 1, 3 and 5 px), or a length / math function. */
internal fun borderWidthTokenDp(token: String, em: Float): Float? =
    BORDER_WORDS[token] ?: borderWidthLengthDp(token, em)

private val PCT_TOKEN = Regex("""(\d+(?:\.\d+)?|\.\d+)%""")

/** Replaces percentage tokens in a `font-size` math function, where `100%` equals `1em` of the parent. */
private fun fontSizePctToEm(raw: String): String =
    if ('%' in raw) PCT_TOKEN.replace(raw) { "(" + it.groupValues[1] + "*0.01em)" } else raw

private const val SHAPE_RADIUS = "ha-card-border-radius"
private const val SHAPE_WIDTH = "ha-card-border-width"
private val PLAIN_PCT = Regex("""^\+?(\d+(?:\.\d+)?|\.\d+)%$""")

/** Uniform CSS `border-width` (1 to 4 tokens all resolving to the same length) in dp; null if invalid or sides differ. */
internal fun uniformBorderWidthDp(raw: String, em: Float): Float? {
    val tokens = ThemeResolver.splitTopLevelSpaces(raw.trim())
    if (tokens.isEmpty() || tokens.size > 4) return null
    val widths = tokens.map { borderWidthLengthDp(it, em) ?: return null }
    return widths[0].takeIf { first -> widths.all { it == first } }
}

/**
 * Parses a CSS `font-size` value in dp (`px`, `pt`, `pc`, `cm`, `mm`, `in`, `q`, `em`/`%` against [parentFontDp],
 * `rem` against HA's 14 px root, `calc()`/`min()`/`max()`/`clamp()`, and valid `0`/`0px`). Negative math functions
 * clamp to `0f` (CSS Values 4); literal negatives and keywords return null.
 */
internal fun parseCardFontSizeDp(raw: String, parentFontDp: Float = CssLength.HA_ROOT_FONT_PX): Float? {
    val s = raw.trim()
    if (s.isEmpty()) return null
    val lower = s.lowercase(Locale.ROOT)
    val expr = if ('%' in s) {
        if (s.startsWith('-')) return null
        if (isBorderMathFunction(lower)) fontSizePctToEm(s)
        else {
            val m = PLAIN_PCT.matchEntire(s) ?: return null
            return m.groupValues[1].toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }?.let { it * parentFontDp / 100f }
        }
    } else s
    val v = CssRadiusReader.length(expr, parentFontDp)?.takeIf { it.isFinite() } ?: return null
    return when {
        v == 0f -> 0f
        v > 0f -> v
        isBorderMathFunction(lower) -> 0f
        else -> null
    }
}

internal val FONT_SIZE_KEYWORDS = setOf(
    "inherit", "initial", "unset", "revert", "revert-layer",
    "xx-small", "x-small", "small", "medium", "large", "x-large", "xx-large", "xxx-large", "smaller", "larger",
)

/** True when [raw] (without `!important`) is a syntactically valid CSS `font-size` declaration value. */
internal fun isValidFontSizeDecl(raw: String): Boolean {
    val s = raw.trim()
    if (s.isEmpty() || s.startsWith('-')) return false
    val lower = s.lowercase(Locale.ROOT)
    if (CssVarCalls.contains(s) || lower in FONT_SIZE_KEYWORDS) return true
    if (parseCardFontSizeDp(s) != null) return true
    return CssRadiusReader.length(if (isBorderMathFunction(lower)) fontSizePctToEm(s) else s, CssLength.HA_ROOT_FONT_PX) != null
}

internal val BORDER_STYLES = setOf("none", "hidden", "dotted", "dashed", "solid", "double", "groove", "ridge", "inset", "outset")
internal val COLOR_FUNCTION = Regex("""^(?:rgba?|hsla?|hwb|lab|lch|oklab|oklch|color|color-mix|light-dark)\(""")
private val BORDER_LENGTH = Regex("""0*\.?0+|\d*\.?\d+(?:px|r?em|pt|pc|cm|mm|in|q|vh|vw|vmin|vmax|ch|ex)""")
private val IDENT = Regex("""-?[a-z_][a-z0-9_-]*""")

/**
 * False for a border declaration CSS would drop as invalid before the cascade. Other properties, and values with
 * `var()` (whose validity is known only after substitution), pass. An unknown identifier beside a width or style
 * preserves the parts Vitro can draw.
 */
internal fun borderDeclValid(name: String, value: String): Boolean {
    if (value.isEmpty()) return false
    val lower = value.lowercase(Locale.ROOT)
    if (CssVarCalls.contains(value) || lower in CSS_WIDE) return true
    fun width(t: String) = t in BORDER_WORDS ||
        if (isBorderMathFunction(t)) CssRadiusReader.length(t, CssLength.HA_ROOT_FONT_PX) != null
        else BORDER_LENGTH.matches(t)
    fun color(t: String) = CssColors.parse(t) != null || t == "currentcolor" || t == "transparent" ||
        COLOR_FUNCTION.containsMatchIn(t)
    val tokens = ThemeResolver.splitTopLevelSpaces(lower)
    return when (name) {
        "border-width" -> tokens.size in 1..4 && tokens.all(::width)
        "border-color" -> tokens.size in 1..4 && tokens.all { color(it) || IDENT.matches(it) }
        "border" -> {
            if (tokens.size > 3) return false
            val widths = tokens.count(::width)
            val styles = tokens.count { it in BORDER_STYLES }
            val colors = tokens.count(::color)
            val unknown = tokens.size - widths - styles - colors
            widths <= 1 && styles <= 1 && colors + unknown <= 1 &&
                (unknown == 0 || widths + styles > 0 && tokens.none { !width(it) && it !in BORDER_STYLES && !color(it) && !IDENT.matches(it) })
        }
        else -> true
    }
}

/** The width a `border` shorthand gives: its length token, where a zero may drop its unit (`0.0 solid`). */
internal fun shorthandWidthDp(value: String, em: Float): Float? =
    ThemeResolver.splitTopLevelSpaces(value.lowercase(Locale.ROOT)).firstNotNullOfOrNull { borderWidthLengthDp(it, em) }

/** The three parts can appear in any order. Keep spaces inside color functions together. */
internal fun shorthandColor(value: String): Int? = ThemeResolver.splitTopLevelSpaces(value).firstNotNullOfOrNull(CssColors::parse)

/** True when a theme's raw border-color variable substitutes as `currentcolor` (invalid/blank/quoted/keyword). */
internal fun borderSpecUsesInk(raw: String?): Boolean {
    if (raw == null) return false
    val t = raw.trim()
    if (t.lowercase(Locale.ROOT) in CSS_WIDE) return false
    if (ThemeResolver.parseColor(t) != null) return false
    return t.isEmpty() || t.equals("currentcolor", ignoreCase = true) ||
        t.startsWith('"') || t.startsWith('\'') || '(' !in t
}

/** The same surface defaults at theme resolution and after substituting a card's own properties. */
internal class SheetSurface(
    mod: CardModStyle,
    vars: Map<String, String>,
    dark: Boolean,
    fontScale: Float,
    primaryText: Int,
) {
    val background = mod.backgroundColor ?: ThemeResolver.parseColor(vars["ha-card-background"])
        ?: ThemeResolver.parseColor(vars["card-background-color"]) ?: ThemeDefaults.color("card-background-color", dark)!!
    val layers = themeCardLayers(vars["ha-card-background"], mod)

    private val surfaceEm = CssLength.HA_ROOT_FONT_PX * fontScale
    private val rawRadius = vars["ha-card-border-radius"]?.takeUnless { it.trim().lowercase(Locale.ROOT) in CSS_WIDE }
    private val fixedRadius = rawRadius?.let { CssRadiusReader.fixed(it, fontScale) }
    private val cornerRadius = rawRadius?.cornerList()
    private val invalidRadius = mod.borderRadiusDp == null && mod.borderRadiusCss == null &&
        rawRadius != null && fixedRadius == null && cornerRadius == null &&
        (rawRadius.isBlank() || ('(' !in rawRadius && '/' !in rawRadius && !OTHER_LENGTH.containsMatchIn(rawRadius)))
    val radius = mod.emRadiusCss?.let { CssRadiusReader.fixed(it, fontScale) }
        ?: mod.borderRadiusDp ?: fixedRadius ?: if (invalidRadius) 0f else 12f
    val radiusCss = mod.borderRadiusCss ?: cornerRadius?.takeIf { mod.borderRadiusDp == null }

    private val rawWidth = vars["ha-card-border-width"]?.takeUnless { it.trim().lowercase(Locale.ROOT) in CSS_WIDE }
    private val parsedWidth = rawWidth?.let { uniformBorderWidthDp(it, surfaceEm) }
    private val widthWord = if (mod.borderWidthDp == null && parsedWidth == null) rawWidth?.trim()?.lowercase(Locale.ROOT)?.let(BORDER_WORDS::get) else null
    private val invalidWidth = mod.borderWidthDp == null && parsedWidth == null && widthWord == null &&
        rawWidth != null && (rawWidth.isBlank() || ('(' !in rawWidth && '/' !in rawWidth && !OTHER_LENGTH.containsMatchIn(rawWidth)))
    val width = mod.emBorderWidthCss?.let { uniformBorderWidthDp(it, surfaceEm) }
        ?: mod.borderWidthDp ?: parsedWidth ?: if (widthWord != null || invalidWidth) 0f else 1f
    val borderDrawnDp: Float? = if (mod.borderWidthDp == null && parsedWidth == null) widthWord ?: if (invalidWidth) 3f else null else null
    val borderInitial: Boolean = invalidWidth

    // ha-card.ts falls back to the divider, not an independent border color.
    // currentcolor, blank (" "), quoted, or invalid values take the card's computed text color.
    private val rawBorderColor = vars["ha-card-border-color"]?.takeUnless { it.trim().lowercase(Locale.ROOT) in CSS_WIDE }
        ?: vars["divider-color"]?.takeUnless { it.trim().lowercase(Locale.ROOT) in CSS_WIDE }
    private val parsedBorderColor = rawBorderColor?.let(ThemeResolver::parseColor)
    val borderUsesInk = mod.borderColor == null && parsedBorderColor == null && borderSpecUsesInk(rawBorderColor)
    val borderColor = mod.borderColor ?: parsedBorderColor
        ?: if (borderUsesInk) primaryText
        else ThemeResolver.parseColor(vars["divider-color"]) ?: ThemeDefaults.color("divider-color", dark)!!
}

/**
 * card-mod 4.2.1 reads the original sheet from hass.themes. Its var() calls see the properties on each
 * ha-card, including those a template supplied after the card was built. Never carry them into another card.
 */
internal class ThemeCardSheet(private val base: ResolvedTheme, val raw: String) {
    val relativeColors by lazy { raw.contains("from", ignoreCase = true) }
    private val names by lazy { buildSet { CssVarCalls.forEachName(raw) { add(it) } } }
    private val properties by lazy {
        val defaults = CardModClasses.defaults(raw)
        val body = if ('{' in defaults) CardModClasses.declarations(defaults).first else defaults
        ThemeResolver.splitDeclarations(body).filter { it.trimStart().startsWith("--") }
            .takeIf { it.isNotEmpty() }?.joinToString(";", "ha-card{", ";}")
    }

    /** Only custom properties join the local cascade. The full sheet parser owns the surface and its layers. */
    fun withProperties(css: String?): String? {
        val prefix = properties ?: return css
        return if (css.isNullOrEmpty()) prefix else prefix + css
    }

    private val cache by lazy {
        object : LinkedHashMap<Map<String, String>, ResolvedTheme>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Map<String, String>, ResolvedTheme>?) = size > 32
        }
    }

    /** Keys contain only the inputs this sheet reads. Unrelated changes do not allocate a key or touch the cache. */
    fun resolve(own: Map<String, String>, around: Map<String, String>, live: CssVariables?): ResolvedTheme {
        if (live == null && own.keys.none { it in names } && around.keys.none { it in names }) return base
        var inputs: MutableMap<String, String>? = null
        for (name in names) {
            val value = own[name] ?: (if (live == null) around[name] else live.local(name)) ?: continue
            if (value == base.elementInputs[name]) continue
            if (inputs == null) inputs = mutableMapOf()
            inputs[name] = value
        }
        val key = inputs ?: return base
        return synchronized(cache) { cache[key] ?: derive(key).also { cache[key] = it } }
    }

    private fun derive(inputs: Map<String, String>): ResolvedTheme {
        val scope = CssVariables(base.elementInputs, inputs)
        val mod = parse(raw, scope, base.vars) { it in scope }
        if (mod == base.cardMod) return base
        val cardEm = mod.surfaceFontSize(base) ?: base.em
        val surface = SheetSurface(mod, base.vars, base.dark, cardEm / CssLength.HA_ROOT_FONT_PX, base.primaryTextColor)
        return base.copy(
            cardMod = mod, cardShape = emptyMap(),
            cardBackgroundColor = surface.background, cardBackgroundLayers = surface.layers,
            cardBorderWidthDp = surface.width, cardBorderColor = surface.borderColor,
            cardBorderRadiusDp = surface.radius, cardBorderRadiusCss = surface.radiusCss,
            cardBorderDrawnDp = surface.borderDrawnDp, cardBorderInitial = surface.borderInitial,
            cardBorderUsesInk = surface.borderUsesInk,
        )
    }

    companion object {
        fun parse(raw: String, scope: Map<String, String>, vars: Map<String, String>, has: (String) -> Boolean): CardModStyle {
            val sheet = CardModUnset.inSheet(raw, has)
            val filled = CssColorFrom.fillIn(ThemeResolver.resolveValue(sheet, scope, 0))
            return ThemeResolver.parseCardMod(mapOf("card-mod-card" to filled), vars)
        }
    }
}

/** An `em` of `ha-card`'s own surface: per-card `card_mod`, else theme `card-mod-card` (unless `button-card` wins), else [ResolvedTheme.em]. */
internal val ResolvedTheme.cardEm: Float
    get() = cardSurfaceFontSize ?: cardMod.surfaceFontSize(this) ?: em

/** HA's CSS `body` font size in px (`--ha-font-size-m` / `--ha-font-size-scale` only, never Vitro's `--vitro-font-scale`). */
internal fun haBodyFontPx(vars: Map<String, String>): Float {
    val px = vars["ha-font-size-m"]?.let { CssRadiusReader.length(it, CssLength.HA_ROOT_FONT_PX) } ?: Float.NaN
    val scale = if (px.isFinite() && px > 0f) (px / CssLength.HA_ROOT_FONT_PX) else ThemeResolver.haFontScale(vars)
    return CssLength.HA_ROOT_FONT_PX * scale.coerceIn(0.7f, 2.2f)
}

/** The theme's own corners (including `card-mod-card` `em` radii) where they're in `em` and `ha-card`'s text is [emDp] CSS px. */
internal fun ResolvedTheme.radiusWithEm(emDp: Float): Float {
    cardMod.emRadiusCss?.let { return CssRadiusReader.fixed(it, emDp / CssLength.HA_ROOT_FONT_PX) ?: cardBorderRadiusDp }
    if (cardMod.borderRadiusDp != null || cardMod.borderRadiusCss != null) return cardBorderRadiusDp
    val raw = if (SHAPE_RADIUS in cardShape) cardShape[SHAPE_RADIUS] else vars[SHAPE_RADIUS]
    return raw?.takeIf(::hasEmUnit)?.let { CssRadiusReader.fixed(it, emDp / CssLength.HA_ROOT_FONT_PX) } ?: cardBorderRadiusDp
}

/** The theme's own border width (including `card-mod-card` `em` widths) where it's in `em` and `ha-card`'s text is [emDp] CSS px. */
internal fun ResolvedTheme.widthWithEm(emDp: Float): Float {
    cardMod.emBorderWidthCss?.let { return uniformBorderWidthDp(it, emDp) ?: cardBorderWidthDp }
    if (cardMod.borderWidthDp != null) return cardBorderWidthDp
    val raw = if (SHAPE_WIDTH in cardShape) cardShape[SHAPE_WIDTH] else vars[SHAPE_WIDTH]
    return raw?.takeIf(::hasEmUnit)?.let { uniformBorderWidthDp(it, emDp) } ?: cardBorderWidthDp
}

/**
 * This theme with `ha-card`'s own font size [emDp] (from `card_mod`), recomputing theme corner radius and border width
 * when written in `em`. Returns `this` when [emDp] already matches [ResolvedTheme.cardEm].
 */
internal fun ResolvedTheme.withCardEm(emDp: Float): ResolvedTheme =
    if (emDp == cardEm) this else copy(cardSurfaceFontSize = emDp, cardBorderRadiusDp = radiusWithEm(emDp), cardBorderWidthDp = widthWithEm(emDp))

/** Clears any card-specific `em` override (`cardTextSize`, `cardSurfaceFontSize`) when sizing for another card type. */
internal fun ResolvedTheme.resetCardSizes(scale: Float): ResolvedTheme {
    if (cardTextSize == null && cardSurfaceFontSize == null) return if (scale == fontScale) this else copy(fontScale = scale)
    val emDp = cardMod.surfaceEm ?: (CssLength.HA_ROOT_FONT_PX * pageScale)
    return copy(fontScale = scale, cardTextSize = null, cardSurfaceFontSize = null, cardBorderRadiusDp = radiusWithEm(emDp), cardBorderWidthDp = widthWithEm(emDp))
}
