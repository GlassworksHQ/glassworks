/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.RunsPastSlot
import dev.glassworks.engine.vitro.ui.SlotOverrun
import dev.glassworks.engine.vitro.ui.SpillsPastEdges
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * The slot of [card], whose `ha-card` has no `height: 100%`, in a sections grid with a fixed number of rows: the slot has the
 * rows' height and the card its own. A shorter card ends before the slot does, a taller one runs on over what's below
 * ([SpillsPastEdges]), and the view scrolls to its end ([RunsPastSlot]). A `card_mod` with `height: 100%` fills the slot.
 */
@SuppressLint("ViewConstructor")
internal class OwnHeightSlot(
    ctx: VitroCardContext,
    val card: CardSurface,
    /** [SlotOverrun]'s. */
    onSpill: ((Boolean) -> Unit)? = null,
) : FrameLayout(ctx.context), SpillsPastEdges, RunsPastSlot {
    private val overrun = SlotOverrun(this, onSpill)

    override var runsPastSlotPx = 0
        private set

    init {
        clipChildren = false
        clipToPadding = false
        addView(card, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val exactSlot = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        val fillSlot = exactSlot && card.activeCardMod.fixedHeight?.trim()?.equals("100%", ignoreCase = true) == true
        val innerW = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        val cardHeightSpec = if (fillSlot) {
            MeasureSpec.makeMeasureSpec((MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom).coerceAtLeast(0), MeasureSpec.EXACTLY)
        } else {
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        }
        card.measure(MeasureSpec.makeMeasureSpec(innerW, MeasureSpec.getMode(widthMeasureSpec)), cardHeightSpec)
        val h = if (exactSlot) MeasureSpec.getSize(heightMeasureSpec) else card.measuredHeight + paddingTop + paddingBottom
        setMeasuredDimension(resolveSize(card.measuredWidth + paddingLeft + paddingRight, widthMeasureSpec), h)
        runsPastSlotPx = (paddingTop + card.measuredHeight + paddingBottom - h).coerceAtLeast(0)
        overrun.measured()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        card.layout(paddingLeft, paddingTop, paddingLeft + card.measuredWidth, paddingTop + card.measuredHeight)
        overrun.tell()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        overrun.attached()
    }

    override fun onDetachedFromWindow() {
        overrun.detached()
        super.onDetachedFromWindow()
    }

    companion object {
        /** [view], in a slot of its own where [config] gives its rows a fixed height. */
        fun of(ctx: VitroCardContext, config: CardConfig, view: CardSurface, onSpill: ((Boolean) -> Unit)? = null): android.view.View {
            if (HaGridSize.of(config).rows == null) return view
            view.cardType = config.type
            view.applyCardMod(config)
            return if (view.failure != null) view else OwnHeightSlot(ctx, view, onSpill)
        }
    }
}
