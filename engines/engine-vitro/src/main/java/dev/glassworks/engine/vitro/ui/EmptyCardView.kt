/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.view.View
import dev.glassworks.engine.vitro.cards.CardSpec
import dev.glassworks.engine.vitro.cards.MasonrySize
import org.json.JSONObject
import kotlin.math.ceil

/**
 * A card that draws nothing but holds its slot, as `custom:mushroom-empty-card` does outside the editor: its grid cell
 * (6 columns, 1 row) in a sections view, its place in a column. Its own class, so it isn't taken for the bare [View]
 * the view leaves where a pinned or deferred card goes; it runs no card code, so it needs no [ContainedCard].
 */
open class EmptyCardView(context: Context) : View(context)

internal object MushroomEmptyCardSpec : CardSpec(
    type = "custom:mushroom-empty-card",
    // Mushroom's empty card draws nothing outside the editor; it only holds its grid slot.
    build = { EmptyCardView(context) },
    // Mushroom's empty card: 6 columns, 1 row.
    gridDefaults = { HaGridSize(6, 1) },
)

/** layout-card's `custom:gap-card` (2.4.7, `gap-card.ts`): an empty box [exactHeightPx] tall, whatever its slot offers. */
internal class GapCardView(context: Context, override val exactHeightPx: Float) : EmptyCardView(context), ExactHeight {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(getDefaultSize(suggestedMinimumWidth, widthMeasureSpec), ExactOrigin.roundHalfUp(exactHeightPx.toDouble()))
}

/** `config.height ?? 50`. */
private fun gapHeight(raw: JSONObject): Double = if (raw.isNull("height")) 50.0 else raw.optDouble("height", 0.0)

internal object GapCardSpec : CardSpec(
    type = "custom:gap-card",
    build = { GapCardView(context, gapHeight(card.raw).toFloat() * ctx.dp) },
    masonry = MasonrySize.Live { if (raw.isNull("size")) ceil(gapHeight(raw) / 50) else raw.optDouble("size", 0.0) },
)

/** `custom:layout-break` (`layout-break.ts`) where no layout-card reads it: `display: none`. */
internal object LayoutBreakSpec : CardSpec(
    type = "custom:layout-break",
    build = { GapCardView(context, 0f) },
    masonry = MasonrySize.Live { 0.0 },
)
