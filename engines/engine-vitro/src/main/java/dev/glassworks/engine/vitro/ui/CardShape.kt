/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Color
import dev.glassworks.engine.vitro.cards.CssCorners
import dev.glassworks.engine.vitro.theme.CssBackground
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.theme.CssRadiusReader
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.CssVariables
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.theme.borderSpecUsesInk
import dev.glassworks.engine.vitro.theme.cardEm
import dev.glassworks.engine.vitro.theme.hasEmUnit
import dev.glassworks.engine.vitro.theme.isBorderMathFunction
import dev.glassworks.engine.vitro.theme.withCardEm
import java.util.Locale

/**
 * The variables `ha-card` draws its surface with (ha-card.ts, the same on frontend 20260930.5, 20261028.8 and 20261125.5),
 * set on a card or on one around it instead of by the theme: `ha-card { --ha-card-background: #4e4b4b10; }` in a card_mod.
 */
internal object CardShape {
    const val BACKGROUND = "ha-card-background"
    const val RADIUS = "ha-card-border-radius"
    const val WIDTH = "ha-card-border-width"
    const val COLOR = "ha-card-border-color"
    const val SHADOW = "ha-card-box-shadow"
    private const val FILL = "card-background-color"
    private const val DIVIDER = "divider-color"
    val NAMES = listOf(BACKGROUND, RADIUS, WIDTH, COLOR, SHADOW, FILL, DIVIDER)

    /** The card's declarations take priority over those passed down by live stacks. */
    fun styled(scope: CardScope, own: Map<String, String>, live: CssVariables?, emDp: Float? = null): ResolvedTheme {
        val sheetBase = scope.theme.sheet?.resolve(own, scope.cardVars, live)?.withCardShape(scope.theme.cardShape) ?: scope.theme
        val shape = if (own.isEmpty() && live == null) emptyMap() else buildMap {
            for (key in NAMES) {
                val value = own[key] ?: live?.shape(key, sheetBase) ?: continue
                put(key, value)
            }
        }
        val needsEm = emDp != null && emDp != sheetBase.cardEm && (
            sheetBase.cardMod.emRadiusCss != null ||
                sheetBase.cardMod.emBorderWidthCss != null ||
                (sheetBase.cardMod.borderRadiusDp == null && hasEmUnit(sheetBase.vars[RADIUS])) ||
                (sheetBase.cardMod.borderWidthDp == null && hasEmUnit(sheetBase.vars[WIDTH])) ||
                hasEmUnit(sheetBase.cardBorderRadiusCss) ||
                sheetBase.cardShape.values.any(::hasEmUnit) ||
                shape.values.any(::hasEmUnit)
            )
        val base = if (emDp == null || !needsEm) sheetBase else {
            val shifted = sheetBase.withCardEm(emDp)
            if (sheetBase.cardShape.isEmpty()) shifted
            else derive(shifted.copy(cardShape = emptyMap()), sheetBase.cardShape)
        }
        val styled = if (shape.isEmpty()) base else base.withCardShape(shape)
        if (!styled.cardBorderUsesInk) return styled
        val ink = borderInk(scope, own, live, styled)
        return if (ink == styled.cardBorderColor) styled else styled.copy(cardBorderColor = ink)
    }

    /** [styled], preserving [current] or [initial] identity when the resolved theme matches either. */
    fun styledForCard(
        scope: CardScope,
        own: Map<String, String>,
        live: CssVariables?,
        current: ResolvedTheme,
        initial: ResolvedTheme,
        emDp: Float? = null,
    ): ResolvedTheme = when (val resolved = styled(scope, own, live, emDp)) {
        current -> current
        initial -> initial
        else -> resolved
    }

    /** The card's current CSS text color for `currentcolor` / empty / invalid border colors (#5443). */
    internal fun borderInk(scope: CardScope, own: Map<String, String>, live: CssVariables?, theme: ResolvedTheme): Int {
        scope.surfaceColor?.let { return it }
        val primary = "primary-text-color"
        val local = own[primary] ?: if (live != null) live.local(primary) else scope.cardVars[primary]
        if (local != null) {
            val trimmed = local.trim()
            val resolved = if (CssVarCalls.contains(trimmed)) {
                val vars: Map<String, String> = live ?: CssVariables(theme.elementInputs, CssVariables.cascade(theme.elementInputs, scope.cardVars + own))
                ThemeResolver.resolveValue(trimmed, vars, 0).trim()
            } else trimmed
            return resolved.takeIf { it.isNotEmpty() && !it.equals("initial", ignoreCase = true) && !CssVarCalls.contains(it) }
                ?.let(CssColors::parse)
                ?: scope.hostInk?.invoke() ?: theme.hostText
        }
        return if (scope.hostInk != null && primary in theme.themeDeclared && CssColors.parse(theme.vars[primary].orEmpty()) == null) {
            scope.hostInk?.invoke() ?: theme.hostText
        } else theme.primaryTextColor
    }

    /** What a stack that is a panel view's one card gives its cards back from the view (hui-stack-card.ts `:host([ispanel]) #root`). */
    val RESTORED = setOf(RADIUS, WIDTH, SHADOW)

    /**
     * Those of a card's own variables [own] that hold as it's built. A template's answer comes later, and the card's surface
     * takes it then ([CardSurface.applyStyleCss]): a line with a `{{ }}` waits for it, and so does every line of a style with
     * a `{% %}`, which may leave any of them out. [css] is the style as written, asked for only when [own] has one of [names].
     */
    fun settled(own: Map<String, String>, names: Collection<String> = NAMES, css: () -> String?): Map<String, String> {
        if (own.isEmpty()) return own
        val shape = own.filterKeys { it in names }
        val style = if (shape.isEmpty()) return shape else css().orEmpty()
        return when {
            "{%" in style -> emptyMap()
            "{{" !in style -> shape
            else -> shape.filterKeys { name -> !Regex("--$name\\s*:[^;{}]*\\{\\{").containsMatchIn(style) }
        }
    }

    /** [theme] with [own], some of [NAMES], over what it already has. */
    fun derive(theme: ResolvedTheme, own: Map<String, String>): ResolvedTheme {
        var out = theme.copy(cardShape = theme.cardShape + own)
        // A property wins over the variable: a theme's own card_mod style sets some for every card.
        val mod = theme.cardMod
        // [use] gets null when the variable is unset/reset (use HA's var() fallback), or "" when explicitly empty (use CSS initial).
        fun value(name: String, fallback: String? = null, use: (String?) -> Unit) {
            if (name !in own && (fallback == null || fallback !in own)) return
            // ha-card.ts reads the fallback on this element. A renderer default in theme.vars
            // isn't a declaration of --ha-card-background on the page.
            fun specified(key: String) = out.cardShape[key]?.trim()?.takeUnless {
                it.equals("initial", ignoreCase = true) || CssVarCalls.contains(it)
            }
            if (name !in out.cardShape && name in theme.themeDeclared && name in theme.vars) return
            val v = specified(name) ?: when {
                fallback == null || fallback !in out.cardShape -> return use(null)
                // Both variables are missing. ha-card.ts supplies literal defaults here.
                fallback == FILL -> specified(fallback) ?: "white"
                else -> specified(fallback) ?: "#e0e0e0"
            }
            // Empty is a valid substitution, unlike a missing variable. The property then takes its initial value.
            if (v.isEmpty() && fallback != null) use(if (name == BACKGROUND) "transparent" else "currentcolor")
            else if (v.lowercase(Locale.ROOT) !in KEPT_WORDS) use(v)
        }
        value(BACKGROUND, FILL) { v ->
            if (mod.backgroundColor != null || mod.backgroundGradient != null || mod.backgroundLayers != null) return@value
            if (v == null) out = out.copy(cardBackgroundColor = theme.color("card-background-color"), cardBackgroundLayers = null)
            else background(v, theme)?.let { (color, layers) -> out = out.copy(cardBackgroundColor = color, cardBackgroundLayers = layers) }
        }
        value(RADIUS) { v ->
            if (mod.borderRadiusDp == null && mod.borderRadiusCss == null) {
                if (v != null && v.isEmpty()) {
                    // Empty `--ha-card-border-radius: ;` substitutes invalid at computed-value time -> CSS initial `0px`.
                    out = out.copy(cardBorderRadiusDp = 0f, cardBorderRadiusCss = null)
                } else {
                    val corners = CssCorners.parse(v ?: "12px", theme.cardEm) ?: return@value
                    out = out.copy(cardBorderRadiusDp = corners.even ?: theme.cardBorderRadiusDp, cardBorderRadiusCss = v?.takeIf { corners.even == null })
                }
            }
        }
        value(WIDTH) { v ->
            if (mod.borderWidthDp != null) return@value
            // What sits on the border runs out by `calc(-1 * var(--ha-card-border-width))`, which is nothing without a length.
            val word = v?.let { BORDER_WORDS[it.lowercase(Locale.ROOT)] }
            val length = when {
                v == null -> 1f
                v.isEmpty() -> -1f // Empty `--ha-card-border-width: ;` -> CSS initial `medium` (3 px in layout and drawing).
                word != null -> null
                else -> length(v, invalid = -1f, em = theme.cardEm) ?: return@value
            }
            out = if (length != null && length >= 0f) out.copy(cardBorderWidthDp = length, cardBorderDrawnDp = null, cardBorderInitial = false)
            else out.copy(cardBorderWidthDp = 0f, cardBorderDrawnDp = word ?: MEDIUM, cardBorderInitial = word == null)
        }
        value(COLOR, DIVIDER) { v ->
            if (mod.borderColor != null) return@value
            if (v == null) {
                val fallbackInk = borderSpecUsesInk(theme.vars[DIVIDER])
                out = out.copy(
                    cardBorderColor = if (fallbackInk) theme.primaryTextColor else theme.dividerColor,
                    cardBorderUsesInk = fallbackInk,
                )
            } else {
                val parsed = if (quoted(v) || v.equals("currentcolor", true)) null else CssColors.parse(v)
                if (parsed == null && !quoted(v) && !v.equals("currentcolor", true) && '(' in v) return@value
                val usesInk = parsed == null
                out = out.copy(cardBorderColor = parsed ?: theme.primaryTextColor, cardBorderUsesInk = usesInk)
            }
        }
        value(SHADOW) { v ->
            val css = if (v.isNullOrEmpty() || !shadow(v)) "none" else v
            out = out.copy(cardShadowCss = css, cardElevationDp = ThemeResolver.parseBoxShadowElevationDp(css))
        }
        return out
    }

    /**
     * A `background` as a color and the gradients over it; null when Vitro can't read it, which leaves the theme's. One the
     * browser can't read either is no background at all: the variable was there, so the fallback isn't used.
     */
    private fun background(v: String, theme: ResolvedTheme): Pair<Int, CssBackground?>? {
        if (quoted(v) || v.equals("none", ignoreCase = true)) return Color.TRANSPARENT to null
        val lower = v.lowercase(Locale.ROOT)
        if ("gradient(" in lower) return CssBackground.parse(v)?.let { (it.color ?: Color.TRANSPARENT) to it }
        if ("url(" in lower || "image-set(" in lower) return null
        val color = color(v, invalid = null, theme) ?: if ('(' in v) return null else v.split(SPACE).firstNotNullOfOrNull(CssColors::parse)
        return (color ?: Color.TRANSPARENT) to null
    }

    /** [v] as a color; [invalid] when the browser can't read it, null when it's a function only Vitro can't. */
    private fun color(v: String, invalid: Int?, theme: ResolvedTheme): Int? = when {
        quoted(v) -> invalid
        v.equals("currentcolor", ignoreCase = true) -> theme.primaryTextColor
        else -> CssColors.parse(v) ?: if ('(' in v) null else invalid
    }

    /** [v] in CSS px; [invalid] when the browser can't read it, null when only Vitro can't (`50%`, `2vw`, sides that differ). */
    private fun length(v: String, invalid: Float, em: Float): Float? {
        if (quoted(v)) return invalid
        CssLength.parseBox(v, allowPercent = false)?.toDp(emFontDp = em)?.let { sides -> return sides[0].takeIf { s -> sides.all { it == s } } }
        if (isBorderMathFunction(v.lowercase(Locale.ROOT))) return CssRadiusReader.length(v, em)?.takeIf { it.isFinite() && '%' !in v }?.coerceAtLeast(0f)
        return if ('(' in v || '/' in v || OTHER_LENGTH.containsMatchIn(v)) null else invalid
    }

    /** A `box-shadow` has at least its two offsets. */
    private fun shadow(v: String): Boolean = !quoted(v) && v.any(Char::isDigit)

    private fun quoted(v: String) = v.startsWith('"') || v.startsWith('\'')

    private val KEPT_WORDS = setOf("inherit", "unset", "revert", "revert-layer")

    /** `border-width: medium`, which is also what an invalid value comes to. */
    private const val MEDIUM = 3f
    private val BORDER_WORDS = mapOf("thin" to 1f, "medium" to MEDIUM, "thick" to 5f)
    private val SPACE = Regex("""\s+""")
    private val OTHER_LENGTH = Regex("""\d(%|[a-z])""", RegexOption.IGNORE_CASE)
}

/**
 * This theme with the shape [own] gives a card, some of [CardShape.NAMES]: the theme itself when that's what it has already,
 * and one theme for all the cards of a view that set the same.
 */
internal fun ResolvedTheme.withCardShape(own: Map<String, String>): ResolvedTheme {
    if (own.isEmpty() || own.all { (name, value) -> cardShape[name] == value }) return this
    return synchronized(shapes) { shapes[own] ?: CardShape.derive(this, own).also { shapes[own] = it } }
}
