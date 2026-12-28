/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.ViewGroup
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.ui.ExactOrigin
import kotlin.math.abs
import kotlin.math.max

/**
 * The exact height, device px, of a Mushroom card [TileCardView] draws (template, entity, a light without controls), at its
 * own height ([tileExactHeightPx], #3493). Without one a stack of them fell back to whole px, 3 to 8 short on a phone.
 *
 * Read from what the card shows now, each time it's asked, after its measure: nothing is kept that another width, a
 * template's new text or a theme would leave wrong. The sizes are Mushroom 5.5.1's (the same in 5.3.0), uncut. NaN where a
 * card_mod height decides, and in a sections grid's fixed rows, whose info block has a height of its own.
 */
internal fun TileCardView.mushroomExactHeightPx(): Float {
    val mod = activeCardMod
    if (mod.positionFixed || !autoHeight(mod.fixedHeight)) return Float.NaN
    val content = mushroom?.let { templateContentPx(it) } ?: stateItemPx()
    if (content.isNaN()) return Float.NaN
    val dp = cardContext.dp
    // mushroom-card's host and the template card's `.container` run past the border as a tile's `ha-tile-container` does.
    val borderNet = containerMarginPx + (laidBorderBottomPx - cardTheme.cardBorderWidthDp * dp)
    val card = max(borderNet + verticalPaddingCss(mod, dp) * dp + content, containerMarginPx + cardTheme.cardBorderWidthDp * dp + laidBorderBottomPx)
    val css = (card / dp).toDouble()
    return if (minHeightExceeds(mod, css) || maxHeightCaps(mod, css)) Float.NaN else card
}

/**
 * How much taller its exact height makes a Mushroom card, as that rounds, than the whole px it has just measured: its paddings,
 * icon and lines each lost a part of one. For HA's tile only tall labels need this correction.
 */
internal fun TileCardView.infoLostPx(): Int {
    if (isTile && (fixedInfoTitle || (!verticalInfo && !hasCustomLines()))) return 0
    val exact = exactHeightPx
    if (exact.isNaN()) return 0
    val by = ExactOrigin.roundHalfUp(exact.toDouble()) - measuredHeight
    // With no content left the row disappears, including its margins. Only the borders and padding remain.
    if (mushroom?.row?.let { it.visibility == GONE && it.parent === this } == true) return by
    // More than its sizes can lose: something in it has a height this doesn't know, and the card keeps its own.
    return if (abs(by) > 4) 0 else by
}

/** `template-card.ts`: `.content`, its features under it, each 42 px over 12, or 12 px over them alone (`feature-only`). */
private fun TileCardView.templateContentPx(m: MushroomTemplateViews): Float {
    val ctx = cardContext
    val vertical = m.row.orientation == LinearLayout.VERTICAL
    if (vertical && ctx.cardLayout == "grid" && config.raw.optJSONObject("grid_options")?.opt("rows") != "auto") return Float.NaN
    val lines = (if (m.primary.visibility == VISIBLE) ctx.scaledSp(infoStyle.primary.line) else 0f) +
        (if (m.secondary.visibility == VISIBLE) ctx.scaledSp(infoStyle.secondary.line) * m.secondary.lineCount.coerceAtLeast(1) else 0f)
    val icon = if ((m.avatar.parent as View).visibility == GONE) 0f else 36f
    val content = icon > 0f || lines > 0f
    // A feature beside nothing is as tall as itself, which the row here isn't.
    if (!content && inlineFeatures != null) return Float.NaN
    var css = when {
        !content -> 0f
        vertical -> max(56f, 10f + icon + (if (icon > 0f && lines > 0f) 10f else 0f) + lines + 10f)
        // `.content:has(.multiline)`: 10 px over and under; one line's 36.8 px have room in the 56.
        config.raw.optBoolean("multiline_secondary", false) -> max(56f, 10f + max(icon, lines) + 10f)
        else -> max(56f, lines)
    }
    val column = m.row.parent as? FeatureColumn
    if (column != null && column.childCount > 1) {
        val (features, _) = featuresCssAndLaid(ctx, column) ?: return Float.NaN
        css += features + if (content) 0f else 12f
    }
    return css * ctx.dp
}

/**
 * `mushroom-state-item`'s `.container`: `--spacing` around the icon and the lines, and between them where one is under the
 * other. The icon and the name are always there: a card that hides either is [MushroomLightCardView]'s or HA's own.
 */
private fun TileCardView.stateItemPx(): Float {
    val sizes = mushroomSizes ?: return Float.NaN
    if (((mushroomColumn as? ViewGroup) ?: return Float.NaN).childCount != 1) return Float.NaN
    val ctx = cardContext
    val spacing = sizes.spacingDp * ctx.dp
    val icon = sizes.iconSizeDp * ctx.dp
    val (primary, secondary) = tileLinePx(ctx, infoStyle)
    val lines = (if (titleView.visibility == GONE) 0f else primary) + (if (stateView.visibility == GONE) 0f else secondary)
    return 2 * spacing + if (!verticalInfo) max(icon, lines) else icon + spacing + lines
}
