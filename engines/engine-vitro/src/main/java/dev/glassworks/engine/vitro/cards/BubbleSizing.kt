/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/** `setLayout` (`tools/utils.js:1125`) and standalone pop-up `_getRenderedCardConfig` (`pop-up/cards/create.js:1022`): `card_layout`, else `large` outside masonry or on a direct grid card with explicit rows. [pinned]: sub-buttons along the bottom. */
internal fun bubbleIsLarge(ctx: VitroCardContext, raw: JSONObject, pinned: Boolean): Boolean = when (raw.text("card_layout")) {
    "large", "large-2-rows", "large-sub-buttons-grid" -> true
    "normal" -> pinned
    else -> pinned ||
        (ctx.viewType != null && ctx.viewType != "masonry") ||
        (ctx.cardLayout == "grid" && !raw.has("card_layout") && hasExplicitBubbleRows(raw))
}

private fun hasExplicitBubbleRows(raw: JSONObject): Boolean =
    raw.has("rows") || raw.optJSONObject("grid_options")?.has("rows") == true || raw.optJSONObject("layout_options")?.has("grid_rows") == true

private fun rowVar(ctx: VitroCardContext, name: String, grid: String, default: Float): Float =
    ThemeResolver.parseDimensionDp(ctx.cardVars[name] ?: ctx.theme.vars[grid], default)

/** `--row-height`, set by a sections view or a standalone pop-up's cards grid (`pop-up/cards/styles.css:11`). */
internal fun bubbleRowHeight(ctx: VitroCardContext): Float? =
    if (ctx.viewType == "sections" || ctx.cardVars["row-height"] != null) rowVar(ctx, "row-height", "ha-section-grid-row-height", 56f) else null

/** `--row-gap`, set by a sections view or a standalone pop-up's cards grid (`pop-up/cards/styles.css:9`). */
internal fun bubbleRowGap(ctx: VitroCardContext): Float =
    if (ctx.viewType == "sections" || ctx.cardVars["row-gap"] != null) rowVar(ctx, "row-gap", "ha-section-grid-row-gap", 8f) else 8f

/** The smallest `rows` a large Bubble card keeps its content in: 43 px of a button, for its 42 px icon and its two lines. */
internal const val BUBBLE_MIN_ROWS = 0.8f

/** The most rows the compat rule admits (`bubbleRows`). A card with more, drawn here only without Bubble's script, stops there. */
internal const val BUBBLE_MAX_ROWS = 24f

/** A large separator's `rows`, unless it says. */
internal const val BUBBLE_SEPARATOR_ROWS = 0.8f

/** Bubble Card 3.4.3, `getGridOptions` (`src/index.js:563-576`). One Bubble column spans three grid columns.
 * `horizontal-buttons-stack` defaults to 1.3 rows; a separator defaults to 0.8 rows whenever `rows` is falsy.
 * [HaGridSize.of] applies the view's `grid_options` overrides afterward.
 */
internal fun bubbleGridSize(raw: JSONObject): HaGridSize {
    val columns = raw.optInt("columns", 4).takeIf { it in 1..4 } ?: 4
    val rows = (raw.opt("rows") as? Number)?.toDouble()?.takeIf { it > 0 }
    val asked = when (raw.opt("card_type")) {
        "horizontal-buttons-stack" -> 1.3
        "separator" -> {
            val v = raw.opt("rows")
            val falsy = v == null || v === JSONObject.NULL || v == false || v == "" ||
                (v is Number && (v.toDouble() == 0.0 || v.toDouble().isNaN()))
            if (falsy) 0.8 else null
        }
        else -> rows
    }
    return HaGridSize(columns * 3, asked?.toInt()?.coerceAtLeast(1), asked)
}
