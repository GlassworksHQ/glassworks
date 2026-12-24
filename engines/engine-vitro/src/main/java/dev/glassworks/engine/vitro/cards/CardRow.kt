/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * A custom card as an entities row ([dev.glassworks.engine.vitro.model.EntityRowConfig.CARD_ROWS]): the card itself, surface
 * and all, as wide as the card's `.card-content` leaves it (16 px on each side) and as tall as it wants.
 */
@SuppressLint("ViewConstructor")
internal class CardRow(ctx: VitroCardContext, val card: View) : FrameLayout(ctx.context), FractionalHeight {
    init {
        setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
        clipToPadding = false
        clipChildren = false
        addView(card, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    override fun fractionalHeight(): Float =
        ExactHeight.of(card, card.measuredHeight).let { exact -> if (exact.isNaN()) measuredHeight.toFloat() else exact.toFloat() }

    /**
     * What runs out of the card's sides shows up to the entities card's own (`#states { overflow-x: hidden }`). HA's rule for
     * each row (`#states > div > * { overflow: clip visible }`) doesn't reach a Mushroom card: its element is an inline box.
     */
    override fun dispatchDraw(canvas: Canvas) {
        canvas.save()
        canvas.clipRect(0f, -1e5f, width.toFloat(), 1e5f)
        super.dispatchDraw(canvas)
        canvas.restore()
    }
}
