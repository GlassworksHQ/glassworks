/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.LightColor
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.RowStateColor
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.CssVariables
import dev.glassworks.engine.vitro.theme.HaRootVars
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.styleVars
import java.util.Locale
import kotlin.math.roundToInt

/**
 * HA's state colors (`stateColorCss`, `common/entity/state_color.ts`): for a state-colored domain the first of
 * `--state-<domain>-<device_class>-<state>-color`, `--state-<domain>-<state>-color`,
 * `--state-<domain>-<active|inactive>-color` and `--state-<active|inactive>-color` the theme or HA's defaults set; a
 * battery sensor by its level; `--state-unavailable-color` while unavailable; none for any other domain.
 */
internal object HaStateColor {
    private val STATE_COLORED = setOf(
        "alarm_control_panel", "alert", "automation", "binary_sensor", "calendar", "camera", "climate", "cover",
        "device_tracker", "fan", "group", "humidifier", "input_boolean", "lawn_mower", "light", "lock", "media_player",
        "person", "plant", "remote", "schedule", "script", "siren", "sun", "switch", "timer", "timer_list", "update", "vacuum",
        "valve", "water_heater", "weather",
    )

    /**
     * `hui-tile-card`'s light color: the light's `rgb_color` with a pale one lifted for contrast (HSV saturation
     * under 0.1 drawn at value 225, under 0.4 raised to 0.4), as `rgb2hex(hsv2rgb(...))` rounds it.
     */
    fun contrastLightColor(r: Double, g: Double, b: Double): Int {
        val v = maxOf(r, g, b)
        val c = v - minOf(r, g, b)
        val h0 = if (c == 0.0) 0.0 else when (v) { r -> (g - b) / c; g -> 2 + (b - r) / c; else -> 4 + (r - g) / c }
        val h = 60 * (if (h0 < 0) h0 + 6 else h0)
        var sat = if (v == 0.0) 0.0 else c / v
        var value = v
        if (sat < 0.4) { if (sat < 0.1) value = 225.0 else sat = 0.4 }
        fun f(n: Int): Double {
            val k = (n + h / 60) % 6
            return value - value * sat * maxOf(minOf(k, 4 - k, 1.0), 0.0)
        }
        fun ch(x: Double) = Math.round(x.coerceIn(0.0, 255.0)).toInt()
        return LightColor.pack(ch(f(5)), ch(f(3)), ch(f(1)))
    }

    /** HA's named colors (`--<name>-color`, `color.globals.ts`). */
    private val NAMED = mapOf(
        "red" to 0xFFF44336, "pink" to 0xFFE91E63, "purple" to 0xFF926BC7, "deep-purple" to 0xFF6E41AB,
        "indigo" to 0xFF3F51B5, "blue" to 0xFF2196F3, "light-blue" to 0xFF03A9F4, "cyan" to 0xFF00BCD4,
        "teal" to 0xFF009688, "green" to 0xFF4CAF50, "light-green" to 0xFF8BC34A, "lime" to 0xFFCDDC39,
        "yellow" to 0xFFFFEB3B, "amber" to 0xFFFFC107, "orange" to 0xFFFF9800, "deep-orange" to 0xFFFF6F22,
        "brown" to 0xFF795548, "light-grey" to 0xFFBDBDBD, "grey" to 0xFF9E9E9E, "dark-grey" to 0xFF606060,
        "blue-grey" to 0xFF607D8B, "black" to 0xFF000000, "white" to 0xFFFFFFFF, "disabled" to 0xFFBDBDBD,
    ).mapValues { it.value.toInt() }

    /** HA's default `--state-*` colors, by property, as named colors. */
    private val DEFAULTS = mapOf(
        "state-active-color" to "amber", "state-inactive-color" to "grey",
        "state-alarm_control_panel-armed_away-color" to "green", "state-alarm_control_panel-armed_custom_bypass-color" to "green",
        "state-alarm_control_panel-armed_home-color" to "green", "state-alarm_control_panel-armed_night-color" to "green",
        "state-alarm_control_panel-armed_vacation-color" to "green", "state-alarm_control_panel-arming-color" to "orange",
        "state-alarm_control_panel-disarming-color" to "orange", "state-alarm_control_panel-pending-color" to "orange",
        "state-alarm_control_panel-triggered-color" to "red",
        "state-alert-off-color" to "orange", "state-alert-on-color" to "red",
        "state-binary_sensor-active-color" to "amber",
        "state-binary_sensor-battery-on-color" to "red", "state-binary_sensor-carbon_monoxide-on-color" to "red",
        "state-binary_sensor-gas-on-color" to "red", "state-binary_sensor-glass_break-on-color" to "red",
        "state-binary_sensor-heat-on-color" to "red", "state-binary_sensor-lock-on-color" to "red",
        "state-binary_sensor-moisture-on-color" to "red", "state-binary_sensor-problem-on-color" to "red",
        "state-binary_sensor-safety-on-color" to "red", "state-binary_sensor-smoke-on-color" to "red",
        "state-binary_sensor-sound-on-color" to "red", "state-binary_sensor-tamper-on-color" to "red",
        "state-climate-auto-color" to "green", "state-climate-cool-color" to "blue", "state-climate-dry-color" to "orange",
        "state-climate-fan_only-color" to "cyan", "state-climate-heat-color" to "deep-orange", "state-climate-heat-cool-color" to "amber",
        "state-cover-active-color" to "blue", "state-device_tracker-active-color" to "blue", "state-device_tracker-home-color" to "green",
        "state-fan-active-color" to "cyan", "state-humidifier-on-color" to "blue", "state-lawn_mower-active-color" to "teal",
        "state-lawn_mower-error-color" to "red", "state-light-active-color" to "amber",
        "state-lock-jammed-color" to "red", "state-lock-locked-color" to "green", "state-lock-locking-color" to "orange",
        "state-lock-unlocked-color" to "red", "state-lock-unlocking-color" to "orange", "state-lock-open-color" to "red",
        "state-lock-opening-color" to "orange", "state-media_player-active-color" to "light-blue",
        "state-person-active-color" to "blue", "state-person-home-color" to "green", "state-plant-active-color" to "red",
        "state-siren-active-color" to "red", "state-sun-above_horizon-color" to "amber", "state-sun-below_horizon-color" to "indigo",
        "state-switch-active-color" to "amber", "state-update-active-color" to "orange", "state-vacuum-active-color" to "teal",
        "state-vacuum-error-color" to "red", "state-valve-active-color" to "blue",
        "state-sensor-battery-high-color" to "green", "state-sensor-battery-low-color" to "red", "state-sensor-battery-medium-color" to "orange",
        "state-water_heater-eco-color" to "green", "state-water_heater-electric-color" to "orange", "state-water_heater-gas-color" to "orange",
        "state-water_heater-heat_pump-color" to "orange", "state-water_heater-high_demand-color" to "deep-orange",
        "state-water_heater-performance-color" to "deep-orange",
        "state-weather-clear_night-color" to "deep-purple", "state-weather-cloudy-color" to "light-grey",
        "state-weather-exceptional-color" to "red", "state-weather-fog-color" to "grey", "state-weather-hail-color" to "cyan",
        "state-weather-lightning-color" to "yellow", "state-weather-lightning_rainy-color" to "lime",
        "state-weather-partlycloudy-color" to "blue-grey", "state-weather-pouring-color" to "indigo",
        "state-weather-rainy-color" to "blue", "state-weather-snowy_rainy-color" to "light-blue",
        "state-weather-sunny-color" to "amber", "state-weather-windy-color" to "green", "state-weather-windy_variant-color" to "green",
    )

    /** A `--<name>` custom property's color: the theme's, else HA's default. */
    fun property(ctx: VitroCardContext, name: String): Int? {
        ctx.colorOverride(name)?.let { return it }
        ThemeResolver.parseColor(ctx.theme.vars[name]?.let { ThemeResolver.resolveValue(it, ctx.theme.vars, 0) })?.let { return it }
        DEFAULTS[name]?.let { return named(ctx.theme, it) }
        if (name.endsWith("-color")) haNamed(ctx.theme, name.removeSuffix("-color"))?.let { return it }
        return null
    }

    private fun named(theme: ResolvedTheme, color: String): Int? =
        ThemeResolver.parseColor(theme.vars["$color-color"]) ?: haNamed(theme, color)

    /**
     * A named color as HA's page declares `--<name>-color` for the mode ([HaRootVars]), else [NAMED]. One differs by
     * mode: `--disabled-color` is #bdbdbd in light and #464646 in dark (a template card's `color: disabled`, #1048).
     */
    private fun haNamed(theme: ResolvedTheme, color: String): Int? {
        if (color !in NAMED) return null
        val root = HaRootVars.of(theme.dark)
        return root["$color-color"]?.let { ThemeResolver.parseColor(ThemeResolver.resolveValue(it, root, 0)) } ?: NAMED[color]
    }

    /**
     * HA's `computeCssColor`, letter for letter: a name in HA's own list is the theme's `--<name>-color`, and any other word
     * is plain CSS, whatever the theme has under its name. So `Red` is the browser's red and `red` HA's.
     */
    fun cssColor(ctx: VitroCardContext, value: String?): Int? {
        val v = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (v !in BADGE_THEME_NAMES && v !in NAMED) return rawCssColor(ctx, v)
        if (ctx.cardVars.isNotEmpty() || ctx.scope.colors != null) ctx.colorOverride("$v-color")?.let { return it }
        return palette(ctx.theme, v)
    }

    /** The color of a name of HA's own palette (`compute-color.ts`: `THEME_COLORS`), null for any other word. */
    private fun palette(theme: ResolvedTheme, name: String): Int? = when (name) {
        "primary" -> theme.primaryColor
        "accent" -> theme.accentColor
        "primary-text" -> theme.primaryTextColor
        "secondary-text" -> theme.secondaryTextColor
        else -> named(theme, name)
    }

    /**
     * A theme's variable as HA's graphs and energy charts read it, with [theme2hex]: a name of HA's palette is its
     * `--<name>-color`, read the same way again (`red` where the theme has `red-color: blue` is `--blue-color`), and any
     * other word the browser's. What it can't make a hex of (`transparent`, `hsl()`) stays CSS. Anywhere else a
     * variable is plain CSS.
     */
    fun chart(theme: ResolvedTheme, variable: String): Int? {
        val v = theme.vars[variable]?.trim() ?: return null
        val name = v.lowercase(Locale.ROOT)
        return theme2hex(theme, v) ?: ThemeResolver.parseColor(if (name in BADGE_THEME_NAMES || name in NAMED) theme.vars["$name-color"] else v)
    }

    /** Raw CSS color (including `var(...)` resolved against theme/root/card vars), without HA theme color names. */
    fun rawCssColor(ctx: VitroCardContext, value: String?): Int? {
        val v = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (CssVarCalls.contains(v)) {
            val scope = CssVariables.page(ctx.scope.colors?.current() ?: ctx.styleVars(), ctx.theme)
            val resolved = ThemeResolver.resolveValue(v, scope, 0)
            if (resolved.isNotEmpty() && !CssVarCalls.contains(resolved)) {
                CssColors.parse(resolved)?.let { return it }
            }
            badgeColor(ctx.theme, v, ctx.cardVars)?.let { return it }
        }
        return CssColors.parse(v)
    }

    private val THEME2HEX_RGB = Regex("""^rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)""", RegexOption.IGNORE_CASE)

    /**
     * HA's `theme2hex` (`common/color/convert-color.ts`, used by `hui-history-graph-card`): converts `#hex` (3/4/6/8
     * digits, dropping alpha), HA theme color names (`--<name>-color` recursively), CSS named colors (`color-name`,
     * excluding `transparent`), and comma integer `rgb()`/`rgba()` (dropping alpha) into an opaque `#rrggbb` color.
     */
    fun theme2hex(theme: ResolvedTheme, value: String?, depth: Int = 0): Int? {
        if (depth > 4) return null
        val v = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (v.startsWith("#")) {
            val hex = v.substring(1)
            val opaque = when (hex.length) {
                3, 4 -> {
                    val r = hex[0].digitToIntOrNull(16) ?: return null
                    val g = hex[1].digitToIntOrNull(16) ?: return null
                    val b = hex[2].digitToIntOrNull(16) ?: return null
                    Color.rgb(r * 17, g * 17, b * 17)
                }
                6 -> hex.toLongOrNull(16)?.let { (0xFF000000L or it).toInt() }
                8 -> hex.substring(0, 6).toLongOrNull(16)?.let { (0xFF000000L or it).toInt() }
                else -> null
            }
            return opaque
        }
        val key = v.lowercase(Locale.ROOT)
        // HA theme color names: resolve --<name>-color from theme/root and recurse (opaque).
        if (key in BADGE_THEME_NAMES || key in NAMED) {
            val rawVar = theme.vars["$key-color"] ?: HaRootVars.of(theme.dark)["$key-color"]
            val resolved = rawVar?.let {
                ThemeResolver.resolveValue(it, HaRootVars.of(theme.dark) + theme.vars, 0)
            }
            if (!resolved.isNullOrEmpty() && !resolved.equals(v, ignoreCase = true)) {
                theme2hex(theme, resolved, depth + 1)?.let { return it }
                if (resolved.equals("transparent", ignoreCase = true)) return null
                CssColors.parse(resolved)?.let { return it or 0xFF000000.toInt() }
                if (theme.vars.containsKey("$key-color")) return null
            }
            // A name that is itself (`red-color: red`) isn't Home Assistant's any more: the browser's, below.
            val fallback = if (resolved.equals(v, ignoreCase = true)) null else when (key) {
                "primary" -> theme.primaryColor
                "accent" -> theme.accentColor
                "primary-text" -> theme.primaryTextColor
                "secondary-text" -> theme.secondaryTextColor
                else -> haNamed(theme, key)
            }
            if (fallback != null) return fallback or 0xFF000000.toInt()
        }
        CssColors.namedOpaque(key)?.let { return it }
        THEME2HEX_RGB.find(v)?.let { m ->
            val r = m.groupValues[1].toIntOrNull()?.coerceIn(0, 255) ?: return null
            val g = m.groupValues[2].toIntOrNull()?.coerceIn(0, 255) ?: return null
            val b = m.groupValues[3].toIntOrNull()?.coerceIn(0, 255) ?: return null
            return Color.rgb(r, g, b)
        }
        return null
    }

    /**
     * `stateColorCss(stateObj, state)`, or null where HA gives none. Without [inactiveDefault] the chain stops short of
     * `--state-inactive-color`, as under a heading badge's `--state-inactive-color: initial`.
     */
    fun of(ctx: VitroCardContext, s: EntityState, state: String = s.state, inactiveDefault: Boolean = true): Int? {
        // HA's iconColorCSS reads --state-unavailable-color (a theme may set it); HA's default is the disabled text color.
        if (state == "unavailable") return property(ctx, "state-unavailable-color") ?: ctx.theme.disabledTextColor
        val domain = s.domain
        val dc = s.deviceClass
        if (domain == "sensor" && dc == "battery") {
            val v = state.toDoubleOrNull()
            if (v != null) {
                return property(ctx, when {
                    v >= 70 -> "state-sensor-battery-high-color"
                    v >= 30 -> "state-sensor-battery-medium-color"
                    else -> "state-sensor-battery-low-color"
                })
            }
        }
        if (domain !in STATE_COLORED) return null
        val target = if (domain == "group") {
            (s.attributes["entity_id"] as? List<*>)?.map { it.toString().substringBefore('.') }?.toSet()
                ?.singleOrNull()?.takeIf { it in STATE_COLORED } ?: domain
        } else {
            domain
        }
        return of(ctx, target, dc, state, HaStateActive.of(s, state), inactiveDefault)
    }

    private val separators = Regex("[^a-z0-9]+")

    /** The first two of [of]'s: the color a theme or HA gives [state] itself, before any for all active or inactive ones. */
    fun own(ctx: VitroCardContext, domain: String, deviceClass: String?, state: String): Int? {
        val key = if (state.all { it in 'a'..'z' || it in '0'..'9' }) state else separators.replace(state.lowercase(Locale.ROOT), "_")
        return deviceClass?.let { property(ctx, "state-$domain-$it-$key-color") } ?: property(ctx, "state-$domain-$key-color")
    }

    /** `domainColorProperties(domain, deviceClass, state, active)`: the first of them that's a color. */
    fun of(ctx: VitroCardContext, domain: String, deviceClass: String?, state: String, active: Boolean, inactiveDefault: Boolean = true): Int? {
        val activeKey = if (active) "active" else "inactive"
        return own(ctx, domain, deviceClass, state)
            ?: property(ctx, "state-$domain-$activeKey-color")
            ?: if (active || inactiveDefault) property(ctx, "state-$activeKey-color") else null
    }

    /**
     * HA's computeCssColor maps an option like orange to --orange-color. Its value is CSS, so
     * --red-color: orange is #ffa500 even though the orange option defaults to #ff9800.
     * A missing resolved value for a declared key means a broken var() chain. Let HA draw it.
     */
    fun badgeColor(theme: ResolvedTheme, value: String, around: Map<String, String> = emptyMap()): Int? {
        val name = badgeThemeName(value) ?: return CssColors.parse(value)
        val key = "$name-color"
        val local = if (around is CssVariables) around.local(key) else around[key]
        if (local != null) {
            val scope = if (around is CssVariables) around else CssVariables.page(theme.styleVars(around), theme)
            return CssColors.parse(ThemeResolver.resolveValue(local, scope, 0))
        }
        theme.vars[key]?.let { return CssColors.parse(it) }
        if (key in theme.themeDeclared) return null
        return when (name) {
            "primary" -> theme.primaryColor
            "accent" -> theme.accentColor
            "primary-text" -> theme.primaryTextColor
            "secondary-text" -> theme.secondaryTextColor
            else -> haNamed(theme, name)
        }
    }

    internal fun badgeThemeName(value: String): String? {
        val varName = CssVarCalls.singleName(value)
        val name = if (varName != null) {
            if (!varName.endsWith("-color")) return null
            varName.removeSuffix("-color")
        } else value
        return name.takeIf { it in NAMED || it in BADGE_THEME_NAMES }
    }

    private val BADGE_THEME_NAMES = setOf("primary", "accent", "primary-text", "secondary-text")

    /**
     * HA's `--tile-color` (`hui-tile-card`'s `_computeStateColor`, then its CSS defaults): the card's `color` while the
     * entity is active (`--state-inactive-color` otherwise); none for a person or device tracker (their badge has it);
     * a light's own color, lifted for contrast; else the state color, and `--state-icon-color` or
     * `--state-inactive-color` for a domain without one.
     */
    fun tile(ctx: VitroCardContext, config: CardConfig, s: EntityState?): Int {
        if (s == null) return ctx.theme.stateInactiveColor
        val active = HaStateActive.of(s)
        val fallback = if (active) ctx.iconInk else ctx.colorOverride("state-inactive-color") ?: ctx.theme.stateInactiveColor
        config.raw.text("color")?.let { c ->
            return if (active) cssColor(ctx, c) ?: fallback else fallback
        }
        if (s.domain == "person" || s.domain == "device_tracker") return fallback
        if (s.domain == "light") {
            val rgb = (s.attributes["rgb_color"] as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() }
            if (rgb != null && rgb.size >= 3) return contrastLightColor(rgb[0], rgb[1], rgb[2])
        }
        return of(ctx, s) ?: fallback
    }

    /** state-badge.ts:96–106,216–218. Only state colors use the caller's brightness and domain rules. */
    inline fun badge(ctx: VitroCardContext, s: EntityState?, color: RowStateColor, stateTint: () -> Int): Int {
        val normal = ctx.iconInk
        if (s?.state == "unavailable") return of(ctx, s) ?: normal
        return when (color) {
            RowStateColor.STATE -> stateTint()
            RowStateColor.UNSET -> if (s?.domain == "light") stateTint() else normal
            RowStateColor.NONE -> normal
            is RowStateColor.Custom -> if (s != null && HaStateActive.of(s)) badgeColor(ctx.theme, color.value, ctx.scope.colors?.current() ?: ctx.cardVars) ?: normal else normal
        }
    }

    /** HA's `CLIMATE_HVAC_ACTION_TO_MODE` (`data/climate.ts`). */
    private val HVAC_ACTION_TO_MODE = mapOf(
        "cooling" to "cool", "defrosting" to "heat", "drying" to "dry", "fan" to "fan_only", "heating" to "heat",
        "idle" to "off", "off" to "off", "preheating" to "heat",
    )

    /** A present but unmapped action suppresses both RGB and the entity mode. The caller owns the fallback. */
    fun hvacColor(ctx: VitroCardContext, s: EntityState, action: String): Int? =
        HVAC_ACTION_TO_MODE[action]?.let { of(ctx, s, it, inactiveDefault = false) }

    /**
     * The color HA draws a state icon in when it follows the state: `<state-badge>` with `color: "state"` (the glance
     * card's default) and the button card's `_computeColor` (no `color` set). Both set `--state-inactive-color` to the
     * icon color (`initial` under the badge, `--state-icon-color` on the button), so an inactive state with no color of
     * its own draws in `--state-icon-color`; `rgb_color` wins over the state's color, and `hvac_action` takes its mode's
     * color (or none for an action HA doesn't map). The badge applies `hvac_action` after `rgb_color`, the button
     * before ([hvacOverRgb]). An unavailable icon is `--state-unavailable-color` either way (`iconColorCSS`). The
     * brightness filter ([stateColorBrightness]) comes on top. [iconColor] is the color the badge inherits where the
     * state gives none: `--state-icon-color`, or what its parent sets (a buttons row's chip: `--secondary-text-color`).
     */
    fun icon(ctx: VitroCardContext, s: EntityState?, hvacOverRgb: Boolean, iconColor: Int = ctx.iconInk): Int {
        if (s == null) return iconColor
        if (s.state == "unavailable") return of(ctx, s) ?: iconColor
        val rgb = (s.attributes["rgb_color"] as? List<*>)?.takeIf { it.size >= 3 }?.map { (it as? Number)?.toInt() }
            ?.takeIf { c -> c.all { it != null } }?.let { Color.rgb(it[0]!!.coerceIn(0, 255), it[1]!!.coerceIn(0, 255), it[2]!!.coerceIn(0, 255)) }
        val hvac = (s.attributes["hvac_action"] as? String)?.takeIf { it.isNotEmpty() }
        if (hvac != null && (hvacOverRgb || rgb == null)) return hvacColor(ctx, s, hvac) ?: iconColor
        if (rgb != null) return rgb
        return of(ctx, s, inactiveDefault = false) ?: iconColor
    }
}

/** The icon color of an entity in HA: the domain's active color when on, else `--state-icon-color`. */
internal fun iconColorFor(ctx: VitroCardContext, s: EntityState?): Int =
    if (s?.isActive == true) ctx.theme.activeColor(s.domain) else ctx.theme.stateIconColor

// ---------------------------------------------------------------------------------------------
// entity
// ---------------------------------------------------------------------------------------------

/**
 * HA's `stateColorBrightness` on the button card's icon: `filter: brightness((brightness + 245) / 5 %)` for an entity
 * with a `brightness` attribute (not a plant), which scales the icon's color channels.
 */
internal fun stateColorBrightness(s: EntityState?, color: Int): Int {
    val b = (s?.attributes?.get("brightness") as? Number)?.toDouble()?.takeIf { it != 0.0 } ?: return color
    if (s.domain == "plant") return color
    val f = ((b + 245) / 500).toFloat()
    fun ch(c: Int) = (c * f).roundToInt().coerceIn(0, 255)
    return Color.argb(Color.alpha(color), ch(Color.red(color)), ch(Color.green(color)), ch(Color.blue(color)))
}
