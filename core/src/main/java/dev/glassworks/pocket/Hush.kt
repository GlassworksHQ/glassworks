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
internal class Hush(private val views: List<View>, focus: Boolean = true) {
    private class Before(val accessibility: Int, val focusability: Int?) {
        val quiet = HashSet<Hush>()
        val unfocused = HashSet<Hush>()
    }

    init {
        for (view in views) {
            val b = held.getOrPut(view) { Before(view.importantForAccessibility, (view as? ViewGroup)?.descendantFocusability) }
            b.quiet += this
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            if (!focus) continue
            b.unfocused += this
            // A sidebar draws its rows again as Home Assistant changes, and would take the focus with them.
            (view as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
    }

    fun end() {
        for (view in views) {
            val b = held[view] ?: continue
            if (b.unfocused.remove(this) && b.unfocused.isEmpty()) b.focusability?.let { (view as ViewGroup).descendantFocusability = it }
            if (!b.quiet.remove(this) || b.quiet.isNotEmpty()) continue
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
