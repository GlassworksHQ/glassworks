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
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.ui.Inter
import org.json.JSONObject

/**
 * Native `custom:stack-in-card` (`mode: vertical | horizontal`), after stack-in-card 0.2.0: the cards sit in a
 * plain vertical (or horizontal) stack inside this one surface, with the stack's usual gap
 * (`--vertical-stack-card-gap`, 8 px by default), and lose their own backgrounds and shadows so they read as one
 * card. `keep: { background: true }` keeps the backgrounds (and `border_radius: true` their rounding);
 * `keep: { margin: true }` also pads the stack 8 px. An optional `title` heads the card.
 */
open class StackInCardView(
    ctx: VitroCardContext,
    protected val config: CardConfig,
    build: CardBuilder,
    horizontal: Boolean = config.raw.optString("mode", "vertical") == "horizontal",
) : CardSurface(ctx) {
    private val keep = config.raw.optJSONObject("keep") ?: JSONObject()

    /** The built child cards, in order. */
    val children: List<View>
    private val stack: LinearLayout

    init {
        // A child whose content overflows its slot (a big heading in a 1-row Markdown card) paints past it, as in
        // the browser; only the card's own rounded outline clips.
        val column = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        config.title?.let { t ->
            column.addView(mushroomLabel(ctx, 16f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
                text = t
                setPadding(ctx.px(16f), ctx.px(14f), ctx.px(16f), ctx.px(4f))
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        // stack-in-card 0.2.0 wraps the cards in a plain vertical/horizontal stack; `keep.margin` turns on
        // `outer_padding`, 8 px around that stack.
        val outerPadding = if (keep.has("outer_padding")) keep.optBoolean("outer_padding") else keep.optBoolean("margin", false)
        stack = LinearLayout(ctx.context).apply {
            orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            if (outerPadding) {
                val pad = ctx.px(8f)
                setPadding(pad, pad, pad, pad)
            }
        }
        // The inner stack's gap: `--vertical-stack-card-gap` (or the horizontal one), then `--stack-card-gap`, 8 px.
        // Each name from the stack's own card_mod first, then the enclosing cards' (inherited), then the theme's.
        val vars = dev.glassworks.engine.vitro.theme.ThemeResolver.parseCardMod(config.raw.optJSONObject("card_mod"), ctx.theme.vars).customProperties
        val gapVar = listOf(if (horizontal) "horizontal-stack-card-gap" else "vertical-stack-card-gap", "stack-card-gap")
            .firstNotNullOfOrNull { vars[it] ?: ctx.cardVars[it] ?: ctx.theme.vars[it] }
        val gap = ctx.px(dev.glassworks.engine.vitro.theme.ThemeResolver.parseDimensionDp(gapVar, 8f))
        children = config.childCards.mapIndexed { idx, child ->
            val v = build(child)
            strip(v)
            val lp = if (horizontal) {
                LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { if (idx > 0) marginStart = gap }
            } else {
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (idx > 0) topMargin = gap }
            }
            stack.addView(v, lp)
            v
        }
        column.addView(stack, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(column, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    // card-mod padding on the outer ha-card adds to the inner stack's own padding, as in the browser.
    override fun clearDefaultInnerPadding() = Unit

    /** Takes the surface off every card in [v]'s tree, so the children share this card's one surface. */
    private fun strip(v: View) {
        if (v is CardSurface) {
            v.makeSeamless(
                keepBackground = keep.optBoolean("background", false), keepRadius = keep.optBoolean("border_radius", false),
                keepBoxShadow = keep.optBoolean("box_shadow", false), keepMargin = keep.optBoolean("margin", false),
            )
        }
        // auto-entities replaces its inner card when its matches change: the replacement shares the surface too.
        if (v is AutoEntitiesCardView) {
            v.onInnerBuilt = { inner -> strip(inner) }
            return
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) strip(v.getChildAt(i))
    }
}

/** Native `custom:vertical-stack-in-card` (`horizontal: true` lays it out in a row): [StackInCardView] by another name. */
class VerticalStackInCardView(ctx: VitroCardContext, config: CardConfig, build: CardBuilder) :
    StackInCardView(ctx, config, build, horizontal = config.raw.optBoolean("horizontal", false))

// ---------------------------------------------------------------------------------------------------------------
// custom:layout-card
// ---------------------------------------------------------------------------------------------------------------

internal object StackInCardSpec : CardSpec(
    type = "custom:stack-in-card",
    build = { StackInCardView(ctx, card, childBuilder) },
    // stack-in-card 0.2.0: its inner `${mode}-stack` card's size (vertical unless `mode: horizontal`).
    masonry = MasonrySize.Live {
        if (raw.optString("mode", "vertical") == "horizontal") card.childCards.maxOfOrNull { of(it) } ?: 0.0
        else card.childCards.sumOf { of(it) }
    },
    // stack-in-card 0.2.0.
    configError = { if (!truthy("cards")) "There is no cards parameter defined" else null },
)

internal object VerticalStackInCardSpec : CardSpec(
    type = "custom:vertical-stack-in-card",
    build = { VerticalStackInCardView(ctx, card, childBuilder) },
    // vertical-stack-in-card 1.1.4: the sum of its cards' sizes, horizontal or not.
    masonry = MasonrySize.Live { card.childCards.sumOf { of(it) } },
)
