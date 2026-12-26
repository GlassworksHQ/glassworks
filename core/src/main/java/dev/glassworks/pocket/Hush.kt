/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.view.View
import android.view.ViewGroup
import java.util.WeakHashMap

/**
 * What's behind something over the page, kept quiet while that's open: silent for TalkBack, and with [focus] no place for
 * the keyboard to land. Several may be open at once, one over the other, and close in any order: a view gets back what it
 * had before the first of them once the last one lets go ([end]). Main thread.
 */
internal class Hush(private val views: List<View>, private val focus: Boolean = true) {
    /** What a view had, and how many keep it [quiet] and [unfocused]. It mustn't hold a view: [held] would keep that for good. */
    private class Before(val accessibility: Int, val focusability: Int?) {
        var quiet = 0
        var unfocused = 0
    }

    private var ended = false

    init {
        for (view in views) {
            val b = held.getOrPut(view) { Before(view.importantForAccessibility, (view as? ViewGroup)?.descendantFocusability) }
            b.quiet++
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            if (!focus) continue
            b.unfocused++
            // A sidebar draws its rows again as Home Assistant changes, and would take the focus with them.
            (view as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
    }

    fun end() {
        if (ended) return
        ended = true
        for (view in views) {
            val b = held[view] ?: continue
            if (focus && --b.unfocused == 0) b.focusability?.let { (view as ViewGroup).descendantFocusability = it }
            if (--b.quiet > 0) continue
            view.importantForAccessibility = b.accessibility
            held.remove(view)
        }
    }

    companion object {
        private val held = WeakHashMap<View, Before>()

        /** Everything beside [front]. */
        fun behind(front: View) = Hush((front.parent as? ViewGroup)?.let { p -> (0 until p.childCount).map(p::getChildAt).filter { it !== front } }.orEmpty())
    }
}
