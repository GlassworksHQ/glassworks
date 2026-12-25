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
import dev.glassworks.engine.vitro.ui.SpillTouch
import dev.glassworks.engine.vitro.ui.SpillsPastEdges
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.runsPastSlotChanged

/**
 * The slot of [card], whose `ha-card` has no `height: 100%`, in a sections grid with a fixed number of rows: the slot has the
 * rows' height and the card its own. A shorter card ends before the slot does, a taller one runs on over what's below
 * ([SpillsPastEdges]), and the view scrolls to its end ([RunsPastSlot]). A `card_mod` with `height: 100%` fills the slot.
 */
@SuppressLint("ViewConstructor")
internal class OwnHeightSlot(
    ctx: VitroCardContext,
    val card: CardSurface,
    /** Told whether the card runs past the slot, by a card that hands on taps there itself; null has the slot do it. */
    private val onSpill: ((Boolean) -> Unit)? = null,
) : FrameLayout(ctx.context), SpillsPastEdges, RunsPastSlot {
    private val spillTouch = SpillTouch(this)

    override var runsPastSlotPx = 0
        private set

    /** What the scroller was last told ([runsPastSlotChanged]). */
    private var told = 0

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
        takeTaps()
    }

    /** Taps on the card where it runs past the slot. */
    private fun takeTaps() {
        val spills = runsPastSlotPx > 0
        if (onSpill != null) onSpill.invoke(spills) else if (spills && isAttachedToWindow) spillTouch.start() else spillTouch.stop()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        card.layout(paddingLeft, paddingTop, paddingLeft + card.measuredWidth, paddingTop + card.measuredHeight)
        tell()
    }

    private fun tell() {
        if (runsPastSlotPx == told) return
        told = runsPastSlotPx
        // Not in the middle of the scroller's own layout.
        post { runsPastSlotChanged() }
    }

    /** Back in the window (a view shown again), it may not be measured anew. */
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        takeTaps()
        tell()
    }

    override fun onDetachedFromWindow() {
        spillTouch.stop()
        told = 0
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
