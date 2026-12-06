/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.view.ViewGroup
import android.view.ViewParent

/**
 * Lets [from]'s content run past its card, as GeckoView draws content that no box between it and the page clips
 * (`ha-card` has no `overflow: hidden`). [spill] stops [from] and every view between it and its [CardSurface] from
 * clipping, at their children's boxes and at their padding boxes, and tells the card ([CardSurface.spillContent]). A
 * card that isn't a [CardSurface] (the chips card) is [SpillsPastEdges], so it has no layer to cut the spill, and the
 * walk stops at the [VitroView], whose grids don't clip.
 * [unspill] puts back each clip as it was and tells the card again. Each runs once per change, so a view can call
 * them on every measure. Call [unspill] when [from] leaves the window: its card keeps a list of the views that spill.
 */
internal class CardSpill(private val from: View) {
    /** Whether [from] spills now, and the card it told (null with no card round it). */
    var spilled = false
        private set
    private var card: CardSurface? = null

    /** The views [spill] stopped clipping, and their clips before it ([CLIPS_CHILDREN], [CLIPS_TO_PADDING]). */
    private val unclipped = ArrayList<ViewGroup>(0)
    private val flags = ArrayList<Int>(0)

    fun spill() {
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
            flags += (if (p.clipChildren) CLIPS_CHILDREN else 0) or (if (p.clipToPadding) CLIPS_TO_PADDING else 0)
            p.clipChildren = false
            p.clipToPadding = false
            p = p.parent
        }
    }

    fun unspill() {
        if (!spilled) return
        spilled = false
        val c = card
        card = null
        for (i in unclipped.indices) {
            unclipped[i].clipChildren = flags[i] and CLIPS_CHILDREN != 0
            unclipped[i].clipToPadding = flags[i] and CLIPS_TO_PADDING != 0
        }
        unclipped.clear()
        flags.clear()
        c?.unspillContent(from)
    }

    private companion object {
        const val CLIPS_CHILDREN = 1
        const val CLIPS_TO_PADDING = 2
    }
}
