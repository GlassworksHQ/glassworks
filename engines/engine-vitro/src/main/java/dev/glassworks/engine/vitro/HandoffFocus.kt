/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager

/**
 * Keys and TalkBack while the hand-off covers both views ([HandoffCurtain]): neither the native view nor HA's page takes
 * the focus or is read out, as neither can be touched. A D-pad's OK would otherwise press the card hidden under the veil.
 */
internal class HandoffFocus(private val container: ViewGroup) {
    private class Shut(val view: View) {
        private val focusable = view.isFocusable
        private val inTouchMode = view.isFocusableInTouchMode
        private val descendants = (view as? ViewGroup)?.descendantFocusability
        private val a11y = view.importantForAccessibility

        init {
            if (view is ViewGroup) view.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            // GeckoView takes keys itself, not a view inside it.
            if (focusable) view.isFocusable = false
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        fun open() {
            // By touch first, as it makes it focusable too: before Android 9 a view gets the focus the moment it can have
            // it, which GeckoView needs for HA's search to open the keyboard by itself.
            if (inTouchMode) view.isFocusableInTouchMode = true else if (focusable) view.isFocusable = true
            if (view is ViewGroup && descendants != null) view.descendantFocusability = descendants
            view.importantForAccessibility = a11y
        }
    }

    private val shut = ArrayList<Shut>()
    private var focused: View? = null

    /** Shuts what is in the container now. Called again before [open], it keeps what the first call found. */
    fun block() {
        if (shut.isNotEmpty()) return
        focused = container.findFocus()
        (0 until container.childCount).mapTo(shut) { Shut(container.getChildAt(it)) }
        focused?.clearFocus()
    }

    fun open() {
        shut.forEach { it.open() }
        shut.clear()
    }

    /** The focus goes back where it was, or to the page now in front (by touch only to what takes it by touch). */
    fun giveBack() {
        val was = focused ?: return
        focused = null
        // Android gives the focus to the first view that can take it again as [open] runs, which may be the page behind.
        if (was.isShown) was.requestFocus() else if (!container.hasFocus()) container.requestFocus()
    }
}

/** The keyboard goes with the page whose text field had it: nothing tells it to when that page is only hidden, and not every one closes on Back. */
internal fun View.hideKeyboard() {
    context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
}
