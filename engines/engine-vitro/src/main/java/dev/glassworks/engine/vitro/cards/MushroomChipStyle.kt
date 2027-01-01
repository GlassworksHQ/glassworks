/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import org.json.JSONObject
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.util.Locale
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.styleVars

/**
 * Mushroom's weather chip label: HA's state display when `show_conditions`, then the temperature attribute as HA's
 * `formatEntityAttributeValue` writes it when `show_temperature` (both off by default), joined by " ⸱ ".
 */
internal fun weatherChipLabel(c: JSONObject, s: EntityState?): String {
    if (s == null) return ""
    val parts = ArrayList<String>(2)
    if (c.optBoolean("show_conditions", false)) parts += s.plainState()
    if (c.optBoolean("show_temperature", false)) {
        val raw = s.attributes["temperature"]
        val v = (raw as? Number)?.toDouble() ?: raw?.toString()?.toDoubleOrNull()
        val unit = s.attributes["temperature_unit"]?.toString().orEmpty()
        when {
            v != null -> parts += HaDisplay.formatValue(v, 3) + when (unit) { "" -> ""; "%", "°" -> unit; else -> " $unit" }
            raw != null -> parts += raw.toString()
            // formatEntityAttributeValue of a missing attribute: HA's "Unknown".
            else -> parts += HaText.ui("state.default.unknown").ifEmpty { "Unknown" }
        }
    }
    return parts.joinToString(" \u2E31 ")
}

/**
 * Mushroom's chip variables for one chips card, in CSS px: `--chip-height` (36), `--chip-padding` (`0 0.25em`),
 * `--chip-icon-size` (0.5em), `--chip-font-size` (0.3em), `--chip-font-weight` (bold), `--chip-spacing` (8),
 * `--chip-border-radius` (19), `--chip-background`, `--chip-border-width` / `-color` (the card's) and the text and
 * icon color (`--primary-text-color`). Each is read from the card's own and inherited `card_mod` variables, then
 * the theme, then the theme's `--mush-chip-*`, then Mushroom's default; `em` is the chip height, as Mushroom sets
 * `font-size: var(--chip-height)` on the chip.
 */
internal class ChipStyle(
    val height: Float,
    val paddingX: Float,
    val iconSize: Float,
    val fontSize: Float,
    val fontWeight: Int,
    val spacing: Float,
    val radius: Float,
    val background: Int,
    val borderWidth: Float,
    val borderColor: Int,
    val textColor: Int,
    val avatar: Avatar,
) {
    /**
     * A chip's picture: `--chip-avatar-padding` (0.1em), its space at the start and over and under it; `--avatar-size`,
     * the chip's height less that twice; and `--chip-avatar-border-radius` (50%).
     */
    class Avatar(val padding: Float, val size: Float, val corners: CssCorners)

    companion object {
        private val CHIP_LENGTH = Regex("""^(-?[\d.]+)(px|em|rem)?$""")
        private val CHIP_SPACES = Regex("""\s+""")

        fun resolve(ctx: VitroCardContext, own: Map<String, String>): ChipStyle {
            val theme = ctx.theme
            val vars = ctx.styleVars(own)
            fun raw(name: String): String? = (vars["chip-$name"] ?: vars["mush-chip-$name"])
                ?.let { ThemeResolver.resolveValue(it, vars, 0) }?.trim()?.takeIf { it.isNotEmpty() }
            fun len(v: String?, em: Float): Float? {
                val m = CHIP_LENGTH.find(v?.trim().orEmpty()) ?: return null
                val n = m.groupValues[1].toFloatOrNull() ?: return null
                return when (m.groupValues[2]) { "em" -> n * em; "rem" -> n * 16f; else -> n }
            }
            fun color(v: String?): Int? {
                val s = v?.trim()?.lowercase(Locale.ROOT) ?: return null
                return if (s == "none" || s == "transparent") 0 else ThemeResolver.parseColor(s)
            }
            fun varColor(vararg names: String): Int? =
                names.firstNotNullOfOrNull { n -> vars[n]?.let { color(ThemeResolver.resolveValue(it, vars, 0)) } }
            val h = len(raw("height"), 16f) ?: 36f
            val pad = raw("padding")?.split(CHIP_SPACES)?.let { p -> len(p.getOrNull(1) ?: p[0], h) } ?: (0.25f * h)
            val weight = when (val w = raw("font-weight")?.lowercase(Locale.ROOT)) {
                null, "bold" -> 700
                "normal" -> 400
                else -> w.toIntOrNull()?.coerceIn(100, 900) ?: 700
            }
            val avatarPad = len(raw("avatar-padding"), h) ?: (0.1f * h)
            val avatarSize = (h - 2 * avatarPad).coerceAtLeast(0f)
            val avatarCorners = raw("avatar-border-radius")?.let { CssCorners.parse(it, h) } ?: CssCorners.of(avatarSize / 2)
            val text = varColor("primary-text-color") ?: theme.primaryTextColor
            return ChipStyle(
                height = h,
                paddingX = pad,
                iconSize = len(raw("icon-size"), h) ?: (0.5f * h),
                fontSize = len(raw("font-size"), h) ?: (0.3f * h),
                fontWeight = weight,
                spacing = len(raw("spacing"), h) ?: 8f,
                radius = len(raw("border-radius"), h) ?: 19f,
                background = color(raw("background")) ?: varColor("ha-card-background", "card-background-color") ?: theme.cardBackgroundColor,
                borderWidth = len(raw("border-width"), h) ?: vars["ha-card-border-width"]?.let { len(ThemeResolver.resolveValue(it, vars, 0), h) } ?: theme.cardBorderWidthDp,
                borderColor = color(raw("border-color")) ?: varColor("ha-card-border-color", "divider-color") ?: theme.cardBorderColor,
                textColor = text,
                avatar = Avatar(avatarPad, avatarSize, avatarCorners),
            )
        }
    }
}

internal object MushroomChipsCardSpec : CardSpec(
    type = "custom:mushroom-chips-card",
    build = { MushroomChipsCardView(ctx, card) },
)
