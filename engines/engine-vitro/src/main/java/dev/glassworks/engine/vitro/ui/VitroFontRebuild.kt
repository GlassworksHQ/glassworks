/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.fonts.WebFonts

internal fun VitroView.redrawForFonts() {
    // Only the view on screen redraws (and so asks for fonts), and only for its own dashboard's fonts: a redraw
    // sets the loader up for this view, which would take it away from the view that asked. Another view catches
    // up when it's attached again.
    val mine = fontsFor ?: return
    if (!isAttachedToWindow || !WebFonts.isConfiguredFor(mine.first, mine.second)) {
        fontsStale = true
        return
    }
    if (VitroFonts.loadingAskCount != viewCache.lastPreparedFontAskCount) viewCache.shownWaitsForFont = true
    if (!viewCache.shownWaitsForFont &&
        (viewCache.lostFontWaiter || viewCache.preparedFontWaiters.isNotEmpty()) &&
        viewCache.preparedFontWaiters.all { it in viewCache.preparedViews && it != currentViewIndex }
    ) {
        viewCache.lostFontWaiter = false
        if (viewCache.preparedFontWaiters.isEmpty()) return
        val waiters = viewCache.preparedFontWaiters.toList()
        viewCache.preparedFontWaiters.clear()
        waiters.forEach { dropView(it, keepIslands = false) }
        idlePreparer.onPreparedDropped()
        return
    }
    rebuildForFonts()
}

/** Runs an off-screen build/slice [block] for [index] and records whether it asked for any loading web font. */
internal inline fun <T> VitroView.trackOffscreenFontAsks(index: Int, block: () -> T): T {
    if (WebFonts.pending.get() == 0) {
        // Any earlier font/stylesheet fetch has already settled; reset the baseline before off-screen asks.
        viewCache.shownWaitsForFont = false
        viewCache.lastPreparedFontAskCount = VitroFonts.loadingAskCount
    } else if (VitroFonts.loadingAskCount != viewCache.lastPreparedFontAskCount) {
        viewCache.shownWaitsForFont = true
    }
    val before = VitroFonts.loadingAskCount
    return try {
        block()
    } finally {
        val after = VitroFonts.loadingAskCount
        if (after != before) viewCache.preparedFontWaiters += index
        viewCache.lastPreparedFontAskCount = after
    }
}

/** Builds the current view again, which also sets the font loader up for this view's dashboard. */
internal fun VitroView.rebuildForFonts() {
    fontsStale = false
    viewCache.lostFontWaiter = false
    viewCache.preparedFontWaiters.clear()
    viewCache.shownWaitsForFont = false
    viewCache.lastPreparedFontAskCount = VitroFonts.loadingAskCount
    header.clear()
    sidebar.refresh()
    openSheet?.rebuildForFonts()
    val cfg = dashboard ?: return
    if (cfg.views.getOrNull(currentViewIndex) == null) return
    val run = {
        // HA's page re-renders in place: the view stays where it was scrolled.
        val scrolledTo = currentScroll()?.scrollY ?: 0
        keptViews.rememberAll()
        dropBuiltViews(keepIslands = true, rebuilding = true)
        renderView(currentViewIndex, forceRebuild = true, inPlace = true)
        if (scrolledTo > 0) currentScroll()?.let { scrollOnLayout(it, scrolledTo) }
    }
    if (scheduler.hasDeferredRebuild) return
    if (coverLiveIslandsForRebuild()) scheduler.deferRebuild(replace = false, run) else run()
}
