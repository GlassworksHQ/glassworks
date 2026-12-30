/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.SpannableString
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.theme.CssRadiusReader
import dev.glassworks.engine.vitro.theme.CssVariables
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.styleVars
import dev.glassworks.ui.Inter
import java.util.Locale

/**
 * What `var(--[name])` gives in this card, or null when nothing sets it: a `card_mod` on the card or on one around it,
 * else the theme ([styleVars]). HA's cards read these with a default of their own, which stays the caller's.
 */
internal fun VitroCardContext.cssVar(name: String): String? = cssVar(name, null)

/** [cssVar], with what a template answered for it since the card was built, if it did. */
internal fun VitroCardContext.cssVar(name: String, answered: String?): String? {
    val set = answered ?: cardVars[name] ?: theme.vars[name] ?: return null
    val value = if (CssVarCalls.contains(set)) ThemeResolver.resolveValue(set, styleVars(), 0).trim() else set.trim()
    return value.takeIf { it.isNotEmpty() && it.lowercase(Locale.ROOT) !in KEYWORDS }
}

/** [cssVar] as a color, or null when it isn't one. `red` is the browser's here, not the one of Home Assistant's color options. */
internal fun VitroCardContext.cssVarColor(name: String, answered: String? = null): Int? = cssVar(name, answered)?.let(CssColors::parse)

/** What `var(--[name])` gives in [this] theme (including HA's root defaults via [ResolvedTheme.pageVar]), or null when unset or a CSS-wide keyword. */
internal fun ResolvedTheme.cssVar(name: String): String? {
    val set = vars[name] ?: pageVar(name) ?: return null
    val value = if ("var(" in set) ThemeResolver.resolveValue(set, CssVariables.page(vars, this), 0).trim() else set.trim()
    return value.takeIf { it.isNotEmpty() && it.lowercase(Locale.ROOT) !in KEYWORDS }
}

/** A CSS number (unitless), plain or `calc(...)` (e.g. `line-height: calc(1.8)`). */
private fun cssNumber(v: String): Float? {
    val t = v.trim().lowercase(Locale.ROOT)
    if (t.startsWith("calc(") && t.endsWith(")")) {
        return MarkdownCalc(t.substring(5, t.length - 1), 0f).parseNumber()?.takeIf { it.isFinite() }
    }
    return t.toFloatOrNull()?.takeIf { it.isFinite() }
}

private fun normalizeCalc(trimmed: String): String =
    if (trimmed.startsWith("calc(", ignoreCase = true)) "calc" + trimmed.replace("calc(", "(", ignoreCase = true) else trimmed

/**
 * Parses a CSS font-size or line-height length ([value]) in CSS px, with `em` and `%` relative to [em] and `rem`
 * relative to HA's 14 px root (`MdCascade.length` for `calc()`, including nested `calc()`, and [CssLength.parse]
 * otherwise). Returns null for keywords, invalid values, or negative lengths.
 */
internal fun parseCssFontLength(value: String, em: Float): Float? {
    val trimmed = value.trim()
    if (trimmed.isEmpty() || trimmed.lowercase(Locale.ROOT) in KEYWORDS) return null
    // HA's own sizes are a calc() themselves, so one in a theme's calc() is nested: there it's only parentheses.
    val px = if (trimmed.startsWith("calc(", ignoreCase = true)) {
        MdCascade.length(normalizeCalc(trimmed), em, em)
    } else {
        CssLength.parse(trimmed)?.toDp(em, em)
    }
    return px?.takeIf { it >= 0f && it.isFinite() }
}

/**
 * Parses a CSS `line-height` value in CSS px: a positive unitless number (including `calc(1.8)`) multiplies
 * [ownSizeCss] (CSS inherits the factor), while a length, percentage, or `calc()` length resolves against
 * [inheritedSizeCss] (CSS inherits the computed length).
 */
internal fun parseCssLineHeightPx(raw: String?, inheritedSizeCss: Float, ownSizeCss: Float = inheritedSizeCss): Float? {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() && it.lowercase(Locale.ROOT) !in KEYWORDS } ?: return null
    return cssNumber(normalizeCalc(value))?.takeIf { it > 0f }?.let { it * ownSizeCss }
        ?: parseCssFontLength(value, inheritedSizeCss)?.takeIf { it > 0f }
}

/** Parses a CSS `font-weight` (`1..1000` or standard CSS keyword), or null when invalid so CSS inherits. */
internal fun parseCssFontWeight(raw: String?): Int? {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return when (value.lowercase(Locale.ROOT)) {
        "normal" -> 400
        "bold", "bolder" -> 700
        "lighter" -> 100
        else -> value.toFloatOrNull()?.takeIf { it in 1f..1000f }?.toInt()
    }
}

/**
 * [cssVar] as a font size in CSS px, or null when it isn't a length: `em` and `%` are of [parent], the size of the text
 * around it. The dashboard's font scale is only in HA's own `--ha-font-size-*`, so it's taken out here: texts add it.
 * `0px` is a size too: the text takes no room.
 */
internal fun VitroCardContext.cssVarFontSize(name: String, parent: Float = 14f, answered: String? = null): Float? =
    fontPx(name, parent * theme.fontScale, answered)?.let { it / theme.fontScale }

private fun VitroCardContext.fontPx(name: String, em: Float, answered: String?): Float? {
    val value = cssVar(name, answered) ?: return null
    return parseCssFontLength(value, em)
}

/**
 * `ha-tile-info`'s two lines as `--ha-tile-info-primary-*` and `--ha-tile-info-secondary-*` set them, else as HA does:
 * 14 px / 500 on 1.6 over 12 px / 400 on 1.2, in the primary text color. Sizes and lines are CSS px before the
 * dashboard's font scale. Mushroom templates use ha-tile-info too. Other Mushroom cards use mushroom-state-info
 * with its own sizes and weights.
 */
internal class TileInfoStyle(
    private val ctx: VitroCardContext,
    private val own: Boolean = true,
    mushroom: MushroomSizes? = null,
    plainTile: Boolean = false,
) {
    /** [ha]: the line's height is HA's own for its size, which is what a card's places are worked out with. */
    class Line(val size: Float, val weight: Int, val line: Float, val spacingEm: Float, val color: Int, val ha: Boolean = true) {
        /** [text]'s line box in GeckoView's app units, [ratio] times its size unless a theme sets it. */
        fun boxAu(text: TextView, ratio: Float, dp: Float): Int =
            GeckoSnap.au((if (ha || size == 0f) ratio else line / size) * text.textSize, dp)
    }

    class Lines(val theme: ResolvedTheme, val primary: Line, val secondary: Line)

    val primary: Line
    val secondary: Line

    init {
        // A local color can follow a live template, or inherit the surrounding card's ink.
        val build = ctx.scope.build.takeIf { plainTile && ctx.cardVars.isEmpty() && ctx.scope.colors == null && ctx.scope.hostInk == null }
        val cached = build?.tileLines?.takeIf { it.theme === ctx.theme }
        primary = cached?.primary ?: mushroom?.primary
            ?: line("ha-tile-info-primary", PageSize.M, PageWeight.MEDIUM, "ha-line-height-normal", if (own) 22.4f else 20f, 0.1f)
        secondary = cached?.secondary ?: mushroom?.secondary
            ?: line("ha-tile-info-secondary", PageSize.S, PageWeight.NORMAL, "ha-line-height-condensed", if (own) 14.4f else 16f, 0.4f)
        if (build != null && cached == null) build.tileLines = Lines(ctx.theme, primary, secondary)
    }

    fun follow(first: TextView, second: TextView) {
        if (!own) return
        ctx.onColors(first) { first.setTextColor(color("ha-tile-info-primary-color")) }
        ctx.onColors(second) { second.setTextColor(color("ha-tile-info-secondary-color")) }
    }

    private fun color(name: String) = ctx.componentInk(name) ?: ctx.primaryInk

    private fun line(name: String, size: PageSize, weight: PageWeight, pageHeight: String, height: Float, spacing: Float): Line {
        if (!own) return Line(size.css, weight.css, height, spacing / size.css, ctx.theme.primaryTextColor)
        val px = ctx.cssVarFontSize("$name-font-size") ?: ctx.pageSize(size)
        val line = ctx.cssVarLine("$name-line-height", px) ?: ctx.cssVarLine(pageHeight, px)
        return Line(
            px,
            ctx.cssVar("$name-font-weight")?.let(ThemeResolver::parseFontWeight) ?: ctx.pageWeight(weight),
            line ?: if (px == size.css) height else px * (height / size.css),
            ctx.spacingEm(ctx.cssVarLength("$name-letter-spacing", px) ?: spacing, px),
            color("$name-color"),
            ha = line == null,
        )
    }
}

/**
 * Home Assistant's own text sizes and weights (`resources/theme/typography.globals.ts`), which a theme can set for the whole page. A card
 * asks as it's built, not as it lays out.
 */
internal enum class PageSize(val variable: String, val css: Float) {
    XS("ha-font-size-xs", 10f),
    S("ha-font-size-s", 12f),
    M("ha-font-size-m", 14f),
    L("ha-font-size-l", 16f),
    XL("ha-font-size-xl", 20f),
    XXL("ha-font-size-2xl", 24f),
    XXXL("ha-font-size-3xl", 28f),
    XXXXL("ha-font-size-4xl", 32f),
    XXXXXL("ha-font-size-5xl", 40f),
}

/** The entity card's value, CSS px. Its unit is [PageSize.L]. */
internal const val ENTITY_VALUE_PX = 28f

internal enum class PageWeight(val variable: String, val css: Int) {
    NORMAL("ha-font-weight-normal", Inter.REGULAR), MEDIUM("ha-font-weight-medium", Inter.MEDIUM), BOLD("ha-font-weight-bold", Inter.BOLD),
}

/**
 * HA computes each default from its own size and the page's --ha-font-size-scale.
 * An explicit length replaces that calculation. Relative page sizes use the 14 px root.
 * The separate Vitro multiplier applies once to either result.
 */
internal fun VitroCardContext.pageCssPx(size: PageSize, answered: String? = null): Float {
    val px = fontPx(size.variable, 14f, answered) ?: (size.css * theme.haFontScale)
    return (px * theme.vitroFontScale).coerceAtMost(LARGEST)
}

/** The same on Home Assistant's page itself, for what no card holds: a toast. */
internal fun dev.glassworks.engine.vitro.theme.ResolvedTheme.pageCssPx(size: PageSize): Float =
    ((vars[size.variable]?.let { parseCssFontLength(it, 14f) } ?: (size.css * haFontScale)) * vitroFontScale).coerceAtMost(LARGEST)

/** Callers using scaledSp or cssText still apply the legacy multiplier themselves. */
internal fun VitroCardContext.pageSize(size: PageSize): Float =
    beforeScale(pageCssPx(size), size.css)

/** Fixed px and rem lengths follow Vitro's multiplier alone. */
internal fun VitroCardContext.fixedTextSize(cssPx: Float): Float =
    beforeScale(cssPx * theme.vitroFontScale, cssPx)

private fun VitroCardContext.beforeScale(px: Float, base: Float): Float {
    val size = px / theme.fontScale
    // Preserve exact default metrics when multiplying and dividing by the same scale.
    return if (kotlin.math.abs(size - base) < 0.001f) base else size
}

/** [weight] as the card or the theme sets it, else Home Assistant's. */
internal fun VitroCardContext.pageWeight(weight: PageWeight): Int {
    val value = cssVar(weight.variable) ?: return weight.css
    val number = value.toFloatOrNull()
    if (number != null && number !in 1f..1000f) return weight.css
    return ThemeResolver.parseFontWeight(value) ?: weight.css
}

/**
 * [cssVar] as a box's width or height in CSS px, or null for HA's own: nothing sets it, or it's no length that Vitro reads,
 * which the log says once.
 */
internal fun VitroCardContext.cssVarSize(name: String): Float? {
    val value = cssVar(name) ?: return null
    val reader = CssRadiusReader(value, CssLength.HA_ROOT_FONT_PX * theme.fontScale)
    val size = reader.read()?.singleOrNull()?.takeIf { !reader.unread && !it.isPercent }?.amount?.coerceAtMost(LARGEST)
    if (size == null) UnreadCss.note(name, value)
    return size
}

/** No switch, slider or title is larger, CSS px. */
private const val LARGEST = 200f

/** [cssVar] as a `line-height` in CSS px before the font scale: a number or a length, for text of [size]. */
internal fun VitroCardContext.cssVarLine(name: String, size: Float): Float? =
    parseCssLineHeightPx(cssVar(name), size * theme.fontScale)?.div(theme.fontScale)

/** [cssVar] as a length in CSS px as drawn, negative too; `em` is of a text of [size], which the font scale makes larger. */
private fun VitroCardContext.cssVarLength(name: String, size: Float): Float? =
    CssLength.parse(cssVar(name), allowNegative = true, allowPercent = false)?.toDp(emFontDp = size * theme.fontScale)?.takeIf { it.isFinite() }

/** A `letter-spacing` of [px] CSS px in em of a text of [size]: the font scale makes the text larger, and not the spacing. */
internal fun VitroCardContext.spacingEm(px: Float, size: Float): Float = if (size > 0f) px / (size * theme.fontScale) else 0f

/**
 * This context for a card's title, whose font `ha-card` reads from `--ha-card-header-font-family` (the card's own by
 * default). The calendar card's title doesn't.
 */
internal fun VitroCardContext.headerText(): VitroCardContext {
    // A template that hasn't answered, or leaves the line out, sets nothing: the theme's.
    val family = cssVar(HEADER_FONT) ?: theme.vars[HEADER_FONT]?.trim()?.takeIf { it.isNotEmpty() && it.lowercase(Locale.ROOT) !in KEYWORDS }
    val scope = family?.let(scope::withFontFamily) ?: return this
    return if (scope === this.scope) this else VitroCardContext(session, scope)
}

/**
 * The size of a card's title in CSS px, before the dashboard's font scale: `ha-card`'s `--ha-card-header-font-size`, then
 * `--ha-font-size-2xl`, which is 24 px unless a theme sets it. No larger than [LARGEST], whatever a theme says.
 */
internal fun VitroCardContext.titleSize(): Float {
    val now = scope.title.vars
    if (scope.title.sizeOf?.let { it.first === cardVars && it.second === now } != true) {
        scope.title.sizeOf = cardVars to now
        val px = fontPx(HEADER_SIZE, 14f * theme.fontScale, now[HEADER_SIZE])?.coerceAtMost(LARGEST)
            ?: pageCssPx(PageSize.XXL, now[LARGE_SIZE])
        scope.title.sizeCss = beforeScale(px, TITLE_SIZE)
    }
    return scope.title.sizeCss
}

/** A card's title's color, `--ha-card-header-color`, or [own]. */
internal fun VitroCardContext.titleColor(own: Int = primaryInk): Int =
    scope.title.vars[HEADER_COLOR]?.let { cssVarColor(HEADER_COLOR, it) } ?: componentInk(HEADER_COLOR) ?: own

private const val TITLE_SIZE = 24f
private const val HEADER_FONT = "ha-card-header-font-family"
private const val HEADER_SIZE = "ha-card-header-font-size"
private const val LARGE_SIZE = "ha-font-size-2xl"
private const val HEADER_COLOR = "ha-card-header-color"
private val HEADER = setOf(HEADER_FONT, HEADER_SIZE, LARGE_SIZE, HEADER_COLOR)

/** The tag of what is its card's title ([headerText]), the icon in it too, for [retitle] to find it by. */
internal val CARD_TITLE = Any()

/** The same for a title that doesn't take `--ha-card-header-font-family`: the calendar's. */
internal val CARD_TITLE_IN_ITS_FONT = Any()

/**
 * The card's title in the font, size and color its card_mod's variables [own] give it now, which a template sets, changes or drops. True
 * when its line changed. What counts the title's height asks for [titleSize] as it lays out, and gets the new one.
 */
internal fun CardSurface.retitle(ctx: VitroCardContext, own: Map<String, String>, before: Map<String, String>): Boolean {
    if (HEADER.all { own[it] == before[it] }) return false
    val old = ctx.titleSize()
    ctx.scope.title.vars = own.filterKeys { it in HEADER }
    val size = ctx.titleSize()
    val scoped = if (HEADER_FONT !in own) ctx else VitroCardContext(ctx.session, ctx.scope.forChild(ctx.cardVars + (HEADER_FONT to own.getValue(HEADER_FONT)), ctx.cardLayout))
    val face = VitroFonts.typeface(scoped.headerText().context, Inter.REGULAR, size)
    var changed = false
    fun visit(v: View) {
        val title = v.tag === CARD_TITLE || v.tag === CARD_TITLE_IN_ITS_FONT
        if (title && v is MdiIconView) v.tintColor = ctx.titleColor(ctx.scope.title.colorBefore ?: v.tintColor.also { ctx.scope.title.colorBefore = it })
        if (title && v is TextView) {
            v.setTextColor(ctx.titleColor(ctx.scope.title.colorBefore ?: v.currentTextColor.also { ctx.scope.title.colorBefore = it }))
            val newFace = v.tag === CARD_TITLE && v.typeface !== face
            if (newFace) v.cssTypeface = face
            if (size != old) {
                val px = if (old > 0f) v.textSize * size / old else ctx.scaledSp(size) * ctx.dp
                v.setTextSize(TypedValue.COMPLEX_UNIT_PX, px)
            }
            if (newFace || size != old) {
                changed = true
                // The line box is made from the font's own measures.
                val text = SpannableString(v.text)
                val boxes = text.getSpans(0, text.length, CssLineBoxSpan::class.java)
                if (boxes.isNotEmpty()) {
                    boxes.forEach(text::removeSpan)
                    v.text = text
                    lineBox(ctx, v, size, 1.2f, gecko = true)
                }
            }
        }
        // The cards inside have titles of their own.
        if (v is ViewGroup) for (i in 0 until v.childCount) v.getChildAt(i).let { if (it !is CardSurface) visit(it) }
    }
    visit(this)
    return changed
}

/** What a variable can hold that gives the text around it back. */
private val KEYWORDS = setOf("inherit", "initial", "unset", "revert", "revert-layer")
