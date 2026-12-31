/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams
import dev.glassworks.engine.vitro.cards.IslandCard
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.ViewConfig

internal fun VitroView.panelContent(view: ViewConfig, ctx: VitroCardContext, card: CardConfig): FrameLayout {
    // The warning over a card scrolls with it: the card's own height isn't known apart there.
    val alone = view.cards.size == 1
    val height = layoutStyle(card, ctx).takeIf { it.heightImportant && alone }?.let(card::panelStyle)
    val panel = ctx.forPanel(card.type).let { if (height?.setsPanelHeight() == true) VitroCardContext(it.session, it.scope.inFixedSlot()) else it }
    // A flow card draws itself into the view's height, told that it's in one.
    val flow = card.isFlowCard
    fun make() = buildCard(card, panel, fillViewport = true, layout = if (flow) "panel" else null)
    fun wrap(built: View, scrolls: Boolean): View {
        val visible = wrapVisibility(card, built, ctx)
        return if (alone) visible else PanelWarning(ctx, visible, scrolls)
    }

    // Placement can run after the scheduler has left its build scope. Keep the page's one budget.
    val layers = layerPool.buildingLayers
    fun place(scroll: PanelScrollView, built: View) {
        val wrapped = wrap(built, scrolls = true)
        // The card can start hidden. Its height rule stays the same when its conditions change.
        val fills = card.fillsPanel() || built.outerMarginFrame(visibleOnly = false) is SlotHeightFrame
        scroll.fill(fills, exactly = flow && alone, height = height, card = built)
        scroll.isVerticalScrollBarEnabled = false
        scroll.addView(wrapped, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        layerPanelCards(card, built, wrapped, scroll, panel, layers)
    }

    // Only the native idle planner can promise a scroller before it knows the card. The empty
    // scroller stays hidden. An early tap completes this one first-screen step before drawing.
    val index = scheduler.buildingIndex
    if (scheduler.sliceAll && index in viewCache.preparedNative) {
        val scroll = PanelScrollView(context)
        checkNotNull(scheduler.pendingSteps).add(CardStep(card, ::make, { built ->
            if (viewCache[index]?.let { viewCache.cardsHidden[it] } == true) layers?.park()
            place(scroll, built)
        }, firstScreen = true))
        return scroll
    }

    val built = make()
    if (built.unwrapMarginFrame() is IslandCard) return IslandPanelFrame(context).apply {
        addView(wrap(built, scrolls = false), LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }
    return PanelScrollView(context).also { place(it, built) }
}
