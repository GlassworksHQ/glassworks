/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout

/** Content of a [NumberHolder] whose view is wider than its place in the row. */
internal interface FlexItem {
    /** The width it takes in the row, px. */
    val flexWidth: Int
}

/**
 * The number row's slot in `hui-generic-entity-row`'s `.row` (a flex row): the slider's `.flex` or the `.box`, as
 * wide as that flex item is, and never cut to the room the row has left. A flex item doesn't shrink under its
 * minimum: the slider's `.flex` keeps its min-content (`ha-slider`'s `min-width: 100px` and its 8 px margins), and
 * `.box` its `min-width: 45px`. So in a row too narrow for them (an entities card 150 px wide, `.info` down to its
 * padding) the item starts right after the name and runs past the row's end, where the card's
 * `#states > div > * { overflow: clip visible }` cuts it (`hui-input-number-entity-row.ts`,
 * `hui-entities-card.ts`, frontend 20261125.1). A FrameLayout would cut it to the width its parent offers, so the
 * slider was squeezed into the row and the box started 5 px early.
 */
internal class NumberHolder(context: android.content.Context) : MirrorFrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val shown = (0 until childCount).map(::getChildAt).firstOrNull { it.visibility != View.GONE } ?: return
        val width = if (shown is FlexItem) shown.flexWidth else shown.measuredWidth
        if (width != measuredWidth) setMeasuredDimension(width, measuredHeight)
    }
}
