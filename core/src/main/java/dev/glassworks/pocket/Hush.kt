/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.view.View
import android.view.ViewGroup

/**
 * What's behind a screen over the page, kept quiet while it's open: silent for TalkBack, and no place for the keyboard to
 * land. Each view gets back what it had before with [end].
 */
internal class Hush(front: View) {
    private class Before(val view: View, val accessibility: Int, val focusability: Int?)

    private val hushed = (front.parent as? ViewGroup)?.let { p -> (0 until p.childCount).map(p::getChildAt).filter { it !== front } }.orEmpty()
        .map { Before(it, it.importantForAccessibility, (it as? ViewGroup)?.descendantFocusability) }

    init {
        for (view in hushed.map { it.view }) {
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            // A sidebar draws its rows again as Home Assistant changes, and would take the focus with them.
            (view as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
    }

    fun end() {
        for (b in hushed) {
            b.view.importantForAccessibility = b.accessibility
            b.focusability?.let { (b.view as ViewGroup).descendantFocusability = it }
        }
    }
}
