/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ErrorCardView
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.HaStack
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.gapBetweenShown
import dev.glassworks.engine.vitro.ui.styleVars
import org.json.JSONObject

private enum class StackMode { VERTICAL, HORIZONTAL, ERROR }

// stack-in-card.ts spreads config over { mode: "vertical" }. Even null replaces the default,
// so the inner card becomes `null-stack`, which HA renders as hui-error-card.
private fun JSONObject.stackMode(): StackMode = when {
    !has("mode") || opt("mode") == "vertical" -> StackMode.VERTICAL
    opt("mode") == "horizontal" -> StackMode.HORIZONTAL
    else -> StackMode.ERROR
}

/**
 * Native `custom:stack-in-card` (`mode: vertical | horizontal`), after stack-in-card 0.2.0: the cards sit in a
 * plain vertical (or horizontal) stack inside this one surface, with the stack's usual gap
 * (`--vertical-stack-card-gap`, 8 px by default), and lose their own backgrounds and shadows so they read as one
 * card. `keep: { background: true }` keeps the backgrounds (and `border_radius: true` their rounding);
 * `keep: { margin: true }` also pads the stack 8 px. `keep: { box_shadow: true }` keeps their shadows, round cards with no
 * fill of their own too ([castShadow]), as far as this card's edge. An optional `title` heads the card.
 */
open class StackInCardView(
    ctx: VitroCardContext,
    protected val config: CardConfig,
    build: CardBuilder,
) : CardSurface(ctx), ExactHeight {
    private val keep = config.raw.optJSONObject("keep") ?: JSONObject()

    /** The built child cards, in order. */
    val children: List<View>

    // A child whose content overflows its slot (a big heading in a 1-row Markdown card) paints past it, as in the browser;
    // only the card's own rounded outline clips.
    private val column = ExactStackColumn(ctx.context)

    /** Its title's and its cards' exact heights, and its own insets round them, as [VerticalStackInCardView]'s. */
    override val exactHeightPx: Float
        get() = (ExactHeight.of(column, column.measuredHeight) + measuredHeight - column.measuredHeight).toFloat()

    override val mainHeightPx: Int
        get() = ExactHeight.mainOf(column, column.measuredHeight).let { if (it == column.measuredHeight) -1 else it + measuredHeight - column.measuredHeight }

    init {
        // `<ha-card header=${title}>` (stack-in-card.ts:98).
        config.title?.takeIf { it.isNotEmpty() }?.let { column.addView(haCardHeader(ctx, it), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        val mode = config.raw.stackMode()
        val horizontal = mode == StackMode.HORIZONTAL
        // stack-in-card 0.2.0 wraps the cards in a plain vertical/horizontal stack; `keep.margin` turns on
        // `outer_padding`, 8 px around that stack.
        val outerPadding = if (keep.has("outer_padding")) keep.optBoolean("outer_padding") else keep.optBoolean("margin", false)
        // The inner stack's gap: `--vertical-stack-card-gap` (or the horizontal one), then `--stack-card-gap`, 8 px.
        // Each name from the stack's own card_mod first, then the enclosing cards' (inherited), then the theme's.
        val own = dev.glassworks.engine.vitro.theme.ThemeResolver.cardStyleForLayout(config.raw, ctx.styleVars(), ctx.theme).declarations
        val vars = ctx.styleVars(own)
        val gapVar = listOf(if (horizontal) "horizontal-stack-card-gap" else "vertical-stack-card-gap", "stack-card-gap")
            .firstNotNullOfOrNull { vars[it] }
        val gapCss = dev.glassworks.engine.vitro.theme.ThemeResolver.parseDimensionDp(gapVar, 8f)
        val gap = ctx.px(gapCss)
        // The very stack HA's own `horizontal-stack` or `vertical-stack` is here: a hidden card leaves no gap.
        val stack = (if (horizontal) HorizontalStackRow(ctx.context, gap) else ExactStackColumn(ctx.context)).apply {
            clipChildren = false
            clipToPadding = false
            // One of HA's, in an `ha-card` as tall as what's in it.
            (this as HaStack).heightIsDefinite = false
            gapBetweenShown(gap, vertical = !horizontal)
            (this as? ExactStackColumn)?.gapLostPx = gapCss * ctx.dp - gap
            if (outerPadding && mode != StackMode.ERROR) {
                val pad = ctx.px(8f)
                setPadding(pad, pad, pad, pad)
            }
        }
        children = if (mode == StackMode.ERROR) listOf(ErrorCardView(ctx, null)) else config.childCards.map(build)
        for (v in children) {
            strip(v)
            stack.addView(v, if (horizontal) LinearLayout.LayoutParams(0, MATCH_PARENT, 1f) else LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        column.addView(stack, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(column, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    // card-mod padding on the outer ha-card adds to the inner stack's own padding, as in the browser.
    override fun clearDefaultInnerPadding() = Unit

    /** Takes the surface off each card in [v]'s tree, matching stack-in-card 0.2.0 (`_loopChildren` / `_updateChildren`). */
    private fun strip(v: View) {
        // stack-in-card.ts:112 stops at a nested STACK-IN-CARD without touching it or its children.
        if (v is StackInCardView) return
        // stack-in-card.ts:124-131: when a child has its own `ha-card` (including containers such as
        // `vertical-stack-in-card`), style only that outer surface and do not recurse into its inner cards.
        if (v is CardSurface) {
            v.makeSeamless(
                keepBackground = keep.optBoolean("background", false), keepRadius = keep.optBoolean("border_radius", false),
                keepBoxShadow = keep.optBoolean("box_shadow", false), keepMargin = keep.optBoolean("margin", false),
            )
            return
        }
        // auto-entities and entity-filter replace their inner card when matches change: the replacement shares the surface too.
        if (v is AutoEntitiesCardView) {
            v.onInnerBuilt = { inner -> strip(inner) }
            return
        }
        if (v is EntityFilterCardView) {
            v.onInnerBuilt = { inner -> strip(inner) }
            return
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) strip(v.getChildAt(i))
    }
}

internal object StackInCardSpec : CardSpec(
    type = "custom:stack-in-card",
    build = { StackInCardView(ctx, card, childBuilder) },
    // stack-in-card 0.2.0 delegates getCardSize to the inner card, including hui-error-card.
    masonry = MasonrySize.Live {
        when (raw.stackMode()) {
            StackMode.HORIZONTAL -> card.childCards.maxOfOrNull { of(it) } ?: 0.0
            StackMode.VERTICAL -> card.childCards.sumOf { of(it) }
            StackMode.ERROR -> 1.0
        }
    },
    // stack-in-card 0.2.0.
    configError = { if (!truthy("cards")) "There is no cards parameter defined" else null },
)
