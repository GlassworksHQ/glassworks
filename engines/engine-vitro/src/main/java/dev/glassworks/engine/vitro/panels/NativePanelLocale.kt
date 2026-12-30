/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.view.View
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.VitroView

/**
 * Rebuilds the open [NativePanelView] once the new language's words are installed so texts, date formats, and LTR/RTL
 * layout update while keeping selection, filters, unsent text, and scroll position (#5483). Returns true when no
 * dashboard is loaded underneath so [VitroView.setLocale] is done after refreshing the panel, sidebar, and More Info.
 */
internal fun rebuildNativePanelForLocale(
    view: VitroView,
    locale: FrontendLocale,
    reopen: String?,
    parents: List<String>?,
): Boolean {
    if (HaText.language != null && HaText.language != locale.language) return view.dashboard == null
    val rebuilt = replaceNativePanel(view)
    if (view.dashboard != null) return false
    view.sidebar.refresh()
    if (rebuilt) {
        view.localeRebuilds++
        reopen?.let {
            view.backToParents = parents
            view.openMoreInfo(it, null)
        }
    }
    return true
}

/** Runs a deferred recorder-panel locale rebuild once an in-flight save has answered. */
internal fun rebuildDeferredNativePanel(view: VitroView): Boolean {
    val reopen = view.moreInfoEntityId?.takeIf { view.openSheet != null }
    val parents = view.openSheet?.parents
    if (!replaceNativePanel(view)) return false
    view.sidebar.refresh()
    if (view.dashboard == null) view.localeRebuilds++
    reopen?.let {
        view.backToParents = parents
        view.openMoreInfo(it, null)
    }
    return true
}

private fun replaceNativePanel(view: VitroView): Boolean {
    val current = view.nativePanel ?: return false
    val ctx = view.cardContext(view.headerTheme(), viewIndex = -1) ?: return false
    val replacement = current.rebuildForLocale(ctx) ?: return false
    view.mountPanel(replacement)
    replacement.sidebar(view, view.sidebar.docked)
    return true
}

/** Restores a scroll view to a target Y once tall enough, exposing the pending target if rebuilt again first. */
internal class PanelScrollRestore {
    private var pendingY = 0
    private var stop: (() -> Unit)? = null

    fun target(scroll: View): Int = pendingY.takeIf { it > 0 } ?: scroll.scrollY

    fun restore(scroll: View, y: Int) {
        cancel()
        if (y <= 0) return
        pendingY = y
        val timeout = Runnable { cancel() }
        val listener = object : View.OnLayoutChangeListener {
            var placed = -1
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                if (placed >= 0 && v.scrollY != placed) return cancel()
                v.scrollTo(0, y)
                placed = v.scrollY
                if (placed >= y) return cancel()
                v.removeCallbacks(timeout)
                v.postDelayed(timeout, VitroView.RESTORE_SCROLL_MS)
            }
        }
        val detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = cancel()
        }
        stop = {
            pendingY = 0
            scroll.removeOnLayoutChangeListener(listener)
            scroll.removeOnAttachStateChangeListener(detach)
            scroll.removeCallbacks(timeout)
        }
        scroll.addOnLayoutChangeListener(listener)
        scroll.addOnAttachStateChangeListener(detach)
        scroll.postDelayed(timeout, VitroView.RESTORE_SCROLL_MS)
        scroll.requestLayout()
    }

    fun cancel() {
        stop?.invoke()
        stop = null
        pendingY = 0
    }
}

/** Holds pending scroll and deferred rebuild state for [RecorderPanelView] across locale changes. */
internal class RecorderLocaleState(private var pendingScrollY: Int) {
    private val scrollRestore = PanelScrollRestore()
    private var deferredRebuild = false

    fun defer(): Nothing? {
        deferredRebuild = true
        return null
    }

    fun scrollY(scroll: View?): Int = pendingScrollY.takeIf { it > 0 } ?: scroll?.let(scrollRestore::target) ?: 0

    fun applyScroll(scroll: View?) {
        val y = pendingScrollY.also { pendingScrollY = 0 }
        if (y > 0 && scroll != null) scrollRestore.restore(scroll, y)
    }

    fun clearScroll() {
        pendingScrollY = 0
        scrollRestore.cancel()
    }

    fun clear() {
        deferredRebuild = false
        scrollRestore.cancel()
    }

    fun runDeferredRebuild(parent: Any?, before: () -> Unit): Boolean {
        if (!deferredRebuild) return false
        if (HaText.language != null && HaText.language != HaLocale.current.language) return false
        deferredRebuild = false
        val view = parent as? VitroView ?: return false
        before()
        return rebuildDeferredNativePanel(view)
    }
}

/** True when [child] intersects [scroll]'s visible viewport at vertical offset [scrollY]. */
internal fun isVisibleInScroll(scroll: View, child: View, scrollY: Int): Boolean {
    if (scroll.height <= 0 || child.height <= 0) return scrollY == 0
    var top = 0
    var v: View? = child
    while (v != null && v !== scroll) {
        top += v.top
        val parent = v.parent as? View ?: return false
        if (parent !== scroll) top -= parent.scrollY
        v = parent
    }
    if (v !== scroll) return false
    return top + child.height > scrollY && top < scrollY + scroll.height
}
