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
import dev.glassworks.engine.vitro.ui.FollowsViewport
import dev.glassworks.engine.vitro.ui.viewport

/**
 * `custom:layout-card` without a `layout_type`: the cards in HA's own `hui-masonry-view`, whose `setConfig` does nothing,
 * so any `layout` is left out (layout-card 2.4.7, `layout-card.ts`). As in the view, the columns are counted from the
 * px of the page's window, one fewer with the sidebar open, however narrow the card is ([HaMasonry]).
 *
 * HA 2026.10 draws it so. Since 2026.11 the masonry view needs a `path` that layout-card doesn't give it, and it draws
 * nothing at all; Vitro still draws the cards (#3369).
 */
@SuppressLint("ViewConstructor")
internal class MasonryLayoutCard(
    private val ctx: VitroCardContext,
    config: CardConfig,
    build: CardBuilder,
    /** A width to count from in place of the page's (tests). */
    private val screenDp: Int? = null,
) : FrameLayout(ctx.context), SpillsPastEdges, FollowsViewport {
    override fun viewportChanged() = requestLayout()

    // hui-masonry-view puts them straight in its columns, with no hui-card of its own, in every release Vitro supports.
    private val cards = config.childCards.filter { it.type != "custom:layout-break" }.map { it to build(it) }

    /** `#columns { margin: 0 4px }` under the view's 4 px; a column is at most 500 px wide, 600 on a screen under 600. */
    private val row = MasonryColumnsLayout(ctx.context) { ctx.px(if ((screenDp ?: ctx.viewport.widthDp) < 600) 600f else 500f) }.apply {
        setPadding(ctx.px(4f), ctx.px(4f), ctx.px(4f), 0)
        clipChildren = false
        clipToPadding = false
    }

    /** Whether the sidebar was open when the cards were last placed; null: they weren't yet. */
    private var placedOpen: Boolean? = null
    private var placedDp = -1

    init {
        clipChildren = false
        clipToPadding = false
        addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    // A sidebar that opens or closes changes the card's width.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val open = ctx.scope.sidebar.open()
        val page = screenDp ?: ctx.viewport.widthDp
        if (open != placedOpen || page != placedDp) place(open, page)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun place(open: Boolean, page: Int) {
        placedOpen = open
        placedDp = page
        val (columnOf, count) = HaMasonry.place(cards.map { it.first }, page, CardStates(ctx.store, haConfig = ctx.haConfig()), open) { shownNow(ctx, it) }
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
