/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import dev.glassworks.platform.Platform

/**
 * Keeps the on-screen keyboard off the page (#4204): this view's content (GeckoView's surface) ends above it, and Gecko lays
 * the page out in what's left ([RESIZES_VISUAL] off), a dialog at the page's bottom too.
 *
 * The app's window lies behind the system bars, so Android doesn't make it smaller for the keyboard, whatever `adjustResize`
 * says; it only tells how high the keyboard is. GeckoView hears that itself and does nothing with it here (measured on Android
 * 10 and 14). The window and what else is in it keep their size: a Vitro dashboard under the page, whose dialogs make their own
 * room, and a web card in one, which doesn't fill the window.
 */
internal fun FrameLayout.makeRoomForKeyboard() {
    var keyboard = 0
    fun fit() {
        val room = if (width == rootView.width && height == rootView.height) keyboard else 0
        if (paddingBottom != room) setPadding(0, 0, 0, room)
    }
    setOnApplyWindowInsetsListener { v, insets ->
        keyboard = keyboardHeight(insets)
        fit()
        v.onApplyWindowInsets(insets)
    }
    addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
        if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) post(::fit)
    }
    // A page that comes while the keyboard is open hears of it too.
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = v.requestApplyInsets()
        override fun onViewDetachedFromWindow(v: View) = Unit
    })
}

/** From the window's bottom, px. Before Android 11 it's part of the system's insets, which are never taller than the bars without it. */
internal fun keyboardHeight(insets: WindowInsets): Int {
    if (Platform.hasWindowInsetsController) return Platform.imeBottom(insets)
    @Suppress("DEPRECATION")
    return insets.systemWindowInsetBottom.takeIf { it > insets.stableInsetBottom } ?: 0
}

/** Gecko's setting: true (its default) shrinks only what's visible of a page for the keyboard, and a dialog at its bottom stays under it. */
internal const val RESIZES_VISUAL = "dom.interactive_widget_default_resizes_visual"
