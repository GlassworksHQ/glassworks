/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine

import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver
import dev.glassworks.platform.Platform

/**
 * Tells [told] how many px of this view the on-screen keyboard covers, from its bottom up, each time that changes: as the
 * keyboard opens, changes its height, and goes (0). A panel's windows are full screen, behind the bars. Android makes no such
 * window smaller for the keyboard, whatever `adjustResize` says, so what's in it makes the room itself: Vitro's dialogs, and
 * a web page (#4204).
 *
 * From Android 11 the insets say how high the keyboard is. Before, they don't in a full-screen window; what Android calls
 * the visible part of the window does, in every window.
 */
fun View.onKeyboardCovers(told: (Int) -> Unit) = onKeyboardCovers({ true }, told)

/**
 * The same for a page that lays itself out all day: before Android 11 each layout asks the system, so [watching] says when
 * somebody could be typing in it. A keyboard that's open is followed until it's gone.
 */
fun View.onKeyboardCovers(watching: () -> Boolean, told: (Int) -> Unit) {
    var last = 0
    fun tell(covered: Int) {
        if (covered == last) return
        last = covered
        told(covered)
    }
    if (Platform.hasWindowInsetsController) hearInsets(::tell) else watchVisibleFrame(::tell, watching) { last != 0 }
}

private fun View.hearInsets(tell: (Int) -> Unit) {
    var keyboard = 0
    val at = IntArray(2)
    fun fit() {
        // Until it has a place, take it as the whole window.
        if (!isLaidOut) return tell(keyboard)
        getLocationInWindow(at)
        // Only what the keyboard covers of this view: something else may lie between it and the window's bottom.
        tell((keyboard - (rootView.height - at[1] - height)).coerceIn(0, height))
    }
    setOnApplyWindowInsetsListener { v, insets ->
        keyboard = Platform.imeBottom(insets)
        fit()
        v.onApplyWindowInsets(insets)
    }
    addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom -> if (top != oldTop || bottom != oldBottom) post(::fit) }
    // A view that comes while the keyboard is open hears of it too.
    if (isAttachedToWindow) requestApplyInsets()
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = v.requestApplyInsets()
        override fun onViewDetachedFromWindow(v: View) = Unit
    })
}

/** Every change of the keyboard's height lays the window out again, so this hears each. [open]: the view makes room now. */
private fun View.watchVisibleFrame(tell: (Int) -> Unit, watching: () -> Boolean, open: () -> Boolean) {
    val visible = Rect()
    val at = IntArray(2)
    val inWindow = IntArray(2)
    val listener = ViewTreeObserver.OnGlobalLayoutListener {
        // Asking is a call to the system: not for a view nobody sees.
        if ((!isShown || !watching()) && !open()) return@OnGlobalLayoutListener
        getWindowVisibleDisplayFrame(visible)
        if (visible.isEmpty) return@OnGlobalLayoutListener
        getLocationOnScreen(at)
        getLocationInWindow(inWindow)
        // The window says whether there's a keyboard: Android's own bar at its bottom is none. What it covers is the view's own.
        val hidden = at[1] - inWindow[1] + rootView.height - visible.bottom
        @Suppress("DEPRECATION")
        val keyboard = hidden > (rootWindowInsets?.stableInsetBottom ?: 0)
        tell(if (keyboard) (at[1] + height - visible.bottom).coerceIn(0, height) else 0)
    }
    if (isAttachedToWindow) viewTreeObserver.addOnGlobalLayoutListener(listener)
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = viewTreeObserver.addOnGlobalLayoutListener(listener)
        override fun onViewDetachedFromWindow(v: View) = viewTreeObserver.removeOnGlobalLayoutListener(listener)
    })
}
