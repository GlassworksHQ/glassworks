/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import dev.glassworks.engine.vitro.cards.HaStateColor
import dev.glassworks.engine.vitro.model.SectionBackground
import dev.glassworks.engine.vitro.model.SectionConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver
import kotlin.math.roundToInt

/**
 * HA's `hui-section-background.ts` + `section-container.ts` (frontend 20261125.1 / 20261125.5):
 * `.section-container.has-background` adds `padding: var(--ha-space-2)` (8 px) and
 * `border-radius: var(--ha-section-border-radius, var(--ha-border-radius-xl))` (16 px);
 * `hui-section-background` paints `var(--section-background-color, var(--ha-section-background-color,
 * var(--secondary-background-color)))` at `opacity: var(--section-background-opacity, 50%)`.
 */
internal fun applySectionBackground(grid: HaGridLayout, bg: SectionBackground, ctx: VitroCardContext) {
    val vars = ctx.theme.vars
    val padPx = ctx.px(ThemeResolver.parseDimensionDp(vars["ha-space-2"], 8f))
    val radiusDp = vars["ha-section-border-radius"]
        ?.let { ThemeResolver.parseDimensionDp(it, -1f).takeIf { v -> v >= 0f } }
        ?: ThemeResolver.parseDimensionDp(vars["ha-border-radius-xl"], 16f)
    val baseColor = HaStateColor.cssColor(ctx, bg.color)
        ?: HaStateColor.property(ctx, "ha-section-background-color")
        ?: ctx.theme.secondaryBackgroundColor
    val opacityFrac = ((bg.opacity ?: 50.0) / 100.0).toFloat().coerceIn(0f, 1f)
    val alpha = (Color.alpha(baseColor) * opacityFrac).roundToInt().coerceIn(0, 255)
    val fillColor = (baseColor and 0x00FFFFFF) or (alpha shl 24)
    grid.setPadding(padPx, padPx, padPx, padPx)
    grid.background = GradientDrawable().apply {
        cornerRadius = radiusDp * ctx.dp
        setColor(fillColor)
    }
}

/**
 * HA's `computeSectionsBackgroundAlignment` (`views/sections-background-alignment.ts`):
 * returns the indices of visible sections without a background that share a multi-column row with at least one
 * visible section that has a background, so they receive `--ha-space-2` top and bottom margins to align their cards.
 */
internal fun sectionsNeedingBackgroundAlignment(
    sections: List<SectionConfig>,
    hidden: BooleanArray,
    columnCount: Int,
): Set<Int> {
    if (columnCount <= 1) return emptySet()
    val out = HashSet<Int>()
    var rowIndices = ArrayList<Int>()
    var rowHasBackground = false
    var columnsUsed = 0
    fun flush() {
        if (rowHasBackground) {
            for (idx in rowIndices) {
                if (sections[idx].background == null) out += idx
            }
        }
    }
    for (i in sections.indices) {
        if (hidden[i]) continue
        val span = sections[i].columnSpan.coerceAtLeast(1).coerceAtMost(columnCount)
        if (columnsUsed + span > columnCount) {
            flush()
            rowIndices = ArrayList()
            rowHasBackground = false
            columnsUsed = 0
        }
        columnsUsed += span
        rowIndices += i
        if (sections[i].background != null) rowHasBackground = true
    }
    flush()
    return out
}
