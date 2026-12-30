/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.view.View
import dev.glassworks.engine.vitro.ui.VitroView

/**
 * Rebuilds the open [NativePanelView] on a language or format change so texts, date formats, and LTR/RTL layout
 * update while keeping selection, filters, unsent text, and scroll position (#5483). Returns true when no dashboard
 * is loaded underneath so [VitroView.setLocale] is done after refreshing the panel, sidebar, and any open More Info.
 */
internal fun rebuildNativePanelForLocale(view: VitroView, reopen: String?, parents: List<String>?): Boolean {
    val current = view.nativePanel
    val rebuilt = if (current != null) {
        val ctx = view.cardContext(view.headerTheme(), viewIndex = -1)
        val replacement = ctx?.let { current.rebuildForLocale(it) }
        if (replacement != null) {
            view.mountPanel(replacement)
            replacement.sidebar(view, view.sidebar.docked)
            true
        } else false
    } else false
    if (view.dashboard != null) return false
    if (rebuilt) {
        view.localeRebuilds++
        view.sidebar.refresh()
        reopen?.let {
            view.backToParents = parents
            view.openMoreInfo(it, null)
        }
    }
    return true
}

/** Restores [scroll] to [y] once its content is laid out, stopping once reached, scrolled by hand, or detached. */
internal fun restorePanelScrollY(scroll: View, y: Int) {
    if (y <= 0) return
    lateinit var stop: () -> Unit
    val timeout = Runnable { stop() }
    val listener = object : View.OnLayoutChangeListener {
        var placed = -1
        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
            if (placed >= 0 && v.scrollY != placed) return stop()
            v.scrollTo(0, y)
            placed = v.scrollY
            if (placed >= y) return stop()
            v.removeCallbacks(timeout)
            v.postDelayed(timeout, VitroView.RESTORE_SCROLL_MS)
        }
    }
    val detach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) = stop()
    }
    stop = {
        scroll.removeOnLayoutChangeListener(listener)
        scroll.removeOnAttachStateChangeListener(detach)
        scroll.removeCallbacks(timeout)
    }
    scroll.addOnLayoutChangeListener(listener)
    scroll.addOnAttachStateChangeListener(detach)
    scroll.postDelayed(timeout, VitroView.RESTORE_SCROLL_MS)
    scroll.requestLayout()
}
