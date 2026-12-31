/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver

/**
 * Whether any of [view] is inside its window: shown, and not scrolled or clipped out by a parent. A view that asks for
 * a frame from each onDraw (Bubble's marquee) asks only while it is, so one scrolled out of sight stops costing
 * frames. It's checked as the window scrolls or lays out and as visibility changes ([follow]), and again when a paused
 * view is drawn ([showsAtDraw]): never on each frame of a running view. Coming back, it calls [onBack]. Main thread.
 */
internal class OnScreenWatch(private val view: View, private val onBack: () -> Unit) {
    /** Whether the view was in its window when last checked. */
    var onScreen = true
        private set

    /** Whether scroll and layout listeners are currently registered on [view]'s ViewTreeObserver. */
    internal var isAttached = false
        private set

    private val visible = Rect()
    private val scrolled = ViewTreeObserver.OnScrollChangedListener { follow() }
    private val laidOut = ViewTreeObserver.OnGlobalLayoutListener { follow() }

    private fun seen(): Boolean = view.isShown && view.getLocalVisibleRect(visible)

    /** From the view's onAttachedToWindow or when animation activates (idempotent). */
    fun attach() {
        if (isAttached) return
        isAttached = true
        view.viewTreeObserver.addOnScrollChangedListener(scrolled)
        view.viewTreeObserver.addOnGlobalLayoutListener(laidOut)
    }

    /** From the view's onDetachedFromWindow or when animation stops/pauses (idempotent). */
    fun detach() {
        if (!isAttached) return
        isAttached = false
        view.viewTreeObserver.removeOnScrollChangedListener(scrolled)
        view.viewTreeObserver.removeOnGlobalLayoutListener(laidOut)
    }

    /** Looks again: something moved, laid out or changed visibility. */
    fun follow() {
        val now = seen()
        if (now == onScreen) return
        onScreen = now
        if (now) onBack()
    }

    /** At the end of a draw: whether to ask for the next frame. A paused view drawn again looks once more. */
    fun showsAtDraw(): Boolean {
        if (!onScreen) onScreen = seen()
        return onScreen
    }
}
