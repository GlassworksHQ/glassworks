/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.styleVars
import dev.glassworks.ui.Inter
import java.util.Locale

/**
 * Mushroom 5.3.0 `utils/theme.ts` size, typography, and corner variables (`--mush-*`) for cards that inherit
 * `themeVariables` (`MushroomShellCardView` and tile-backed Mushroom cards in `TileCardView`, #3802).
 *
 * On `:root` (themes), only `--mush-*` reaches Mushroom's elements because `:host` redeclares `--spacing`,
 * `--icon-size`, etc. as `var(--mush-*, default)`. Inside `card_mod` on the card (`ctx.cardVars`), either the
 * internal name (`--spacing`) or `--mush-*` applies, with the internal name winning on `ha-card`.
 */
internal class MushroomSizes(private val ctx: VitroCardContext) {
    private val rootEm = CssLength.HA_ROOT_FONT_PX * ctx.theme.fontScale

    /** `--spacing`: `var(--mush-spacing, 10px)`. */
    val spacingDp: Float = lengthDp("mush-spacing", "spacing", rootEm, 10f)

    /** `--icon-size`: `var(--mush-icon-size, 36px)`. */
    val iconSizeDp: Float = lengthDp("mush-icon-size", "icon-size", rootEm, 36f)

    /** `--icon-symbol-size`: `var(--mush-icon-symbol-size, 0.667em)` where `.shape { font-size: var(--icon-size) }`. */
    val iconSymbolSizeDp: Float = lengthDp("mush-icon-symbol-size", "icon-symbol-size", iconSizeDp, iconSizeDp * 0.667f)

    /** `--icon-border-radius`: `var(--mush-icon-border-radius, 50%)`; null for oval (`50%`). */
    val iconCorners: CssCorners? = ovalOrCorners("mush-icon-border-radius", "icon-border-radius")

    /** `--badge-size`: `var(--mush-badge-size, 16px)`. */
    val badgeSizeDp: Float = lengthDp("mush-badge-size", "badge-size", rootEm, 16f)

    /** `--badge-icon-size`: `var(--mush-badge-icon-size, 0.75em)` where `.badge { font-size: var(--badge-size) }`. */
    val badgeIconSizeDp: Float = lengthDp("mush-badge-icon-size", "badge-icon-size", badgeSizeDp, badgeSizeDp * 0.75f)

    /** `--badge-border-radius`: `var(--mush-badge-border-radius, 50%)`; null for oval (`50%`). */
    val badgeCorners: CssCorners? = ovalOrCorners("mush-badge-border-radius", "badge-border-radius")

    /** `--control-height`: `var(--mush-control-height, 42px)` in default/vertical layouts. */
    val controlHeightDp: Float = lengthDp("mush-control-height", "control-height", rootEm, 42f)

    /** `--control-spacing`: `var(--mush-control-spacing, 12px)` in default/vertical layouts. */
    val controlSpacingDp: Float = lengthDp("mush-control-spacing", "control-spacing", rootEm, 12f)

    /** `--control-button-ratio`: `var(--mush-control-button-ratio, 1)`. */
    val controlButtonRatio: Float = rawVar("mush-control-button-ratio", "control-button-ratio")
        ?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f } ?: 1f

    /** `--control-border-radius`: `var(--mush-control-border-radius, 12px)`. */
    val controlCorners: CssCorners = ctx.mushroomControlCorners()

    /** `--card-primary-*` (`mushroom-state-info .primary`). */
    val primary: TileInfoStyle.Line = infoLine("card-primary", 14f, Inter.MEDIUM, 20f, 0.1f)

    /** `--card-secondary-*` (`mushroom-state-info .secondary`). */
    val secondary: TileInfoStyle.Line = infoLine("card-secondary", 12f, Inter.REGULAR, 16f, 0.4f)

    /** Effective `--control-height`: `--icon-size` in horizontal / no-content layouts, else `--control-height`. */
    fun effectiveControlHeight(horizontalOrNoContent: Boolean): Float =
        if (horizontalOrNoContent) iconSizeDp else controlHeightDp

    /** Effective `--control-spacing`: `--spacing` in horizontal / no-content layouts, else `--control-spacing`. */
    fun effectiveControlSpacing(horizontalOrNoContent: Boolean): Float =
        if (horizontalOrNoContent) spacingDp else controlSpacingDp

    /** Effective `--control-icon-size`: `var(--mush-control-icon-size, 0.5em)` where `font-size: var(--control-height)`. */
    fun effectiveControlIconSize(horizontalOrNoContent: Boolean): Float {
        val h = effectiveControlHeight(horizontalOrNoContent)
        return lengthDp("mush-control-icon-size", "control-icon-size", h, h * 0.5f)
    }

    /** `calc(var(--control-height) * var(--control-button-ratio) * mult)`. */
    fun effectiveButtonWidth(horizontalOrNoContent: Boolean, mult: Float = 1f): Float =
        effectiveControlHeight(horizontalOrNoContent) * controlButtonRatio * mult

    private fun rawVar(mushName: String, internalName: String): String? =
        ctx.mushroomVar(mushName, internalName)

    private fun lengthDp(mushName: String, internalName: String, emBaseDp: Float, defaultDp: Float, allowNegative: Boolean = false): Float {
        val raw = rawVar(mushName, internalName) ?: return defaultDp
        val parsed = if (raw.startsWith("calc(", ignoreCase = true)) {
            MdCascade.length("calc" + raw.replace("calc(", "(", ignoreCase = true), emBaseDp, rootEm)
        } else {
            CssLength.parse(raw, allowNegative = allowNegative, allowPercent = false)?.toDp(emFontDp = emBaseDp)
        }
        return parsed?.takeIf { it.isFinite() && (allowNegative || it >= 0f) } ?: defaultDp
    }

    private fun ovalOrCorners(mushName: String, internalName: String): CssCorners? {
        val raw = rawVar(mushName, internalName) ?: return null
        if (raw.equals("50%", ignoreCase = true)) return null
        return CssCorners.parse(raw, rootEm)
    }

    private fun lineVar(prefix: String, suffix: String): String? =
        rawVar("mush-" + prefix + "-" + suffix, prefix + "-" + suffix)

    private fun infoLine(prefix: String, defaultSize: Float, defaultWeight: Int, defaultLine: Float, defaultSpacing: Float): TileInfoStyle.Line {
        val scale = ctx.theme.fontScale
        val rawSize = lineVar(prefix, "font-size")
        val sizePx = rawSize?.let { parseLength(it, rootEm) }?.takeIf { it >= 0f && it.isFinite() }?.let { it / scale } ?: defaultSize
        val weight = lineVar(prefix, "font-weight")?.let(ThemeResolver::parseFontWeight) ?: defaultWeight
        val rawLine = lineVar(prefix, "line-height")
        val linePx = rawLine?.toFloatOrNull()?.takeIf { it > 0f && it.isFinite() }?.let { it * sizePx }
            ?: rawLine?.let { parseLength(it, sizePx * scale) }?.takeIf { it > 0f && it.isFinite() }?.let { it / scale }
            ?: defaultLine
        val color = lineVar(prefix, "color")?.let(ThemeResolver::parseColor) ?: ctx.theme.primaryTextColor
        val spacingPx = lineVar(prefix, "letter-spacing")
            ?.let { CssLength.parse(it, allowNegative = true, allowPercent = false)?.toDp(emFontDp = sizePx * scale) }
            ?.takeIf { it.isFinite() } ?: defaultSpacing
        return TileInfoStyle.Line(
            size = sizePx,
            weight = weight,
            line = linePx,
            spacingEm = ctx.spacingEm(spacingPx, sizePx),
            color = color,
            ha = rawLine == null && rawSize == null,
        )
    }

    private fun parseLength(raw: String, emDp: Float): Float? =
        if (raw.startsWith("calc(", ignoreCase = true)) {
            MdCascade.length("calc" + raw.replace("calc(", "(", ignoreCase = true), emDp, rootEm)
        } else {
            CssLength.parse(raw)?.toDp(emFontDp = emDp)
        }

    companion object {
        internal val DEFAULT_CONTROL_CORNERS = CssCorners.of(12f)
    }
}

private val MUSH_CSS_KEYWORDS = setOf("initial", "inherit", "unset", "revert", "revert-layer")

/** Reads Mushroom's internal var from `cardVars` (in-card `card_mod`) first, then `ctx.cssVar(mushName)`. */
internal fun VitroCardContext.mushroomVar(mushName: String, internalName: String): String? {
    val cardSet = cardVars[internalName]
    if (cardSet != null) {
        val resolved = if (CssVarCalls.contains(cardSet)) ThemeResolver.resolveValue(cardSet, styleVars(), 0).trim() else cardSet.trim()
        if (resolved.isNotEmpty() && resolved.lowercase(Locale.ROOT) !in MUSH_CSS_KEYWORDS) return resolved
    }
    return cssVar(mushName)
}

/** `--mush-control-border-radius` (default `12px`), shared by `HaHorizontalSliderView` (`HaSlider.kt`) and Mushroom controls. */
internal fun VitroCardContext.mushroomControlCorners(): CssCorners {
    val raw = mushroomVar("mush-control-border-radius", "control-border-radius") ?: return MushroomSizes.DEFAULT_CONTROL_CORNERS
    return CssCorners.parse(raw, CssLength.HA_ROOT_FONT_PX * theme.fontScale) ?: MushroomSizes.DEFAULT_CONTROL_CORNERS
}

/** MushroomBaseCard's sizes, which each Mushroom base card's spec names (the masonry one leaves the cover card out, which answers 1). */
internal object MushroomBaseSizes {
    val GRID_DEFAULTS: HaGridSize.GridProbe.() -> HaGridSize = { mushroomGrid(card.type, raw, state).let { (cols, rows, _) -> HaGridSize(cols, rows) } }
    // MushroomBaseCard: `min_rows` its rows, `min_columns` 4 (2 vertical or icon only).
    val GRID_MINIMUMS: HaGridSize.GridProbe.() -> HaGridSize = { mushroomGrid(card.type, card.raw, state).let { (_, rows, minCols) -> HaGridSize(minCols, rows) } }
    val MASONRY: MasonrySize = MasonrySize.Live { mushroomSize(card, if (stateless) null else state(card), stateless).toDouble() }
}

internal object MushroomUpdateCardSpec : CardSpec(
    type = "custom:mushroom-update-card",
    // Vitro never builds it: an island or HA's frontend draws it, and Vitro sizes it.
    build = null,
    masonry = MushroomBaseSizes.MASONRY,
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
)
