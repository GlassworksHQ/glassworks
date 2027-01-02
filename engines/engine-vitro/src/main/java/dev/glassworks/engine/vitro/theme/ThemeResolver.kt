/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.cards.CssSelector
import dev.glassworks.engine.vitro.model.text
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Background description parsed from HA's `lovelace-background` / `ha-panel-background` / `primary-background-color`. */
sealed class ThemeBackground {
    data class Solid(val color: Int) : ThemeBackground()
    /** CSS `linear-gradient(...)`: the angle plus every parsed color stop, in order. */
    data class LinearGradient(val angleDeg: Float, val colors: IntArray, val stops: List<CssBackground.Stop>? = null, val fixed: Boolean = false) : ThemeBackground()
    /** CSS `radial-gradient(...)`: every parsed color stop, center to edge. Shape and position keywords are ignored. */
    data class RadialGradient(val colors: IntArray, val fixed: Boolean = false) : ThemeBackground()
    data class ImageUrl(val url: String, val fallbackColor: Int, val style: ViewImageBackground = ViewImageBackground(url, fallbackColor)) : ThemeBackground()
    /** Several layers (gradients and/or pictures), or a radial one with a size or position: painted as the browser stacks them. */
    data class Layers(val css: CssBackground, val fallbackColor: Int) : ThemeBackground()

    /** True when at least one drawable layer scrolls with the view's content (#4423). */
    val hasScrollingLayers: Boolean get() = when (this) {
        is Solid -> false
        is LinearGradient -> !fixed
        is RadialGradient -> !fixed
        is ImageUrl -> !style.fixed
        is Layers -> css.splitByAttachment().second != null
    }
}

/** CSS box insets (in dp), matching 1/2/3/4-value shorthand and per-side properties. */
data class EdgeInsetsDp(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

/** Parsed container-level `card-mod` styles that Vitro can apply natively without a browser. */
data class CardModStyle(
    val backgroundColor: Int? = null,
    val borderRadiusDp: Float? = null,
    val borderWidthDp: Float? = null,
    val borderColor: Int? = null,
    val opacity: Float? = null,
    val blurRadiusDp: Float? = null,
    /** True when the theme contains deep Shadow-DOM / keyframe selectors Vitro cannot mirror natively. */
    val hasComplexSelectors: Boolean = false,
    /** `background:` / `background-image:` holding a `linear-gradient(...)`. */
    val backgroundGradient: ThemeBackground.LinearGradient? = null,
    /**
     * `background:` / `background-image:` holding any gradient, every layer and stop position as CSS paints it. They
     * lie on the card's fill: [backgroundColor], or the theme's card color when the card sets none.
     */
    val backgroundLayers: CssBackground? = null,
    /** `padding:` top value in dp (kept for callers checking uniform / zero padding); full sides live in [paddingInsets]. */
    val paddingDp: Float? = null,
    /** Full CSS `padding` / `padding-{top,right,bottom,left}` box in dp. */
    val paddingInsets: EdgeInsetsDp? = null,
    /** CSS `gap` / `grid-gap` / `row-gap` in dp (for stack/grid containers). */
    val gapDp: Float? = null,
    /** `font-size:` in sp (`px` as-is, `rem`/`em`/`%` of HA's 14 px root, simple `calc()`). Cards read it from [CardSurface.activeCardMod]. */
    val fontSizeSp: Float? = null,
    /** `font-size` beats `button-card`'s `ha-card.button-card-main { font-size: 1.2rem }` (direct `ha-card` with `!important` or inline `styles.card`). */
    val fontSizeImportant: Boolean = false,
    /** `font-size:` as written (`20px`, `1rem`, `150%`), for a reader that resolves it itself (a tile's icon strut). */
    val fontSizeCss: String? = null,
    /** `font-weight:` as a CSS weight (100..900); keywords map to 300/400/500/600/700. */
    val fontWeight: Int? = null,
    /**
     * `font-family:` on the card, a CSS list with its `var()`s resolved, or null. Every text inside the card inherits
     * it, as in the browser; `inherit` and the other keywords leave the theme's.
     */
    val fontFamily: String? = null,
    /** `letter-spacing:` in em (`2px` is divided by the font size, 16 when none is set). */
    val letterSpacingEm: Float? = null,
    /** Duration of a `transition:` on `opacity` (or `all`), in ms, clamped to 0..3000. */
    val transitionOpacityMs: Long? = null,
    /** `position: fixed` / `absolute` on the card itself: Vitro pins it to the viewport overlay layer. */
    val positionFixed: Boolean = false,
    /** Raw CSS offsets for a pinned card (`24px`, `50%`, ...). */
    val fixedTop: String? = null,
    val fixedRight: String? = null,
    val fixedBottom: String? = null,
    val fixedLeft: String? = null,
    val fixedWidth: String? = null,
    /** `height:` on a pinned card, raw CSS (`120px`, `50%`), or null for the card's own. */
    val fixedHeight: String? = null,
    /** `height` is `!important`: without it a card's own `height: 100%` wins where that has a height to take. */
    val heightImportant: Boolean = false,
    /** `min-height:` on the card, raw CSS, or null for none (`auto`, `0`): read where the card's CSS height matters. */
    val minHeight: String? = null,
    /** `max-height:` on the card, raw CSS, or null for none (`none`, `auto`, `initial`, `unset`). */
    val maxHeight: String? = null,
    /**
     * `position: fixed` itself (not `absolute`): the viewport is the containing block, so a card whose own `ha-card`
     * is `height: 100%` is as tall as the screen.
     */
    val fixedToViewport: Boolean = false,
    /** `transform: translateY(-50%)` / `translate(x, -50%)`: center vertically. */
    val fixedCenterY: Boolean = false,
    /** `transform: translateX(-50%)` / `translate(-50%, y)`: center horizontally. */
    val fixedCenterX: Boolean = false,
    /** `color:` (the text color, not `background-color`). */
    val textColor: Int? = null,
    /** `text-shadow`, which every text in the card inherits; null for none, or for one Vitro doesn't draw. */
    val textShadow: CssTextShadow? = null,
    /** `text-align:` lowercased (`left`, `start`, `center`, `right`, `end`), or null. */
    val textAlign: String? = null,
    /**
     * CSS custom properties declared on the card (`ha-card { --card-text-align: right; }`), names without `--`,
     * values with `var()` resolved. In the browser they inherit into every shadow root of the card, so a card
     * reads them the way HA's own CSS does (`--card-text-align`, `--markdown-image-border-radius`,
     * `--ha-clock-card-digital-font-size-large`, `--vertical-stack-card-gap`, ...), falling back to the theme.
     */
    val customProperties: Map<String, String> = emptyMap(),
    /** Winning declarations before substitution, for a descendant of a live card-mod template. */
    val rawCustomProperties: Map<String, String> = customProperties,
    /** Winning `:host` custom property declarations before substitution, resolved before [rawCardCustomProperties] (#5642). */
    val rawHostCustomProperties: Map<String, String> = emptyMap(),
    /** Winning `ha-card` / bare custom property declarations before substitution (#5642). */
    val rawCardCustomProperties: Map<String, String> = rawCustomProperties,
    /** CSS `margin` on the card (an inset inside its grid cell or stack slot), in dp. */
    val marginInsets: EdgeInsetsDp? = null,
    /** `box-shadow` on the card as a native elevation in dp (`none` is 0), or null to keep the theme's. */
    val elevationDp: Float? = null,
    /** That `box-shadow` itself, for a card nothing fills. */
    val boxShadow: String? = null,
    /**
     * The card's border side by side, once its card_mod sets one side apart from the others: a `border-left`,
     * `border-top-width` or `border-style`, or a `border-width` or `border-color` of more than one value. Null when it
     * sets none, and then [borderWidthDp] and [borderColor] are the whole border, as before.
     */
    val borderSides: CardModBorderSides? = null,
    /** The complete shorthand where one fixed radius cannot describe the card. */
    val borderRadiusCss: String? = null,
    internal val emRadiusCss: String? = null,
    internal val emBorderWidthCss: String? = null,
    internal val fontSizeZero: Boolean = false,
) {
    /** External lookups made when parsing, including implicit currentColor. Cached with the style. */
    internal var inputs: Map<String, String?> = emptyMap()

    /** True when `color:` inherits from the parent (`inherit`, `unset`, `currentcolor`, or invalid after `var()` substitution). */
    internal var textColorInherits: Boolean = false

    /** A failed reference has no value, but still blocks an earlier declaration on the way to a child. */
    internal val declarations: Map<String, String>
        get() = if (rawCustomProperties.size == customProperties.size) customProperties
            else rawCustomProperties.mapValues { (name, _) -> customProperties[name] ?: "initial" }

    /** True when `font-size:` resets to the inherited page font (`inherit`, `unset`, or failed `var()`). */
    internal var fontSizeResets: Boolean = false
    internal var fontSizeResetBeatsCard: Boolean = false

    internal val surfaceEm: Float? get() = if (fontSizeZero) 0f else fontSizeSp
    internal fun surfaceFontSize(theme: ResolvedTheme): Float? = when {
        surfaceEm != null && (theme.cardTextSize == null || fontSizeImportant) -> surfaceEm
        fontSizeResets && (theme.cardTextSize == null || fontSizeResetBeatsCard) -> theme.inheritedFontPx
        else -> null
    }
}

/**
 * What a card's card_mod sets of one side of its border, as the cascade leaves it: each part null where no declaration
 * sets it, so that HA's own `ha-card` rule gives it (`border-width: var(--ha-card-border-width, 1px); border-style:
 * solid; border-color: var(--ha-card-border-color, var(--divider-color))`, frontend 20261125.1, `ha-card.ts`).
 */
data class CardModBorderSide(
    /** The width in CSS px (`thin`, `medium` and `thick` are 1, 3 and 5). */
    val widthDp: Float? = null,
    /** The style keyword, lowercased (`solid`, `none`, `hidden`, `dashed`, …). */
    val style: String? = null,
    /** The color, `currentcolor` already the card's text color; null too for a color Vitro can't read. */
    val color: Int? = null,
    /** [widthDp] is the initial 3 px a missing variable leaves, which GeckoView lays out and paints another way than a written one ([sideBorders]). */
    val initialWidth: Boolean = false,
)

/** The four sides of a card's border as its card_mod sets them, in CSS order: top, right, bottom, left. */
data class CardModBorderSides(val top: CardModBorderSide, val right: CardModBorderSide, val bottom: CardModBorderSide, val left: CardModBorderSide) {
    /** The sides in CSS order. */
    val sides: List<CardModBorderSide> get() = listOf(top, right, bottom, left)
}

/** HA's base theme (`color.globals`): the domains whose `--state-<domain>-active-color` it defines itself. */
private val HA_BASE_ACTIVE: Map<String, Int> = mapOf(
    "light" to 0xFFFFC107, "switch" to 0xFFFFC107, "input_boolean" to 0xFFFFC107, "binary_sensor" to 0xFFFFC107,
    "fan" to 0xFF00BCD4, "cover" to 0xFF2196F3, "media_player" to 0xFF03A9F4, "vacuum" to 0xFF009688,
    "valve" to 0xFF2196F3, "siren" to 0xFFF44336, "update" to 0xFFFF9800, "lawn_mower" to 0xFF009688,
    "climate" to 0xFFFF6F22,
).mapValues { it.value.toInt() }

/** Resolved, native-ready Home Assistant theme for one view or card. */
data class ResolvedTheme(
    val name: String,
    val dark: Boolean,
    val vars: Map<String, String>,
    val primaryColor: Int,
    val accentColor: Int,
    val backgroundColor: Int,
    val secondaryBackgroundColor: Int,
    val cardBackgroundColor: Int,
    val primaryTextColor: Int,
    val secondaryTextColor: Int,
    val disabledTextColor: Int,
    val dividerColor: Int,
    val cardBorderColor: Int,
    val cardBorderWidthDp: Float,
    val cardBorderRadiusDp: Float,
    val background: ThemeBackground,
    val cardMod: CardModStyle = CardModStyle(),
    /**
     * The view's background as CSS (`--lovelace-background`, or the view's own `background`), as the theme gives it, for
     * an island that paints the view's background under its card where it isn't one color. Null when there is none.
     */
    val backgroundCss: String? = null,
    /** HA's `--state-icon-color`: the steel-blue of icons on plain `sensor` tiles and inactive rows. */
    val stateIconColor: Int = ThemeDefaults.color("state-icon-color", dark)!!,
    /** HA's `--state-inactive-color`: the grey of an inactive toggleable tile. */
    val stateInactiveColor: Int = ThemeDefaults.color("state-inactive-color", dark)!!,
    /** Native elevation derived from HA's `--ha-card-box-shadow` (0 when the theme has none or says `none`). */
    val cardElevationDp: Float = 0f,
    /** Gap between cards: `--masonry-view-card-margin` or `--ha-view-sections-column-gap`, clamped to 4..24 dp. */
    val cardGapDp: Float = 8f,
    /** Outer padding of a view: `--masonry-view-padding` / `--vitro-view-padding`, else [cardGapDp] (masonry and panel views; sections views use HA's `--ha-view-sections-*` variables). */
    val viewPaddingDp: Float = cardGapDp,
    /**
     * Variable names the theme itself set (as opposed to HA defaults Vitro fills in). Null treats every entry
     * of [vars] as set by the theme. It lets `--state-active-color` beat the built-in per-domain defaults.
     */
    val themeVarNames: Set<String>? = null,
    /**
     * Text size multiplier: `--vitro-font-scale`, else the page's text size over its 14 px default (HA's `--ha-font-size-m`,
     * which `--ha-font-size-scale` is in unless the theme sets it), clamped to 0.7..2.2. Cards apply it through [dev.glassworks.engine.vitro.ui.VitroCardContext.scaledSp].
     */
    val fontScale: Float = 1f,
    /**
     * The theme's own variables as HA's page sets them on `<html>` (applyThemesOnElement): the theme's values for this
     * mode as written, `var()` and all, and the `rgb-<name>` HA derives from each `#hex` one the theme doesn't set
     * itself ([ThemeResolver.derivedRgb]). An island declares them over HA's own ([HaRootVars]) and lets its browser
     * resolve them, as HA's page does.
     */
    val themeDeclared: Map<String, String> = emptyMap(),
    /** Declarations on this element alone. Invalid declarations still shadow outer ones. */
    val localRules: Map<String, String> = emptyMap(),
    /** Text inherited by ha-card if its own color declaration fails. */
    val hostText: Int = primaryTextColor,
    /**
     * The variables a card_mod sets on the card this is for, or on one around it, that shape its surface (`--ha-card-background`
     * and its kin, [dev.glassworks.engine.vitro.ui.CardShape]); empty in the page's theme. The fields below carry the resulting surface details.
     */
    val cardShape: Map<String, String> = emptyMap(),
    /** What stands for `--card-background-color` where Vitro itself takes the cards' surface off, over the photos; null: the variable's. */
    val solidCardColor: Int? = null,
    /** The gradients a card is filled with, and the color under them; [cardBackgroundColor] is what a color of the card's is mixed with. */
    val cardBackgroundLayers: CssBackground? = null,
    /** The border as drawn, where [cardBorderWidthDp] is what the variable gives a `calc()` (nothing, for `thick`). */
    val cardBorderDrawnDp: Float? = null,
    /** That border is what an invalid width comes to, `border-width`'s own first value, which GeckoView doesn't floor to device px. */
    val cardBorderInitial: Boolean = false,
    /** The card's text color is known only after the surface declarations have been applied. */
    val cardBorderUsesInk: Boolean = false,
    /** The `box-shadow` itself. */
    val cardShadowCss: String? = null,
    val cardBorderRadiusCss: String? = null,
    /** The text size its card gives `ha-card` itself, CSS px, where that isn't the page's ([sizedFor]). */
    internal val cardTextSize: Float? = null,
    /** The font-size a card's own `card_mod` gives its `ha-card`, CSS px; never leaks into page-level [em]. */
    internal val cardSurfaceFontSize: Float? = null,
    /** Inherited CSS font-size from the page/host, px: a card's own `theme:` sets `--ha-font-size-m`, not `font-size`. */
    internal val hostFontPx: Float? = null,
) {
    private val setsPageSize = "ha-font-size-m" in vars || "ha-font-size-scale" in vars

    // Only legacy callers use the page's text size as a multiplier. A scale supplied directly on the theme
    // (without a size of Home Assistant's) still applies to the whole page.
    internal val vitroFontScale = if (setsPageSize) ThemeResolver.explicitFontScale(vars) ?: 1f else fontScale
    internal val haFontScale = ThemeResolver.haFontScale(vars)

    private val withOwnSizes by lazy { resetCardSizes(vitroFontScale) }
    private val withPageSizes by lazy { resetCardSizes(pageScale) }
    private val withButtonSizes by lazy {
        val size = BUTTON_CARD_SIZE * vitroFontScale
        val emDp = cardMod.surfaceEm?.takeIf { cardMod.fontSizeImportant } ?: size
        copy(fontScale = vitroFontScale, cardTextSize = size, cardSurfaceFontSize = null, cardBorderRadiusDp = radiusWithEm(emDp), cardBorderWidthDp = widthWithEm(emDp))
    }

    /** [fontScale] of the page, which a card with sizes of its own ([sizedFor]) doesn't follow with its texts. */
    internal val pageScale = if (setsPageSize) ThemeResolver.parseFontScale(vars) else fontScale
    internal val haBodyEm: Float get() = if (setsPageSize) haBodyFontPx(vars) else CssLength.HA_ROOT_FONT_PX
    internal val inheritedFontPx: Float get() = hostFontPx ?: haBodyEm
    /** This theme without `card-mod-card`'s `ha-card` font-size, for stacks that have no `ha-card`. */
    internal val withoutCardModFont: ResolvedTheme by lazy {
        if (cardMod.surfaceEm == null) this else copy(cardMod = cardMod.copy(fontSizeSp = null, fontSizeZero = false))
    }

    /** An `em` of the page's (or `button-card`'s) text, CSS px; `ha-card` surface overrides live in [cardEm]. */
    internal val em: Float get() = cardTextSize ?: (CssLength.HA_ROOT_FONT_PX * pageScale)

    /** This theme for a card of [type]: one with text sizes of its own ([OWN_SIZES]) doesn't follow the page's, a card in it does again. */
    internal fun sizedFor(type: String): ResolvedTheme = when (type) {
        BUTTON_CARD -> withButtonSizes
        in OWN_SIZES -> withOwnSizes
        else -> withPageSizes
    }

    /** This theme with each shape its cards asked for ([cardShape]), the last 32: a template can go through any number of them. */
    internal val shapes: LinkedHashMap<Map<String, String>, ResolvedTheme> by lazy {
        object : LinkedHashMap<Map<String, String>, ResolvedTheme>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Map<String, String>, ResolvedTheme>?) = size > 32
        }
    }

    private fun themeVar(key: String): String? =
        vars[key]?.takeIf { themeVarNames == null || key in themeVarNames }

    internal val sheet = themeDeclared["card-mod-card"]?.let { ThemeCardSheet(this, it) }

    internal val elementInputs by lazy { ElementThemes.inherited(this) }

    private val colors = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private val inherited = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * Home Assistant's own `--<name>` ([HaRootVars]) as its page has it under this theme, for this mode, or null when it
     * has none: what a card inherits for a name that neither a card_mod nor the theme sets. Its value is worked out on the
     * page, so it follows the theme (`var(--primary-color)`) and never a card's own properties. A name the theme declares
     * and gets wrong (a loop) is invalid there, and hides Home Assistant's.
     */
    internal fun pageVar(name: String): String? = inherited.getOrPut(name) {
        val ha = HaRootVars.of(dark)
        val declared = ha[name]?.takeIf { name !in themeDeclared && name !in vars } ?: return null
        ThemeResolver.resolveValue(declared, CssVariables(ha, vars), 0)
    }.ifEmpty { null }

    /**
     * The theme's `--<name>` as a color: the theme's own value, else HA's declaration of it ([HaRootVars]) through the
     * theme's variables (`var(--ha-color-neutral-60)` takes the theme's neutral 60), else HA's value ([ThemeDefaults]),
     * which a value that isn't a color takes too. Parsed once per theme. If a name has no default, return transparent
     * so the card can still render (#3093). This matches an unset background. Text and icons need a real default,
     * so ThemeDefaultsTest checks literal names and known indirect reads.
     */
    fun color(name: String): Int = colors.getOrPut(name) {
        if (name == "primary-text-color") return@getOrPut primaryTextColor
        val own = vars[name]
        (if (own != null) ThemeResolver.parseColor(if (CssVarCalls.contains(own)) ThemeResolver.resolveValue(own, vars, 0) else own) else haDeclared(name))
            ?: ThemeDefaults.color(name, dark) ?: android.graphics.Color.TRANSPARENT
    }

    private fun haDeclared(name: String): Int? {
        val ha = HaRootVars.of(dark)
        val declared = ha[name] ?: return null
        return ThemeResolver.parseColor(if (CssVarCalls.contains(declared)) ThemeResolver.resolveValue(declared, CssVariables(ha, vars), 0) else declared)
    }

    /**
     * Domain active color following HA's `stateColorCss`: `--state-<domain>-active-color` (or `-on-color`) from the
     * theme, then HA's base-theme color for the domains it defines (lights and switches amber, media players light
     * blue, ...), which a theme-wide `--state-active-color` can't reach, then `--state-active-color`, then defaults.
     */
    fun activeColor(domain: String): Int {
        val d = domain.lowercase(Locale.ROOT)
        ThemeResolver.parseColor(themeVar("state-$d-active-color"))?.let { return it }
        ThemeResolver.parseColor(themeVar("state-$d-on-color"))?.let { return it }
        HA_BASE_ACTIVE[d]?.let { base ->
            ThemeResolver.parseColor(vars["state-$d-active-color"])?.let { return it }
            // A climate's active color is its heat color, which a theme may set on its own.
            if (d == "climate") ThemeResolver.parseColor(vars["state-climate-heat-color"])?.let { return it }
            return base
        }
        if (d != "sensor" && d != "person" && d != "device_tracker") {
            ThemeResolver.parseColor(themeVar("state-active-color"))?.let { return it }
        }
        ThemeResolver.parseColor(vars["state-$d-active-color"])?.let { return it }
        return when (domain) {
            "light" -> color("state-light-active-color")
            "switch", "input_boolean" -> color("state-switch-active-color")
            "climate" -> color("state-climate-heat-color")
            "binary_sensor" -> color("state-binary_sensor-active-color")
            "sensor" -> color("state-sensor-active-color")
            "fan" -> color("state-fan-active-color")
            "cover" -> color("state-cover-active-color")
            "person", "device_tracker" -> color("state-person-home-color")
            else -> primaryColor
        }
    }

    /** Export resolved CSS custom properties for Tier 3 Micro-Web Islands so web cards match native cards. */
    /**
     * The island page's `:root`, declared as HA's page has it: HA's own variables for this mode as its frontend
     * declares them ([HaRootVars]), then the theme's ([themeDeclared]) over them, then [inherited]: the custom
     * properties the cards around the island set in their card_mod (`ha-card { --primary-text-color: … }` on a stack),
     * which reach a card inside them through HA's shadow roots. The island's browser resolves them, so a name HA derives
     * from another (`--mdc-theme-primary: var(--primary-color)`) follows the theme, and a theme value in a reference
     * cycle is invalid there as in HA.
     */
    fun toCssRootBlock(inherited: Map<String, String> = emptyMap()): String = buildString {
        append(":root {\n")
        fun put(k: String, v: String) {
            if (k.startsWith("card-mod-")) return
            // This block goes inside an island's <style>: no angle brackets, so a theme value can't close it.
            val safeKey = k.filter { it != '<' && it != '>' && it != '\n' && it != ';' && it != '{' && it != '}' }
            val safeVal = v.replace("\n", " ").replace(";", "").filter { it != '<' && it != '>' }
            append("  --").append(safeKey).append(": ").append(safeVal).append(";\n")
        }
        for ((k, v) in HaRootVars.of(dark)) if (k !in themeDeclared && k !in inherited) put(k, v)
        for ((k, v) in themeDeclared) if (k !in inherited) put(k, v)
        for ((k, v) in inherited) put(k, v)
        append("}\n")
    }

    /** `#rrggbb` hex string for Glassworks overlay theme sync (`haTheme`). */
    fun hex(color: Int): String = String.format(Locale.ROOT, "#%06x", color and 0xFFFFFF)
}

/** Collection of themes returned by Home Assistant's `frontend/get_themes`. */
data class ThemeCatalog(
    val defaultTheme: String = "default",
    val defaultDarkTheme: String? = null,
    val themes: Map<String, ThemeDefinition> = emptyMap(),
    /**
     * The HA release that sent them, for HA's base theme of that release's frontend (null: the newest, see
     * [dev.glassworks.engine.vitro.data.HaRelease]).
     */
    val haVersion: String? = null,
    /** Applied on the page, kept separately from the server's catalog on disk. */
    val profile: ProfileTheme? = null,
) {
    internal fun has(change: HaChange) = HaRelease.has(change, haVersion)

    /** These themes on the release [haConfig] says, before Home Assistant has sent them again. */
    internal fun forRelease(haConfig: JSONObject): ThemeCatalog = copy(haVersion = HaRelease.knownVersion(haConfig) ?: haVersion)

    data class ThemeDefinition(
        val base: Map<String, String>,
        val light: Map<String, String> = emptyMap(),
        val dark: Map<String, String> = emptyMap(),
        // Even an empty mode is a choice in HA's themes-mixin.
        val hasLight: Boolean = light.isNotEmpty(),
        val hasDark: Boolean = dark.isNotEmpty(),
    )

    companion object {
        fun parse(raw: JSONObject?, haVersion: String? = null): ThemeCatalog =
            parse(raw).copy(haVersion = haVersion?.takeIf { it.isNotEmpty() })

        private fun parse(raw: JSONObject?): ThemeCatalog {
            if (raw == null) return ThemeCatalog()
            val defTheme = raw.optString("default_theme", "default").ifEmpty { "default" }
            val defDark = raw.optString("default_dark_theme", "").ifEmpty { null }
            val themesObj = raw.optJSONObject("themes") ?: return ThemeCatalog(defTheme, defDark)
            val map = LinkedHashMap<String, ThemeDefinition>()
            val names = themesObj.keys()
            while (names.hasNext()) {
                val name = names.next()
                val body = themesObj.optJSONObject(name) ?: continue
                val base = LinkedHashMap<String, String>()
                var light = emptyMap<String, String>()
                var dark = emptyMap<String, String>()
                val keys = body.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k == "modes") {
                        val modes = body.optJSONObject("modes")
                        light = readStringMap(modes?.optJSONObject("light"))
                        dark = readStringMap(modes?.optJSONObject("dark"))
                    } else {
                        val v = body.opt(k)
                        if (v != null && v != JSONObject.NULL) base[k] = v.toString()
                    }
                }
                val modes = body.optJSONObject("modes")
                map[name] = ThemeDefinition(base, light, dark, modes?.has("light") == true, modes?.has("dark") == true)
            }
            return ThemeCatalog(defTheme, defDark, map)
        }

        private fun readStringMap(obj: JSONObject?): Map<String, String> {
            if (obj == null) return emptyMap()
            val out = LinkedHashMap<String, String>(obj.length())
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.opt(k)
                if (v != null && v != JSONObject.NULL) out[k] = v.toString()
            }
            return out
        }
    }
}

/**
 * Resolves Home Assistant YAML themes (including `modes`, `var(--...)` chains, `rgb-*` triples,
 * CSS gradients, background URLs, and basic `card-mod-card` container rules) into [ResolvedTheme].
 */
object ThemeResolver {
    // HA's var(--primary-text-color, …) fallback on the root differs from the light theme's own color.
    private const val PAGE_TEXT_LIGHT = 0xFF212121.toInt()
    private const val PAGE_TEXT_DARK = 0xFFE1E1E1.toInt()
    private const val HA_DEFAULT_FONT_SIZE_PX = 14f
    private const val MIN_FONT_SCALE = 0.7f
    private const val MAX_FONT_SCALE = 2.2f
    // Compiled once: card_mod is parsed for every card a view builds, and compiling a pattern per property lookup
    // cost a slow panel more than a second per view.
    private val BLUR = Regex("""blur\(\s*([\d.]+)px\s*\)""", RegexOption.IGNORE_CASE)
    private val PX_NUMBER = Regex("""([\d.]+)px""")
    private val WHITESPACE = Regex("""\s+""")
    internal val CUSTOM_PROPERTY_NAME = Regex("""--[\w-]+""")
    /** `font-family` values that keep the inherited list. */
    private val FONT_KEYWORDS = setOf("inherit", "unset", "revert", "revert-layer")

    /**
     * What `font-family: initial` resets to: the browser's own default font, a serif in Chrome and Firefox alike,
     * not the font the card would inherit.
     */
    const val INITIAL_FONT_FAMILY = "serif"
    private val LETTER_SPACING = Regex("""(-?[\d.]+)\s*(em|px|rem)?""", RegexOption.IGNORE_CASE)
    private val TRANSLATE = Regex("""translate\(([^,)]+)(?:,([^)]+))?\)""")
    private val JINJA_PATTERN = Regex("""\{%.*?%\}|\{\{.*?\}\}|\{#.*?#\}""", RegexOption.DOT_MATCHES_ALL)

    /**
     * [css] with each comment replaced by a space, as the browser reads it: a slash-star inside a quoted string (a
     * `content:` value, an attribute selector's value) doesn't open one, so it can't hide the rules after it. A string ends
     * at its closing quote or at a newline, a backslash and the character after it are copied as they are, and a
     * comment that is never closed runs to the end. The site's checker (`stripCssComments` in
     * `site/src/lib/vitroCompat.ts`) and the audit script (`strip_css_comments`) do the same.
     */
    fun stripCssComments(css: String): String {
        if (!css.contains("/*")) return css
        val out = StringBuilder(css.length)
        var quote = NO_QUOTE
        var i = 0
        while (i < css.length) {
            val c = css[i]
            when {
                c == '\\' && i + 1 < css.length -> {
                    out.append(c).append(css[i + 1])
                    i += 2
                    continue
                }
                quote != NO_QUOTE -> if (c == quote || c == '\n') quote = NO_QUOTE
                c == '"' || c == '\'' -> quote = c
                c == '/' && css.startsWith("/*", i) -> {
                    val end = css.indexOf("*/", i + 2)
                    out.append(' ')
                    i = if (end < 0) css.length else end + 2
                    continue
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    private const val NO_QUOTE = '\u0000'

    /**
     * Which characters of [css] are quoted text: a string, its quotes included, or a backslash escape and the
     * character after it. A brace, `;` or `,` there isn't structure (`--label: "{ ; }"`), so the rule readers
     * ([cssRulesImportant], [CardModClasses.declarations]) skip it. A string ends as in [stripCssComments].
     */
    internal fun quotedChars(css: String): BooleanArray {
        val quoted = BooleanArray(css.length)
        var quote = NO_QUOTE
        var i = 0
        while (i < css.length) {
            val c = css[i]
            when {
                c == '\\' && i + 1 < css.length -> {
                    quoted[i] = true
                    quoted[i + 1] = true
                    i += 2
                    continue
                }
                quote != NO_QUOTE -> {
                    quoted[i] = true
                    if (c == quote || c == '\n') quote = NO_QUOTE
                }
                c == '"' || c == '\'' -> {
                    quoted[i] = true
                    quote = c
                }
            }
            i++
        }
        return quoted
    }

    /** Reject a value before substitution when style.setProperty would leave the theme variable unset. */
    internal fun acceptsThemeValue(value: String): Boolean {
        if (value.isEmpty()) return false
        if (value.none { it in "!;()[]{}" }) return true
        val css = stripCssComments(value)
        val quoted = quotedChars(css)
        val closing = ArrayDeque<Char>()
        for (i in css.indices) {
            if (quoted[i]) continue
            when (val c = css[i]) {
                '!', ';' -> if (closing.isEmpty()) return false
                '(' -> closing.addLast(')')
                '[' -> closing.addLast(']')
                '{' -> closing.addLast('}')
                ')', ']', '}' -> if (closing.removeLastOrNull() != c) return false
            }
        }
        return closing.isEmpty()
    }

    /** A rule body split into declarations at each `;` outside quoted text and parentheses (`url(data:…;base64,…)`). */
    internal fun splitDeclarations(body: String): List<String> {
        val quoted = quotedChars(body)
        val out = ArrayList<String>()
        var parens = 0
        var start = 0
        for (i in body.indices) {
            if (quoted[i]) continue
            when (body[i]) {
                '(' -> parens++
                ')' -> if (parens > 0) parens--
                ';' -> if (parens == 0) {
                    out += body.substring(start, i)
                    start = i + 1
                }
            }
        }
        out += body.substring(start)
        return out
    }
    private val TIME_PATTERN = Regex("""([\d.]+)(ms|s)""")
    private val DIM_PX = Regex("""([\d.]+)\s*(px|rem|em)?""", RegexOption.IGNORE_CASE)
    private val SHADOW_COLOR = Regex("""(?:rgba?|hsla?)\([^)]*\)""", RegexOption.IGNORE_CASE)
    private val SHADOW_LENGTH = Regex("""(?<![\w#.])(-?[\d.]+)(?:px)?(?=\s|$)""", RegexOption.IGNORE_CASE)

    /**
     * The `rgb-<name>` variables HA's frontend derives when it applies a theme (`processTheme` in
     * apply_themes_on_element.ts, frontends 20261028.5 and 20261125.1): for each value that starts with `#` and parses
     * as a color, unless the theme sets that `rgb-` name itself, the color's red, green and blue joined by commas
     * (`56,189,248`; `#rgb` widened, an alpha dropped).
     */
    internal fun derivedRgb(theme: Map<String, String>): Map<String, String> {
        var out: LinkedHashMap<String, String>? = null
        for ((k, v) in theme) {
            if (!v.startsWith("#")) continue
            val key = "rgb-$k"
            if (key in theme) continue
            val rgb = hexRgb(v) ?: continue
            (out ?: LinkedHashMap<String, String>().also { out = it })[key] = rgb
        }
        return out ?: emptyMap()
    }

    /** `#rgb`, `#rgba`, `#rrggbb` or `#rrggbbaa` as `r,g,b` (HA's hex2rgb after culori's formatHex); null otherwise. */
    internal fun hexRgb(value: String): String? {
        val h = value.trim().removePrefix("#")
        if (h.any { Character.digit(it, 16) < 0 }) return null
        val six = when (h.length) {
            3, 4 -> buildString { for (c in h.take(3)) append(c).append(c) }
            6, 8 -> h.take(6)
            else -> return null
        }
        return (0 until 3).joinToString(",") { six.substring(it * 2, it * 2 + 2).toInt(16).toString() }
    }

    /**
     * [vars] with the card style card-mod 4.2.1 reads for them (`get_theme`, helpers/themes.ts): the one of the theme
     * `card-mod-theme` names, whichever theme sets it, and none without that name. `card-mod-card-yaml` goes first.
     */
    internal fun cardModTheme(vars: Map<String, String>, catalog: ThemeCatalog): Map<String, String> {
        val named = catalog.themes[vars["card-mod-theme"]?.trim()]?.base.orEmpty()
        val yaml = named["card-mod-card-yaml"]
        val sheet = if (yaml.isNullOrEmpty()) named["card-mod-card"] else CardModYaml.rootSheet(yaml)
        return vars - CARD_MOD_CARD + (if (sheet.isNullOrEmpty()) emptyMap() else mapOf("card-mod-card" to sheet))
    }

    /** A theme's style for every card, in card-mod's two forms. In a resolved theme it's the first, as CSS. */
    private val CARD_MOD_CARD = setOf("card-mod-card", "card-mod-card-yaml")

    /** The theme [resolve] draws [overrideTheme] with: that one, or else the catalog's default for the mode. */
    fun pickedName(catalog: ThemeCatalog, dark: Boolean, overrideTheme: String?): String =
        overrideTheme?.takeIf { it.isNotBlank() && it != "Backend-selected" }
            ?: (if (dark) catalog.defaultDarkTheme else null)
            ?: catalog.defaultTheme

    fun resolve(
        catalog: ThemeCatalog,
        dark: Boolean = true,
        overrideTheme: String? = null,
        viewBackground: String? = null,
        viewBackgroundObject: org.json.JSONObject? = null,
        viewTheme: Boolean = false,
        mediaAnswer: ((String) -> Boolean?)? = null,
    ): ResolvedTheme {
        // HA's own variables for the mode ([HaRootVars], as its frontend declares them).
        val ha = HaRootVars.of(dark)
        // Vitro's defaults, except where HA's page declares the name: there HA's declaration, which may follow another
        // of HA's (`--primary-color: var(--ha-color-primary-40)`), so a theme that sets that one moves both, as in HA.
        val defaults = ThemeDefaults.of(dark)
        val raw = LinkedHashMap<String, String>(defaults.size + 32)
        for ((k, v) in defaults) raw[k] = ha[k] ?: v
        // What the Home Assistant in use declares otherwise than the release [HaRootVars] was read from: in an island
        // too. HA 2026.12's base theme made a cover's active color blue; before, it was purple.
        val release = LinkedHashMap<String, String>()
        if (!HaRelease.has(HaChange.COVER_ACTIVE_COLOR, catalog.haVersion)) release["state-cover-active-color"] = "#926bc7"
        raw.putAll(release)
        val pickedName = pickedName(catalog, dark, overrideTheme)

        // The theme as HA's applyThemesOnElement sets it: its values for the mode, and an `rgb-<name>` for each `#hex`
        // one it doesn't give an rgb of its own. Those replace Vitro's defaults of the same names.
        val declared = LinkedHashMap<String, String>()
        // apply_themes_on_element.ts:64-69 reserves "default" for the stock theme.
        val definition = if (pickedName == "default") null else catalog.themes[pickedName]
        val themeVars = definition?.let { cardModTheme(it.base + if (dark) it.dark else it.light, catalog) }.orEmpty()
            .filter { (name, value) -> name.startsWith("card-mod-") || acceptsThemeValue(value) }
        if (pickedName == "default" || definition != null) {
            catalog.profile?.let { declared.putAll(HaPalette.userRules(it, themeVars, dark, pickedName == "default")) }
        }
        if (definition != null) {
            // HA 2026.12: a custom theme that sets primary-color and no palette gets its own primary palette
            // (HaPalette), set with the theme as HA's applyThemesOnElement sets it; its own keys, applied next, still win.
            if (HaRelease.has(HaChange.THEME_PRIMARY_PALETTE, catalog.haVersion)) {
                declared.putAll(HaPalette.rulesFor(themeVars, dark, ::parseColor))
            }
            declared.putAll(themeVars)
            if (mediaAnswer != null) declared["card-mod-card"]?.let { declared["card-mod-card"] = CssMedia.resolveTheme(it, mediaAnswer) }
        }
        val derived = derivedRgb(declared)
        raw.putAll(declared)
        raw.putAll(derived)
        val themeDeclared: Map<String, String> = release + declared + derived

        // Names in a reference cycle are invalid, as in CSS, and so is a name whose value needs an invalid or missing
        // one with no fallback (`b: var(--a)` with `a` in a cycle): left out of the scope, so a `var()` of one takes
        // its fallback (as the card parser does). They're left out of the result entirely, not exported empty:
        // `--b: ;` would be a valid empty value, and an island's `var(--b, fallback)` would never take its fallback.
        // HA's variables are defined around the theme, as on HA's page: a theme value that names one
        // (`var(--ha-color-surface-default)`) takes HA's value instead of being invalid, and one of HA's that names a
        // theme's (`--mdc-theme-primary: var(--primary-color)`) the theme's. Validity is decided over that combined map,
        // as the browser does, so a cycle through one of HA's (`primary-color: var(--mdc-theme-primary)`) is one. HA's
        // table alone is valid, so only what [raw]'s values reach can be invalid: that part is checked.
        val invalid = invalidNames(reachedThrough(raw, ha))
        val own: Map<String, String> = if (invalid.isEmpty()) raw else raw - invalid
        // An invalid name hides HA's default of that name: a `var()` of it takes its fallback.
        val scope: Map<String, String> = if (ha.isEmpty()) own else (if (invalid.isEmpty()) ha else ha - invalid) + own
        val resolved = LinkedHashMap<String, String>(raw.size)
        for (k in raw.keys) {
            if (k !in invalid) resolved[k] = resolveValue(raw[k].orEmpty(), scope, 0).let(CssColorFrom::fillIn)
        }

        return finish(pickedName, dark, resolved, themeDeclared, themeVars.keys, emptyMap(),
            scope, viewBackground, viewBackgroundObject, viewTheme = viewTheme)
    }

    internal fun finish(
        pickedName: String, dark: Boolean, resolved: Map<String, String>, themeDeclared: Map<String, String>,
        names: Set<String>, local: Map<String, String>, scope: Map<String, String>,
        viewBackground: String?, viewBackgroundObject: JSONObject?, inheritedText: Int? = null,
        viewTheme: Boolean = false, inheritedFontPx: Float? = null,
    ): ResolvedTheme {
        // On HA's page a cycle leaves the variable unset, so the root takes its var() fallback (#3093).
        // An invalid color after substitution inherits. Only the document root takes initial black.
        val pageFallback = if (dark) PAGE_TEXT_DARK else PAGE_TEXT_LIGHT
        val value = resolved["primary-text-color"]?.trim()?.lowercase(Locale.ROOT)
        val primaryText = when {
            value == null || value in CSS_WIDE_KEYWORDS -> inheritedText ?: pageFallback
            // A function outside Vitro's parser can still be a valid color in HA.
            else -> CssColors.parse(value) ?: if (COLOR_FUNCTION.containsMatchIn(value) || value == "currentcolor") {
                ThemeDefaults.color("primary-text-color", dark)!!
            } else {
                inheritedText ?: android.graphics.Color.BLACK
            }
        }
        // Other unparseable colors take HA's default ([ThemeDefaults]).
        fun colorOf(name: String): Int = parseColor(resolved[name]) ?: ThemeDefaults.color(name, dark)!!
        val bg = colorOf("primary-background-color")
        val cardMod = themeDeclared["card-mod-card"]?.let { css ->
            ThemeCardSheet.parse(css, scope, resolved, inheritedFontPx ?: haBodyFontPx(resolved)) { it in scope && CssVariables.declared(it, themeDeclared) }
        } ?: CardModStyle()
        val fontScale = parseFontScale(resolved)
        val cardEmScale = (cardMod.surfaceEm ?: (CssLength.HA_ROOT_FONT_PX * fontScale)) / CssLength.HA_ROOT_FONT_PX
        val surface = SheetSurface(cardMod, resolved, dark, cardEmScale, primaryText)

        val objBg = viewBackgroundObject?.let { ViewImageBackground.parseObject(it, bg) }
        val viewBgSpec = viewBackground?.takeIf { it.isNotBlank() }
        val lovelaceBg = resolved["lovelace-background"]?.takeIf { it.isNotBlank() }
        val panelBg = resolved["ha-panel-background"]?.takeIf { it.isNotBlank() }
        val bgSpec = viewBgSpec ?: lovelaceBg ?: panelBg
        // HA 20261125.5 hui-view-background.ts:86-114 sets `:host([fixed-background]) { position: fixed;
        // background-attachment: scroll !important; }` whenever view.background or the global/profile theme's
        // --lovelace-background/--ha-panel-background has a standalone `"fixed"` token (`split(" ").includes("fixed")`),
        // locking all layers to the viewport. View-level `theme:` updates hui-view-container without notifying
        // hui-view-background, so a background declared by the view's own theme keeps per-layer attachment, while a
        // background inherited from the profile/default theme stays locked.
        val fromViewTheme = viewBgSpec == null && (
            viewTheme ||
                (lovelaceBg != null && "lovelace-background" in local) ||
                (lovelaceBg == null && panelBg != null && "ha-panel-background" in local)
            )
        val allFixed = bgSpec != null && !fromViewTheme && hasStandaloneFixed(bgSpec)
        val background = objBg?.let { ThemeBackground.ImageUrl(it.image, bg, it) } ?: parseBackground(bgSpec, bg, allFixed)

        val cardGap = (resolved["masonry-view-card-margin"] ?: resolved["ha-view-sections-column-gap"])
            ?.let { parseDimensionDp(it, 8f) }?.coerceIn(4f, 24f) ?: 8f
        val viewPad = (resolved["masonry-view-padding"] ?: resolved["vitro-view-padding"])
            ?.let { parseDimensionDp(it, -1f) }?.takeIf { it >= 0f }?.coerceIn(0f, 48f) ?: cardGap

        return ResolvedTheme(
            name = pickedName,
            dark = dark,
            vars = resolved,
            primaryColor = colorOf("primary-color"),
            accentColor = colorOf("accent-color"),
            backgroundColor = bg,
            secondaryBackgroundColor = parseColor(resolved["secondary-background-color"]) ?: bg,
            cardBackgroundColor = surface.background,
            cardBackgroundLayers = surface.layers,
            primaryTextColor = primaryText,
            hostText = inheritedText ?: primaryText,
            secondaryTextColor = colorOf("secondary-text-color"),
            disabledTextColor = colorOf("disabled-text-color"),
            dividerColor = parseColor(resolved["divider-color"]) ?: ThemeDefaults.color("divider-color", dark)!!,
            cardBorderColor = surface.borderColor,
            cardBorderWidthDp = surface.width,
            cardBorderRadiusDp = surface.radius,
            cardBorderRadiusCss = surface.radiusCss,
            cardBorderDrawnDp = surface.borderDrawnDp,
            cardBorderInitial = surface.borderInitial,
            cardBorderUsesInk = surface.borderUsesInk,
            background = background,
            backgroundCss = bgSpec?.takeIf { it.isNotBlank() },
            cardMod = cardMod,
            stateIconColor = colorOf("state-icon-color"),
            stateInactiveColor = colorOf("state-inactive-color"),
            cardElevationDp = parseBoxShadowElevationDp(resolved["ha-card-box-shadow"]),
            cardGapDp = cardGap,
            viewPaddingDp = viewPad,
            themeVarNames = names,
            localRules = local,
            themeDeclared = themeDeclared,
            fontScale = fontScale,
            hostFontPx = inheritedFontPx,
        )
    }

    internal fun hasStandaloneFixed(spec: String): Boolean = CssBackground.hasStandaloneFixed(spec)

    internal fun haFontScale(vars: Map<String, String>): Float =
        vars["ha-font-size-scale"]?.trim()?.let { CssNumber.read(it.lowercase())?.toFloat() }?.takeIf { it.isFinite() && it > 0f } ?: 1f

    internal fun explicitFontScale(vars: Map<String, String>): Float? =
        vars["vitro-font-scale"]?.trim()?.removeSuffix("x")?.toFloatOrNull()
            ?.takeIf { it.isFinite() && it > 0f }?.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)

    /**
     * Reads the theme's legacy text scale: `--vitro-font-scale` (a plain multiplier such as `1.25`), else HA's
     * `--ha-font-size-m` (px or rem) divided by HA's default of 14 px, else `--ha-font-size-scale`, which that default is
     * multiplied by. Clamped to 0.7..2.2; 1 when none is set.
     */
    fun parseFontScale(vars: Map<String, String>): Float {
        explicitFontScale(vars)?.let { return it }
        // With its calc(): a view's or a card's own theme always has HA's own, `calc(14px * 1.25)`.
        val px = vars["ha-font-size-m"]?.let { CssRadiusReader.length(it, HA_DEFAULT_FONT_SIZE_PX) } ?: Float.NaN
        if (!px.isFinite() || px <= 0f) return haFontScale(vars).coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)
        return (px / HA_DEFAULT_FONT_SIZE_PX).coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)
    }

    /**
     * Maps a CSS `box-shadow` (`0px 2px 6px rgba(0,0,0,0.2)`) to an Android elevation of 1..12 dp: half the blur
     * plus the vertical offset, from the first visible outer shadow. `none`, blank, unparsable values and shadows
     * that are all inset or fully transparent give 0.
     */
    fun parseBoxShadowElevationDp(raw: String?, em: Float = CssLength.HA_ROOT_FONT_PX): Float {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty() || value.equals("none", ignoreCase = true) || CssShadow.kind(value) == CssShadow.Kind.INVALID) return 0f
        val first = splitTopLevelCommas(value).map { it.trim() }.firstOrNull { it.isNotEmpty() && isVisibleOuterShadow(it) } ?: return 0f
        val lengths = CssShadow.read(first, em)?.firstOrNull()?.lengths
            ?: SHADOW_LENGTH.findAll(SHADOW_COLOR.replace(first, " ").trim())
                .mapNotNull { it.groupValues[1].toFloatOrNull() }.toList().takeIf { it.size >= 2 }
            ?: return 0f
        val offsetY = lengths[1]
        val blur = lengths.getOrElse(2) { 0f }.coerceAtLeast(0f)
        return (blur / 2f + abs(offsetY)).coerceIn(1f, 12f)
    }

    /** False for an inset shadow and for a transparent one (`transparent`, `rgba(0,0,0,0)`), which draw no elevation. */
    private fun isVisibleOuterShadow(layer: String): Boolean {
        val tokens = splitTopLevelSpaces(layer)
        if (tokens.any { it.equals("inset", ignoreCase = true) }) return false
        val color = tokens.firstOrNull { !SHADOW_LENGTH.matches(it) } ?: return true
        return !color.equals("transparent", ignoreCase = true) && parseColor(color)?.let { it ushr 24 } != 0
    }

    /** Recursively substitutes `var(--name, fallback)` up to depth 8. */
    fun resolveValue(input: String, map: Map<String, String>, depth: Int): String {
        if (depth >= 8 || !CssVarCalls.contains(input)) return input.trim()
        // Bounded like the browser's: substitution that grows a value by more than the limit in one pass
        // (`--a: var(--a) var(--a)` doubles every pass) makes it invalid, an empty value, instead of filling the heap
        // on the main thread. The growth is what's capped, not the length: a long card-mod stylesheet stays whole.
        val replaced = substituteVars(input, MAX_VAR_EXPANSION) { key, fallback, _ -> map[key] ?: fallback } ?: return ""
        return if (replaced == input) replaced.trim() else resolveValue(replaced, map, depth + 1)
    }

    /**
     * [raw] with [ha] around it, cut to what [raw]'s values reach: every name of [raw], and each of [ha]'s that a
     * value reached names (through any number of [ha]'s), with the value in force ([raw]'s over [ha]'s).
     */
    internal fun reachedThrough(raw: Map<String, String>, ha: Map<String, String>): Map<String, String> {
        if (ha.isEmpty()) return raw
        val out = LinkedHashMap<String, String>(raw)
        val queue = ArrayDeque(raw.values)
        while (queue.isNotEmpty()) {
            val v = queue.removeFirst()
            if (!CssVarCalls.contains(v)) continue
            CssVarCalls.forEachName(v) { name ->
                if (name in out) return@forEachName
                val haValue = ha[name] ?: return@forEachName
                out[name] = haValue
                queue.addLast(haValue)
            }
        }
        return out
    }

    internal fun invalidNames(raw: Map<String, String>, outside: (String) -> Boolean = { false }): Set<String> {
        val invalid = HashSet(cyclicNames(raw))
        for ((k, v) in raw) if (v.equals("initial", true)) invalid.add(k)
        while (true) {
            // [outside]: names defined around [raw] (the theme's, for a card's own properties), valid as they are.
            fun known(name: String) = if (name in raw) name !in invalid else outside(name)
            // A whole stylesheet (`card-mod-card`) isn't one value: a missing reference in one of its declarations
            // empties that reference (resolveValue) and leaves the other declarations as they are.
            val more = raw.filter { (k, v) -> k !in invalid && !k.startsWith("card-mod-") && needsMissing(v, 0, ::known) }.keys
            if (more.isEmpty()) return invalid
            invalid += more
        }
    }

    /** True when [value] substitutes a name outside [scope] through a `var()` (or fallback chain) with no fallback. */
    private fun needsMissing(value: String, scope: Set<String>): Boolean = needsMissing(value, 0, scope::contains)

    /** [needsMissing] with [known] saying which names there are. */
    internal fun needsMissing(value: String, depth: Int = 0, known: (String) -> Boolean): Boolean {
        if (depth >= 8 || !CssVarCalls.contains(value)) return false
        var missing = false
        substituteVars(value, Int.MAX_VALUE) { key, fallback, hasFallback ->
            if (!known(key) && (!hasFallback || needsMissing(fallback, depth + 1, known))) missing = true
            ""
        }
        return missing
    }

    /** How much a value may grow in one substitution pass. */
    private const val MAX_VAR_EXPANSION = 16 * 1024

    /**
     * The names in [raw] (name -> value, no `--`) that take part in a reference cycle (`--a: var(--a)`,
     * `--a: var(--b); --b: var(--a)`). As in CSS they are invalid at computed-value time: a `var()` of one
     * takes its fallback, as for a name that isn't there.
     */
    internal fun cyclicNames(raw: Map<String, String>): Set<String> {
        val refs = raw.mapValues { (_, v) ->
            if (!CssVarCalls.contains(v)) emptySet()
            else buildSet { CssVarCalls.forEachName(v) { if (it in raw) add(it) } }
        }
        val cyclic = HashSet<String>()
        for (start in raw.keys) {
            // Does a path from start's references lead back to start?
            val seen = HashSet<String>()
            val stack = ArrayDeque(refs[start].orEmpty())
            while (stack.isNotEmpty()) {
                val n = stack.removeLast()
                if (n == start) { cyclic += start; break }
                if (seen.add(n)) stack.addAll(refs[n].orEmpty())
            }
        }
        return cyclic
    }

    /**
     * Replaces each outermost `var(--name, fallback)` in [s] with [value] of its name and fallback. The whole
     * expression is found by balanced parentheses, so a nested fallback (`var(--a, var(--b))`) isn't cut short.
     * Null as soon as the value has grown by more than [maxGrowth] chars: checked at each append, so the limit
     * bounds the memory used on the way, not only the result.
     */
    private fun substituteVars(s: String, maxGrowth: Int, value: (key: String, fallback: String, hasFallback: Boolean) -> String): String? {
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val at = CssVarCalls.indexOf(s, i)
            if (at < 0) {
                out.append(s, i, s.length)
                break
            }
            out.append(s, i, at)
            val close = CssVarCalls.findClose(s, at + 4)
            if (close < 0) {
                out.append(s, at, s.length) // unbalanced: left as it is
                break
            }
            val comma = CssVarCalls.findComma(s, at + 4, close)
            val key = CssVarCalls.customPropertyName(s, at + 4, if (comma < 0) close else comma)
            if (key == null) {
                out.append(s, at, close + 1) // not a custom property reference: left as it is
                i = close + 1
                continue
            }
            val v = value(key, if (comma < 0) "" else s.substring(comma + 1, close).trim(), comma >= 0)
            // The output so far is bounded by the whole input plus the budget at every append (so a later part that
            // shrinks it can still count), and the finished value by its net growth.
            if (out.length.toLong() + v.length > s.length.toLong() + maxGrowth) return null
            out.append(v)
            i = close + 1
        }
        if (out.length.toLong() - s.length > maxGrowth) return null
        return out.toString()
    }

    /** [CssColors.parse]: a name is the browser's. A card's color option (`color: red`) goes through [dev.glassworks.engine.vitro.cards.HaStateColor.cssColor]. */
    fun parseColor(raw: String?): Int? = raw?.let(CssColors::parse)

    fun parseDimensionDp(raw: String?, defaultDp: Float): Float {
        val text = raw.orEmpty()
        val m = DIM_PX.find(text) ?: return defaultDp
        // A negative length or a percentage isn't a positive dp: leave it unapplied rather than guess.
        if (m.range.first > 0 && text[m.range.first - 1] == '-') return defaultDp
        if (m.range.last + 1 < text.length && text[m.range.last + 1] == '%') return defaultDp
        val value = m.groupValues[1].toFloatOrNull() ?: return defaultDp
        return when (m.groupValues[2].lowercase(Locale.ROOT)) {
            "rem", "em" -> value * 16f
            else -> value
        }
    }

    fun parseBackground(spec: String?, fallbackColor: Int, forceAllFixed: Boolean = false): ThemeBackground =
        CssBackground.parseThemeBackground(spec, fallbackColor, forceAllFixed)

    /** Extracts safe container CSS properties from `card-mod-card` and flags complex rules. [theme]: all the theme's variables. */
    fun parseCardMod(vars: Map<String, String>, theme: Map<String, String> = vars, parentFontPx: Float = haBodyFontPx(theme), mediaAnswer: ((String) -> Boolean?)? = null): CardModStyle {
        val sheet = vars["card-mod-card"].orEmpty().let { if (mediaAnswer == null) it else CssMedia.resolveTheme(it, mediaAnswer) }
        val complex = "$" in sheet || "::part" in sheet || "@keyframes" in sheet || "{{" in sheet || "ha-state-icon" in sheet
        val css = CardModClasses.defaults(sheet)
        val layer = CardModLayer.background(sheet, theme)
        if (css.isBlank() && layer == null) return CardModStyle(hasComplexSelectors = complex)
        val lowerCss = css.lowercase(Locale.ROOT)
        // The cascade: the last `!important` one, else the last.
        fun prop(vararg names: String): String? {
            val all = names.filter { it in lowerCss }.flatMap { themeDecl(it).findAll(css) }.sortedBy { it.range.first }.map { it.groupValues[1] }
                .filter { CssDropped.keeps(names.first(), it.replace(IMPORTANT, "")) }
            return (all.lastOrNull(IMPORTANT::containsMatchIn) ?: all.lastOrNull())?.replace(IMPORTANT, "")?.trim()
        }

        val own = prop("background-color", "background")?.let(CssColors::parse)
        // What lies over the card's own background is its fill. One that isn't a plain color leaves the theme's: both rules or neither.
        val bg = if (layer == null) own else CssColors.parse(layer)?.let { over(it, own ?: parseColor(theme["ha-card-background"]) ?: parseColor(theme["card-background-color"])) }
        val resolvedFont = CardModClasses.cardFontSize(css, allowBare = true)?.resolveSize(parentFontPx)
        val fontSize = resolvedFont?.sizeDp
        val fontSizeImportant = fontSize != null && resolvedFont.beatsCard
        val emFontDp = fontSize ?: (CssLength.HA_ROOT_FONT_PX * parseFontScale(theme))
        val radiusCss = prop("border-radius")
        val radius = radiusCss?.let { CssRadiusReader.fixed(it, emFontDp / CssLength.HA_ROOT_FONT_PX) }
        val opacity = prop("opacity")?.toFloatOrNull()?.coerceIn(0f, 1f)
        val blur = prop("backdrop-filter")?.let { bf ->
            BLUR.find(bf)?.groupValues?.get(1)?.toFloatOrNull()
        }
        // The border shorthand and each longhand compete per component as in the card's own style: `!important`
        // first, then the later declaration (`border-width: 8px; border: 0px solid` draws none).
        fun winner(vararg names: String): Pair<String, String>? {
            var best: Triple<String, String, Pair<Boolean, Int>>? = null
            for (name in names) {
                if (name !in lowerCss) continue
                for (m in themeDecl(name).findAll(css)) {
                    // An invalid declaration is dropped before the cascade (`border: nonsense` hides no width).
                    if (!borderDeclValid(name, m.groupValues[1].replace(IMPORTANT, "").trim())) continue
                    val key = IMPORTANT.containsMatchIn(m.groupValues[1]) to m.range.first
                    val b = best
                    if (b == null || key.first && !b.third.first || key.first == b.third.first && key.second > b.third.second) {
                        best = Triple(name, m.groupValues[1], key)
                    }
                }
            }
            val (name, raw) = best ?: return null
            return raw.replace(IMPORTANT, "").trim().takeIf { it.isNotEmpty() }?.let { name to it }
        }
        fun noBorder(v: String) = v.equals("none", ignoreCase = true) || v == "0"
        val widthWin = winner("border-width", "border")
        val widthToken: String? = when {
            widthWin == null -> null
            widthWin.first == "border-width" -> widthWin.second
            noBorder(widthWin.second) -> null
            else -> splitTopLevelSpaces(widthWin.second.lowercase(Locale.ROOT)).firstOrNull { borderWidthOrLegacy(it, emFontDp) != null }
        }
        val bw: Float? = when {
            widthWin == null -> null
            widthWin.first == "border" && noBorder(widthWin.second) -> 0f
            else -> widthToken?.let { borderWidthOrLegacy(it, emFontDp) }
        }
        val colorWin = winner("border-color", "border")
        val bc: Int? = when {
            colorWin == null -> null
            colorWin.first == "border-color" -> CssColors.parse(colorWin.second)
            noBorder(colorWin.second) -> null
            else -> shorthandColor(colorWin.second)
        }

        return CardModStyle(
            bg, radius, bw, bc, opacity, blur, complex,
            fontSizeSp = fontSize?.takeIf { it > 0f }, fontSizeImportant = fontSizeImportant,
            borderRadiusCss = radiusCss?.cornerList(), emRadiusCss = radiusCss?.takeIf(::hasEmUnit),
            emBorderWidthCss = widthToken?.takeIf { bw != null && hasEmUnit(it) }, fontSizeZero = fontSize == 0f,
        )
    }

    /** [top] drawn over [under]: null, as [under] is, where nothing of [top] shows. */
    internal fun over(top: Int, under: Int?): Int? {
        val a = top ushr 24
        val b = (under ?: 0) ushr 24
        if (a == 0) return under
        if (under == null || a == 255 || b == 0) return top
        val out = a + b * (255 - a) / 255f
        fun channel(shift: Int) = (((top shr shift and 0xFF) * a + (under shr shift and 0xFF) * b * (255 - a) / 255f) / out).roundToInt()
        return (out.roundToInt() shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    private val CSS_WIDE_KEYWORDS = setOf("inherit", "initial", "unset", "revert", "revert-layer")

    /** One declaration of [name] in a theme's card-mod CSS, its value with any `!important` kept. */
    private fun themeDecl(name: String): Regex = themeDecls.getOrPut(name) {
        Regex("""(?:^|[;\n{])\s*$name\s*:\s*([^;\n}]+)""", RegexOption.IGNORE_CASE)
    }

    private val themeDecls = java.util.concurrent.ConcurrentHashMap<String, Regex>()

    /**
     * Parses one card's `card_mod.style` CSS (already rendered if it was a template). Takes declarations inside
     * `ha-card { }` / `:host { }` blocks and bare top-level declarations; rules for other selectors only set
     * [CardModStyle.hasComplexSelectors]. `var(--x)` resolves against [vars] (theme variables, no `--` prefix), then
     * against what Home Assistant's page declares itself under [theme] ([ResolvedTheme.pageVar]).
     */
    fun parseCardMod(css: String, vars: Map<String, String> = emptyMap(), theme: ResolvedTheme? = null): CardModStyle =
        CardModCache.getOrParse(css, vars, theme) {
            val scope = if (CssVarCalls.contains(css)) CssVariables.page(vars, theme) else vars
            val reads = CssVariables.Reads(scope)
            parseCardModUncached(css, reads, theme).also { it.inputs = reads.inputs }
        }

    /**
     * [css] with [vars], which are all there are with a [theme]: then a declaration whose `var()` has neither a value nor a
     * fallback is invalid at computed-value time, which in CSS is `unset` ([CardModUnset]), and not one that isn't there.
     */
    private fun parseCardModUncached(css: String, vars: Map<String, String>, theme: ResolvedTheme?): CardModStyle {
        val cleaned = JINJA_PATTERN.replace(stripCssComments(css), " ")
        if (cleaned.isBlank()) return CardModStyle()
        val (decls, hostRaw, cardRaw, otherRules) = CardModClasses.split(cleaned)
        // Split in source order, keeping quoted semicolons and trailing `!important`. Only custom names are case-sensitive.
        val declList = splitDeclarations(decls).mapNotNull { d ->
            val colon = d.indexOf(':').takeIf { it > 0 } ?: return@mapNotNull null
            val name = d.substring(0, colon).trim()
            val key = if (name.startsWith("--")) name else name.lowercase(Locale.ROOT)
            val raw = d.substring(colon + 1)
            if (key.startsWith("padding") && !CssRadiusReader.validPadding(key, raw.replace(IMPORTANT, "").trim())) return@mapNotNull null
            key to raw
        }
        val (custom, scope, rawCustom) = CardModClasses.cascadeHostAndCard(vars, hostRaw, cardRaw)
        // A style still holding a template isn't what the card gets: Home Assistant's answer is.
        val knowsAll = theme != null && !JINJA_PATTERN.containsMatchIn(css)
        // Class rules still contain the original sheet. Resolve relative colors after the card's var() overrides.
        val relative = theme?.sheet?.relativeColors == true
        fun filled(value: String) = if (relative) CssColorFrom.fillIn(value) else value
        fun computed(name: String, value: String) = CardModUnset.computed(name, value, scope, knowsAll)?.let(::filled)

        // As in the browser: the last `!important` declaration wins, else the last one. card-mod keeps the flag.
        fun rawProp(name: String): String? = declList.filter { it.first == name && CssDropped.keeps(name, it.second.replace(IMPORTANT, "")) }
            .let { v -> v.lastOrNull { IMPORTANT.containsMatchIn(it.second) } ?: v.lastOrNull() }
            ?.second?.replace(IMPORTANT, "")?.trim()?.takeIf { it.isNotEmpty() }
        fun prop(name: String): String? = rawProp(name)?.let { computed(name, it) }

        /** Among shorthand and longhand, importance wins, then source order. Return the name and resolved value. */
        fun winner(vararg names: String): Pair<String, String>? {
            var best: Triple<String, String, Pair<Boolean, Int>>? = null
            for ((index, decl) in declList.withIndex()) {
                val (name, value) = decl
                if (name !in names) continue
                // An invalid declaration is dropped before the cascade (`border: nonsense` hides no width).
                val clean = value.replace(IMPORTANT, "").trim()
                if (clean.isEmpty() || !borderDeclValid(name, clean) || !CssDropped.keeps(name, clean)) continue
                val key = IMPORTANT.containsMatchIn(value) to index
                val b = best
                if (b == null || key.first && !b.third.first || key.first == b.third.first && key.second > b.third.second) {
                    best = Triple(name, value, key)
                }
            }
            val (name, raw) = best ?: return null
            val value = raw.replace(IMPORTANT, "").trim().takeIf { it.isNotEmpty() } ?: return null
            // A border's sides see to a missing variable themselves ([parseBorderSides]).
            if (name.startsWith("border")) return name to filled(resolveValue(value, scope, 0))
            val result = computed(name, value) ?: return null
            // An invalid value after substitution clears the fill. Leave valid shorthands and unsupported functions as before.
            if ((name == "background" || name == "background-color") && CssVarCalls.contains(value) && !JINJA_PATTERN.containsMatchIn(css) &&
                !needsMissing(value) { it in scope } && CardModUnset.certainlyInvalidBackground(name, result)
            ) return name to "none"
            return name to result
        }

        val paddingBox = prop("padding")?.takeIf { CssLength.parseBox(it, allowPercent = false) != null }
        fun paddingSide(name: String) = if (paddingBox == null) prop(name)
            else winner(name, "padding")?.takeIf { it.first == name }?.second

        // `background` resets the image and the color; `background-image` and `background-color` set one each. Which
        // one paints is the cascade's call between the shorthand and that longhand.
        val image = winner("background-image", "background")
        val gradientText = image?.second?.takeIf { "gradient(" in it.lowercase(Locale.ROOT) }
        val gradient = gradientText?.takeIf { "linear-gradient" in it.lowercase(Locale.ROOT) }
            ?.let { parseBackground(it, 0) as? ThemeBackground.LinearGradient }
        val layers = gradientText?.let(CssBackground::parse)
        // `background: none` (the dashboard's usual "bare card") is a transparent fill.
        fun fill(v: String): Int? = if (v.trim().equals("none", ignoreCase = true)) 0 else CssColors.parse(v)
        val color = winner("background-color", "background")
        val bg = when {
            color == null -> null
            color.first == "background-color" -> fill(color.second)
            // A shorthand with a gradient: its own color, else transparent (the shorthand resets it).
            "gradient" in color.second.lowercase(Locale.ROOT) -> CssBackground.parse(color.second)?.color ?: 0
            else -> fill(color.second)
        }
        val radiusCss = prop("border-radius")
        val pageEm = theme?.inheritedFontPx ?: CssLength.HA_ROOT_FONT_PX
        val resolvedFont = CardModClasses.cardFontSize(cleaned)?.resolveSize(pageEm) { computed("font-size", it) }
        val fontSizeCss = resolvedFont?.css
        val fontSize = resolvedFont?.sizeDp
        val fontSizeImportant = fontSize != null && resolvedFont.beatsCard
        val fontReset = resolvedFont?.resets == true && fontSize == null
        val fontResetBeats = fontReset && resolvedFont.beatsCard
        // An em is of the card's own text: the size this style gives it (when it beats button-card's 1.2rem), else the one it has.
        val emFontDp = when {
            fontSize != null && (theme?.cardTextSize == null || fontSizeImportant) -> fontSize
            fontReset && (theme?.cardTextSize == null || fontResetBeats) -> pageEm
            else -> theme?.cardEm ?: CssLength.HA_ROOT_FONT_PX
        }
        val radius = radiusCss?.let { CssRadiusReader.fixed(it, emFontDp / CssLength.HA_ROOT_FONT_PX) }
        val opacity = prop("opacity")?.let { o ->
            if (o.endsWith("%")) o.dropLast(1).toFloatOrNull()?.div(100f) else o.toFloatOrNull()
        }?.coerceIn(0f, 1f)
        val blur = prop("backdrop-filter")?.let { bf ->
            BLUR.find(bf)?.groupValues?.get(1)?.toFloatOrNull()
        }
        // The `border` shorthand and each longhand compete in the cascade (`!important`, then the later one), per
        // component: `border-width: 8px; border: 0px solid` draws no border, `border: 0px; border-width: 8px` does.
        fun noBorder(v: String) = v.equals("none", ignoreCase = true) || v == "0"
        val widthWin = winner("border-width", "border")
        val bw: Float? = when {
            widthWin == null -> null
            widthWin.first == "border-width" -> borderWidthOrLegacy(widthWin.second, emFontDp)
            noBorder(widthWin.second) -> 0f
            else -> shorthandWidthDp(widthWin.second, emFontDp)
        }
        val colorWin = winner("border-color", "border")
        val bc: Int? = when {
            colorWin == null -> null
            colorWin.first == "border-color" -> CssColors.parse(colorWin.second)
            noBorder(colorWin.second) -> null
            else -> shorthandColor(colorWin.second)
        }

        val paddingInsets = CssLength.parseEdgeInsets(
            shorthand = paddingBox,
            top = paddingSide("padding-top"),
            right = paddingSide("padding-right"),
            bottom = paddingSide("padding-bottom"),
            left = paddingSide("padding-left"),
            emFontDp = emFontDp,
            allowAuto = false,
        )
        val padding = paddingInsets?.top
        val gap = winner("gap", "grid-gap", "row-gap")?.second
            ?.let { splitTopLevelSpaces(it).firstOrNull() }
            ?.let { borderWidthOrLegacy(it, emFontDp) }
        val fontWeight = prop("font-weight")?.let(::parseFontWeight)
        val fontFamily = prop("font-family")?.replace(Regex("\\s+"), " ")?.trim()
            ?.let { if (it.equals("initial", ignoreCase = true)) INITIAL_FONT_FAMILY else it }
            ?.takeUnless { it.lowercase(Locale.ROOT) in FONT_KEYWORDS }
        val letterSpacing = prop("letter-spacing")?.let { ls ->
            val m = LETTER_SPACING.find(ls) ?: return@let null
            val v = m.groupValues[1].toFloatOrNull() ?: return@let null
            when (m.groupValues[2].lowercase(Locale.ROOT)) {
                "em" -> v
                "rem" -> v * 16f / (fontSize ?: 16f)
                else -> v / (fontSize ?: 16f)
            }
        }
        val transitionMs = prop("transition")?.let(::parseOpacityTransitionMs)
        val position = prop("position")?.lowercase(Locale.ROOT)
        val transform = prop("transform")?.lowercase(Locale.ROOT).orEmpty().replace(" ", "")
        // Every translate in the list counts, as the checker reads it (`translate(0, 0) translate(0, -50%)` centers Y).
        val translates = TRANSLATE.findAll(transform).toList()
        val centerY = "translatey(-50%)" in transform || translates.any { it.groupValues[2] == "-50%" }
        val centerX = "translatex(-50%)" in transform || translates.any { it.groupValues[1] == "-50%" }

        val colorRaw = rawProp("color")
        val textColor = colorRaw?.let { computed("color", it) }?.let(CssColors::parse)
        return CardModStyle(
            backgroundColor = bg,
            borderRadiusDp = radius,
            borderRadiusCss = radiusCss?.cornerList(),
            borderWidthDp = bw,
            borderColor = bc,
            opacity = opacity,
            blurRadiusDp = blur,
            hasComplexSelectors = otherRules,
            backgroundGradient = gradient,
            backgroundLayers = layers,
            paddingDp = padding,
            paddingInsets = paddingInsets,
            gapDp = gap,
            fontSizeSp = fontSize?.takeIf { it > 0f },
            fontSizeImportant = fontSizeImportant,
            fontSizeCss = fontSizeCss,
            fontSizeZero = fontSize == 0f,
            fontWeight = fontWeight,
            fontFamily = fontFamily,
            letterSpacingEm = letterSpacing,
            transitionOpacityMs = transitionMs,
            positionFixed = position == "fixed" || position == "absolute",
            // `auto` (and `unset`, `initial`) is no inset: the overlay must not anchor the card to that edge.
            fixedTop = prop("top")?.let(::inset),
            fixedRight = prop("right")?.let(::inset),
            fixedBottom = prop("bottom")?.let(::inset),
            fixedLeft = prop("left")?.let(::inset),
            fixedWidth = prop("width")?.let(::inset),
            // An explicit `height: auto` is kept: the card's content height, unlike no height (a 100% card's viewport).
            // `initial` and `unset` are `auto` too: height isn't inherited, so both reset it to its initial value.
            fixedHeight = prop("height")?.let { if (it.trim().lowercase(Locale.ROOT) in NO_INSET) "auto" else it },
            heightImportant = declList.any { (name, value) -> name == "height" && IMPORTANT.containsMatchIn(value) && value.replace(IMPORTANT, "").trim().let { it.isNotEmpty() && CssDropped.keeps("height", it) } },
            minHeight = prop("min-height")?.takeUnless { it.trim().lowercase(Locale.ROOT) in NO_INSET || ZERO_LENGTH.matches(it.trim()) },
            maxHeight = prop("max-height")?.takeUnless { it.trim().lowercase(Locale.ROOT).let { v -> v in NO_INSET || v == "none" } },
            fixedToViewport = position == "fixed",
            fixedCenterY = centerY,
            fixedCenterX = centerX,
            textColor = textColor,
            textShadow = prop("text-shadow")?.let { css -> CssTextShadow.read(css, emFontDp).also { if (it == null && "{{" !in css) UnreadCss.note("text-shadow", css, variable = false) } }?.takeIf { it != CssTextShadow.NONE },
            textAlign = prop("text-align")?.lowercase(Locale.ROOT),
            customProperties = if (custom.isEmpty()) custom else custom.filterValues { !it.equals("initial", true) },
            rawCustomProperties = rawCustom,
            rawHostCustomProperties = hostRaw,
            rawCardCustomProperties = cardRaw,
            marginInsets = prop("margin")?.takeIf { CssLength.parseEdgeInsets(it, null, null, null, null, emFontDp, allowAuto = true) != null }.let { mb ->
                fun marginSide(name: String) = if (mb == null) prop(name) else winner(name, "margin")?.takeIf { it.first == name }?.second
                CssLength.parseEdgeInsets(mb, marginSide("margin-top"), marginSide("margin-right"), marginSide("margin-bottom"), marginSide("margin-left"), emFontDp, allowAuto = true)
            },
            elevationDp = prop("box-shadow")?.let { parseBoxShadowElevationDp(it, emFontDp) },
            boxShadow = prop("box-shadow"),
            borderSides = parseBorderSides(
                declList,
                em = emFontDp,
                resolve = { filled(resolveValue(it, scope, 0)) },
                exists = { !CssVarCalls.contains(it) || !needsMissing(it) { key -> key in scope } },
                currentInk = { textColor ?: parseColor(scope["primary-text-color"]) },
            ),
        ).also {
            it.textColorInherits = colorRaw != null && textColor == null && CssDropped.textColorInherits(colorRaw, css)
            it.fontSizeResets = fontReset
            it.fontSizeResetBeatsCard = fontResetBeats
        }
    }

    private val BORDER_SIDES = listOf("top", "right", "bottom", "left")

    /** The declarations that set one side of the border apart from the others, or every side's style. */
    private val SIDE_BORDER_NAMES: Set<String> = buildSet {
        add("border-style")
        for (s in BORDER_SIDES) {
            add("border-$s")
            add("border-$s-width")
            add("border-$s-style")
            add("border-$s-color")
        }
    }

    /** The width a side has whose variable doesn't exist. */
    private val INITIAL_WIDTH = Any()

    /** One to four values for top, right, bottom and left, as `border-width` and `padding` spread them. */
    private fun <T> fourSides(values: List<T>): List<T>? = when (values.size) {
        1 -> List(4) { values[0] }
        2 -> listOf(values[0], values[1], values[0], values[1])
        3 -> listOf(values[0], values[1], values[2], values[1])
        4 -> values
        else -> null
    }

    /**
     * The card's border side by side ([CardModStyle.borderSides]) from its declarations in source order ([decls], values
     * with any `!important`), or null when none sets a side apart or names a variable that doesn't exist. Every border declaration takes part, as in the
     * browser: `border`, `border-width`, `border-style` and `border-color` set all four sides, `border-left` and the
     * others one, and for each side and part (width, style, color) the cascade's winner counts: an `!important`
     * declaration beats a normal one, then the later one wins. A shorthand sets every part it doesn't name to its
     * initial value (`border-left: 4px red` has no style: none, so no border on that side; a missing width is
     * `medium`, a missing color `currentcolor`, the card's text color [currentColor]). Declarations CSS would drop as
     * invalid are left out ([borderDeclValid]); one that names a variable that doesn't exist ([exists]) isn't.
     */
    private fun parseBorderSides(decls: List<Pair<String, String>>, em: Float, resolve: (String) -> String, exists: (String) -> Boolean, currentInk: () -> Int?): CardModBorderSides? {
        fun valueOf(raw: String) = resolve(raw.replace(IMPORTANT, "").trim())
        fun tokens(v: String) = splitTopLevelSpaces(v.lowercase(Locale.ROOT))
        val engaged = decls.any { (name, raw) ->
            name in SIDE_BORDER_NAMES || (name == "border-width" || name == "border-color") && tokens(valueOf(raw)).size > 1 ||
                (name == "border" || name == "border-width" || name == "border-color") && CssVarCalls.contains(raw) && !exists(raw)
        }
        if (!engaged) return null
        val currentColor = currentInk()
        // Per part (0 width, 1 style, 2 color) and side (CSS order): the winning value and its cascade key.
        val win = Array(3) { arrayOfNulls<Any>(4) }
        val key = Array(3) { arrayOfNulls<Pair<Boolean, Int>>(4) }
        fun put(part: Int, side: Int, value: Any?, k: Pair<Boolean, Int>) {
            val b = key[part][side]
            if (b == null || k.first && !b.first || k.first == b.first && k.second > b.second) {
                key[part][side] = k
                win[part][side] = value
            }
        }
        fun color(t: String): Int? = if (t == "currentcolor") currentColor else CssColors.parse(t)
        for ((index, decl) in decls.withIndex()) {
            val (name, raw) = decl
            if (name != "border" && name != "border-width" && name != "border-color" && name !in SIDE_BORDER_NAMES) continue
            val k = IMPORTANT.containsMatchIn(raw) to index
            val value = valueOf(raw)
            val lower = value.lowercase(Locale.ROOT)
            val side = BORDER_SIDES.indexOfFirst { name == "border-$it" || name.startsWith("border-$it-") }
            // A variable that doesn't exist: the declaration still wins, and its parts are `unset`, so a side has no style.
            if (value.isEmpty() || !exists(raw)) {
                if (!CssVarCalls.contains(raw)) continue
                val only = listOf("-width", "-style", "-color").indexOfFirst(name::endsWith)
                for (s in if (side >= 0) listOf(side) else (0..3).toList()) for (part in if (only >= 0) listOf(only) else listOf(0, 1, 2)) {
                    put(part, s, when (part) { 0 -> INITIAL_WIDTH; 1 -> "none"; else -> currentColor }, k)
                }
                continue
            }
            val t = tokens(value)
            when {
                name == "border" || side >= 0 && name == "border-${BORDER_SIDES[side]}" -> {
                    if (!borderDeclValid("border", value)) continue
                    // `border: none` and `border: 0` are a style or a width, the other parts at their initial values.
                    // A width Vitro can't evaluate (such as `min(4px, 1vw)`) leaves Home Assistant's own border width.
                    val width = t.firstNotNullOfOrNull { borderWidthTokenDp(it, em) } ?: if (t.any { readBorderWidth(it, em) === BorderWidthSpec.Unread }) null else 3f
                    val style = t.firstOrNull { it in BORDER_STYLES } ?: "none"
                    val c = t.firstOrNull { borderWidthTokenDp(it, em) == null && it !in BORDER_STYLES && readBorderWidth(it, em) !== BorderWidthSpec.Unread }
                    val col = if (c == null) currentColor else color(c)
                    for (s in if (side >= 0) listOf(side) else (0..3).toList()) {
                        put(0, s, width, k)
                        put(1, s, style, k)
                        put(2, s, col, k)
                    }
                }
                name == "border-width" -> {
                    if (!borderDeclValid(name, value)) continue
                    fourSides(t.map { borderWidthTokenDp(it, em) })?.forEachIndexed { s, w -> if (w != null) put(0, s, w, k) }
                }
                name == "border-style" -> {
                    if (!t.all { it in BORDER_STYLES }) continue
                    fourSides(t)?.forEachIndexed { s, v -> put(1, s, v, k) }
                }
                name == "border-color" -> {
                    if (!borderDeclValid(name, value)) continue
                    fourSides(t.map(::color))?.forEachIndexed { s, c -> put(2, s, c, k) }
                }
                name.endsWith("-width") -> {
                    val w = t.singleOrNull()?.let { borderWidthTokenDp(it, em) } ?: continue
                    put(0, side, w, k)
                }
                name.endsWith("-style") -> {
                    val v = t.singleOrNull()?.takeIf { it in BORDER_STYLES } ?: continue
                    put(1, side, v, k)
                }
                name.endsWith("-color") -> {
                    if (t.size != 1 || !borderDeclValid("border-color", value)) continue
                    put(2, side, color(t[0]), k)
                }
            }
        }
        fun side(s: Int) = CardModBorderSide(
            widthDp = if (win[0][s] === INITIAL_WIDTH) 3f else win[0][s] as Float?,
            style = win[1][s] as String?,
            color = win[2][s] as Int?,
            initialWidth = win[0][s] === INITIAL_WIDTH,
        )
        return CardModBorderSides(side(0), side(1), side(2), side(3))
    }

    /**
     * One entry of a card's `card_mod.style` selector map, such as `"ha-markdown$"` or `"hui-clock-card-digital$"`
     * (the CSS card-mod injects into that element's shadow root). A plain-string style only has `"."`.
     */
    fun cardModSheet(cardMod: JSONObject?, key: String): String? {
        val style = cardMod?.opt("style") ?: return null
        val raw = when {
            style is String -> style.takeIf { key == "." }
            style is JSONObject -> style.opt(key) as? String
            else -> null
        }
        return raw?.takeIf { it.isNotBlank() }
    }

    /**
     * Splits a CSS sheet into `(selector, declarations)` rules the way the browser reads it: comments and Jinja
     * dropped, `!important` stripped from the value (see [cssRulesImportant] for the flag), bare top-level declarations dropped (they are not valid CSS, so card-mod's
     * `<style>` ignores them). A comma selector list stays one rule; declarations keep source order.
     */
    fun cssRules(css: String): List<Pair<String, List<Pair<String, String>>>> =
        cssRulesImportant(css).map { (sel, decls) -> sel to decls.map { (n, v, _) -> n to v } }

    /** [cssRules] with each declaration's `!important` flag kept, for code that resolves the cascade. */
    fun cssRulesImportant(css: String): List<Pair<String, List<Triple<String, String, Boolean>>>> {
        val cleaned = JINJA_PATTERN.replace(stripCssComments(css), " ")
        val out = ArrayList<Pair<String, List<Triple<String, String, Boolean>>>>()
        var depth = 0
        var segStart = 0
        var bodyStart = 0
        var selector = ""
        val quoted = quotedChars(cleaned)
        for (i in cleaned.indices) {
            if (quoted[i]) continue
            when (cleaned[i]) {
                '{' -> {
                    if (depth == 0) {
                        selector = cleaned.substring(segStart, i).trim()
                        bodyStart = i + 1
                    }
                    depth++
                }
                '}' -> if (depth > 0) {
                    depth--
                    if (depth == 0) {
                        val decls = splitDeclarations(cleaned.substring(bodyStart, i)).mapNotNull { d ->
                            val c = d.indexOf(':').takeIf { it > 0 } ?: return@mapNotNull null
                            val name = d.substring(0, c).trim().lowercase(Locale.ROOT)
                            val rawValue = d.substring(c + 1)
                            val value = rawValue.replace(IMPORTANT, "").trim()
                            if (name.isEmpty() || value.isEmpty()) null else Triple(name, value, IMPORTANT.containsMatchIn(rawValue))
                        }
                        if (selector.isNotEmpty() && !selector.startsWith("@")) out += selector to decls
                        segStart = i + 1
                    }
                }
                ';' -> if (depth == 0) segStart = i + 1
            }
        }
        return out
    }

    internal val IMPORTANT = Regex("""\s*!\s*important\s*$""", RegexOption.IGNORE_CASE)

    /**
     * The raw `card_mod.style` of a card: a string, or the `"."` entry of a selector map (the card itself).
     * Null when the card has none.
     */
    fun cardModStyleString(cardMod: JSONObject?): String? {
        cardMod ?: return null
        val style = cardMod.opt("style")
        val raw = when (style) {
            is String -> style
            is JSONObject -> style.opt(".") as? String
            else -> null
        }
        return raw?.takeIf { it.isNotBlank() }
    }

    /** Static parse of a card's `card_mod` (templates stripped), for layout decisions such as pinning. */
    fun parseCardMod(cardMod: JSONObject?, vars: Map<String, String>, theme: ResolvedTheme? = null): CardModStyle =
        selectedStyle(cardMod, null, vars, cardModStyleString(cardMod), theme)?.let { parseCardMod(it, vars, theme) } ?: CardModStyle()

    fun cardStyle(raw: JSONObject, vars: Map<String, String>, css: String? = cardModStyleString(raw.optJSONObject("card_mod")), theme: ResolvedTheme? = null): String? =
        selectedStyle(raw.optJSONObject("card_mod"), raw, vars, css, theme)

    private fun selectedStyle(mod: JSONObject?, raw: JSONObject?, vars: Map<String, String>, css: String?, theme: ResolvedTheme?): String? {
        val sheet = theme?.sheet
        return CardModClasses.select(sheet?.raw ?: vars["card-mod-card"], css, mod, raw, sheet)
    }

    fun cardStyleForLayout(raw: JSONObject, vars: Map<String, String>, theme: ResolvedTheme? = null, css: String? = cardModStyleString(raw.optJSONObject("card_mod")), hasHaCard: Boolean = raw.text("type") !in NO_HA_CARD): CardModStyle =
        cardStyle(raw, vars, css, theme)?.let { if (hasHaCard) it else withoutHaCard(it) }?.let { parseCardMod(it, vars, if (hasHaCard) theme else theme?.withoutCardModFont) } ?: CardModStyle()

    /** Home Assistant's stacks have no `ha-card`, and the ones of the cards in them are in shadow roots a rule on the stack doesn't reach. */
    private val NO_HA_CARD = setOf("vertical-stack", "horizontal-stack", "grid")
    private val HA_CARD = Regex("""(?i)(?<![\w.#-])ha-card(?![\w-])""")

    /** [css] without what it says of an `ha-card`: on such a card only `:host` is the card (#4281). */
    internal fun withoutHaCard(css: String): String {
        if (!HA_CARD.containsMatchIn(css)) return css
        val kept = StringBuilder()
        forEachRule(stripCssComments(css)) { selector, sheet, start, end ->
            val left = selectorList(selector).filterNot(HA_CARD::containsMatchIn)
            if (left.isNotEmpty()) kept.append(left.joinToString(",")).append('{').append(sheet, start, end).append('}')
        }
        return kept.toString()
    }

    internal fun selectorList(selector: String) = CssSelector.splitTopLevel(selector, ',')

    internal inline fun forEachRule(css: String, visit: (String, String, Int, Int) -> Unit) {
        var depth = 0
        var segStart = 0
        var bodyStart = 0
        var selector = ""
        val quoted = quotedChars(css)
        for (i in css.indices) {
            if (quoted[i]) continue
            when (css[i]) {
                '{' -> {
                    if (depth == 0) {
                        selector = css.substring(segStart, i).trim()
                        bodyStart = i + 1
                    }
                    depth++
                }
                '}' -> if (depth > 0) {
                    depth--
                    if (depth == 0) {
                        visit(selector, css, bodyStart, i)
                        segStart = i + 1
                    }
                }
                // A declaration outside any rule is not valid CSS: card-mod's <style> drops it, so Vitro does too.
                ';' -> if (depth == 0) segStart = i + 1
            }
        }
    }

    /**
     * True when [selector] (a comma list) styles the card itself: `ha-card`, `:host`, `:host ha-card`, `ha-card.x`.
     * A compound that goes on to a descendant or sibling (`ha-card.x .primary`) styles something inside the card,
     * not the card.
     */
    internal fun isHostSelector(selector: String): Boolean = CssSelector.splitTopLevel(selector, ',').any { raw ->
        val s = raw.trim().lowercase(Locale.ROOT).replace(WHITESPACE, " ")
        s == "ha-card" || s == ":host" || s == "." || CardModClasses.targetsCard(s) || s == ":host ha-card" || s == ":host > ha-card" ||
            (s.startsWith("ha-card") && s.length > 7 && s[7] in ".[#" && !INTERACTION.containsMatchIn(s) &&
                !hasCombinator(s) && !PSEUDO_ELEMENT.containsMatchIn(s.replace(ATTRIBUTE, "[]")))
    }

    private val NO_INSET = setOf("auto", "unset", "initial")
    private val ZERO_LENGTH = Regex("""0+(\.0*)?([a-z]+|%)?""", RegexOption.IGNORE_CASE)
    private val ATTRIBUTE = Regex("""\[[^\]]*\]""")

    private fun inset(value: String): String? = value.takeUnless { it.trim().lowercase(Locale.ROOT) in NO_INSET }

    /** States a card is in only while touched or focused: a rule for one isn't the card at rest. */
    private val INTERACTION = Regex(""":(hover|active|focus|focus-visible|focus-within)\b""")

    /** `::before`, `::part()` and the legacy one-colon forms: they style a box inside the card, not the card. */
    private val PSEUDO_ELEMENT = Regex("""::|:(before|after|first-line|first-letter)\b""")

    /** True when [s] has a combinator (whitespace, `>`, `+`, `~`) outside brackets, parentheses and quotes. */
    internal fun hasCombinator(s: String): Boolean {
        var depth = 0
        var quote: Char? = null
        for (c in s) {
            when {
                quote != null -> if (c == quote) quote = null
                c == '"' || c == '\'' -> quote = c
                c == '(' || c == '[' -> depth++
                c == ')' || c == ']' -> if (depth > 0) depth--
                depth == 0 && (c == ' ' || c == '>' || c == '+' || c == '~') -> return true
            }
        }
        return false
    }

    internal fun parseFontWeight(raw: String): Int? = when (raw.trim().lowercase(Locale.ROOT)) {
        "thin" -> 100
        "light", "lighter" -> 300
        "normal", "regular" -> 400
        "medium" -> 500
        "semibold", "semi-bold" -> 600
        "bold", "bolder" -> 700
        else -> raw.trim().toFloatOrNull()?.toInt()?.coerceIn(1, 1000)
    }

    /** `opacity 0.8s ease`, `all 400ms`, or a bare `0.3s` → ms; null when no item covers opacity. */
    private fun parseOpacityTransitionMs(raw: String): Long? {
        for (item in splitTopLevelCommas(raw)) {
            val tokens = splitTopLevelSpaces(item.trim().lowercase(Locale.ROOT))
            val first = tokens.firstOrNull() ?: continue
            val covers = first == "opacity" || first == "all" || TIME_PATTERN.matches(first)
            if (!covers) continue
            val time = tokens.firstNotNullOfOrNull { TIME_PATTERN.matchEntire(it) } ?: continue
            val v = time.groupValues[1].toDoubleOrNull() ?: continue
            val ms = if (time.groupValues[2] == "ms") v else v * 1000.0
            return ms.toLong().coerceIn(0L, 3000L)
        }
        return null
    }

    internal fun splitTopLevelSpaces(s: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        val cur = StringBuilder()
        for (c in s) {
            when {
                c == '(' -> { depth++; cur.append(c) }
                c == ')' -> { if (depth > 0) depth--; cur.append(c) }
                c.isWhitespace() && depth == 0 -> if (cur.isNotEmpty()) { out += cur.toString(); cur.clear() }
                else -> cur.append(c)
            }
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    internal fun splitTopLevelCommas(s: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        var start = 0
        for (i in s.indices) {
            when (s[i]) {
                '(' -> depth++
                ')' -> if (depth > 0) depth--
                ',' -> if (depth == 0) {
                    out += s.substring(start, i)
                    start = i + 1
                }
            }
        }
        if (start < s.length) out += s.substring(start)
        return out
    }
}

internal fun String.cornerList(): String? = takeIf { any { c -> c.isWhitespace() || c == '%' || c == '/' } }
