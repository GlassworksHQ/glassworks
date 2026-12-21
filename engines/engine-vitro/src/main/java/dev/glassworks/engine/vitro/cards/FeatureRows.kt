/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext

/** A card nested in a stack loses its grid layout but inherits the section's --column-gap. */
internal val VitroCardContext.featureColumnGapCss: Float
    get() = if (cardLayout == "grid" || viewType == "sections") 8f else 0f

/** ha-tile-container and hui-card-features share these slots across tile and area cards. */
internal fun addFeatureRows(
    ctx: VitroCardContext,
    rootCol: LinearLayout,
    row: LinearLayout,
    built: List<View>,
    inline: Boolean,
    fixedHeight: Boolean,
    onInline: (View) -> Unit,
): List<InlineFeaturePair> {
    fun featureLp() = LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(FEATURE_HEIGHT_CSS)).apply {
        leftMargin = ctx.px(FEATURE_SIDE_PAD_CSS)
        rightMargin = ctx.px(FEATURE_SIDE_PAD_CSS)
        bottomMargin = ctx.px(FEATURE_GAP_CSS)
    }

    // `features_position: inline`: HA shows the first feature beside the info (36 px tall, or 42 px with features
    // below in a fixed-height grid), and the rest below it in up to two columns separated by a 1 px divider
    // (`ha-tile-container.ts` `.has-features-below` & `hui-card-features.ts` `.divided`: grid column gap
    // `calc(var(--column-gap, 0px) + 24px)`, divider inset `calc(12px + var(--column-gap, 0px) / 2)` via negative
    // `margin-inline-start` + equal `padding-inline-start` + `border-inline-start: 1px solid` in `border-box`),
    // a lone last feature spanning full width (`.wide { grid-column: 1 / -1 }`).
    val inlinePairs = ArrayList<InlineFeaturePair>()
    if (inline && built.isNotEmpty()) {
        val first = built.first()
        // ha-tile-container.ts sets --feature-columns: 2 on the inline slot too.
        if (first is TileLightColor) first.featureColumns = 2
        val rest = built.drop(1)
        val inlineHeight = ctx.px(if (rest.isNotEmpty() && fixedHeight) 42f else 36f)
        if (rest.size == 1) {
            rootCol.addView(rest[0], featureLp())
        } else if (rest.size >= 2) {
            val colGap = ctx.featureColumnGapCss
            val gapCss = colGap + 24f
            val gutterW = ctx.px(gapCss)
            val inset = ctx.px(12f + colGap / 2f)
            val gapBefore = (gutterW - inset).coerceAtLeast(0)
            val dividerColor = borderNeutralQuiet(ctx)
            val dividerW = CardSurface.borderPx(1f, ctx.dp)
            for (pair in rest.chunked(2)) {
                if (pair.size == 1) {
                    // `.wide { grid-column: 1 / -1 }`: a lone last feature spans the full width.
                    rootCol.addView(pair[0], featureLp())
                } else {
                    pair.filterIsInstance<TileLightColor>().forEach { it.featureColumns = 2 }
                    val gutter = MirrorFrameLayout(ctx.context).apply {
                        addView(
                            View(ctx.context).apply { setBackgroundColor(dividerColor) },
                            LayoutParams(dividerW, MATCH_PARENT, Gravity.START).apply { marginStart = gapBefore },
                        )
                    }
                    // `.divided` uses `box-sizing: border-box`, so `border-inline-start: 1px solid` shrinks column 2's
                    // content box by `dividerW` and leaves `calc(12px + var(--column-gap, 0px) / 2)` empty on both
                    // sides of the divider (16 px in grid, 12 px in masonry).
                    val rightWrap = MirrorFrameLayout(ctx.context).apply {
                        setPaddingRelative(dividerW, 0, 0, 0)
                        addView(pair[1], LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    }
                    val line = MirrorLinearLayout(ctx.context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        addView(pair[0], LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                        addView(gutter, LinearLayout.LayoutParams(gutterW, MATCH_PARENT))
                        addView(rightWrap, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                    }
                    inlinePairs += InlineFeaturePair(line, pair[0], gutter, rightWrap, pair[1], dividerW, gapCss * ctx.dp)
                    rootCol.addView(line, featureLp())
                }
            }
        }
        val slot = MirrorFrameLayout(ctx.context).apply {
            setPaddingRelative(0, 0, ctx.px(12f), 0)
            addView(first, LayoutParams(MATCH_PARENT, inlineHeight, Gravity.CENTER_VERTICAL))
        }
        onInline(slot)
        row.addView(slot, LinearLayout.LayoutParams(0, inlineHeight))
    } else {
        for (v in built) rootCol.addView(v, featureLp())
    }
    return inlinePairs
}

/** A 2-column row under an inline feature so [bindFeatures] can hide the divider or row when children hide. */
internal class InlineFeaturePair(
    val line: LinearLayout,
    val left: View,
    val gutter: View,
    val rightWrap: FrameLayout,
    val right: View,
    val dividerW: Int,
    val gapPx: Float,
)

/** What [buildFeatures] made: the card's column and any inline 2-column feature rows. */
internal class TileFeatureViews(
    val rootCol: LinearLayout,
    val inlinePairs: List<InlineFeaturePair>,
)
