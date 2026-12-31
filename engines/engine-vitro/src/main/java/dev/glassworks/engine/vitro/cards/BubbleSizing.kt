/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/** `setLayout` (`tools/utils.js:1125`): `card_layout`, else `large` outside a masonry view. [pinned]: sub-buttons along the bottom, which leave no `normal` one. */
internal fun bubbleIsLarge(ctx: VitroCardContext, raw: JSONObject, pinned: Boolean): Boolean = when (raw.text("card_layout")) {
    "large", "large-2-rows", "large-sub-buttons-grid" -> true
    "normal" -> pinned
    else -> pinned || ctx.viewType != null && ctx.viewType != "masonry"
}

private fun rowVar(ctx: VitroCardContext, name: String, grid: String, default: Float): Float =
    ThemeResolver.parseDimensionDp(ctx.cardVars[name] ?: ctx.theme.vars[grid], default)

/** `--row-height`, which only a sections view sets. */
internal fun bubbleRowHeight(ctx: VitroCardContext): Float? = if (ctx.viewType == "sections") rowVar(ctx, "row-height", "ha-section-grid-row-height", 56f) else null

/** `--row-gap`, which only a sections view sets. */
internal fun bubbleRowGap(ctx: VitroCardContext): Float = if (ctx.viewType == "sections") rowVar(ctx, "row-gap", "ha-section-grid-row-gap", 8f) else 8f

/** The smallest `rows` a large Bubble card keeps its content in: 43 px of a button, for its 42 px icon and its two lines. */
internal const val BUBBLE_MIN_ROWS = 0.8f

/** The most rows the compat rule admits (`bubbleRows`). A card with more, drawn here only without Bubble's script, stops there. */
internal const val BUBBLE_MAX_ROWS = 24f

/** A large separator's `rows`, unless it says. */
internal const val BUBBLE_SEPARATOR_ROWS = 0.8f

/** Bubble Card 3.4.3, `getGridOptions`. One Bubble column spans three grid columns.
 * A separator defaults to 0.8 rows. Giving it its own size lets the grid fit its height.
 * [HaGridSize.of] applies the view's grid overrides afterward.
 */
internal fun bubbleGridSize(raw: JSONObject): HaGridSize {
    val columns = raw.optInt("columns", 4).takeIf { it in 1..4 } ?: 4
    val rows = (raw.opt("rows") as? Number)?.toDouble()?.takeIf { it > 0 }
    val asked = if (raw.opt("card_type") == "separator") {
        if (raw.isNull("rows")) 0.8 else null
    } else rows
    return HaGridSize(columns * 3, asked?.toInt()?.coerceAtLeast(1), asked)
}
