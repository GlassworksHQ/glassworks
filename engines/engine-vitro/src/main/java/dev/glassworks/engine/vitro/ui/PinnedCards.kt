/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.compat.PinnedPlacement
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.theme.CardModStyle

/**
 * Sends a `position: fixed` card to the current view's overlay instead of the scrolling layout. False (and
 * nothing happens) for every other card, or outside a view build.
 */
internal fun VitroView.pinIfFixed(
    card: CardConfig,
    ctx: VitroCardContext,
    sectionVisibility: List<VisibilityCondition> = emptyList(),
    layout: String? = null,
    sectionCardIndex: Int = -1,
): Boolean {
    val sink = scheduler.pendingPinned ?: return false
    val mod = layoutStyle(card, ctx)
    if (!mod.positionFixed) return false
    // A fixed card still lives in its section: when the section hides, so does the card.
    val view = wrapVisibility(card, buildCard(card, ctx, fillViewport = false, layout = layout), ctx, sectionVisibility)
    if (sectionCardIndex >= 0) clarity?.cardBuilt(scheduler.buildingIndex, sectionCardIndex, card, view)
    sink += view to pinnedLayoutParams(mod, fillsHeight = CardSpecs[card.type]?.fullHeight == true)
    return true
}

/** Fixed lengths are converted once. Percentages follow the viewport, including through a tab's overlay box. */
private class PinnedLength(private val pixels: Int = 0, private val fraction: Float = 0f) {
    fun at(extent: Int): Int = pixels + (fraction * extent).toInt()
}

internal class PinnedLayoutParams(gravity: Int, private val resolve: FrameLayout.LayoutParams.() -> Boolean) :
    FrameLayout.LayoutParams(0, 0, gravity) {
    init {
        refresh()
    }

    fun refresh() = resolve()
}

/**
 * Overlay [FrameLayout.LayoutParams] for a pinned card: gravity from its offsets/transform, margins in dp. Its
 * height is the card-mod `height`, else, for `position: fixed` on a card whose own `ha-card` is `height: 100%`
 * ([fillsHeight]), the viewport's: the viewport is a fixed box's containing block, so HA draws such a card as tall
 * as the screen (a tile pinned with `bottom: 24px` runs from 24 px above the top to 24 px above the bottom, its
 * content centered). Otherwise the card's own height.
 */
internal fun VitroView.pinnedLayoutParams(mod: CardModStyle, fillsHeight: Boolean = false): FrameLayout.LayoutParams {
    fun length(raw: String?): PinnedLength? {
        val v = raw?.trim()?.lowercase() ?: return null
        Regex("""^(-?[\d.]+)%$""").matchEntire(v)?.let { m ->
            return m.groupValues[1].toFloatOrNull()?.let { PinnedLength(fraction = it / 100f) }
        }
        Regex("""^(-?[\d.]+)(px|dp)?$""").matchEntire(v)?.let { m ->
            return m.groupValues[1].toFloatOrNull()?.let { PinnedLength(px(it)) }
        }
        Regex("""^(-?[\d.]+)r?em$""").matchEntire(v)?.let { m ->
            return m.groupValues[1].toFloatOrNull()?.let { PinnedLength(px(it * 16f)) }
        }
        return null
    }
    val horizontal = when {
        mod.fixedCenterX -> Gravity.CENTER_HORIZONTAL
        // Both insets with a width: `left` wins, as CSS resolves it in a left-to-right page.
        mod.fixedLeft == null && mod.fixedRight != null -> Gravity.END
        else -> Gravity.START
    }
    val vertical = when {
        mod.fixedCenterY -> Gravity.CENTER_VERTICAL
        mod.fixedTop == null && mod.fixedBottom != null -> Gravity.BOTTOM
        else -> Gravity.TOP
    }
    // `left` and `right` alone stretch it between them (CSS 2.2 §10.3.7), and it follows the page's width.
    val stretched = mod.fixedLeft != null && mod.fixedRight != null && mod.fixedWidth.let { it == null || it.trim().lowercase() in PinnedPlacement.UNSET }
    val fullHeight = fillsHeight && mod.fixedToViewport && mod.fixedHeight?.trim()?.lowercase() != "auto"
    val fixedWidth = length(mod.fixedWidth)
    val fixedHeight = length(mod.fixedHeight)
    val top = length(mod.fixedTop.takeUnless { mod.fixedCenterY })
    val bottom = length(mod.fixedBottom.takeUnless { mod.fixedCenterY })
    val start = length(mod.fixedLeft.takeUnless { mod.fixedCenterX })
    val end = length(mod.fixedRight.takeUnless { mod.fixedCenterX })
    return PinnedLayoutParams(horizontal or vertical) {
        val w = viewport.widthPx
        val h = viewport.heightPx
        val nextWidth = fixedWidth?.at(w)?.takeIf { it > 0 } ?: if (stretched) MATCH_PARENT else WRAP_CONTENT
        val nextHeight = fixedHeight?.at(h)?.takeIf { it > 0 } ?: if (fullHeight) h else WRAP_CONTENT
        val t = top?.at(h) ?: 0
        val b = bottom?.at(h) ?: 0
        val l = start?.at(w) ?: 0
        val r = end?.at(w) ?: 0
        if (width == nextWidth && height == nextHeight && topMargin == t && bottomMargin == b &&
            marginStart == l && marginEnd == r
        ) return@PinnedLayoutParams false
        width = nextWidth
        height = nextHeight
        topMargin = t
        bottomMargin = b
        marginStart = l
        marginEnd = r
        true
    }
}
