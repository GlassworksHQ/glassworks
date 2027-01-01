/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.BubblePopUps
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaDropdown
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.plainCardColor
import dev.glassworks.engine.vitro.ui.styleVars
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import org.json.JSONObject

/** HA puts a view theme on hui-view-container, below the body that Bubble's scripts read. */
internal val VitroCardContext.bubblePageTheme: ResolvedTheme
    get() = scope.build.pageTheme?.takeIf { scope.beside == null }?.invoke() ?: theme

/**
 * Bubble's colors and radii, from the theme's variables (or a card's own) and Bubble's defaults. [own]: the `--bubble-*`
 * the card's `styles` set on itself ([BubbleLook.vars]).
 */
internal class BubbleColors private constructor(
    private val ctx: VitroCardContext,
    private val vars: Map<String, String>,
    /** The card type in its stylesheet's own names (`--bubble-button-border-radius`). */
    private val type: String,
    /**
     * A pop-up's header button reads `--bubble-pop-up-main-background-color` (`cards/pop-up/styles.css:856`), not
     * `--bubble-main-background-color`: `_createOrReusePopUpContainer` (`cards/pop-up/create.js:145`) moves the
     * pop-up stylesheet into `.bubble-pop-up-container` after `.bubble-header-container`, so in DOM tree order
     * `.bubble-button-card-container` beats `base-card/styles.css:76` `.bubble-container`.
     */
    private val popUpHeader: Boolean,
    pageOnly: Boolean,
) {
    constructor(
        ctx: VitroCardContext,
        own: Map<String, String> = emptyMap(),
        type: String = "button",
        popUpHeader: Boolean = false,
    ) : this(ctx, ctx.styleVars(own), type, popUpHeader, pageOnly = own.isEmpty() && ctx.cardVars.isEmpty() && ctx.bubblePageTheme.sizedFor(BubblePopUps.TYPE) === ctx.theme)

    /**
     * Page-level (`<body>`) variables alone: Bubble's scripts read a color to compare or mix with from the page's
     * `<body>` (`resolveCssVariable`, tools/utils.js), never seeing the card's own or an enclosing pop-up's variables,
     * where its stylesheets read them on the card.
     */
    private val page: BubbleColors = if (pageOnly) this else {
        val theme = ctx.bubblePageTheme.sizedFor(BubblePopUps.TYPE)
        val body = if (theme === ctx.theme && ctx.cardVars.isEmpty()) ctx
            else VitroCardContext(ctx.session, ctx.scope.copy(theme = theme, cardVars = emptyMap()))
        BubbleColors(body, theme.vars, type, popUpHeader, pageOnly = true)
    }

    /** The card type's own variable for [part]. */
    private fun mine(part: String): String = "bubble-" + type + "-" + part

    private fun v(name: String): String? = vars[name]?.trim()?.takeIf { it.isNotEmpty() }
    private fun color(name: String): Int? = ThemeResolver.parseColor(v(name))
    private fun firstColor(vararg names: String): Int? = names.firstNotNullOfOrNull { color(it) }

    /**
     * What a `background-color` of `var(--a, var(--b, …))` paints: the first of [names] that has a value, and nothing where
     * that's no color (a gradient, an image). The next name is only for one without a value (#3676). A color Vitro can't
     * read (`oklch()`) is passed over. Null when none is left.
     */
    private fun paint(vararg names: String): Int? = names.firstNotNullOfOrNull { n -> v(n)?.let { ThemeResolver.parseColor(it) ?: if (UNREAD.containsMatchIn(it)) null else NONE } }

    /** The same for a `color`: what's no color leaves the text's. */
    private fun textPaint(vararg names: String): Int? = paint(*names)?.let { if (it == NONE) primaryText else it }
    private fun px(name: String): Float? = v(name)?.removeSuffix("px")?.trim()?.toFloatOrNull()

    private val primaryText: Int get() = ctx.theme.primaryTextColor
    private val textLight: Boolean get() = luminance(primaryText) > 0.5

    /** `--bubble-button-main-background-color`, `--bubble-main-background-color`, `--background-color-2`, `--secondary-background-color` (pop-up header: `--bubble-pop-up-main-background-color`, `--bubble-secondary-background-color`, `--background-color`, `--secondary-background-color`). */
    fun mainBackground(): Int = if (popUpHeader) {
        paint("bubble-pop-up-main-background-color", "bubble-secondary-background-color", "background-color")
            ?: ctx.theme.secondaryBackgroundColor
    } else {
        paint(mine("main-background-color"), "bubble-main-background-color", "background-color-2")
            ?: ctx.theme.secondaryBackgroundColor
    }

    /** `--bubble-button-icon-background-color` … `--card-background-color`, then `--ha-card-background` when masked. */
    fun iconBackground(): Int = paint(
        mine("icon-background-color"), "bubble-icon-background-color", "bubble-secondary-background-color",
        "card-background-color", "ha-card-background",
    ) ?: ctx.theme.plainCardColor

    // ---- a media player's (cards/media-player/styles.css)

    /** Its buttons' corners, and its own (the slider's too). */
    fun mediaButtonRadius(rowHeight: Float): Float = px("bubble-media-player-buttons-border-radius") ?: px("bubble-border-radius") ?: rowHeight / 2f
    fun mediaRadius(rowHeight: Float): Float = buttonRadius(rowHeight)
    fun mediaButtonBackground(): Int = paint("bubble-media-player-button-background-color") ?: NONE
    fun mediaSliderBackground(): Int = paint(
        "bubble-media-player-slider-background-color", "bubble-icon-background-color", "bubble-secondary-background-color",
        "card-background-color", "ha-card-background",
    ) ?: ctx.theme.plainCardColor

    /** `var(--bubble-accent-color, var(--bubble-default-color))`. */
    fun accentColor(): Int = accent(false)

    /** The separator's line: `--bubble-line-background-color`, `--ha-card-background-color`, `--secondary-background-color`. */
    fun lineColor(): Int = paint("bubble-line-background-color", "ha-card-background-color") ?: ctx.theme.secondaryBackgroundColor

    fun buttonRadius(rowHeight: Float): Float = px(mine("border-radius")) ?: px("bubble-border-radius") ?: rowHeight / 2f

    /** The icon container's corners in px, or null for Bubble's default 50% (a circle). */
    fun iconRadius(): Float? = px(mine("icon-border-radius")) ?: px("bubble-icon-border-radius") ?: px("bubble-border-radius")

    /** `var(--bubble-accent-color, var(--bubble-default-color))` (with the button's own first on its background). */
    private fun accent(button: Boolean): Int =
        (if (button) paint("bubble-button-accent-color", "bubble-accent-color") else paint("bubble-accent-color")) ?: defaultColor(ctx.theme)

    /** `isStateOn`. */
    fun isStateOn(s: EntityState): Boolean {
        val state = s.state.lowercase()
        if (s.domain == "water_heater") return state != "" && state != "off" && state != "unknown" && state != "unavailable"
        if (state in ACTIVE) return true
        val n = jsNumber(state)
        return (n != null && n != 0.0) || s.unit?.contains('°') == true
    }

    /**
     * The icon's color while on (`changeIcon`): `var(--bubble-icon-color, getIconColor)`. `getIconColor`: no entity, a
     * degree unit or a digit in the state gives `var(--bubble-icon-color)`, unset by default, so the text color;
     * a light its own color (Bubble's warm white without one), scaled down a step on a light theme; anything else
     * the accent color.
     */
    fun iconColor(s: EntityState, raw: JSONObject): Int {
        if (s.domain == "climate") return climateColor(s, raw) ?: primaryText
        textPaint("bubble-icon-color")?.let { return it }
        return baseIconColor(s, raw)?.takeIf { it != NONE } ?: primaryText
    }

    /**
     * `getClimateColor`: what a climate does now, or with `state_color` the mode it's in; null keeps the text's color.
     * A humidifier's and a water heater's icon is the accent color on a button, as any other's: only Bubble's climate card
     * has theirs. Home Assistant declares `--state-climate-fan_only-color`, which isn't the name read here, so on its page
     * a fan alone is `--state-active-color`.
     */
    private fun climateColor(s: EntityState, raw: JSONObject): Int? {
        val asked = raw.optBoolean("state_color", false)
        val action = s.attributes["hvac_action"]
        fun mode(property: String): Int? = listOf("bubble-$property", property, "state-climate-active-color", "state-active-color")
            .firstNotNullOfOrNull { color(it) ?: HaStateColor.property(ctx, it) }
        return when {
            s.state == "fan_only" -> mode("state-climate-fan-only-color")
            s.state == "dry" -> mode("state-climate-dry-color")
            action == "cooling" || asked && s.state == "cool" -> mode("state-climate-cool-color")
            action == "heating" || asked && s.state == "heat" -> mode("state-climate-heat-color")
            !asked || s.state == "off" || s.state == "unknown" -> null
            s.state == "auto" -> mode("state-climate-auto-color")
            s.state == "heat_cool" -> mode("state-climate-heat-cool-color")
            else -> firstColor("bubble-climate-accent-color", "bubble-accent-color") ?: HaStateColor.property(ctx, "accent-color")
        }
    }

    /** `var(--bubble-icon-color)`, or null. */
    private fun iconVariable(): Int? = paint("bubble-icon-color")

    /** A degree unit or a digit in the state: `getIconColor` gives the card's own entity only `var(--bubble-icon-color)`. */
    private fun isPlain(s: EntityState): Boolean = s.unit?.contains('°') == true || DIGIT.containsMatchIn(s.state)

    /** `getIconColor` resolved, or null for its `var(--bubble-icon-color)` (unset). */
    private fun baseIconColor(s: EntityState, raw: JSONObject): Int? {
        if (isPlain(s)) return null
        val useAccent = raw.optBoolean("use_accent_color", false)
        if (s.domain != "light" || useAccent) return accent(false)
        return lightColor(s)
    }

    /** A light's own color, Bubble's warm white without one, a step darker on a light theme. */
    private fun lightColor(s: EntityState): Int {
        val themeLight = luminance(page.iconBackground()) > 0.5
        val brightness = if (themeLight) 0.8 else 1.0
        val white = adjust(rgb(225, 225, 210), brightness)
        val lightWhite = paint("bubble-light-color", "bubble-light-white-color") ?: white
        val rgb = rgbColor(s) ?: return lightWhite
        return if (closeToWhite(rgb)) lightWhite else (paint("bubble-light-color") ?: adjust(rgb, brightness))
    }

    /** `changeButton`: the background's color and opacity. Only a `switch` that is on is colored. */
    fun buttonBackground(buttonType: String, s: EntityState?, raw: JSONObject): Pair<Int, Float> {
        if (buttonType != "switch" || s == null || !isStateOn(s)) return 0 to 0.5f
        val state = s.state.lowercase()
        if (state == "unlocked" || state == "error") {
            return (color("red-color") ?: ctx.theme.color("red-color")) to 1f
        }
        val useAccent = raw.optBoolean("use_accent_color", false)
        if (s.domain == "light" && !useAccent) {
            // `getStateSurfaceColor`: the light's color, a step darker under a light text (lighter under a dark one).
            val base = page.baseIconColor(s, raw)?.takeIf { it != NONE } ?: page.accent(false)
            return step(base, if (textLight) 0.84 else 1.16) to 0.7f
        }
        return accent(true) to 1f
    }

    /** `updateSliderStyle`: a slider's fill and its opacity, a light's own color or the accent color. */
    fun sliderFill(s: EntityState?, card: JSONObject): Pair<Int, Float> = when {
        // A number has no color of its own (`getIconColor`): the icon's, or what the fill's own rule falls back to.
        s != null && isStateOn(s) && isPlain(s) -> (iconVariable() ?: accent(true)) to 1f
        s == null || s.domain != "light" || card.optBoolean("use_accent_color", false) -> accent(false) to 1f
        !isStateOn(s) -> lightColor(s) to 0.7f
        // Compared with the card's own background, which a slider button keeps a transparent black.
        else -> surface(s, JSONObject(), card, ownEntity = true, behind = rgb(0, 0, 0)) to 0.7f
    }

    /** What a slider button's sub-buttons step away from: its fill (`updateBackground`), the accent color under a light's gradient. */
    fun behindOnSlider(s: EntityState?, card: JSONObject): Int =
        if (s != null && isStateOn(s) && (card.truthyText("light_slider_type") ?: "brightness") != "brightness") accent(false)
        else sliderFill(s, card).first

    /** Only a nested slider reads the fill variable on the page instead of its computed color. */
    fun behindInlineSlider(s: EntityState?, card: JSONObject): Int? =
        if (s != null && isStateOn(s)) page.behindOnSlider(s, card) else null

    /** A sub-button's corners: `--bubble-sub-button-border-radius`, `--bubble-border-radius`, else round. */
    fun subButtonRadius(): Float = px("bubble-sub-button-border-radius") ?: px("bubble-border-radius") ?: 18f

    /** A sub-button's menu (components/dropdown/styles.css). */
    fun menu(): HaDropdown.Placement.Styled {
        val round = px("bubble-select-list-border-radius") ?: px("bubble-border-radius")
        val background = paint(
            "bubble-select-list-background-color", "bubble-select-main-background-color", "bubble-main-background-color", "card-background-color",
        ) ?: ctx.theme.plainCardColor
        val accent = paint("bubble-select-list-item-accent-color", "bubble-list-item-accent-color") ?: accent(false)
        return HaDropdown.Placement.Styled(px("bubble-select-list-width") ?: 200f, round ?: 32f, round ?: 24f, background, accent)
    }

    /** The border of a sub-button whose menu is open, and its corners: one Vitro can't read is Bubble's own. */
    fun menuBorder(): Pair<BubbleLook.Border?, Float> {
        val given = v("bubble-select-border")?.let { BubbleFrame.border(it, primaryText) }
        val line = if (given == null) BubbleLook.Border(2f, accent(false)) else given.takeIf { it.width > 0f }
        return line to (px("bubble-border-radius") ?: 18f)
    }

    /** A sub-button's background (null: none) and the color of its text and icon. */
    class SubLook(val background: Int?, val text: Int)

    /**
     * `updateBackground`: a state that is on colors the sub-button of [s], `getStateSurfaceColor` a step away from
     * [cardColor] when the card behind it has nearly the same; its text is then light or dark, whichever reads better
     * ([tone]). [ownEntity]: it shows the card's own entity. A [menu]'s stays as it is when off, under that text.
     */
    fun subButton(s: EntityState?, raw: JSONObject, card: JSONObject, ownEntity: Boolean, cardColor: Int?, menu: Boolean = false): SubLook {
        if (!raw.optBoolean("show_background", true)) return SubLook(null, primaryText)
        if (s == null || !isStateOn(s) || !raw.optBoolean("state_background", true)) {
            return SubLook(paint("bubble-sub-button-background-color") ?: plainBackground(), primaryText)
        }
        val on = if (s.state.lowercase() == "unlocked" || s.state.lowercase() == "error") color("red-color") ?: ctx.theme.color("red-color") else surface(s, raw, card, ownEntity, cardColor)
        // `.is-select.background-on`.
        return SubLook(if (menu) paint("bubble-select-arrow-background-color") ?: plainBackground() else on, tone(on))
    }

    /** getIconColor returns before setting .is-light for a degree unit or a digit in the state. */
    fun lightSliderHost(card: JSONObject, host: EntityState?): Boolean =
        host?.domain == "light" && !card.optBoolean("use_accent_color") && !isPlain(host) &&
            card.opt("button_type") != "name" && (card.opt("card_type") == "button" || card.opt("card_type") == "pop-up")

    /** components/slider/changes.js compares the two surfaces before painting the inline fill. */
    fun subSliderFill(s: EntityState?, raw: JSONObject, behind: Int?, lightHost: Boolean): Pair<Int, Float> {
        val light = s?.domain == "light" && !raw.optBoolean("use_accent_color")
        if (s == null || !isStateOn(s)) return if (lightHost) (paint("bubble-light-color") ?: rgb(225, 225, 210)) to 0.7f else accent(false) to 1f
        // buildSubSliderConfig (types/slider/index.js:12-40) does not pass light_background; keep raw as card for use_accent_color.
        val color = surface(s, JSONObject(), raw, ownEntity = true, behind, slider = true)
        // .is-light .bubble-range-fill follows the parent. The more specific sub-slider light rule wins over it.
        return color to if (lightHost && !light) 0.7f else 1f
    }

    fun overlayRadius(large: Boolean, rowHeight: Float): Float = if (large) subButtonRadius()
        else px("bubble-sub-slider-border-radius") ?: px("bubble-border-radius") ?: rowHeight / 2f

    fun subSliderBackground(): Int = paint("bubble-sub-slider-background-color") ?: plainBackground()

    private fun plainBackground(): Int =
        paint("bubble-icon-background-color", "bubble-secondary-background-color", "card-background-color") ?: ctx.theme.plainCardColor

    private fun surface(s: EntityState, raw: JSONObject, card: JSONObject, ownEntity: Boolean, behind: Int?, slider: Boolean = false): Int {
        val light = s.domain == "light" && raw.optBoolean("light_background", true) && !card.optBoolean("use_accent_color", false)
        // `getIconColor` gives the card's own temperature or number no color but the theme's for icons, else the accent paints.
        val number = ownEntity && isPlain(s)
        // What it's compared by (`resolveSurfaceRgb`): the accent color where that one is no color.
        val base = (if (light && !number) page.lightColor(s) else page.iconVariable().takeIf { number })?.takeIf { it != NONE } ?: page.accent(false)
        val painted = if (light) step(base, if (textLight) 0.84 else 1.16) else base
        val blends = painted != NONE && behind != null && abs(r(painted) - r(behind)) + abs(g(painted) - g(behind)) + abs(b(painted) - b(behind)) <= 15
        // The accent color that needs no step stays a `var()`, which the card's own then answers.
        val fill = if (light) painted else iconVariable().takeIf { number } ?: accent(false)
        return if (blends) adjust(if (slider) fill else painted, if (textLight) 0.92 else 1.08) else fill
    }

    /** `getSurfaceIconTone` and `setToneClasses`: the theme's text color, or the other tone where that reads better by contrast. */
    private fun tone(surface: Int): Int {
        if (surface == NONE) return primaryText
        val on = relativeLuminance(surface)
        val light = relativeLuminance(if (textLight) primaryText else -1)
        val dark = relativeLuminance(if (textLight) rgb((r(surface) * 0.35).roundToInt(), (g(surface) * 0.35).roundToInt(), (b(surface) * 0.35).roundToInt()) else primaryText)
        val darkReads = contrast(on, dark) > contrast(on, light)
        return when {
            darkReads && textLight -> color("bubble-sub-button-dark-text-color") ?: 0xA6000000.toInt()
            !darkReads && !textLight -> color("bubble-sub-button-light-text-color") ?: -1
            else -> primaryText
        }
    }

    private fun relativeLuminance(c: Int): Double {
        fun linear(v: Int) = (v / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * linear(r(c)) + 0.7152 * linear(g(c)) + 0.0722 * linear(b(c))
    }
    private fun contrast(a: Double, b: Double) = (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)

    private fun rgbColor(s: EntityState): Int? {
        val a = s.attributes["rgb_color"] ?: return null
        val list = when (a) {
            is org.json.JSONArray -> (0 until a.length()).map { a.opt(it) }
            is List<*> -> a
            else -> return null
        }
        if (list.size != 3) return null
        val c = list.map { (it as? Number)?.toDouble() ?: return null }
        return rgb(c[0].roundToInt(), c[1].roundToInt(), c[2].roundToInt())
    }

    private fun closeToWhite(c: Int): Boolean = listOf(r(c), g(c), b(c)).all { abs(it - 255) <= 40 }

    /** The color behind a switch as its sub-buttons compare theirs with it. */
    fun behindSubButtons(buttonType: String, s: EntityState?, raw: JSONObject): Int = page.buttonBackground(buttonType, s, raw).first

    /** [adjust], of what paints something. */
    private fun step(c: Int, k: Double): Int = if (c == NONE) NONE else adjust(c, k)

    companion object {
        /** No background at all. */
        const val NONE = 0

        /** A color in a form [ThemeResolver.parseColor] doesn't know. */
        val UNREAD = Regex("""^(?:color-mix|color|light-dark|lab|lch|oklab|oklch|hwb|rgba?|hsla?)\(""", RegexOption.IGNORE_CASE)

        /** `createBubbleDefaultColor`: Bubble's blue (0, 145, 255) mixed 70/30 with `--primary-background-color`. */
        fun defaultColor(theme: ResolvedTheme): Int {
            val bg = ThemeResolver.parseColor(theme.vars["primary-background-color"]) ?: theme.backgroundColor
            fun mix(c: Int, b: Int) = jsRound(c * 0.7 + b * 0.3).toInt()
            return rgb(mix(0, r(bg)), mix(145, g(bg)), mix(255, b(bg)))
        }

        private val ACTIVE = setOf(
            "on", "open", "opening", "closing", "cleaning", "true", "home", "playing", "locked", "unlocked", "occupied",
            "available", "running", "active", "connected", "online", "mowing", "edgecut", "starting", "heat", "cool", "dry",
            "heat_cool", "fan_only", "auto", "alarm", "error",
        )
        private val DIGIT = Regex("\\d+")

        fun r(c: Int) = (c shr 16) and 0xFF
        fun g(c: Int) = (c shr 8) and 0xFF
        fun b(c: Int) = c and 0xFF
        fun rgb(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

        /** Bubble's `calculateLuminance` (gamma kept): (0.2126 R + 0.7152 G + 0.0722 B) / 255. */
        fun luminance(c: Int): Double = (0.2126 * r(c) + 0.7152 * g(c) + 0.0722 * b(c)) / 255.0

        /** `adjustColor`: each channel times [k], rounded, capped at 255. */
        fun adjust(c: Int, k: Double): Int = rgb(min(255L, jsRound(r(c) * k)).toInt(), min(255L, jsRound(g(c) * k)).toInt(), min(255L, jsRound(b(c) * k)).toInt())

        private fun jsRound(v: Double): Long = floor(v + 0.5).toLong()

        /** JavaScript's `Number(text)` for a state: null for NaN. */
        fun jsNumber(text: String): Double? {
            val t = text.trim()
            if (t.isEmpty()) return 0.0
            return t.toDoubleOrNull()?.takeIf { !it.isNaN() && !t.endsWith("f", true) && !t.endsWith("d", true) }
        }
    }
}

/** create.js updatePopupColor and backdrop.js read body colors. The inline variable also reaches web cards. */
internal class BubblePopUpColors(private val page: ResolvedTheme, raw: JSONObject) {
    private fun color(name: String) = ThemeResolver.parseColor(page.vars[name])
    private val card = color("ha-card-background") ?: color("card-background-color") ?: page.secondaryBackgroundColor
    private val base = raw.text("bg_color")?.let { CssVarCalls.singleName(it)?.let(::color) ?: ThemeResolver.parseColor(it) } ?: card
    private val opacity = (raw.opt("bg_opacity")?.toString()?.toFloatOrNull() ?: 88f).coerceIn(0f, 100f) / 100f
    val surface = shade(base, opacity, 1.02f)
    val backdrop = shade(card, 0.8f, 0.6f)
    val surfaceCss: String get() = "#" + Integer.rotateLeft(surface, 8).toUInt().toString(16).padStart(8, '0')

    private fun shade(c: Int, alpha: Float, light: Float): Int {
        fun channel(shift: Int) = min(255f, ((c ushr shift) and 255) * light).roundToInt() shl shift
        return ((alpha * 255f).roundToInt() shl 24) or channel(16) or channel(8) or channel(0)
    }
}
