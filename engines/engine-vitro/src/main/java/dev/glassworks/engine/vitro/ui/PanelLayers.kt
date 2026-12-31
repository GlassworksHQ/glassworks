/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.model.CardConfig

/**
 * The hardware layers of a panel view that scrolls ([cacheCardAsLayer]): its card gets one, or, when that's a vertical
 * stack, each of the stack's cards does. A chart then isn't drawn again in every frame of a scroll: with a month of
 * hourly values as wide as the screen in the stack, a frame took 44 to 73 ms on the S1 and 32 to 38 on the Shelly XL,
 * and takes 5 and 8 (#4063). [scroller] holds [wrapped], the panel's card as built ([built]) in its conditions.
 *
 * The view's 16 MB go to charts first ([PanelLayers.rank]), and plain cards take none. A stack as a whole would often
 * be over that, and each value that changes would draw in all of it. A card too tall for the limit draws as before, and
 * so does everything in a view that fits on the screen: nothing moves there, and a layer would only cost memory. While
 * nobody sees the view it holds none ([LayerPool.follow]). [ctx]: the panel's own, whose cards cast no shadow ([forPanel]).
 */
internal fun VitroView.layerPanelCards(
    card: CardConfig, built: View, wrapped: View, scroller: View, ctx: VitroCardContext, layers: LayerPool.CardLayerBudget?,
) {
    val column = if (card.type == "vertical-stack") PanelLayers.columnOf(built) else null
    val cards = if (column == null) listOf(wrapped to card) else card.childCards.mapIndexedNotNull { i, child -> column.getChildAt(i)?.let { it to child } }
    layers?.parks = true
    val scrolls = { wrapped.height > scroller.height - scroller.paddingTop - scroller.ownPaddingBottom }
    fun shown(v: View) = v.visibility == View.VISIBLE
    for ((view, config) in cards) PanelLayers.rank(config)?.let { cacheCardAsLayer(view, config, ctx, it, layers = layers) { scrolls() && shown(view) } }
    // The cards are laid out before the stack has its height: they look again when the view starts or stops scrolling, and
    // when conditions hide or show one of them, which may leave every size as it was. A hidden one holds none.
    var before = emptyList<Boolean>()
    scroller.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        val now = cards.map { scrolls() && shown(it.first) }
        if (now != before) {
            before = now
            // Those that give theirs up first.
            cards.sortedBy { shown(it.first) }.forEach { layerPool.again(it.first) }
        }
    }
}

internal object PanelLayers {
    /** Cards of a few lines of text and an icon: a layer saves almost nothing, and a tile's takes 0.8 MB on the S1. */
    private val PLAIN = setOf("tile", "button", "entity", "heading", "custom:mushroom-template-card", "custom:mushroom-entity-card", "custom:mushroom-title-card")

    /** Who gets a layer first where not all fit: a card with a chart in it (1), then any other (0). Null: never. */
    fun rank(card: CardConfig): Int? = when {
        card.type.endsWith("-graph") || card.type.endsWith("-sankey") || card.type == "custom:mini-graph-card" -> 1
        card.type in PLAIN -> null
        else -> card.childCards.mapNotNull(::rank).maxOrNull() ?: 0
    }

    /** The column a vertical stack's cards are in: under its margin and its guard ([contain]), and below its title. */
    fun columnOf(v: View): ExactStackColumn? =
        generateSequence(v) { (it as? ViewGroup)?.run { getChildAt(childCount - 1) } }.firstOrNull { it is ExactStackColumn && it !is TitledColumn } as? ExactStackColumn
}
