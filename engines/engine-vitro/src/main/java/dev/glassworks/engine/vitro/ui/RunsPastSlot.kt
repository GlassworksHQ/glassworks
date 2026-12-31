/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import java.util.Collections
import java.util.WeakHashMap

/**
 * A card that can be taller than its slot (a sections grid's `grid_options.rows`) and shows past it, over what's below, as on
 * Home Assistant's page. When nothing is below, that page scrolls on to the card's end, and so does a [ReachingScrollView] (#4240).
 */
internal interface RunsPastSlot {
    /** How far its content runs past the bottom of the card's view, px, whether or not there's room for it; 0 for not at all. */
    val runsPastSlotPx: Int

    /** A stack child can fit its own view but run past the slot the stack was given. */
    val spillsPastSlot: Boolean get() = runsPastSlotPx > 0
}

/** Whether [view], or a card in it, can show past its slot. How far at another width, only a measure says. */
internal fun canRunPastSlot(view: View): Boolean =
    view is RunsPastSlot || view is ViewGroup && (0 until view.childCount).any { canRunPastSlot(view.getChildAt(it)) }

/** Tells the scroller this card is in that its [RunsPastSlot.runsPastSlotPx] may be another. Main thread. */
internal fun <T> T.runsPastSlotChanged() where T : View, T : RunsPastSlot {
    (generateSequence(parent) { it.parent }.firstOrNull { it is ScrollView } as? ReachingScrollView)?.reachFor(this)
}

/**
 * What the slot of a card that runs past it does about it: taps there reach the card ([SpillTouch]), and the scroller its end.
 * [onSpill]: told whether the card runs past the slot, by a card that hands on taps there itself; null has this do it.
 */
internal class SlotOverrun<T>(private val slot: T, private val onSpill: ((Boolean) -> Unit)? = null) where T : ViewGroup, T : RunsPastSlot {
    private val touch = SpillTouch(slot)

    /** What the scroller was last told ([runsPastSlotChanged]). */
    private var told = 0

    fun measured() {
        val spills = slot.spillsPastSlot
        if (onSpill != null) onSpill.invoke(spills) else if (spills && slot.isAttachedToWindow) touch.start() else touch.stop()
    }

    /** From the slot's layout. */
    fun tell() {
        val end = if (slot.spillsPastSlot) slot.height + slot.runsPastSlotPx else 0
        if (end == told) return
        told = end
        // Not in the middle of the scroller's own layout.
        slot.post { slot.runsPastSlotChanged() }
    }

    /** Back in the window (a view shown again), it may not be measured anew. */
    fun attached() {
        measured()
        tell()
    }

    fun detached() {
        touch.stop()
        told = 0
    }
}

/**
 * A dashboard view's scroller, whose content ends no sooner than the last card's own end ([RunsPastSlot]). Only the content's
 * height changes: the cards keep their places at its top, so what they need can't depend on it, and one more layout settles it.
 */
internal open class ReachingScrollView(context: Context) : InsetScrollView(context) {
    private val runners: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())

    /** Where the lowest of the [runners] ends in the content, px; 0 without one. */
    private var reach = 0

    // Margins and tall cards can extend past the band ViewportCull keeps ready. Record how far each
    // outer grid or masonry item extends during the existing layout walk, including cards nested in stacks.
    private var overruns: MutableMap<View, Int>? = null

    fun overrunOf(child: View): Int = overruns?.get(child) ?: 0

    fun reachFor(card: View) {
        if ((card as RunsPastSlot).spillsPastSlot) runners.add(card) else if (!runners.remove(card)) return
        requestLayout()
    }

    override fun measureChildWithMargins(child: View, parentWidthMeasureSpec: Int, widthUsed: Int, parentHeightMeasureSpec: Int, heightUsed: Int) {
        super.measureChildWithMargins(child, parentWidthMeasureSpec, widthUsed, parentHeightMeasureSpec, heightUsed)
        if (child.measuredHeight < reach) child.measure(exactly(child.measuredWidth), exactly(reach))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val content = getChildAt(0) ?: return
        val was = reach
        overruns?.clear()
        reach = if (runners.isEmpty()) 0 else runners.maxOf { endIn(content, it) }
        // The content must grow, or was made this tall for a card that no longer needs it.
        if (reach > content.height || reach < was && content.height == was) post(::requestLayout)
    }

    /** Where [card]'s own content ends in [content], px; 0 while it isn't shown there. */
    private fun endIn(content: View, card: View): Int {
        var y = card.height + (card as RunsPastSlot).runsPastSlotPx
        var v = card
        while (v !== content) {
            if (v.visibility != VISIBLE) return 0
            if (y > v.height && (v.parent as? CullableContainer)?.cullsChildren == true) {
                val extra = overruns ?: java.util.IdentityHashMap<View, Int>().also { overruns = it }
                extra[v] = maxOf(extra[v] ?: 0, y - v.height)
            }
            y += v.top
            v = v.parent as? View ?: return 0
        }
        return y
    }

    private fun exactly(px: Int) = MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY)
}
