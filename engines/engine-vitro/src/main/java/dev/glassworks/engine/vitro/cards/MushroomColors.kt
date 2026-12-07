/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.util.Locale

/** Standard Mushroom `--mush-icon-border-radius` in px when set to a non-circular length (e.g. `12px`); null = oval. */
internal fun mushIconRadiusPx(ctx: VitroCardContext): Float? {
    val raw = ctx.theme.vars["mush-icon-border-radius"]?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
    if (raw.endsWith("%")) return null
    val dp = ThemeResolver.parseDimensionDp(raw, -1f)
    return if (dp >= 0f) dp * ctx.dp else null
}

/**
 * Mushroom's `--rgb-disabled` (an off entity's icon, its disc at 20%, a slider's track): `--mush-rgb-disabled` as the
 * card inherits it (its own or an enclosing card's card_mod, else the theme), else Mushroom's own default, 111, 111,
 * 111 dark and 189, 189, 189 light. HA's `--state-inactive-color` (#9e9e9e) isn't Mushroom's. Call it while the card
 * is built: the card scope ([VitroCardContext.cardVars]) is the build's only.
 */
internal fun mushroomDisabledColor(ctx: VitroCardContext): Int {
    for (v in listOf(ctx.cardVars["mush-rgb-disabled"], ctx.theme.vars["mush-rgb-disabled"])) {
        // Three whole numbers or nothing: one bad channel drops the whole value, as an invalid custom property does.
        val parts = v?.split(',')?.map { it.trim().toIntOrNull() }
        if (parts != null && parts.size == 3 && parts.all { it != null && it in 0..255 }) return Color.rgb(parts[0]!!, parts[1]!!, parts[2]!!)
    }
    return if (ctx.theme.dark) Color.rgb(111, 111, 111) else Color.rgb(189, 189, 189)
}

/**
 * Mushroom's `--rgb-warning` (`var(--mush-rgb-warning, var(--rgb-orange))`, `--rgb-orange` being `--mush-rgb-orange` or
 * 255, 152, 0): the disc of the unavailable badge ([MUSHROOM_UNAVAILABLE_BADGE]). Read while the card is built.
 */
internal fun mushroomWarningColor(ctx: VitroCardContext): Int =
    mushroomRgb(ctx, listOf("mush-rgb-warning", "mush-rgb-orange"), Color.rgb(255, 152, 0))

/** Mushroom's `--rgb-danger` (`--mush-rgb-danger`, else `--rgb-red`: `--mush-rgb-red` or 244, 67, 54). */
internal fun mushroomDangerColor(ctx: VitroCardContext): Int =
    mushroomRgb(ctx, listOf("mush-rgb-danger", "mush-rgb-red"), Color.rgb(244, 67, 54))

/** The first of Mushroom's `--mush-rgb-*` [names] the card scope or the theme sets to three whole numbers, else [default]. */
internal fun mushroomRgb(ctx: VitroCardContext, names: List<String>, default: Int): Int {
    for (name in names) {
        for (raw in listOf(ctx.cardVars[name], ctx.theme.vars[name])) {
            // `var(--x)` chains resolve as the theme's do.
            val v = raw?.let { if ("var(" in it) ThemeResolver.resolveValue(it, ctx.theme.vars, 0) else it }
            val parts = v?.split(',')?.map { it.trim().toIntOrNull() }
            if (parts != null && parts.size == 3 && parts.all { it != null && it in 0..255 }) return Color.rgb(parts[0]!!, parts[1]!!, parts[2]!!)
        }
    }
    return default
}

/** Mushroom's `renderBadge` (`utils/base-card.ts`): an unavailable entity gets `mdi:help` on `--rgb-warning`. */
internal const val MUSHROOM_UNAVAILABLE_BADGE = "mdi:help"

/** Mushroom's color names (`--rgb-<name>`), plus `primary` / `accent` from the theme and any CSS color. */
internal object MushroomColors {
    private val NAMED = mapOf(
        "red" to 0xFFF44336, "pink" to 0xFFE91E63, "purple" to 0xFF926BC7, "deep-purple" to 0xFF6E41AB,
        "indigo" to 0xFF3F51B5, "blue" to 0xFF2196F3, "light-blue" to 0xFF03A9F4, "cyan" to 0xFF00BCD4,
        "teal" to 0xFF009688, "green" to 0xFF4CAF50, "light-green" to 0xFF8BC34A, "lime" to 0xFFCDDC39,
        "yellow" to 0xFFFFEB3B, "amber" to 0xFFFFC107, "orange" to 0xFFFF9800, "deep-orange" to 0xFFFF6F22,
        "brown" to 0xFF795548, "grey" to 0xFF9E9E9E, "gray" to 0xFF9E9E9E, "blue-grey" to 0xFF607D8B,
        "black" to 0xFF000000, "white" to 0xFFFFFFFF, "disabled" to 0xFFBDBDBD,
    ).mapValues { it.value.toInt() }

    /** The color [raw] names, or null for blank / unknown values (the caller's default applies). */
    fun parse(raw: String?, theme: dev.glassworks.engine.vitro.theme.ResolvedTheme): Int? {
        val s = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() && it != "none" } ?: return null
        return when (s) {
            "primary" -> theme.primaryColor
            "accent" -> theme.accentColor
            else -> NAMED[s] ?: MarkdownInline.parseCssColor(s)
        }
    }
}
