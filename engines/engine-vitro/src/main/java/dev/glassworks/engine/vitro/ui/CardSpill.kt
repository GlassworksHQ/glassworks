/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.view.ViewGroup
import android.view.ViewParent

/**
 * A card view that isn't a [CardSurface] but paints past its own bounds as HA's `overflow: visible` box does (layout-card's
 * grid and columns): the view gives it no hardware layer, whose bounds would cut what spills ([LayerPool.spillsPastCard]).
 */
interface SpillsPastEdges

/**
 * Lets [from]'s content run past its card, as GeckoView draws content that no box between it and the page clips
 * (`ha-card` has no `overflow: hidden`). [spill] stops [from] and every view between it and its [CardSurface] from
 * clipping, at their children's boxes and at their padding boxes, and tells the card ([CardSurface.spillContent]). A
 * card that isn't a [CardSurface] (the chips card) is [SpillsPastEdges], so it has no layer to cut the spill, and the
 * walk stops at the [VitroView], whose grids don't clip.
 * Views that spill at once (two rows of features) may share what's round them: it clips again once the last one stops.
 * [unspill] puts back each clip as it was and tells the card again. Each runs once per change, so a view can call
 * them on every measure.
 *
 * Out of the window [from] holds nothing: its card keeps a list of the views that spill, and one rebuilt around a new view
 * would stay a spilling card, with no layer, for a view nobody has. Back in the window it spills again by itself. A container
 * that takes a card out and puts the same one back (layout-card's columns) leaves what's in it unmeasured.
 */
internal class CardSpill(private val from: View) : View.OnAttachStateChangeListener {
    /** What [from] last asked for. */
    private var wanted = false

    init {
        from.addOnAttachStateChangeListener(this)
    }

    override fun onViewAttachedToWindow(v: View) {
        // Measured before it was here, it knew only the boxes round it then.
        if (wanted && card == null) release()
        if (wanted) hold()
    }

    override fun onViewDetachedFromWindow(v: View) = release()

    /** Whether [from] spills now, and the card it told (null with no card round it). */
    var spilled = false
        private set
    private var card: CardSurface? = null

    /** The views [spill] stopped clipping. */
    private val unclipped = ArrayList<ViewGroup>(0)

    fun spill() {
        wanted = true
        hold()
    }

    fun unspill() {
        wanted = false
        release()
    }

    private fun hold() {
        if (spilled) return
        spilled = true
        var p: ViewParent? = from as? ViewGroup ?: from.parent
        while (p is ViewGroup && p !is VitroView) {
            if (p is CardSurface) {
                card = p
                p.spillContent(from)
                return
            }
            unclipped += p
            val group = p
            held.getOrPut(group) { Held(group.clipChildren, group.clipToPadding) }.by++
            p.clipChildren = false
            p.clipToPadding = false
            p = p.parent
        }
    }

    private fun release() {
        if (!spilled) return
        spilled = false
        val c = card
        card = null
        for (group in unclipped) {
            val h = held[group] ?: continue
            if (--h.by > 0) continue
            held -= group
            group.clipChildren = h.children
            group.clipToPadding = h.padding
        }
        unclipped.clear()
        c?.unspillContent(from)
    }

    /** A view that doesn't clip for [by] views that spill, and its clips before the first of them. */
    private class Held(val children: Boolean, val padding: Boolean, var by: Int = 0)

    private companion object {
        /** Every view a [spill] holds open, over all the cards. Main thread. */
        val held = java.util.WeakHashMap<ViewGroup, Held>()
    }
}
