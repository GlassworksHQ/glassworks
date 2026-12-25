/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * An entities card's title over its [rows], which scroll where the card is lower than they are (#4194):
 * hui-entities-card's `#states` has `flex: 1; min-height: 0` and `ha-scrollbar`'s `overflow-y: auto`, while the title
 * and the footer stay. A swipe moves the rows first, then the page. In a card as tall as its rows, or taller, there's
 * nothing to scroll and the page takes the swipe at once.
 */
@SuppressLint("ViewConstructor")
internal class EntitiesScroll(ctx: VitroCardContext, private val rows: FractionalColumn) : FractionalColumn(ctx.context) {
    /** `#states`. It shows no scroll bar, and no glow at its ends. */
    private inner class States : ScrollView(context) {
        init {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            isNestedScrollingEnabled = true
            // The rows take a keyboard's focus, and bring themselves into view.
            isFocusable = false
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            rows.settleOrigin()
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private var title: View? = null
    private var titleHeight: (() -> Float)? = null

    init {
        rows.originOffset = {
            val t = title
            val exact = titleHeight?.invoke()
            // What the title's whole px leave out of its exact height, as in one column with the rows.
            if (t == null || exact == null || t.visibility == GONE) 0f else exact - t.measuredHeight
        }
        addView(States().apply { addView(rows, LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    /** The `.card-header`, over the rows, with its [exact] height when that's no whole px. */
    fun title(view: View, exact: (() -> Float)?) {
        title = view
        titleHeight = exact
        addView(view, 0)
        if (exact != null) exactHeight(view, exact)
    }

    companion object {
        /** Whether [config]'s card takes a fixed number of rows in a section's grid, by the options hui-card reads. */
        fun fixedRows(config: CardConfig): Boolean {
            val grid = config.raw.optJSONObject("grid_options")
            return (if (grid != null) grid.opt("rows") else config.raw.optJSONObject("layout_options")?.opt("grid_rows")) is Number
        }

        /**
         * Whether [config]'s card has a height that can be too low for its rows: from its section's slot or its panel view,
         * its own or the one of the card it's in, or from a card_mod `height`. By the config alone, never by what it measures.
         */
        fun wanted(ctx: VitroCardContext, config: CardConfig): Boolean = ctx.scope.fixedSlot || config.raw.has("card_mod") &&
            ThemeResolver.cardStyleForLayout(config.raw, ctx.theme.vars).fixedHeight.let { it != null && it != "auto" }
    }
}
