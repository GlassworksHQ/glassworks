/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.CardColumn
import dev.glassworks.engine.vitro.ui.HaMasonry
import dev.glassworks.engine.vitro.ui.MasonryColumnsLayout
import dev.glassworks.engine.vitro.ui.SpillsPastEdges
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * `custom:layout-card` without a `layout_type`: the cards in HA's own `hui-masonry-view`, whose `setConfig` does nothing,
 * so any `layout` is left out (layout-card 2.4.7, `layout-card.ts`). As in the view, the columns are counted from the
 * [screenDp] px of the screen, one fewer with the sidebar open, however narrow the card is ([HaMasonry]).
 *
 * HA 2026.10 draws it so. Since 2026.11 the masonry view needs a `path` that layout-card doesn't give it, and it draws
 * nothing at all; Vitro still draws the cards (#3369).
 */
@SuppressLint("ViewConstructor")
internal class MasonryLayoutCard(
    private val ctx: VitroCardContext,
    config: CardConfig,
    build: CardBuilder,
    private val screenDp: Int = (ctx.context.resources.displayMetrics.widthPixels / ctx.dp).toInt(),
) : FrameLayout(ctx.context), SpillsPastEdges {
    // hui-masonry-view puts them straight in its columns, with no hui-card of its own, in every release Vitro supports.
    private val cards = layoutCardChildren(config).filter { it.type != "custom:layout-break" }.map { it to build(it) }

    /** `#columns { margin: 0 4px }` under the view's 4 px; a column is at most 500 px wide, 600 on a screen under 600. */
    private val row = MasonryColumnsLayout(ctx.context, ctx.px(if (screenDp < 600) 600f else 500f)).apply {
        setPadding(ctx.px(4f), ctx.px(4f), ctx.px(4f), 0)
        clipChildren = false
        clipToPadding = false
    }

    /** Whether the sidebar was open when the cards were last placed; null: they weren't yet. */
    private var placedOpen: Boolean? = null

    init {
        clipChildren = false
        clipToPadding = false
        addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    // A sidebar that opens or closes changes the card's width.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val open = ctx.scope.sidebarOpen()
        if (open != placedOpen) place(open)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun place(open: Boolean) {
        placedOpen = open
        val (columnOf, count) = HaMasonry.place(cards.map { it.first }, screenDp, { it.entity?.let(ctx.store::get) }, open) { shownNow(ctx, it) }
        // `margin: var(--masonry-view-card-margin, 4px 4px 8px)`, collapsing from card to card. The sides stay on a narrow
        // screen: the media query that drops them loses to the more specific `.column > *:not([hidden])`.
        val m = MushroomTitleCardView.paddingDp(ctx.theme.vars["masonry-view-card-margin"]) ?: floatArrayOf(4f, 4f, 8f, 4f)
        val columns = List(count) {
            CardColumn(ctx.context, ctx.px(m[0]), ctx.px(maxOf(0f, m[0] - m[2]))).apply { clipChildren = false; clipToPadding = false }
        }
        cards.forEachIndexed { i, (_, view) ->
            (view.parent as? ViewGroup)?.removeView(view)
            columns[columnOf[i]].addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                setMargins(ctx.px(m[3]), ctx.px(m[0]), ctx.px(m[1]), ctx.px(m[2]))
            })
        }
        row.removeAllViews()
        for (column in columns) row.addView(column, LinearLayout.LayoutParams(0, WRAP_CONTENT))
    }
}
